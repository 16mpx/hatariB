// ST Pocket: libretro frontend for the hatariB core. GPL-2.0-or-later.
//
// Threads: everything that touches the core runs on the Java emulation thread.
// Input state is written by the UI thread through atomics and a key queue.
// Video goes to the GL thread through a mutex-protected copy of the last frame.
#include <jni.h>
#include <android/log.h>
#include <GLES2/gl2.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "libretro.h"

#define TAG "stfront"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define FN(name) JNICALL Java_org_stpocket_Native_##name

// ---- core entry points ----
static void* lib;
#define CORE_FUNCS(X) \
	X(void, retro_set_environment, (retro_environment_t)) \
	X(void, retro_set_video_refresh, (retro_video_refresh_t)) \
	X(void, retro_set_audio_sample, (retro_audio_sample_t)) \
	X(void, retro_set_audio_sample_batch, (retro_audio_sample_batch_t)) \
	X(void, retro_set_input_poll, (retro_input_poll_t)) \
	X(void, retro_set_input_state, (retro_input_state_t)) \
	X(void, retro_init, (void)) \
	X(void, retro_deinit, (void)) \
	X(void, retro_get_system_info, (struct retro_system_info*)) \
	X(void, retro_get_system_av_info, (struct retro_system_av_info*)) \
	X(void, retro_run, (void)) \
	X(void, retro_reset, (void)) \
	X(size_t, retro_serialize_size, (void)) \
	X(bool, retro_serialize, (void*, size_t)) \
	X(bool, retro_unserialize, (const void*, size_t)) \
	X(bool, retro_load_game, (const struct retro_game_info*)) \
	X(void, retro_unload_game, (void)) \
	X(int, hatarib_ext_leds, (void)) \
	X(int, hatarib_ext_drive, (int)) \
	X(int, hatarib_ext_inserted, (int)) \
	X(void, hatarib_ext_reset, (int)) \
	X(int, hatarib_ext_cpu_mhz, (void)) \
	X(void, hatarib_ext_cycle_cpu, (void)) \
	X(void, hatarib_ext_file_dates, (int64_t (*)(const char*), int (*)(const char*, int64_t)))
#define X(r, n, a) static r (*p_##n) a;
CORE_FUNCS(X)
#undef X

// ---- options ----
#define MAX_VARS 256
static struct { char key[64]; char val[512]; } vars[MAX_VARS];
static int var_count;
static bool vars_dirty;
static char* options_json; // captured from the core
static char system_dir[1024], save_dir[1024];

// ---- shared state ----
static pthread_mutex_t frame_mx = PTHREAD_MUTEX_INITIALIZER;
static uint32_t* frame;
static size_t frame_cap;
static int frame_w = 320, frame_h = 200;
static float frame_aspect = 1.6f;
static bool frame_new;
static double av_fps = 50, av_rate = 48000;

#define AUDIO_CAP (96000 * 2)
static int16_t audio[AUDIO_CAP];
static int audio_len;

static pthread_mutex_t msg_mx = PTHREAD_MUTEX_INITIALIZER;
static char message[512];
static int message_level = -1;

static atomic_uint pad_bits[4];
static atomic_int pad_axis[4][4];
static atomic_int mouse_dx, mouse_dy, mouse_btn;
static int m_dx, m_dy, m_btn;
static atomic_uchar key_state[RETROK_LAST];

static pthread_mutex_t key_mx = PTHREAD_MUTEX_INITIALIZER;
static struct { bool down; unsigned code; } key_queue[128];
static int key_count;
static retro_keyboard_event_t key_cb;
static struct retro_disk_control_ext_callback disk;
static bool have_disk;
static bool fast_forward;

// ---- MIDI rings ----
#define MIDI_CAP 8192
static uint8_t midi_in[MIDI_CAP], midi_out[MIDI_CAP];
static atomic_uint mi_r, mi_w, mo_r, mo_w;
static atomic_bool midi_in_on, midi_out_on;
static bool midi_input_enabled(void) { return midi_in_on; }
static bool midi_output_enabled(void) { return midi_out_on; }
static bool midi_read(uint8_t* b)
{
	unsigned r = mi_r;
	if (r == mi_w) return false;
	*b = midi_in[r % MIDI_CAP];
	mi_r = r + 1;
	return true;
}
static bool midi_write(uint8_t b, uint32_t dt)
{
	(void)dt;
	unsigned w = mo_w;
	if (w - mo_r >= MIDI_CAP) return false;
	midi_out[w % MIDI_CAP] = b;
	mo_w = w + 1;
	return true;
}
static bool midi_flush(void) { return true; }

static void log_cb(enum retro_log_level level, const char* fmt, ...)
{
	static const int LV[] = { ANDROID_LOG_DEBUG, ANDROID_LOG_INFO, ANDROID_LOG_WARN, ANDROID_LOG_ERROR };
	va_list a;
	va_start(a, fmt);
	__android_log_vprint(level <= RETRO_LOG_ERROR ? LV[level] : ANDROID_LOG_INFO, "hatariB", fmt, a);
	va_end(a);
}

static retro_time_t perf_usec(void)
{
	struct timespec t;
	clock_gettime(CLOCK_MONOTONIC, &t);
	return (retro_time_t)t.tv_sec * 1000000 + t.tv_nsec / 1000;
}
static uint64_t perf_features(void) { return 0; }
static retro_perf_tick_t perf_counter(void) { return (retro_perf_tick_t)perf_usec(); }
static void perf_register(struct retro_perf_counter* c) { c->registered = true; }
static void perf_start(struct retro_perf_counter* c) { c->start = perf_counter(); }
static void perf_stop(struct retro_perf_counter* c) { c->total += perf_counter() - c->start; }
static void perf_log(void) {}

