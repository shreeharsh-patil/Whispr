/* JNI bridge. Handles are pointers held by app.whispr.speech.Native; strings cross as UTF-8 bytes (vocabulary pieces
 * may hold characters that JNI's modified UTF-8 cannot carry). */
#include <jni.h>

#include "asr.h"
#include "common.h"
#include "mt.h"

#define FN(ret, name) JNIEXPORT ret JNICALL Java_app_whispr_speech_Native_##name
#define UNUSED (void)c

typedef struct { AsrModel *m; volatile int32_t cancel; } Model;

static void fail(JNIEnv *e, const char *msg) {
    jclass k = (*e)->FindClass(e, "app/whispr/speech/EngineException");
    if (k) (*e)->ThrowNew(e, k, msg);
}
static jbyteArray bytes(JNIEnv *e, const char *s, size_t n) {
    jbyteArray a = (*e)->NewByteArray(e, (jsize)n);
    if (a) (*e)->SetByteArrayRegion(e, a, 0, (jsize)n, (const jbyte *)s);
    return a;
}
/* id, frame, bits of the log-probability, per token */
static jintArray tokens(JNIEnv *e, const AsrToken *t, int n) {
    jintArray a = (*e)->NewIntArray(e, n * 3);
    if (a && n) (*e)->SetIntArrayRegion(e, a, 0, n * 3, (const jint *)t);
    return a;
}
/* a copy of pcm[off, off + n), or NULL with an exception pending */
static float *samples(JNIEnv *e, jfloatArray pcm, jint off, jint n) {
    if (off < 0 || n < 0 || off > (*e)->GetArrayLength(e, pcm) - n) { fail(e, "audio range outside the array"); return NULL; }
    float *x = malloc(((size_t)n + 1) * sizeof *x);
    if (!x) { fail(e, "out of memory"); return NULL; }
    (*e)->GetFloatArrayRegion(e, pcm, off, n, x);
    return x;
}

FN(jlong, asrLoad)(JNIEnv *e, jclass c, jbyteArray path, jint threads) {
    UNUSED;
    char err[160] = "cannot load the model";
    const jsize n = (*e)->GetArrayLength(e, path);
    char *p = calloc((size_t)n + 1, 1);
    Model *h = calloc(1, sizeof *h);
    if (p && h) {
        (*e)->GetByteArrayRegion(e, path, 0, n, (jbyte *)p);
        h->m = asr_load(p, threads, err, sizeof err);
        if (h->m) asr_set_cancel(h->m, &h->cancel);
    }
    free(p);
    if (h && h->m) return (jlong)(intptr_t)h;
    free(h);
    fail(e, err);
    return 0;
}
#define MODEL(h) ((Model *)(intptr_t)(h))
FN(void, asrFree)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; if (h) { asr_free(MODEL(h)->m); free(MODEL(h)); } }
FN(void, asrCancel)(JNIEnv *e, jclass c, jlong h, jboolean on) { (void)e; UNUSED; MODEL(h)->cancel = on; }
FN(jint, asrLangCount)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; return asr_lang_count(MODEL(h)->m); }
FN(jint, asrChunkMs)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; return asr_chunk_ms(MODEL(h)->m); }
FN(jboolean, asrHasHead)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; return (jboolean)asr_has_head(MODEL(h)->m); }
FN(jbyteArray, asrText)(JNIEnv *e, jclass c, jlong h, jstring key) {
    UNUSED;
    const char *k = (*e)->GetStringUTFChars(e, key, NULL);
    if (!k) return NULL;
    const char *v = asr_text(MODEL(h)->m, k);
    (*e)->ReleaseStringUTFChars(e, key, k);
    return v ? bytes(e, v, strlen(v)) : NULL;
}
/* every piece, NUL-terminated, in one array */
FN(jbyteArray, asrPieces)(JNIEnv *e, jclass c, jlong h) {
    UNUSED;
    const AsrModel *m = MODEL(h)->m;
    size_t n = 0, at = 0;
    for (int i = 0; i < asr_piece_count(m); i++) n += strlen(asr_piece(m, i)) + 1;
    char *all = malloc(n + 1);
    if (!all) { fail(e, "out of memory"); return NULL; }
    for (int i = 0; i < asr_piece_count(m); i++) { const size_t k = strlen(asr_piece(m, i)) + 1; memcpy(all + at, asr_piece(m, i), k); at += k; }
    jbyteArray a = bytes(e, all, n);
    free(all);
    return a;
}
FN(jintArray, asrLangIds)(JNIEnv *e, jclass c, jlong h, jint lang) {
    UNUSED;
    const int32_t *ids = NULL;
    const int n = asr_lang_ids(MODEL(h)->m, lang, &ids);
    jintArray a = (*e)->NewIntArray(e, n);
    if (a && n) (*e)->SetIntArrayRegion(e, a, 0, n, (const jint *)ids);
    return a;
}
FN(jint, asrEncode)(JNIEnv *e, jclass c, jlong h, jfloatArray pcm, jint n, jint lang) {
    UNUSED;
    float *x = samples(e, pcm, 0, n);
    if (!x) return 0;
    const int t = asr_encode(MODEL(h)->m, x, n, lang);
    free(x);
    return t;
}
/* nodes: first, count, fail per node; scores: pending, output per node; edges: token, node per edge. All NULL: no bias */
FN(jintArray, asrSearch)(JNIEnv *e, jclass c, jlong h, jint beam, jintArray nodes, jfloatArray scores, jintArray edges, jfloat quiet) {
    UNUSED;
    AsrBias b = {0};
    jint *nd = NULL, *ed = NULL;
    jfloat *sc = NULL;
    const AsrToken *t = NULL;
    if (nodes && scores && edges) {
        nd = (*e)->GetIntArrayElements(e, nodes, NULL);
        sc = (*e)->GetFloatArrayElements(e, scores, NULL);
        ed = (*e)->GetIntArrayElements(e, edges, NULL);
        const int n = (*e)->GetArrayLength(e, nodes) / 3, k = (*e)->GetArrayLength(e, edges) / 2;
        if (nd && sc && ed) {
            int ok = (*e)->GetArrayLength(e, scores) == 2 * n;
            for (int i = 0; ok && i < n; i++) ok = nd[i] >= 0 && nd[n + i] >= 0 && nd[i] <= k - nd[n + i] && nd[2 * n + i] >= 0 && nd[2 * n + i] < BL_MAX(i, 1);
            for (int i = 0; ok && i < k; i++) ok = ed[k + i] >= 0 && ed[k + i] < n;
            if (ok) b = (AsrBias){n, nd, nd + n, nd + 2 * n, sc, sc + n, ed, ed + k};
        }
    }
    const int n = asr_search(MODEL(h)->m, beam, b.nodes ? &b : NULL, quiet, &t);
    jintArray a = tokens(e, t, n);
    if (nd) (*e)->ReleaseIntArrayElements(e, nodes, nd, JNI_ABORT);
    if (sc) (*e)->ReleaseFloatArrayElements(e, scores, sc, JNI_ABORT);
    if (ed) (*e)->ReleaseIntArrayElements(e, edges, ed, JNI_ABORT);
    return a;
}
FN(jfloat, asrHead)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; return asr_head(MODEL(h)->m); }

