package org.stpocket

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

class Opt(val key: String, val title: String, val info: String, val cat: String, val def: String, val values: List<Pair<String, String>>)
class OptCat(val key: String, val title: String, val info: String)

class TosInfo(val value: String, val title: String, val detail: String, val file: File?, val machines: Set<Int>)

/** A hard disk image or folder that is used where it is instead of being copied. */
class Link(val id: Int, val name: String, val uri: Uri, val tree: Boolean) {
    /** What the core sees: a path that front.c hands on to Sd. */
    val value get() = "hatarib/@$id"
    val place: String get() {
        if (uri.authority != "com.android.externalstorage.documents") return "internal storage"
        val d = if (tree) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
        return if (d.startsWith("primary:") || d.startsWith("home:")) "internal storage" else "SD card"
    }
    companion object { fun isValue(v: String) = v.startsWith("hatarib/@") }
}

/** Files, settings and the core's own option table. */
object Store {
    lateinit var app: Context
    lateinit var prefs: SharedPreferences
        private set
    lateinit var system: File; private set
    lateinit var roms: File; private set
    lateinit var saves: File; private set
    lateinit var disks: File; private set
    lateinit var states: File; private set

    var categories: List<OptCat> = emptyList(); private set
    private var defs: List<Opt> = emptyList()

    val FLOPPY = setOf("st", "msa", "dim", "stx", "ipf", "ctr", "m3u", "m3u8", "zip", "zst", "gz")
    private val HARD = mapOf("acsi" to "2", "ahd" to "2", "vhd" to "2", "hd" to "2", "scsi" to "3", "shd" to "3", "ide" to "4")