static void set_message(const char* s, int level)
{
	pthread_mutex_lock(&msg_mx);
	snprintf(message, sizeof(message), "%s", s ? s : "");
	message_level = level;
	pthread_mutex_unlock(&msg_mx);
}

// ---- options -> JSON ----
struct sb { char* p; size_t n, cap; };
static void sb_put(struct sb* s, const char* t, size_t n)
{
	if (s->n + n + 1 > s->cap)
	{
		s->cap = (s->n + n + 1) * 2;
		s->p = realloc(s->p, s->cap);
	}
	memcpy(s->p + s->n, t, n);
	s->n += n;
	s->p[s->n] = 0;
}
static void sb_raw(struct sb* s, const char* t) { sb_put(s, t, strlen(t)); }
static void sb_str(struct sb* s, const char* t)
{
	sb_raw(s, "\"");
	for (; t && *t; ++t)
	{
		unsigned char c = (unsigned char)*t;
		if (c == '"' || c == '\\') { char e[2] = { '\\', (char)c }; sb_put(s, e, 2); }
		else if (c < 32) { char e[8]; snprintf(e, sizeof(e), "\\u%04x", c); sb_raw(s, e); }
		else sb_put(s, t, 1);
	}
	sb_raw(s, "\"");
}
static void capture_options(const struct retro_core_options_v2* o)
{
	struct sb s = { 0 };
	sb_raw(&s, "{\"categories\":[");
	for (int i = 0; o->categories && o->categories[i].key; ++i)
	{
		if (i) sb_raw(&s, ",");
		sb_raw(&s, "["); sb_str(&s, o->categories[i].key);
		sb_raw(&s, ","); sb_str(&s, o->categories[i].desc);
		sb_raw(&s, ","); sb_str(&s, o->categories[i].info);
		sb_raw(&s, "]");
	}
	sb_raw(&s, "],\"options\":[");
	for (int i = 0; o->definitions[i].key; ++i)
	{
		const struct retro_core_option_v2_definition* d = &o->definitions[i];
		if (i) sb_raw(&s, ",");
		sb_raw(&s, "{\"key\":"); sb_str(&s, d->key);
		sb_raw(&s, ",\"desc\":"); sb_str(&s, d->desc);
		sb_raw(&s, ",\"info\":"); sb_str(&s, d->info);
		sb_raw(&s, ",\"cat\":"); sb_str(&s, d->category_key);
		sb_raw(&s, ",\"def\":"); sb_str(&s, d->default_value ? d->default_value : d->values[0].value);
		sb_raw(&s, ",\"values\":[");
		for (int k = 0; k < RETRO_NUM_CORE_OPTION_VALUES_MAX && d->values[k].value; ++k)
		{
			if (k) sb_raw(&s, ",");
			sb_raw(&s, "["); sb_str(&s, d->values[k].value);
			sb_raw(&s, ","); sb_str(&s, d->values[k].label ? d->values[k].label : d->values[k].value);
			sb_raw(&s, "]");
		}
		sb_raw(&s, "]}");
	}
	sb_raw(&s, "]}");
	free(options_json);
	options_json = s.p;
}

static void set_av(const struct retro_system_av_info* i)
{
	av_fps = i->timing.fps;
	av_rate = i->timing.sample_rate;
	pthread_mutex_lock(&frame_mx);
	if (i->geometry.aspect_ratio > 0) frame_aspect = i->geometry.aspect_ratio;
	pthread_mutex_unlock(&frame_mx);
}

static void copy_str(JNIEnv* e, jstring s, char* out, size_t n)
{
	const char* c = s ? (*e)->GetStringUTFChars(e, s, NULL) : NULL;
	snprintf(out, n, "%s", c ? c : "");
	if (c) (*e)->ReleaseStringUTFChars(e, s, c);
}


// ---- files: paths below system/hatarib/@ go to Android's document provider (Sd.kt), the rest to POSIX ----
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
static JavaVM* jvm;
static jclass sd_cls;
static jmethodID sd_open, sd_stat, sd_time, sd_list, sd_op;
struct retro_vfs_file_handle { FILE* f; char* path; };
struct retro_vfs_dir_handle { DIR* d; struct dirent* e; jobjectArray list; int n, i; char name[768]; bool isdir; char* path; };

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* r)
{
	jvm = vm;
	JNIEnv* e;
	if ((*vm)->GetEnv(vm, (void**)&e, JNI_VERSION_1_6)) return -1;
	sd_cls = (*e)->NewGlobalRef(e, (*e)->FindClass(e, "org/stpocket/Sd"));
	sd_open = (*e)->GetStaticMethodID(e, sd_cls, "open", "(Ljava/lang/String;I)I");
	sd_stat = (*e)->GetStaticMethodID(e, sd_cls, "stat", "(Ljava/lang/String;)J");
	sd_time = (*e)->GetStaticMethodID(e, sd_cls, "time", "(Ljava/lang/String;)J");
	sd_list = (*e)->GetStaticMethodID(e, sd_cls, "list", "(Ljava/lang/String;)[Ljava/lang/String;");
	sd_op = (*e)->GetStaticMethodID(e, sd_cls, "op", "(ILjava/lang/String;Ljava/lang/String;)I");
	return JNI_VERSION_1_6;
}
static JNIEnv* env(void) { JNIEnv* e = NULL; (*jvm)->GetEnv(jvm, (void**)&e, JNI_VERSION_1_6); return e; }
static bool oops(JNIEnv* e) { if (!(*e)->ExceptionCheck(e)) return false; (*e)->ExceptionDescribe(e); (*e)->ExceptionClear(e); return true; }