FN(jlong, streamNew)(JNIEnv *e, jclass c, jlong h, jint lang) {
    UNUSED;
    AsrStream *s = asr_stream_new(MODEL(h)->m, lang);
    if (!s) fail(e, "cannot start live recognition");
    return (jlong)(intptr_t)s;
}
FN(jintArray, streamAccept)(JNIEnv *e, jclass c, jlong s, jfloatArray pcm, jint off, jint n) {
    UNUSED;
    float *x = samples(e, pcm, off, n);
    if (!x) return NULL;
    const AsrToken *t = NULL;
    const int k = asr_stream_accept((AsrStream *)(intptr_t)s, x, n, &t);
    free(x);
    return tokens(e, t, k);
}
FN(void, streamFree)(JNIEnv *e, jclass c, jlong s) { (void)e; UNUSED; asr_stream_free((AsrStream *)(intptr_t)s); }

static uint8_t *file_bytes(JNIEnv *e, jbyteArray a, size_t *n) {
    *n = (size_t)(*e)->GetArrayLength(e, a);
    uint8_t *b = malloc(*n + 1);
    if (b) (*e)->GetByteArrayRegion(e, a, 0, (jsize)*n, (jbyte *)b);
    return b;
}
FN(jlong, vadLoad)(JNIEnv *e, jclass c, jbyteArray onnx) {
    UNUSED;
    char err[160] = "cannot load the voice detector";
    size_t n;
    uint8_t *b = file_bytes(e, onnx, &n);
    Vad *v = b ? vad_load(b, n, err, sizeof err) : NULL;
    free(b);
    if (!v) fail(e, err);
    return (jlong)(intptr_t)v;
}
FN(void, vadFree)(JNIEnv *e, jclass c, jlong v) { (void)e; UNUSED; vad_free((Vad *)(intptr_t)v); }
FN(jlong, vadStateNew)(JNIEnv *e, jclass c) { (void)e; UNUSED; return (jlong)(intptr_t)vad_state_new(); }
FN(void, vadStateFree)(JNIEnv *e, jclass c, jlong s) { (void)e; UNUSED; vad_state_free((VadState *)(intptr_t)s); }
FN(jfloat, vadChunk)(JNIEnv *e, jclass c, jlong v, jlong s, jfloatArray pcm, jint off) {
    UNUSED;
    jfloat x[512];
    (*e)->GetFloatArrayRegion(e, pcm, off, 512, x);
    if ((*e)->ExceptionCheck(e)) return 0;
    return vad_chunk((const Vad *)(intptr_t)v, (VadState *)(intptr_t)s, x);
}