    /** Options that decide what machine a save state belongs to. */
    val SESSION_KEYS = listOf("machine", "tos", "monitor", "memory", "cartridge", "hardimg", "hardtype", "hardboot", "cpu",
        "cpu_clock", "fpu", "blitter_st", "mmu", "prefetch", "cycle_exact", "emutos_region", "emutos_framerate").map { "hatarib_$it" }
    /** Option pages where every machine keeps its own values, under "m.<machine>.<key>". The rest is shared, under "o.<key>". */
    private val OWN_CATS = setOf("system", "video", "audio", "advanced")
    private const val MACHINE = "hatarib_machine"
    const val FALCON8 = "hatarib_falcon_8mhz"
    val DRIVES = listOf("driveA", "driveB")

    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        app = ctx.applicationContext
        prefs = app.getSharedPreferences("st", Context.MODE_PRIVATE)
        system = dir("system"); roms = File(system, "hatarib").apply { mkdirs() }
        saves = dir("saves"); disks = dir("disks"); states = dir("states")
        if (!prefs.getBoolean("seeded", false)) {
            app.assets.open("utils.st").use { i -> File(disks, "hatariB utilities.st").outputStream().use { i.copyTo(it) } }
            prefs.edit().putBoolean("seeded", true).apply()
        }
        Native.setDirs(system.path, saves.path)
        parse(Native.queryOptions() ?: throw IllegalStateException("The emulator core did not load"))
        if (!prefs.getBoolean("ownSettings", false)) splitSettings()
    }

    /** Up to version 1.2 most settings were shared. Every machine starts with a copy, so nothing is lost. */
    private fun splitSettings() {
        val e = prefs.edit()
        for (m in Machine.ALL.indices) {
            for (d in defs) if (isOwn(d.key)) {
                val profile = d.key in setOf("hatarib_tos", "hatarib_monitor", "hatarib_memory")
                // these three were already separate; the current machine's were in the shared place
                val v = if (profile && m != machine) null else prefs.getString("o.${d.key}", null)
                if (v != null) e.putString("m.$m.${d.key}", v) else if (m == machine) e.remove("m.$m.${d.key}")
            }
            for (k in DRIVES) str(k)?.let { e.putString("m.$m.$k", it) }
        }
        for (d in defs) if (isOwn(d.key)) e.remove("o.${d.key}")
        for (k in DRIVES) e.remove("a.$k")
        e.putBoolean("ownSettings", true).commit()
    }

    private fun dir(n: String) = File(app.filesDir, n).apply { mkdirs() }

    private fun parse(json: String) {
        val o = JSONObject(json)
        val c = o.getJSONArray("categories")
        categories = (0 until c.length()).map { c.getJSONArray(it).run { OptCat(getString(0), getString(1).replace("Retropad", "Pad"), getString(2)) } }
        val a = o.getJSONArray("options")
        defs = (0 until a.length()).map { i ->
            val d = a.getJSONObject(i)
            val v = d.getJSONArray("values")
            Opt(d.getString("key"), d.getString("desc"), d.getString("info"), d.getString("cat"), d.getString("def"),
                (0 until v.length()).map { k -> v.getJSONArray(k).run { getString(0) to getString(1) } }.filter { !it.first.startsWith("hatarib/") })
        }
    }

    // ---- options ----

    /** The option with its live value list; file-based lists are rescanned every time. */
    fun opt(key: String): Opt {
        val d = defs.first { it.key == key }
        val extra = when (key) {
            "hatarib_tos" -> tosList().filter { it.file != null }.map { it.value to it.title }
            "hatarib_cartridge" -> romFiles().filter { !isTos(it) && ext(it.name) in setOf("img", "rom", "bin", "cart") }.map { "hatarib/${it.name}" to it.name }
            "hatarib_hardimg" -> links().map { it.value to "${it.name}, on ${it.place}" } + hardList().map { "hatarib/${it.name}" to "${it.name}, copied" }
            else -> return d
        }
        val base = d.values.filter { it.first != "<tos.img>" }
        return Opt(d.key, d.title, d.info.substringBefore("BIOS ROM can use") .trim().ifEmpty { d.info }, d.cat, d.def, base + extra)
    }

    fun hasFalcon8() = Machine.current.name == "Falcon"
    fun options(cat: String) = defs.filter { it.cat == cat && (it.key != FALCON8 || hasFalcon8()) }.map { opt(it.key) }
    fun allOptions() = defs

    private val myDefaults = mapOf("hatarib_statusbar" to "0", "hatarib_aspect" to "1")

    /** True for settings that belong to the selected machine. */
    fun isOwn(key: String) = key != MACHINE && defs.any { it.key == key && it.cat in OWN_CATS }
    fun isOwnPage(cat: String) = cat in OWN_CATS
    private fun at(key: String, m: Int = machine) = if (isOwn(key)) "m.$m.$key" else "o.$key"

    fun get(key: String): String = prefs.getString(at(key), null) ?: default(key)
    fun default(key: String): String = when (key) {
        "hatarib_tos" -> Machine.current.tos
        "hatarib_monitor" -> Machine.current.monitor
        "hatarib_memory" -> Machine.current.memory
        else -> myDefaults[key] ?: defs.firstOrNull { it.key == key }?.def ?: ""
    }
    fun int(key: String) = get(key).toIntOrNull() ?: 0
    fun label(key: String): String { val v = get(key); return opt(key).values.firstOrNull { it.first == v }?.second ?: v }

    fun set(key: String, value: String) {
        if (key == MACHINE) return setMachine(value.toInt())
        prefs.edit().putString(at(key), value).apply()
        Emu.optionsChanged()
    }

    fun resetOptions(cat: String) {
        val e = prefs.edit()
        defs.filter { it.cat == cat }.forEach { if (it.key != MACHINE) e.remove(at(it.key)) }
        e.apply()
        Emu.optionsChanged()
    }

    val machine get() = (prefs.getString("o.$MACHINE", null)?.toIntOrNull() ?: 0).coerceIn(Machine.ALL.indices)

    fun setMachine(m: Int) {
        if (m == machine) return
        prefs.edit().putString("o.$MACHINE", m.toString()).apply()
        Emu.optionsChanged()
    }

    /** Puts back the settings a save state was made with, for the machine it was made with. */
    fun restoreSession(o: JSONObject) {
        val m = o.optString(MACHINE).toIntOrNull() ?: machine
        prefs.edit().apply {
            putString("o.$MACHINE", m.toString())
            for (k in SESSION_KEYS) if (k != MACHINE && o.has(k)) putString(at(k, m), o.getString(k))
        }.apply()
    }

    /** Takes a file that is being removed out of every machine that uses it. */
    fun forgetEverywhere(key: String, value: String) {
        prefs.edit().apply { for (m in Machine.ALL.indices) if (prefs.getString(at(key, m), null) == value) remove(at(key, m)) }.apply()
        Emu.optionsChanged()
    }

    /** Name of the linked hard disk that could not be reached at the last pushOptions. */
    @Volatile var hardMissing: String? = null; private set

    /** Hands every option to the core. Keyboard and mouse blocking happens in the app, so on-screen keys always work. */
    fun pushOptions() {
        hardMissing = null
        for (d in defs) {
            var v = get(d.key)
            if (d.key == "hatarib_host_keyboard" || d.key == "hatarib_host_mouse") v = "1"
            if ((d.key == "hatarib_cartridge" || d.key == "hatarib_hardimg") && v.startsWith("hatarib/") && !Link.isValue(v) && !File(system, v).exists()) v = "<none>"
            if (d.key == "hatarib_hardimg" && Link.isValue(v)) {
                val l = links().firstOrNull { it.value == v }
                if (l == null || !Sd.use(l)) { hardMissing = l?.name ?: "The hard disk"; v = "<none>" }
            }
            if (d.key == "hatarib_tos" && v.startsWith("hatarib/") && !File(system, v).exists()) v = Machine.current.tos
            Native.setOption(d.key, v)
        }
    }

    // ---- ROMs ----

    private fun romFiles() = roms.listFiles { f -> f.isFile }?.sortedBy { it.name.lowercase() } ?: emptyList()
    private fun head(f: File, n: Int = 64) = f.inputStream().use { i -> ByteArray(n).also { b -> var o = 0; while (o < n) { val r = i.read(b, o, n - o); if (r <= 0) break; o += r } } }
    private fun isTos(f: File) = f.length() in 190_000L..1_100_000L && isTosHeader(head(f))
    /** TOS starts with BRA.S +$2E and holds the address of its own header block. */
    private fun isTosHeader(b: ByteArray) = b[0] == 0x60.toByte() && b[1] == 0x2E.toByte() && b[2] in 1..4

    fun tosList(): List<TosInfo> {
        val all = Machine.ALL.indices.toSet()
        val out = mutableListOf(
            TosInfo("<etos192uk>", "EmuTOS 192K UK", "Built in, free. 50 Hz, best for ST games", null, setOf(0, 1)),
            TosInfo("<etos192us>", "EmuTOS 192K US", "Built in, free. 60 Hz", null, setOf(0, 1)),
            TosInfo("<etos1024k>", "EmuTOS 1024K", "Built in, free. All machines, all features", null, all))
        romFiles().filter { isTos(it) }.forEach { out += describe(it) }
        return out
    }

    private fun describe(f: File): TosInfo {
        val b = head(f)
        fun hex(i: Int) = "%02X".format(b[i])
        val ver = (b[2].toInt() shl 8) or (b[3].toInt() and 255)
        val emu = String(b, 0x2C, 4, Charsets.ISO_8859_1) == "ETOS"
        val country = listOf("US", "Germany", "France", "UK", "Spain", "Italy", "Sweden", "Swiss French", "Swiss German",
            "Turkey", "Finland", "Norway", "Denmark", "Saudi Arabia", "Netherlands", "Czech", "Hungary")
        val conf = ((b[0x1C].toInt() and 255) shl 8) or (b[0x1D].toInt() and 255)
        val where = if (conf shr 1 == 127) "multi-language" else country.getOrElse(conf shr 1) { "?" }
        val m = when {
            emu -> if (f.length() > 200_000) Machine.ALL.indices.toSet() else setOf(0, 1)
            ver < 0x106 -> setOf(0, 1)
            ver < 0x200 -> setOf(2)
            ver < 0x206 -> setOf(3)
            ver < 0x300 -> setOf(0, 1, 2, 3)
            ver < 0x400 -> setOf(4)
            else -> setOf(5)
        }
        val fits = m.joinToString { Machine.ALL[it].name }
        return TosInfo("hatarib/${f.name}", f.name, (if (emu) "EmuTOS" else "TOS %x.%02x".format(ver shr 8, ver and 255)) +
            ", $where, ${hex(0x1A)}${hex(0x1B)}, ${f.length() / 1024} KB. For $fits", f, m)
    }

    /** Imports TOS images, also from inside ZIP files. Returns the names that were added. */
    fun importTos(uris: List<Uri>): Pair<List<String>, List<String>> {
        val ok = mutableListOf<String>(); val bad = mutableListOf<String>()
        fun take(name: String, data: ByteArray): Boolean {
            if (data.size !in 190_000..1_100_000 || !isTosHeader(data)) return false
            var n = clean(name.substringAfterLast('/'))
            if (ext(n) !in setOf("img", "rom", "bin", "tos")) n += ".img"
            File(roms, n).writeBytes(data)
            ok += n
            return true
        }
        for (u in uris) {
            val name = nameOf(u)
            val good = runCatching {
                if (ext(name) == "zip") {
                    var any = false
                    ZipInputStream(app.contentResolver.openInputStream(u)!!.buffered()).use { z ->
                        while (true) {
                            val e = z.nextEntry ?: break
                            if (!e.isDirectory && !(e.size > 2_000_000)) any = take(e.name, readCapped(z, 2_000_000)) || any
                        }
                    }
                    any
                } else take(name, app.contentResolver.openInputStream(u)!!.use { readCapped(it, 2_000_000) })
            }.getOrDefault(false)
            if (!good) bad += name
        }
        return ok to bad
    }

    private fun readCapped(i: java.io.InputStream, cap: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
        while (o.size() <= cap) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n) }
        return o.toByteArray()
    }

    // ---- disks and other files ----

    fun ext(n: String) = n.substringAfterLast('.', "").lowercase()
    fun nameOf(u: Uri): String = runCatching {
        app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "file"

    private fun clean(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trimStart('.').ifEmpty { "file" }

    fun copyIn(u: Uri, folder: File, name: String = nameOf(u)): File {
        val f = File(folder, clean(name))
        val tmp = File(folder, ".${f.name}.part")
        try {
            app.contentResolver.openInputStream(u)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            if (!tmp.renameTo(f)) throw java.io.IOException("Could not store ${f.name}")
        } finally { tmp.delete() }
        return f
    }

    fun copyOut(f: File, u: Uri) = app.contentResolver.openOutputStream(u, "w")!!.use { o -> f.inputStream().use { it.copyTo(o) } }

    fun diskList() = disks.listFiles { f -> f.isFile && !f.name.startsWith(".") && ext(f.name) in FLOPPY }?.sortedBy { it.name.lowercase() } ?: emptyList()
    fun isFloppy(name: String) = ext(name) in FLOPPY
    fun hardType(name: String) = HARD[ext(name)]

    /** Hard disks: image files and GEMDOS folders in the core's system folder. */
    fun hardList(): List<File> = roms.listFiles()?.filter { (it.isDirectory || hardType(it.name) != null) && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()

    /** Hard disks that are used where they are, on the SD card or in internal storage. */
    fun links(): List<Link> = JSONArray(str("links") ?: "[]").run { (0 until length()).map { getJSONObject(it) } }
        .map { Link(it.getInt("id"), it.getString("name"), Uri.parse(it.getString("uri")), it.getBoolean("tree")) }

    private fun saveLinks(l: List<Link>) = put("links", JSONArray(l.map { JSONObject().put("id", it.id).put("name", it.name).put("uri", it.uri.toString()).put("tree", it.tree) }).toString())

    fun treeName(u: Uri) = DocumentsContract.getTreeDocumentId(u).substringAfterLast('/').substringAfterLast(':').ifEmpty { "DRIVE" }

    /** Keeps access to a picked file or folder. Returns null when it can only be copied, as with most cloud storage. */
    fun link(u: Uri, tree: Boolean, flags: Int): Link? {
        links().firstOrNull { it.uri == u }?.let { return it }
        val l = Link(num("nextLink", 1), if (tree) treeName(u) else nameOf(u), u, tree)
        val f = flags and RW
        if (runCatching { app.contentResolver.takePersistableUriPermission(u, if (f == 0) RW else f) }.isFailure) return null
        if (!Sd.usable(l)) { release(l); return null }
        put("nextLink", l.id + 1)
        saveLinks(links() + l)
        return l
    }

    private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private fun release(l: Link) = app.contentResolver.persistedUriPermissions.filter { it.uri == l.uri }.forEach {
        runCatching { app.contentResolver.releasePersistableUriPermission(l.uri, (if (it.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)) }
    }

    fun unlink(l: Link) {
        forgetEverywhere("hatarib_hardimg", l.value)
        saveLinks(links().filter { it.id != l.id })
        release(l)
    }

    /** The selected hard disk, when it is one that is used where it is. */
    fun selectedLink() = get("hatarib_hardimg").let { v -> links().firstOrNull { it.value == v } }

    fun selectHard(f: File) = selectHard("hatarib/${f.name}", f.name, f.isDirectory)
    fun selectHard(l: Link) = selectHard(l.value, l.name, l.tree)
    fun selectHard(value: String?, name: String = "", folder: Boolean = false) {
        val e = prefs.edit().putString(at("hatarib_hardimg"), value ?: "<none>")
        if (value != null) {
            val now = get("hatarib_hardtype")
            val want = if (folder) "0" else hardType(name)!!
            val same = if (folder) now == "0" || now == "1" else if (want == "4") now in setOf("4", "5", "6") else now == want
            if (!same) e.putString(at("hatarib_hardtype"), want)
        }
        e.apply()
        Emu.optionsChanged()
    }

    /** Copies a whole folder picked with the system file picker into a GEMDOS drive. Returns the number of files. */
    fun importFolder(tree: Uri): Pair<File, Int> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val top = File(roms, clean(treeName(tree))).apply { mkdirs() }
        var n = 0
        fun walk(id: String, to: File, depth: Int) {
            if (depth > 16) return
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            app.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = clean(c.getString(1) ?: continue)
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(c.getString(0), File(to, name).apply { mkdirs() }, depth + 1)
                    else { copyIn(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), to, name).setLastModified(c.getLong(3)); n++ }
                }
            }
        }
        walk(rootId, top, 0)
        return top to n
    }

    fun newBlankDisk(name: String): File {
        var f = File(disks, clean(name) + ".st"); var i = 2
        while (f.exists() || File(saves, f.name).exists()) f = File(disks, clean(name) + " ${i++}.st")
        app.assets.open("blank.st").use { s -> f.outputStream().use { s.copyTo(it) } }
        return f
    }

    fun makeSet(name: String, files: List<File>): File =
        File(disks, clean(name) + ".m3u").apply { writeText("#EXTM3U\n" + files.joinToString("\n") { it.name } + "\n") }

    /** The changed copy the core wrote for this disk, if there is one. */
    fun savedCopy(f: File): File? = listOf(File(saves, f.name), File(saves, f.nameWithoutExtension + ".wd1772")).firstOrNull { it.exists() }

    // ---- floppies in the drives, separate for each machine ----
    fun drive(k: String): File? = prefs.getString("m.$machine.$k", null)?.let { File(disks, it) }?.takeIf { it.exists() }
    fun setDrive(k: String, name: String?) = prefs.edit().putString("m.$machine.$k", name).apply()
    fun renamed(old: String, new: String) = prefs.edit().apply {
        for (m in Machine.ALL.indices) for (k in DRIVES) if (prefs.getString("m.$m.$k", null) == old) putString("m.$m.$k", new)
    }.apply()

    // ---- app settings ----
    fun flag(k: String, d: Boolean) = prefs.getBoolean("a.$k", d)
    fun num(k: String, d: Int) = prefs.getInt("a.$k", d)
    fun str(k: String) = prefs.getString("a.$k", null)
    fun put(k: String, v: Any?) = prefs.edit().apply {
        when (v) { is Boolean -> putBoolean("a.$k", v); is Int -> putInt("a.$k", v); is String -> putString("a.$k", v); null -> remove("a.$k") }
    }.apply()
}