// Returns the part after @, which starts with the number of the linked disk, or NULL for an ordinary path.
static const char* sd_rel(const char* p)
{
	size_t n = strlen(system_dir);
	if (!n || strncmp(p, system_dir, n)) return NULL;
	p += n;
	while (*p == '/') ++p;
	return strncmp(p, "hatarib/@", 9) ? NULL : p + 9;
}

static const char* RETRO_CALLCONV v_path(struct retro_vfs_file_handle* h) { return h->path; }
static struct retro_vfs_file_handle* RETRO_CALLCONV v_open(const char* path, unsigned mode, unsigned hints)
{
	bool upd = mode & RETRO_VFS_FILE_ACCESS_UPDATE_EXISTING;
	unsigned rw = mode & RETRO_VFS_FILE_ACCESS_READ_WRITE;
	const char* m = rw == RETRO_VFS_FILE_ACCESS_READ ? "rb" : upd ? "rb+" : rw == RETRO_VFS_FILE_ACCESS_WRITE ? "wb" : "wb+";
	const char* rel = sd_rel(path);
	FILE* f = NULL;
	if (rel)
	{
		JNIEnv* e = env();
		jstring s = (*e)->NewStringUTF(e, rel);
		int fd = (*e)->CallStaticIntMethod(e, sd_cls, sd_open, s, rw == RETRO_VFS_FILE_ACCESS_READ ? 0 : upd ? 1 : 2);
		if (oops(e)) fd = -1;
		(*e)->DeleteLocalRef(e, s);
		if (fd >= 0 && !(f = fdopen(fd, m))) close(fd);
	}
	else f = fopen(path, m);
	if (!f) return NULL;
	struct retro_vfs_file_handle* h = calloc(1, sizeof(*h));
	h->f = f; h->path = strdup(path);
	return h;
}
static int RETRO_CALLCONV v_close(struct retro_vfs_file_handle* h) { int r = fclose(h->f); free(h->path); free(h); return r; }
static int64_t RETRO_CALLCONV v_size(struct retro_vfs_file_handle* h) { struct stat s; fflush(h->f); return fstat(fileno(h->f), &s) ? -1 : (int64_t)s.st_size; }
static int64_t RETRO_CALLCONV v_tell(struct retro_vfs_file_handle* h) { return ftello(h->f); }
static int64_t RETRO_CALLCONV v_seek(struct retro_vfs_file_handle* h, int64_t o, int w) { return fseeko(h->f, (off_t)o, w == RETRO_VFS_SEEK_POSITION_START ? SEEK_SET : w == RETRO_VFS_SEEK_POSITION_CURRENT ? SEEK_CUR : SEEK_END) ? -1 : ftello(h->f); }
static int64_t RETRO_CALLCONV v_read(struct retro_vfs_file_handle* h, void* b, uint64_t n) { size_t r = fread(b, 1, n, h->f); return !r && ferror(h->f) ? -1 : (int64_t)r; }
// Written through at once, so nothing is lost when Android ends the app.
static int64_t RETRO_CALLCONV v_write(struct retro_vfs_file_handle* h, const void* b, uint64_t n) { size_t r = fwrite(b, 1, n, h->f); return r < n || fflush(h->f) ? -1 : (int64_t)r; }
static int RETRO_CALLCONV v_flush(struct retro_vfs_file_handle* h) { return fflush(h->f); }
static int64_t RETRO_CALLCONV v_truncate(struct retro_vfs_file_handle* h, int64_t n) { fflush(h->f); return ftruncate(fileno(h->f), n); }
static int sd_do(int what, const char* a, const char* b)
{
	JNIEnv* e = env();
	jstring x = (*e)->NewStringUTF(e, a), y = b ? (*e)->NewStringUTF(e, b) : NULL;
	int r = (*e)->CallStaticIntMethod(e, sd_cls, sd_op, what, x, y);
	if (oops(e)) r = -1;
	(*e)->DeleteLocalRef(e, x);
	if (y) (*e)->DeleteLocalRef(e, y);
	return r;
}
static int RETRO_CALLCONV v_remove(const char* p) { const char* r = sd_rel(p); return r ? sd_do(0, r, NULL) : remove(p); }
static int RETRO_CALLCONV v_rename(const char* a, const char* b) { const char* x = sd_rel(a), *y = sd_rel(b); return x && y ? sd_do(1, x, y) : x || y ? -1 : rename(a, b); }
static int RETRO_CALLCONV v_mkdir(const char* p)
{
	const char* r = sd_rel(p);
	if (r) return sd_do(2, r, NULL);
	return !mkdir(p, 0700) ? 0 : errno == EEXIST ? -2 : -1;
}
static int RETRO_CALLCONV v_stat(const char* p, int32_t* size)
{
	const char* r = sd_rel(p);
	int64_t n; bool dir;
	if (r)
	{
		JNIEnv* e = env();
		jstring s = (*e)->NewStringUTF(e, r);
		n = (*e)->CallStaticLongMethod(e, sd_cls, sd_stat, s);
		if (oops(e)) n = -1;
		(*e)->DeleteLocalRef(e, s);
		if (n == -1) return 0;
		dir = n == -2;
		if (dir) n = 0;
	}
	else
	{
		struct stat s;
		if (stat(p, &s)) return 0;
		n = s.st_size; dir = S_ISDIR(s.st_mode);
	}
	if (size) *size = n > INT32_MAX ? INT32_MAX : (int32_t)n;
	return RETRO_VFS_STAT_IS_VALID | (dir ? RETRO_VFS_STAT_IS_DIRECTORY : 0);
}
// File dates go beside the libretro interface, which has none.
static int64_t get_mtime(const char* p)
{
	const char* r = sd_rel(p);
	struct stat s;
	if (!r) return stat(p, &s) ? 0 : s.st_mtime;
	JNIEnv* e = env();
	jstring j = (*e)->NewStringUTF(e, r);
	int64_t t = (*e)->CallStaticLongMethod(e, sd_cls, sd_time, j);
	if (oops(e)) t = 0;
	(*e)->DeleteLocalRef(e, j);
	return t;
}
static int set_mtime(const char* p, int64_t t)
{
	if (sd_rel(p)) return 0; // Android offers no way to set a date there, the file keeps the time it was written
	struct timespec v[2] = { { .tv_nsec = UTIME_OMIT }, { .tv_sec = (time_t)t } };
	return utimensat(AT_FDCWD, p, v, 0);
}
static struct retro_vfs_dir_handle* RETRO_CALLCONV v_opendir(const char* p, bool hidden)
{
	struct retro_vfs_dir_handle* h = calloc(1, sizeof(*h));
	const char* r = sd_rel(p);
	if (r)
	{
		JNIEnv* e = env();
		jstring s = (*e)->NewStringUTF(e, r);
		jobject l = (*e)->CallStaticObjectMethod(e, sd_cls, sd_list, s);
		if (oops(e)) l = NULL;
		(*e)->DeleteLocalRef(e, s);
		if (!l) { free(h); return NULL; }
		h->list = (*e)->NewGlobalRef(e, l);
		h->n = (*e)->GetArrayLength(e, l);
		(*e)->DeleteLocalRef(e, l);
	}
	else if (!(h->d = opendir(p))) { free(h); return NULL; }
	h->path = strdup(p);
	return h;
}
static bool RETRO_CALLCONV v_readdir(struct retro_vfs_dir_handle* h)
{
	if (h->d)
	{
		if (!(h->e = readdir(h->d))) return false;
		snprintf(h->name, sizeof(h->name), "%s", h->e->d_name);
		char full[2048]; struct stat s;
		snprintf(full, sizeof(full), "%s/%s", h->path, h->name);
		h->isdir = !stat(full, &s) && S_ISDIR(s.st_mode);
		return true;
	}
	if (h->i >= h->n) return false;
	JNIEnv* e = env();
	jstring s = (*e)->GetObjectArrayElement(e, h->list, h->i++);
	copy_str(e, s, h->name, sizeof(h->name));
	(*e)->DeleteLocalRef(e, s);
	size_t n = strlen(h->name);
	h->isdir = n && h->name[n - 1] == '/';
	if (h->isdir) h->name[n - 1] = 0;
	return true;
}
static const char* RETRO_CALLCONV v_name(struct retro_vfs_dir_handle* h) { return h->name; }
static bool RETRO_CALLCONV v_isdir(struct retro_vfs_dir_handle* h) { return h->isdir; }
static int RETRO_CALLCONV v_closedir(struct retro_vfs_dir_handle* h)
{
	if (h->d) closedir(h->d);
	if (h->list) (*env())->DeleteGlobalRef(env(), h->list);
	free(h->path); free(h);
	return 0;
}
static struct retro_vfs_interface vfs = { v_path, v_open, v_close, v_size, v_tell, v_seek, v_read, v_write, v_flush, v_remove, v_rename,
	v_truncate, v_stat, v_mkdir, v_opendir, v_readdir, v_name, v_isdir, v_closedir };

