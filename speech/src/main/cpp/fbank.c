/* Kaldi-style log-mel features: 25 ms povey window every 10 ms, 80 bins from 20 to 7600 Hz, mirrored edges. */
#include <float.h>
#include <pthread.h>

#include "fbank.h"

#define LEN 400
#define SHIFT 160
#define FFT 512
#define HALF 256
#define PI 3.14159265358979323846

static float g_win[LEN], g_c[HALF], g_s[HALF], g_mel[BINS][HALF];
static int g_first[BINS], g_num[BINS];
static pthread_once_t g_once = PTHREAD_ONCE_INIT;

static double mel(double f) { return 1127.0 * log(1.0 + f / 700.0); }

static void init(void) {
    for (int i = 0; i < LEN; i++) g_win[i] = (float)pow(0.5 - 0.5 * cos(2 * PI * i / (LEN - 1)), 0.85);
    for (int k = 0; k < HALF; k++) { g_c[k] = (float)cos(-2 * PI * k / FFT); g_s[k] = (float)sin(-2 * PI * k / FFT); }
    const double lo = mel(20), hi = mel(7600), d = (hi - lo) / (BINS + 1);
    for (int b = 0; b < BINS; b++) {
        const double l = lo + b * d, c = lo + (b + 1) * d, r = lo + (b + 2) * d;
        for (int i = 0; i < HALF; i++) {
            const double m = mel(i * 16000.0 / FFT);
            if (m <= l || m >= r) continue;
            if (g_num[b] == 0) g_first[b] = i;
            g_mel[b][g_num[b]++] = (float)(m <= c ? (m - l) / (c - l) : (r - m) / (r - c));
        }
    }
}

int fbank_num_frames(int n) { return (n + SHIFT / 2) / SHIFT; }
int fbank_num_ready(int n) { return n < 280 ? 0 : (n - 280) / SHIFT + 1; }

static void fft_half(float *re, float *im) {
    for (int i = 1, j = 0; i < HALF; i++) {
        int bit = HALF >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j |= bit;
        if (i < j) {
            float t = re[i]; re[i] = re[j]; re[j] = t;
            t = im[i]; im[i] = im[j]; im[j] = t;
        }
    }
    for (int len = 2; len <= HALF; len <<= 1) {
        const int step = FFT / len;
        for (int s = 0; s < HALF; s += len)
            for (int k = 0; k < len / 2; k++) {
                const float c = g_c[k * step], d = g_s[k * step];
                const int a = s + k, b = a + len / 2;
                const float xr = re[b] * c - im[b] * d, xi = re[b] * d + im[b] * c;
                re[b] = re[a] - xr; im[b] = im[a] - xi;
                re[a] += xr; im[a] += xi;
            }
    }
}

static void frame(const float *x, int len, int off, int i, float *out) {
    const int n = off + len, start = i * SHIFT + SHIFT / 2 - LEN / 2;
    float w[LEN];
    if (start >= off && start + LEN <= n) memcpy(w, x + start - off, sizeof w);
    else for (int j = 0; j < LEN; j++) {
        int s = start + j;
        while (s < 0 || s >= n) s = s < 0 ? -s - 1 : 2 * n - 1 - s;
        w[j] = x[BL_MAX(0, s - off)];
    }
    float mean = 0;
    for (int j = 0; j < LEN; j++) mean += w[j];
    mean /= LEN;
    for (int j = 0; j < LEN; j++) w[j] -= mean;
    for (int j = LEN - 1; j > 0; j--) w[j] -= 0.97f * w[j - 1];
    w[0] -= 0.97f * w[0];
    float re[HALF] = {0}, im[HALF] = {0}, pow_[HALF];
    for (int k = 0; k < LEN / 2; k++) { re[k] = w[2 * k] * g_win[2 * k]; im[k] = w[2 * k + 1] * g_win[2 * k + 1]; }
    fft_half(re, im);
    pow_[0] = (re[0] + im[0]) * (re[0] + im[0]);
    for (int k = 1; k < HALF / 2; k++) {
        const int nk = HALF - k;
        const float er = 0.5f * (re[k] + re[nk]), ei = 0.5f * (im[k] - im[nk]);
        const float or_ = 0.5f * (im[k] + im[nk]), oi = 0.5f * (re[nk] - re[k]);
        const float tr = or_ * g_c[k] - oi * g_s[k], ti = or_ * g_s[k] + oi * g_c[k];
        const float ar = er + tr, ai = ei + ti, br = er - tr, bi = ti - ei;
        pow_[k] = ar * ar + ai * ai;
        pow_[nk] = br * br + bi * bi;
    }
    pow_[HALF / 2] = re[HALF / 2] * re[HALF / 2] + im[HALF / 2] * im[HALF / 2];
    for (int b = 0; b < BINS; b++) {
        float e = 0;
        for (int k = 0; k < g_num[b]; k++) e += g_mel[b][k] * pow_[g_first[b] + k];
        out[b] = logf(BL_MAX(e, FLT_EPSILON));
    }
}

typedef struct { const float *x; int len, off, lo, hi; float *out; } Job;
static void task(void *u, int b) {
    const Job *j = u;
    for (int i = j->lo + b * 64; i < BL_MIN(j->hi, j->lo + (b + 1) * 64); i++) frame(j->x, j->len, j->off, i, j->out + (size_t)(i - j->lo) * BINS);
}

void fbank_frames(const float *x, int len, int off, int lo, int hi, float *out, Exec *ex) {
    pthread_once(&g_once, init);
    Job j = {x, len, off, lo, hi, out};
    pool_run(ex->pool, (hi - lo + 63) / 64, task, &j);
}
