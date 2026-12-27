// libnximport's JNI: dev.peanuts.importer.Native (static natives). Every call returns 0 on success, -1 with Native.lastError() set.
//   static native int    keys(String prodKeysPath);
//   static native String probe(String file);                                  // a JSON array of {title_id, app_id, kind, version, name, publisher}; null on failure
//   static native int    icon(String file, String titleId, String outPng);     // titleId may be null (the first title with an icon)
//   static native int    writeNup(String out, String[] inputs, String baseTitleId, long update, String[] without, Progress cb);   // update, without: NxTake
//   static native int    firmwareFonts(String firmwareDir, String outDir);
//   static native String lastError();
//   static native void   setThreads(int n);                                     // optional: writeNup's reader threads (0 = automatic: online CPUs, at most 6); the .nup is the same
//   interface Progress { void on(String step, long done, long total); }        // called from the thread that called writeNup (the readers never call back)
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "nximport.h"

static int json_str(char **buf, size_t *n, size_t *cap, const char *s) {   // append a JSON string (UTF-8 passed through, control characters escaped)
    size_t need = 2; for (const char *p = s; *p; p++) need += (*p == '"' || *p == '\\') ? 2 : ((unsigned char)*p < 0x20 ? 6 : 1);
    if (*n + need + 1 > *cap) { size_t nc = *cap ? *cap * 2 : 1024; while (nc < *n + need + 1) nc *= 2; char *nb = realloc(*buf, nc); if (!nb) return -1; *buf = nb; *cap = nc; }
    char *o = *buf + *n; *o++ = '"';
    for (const char *p = s; *p; p++) {
        unsigned char c = (unsigned char)*p;
        if (c == '"' || c == '\\') { *o++ = '\\'; *o++ = (char)c; }
        else if (c < 0x20) { static const char hx[] = "0123456789abcdef"; *o++ = '\\'; *o++ = 'u'; *o++ = '0'; *o++ = '0'; *o++ = hx[c >> 4]; *o++ = hx[c & 15]; }
        else *o++ = (char)c;
    }
    *o++ = '"'; *n = (size_t)(o - *buf); (*buf)[*n] = 0; return 0;
}
static int json_raw(char **buf, size_t *n, size_t *cap, const char *s) {
    size_t l = strlen(s);
    if (*n + l + 1 > *cap) { size_t nc = *cap ? *cap * 2 : 1024; while (nc < *n + l + 1) nc *= 2; char *nb = realloc(*buf, nc); if (!nb) return -1; *buf = nb; *cap = nc; }
    memcpy(*buf + *n, s, l + 1); *n += l; return 0;
}

static const char *cstr(JNIEnv *env, jstring s) { return s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL; }
static void cfree(JNIEnv *env, jstring s, const char *c) { if (s && c) (*env)->ReleaseStringUTFChars(env, s, c); }

JNIEXPORT jint JNICALL Java_dev_peanuts_importer_Native_keys(JNIEnv *env, jclass cls, jstring path) {
    const char *p = cstr(env, path); int rc = p ? nximport_keys(p) : -1; cfree(env, path, p); return rc;
}

JNIEXPORT jstring JNICALL Java_dev_peanuts_importer_Native_probe(JNIEnv *env, jclass cls, jstring file) {
    const char *p = cstr(env, file); if (!p) return NULL;
    NxImportInfo *info = NULL; int n = 0; jstring out = NULL;
    if (!nximport_probe_all(p, &info, &n)) {
        char *b = NULL; size_t bn = 0, bc = 0; int bad = json_raw(&b, &bn, &bc, "[");
        char num[160];
        for (int i = 0; i < n && !bad; i++) {
            bad |= json_raw(&b, &bn, &bc, i ? ",{\"title_id\":" : "{\"title_id\":") | json_str(&b, &bn, &bc, info[i].title_id);
            bad |= json_raw(&b, &bn, &bc, ",\"app_id\":") | json_str(&b, &bn, &bc, info[i].app_id);
            snprintf(num, sizeof num, ",\"kind\":%d,\"version\":%u,\"name\":", info[i].kind, info[i].version); bad |= json_raw(&b, &bn, &bc, num) | json_str(&b, &bn, &bc, info[i].name);
            bad |= json_raw(&b, &bn, &bc, ",\"publisher\":") | json_str(&b, &bn, &bc, info[i].publisher);
            snprintf(num, sizeof num, ",\"size\":%llu,\"unpack\":%llu,\"check\":%llu}", info[i].size, info[i].unpack, info[i].check); bad |= json_raw(&b, &bn, &bc, num);
        }
        bad |= json_raw(&b, &bn, &bc, "]");
        if (!bad) out = (*env)->NewStringUTF(env, b);
        free(b);
    }
    free(info); cfree(env, file, p); return out;
}