static bool env_cb(unsigned cmd, void* data)
{
	switch (cmd)
	{
	case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
		((struct retro_log_callback*)data)->log = log_cb;
		return true;
	case RETRO_ENVIRONMENT_GET_PERF_INTERFACE:
		*(struct retro_perf_callback*)data = (struct retro_perf_callback){
			perf_usec, perf_features, perf_counter, perf_register, perf_start, perf_stop, perf_log };
		return true;
	case RETRO_ENVIRONMENT_GET_MIDI_INTERFACE:
		*(struct retro_midi_interface*)data = (struct retro_midi_interface){
			midi_input_enabled, midi_output_enabled, midi_read, midi_write, midi_flush };
		return true;
	case RETRO_ENVIRONMENT_GET_VFS_INTERFACE:
		if (((struct retro_vfs_interface_info*)data)->required_interface_version > 3) return false;
		((struct retro_vfs_interface_info*)data)->required_interface_version = 3;
		((struct retro_vfs_interface_info*)data)->iface = &vfs;
		return true;
	case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY: *(const char**)data = system_dir; return true;
	case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:   *(const char**)data = save_dir; return true;
	case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
		return *(const enum retro_pixel_format*)data == RETRO_PIXEL_FORMAT_XRGB8888;
	case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION: *(unsigned*)data = 2; return true;
	case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2: capture_options(data); return true;
	case RETRO_ENVIRONMENT_GET_VARIABLE:
	{
		struct retro_variable* v = data;
		for (int i = 0; i < var_count; ++i)
			if (!strcmp(vars[i].key, v->key)) { v->value = vars[i].val; return true; }
		v->value = NULL;
		return false;
	}
	case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
		*(bool*)data = vars_dirty;
		vars_dirty = false;
		return true;
	case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK:
		key_cb = ((const struct retro_keyboard_callback*)data)->callback;
		return true;
	case RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION: *(unsigned*)data = 1; return true;
	case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE:
		disk = *(const struct retro_disk_control_ext_callback*)data;
		have_disk = true;
		return true;
	case RETRO_ENVIRONMENT_SET_MESSAGE_EXT:
	{
		const struct retro_message_ext* m = data;
		set_message(m->msg, m->level);
		return true;
	}
	case RETRO_ENVIRONMENT_SET_MESSAGE:
		set_message(((const struct retro_message*)data)->msg, RETRO_LOG_INFO);
		return true;
	case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: set_av(data); return true;
	case RETRO_ENVIRONMENT_SET_GEOMETRY:
	{
		const struct retro_game_geometry* g = data;
		pthread_mutex_lock(&frame_mx);
		if (g->aspect_ratio > 0) frame_aspect = g->aspect_ratio;
		pthread_mutex_unlock(&frame_mx);
		return true;
	}
	case RETRO_ENVIRONMENT_GET_FASTFORWARDING: *(bool*)data = fast_forward; return true;
	case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
	case RETRO_ENVIRONMENT_SET_CONTENT_INFO_OVERRIDE:
	case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
	case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
	case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
	case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
		return true;
	default:
		return false;
	}
}

