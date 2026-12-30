package org.stpocket

import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import android.system.OsConstants

/**
 * Hard disks used where they are: one document (an image file) or a document tree (a folder drive).
 * front.c calls this on the emulation thread for every path below "hatarib/@"; paths start with the link's number.
 */
object Sd {
    private class Node(val id: String, val dir: Boolean, var size: Long, var time: Long)
    private val cr get() = Store.app.contentResolver
    @Volatile private var link: Link? = null
    private val dirs = HashMap<String, LinkedHashMap<String, Node>>()
    private val written = HashSet<String>()

    private val COLS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    /** True if the disk is there now and can be used in place: a real file that allows seeking, or a folder that can be listed. */
    fun usable(l: Link): Boolean = runCatching {
        if (l.tree) cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(l.uri, DocumentsContract.getTreeDocumentId(l.uri)), COLS, null, null, null)?.use { true } ?: false
        else cr.openFileDescriptor(l.uri, "r")!!.use { it.statSize > 0 && Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_END) > 0 }
    }.getOrDefault(false)

    /** Makes this the disk that the core sees, and forgets what was known about its folders. */
    fun use(l: Link): Boolean {
        if (!usable(l)) return false
        link = l; dirs.clear(); written.clear()
        return true
    }

    /** Path inside the linked disk without its number, or null when it belongs to another disk. */
    private fun inside(p: String): String? {
        if (p.substringBefore('/').toIntOrNull() != link?.id) return null
        val out = ArrayList<String>()
        for (x in p.substringAfter('/', "").split('/')) when (x) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out += x }
        return out.joinToString("/")
    }
    private fun parent(p: String) = p.substringBeforeLast('/', "")
    private fun leaf(p: String) = p.substringAfterLast('/')
    private fun doc(id: String) = DocumentsContract.buildDocumentUriUsingTree(link!!.uri, id)

    private fun node(p: String): Node? =
        if (p.isEmpty()) Node(DocumentsContract.getTreeDocumentId(link!!.uri), true, 0, 0) else kids(parent(p))?.get(leaf(p))

    private fun kids(p: String): LinkedHashMap<String, Node>? {
        dirs[p]?.let { return it }
        val n = node(p) ?: return null
        if (!n.dir) return null
        val m = LinkedHashMap<String, Node>()
        cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(link!!.uri, n.id), COLS, null, null, null)?.use { c ->
            while (c.moveToNext()) m[c.getString(1) ?: continue] = Node(c.getString(0), c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))
        } ?: return null
        dirs[p] = m
        return m
    }

    private fun create(p: String, mime: String): Node? {
        val home = kids(parent(p)) ?: return null
        var u = DocumentsContract.createDocument(cr, doc(node(parent(p))!!.id), mime, leaf(p)) ?: return null
        // some providers add an extension of their own
        val got = cr.query(u, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (got != null && got != leaf(p)) u = DocumentsContract.renameDocument(cr, u, leaf(p)) ?: u
        return Node(DocumentsContract.getDocumentId(u), mime == Document.MIME_TYPE_DIR, 0, System.currentTimeMillis()).also { home[leaf(p)] = it }
    }

    /** Returns a file descriptor, or -1. Mode 0 reads, 1 updates, 2 creates or empties. */
    @JvmStatic fun open(path: String, mode: Int): Int {
        val p = inside(path) ?: return -1
        val how = arrayOf("r", "rw", "rwt")[mode]
        if (!link!!.tree) return if (p.isEmpty() && mode < 2) cr.openFileDescriptor(link!!.uri, how)?.detachFd() ?: -1 else -1
        val n = (if (p.isEmpty()) null else node(p) ?: if (mode == 2) create(p, "application/octet-stream") else null) ?: return -1
        if (n.dir) return -1
        val fd = cr.openFileDescriptor(doc(n.id), how)?.detachFd() ?: return -1
        if (mode != 0) written += p // the Atari opens most files this way, also those it only reads
        return fd
    }

    /** Size, -1 when missing, -2 for a folder. */
    @JvmStatic fun stat(path: String): Long {
        val p = inside(path) ?: return -1
        if (!link!!.tree) return if (p.isEmpty()) cr.openFileDescriptor(link!!.uri, "r")!!.use { it.statSize } else -1
        val n = node(p) ?: return -1
        if (n.dir) return -2
        refresh(p, n)
        return n.size
    }

    /** Date of the last change in seconds, 0 when unknown. */
    @JvmStatic fun time(path: String): Long {
        val p = inside(path) ?: return 0
        val n = (if (link!!.tree) node(p) else null) ?: return 0
        refresh(p, n)
        return n.time / 1000
    }

    /** Files that may have been written since the folder was listed are looked up again. */
    private fun refresh(p: String, n: Node) {
        if (p in written) cr.query(doc(n.id), arrayOf(Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
            if (it.moveToFirst()) { n.size = it.getLong(0); n.time = it.getLong(1) }
        }
    }

    /** Names in a folder, with a slash after those that are folders themselves. */
    @JvmStatic fun list(path: String): Array<String>? {
        val p = inside(path) ?: return null
        val m = (if (link!!.tree) kids(p) else null) ?: return null
        return (listOf("./", "../") + m.map { (k, v) -> if (v.dir) "$k/" else k }).toTypedArray()
    }

    /** 0 deletes, 1 renames or moves, 2 makes a folder. */
    @JvmStatic fun op(what: Int, a: String, b: String?): Int {
        val p = inside(a) ?: return -1
        if (!link!!.tree || p.isEmpty()) return -1
        val home = kids(parent(p)) ?: return -1
        when (what) {
            0 -> {
                val n = home[leaf(p)] ?: return -1
                if (n.dir && kids(p)?.isEmpty() != true) return -1 // Android would delete everything in it
                if (!DocumentsContract.deleteDocument(cr, doc(n.id))) return -1
                home.remove(leaf(p)); dirs.remove(p); written -= p
            }
            1 -> {
                val q = inside(b!!) ?: return -1
                val n = home[leaf(p)] ?: return -1
                val to = node(parent(q)) ?: return -1
                if (node(q) != null) return -1
                var u = doc(n.id)
                try {
                    if (parent(p) != parent(q)) u = DocumentsContract.moveDocument(cr, u, doc(node(parent(p))!!.id), doc(to.id)) ?: return -1
                    if (leaf(p) != leaf(q)) DocumentsContract.renameDocument(cr, u, leaf(q))
                } finally { dirs.clear() }
                if (written.remove(p)) written += q
            }
            2 -> { if (leaf(p) in home) return -2; create(p, Document.MIME_TYPE_DIR) ?: return -1 }
        }
        return 0
    }
}