JNIEXPORT jint JNICALL Java_dev_peanuts_importer_Native_icon(JNIEnv *env, jclass cls, jstring file, jstring tid, jstring out) {
    const char *f = cstr(env, file), *t = cstr(env, tid), *o = cstr(env, out);
    int rc = f && o ? nximport_icon(f, t, o) : -1;
    cfree(env, file, f); cfree(env, tid, t); cfree(env, out, o); return rc;
}

typedef struct Cb { JNIEnv *env; jobject cb; jmethodID on; } Cb;
static void jprogress(void *user, const char *step, long long done, long long total) {
    Cb *c = user; if (!c->cb) return;
    jstring s = (*c->env)->NewStringUTF(c->env, step);
    (*c->env)->CallVoidMethod(c->env, c->cb, c->on, s, (jlong)done, (jlong)total);
    if (s) (*c->env)->DeleteLocalRef(c->env, s);
    if ((*c->env)->ExceptionCheck(c->env)) (*c->env)->ExceptionClear(c->env);   // a throwing callback does not stop the writer
}

JNIEXPORT jint JNICALL Java_dev_peanuts_importer_Native_writeNup(JNIEnv *env, jclass cls, jstring out, jobjectArray inputs, jstring base, jlong update, jobjectArray without, jobject cb) {
    const char *o = cstr(env, out), *b = cstr(env, base); int n = inputs ? (*env)->GetArrayLength(env, inputs) : 0, w = without ? (*env)->GetArrayLength(env, without) : 0, rc = -1;
    // the inputs' strings, then the left-out add-ons'
    const char **in = calloc((size_t)(n + w) + 1, sizeof *in); jstring *js = calloc((size_t)(n + w) + 1, sizeof *js);
    if (o && b && in && js) {
        for (int i = 0; i < n + w; i++) { js[i] = (*env)->GetObjectArrayElement(env, i < n ? inputs : without, i < n ? i : i - n); in[i] = cstr(env, js[i]); }
        NxTake take = { update, in + n, w };
        Cb c = { env, cb, NULL };
        if (cb) { jclass k = (*env)->GetObjectClass(env, cb); c.on = (*env)->GetMethodID(env, k, "on", "(Ljava/lang/String;JJ)V"); if (!c.on) { (*env)->ExceptionClear(env); c.cb = NULL; } }
        rc = nximport_write_nup_take(o, in, n, b, &take, c.cb ? jprogress : NULL, &c);
        for (int i = 0; i < n + w; i++) { cfree(env, js[i], in[i]); if (js[i]) (*env)->DeleteLocalRef(env, js[i]); }
    }
    free(in); free(js); cfree(env, out, o); cfree(env, base, b); return rc;
}

JNIEXPORT jint JNICALL Java_dev_peanuts_importer_Native_firmwareFonts(JNIEnv *env, jclass cls, jstring dir, jstring out) {
    const char *d = cstr(env, dir), *o = cstr(env, out); int rc = d && o ? nximport_firmware_fonts(d, o) : -1;
    cfree(env, dir, d); cfree(env, out, o); return rc;
}

JNIEXPORT jstring JNICALL Java_dev_peanuts_importer_Native_lastError(JNIEnv *env, jclass cls) {
    return (*env)->NewStringUTF(env, nximport_last_error());
}

JNIEXPORT void JNICALL Java_dev_peanuts_importer_Native_setThreads(JNIEnv *env, jclass cls, jint n) { nximport_set_threads((int)n); }
// Stop (issue #149): any thread; writeNup then returns -1 within about a second ("the import was stopped"). on = false before an import starts
JNIEXPORT void JNICALL Java_dev_peanuts_importer_Native_cancel(JNIEnv *env, jclass cls, jboolean on) { nximport_cancel(on ? 1 : 0); }