static void video_cb(const void* data, unsigned w, unsigned h, size_t pitch)
{
	if (!data || !w || !h) return;
	pthread_mutex_lock(&frame_mx);
	size_t need = (size_t)w * h;
	if (need > frame_cap)
	{
		free(frame);
		frame = malloc(need * 4);
		frame_cap = frame ? need : 0;
	}
	if (frame)
	{
		for (unsigned y = 0; y < h; ++y)
			memcpy(frame + (size_t)y * w, (const uint8_t*)data + y * pitch, (size_t)w * 4);
		frame_w = (int)w;
		frame_h = (int)h;
		frame_new = true;
	}
	pthread_mutex_unlock(&frame_mx);
}

static size_t audio_batch_cb(const int16_t* d, size_t frames)
{
	size_t n = frames * 2;
	if (audio_len + n > AUDIO_CAP) n = AUDIO_CAP - audio_len;
	memcpy(audio + audio_len, d, n * 2);
	audio_len += (int)n;
	return frames;
}
static void audio_cb(int16_t l, int16_t r) { int16_t s[2] = { l, r }; audio_batch_cb(s, 1); }

static void poll_cb(void)
{
	m_dx = atomic_exchange(&mouse_dx, 0);
	m_dy = atomic_exchange(&mouse_dy, 0);
	m_btn = mouse_btn;
}

static int16_t input_cb(unsigned port, unsigned device, unsigned index, unsigned id)
{
	switch (device & RETRO_DEVICE_MASK)
	{
	case RETRO_DEVICE_JOYPAD:
		return port < 4 && id < 16 ? (int16_t)((pad_bits[port] >> id) & 1) : 0;
	case RETRO_DEVICE_ANALOG:
		return port < 4 && index < 2 && id < 2 ? (int16_t)pad_axis[port][index * 2 + id] : 0;
	case RETRO_DEVICE_KEYBOARD:
		return id < RETROK_LAST ? key_state[id] : 0;
	case RETRO_DEVICE_MOUSE:
		switch (id)
		{
		case RETRO_DEVICE_ID_MOUSE_X: return (int16_t)m_dx;
		case RETRO_DEVICE_ID_MOUSE_Y: return (int16_t)m_dy;
		case RETRO_DEVICE_ID_MOUSE_LEFT: return m_btn & 1;
		case RETRO_DEVICE_ID_MOUSE_RIGHT: return (m_btn >> 1) & 1;
		}
	}
	return 0;
}

static void clear_input(void)
{
	for (int i = 0; i < 4; ++i)
	{
		pad_bits[i] = 0;
		for (int k = 0; k < 4; ++k) pad_axis[i][k] = 0;
	}
	mouse_dx = mouse_dy = mouse_btn = 0;
	for (int i = 0; i < RETROK_LAST; ++i) key_state[i] = 0;
	pthread_mutex_lock(&key_mx);
	key_count = 0;
	pthread_mutex_unlock(&key_mx);
}

static bool open_core(void)
{
	lib = dlopen("libhatarib.so", RTLD_NOW | RTLD_LOCAL);
	if (!lib) { LOGE("dlopen: %s", dlerror()); return false; }
#define X(r, n, a) if (!(p_##n = (r (*) a)dlsym(lib, #n))) { LOGE("missing %s", #n); dlclose(lib); lib = NULL; return false; }
	CORE_FUNCS(X)
#undef X
	p_hatarib_ext_file_dates(get_mtime, set_mtime);
	return true;
}

// ---- JNI: lifecycle (emulation thread) ----
JNIEXPORT void FN(setDirs)(JNIEnv* e, jclass c, jstring sys, jstring save)
{
	copy_str(e, sys, system_dir, sizeof(system_dir));
	copy_str(e, save, save_dir, sizeof(save_dir));
}

JNIEXPORT void FN(setOption)(JNIEnv* e, jclass c, jstring k, jstring v)
{
	char key[64];
	copy_str(e, k, key, sizeof(key));
	int i = 0;
	while (i < var_count && strcmp(vars[i].key, key)) ++i;
	if (i >= MAX_VARS) return;
	if (i == var_count) { strcpy(vars[i].key, key); vars[i].val[0] = 0; ++var_count; }
	char val[512];
	copy_str(e, v, val, sizeof(val));
	if (strcmp(val, vars[i].val)) { strcpy(vars[i].val, val); vars_dirty = true; }
}

// Loads the core only to read its option table.
JNIEXPORT jstring FN(queryOptions)(JNIEnv* e, jclass c)
{
	bool was_open = lib != NULL;
	if (!was_open)
	{
		if (!open_core()) return NULL;
		p_retro_set_environment(env_cb);
		dlclose(lib);
		lib = NULL;
		key_cb = NULL;
		have_disk = false;
	}
	return options_json ? (*e)->NewStringUTF(e, options_json) : NULL;
}

