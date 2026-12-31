/* The model behind the public API: loading, the full-context pass and the live stream. */
#include <stdio.h>

#include "nn.h"

AsrModel *asr_load(const char *path, int threads, char *err, size_t err_len) {
    AsrModel *m = calloc(1, sizeof *m);
    if (!m) return NULL;
    Tzf *f = &m->file;
    if (tzf_open(f, path)) {
        const char *arch = tzf_text(f, "arch");
        if ((arch && strcmp(arch, "zapformer") == 0) || (tzf_has_cfg(f, "arch") && tzf_cfg(f, "arch", 0, 9) == 1)) f->err = "this model's encoder is not supported";
        m->left = tzf_cfg(f, "left_context", 0, 1024);
        m->chunk = tzf_cfg(f, "chunk", 1, 512);
        if (!f->err) encoder_load(m, f);
        if (!f->err) decoder_load(m, f);
    }
    if (f->err) {
        if (err && err_len) snprintf(err, err_len, "%s", f->err);
        asr_free(m);
        return NULL;
    }
    tzf_drop_weights(f);
    m->pool = pool_new(BL_MIN(threads, MAX_TASKS / 2));
    return m;
}

void asr_free(AsrModel *m) {
    if (!m) return;
    pool_free(m->pool);
    encoder_free(m);
    decoder_free(m);
    tzf_close(&m->file);
    arena_free(&m->ar);
    for (int i = 0; i < MAX_TASKS; i++) arena_free(&m->task_ar[i]);
    bl_aligned_free(m->enc);
    free(m->toks);
    free(m);
}

int asr_lang_count(const AsrModel *m) { return m->n_langs; }
int asr_piece_count(const AsrModel *m) { return m->file.npieces; }
const char *asr_piece(const AsrModel *m, int i) { return i >= 0 && i < m->file.npieces ? m->file.pieces[i] : ""; }
const char *asr_text(const AsrModel *m, const char *key) { return tzf_text(&m->file, key); }
int asr_chunk_ms(const AsrModel *m) { return m->chunk * 20; }
int asr_has_head(const AsrModel *m) { return m->head.on; }
void asr_set_cancel(AsrModel *m, const volatile int32_t *flag) { m->cancel = flag; }
int asr_lang_ids(const AsrModel *m, int lang, const int32_t **ids) {
    if (lang < 0 || lang >= m->n_langs) return 0;
    *ids = m->langs[lang].ids;
    return m->langs[lang].n;
}

int asr_encode(AsrModel *m, const float *pcm, int n, int lang) {
    m->enc_t = 0;
    const int t = fbank_num_frames(n);
    if (t < 16 || lang < 0 || lang >= m->n_langs) return 0;
    const ArenaMark mk = arena_mark(&m->ar);
    Exec ex = {&m->ar, m->pool};
    float *feats = arena_f(&m->ar, (size_t)t * BINS), *enc;
    fbank_frames(pcm, n, 0, 0, t, feats, &ex);
    const int te = encode_full(m, feats, t, lang, &enc);
    if (te > m->enc_cap) {
        bl_aligned_free(m->enc);
        m->enc = bl_aligned((size_t)te * m->enc_dim * sizeof(float));
        m->enc_cap = te;
    }
    if (te) memcpy(m->enc, enc, (size_t)te * m->enc_dim * sizeof(float));
    m->enc_t = te;
    m->enc_lang = lang;
    arena_reset(&m->ar, mk);
    return te;
}
int asr_search(AsrModel *m, int beam, const AsrBias *bias, float quiet, const AsrToken **out) {
    m->ntoks = 0;
    if (m->enc_t) beam_search(m, m->enc, m->enc_t, m->enc_lang, beam, bias, quiet);
    if (cancelled(m)) m->ntoks = 0;
    *out = m->toks;
    return m->ntoks;
}
float asr_head(AsrModel *m) { return m->enc_t ? head_prob(m, m->enc, m->enc_t, m->enc_lang) : -1.0f; }

struct AsrStream {
    AsrModel *m;
    int lang;
    float *audio, *feats;
    int audio0, na, cap_a; /* samples from audio0 on */
    int feat0, nfeat, cap_f, chunks;
    EncState enc;
    Dec dec;
};

AsrStream *asr_stream_new(AsrModel *m, int lang) {
    if (lang < 0 || lang >= m->n_langs) return NULL;
    AsrStream *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    s->m = m;
    s->lang = lang;
    enc_state_init(m, &s->enc);
    dec_init(m, &s->dec, lang);
    return s;
}
void asr_stream_free(AsrStream *s) {
    if (!s) return;
    enc_state_free(s->m, &s->enc);
    dec_free(&s->dec);
    free(s->audio);
    free(s->feats);
    free(s);
}
static float *grow(float *p, int *cap, int need) {
    if (need <= *cap) return p;
    *cap = BL_MAX(need, *cap * 2);
    p = realloc(p, (size_t)*cap * sizeof *p);
    if (!p) abort();
    return p;
}
int asr_stream_accept(AsrStream *s, const float *pcm, int n, const AsrToken **out) {
    AsrModel *m = s->m;
    Pool *const pool = m->pool;
    m->pool = NULL; /* a chunk's steps are too short to be worth waking other threads for */
    Exec ex = {&m->ar, NULL};
    m->ntoks = 0;
    s->audio = grow(s->audio, &s->cap_a, s->na + n);
    memcpy(s->audio + s->na, pcm, (size_t)n * sizeof(float));
    s->na += n;
    const int ready = fbank_num_ready(s->audio0 + s->na), have = s->nfeat - s->feat0;
    if (ready > s->nfeat) {
        s->feats = grow(s->feats, &s->cap_f, (have + ready - s->nfeat) * BINS);
        fbank_frames(s->audio, s->na, s->audio0, s->nfeat, ready, s->feats + (size_t)have * BINS, &ex);
        s->nfeat = ready;
    }
    const int win = stream_window(m), step = 2 * m->chunk;
    for (; s->chunks * step + win <= s->nfeat && !cancelled(m); s->chunks++) {
        const ArenaMark mk = arena_mark(&m->ar);
        float *enc;
        const int te = encode_chunk(m, &s->enc, s->feats + (size_t)(s->chunks * step - s->feat0) * BINS, s->lang, &enc);
        greedy(m, enc, te, &s->dec, s->chunks * m->chunk / 2);
        arena_reset(&m->ar, mk);
    }
    /* keep only what later frames and chunks read */
    const int f0 = s->chunks * step;
    if (f0 > s->feat0) {
        memmove(s->feats, s->feats + (size_t)(f0 - s->feat0) * BINS, (size_t)(s->nfeat - f0) * BINS * sizeof(float));
        s->feat0 = f0;
    }
    const int a0 = s->nfeat * 160 - 120;
    if (a0 > s->audio0) {
        s->na -= a0 - s->audio0;
        memmove(s->audio, s->audio + (a0 - s->audio0), (size_t)s->na * sizeof(float));
        s->audio0 = a0;
    }
    m->pool = pool;
    *out = m->toks;
    return m->ntoks;
}