JNIEXPORT jint JNICALL Java_dev_peanuts_importer_Native_extractExefs(JNIEnv *env, jclass cls, jstring outDir, jobjectArray inputs, jstring base, jobject cb) {
    const char *o = cstr(env, outDir), *b = cstr(env, base); int n = inputs ? (*env)->GetArrayLength(env, inputs) : 0, rc = -1;
    const char **in = calloc(n ? (size_t)n : 1, sizeof *in); jstring *js = calloc(n ? (size_t)n : 1, sizeof *js);
    if (o && b && in && js) {
        for (int i = 0; i < n; i++) { js[i] = (*env)->GetObjectArrayElement(env, inputs, i); in[i] = cstr(env, js[i]); }
        Cb c = { env, cb, NULL };
        if (cb) { jclass k = (*env)->GetObjectClass(env, cb); c.on = (*env)->GetMethodID(env, k, "on", "(Ljava/lang/String;JJ)V"); if (!c.on) { (*env)->ExceptionClear(env); c.cb = NULL; } }
        rc = nximport_extract_exefs(o, in, n, b, c.cb ? jprogress : NULL, &c);
        for (int i = 0; i < n; i++) { cfree(env, js[i], in[i]); if (js[i]) (*env)->DeleteLocalRef(env, js[i]); }
    }
    free(in); free(js); cfree(env, outDir, o); cfree(env, base, b); return rc;
}

JNIEXPORT jbyteArray JNICALL Java_dev_peanuts_importer_Native_readRomfsFile(JNIEnv *env, jclass cls, jstring spec, jstring relPath, jint maxBytes) {
    const char *s = cstr(env, spec), *p = cstr(env, relPath);
    jbyteArray out = NULL;
    if (s && p && maxBytes > 0) {
        size_t cap = (size_t)maxBytes;
        if (cap > (16u << 20)) cap = 16u << 20;
        uint8_t *buf = malloc(cap);
        if (buf) {
            int64_t got = nximport_romfs_read_file(s, p, buf, cap);
            if (got >= 0) {
                out = (*env)->NewByteArray(env, (jsize)got);
                if (out && got > 0) (*env)->SetByteArrayRegion(env, out, 0, (jsize)got, (const jbyte *)buf);
            }
            free(buf);
        }
    }
    cfree(env, spec, s); cfree(env, relPath, p);
    return out;
}

typedef struct SurveyOut {
    char *buf; size_t len, cap;
    int bad, max_entries, listed, truncated, magics_left;
    uint64_t files, dirs, total_bytes;
} SurveyOut;

static void sv_append(SurveyOut *o, const char *s, size_t n) {
    if (o->bad || !n) return;
    if (o->len + n + 1 > o->cap) {
        size_t nc = o->cap ? o->cap * 2 : 16384;
        while (nc < o->len + n + 1) nc *= 2;
        if (nc > (8u << 20)) { o->truncated = 1; return; }
        char *nb = realloc(o->buf, nc);
        if (!nb) { o->bad = 1; return; }
        o->buf = nb; o->cap = nc;
    }
    memcpy(o->buf + o->len, s, n);
    o->len += n;
    o->buf[o->len] = 0;
}

static int sv_want_magic(const char *path, size_t plen, uint64_t size) {
    if (size == 0) return 0;
    if (size >= (1ull << 20)) return 1;
    static const char *const exts[] = { ".pak", ".ucas", ".utoc", ".nro", ".bnsh", ".bahs", ".bfres", ".bntx", ".zs", ".bk2", ".bin", ".nca", ".nsp", ".xci" };
    for (size_t i = 0; i < sizeof(exts) / sizeof(exts[0]); i++) {
        size_t el = strlen(exts[i]);
        if (plen >= el) {
            int match = 1;
            for (size_t k = 0; k < el; k++) {
                char a = path[plen - el + k], b = exts[i][k];
                if (a >= 'A' && a <= 'Z') a = (char)(a + 32);
                if (a != b) { match = 0; break; }
            }
            if (match) return 1;
        }
    }
    return 0;
}