JNIEXPORT jboolean FN(start)(JNIEnv* e, jclass c, jstring content)
{
	if (lib) return JNI_FALSE;
	if (!open_core()) return JNI_FALSE;
	clear_input();
	audio_len = 0;
	mi_r = mi_w = mo_r = mo_w = 0;
	p_retro_set_environment(env_cb);
	p_retro_set_video_refresh(video_cb);
	p_retro_set_audio_sample(audio_cb);
	p_retro_set_audio_sample_batch(audio_batch_cb);
	p_retro_set_input_poll(poll_cb);
	p_retro_set_input_state(input_cb);
	p_retro_init();
	vars_dirty = false;
	bool ok;
	if (content)
	{
		char path[2048];
		copy_str(e, content, path, sizeof(path));
		struct retro_game_info g = { path, NULL, 0, NULL }; // the core reads the file itself
		ok = p_retro_load_game(&g);
	}
	else ok = p_retro_load_game(NULL);
	struct retro_system_av_info av;
	p_retro_get_system_av_info(&av);
	set_av(&av);
	return ok;
}

JNIEXPORT void FN(stop)(JNIEnv* e, jclass c)
{
	if (!lib) return;
	p_retro_unload_game();
	p_retro_deinit();
	dlclose(lib);
	lib = NULL;
	key_cb = NULL;
	have_disk = false;
}

// Runs one frame; returns the number of 16-bit samples copied to out.
JNIEXPORT jint FN(runFrame)(JNIEnv* e, jclass c, jshortArray out)
{
	if (!lib) return 0;
	struct { bool down; unsigned code; } q[128];
	pthread_mutex_lock(&key_mx);
	int n = key_count;
	memcpy(q, key_queue, sizeof(key_queue[0]) * n);
	key_count = 0;
	pthread_mutex_unlock(&key_mx);
	// A press and release of one key that arrive together are spread over two frames.
	int used = 0;
	for (; used < n; ++used)
	{
		if (!q[used].down)
		{
			bool same = false;
			for (int k = 0; k < used; ++k) same |= q[k].down && q[k].code == q[used].code;
			if (same) break;
		}
		key_state[q[used].code] = q[used].down;
		if (key_cb) key_cb(q[used].down, q[used].code, 0, 0);
	}
	if (used < n)
	{
		pthread_mutex_lock(&key_mx);
		int rest = n - used, room = 128 - rest;
		int keep = key_count < room ? key_count : room;
		memmove(key_queue + rest, key_queue, sizeof(key_queue[0]) * keep);
		memcpy(key_queue, q + used, sizeof(key_queue[0]) * rest);
		key_count = rest + keep;
		pthread_mutex_unlock(&key_mx);
	}
	audio_len = 0;
	p_retro_run();
	jsize cap = (*e)->GetArrayLength(e, out);
	int len = audio_len < cap ? audio_len : cap;
	(*e)->SetShortArrayRegion(e, out, 0, len, audio);
	return len;
}

JNIEXPORT jdouble FN(fps)(JNIEnv* e, jclass c) { return av_fps; }
JNIEXPORT jdouble FN(sampleRate)(JNIEnv* e, jclass c) { return av_rate; }
JNIEXPORT void FN(setFastForward)(JNIEnv* e, jclass c, jboolean on) { fast_forward = on; }
JNIEXPORT void FN(reset)(JNIEnv* e, jclass c, jboolean cold) { if (lib) p_hatarib_ext_reset(cold); }
JNIEXPORT void FN(cycleCpu)(JNIEnv* e, jclass c) { if (lib) p_hatarib_ext_cycle_cpu(); }
JNIEXPORT jint FN(cpuMhz)(JNIEnv* e, jclass c) { return lib ? p_hatarib_ext_cpu_mhz() : 0; }
JNIEXPORT jint FN(leds)(JNIEnv* e, jclass c) { return lib ? p_hatarib_ext_leds() : 0; }

JNIEXPORT jstring FN(takeMessage)(JNIEnv* e, jclass c)
{
	char m[520];
	pthread_mutex_lock(&msg_mx);
	int lv = message_level;
	if (lv >= 0) snprintf(m, sizeof(m), "%d%s", lv, message);
	message_level = -1;
	pthread_mutex_unlock(&msg_mx);
	if (lv < 0) return NULL;
	// core messages can hold raw file names, keep the string valid modified UTF-8
	for (char* p = m; *p; ++p) if ((unsigned char)*p >= 0x80) *p = '?';
	return (*e)->NewStringUTF(e, m);
}

// ---- JNI: savestates ----
JNIEXPORT jbyteArray FN(saveState)(JNIEnv* e, jclass c)
{
	if (!lib) return NULL;
	size_t n = p_retro_serialize_size();
	void* d = malloc(n);
	jbyteArray a = NULL;
	if (d && p_retro_serialize(d, n) && (a = (*e)->NewByteArray(e, (jsize)n)))
		(*e)->SetByteArrayRegion(e, a, 0, (jsize)n, d);
	free(d);
	return a;
}
JNIEXPORT jboolean FN(loadState)(JNIEnv* e, jclass c, jbyteArray a)
{
	if (!lib) return JNI_FALSE;
	size_t n = (size_t)(*e)->GetArrayLength(e, a), want = p_retro_serialize_size();
	void* d = calloc(1, n > want ? n : want);
	if (!d) return JNI_FALSE;
	(*e)->GetByteArrayRegion(e, a, 0, (jsize)n, d);
	bool ok = p_retro_unserialize(d, n > want ? n : want);
	free(d);
	return ok;
}

