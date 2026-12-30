/* AVX2 kernel for the x86_64 emulator and desktop tests, compiled with -mavx2 -mfma. */
#include "common.h"
#if defined(__AVX2__)
#include <immintrin.h>

static inline __m256i dot4(__m256i acc, __m256i w, __m256i x) {
    /* |w| (up to 128, unsigned) times x carrying w's sign: pairs stay within int16 */
    __m256i p = _mm256_maddubs_epi16(_mm256_abs_epi8(w), _mm256_sign_epi8(x, w));
    return _mm256_add_epi32(acc, _mm256_madd_epi16(p, _mm256_set1_epi16(1)));
}

void quant_kernel_avx2(const int8_t *a, const float *sa, int rows, const uint8_t *w0, const float *sw, int k,
                       int group, int int4, float *out) {
    const int ng = k / group;
    const __m256i hi = _mm256_set1_epi8((char)0xf0);
    for (int r = 0; r < rows; r++, a += k, sa += ng, out += 8) {
        const uint8_t *w = w0;
        __m256 f = _mm256_setzero_ps();
        for (int c = 0; c < ng; c++) {
            __m256i acc = _mm256_setzero_si256();
            for (int kk = c * group; kk < (c + 1) * group; kk += int4 ? 8 : 4, w += 32) {
                __m256i v = _mm256_loadu_si256((const __m256i *)w);
                int32_t x0, x1;
                memcpy(&x0, a + kk, 4);
                if (int4) {
                    memcpy(&x1, a + kk + 4, 4);
                    acc = dot4(acc, _mm256_and_si256(_mm256_slli_epi16(v, 4), hi), _mm256_set1_epi32(x0));
                    acc = dot4(acc, _mm256_and_si256(v, hi), _mm256_set1_epi32(x1));
                } else {
                    acc = dot4(acc, v, _mm256_set1_epi32(x0));
                }
            }
            f = _mm256_fmadd_ps(_mm256_cvtepi32_ps(acc), _mm256_mul_ps(_mm256_loadu_ps(sw + 8 * c), _mm256_set1_ps(sa[c])), f);
        }
        _mm256_storeu_ps(out, f);
    }
}

void f32_kernel_avx2(const float *a, int lda, int rows, int k, const float *p0, const float *init, float *out) {
    const __m256 i0 = _mm256_loadu_ps(init), i1 = _mm256_loadu_ps(init + 8);
    if (rows == 4) {
        __m256 a0 = i0, a1 = i1, b0 = i0, b1 = i1, c0 = i0, c1 = i1, d0 = i0, d1 = i1;
        const float *b = a + lda, *c = b + lda, *d = c + lda, *p = p0;
        for (int i = 0; i < k; i++, p += 16) {
            const __m256 w0 = _mm256_loadu_ps(p), w1 = _mm256_loadu_ps(p + 8);
            __m256 x = _mm256_broadcast_ss(a + i);
            a0 = _mm256_fmadd_ps(w0, x, a0); a1 = _mm256_fmadd_ps(w1, x, a1);
            x = _mm256_broadcast_ss(b + i);
            b0 = _mm256_fmadd_ps(w0, x, b0); b1 = _mm256_fmadd_ps(w1, x, b1);
            x = _mm256_broadcast_ss(c + i);
            c0 = _mm256_fmadd_ps(w0, x, c0); c1 = _mm256_fmadd_ps(w1, x, c1);
            x = _mm256_broadcast_ss(d + i);
            d0 = _mm256_fmadd_ps(w0, x, d0); d1 = _mm256_fmadd_ps(w1, x, d1);
        }
        _mm256_storeu_ps(out, a0); _mm256_storeu_ps(out + 8, a1); _mm256_storeu_ps(out + 16, b0); _mm256_storeu_ps(out + 24, b1);
        _mm256_storeu_ps(out + 32, c0); _mm256_storeu_ps(out + 40, c1); _mm256_storeu_ps(out + 48, d0); _mm256_storeu_ps(out + 56, d1);
        return;
    }
    for (int r = 0; r < rows; r++, a += lda, out += 16) {
        __m256 a0 = i0, a1 = i1;
        const float *p = p0;
        for (int i = 0; i < k; i++, p += 16) {
            const __m256 x = _mm256_broadcast_ss(a + i);
            a0 = _mm256_fmadd_ps(_mm256_loadu_ps(p), x, a0);
            a1 = _mm256_fmadd_ps(_mm256_loadu_ps(p + 8), x, a1);
        }
        _mm256_storeu_ps(out, a0);
        _mm256_storeu_ps(out + 8, a1);
    }
}
#endif
