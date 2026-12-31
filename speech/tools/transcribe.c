/* Desktop check: transcribe model.tzf vad.onnx audio.wav lang [threads] [beam]. 16 kHz mono 16-bit WAV. */
#include <stdio.h>
#include <time.h>
#include "../src/main/cpp/asr.h"
#include "../src/main/cpp/common.h"
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
static uint8_t *slurp(const char *p, size_t *n) {
    FILE *f = fopen(p, "rb"); if (!f) { perror(p); exit(1); }
    fseek(f, 0, SEEK_END); *n = (size_t)ftell(f); rewind(f);
    uint8_t *b = malloc(*n); if (fread(b, 1, *n, f) != *n) exit(1); fclose(f); return b;
}
static void show(const AsrModel *m, const AsrToken *t, int n) {
    for (int i = 0; i < n; i++) for (const char *p = asr_piece(m, t[i].id); *p;) { if (!strncmp(p, "\xe2\x96\x81", 3)) { putchar(' '); p += 3; } else putchar(*p++); }
}
int main(int c, char **v) {
    if (c < 5) { fprintf(stderr, "usage: transcribe model vad wav lang [threads] [beam]\n"); return 2; }
    char err[200] = ""; size_t n;
    double t0 = now();
    AsrModel *m = asr_load(v[1], c > 5 ? atoi(v[5]) : 4, err, sizeof err);
    if (!m) { fprintf(stderr, "load: %s\n", err); return 1; }
    printf("load %.0f ms, kernel %s\n", (now() - t0) * 1e3, bl_kernel_name());
    uint8_t *b = slurp(v[2], &n); Vad *vad = vad_load(b, n, err, sizeof err); if (!vad) { fprintf(stderr, "%s\n", err); return 1; }
    uint8_t *w = slurp(v[3], &n); size_t at = 12;
    while (memcmp(w + at, "data", 4)) { uint32_t s; memcpy(&s, w + at + 4, 4); at += 8 + s; }
    uint32_t bytes; memcpy(&bytes, w + at + 4, 4); at += 8; if (bytes > n - at) bytes = (uint32_t)(n - at);
    const int is_float = w[20] == 3, size = is_float ? 4 : 2;
    int ns = (int)(bytes / size), tail = 12800; float *x = calloc((size_t)ns + tail, 4);
    for (int i = 0; i < ns; i++) if (is_float) memcpy(x + i, w + at + 4 * (size_t)i, 4); else x[i] = (float)((int16_t *)(w + at))[i] / 32768.0f;
    if (c > 7) {
        uint8_t *lb = slurp(v[7], &n); Lid *l = lid_load(lb, n, 4, err, sizeof err); if (!l) { fprintf(stderr, "lid: %s\n", err); return 1; }
        float p[512]; double a = now(); lid_predict(l, x, BL_MIN(ns, 48000), p); a = now() - a;
        for (int r = 0; r < 3; r++) { int q = 0; for (int i = 0; i < lid_count(l); i++) if (p[i] > p[q]) q = i; printf("lid %s %.3f  ", lid_language(l, q), p[q]); p[q] = -1; }
        printf("(%.0f ms for 3 s)\n", a * 1e3); lid_free(l); free(lb);
    }
    int lang = -1; char k[32];
    for (int i = 0; i < asr_lang_count(m); i++) { snprintf(k, sizeof k, "lang.%d", i); if (!strcmp(asr_text(m, k), v[4])) lang = i; }
    VadState *vs = vad_state_new(); int on = 0, nc = 0; t0 = now();
    for (int i = 0; i + 512 <= ns; i += 512, nc++) on += vad_chunk(vad, vs, x + i) > 0.5f;
    printf("audio %.2f s, voiced %d%%, vad %.2f%% of real time\n", ns / 16000.0, 100 * on / BL_MAX(nc, 1), (now() - t0) / (ns / 16000.0) * 100);
    const AsrToken *t; AsrStream *s = asr_stream_new(m, lang); double worst = 0, total = 0;
    printf("live:");
    for (int i = 0; i < ns + tail; i += 640) { double a = now(); int q = asr_stream_accept(s, x + i, BL_MIN(640, ns + tail - i), &t); a = now() - a; total += a; worst = BL_MAX(worst, a); show(m, t, q); }
    printf("\nlive cost %.1f%% of real time, worst step %.0f ms\n", total / (ns / 16000.0) * 100, worst * 1e3);
    asr_stream_free(s);
    for (int beam = 1; beam <= 4; beam += 3) {
        t0 = now(); int te = asr_encode(m, x, ns + tail, lang); double t1 = now(); int q = asr_search(m, beam, NULL, 0, &t); double t2 = now();
        printf("full beam %d:", beam); show(m, t, q);
        printf("\nencode %.0f ms (%d frames), search %.0f ms, %.1fx real time\n", (t1 - t0) * 1e3, te, (t2 - t1) * 1e3, ns / 16000.0 / (t2 - t0));
    }
    printf("P(finished) %.3f\n", asr_head(m));
    vad_state_free(vs); vad_free(vad); asr_free(m); free(x); free(w); free(b); return 0;
}