// ---- JNI: disks ----
JNIEXPORT jint FN(diskCount)(JNIEnv* e, jclass c) { return lib && have_disk ? (jint)disk.get_num_images() : 0; }
JNIEXPORT jstring FN(diskName)(JNIEnv* e, jclass c, jint i)
{
	char n[1024] = "";
	if (lib && have_disk) disk.get_image_path((unsigned)i, n, sizeof(n));
	for (char* p = n; *p; ++p) if ((unsigned char)*p >= 0x80) *p = '?';
	return (*e)->NewStringUTF(e, n);
}
JNIEXPORT jint FN(inserted)(JNIEnv* e, jclass c, jint d) { return lib ? p_hatarib_ext_inserted(d) : -1; }
JNIEXPORT jint FN(addDisk)(JNIEnv* e, jclass c, jstring path)
{
	if (!lib || !have_disk) return -1;
	char p[2048];
	copy_str(e, path, p, sizeof(p));
	if (!disk.add_image_index()) return -1;
	unsigned i = disk.get_num_images() - 1;
	struct retro_game_info g = { p, NULL, 0, NULL };
	return disk.replace_image_index(i, &g) ? (jint)i : -1;
}
// index < 0 ejects
JNIEXPORT jboolean FN(insert)(JNIEnv* e, jclass c, jint d, jint index)
{
	if (!lib || !have_disk) return JNI_FALSE;
	int old = p_hatarib_ext_drive(d);
	(void)old;
	bool ok = disk.set_eject_state(true);
	if (index >= 0)
		ok = disk.set_image_index((unsigned)index) && disk.set_eject_state(false);
	p_hatarib_ext_drive(0);
	return ok;
}

// ---- JNI: input (UI thread) ----
JNIEXPORT void FN(key)(JNIEnv* e, jclass c, jint code, jboolean down)
{
	if (code <= 0 || code >= RETROK_LAST) return;
	pthread_mutex_lock(&key_mx);
	if (key_count < 128) { key_queue[key_count].down = down; key_queue[key_count].code = (unsigned)code; ++key_count; }
	pthread_mutex_unlock(&key_mx);
}
JNIEXPORT void FN(pad)(JNIEnv* e, jclass c, jint port, jint bits) { if (port >= 0 && port < 4) pad_bits[port] = (unsigned)bits; }
JNIEXPORT void FN(axis)(JNIEnv* e, jclass c, jint port, jint axis, jint v)
{
	if (port >= 0 && port < 4 && axis >= 0 && axis < 4) pad_axis[port][axis] = v < -32767 ? -32767 : v > 32767 ? 32767 : v;
}
JNIEXPORT void FN(mouseMove)(JNIEnv* e, jclass c, jint dx, jint dy) { mouse_dx += dx; mouse_dy += dy; }
JNIEXPORT void FN(mouseButtons)(JNIEnv* e, jclass c, jint b) { mouse_btn = b; }
JNIEXPORT void FN(releaseAll)(JNIEnv* e, jclass c)
{
	clear_input();
}

// ---- JNI: MIDI ----
JNIEXPORT void FN(midiEnable)(JNIEnv* e, jclass c, jboolean in, jboolean out) { midi_in_on = in; midi_out_on = out; }
JNIEXPORT void FN(midiPush)(JNIEnv* e, jclass c, jbyteArray a, jint off, jint n)
{
	jbyte b[256];
	while (n > 0)
	{
		int k = n > 256 ? 256 : n;
		(*e)->GetByteArrayRegion(e, a, off, k, b);
		for (int i = 0; i < k; ++i)
		{
			unsigned w = mi_w;
			if (w - mi_r >= MIDI_CAP) return;
			midi_in[w % MIDI_CAP] = (uint8_t)b[i];
			mi_w = w + 1;
		}
		off += k;
		n -= k;
	}
}
JNIEXPORT jint FN(midiPull)(JNIEnv* e, jclass c, jbyteArray a)
{
	jbyte b[1024];
	int cap = (*e)->GetArrayLength(e, a), n = 0;
	if (cap > 1024) cap = 1024;
	unsigned r = mo_r;
	while (n < cap && r != mo_w) b[n++] = (jbyte)midi_out[r++ % MIDI_CAP];
	mo_r = r;
	if (n) (*e)->SetByteArrayRegion(e, a, 0, n, b);
	return n;
}

// ---- JNI: frame access ----
JNIEXPORT jint FN(frameSize)(JNIEnv* e, jclass c) { return (frame_w << 16) | frame_h; }
JNIEXPORT jint FN(copyFrame)(JNIEnv* e, jclass c, jintArray out)
{
	pthread_mutex_lock(&frame_mx);
	int n = frame_w * frame_h, r = 0;
	if (frame && (*e)->GetArrayLength(e, out) >= n)
	{
		jint* o = (*e)->GetPrimitiveArrayCritical(e, out, NULL);
		if (o)
		{
			for (int i = 0; i < n; ++i) o[i] = (jint)(frame[i] | 0xFF000000u);
			(*e)->ReleasePrimitiveArrayCritical(e, out, o, 0);
			r = (frame_w << 16) | frame_h;
		}
	}
	pthread_mutex_unlock(&frame_mx);
	return r;
}

// ---- GL renderer ----
static GLuint prog, tex;
static GLint u_tex, u_size, u_out, u_mode;
static int tex_w, tex_h;
static const char* VS =
	"attribute vec2 p; varying highp vec2 uv;\n"
	"void main(){ uv = vec2(p.x*0.5+0.5, 0.5-p.y*0.5); gl_Position = vec4(p,0.0,1.0); }\n";
