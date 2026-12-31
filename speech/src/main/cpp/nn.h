/* Internals shared by the encoder and the decoder. */
#ifndef BL_NN_H
#define BL_NN_H
#include "asr.h"
#include "common.h"
#include "fbank.h"
#include "tzf.h"

#define MAX_DIM 1024
#define MAX_TASKS 16
#define HEAD_K 50
#define FW 19 /* frequency width after the front end's convolutions */
#define C3 128

typedef struct { float *bias, scale; int d; } BiasNorm;
typedef struct { Linear in, out; } Ff;
typedef struct { Linear in, pos; int heads, qd, pd; } AttnWeights;
typedef struct { Linear in, out; int heads; } SelfAttn;
typedef struct { Linear in, out; int hid; } Nonlin;
typedef struct { Linear in, out; float *causal_w, *causal_b, *chunk_w, *chunk_b, *scale; int d, k; } Conv;
typedef struct {
    AttnWeights attn;
    Ff ff[3];
    Nonlin nonlin;
    SelfAttn sa[2];
    Conv conv[2];
    BiasNorm norm;
    float *bypass, *bypass_mid;
} Layer;
typedef struct { float *key, *nonlin, *val[2], *conv[2]; } LayerState;
typedef struct { Layer *layers; int n, d, ds; float *down, *combine; } Stack;
typedef struct { Linear c0, c1, c2, pw1, pw2, out; float *dw_w, *dw_b; BiasNorm norm; } Embed;
typedef struct { Linear e, att, d, out0, out2; float *pos; int on; } Head;
typedef struct { Linear ih, hh, proj; float gate; int hidden; } Lstm;
typedef struct { Linear out; int32_t *ids; int n; } LangOut;

#define IH_CACHE 96
struct AsrModel {
    Tzf file; /* settings and pieces; its weights are dropped after loading */
    Arena ar, task_ar[MAX_TASKS];
    Pool *pool;
    const volatile int32_t *cancel;
    int left, chunk, context, n_langs, pos_dim, d0, enc_dim;
    Embed embed;
    Stack *stacks;
    int ns;
    float *out_down;
    int out_ds;
    float *lang_vec, *lang_dec;
    /* decoder */
    int dec_dim, jd, vocab, emb_rows;
    int8_t *emb_q;
    float *emb_s, *emb_f, *dec_conv;
    Linear j_enc, j_dec, dur;
    int has_dur;
    LangOut *langs;
    Lstm lstm;
    Head head;
    /* products of the LSTM input matrix by token */
    int32_t ih_id[IH_CACHE];
    float *ih_rows;
    int ih_next;
    /* what asr_encode kept */
    float *enc;
    int enc_t, enc_cap, enc_lang;
    AsrToken *toks;
    int ntoks, cap_toks;
};

static inline int cancelled(const AsrModel *m) { return m->cancel && *m->cancel; }

/* calls f(ctx, r0, r1, ex) over 0..t in pieces of at most `grain` rows, on several threads when `work` is worth it */
typedef void (*RowsFn)(void *ctx, int r0, int r1, Exec *ex);
void rows_run(AsrModel *m, int t, int grain, double work, RowsFn f, void *ctx);

/* encoder.c */
void encoder_load(AsrModel *m, Tzf *f);
void encoder_free(AsrModel *m);
/* features (t x 80) -> *out (frames x enc_dim, in the arena); returns the frames */
int encode_full(AsrModel *m, const float *feats, int t, int lang, float **out);
typedef struct { LayerState **st; float *embed_cache; int processed; } EncState;
void enc_state_init(AsrModel *m, EncState *s);
void enc_state_free(AsrModel *m, EncState *s);
int stream_window(const AsrModel *m);
int encode_chunk(AsrModel *m, EncState *s, const float *feats, int lang, float **out);

/* decoder.c */
void decoder_load(AsrModel *m, Tzf *f);
void decoder_free(AsrModel *m);
typedef struct { int32_t *ctx; float *out, *h, *c; int lang, skip, run; } Dec;
void dec_init(AsrModel *m, Dec *d, int lang);
void dec_free(Dec *d);
void greedy(AsrModel *m, const float *enc, int t, Dec *d, int frame0); /* appends to m->toks */
void beam_search(AsrModel *m, const float *enc, int t, int lang, int beam, const AsrBias *b, float quiet);
float head_prob(AsrModel *m, const float *enc, int t, int lang);
void push_token(AsrModel *m, AsrToken t);
#endif