FN(jlong, lidLoad)(JNIEnv *e, jclass c, jbyteArray model, jint threads) {
    UNUSED;
    char err[160] = "cannot load the language detector";
    size_t n;
    uint8_t *b = file_bytes(e, model, &n);
    Lid *l = b ? lid_load(b, n, threads, err, sizeof err) : NULL;
    free(b);
    if (!l) fail(e, err);
    return (jlong)(intptr_t)l;
}
FN(void, lidFree)(JNIEnv *e, jclass c, jlong l) { (void)e; UNUSED; lid_free((Lid *)(intptr_t)l); }
/* one line per language: "uk,ru" */
FN(jbyteArray, lidLanguages)(JNIEnv *e, jclass c, jlong l) {
    UNUSED;
    const Lid *m = (const Lid *)(intptr_t)l;
    size_t n = 0, at = 0;
    for (int i = 0; i < lid_count(m); i++) n += strlen(lid_language(m, i)) + 1;
    char *all = malloc(n + 1);
    if (!all) { fail(e, "out of memory"); return NULL; }
    for (int i = 0; i < lid_count(m); i++) { const size_t k = strlen(lid_language(m, i)); memcpy(all + at, lid_language(m, i), k); at += k; all[at++] = '\n'; }
    jbyteArray a = bytes(e, all, n);
    free(all);
    return a;
}
FN(jfloatArray, lidPredict)(JNIEnv *e, jclass c, jlong l, jfloatArray pcm, jint n) {
    UNUSED;
    Lid *m = (Lid *)(intptr_t)l;
    float *x = samples(e, pcm, 0, n);
    if (!x) return NULL;
    float *p = calloc((size_t)lid_count(m), sizeof *p);
    jfloatArray a = (*e)->NewFloatArray(e, lid_count(m));
    if (p && a) { lid_predict(m, x, n, p); (*e)->SetFloatArrayRegion(e, a, 0, lid_count(m), p); }
    free(p);
    free(x);
    return a;
}
/* ---- translation */
typedef struct { Mt *m; volatile int32_t cancel; } Translation;
#define MT(h) ((Translation *)(intptr_t)(h))
FN(jlong, mtLoad)(JNIEnv *e, jclass c, jbyteArray path, jint threads) {
    UNUSED;
    char err[160] = "out of memory";
    const jsize n = (*e)->GetArrayLength(e, path);
    char *p = calloc((size_t)n + 1, 1);
    Translation *h = calloc(1, sizeof *h);
    if (p && h) {
        (*e)->GetByteArrayRegion(e, path, 0, n, (jbyte *)p);
        h->m = mt_load(p, threads, err, sizeof err);
        if (h->m) mt_set_cancel(h->m, &h->cancel);
    }
    free(p);
    if (h && h->m) return (jlong)(intptr_t)h;
    free(h);
    fail(e, err);
    return 0;
}
FN(void, mtFree)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; if (h) { mt_free(MT(h)->m); free(MT(h)); } }
FN(void, mtCancel)(JNIEnv *e, jclass c, jlong h, jboolean on) { (void)e; UNUSED; MT(h)->cancel = on; }
FN(jint, mtVocab)(JNIEnv *e, jclass c, jlong h) { (void)e; UNUSED; return mt_vocab(MT(h)->m); }
/* NULL if cancelled */
FN(jintArray, mtTranslate)(JNIEnv *e, jclass c, jlong h, jintArray ids, jint reserved, jint max) {
    UNUSED;
    const jsize n = (*e)->GetArrayLength(e, ids);
    int32_t *in = malloc(((size_t)n + 1) * sizeof *in), *out = malloc(((size_t)BL_MAX(max, 0) + 1) * sizeof *out);
    jintArray r = NULL;
    if (!in || !out) {
        fail(e, "out of memory");
    } else {
        (*e)->GetIntArrayRegion(e, ids, 0, n, (jint *)in);
        const int k = mt_translate(MT(h)->m, in, n, reserved, out, max);
        if (k >= 0 && (r = (*e)->NewIntArray(e, k)) && k) (*e)->SetIntArrayRegion(e, r, 0, k, (const jint *)out);
    }
    free(in);
    free(out);
    return r;
}

FN(jstring, kernelName)(JNIEnv *e, jclass c) { UNUSED; return (*e)->NewStringUTF(e, bl_kernel_name()); }