static const char* FS =
	"#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
	"varying highp vec2 uv; uniform sampler2D t; uniform vec2 size; uniform vec2 outp; uniform int mode;\n"
	"vec3 px(vec2 c){ return texture2D(t,c).bgr; }\n"
	// sharp-bilinear: blends only across the output pixel that covers a texel edge
	"vec3 sharp(vec2 c){ vec2 s=max(outp/size,vec2(1.0)); vec2 q=c*size; vec2 f=floor(q); vec2 r=fract(q)-0.5;\n"
	"  vec2 z=clamp((abs(r)-(0.5-0.5/s))*s,0.0,0.5)*sign(r); return px((f+0.5+z)/size); }\n"
	"void main(){\n"
	"  vec2 c=uv; vec3 col;\n"
	"  if(mode==0) col=sharp(c);\n"
	"  else if(mode==1) col=px(c);\n"
	"  else if(mode==2){ col=px((floor(c*size)+0.5)/size); }\n"
	"  else {\n"
	"    if(mode==4){ vec2 d=c-0.5; c=c+d*dot(d.yx,d.yx)*0.10; if(c.x<0.0||c.y<0.0||c.x>1.0||c.y>1.0){ gl_FragColor=vec4(0.0,0.0,0.0,1.0); return; } }\n"
	"    col=sharp(c); float lines=size.y>300.0?size.y*0.5:size.y; if(outp.y<lines*2.0) lines=outp.y/3.0;\n"
	"    float s=0.5+0.5*cos(6.2831853*(c.y*lines-0.5)); float lum=dot(col,vec3(0.3,0.6,0.1));\n"
	"    col*=mix(1.0,0.62+0.38*s,1.0-0.45*lum)*1.12;\n"
	"    float m=mod(floor(gl_FragCoord.x),3.0); vec3 mask=vec3(0.90); if(m<0.5) mask.r=1.06; else if(m<1.5) mask.g=1.06; else mask.b=1.06; col*=mask;\n"
	"    if(mode==4){ vec2 v=c*(1.0-c); col*=clamp(pow(16.0*v.x*v.y,0.12),0.0,1.0); }\n"
	"  }\n"
	"  gl_FragColor=vec4(col,1.0);\n"
	"}\n";

static GLuint shader(GLenum t, const char* src)
{
	GLuint s = glCreateShader(t);
	glShaderSource(s, 1, &src, NULL);
	glCompileShader(s);
	GLint ok;
	glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
	if (!ok) { char log[512]; glGetShaderInfoLog(s, sizeof(log), NULL, log); LOGE("shader: %s", log); }
	return s;
}

JNIEXPORT void FN(glInit)(JNIEnv* e, jclass c)
{
	prog = glCreateProgram();
	glAttachShader(prog, shader(GL_VERTEX_SHADER, VS));
	glAttachShader(prog, shader(GL_FRAGMENT_SHADER, FS));
	glBindAttribLocation(prog, 0, "p");
	glLinkProgram(prog);
	u_tex = glGetUniformLocation(prog, "t");
	u_size = glGetUniformLocation(prog, "size");
	u_out = glGetUniformLocation(prog, "outp");
	u_mode = glGetUniformLocation(prog, "mode");
	glGenTextures(1, &tex);
	tex_w = tex_h = 0;
	pthread_mutex_lock(&frame_mx);
	frame_new = frame != NULL;
	pthread_mutex_unlock(&frame_mx);
}

// scale: 0 fit (core aspect), 1 integer, 2 4:3, 3 stretch
JNIEXPORT void FN(glDraw)(JNIEnv* e, jclass c, jint vw, jint vh, jint filter, jint scale)
{
	glBindTexture(GL_TEXTURE_2D, tex);
	pthread_mutex_lock(&frame_mx);
	if (frame_new && frame)
	{
		glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
		if (tex_w != frame_w || tex_h != frame_h)
		{
			tex_w = frame_w;
			tex_h = frame_h;
			glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, tex_w, tex_h, 0, GL_RGBA, GL_UNSIGNED_BYTE, frame);
		}
		else glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, tex_w, tex_h, GL_RGBA, GL_UNSIGNED_BYTE, frame);
		frame_new = false;
	}
	float aspect = frame_aspect;
	pthread_mutex_unlock(&frame_mx);
	glDisable(GL_BLEND);
	glViewport(0, 0, vw, vh);
	glClearColor(0, 0, 0, 1);
	glClear(GL_COLOR_BUFFER_BIT);
	if (!tex_w) return;
	int w = vw, h = vh;
	if (scale != 3)
	{
		if (scale == 2) aspect = 4.0f / 3.0f;
		w = (int)(vh * aspect + 0.5f);
		if (w > vw) { w = vw; h = (int)(vw / aspect + 0.5f); }
		if (scale == 1)
		{
			// whole multiples vertically, horizontal follows the aspect
			int k = h / tex_h;
			if (k >= 1) { h = tex_h * k; w = (int)(h * aspect + 0.5f); }
		}
	}
	glViewport((vw - w) / 2, (vh - h) / 2, w, h);
	GLint f = filter == 2 ? GL_NEAREST : GL_LINEAR;
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	glUseProgram(prog);
	glUniform1i(u_tex, 0);
	glUniform2f(u_size, (float)tex_w, (float)tex_h);
	glUniform2f(u_out, (float)w, (float)h);
	glUniform1i(u_mode, filter);
	static const float q[] = { -1, -1, 1, -1, -1, 1, 1, 1 };
	glBindBuffer(GL_ARRAY_BUFFER, 0);
	glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, q);
	glEnableVertexAttribArray(0);
	glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}
JNIEXPORT jfloat FN(aspect)(JNIEnv* e, jclass c) { return frame_aspect; }