static void sv_walk(NxRomfs *r, const NxRomfsEnt *ents, uint64_t cnt, const char *names, uint64_t npool,
                    uint64_t idx, char *path, size_t plen, int depth, SurveyOut *o) {
    if (o->bad || idx >= cnt || depth > 48) return;
    const NxRomfsEnt *e = &ents[idx];
    size_t old_plen = plen;
    if (idx > 0) {
        if (plen + 1 + e->name_len >= 1020) return;
        path[plen++] = '/';
        for (uint32_t k = 0; k < e->name_len && (uint64_t)e->name_off + k < npool; k++) {
            unsigned char ch = (unsigned char)names[e->name_off + k];
            path[plen++] = (ch >= 0x20 && ch < 0x7f && ch != '\t' && ch != '\n' && ch != '\r') ? (char)ch : '?';
        }
        path[plen] = 0;
    }
    if (e->is_dir) {
        if (idx > 0) o->dirs++;
        uint64_t nchild = e->size;
        uint64_t first = e->first;
        for (uint64_t i = 0; i < nchild && first + i < cnt; i++) {
            sv_walk(r, ents, cnt, names, npool, first + i, path, plen, depth + 1, o);
            if (o->bad) break;
        }
    } else {
        o->files++;
        o->total_bytes += e->size;
        if (o->listed < o->max_entries) {
            char hex[65]; hex[0] = 0;
            if (o->magics_left > 0 && sv_want_magic(path, plen, e->size)) {
                uint8_t hdr[32];
                size_t want = e->size < 32 ? (size_t)e->size : 32;
                int64_t got = nximport_romfs_read(r, idx, 0, hdr, want);
                if (got > 0) {
                    static const char hx[] = "0123456789abcdef";
                    for (int64_t j = 0; j < got; j++) {
                        hex[j * 2] = hx[hdr[j] >> 4];
                        hex[j * 2 + 1] = hx[hdr[j] & 15];
                    }
                    hex[got * 2] = 0;
                    o->magics_left--;
                }
            }
            char line[1152];
            int ln = snprintf(line, sizeof line, "%llu\t%s\t%s\n", (unsigned long long)e->size, hex, path);
            if (ln > 0 && (size_t)ln < sizeof line) sv_append(o, line, (size_t)ln);
            o->listed++;
        } else {
            o->truncated = 1;
        }
    }
    path[old_plen] = 0;
}

JNIEXPORT jstring JNICALL Java_dev_peanuts_importer_Native_listRomfs(JNIEnv *env, jclass cls, jstring spec, jint maxEntries) {
    (void)cls;
    const char *s = cstr(env, spec);
    if (!s) return NULL;
    NxRomfs *r = nximport_romfs_open(s);
    cfree(env, spec, s);
    if (!r) return NULL;
    uint64_t cnt = nximport_romfs_count(r), npool = 0;
    const NxRomfsEnt *ents = nximport_romfs_entries(r);
    const char *names = nximport_romfs_names(r, &npool);
    jstring out = NULL;
    if (ents && names && cnt > 0) {
        SurveyOut o; memset(&o, 0, sizeof o);
        o.max_entries = maxEntries > 0 ? (maxEntries > 8000 ? 8000 : maxEntries) : 4000;
        o.magics_left = 96;
        char path[1024]; path[0] = 0;
        sv_walk(r, ents, cnt, names, npool, 0, path, 0, 0, &o);
        if (!o.bad) {
            char head[256];
            int hl = snprintf(head, sizeof head, "#SUMMARY files=%llu dirs=%llu bytes=%llu listed=%d truncated=%d\n",
                              (unsigned long long)o.files, (unsigned long long)o.dirs, (unsigned long long)o.total_bytes,
                              o.listed, o.truncated);
            size_t total = (size_t)hl + o.len;
            char *full = malloc(total + 1);
            if (full) {
                memcpy(full, head, (size_t)hl);
                if (o.len) memcpy(full + hl, o.buf, o.len);
                full[total] = 0;
                out = (*env)->NewStringUTF(env, full);
                free(full);
            }
        }
        free(o.buf);
    }
    nximport_romfs_close(r);
    return out;
}
