/* Checks every kernel this machine can run against a plain f64 product, and times the int4 one. */
#include <stdio.h>
#include <time.h>
#include "../src/main/cpp/common.h"
static int8_t *C; static float *S; static int K, G;
static int code(void *u, int j, int k) { (void)u; return C[j * K + k]; }
static float scale(void *u, int j, int c) { (void)u; return S[j * (K / G) + c]; }
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
static float rnd(void) { return (float)rand() / RAND_MAX * 2 - 1; }
int main(void) {
    int bad = 0;
    Arena ar = {0};
    Pool *pools[2] = {NULL, pool_new(4)};
    printf("kernel: %s\n", bl_kernel_name());
    const int shapes[][4] = {{384, 192, 64, 7}, {13, 128, 64, 1}, {512, 512, 64, 40}, {9, 64, 64, 70}, {128, 384, 128, 19}};
    for (int kind = 0; kind < 4; kind++) for (int si = 0; si < 5; si++) for (int pi = 0; pi < 2; pi++) {
        int n = shapes[si][0], k = shapes[si][1], g = kind == 2 ? k : shapes[si][2], m = shapes[si][3];
        K = k; G = g; C = malloc(n * k); S = malloc(sizeof(float) * n * (k / g));
        float *W = malloc(sizeof(float) * n * k), *x = malloc(sizeof(float) * m * k), *y = malloc(sizeof(float) * m * n);
        for (int i = 0; i < n * k; i++) C[i] = kind == 0 ? rand() % 16 - 8 : rand() % 256 - 128;
        for (int i = 0; i < n * (k / g); i++) S[i] = 0.01f + 0.01f * fabsf(rnd());
        for (int j = 0; j < n; j++) for (int p = 0; p < k; p++) W[j * k + p] = C[j * k + p] * S[j * (k / g) + p / g];
        for (int i = 0; i < m * k; i++) x[i] = rnd() * 3;
        Linear l;
        if (kind == 0) lin_init_quant(&l, n, k, g, 1, 0, code, scale, NULL);
        else if (kind == 1) lin_init_quant(&l, n, k, g, 0, 0, code, scale, NULL);
        else if (kind == 2) lin_init_quant(&l, n, k, k, 0, 1, code, scale, NULL);
        else lin_init_f32(&l, W, n, k);
        l.b = bl_aligned(n * sizeof(float)); for (int j = 0; j < n; j++) l.b[j] = rnd();
        Exec ex = {&ar, pools[pi]};
        lin_apply(&l, x, m, y, &ex);
        double err = 0, ref = 0;
        for (int r = 0; r < m; r++) for (int j = 0; j < n; j++) {
            double d = l.b[j]; for (int p = 0; p < k; p++) d += (double)x[r * k + p] * W[j * k + p];
            err += (d - y[r * n + j]) * (d - y[r * n + j]); ref += d * d;
        }
        double rel = sqrt(err / ref), lim = kind < 2 ? 0.012 : kind == 2 ? 5e-5 : 1e-5;
        if (!(rel < lim)) { bad++; }
        printf("kind %d n=%d k=%d m=%d threads=%d rel.err %.2e %s\n", kind, n, k, m, pool_threads(pools[pi]), rel, rel < lim ? "ok" : "BAD");
        lin_free(&l); free(C); free(S); free(W); free(x); free(y);
    }
    { int n = 512, k = 512, m = 64; K = k; G = 64; C = malloc(n * k); S = malloc(sizeof(float) * n * 8);
      for (int i = 0; i < n * k; i++) C[i] = rand() % 16 - 8; for (int i = 0; i < n * 8; i++) S[i] = 0.01f;
      float *x = malloc(4 * m * k), *y = malloc(4 * m * n); for (int i = 0; i < m * k; i++) x[i] = rnd();
      Linear l; lin_init_quant(&l, n, k, 64, 1, 0, code, scale, NULL);
      for (int pi = 0; pi < 2; pi++) { Exec ex = {&ar, pools[pi]}; double t = now(); int it = 200; for (int i = 0; i < it; i++) lin_apply(&l, x, m, y, &ex);
        printf("int4 %d thread(s): %.1f GMAC/s\n", pool_threads(pools[pi]), (double)it * m * n * k / (now() - t) / 1e9); } }
    pool_free(pools[1]); arena_free(&ar);
    printf(bad ? "FAILED %d\n" : "all ok\n", bad);
    return bad != 0;
}
