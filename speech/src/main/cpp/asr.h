/* Public C API of the speech engine: numerics only. Sessions, sentence logic and text live in Kotlin.
 * One caller thread per model at a time. Audio is mono 16 kHz float in [-1, 1]. */
#ifndef BL_ASR_H
#define BL_ASR_H
#include <stddef.h>
#include <stdint.h>

typedef struct AsrModel AsrModel;
typedef struct AsrStream AsrStream;
typedef struct Vad Vad;
typedef struct VadState VadState;
typedef struct { int32_t id, frame; float logp; } AsrToken; /* frame: 40 ms */

/* Hotword automaton, built by the caller: `next` lists edges per node (first..first+count), with failure links. */
typedef struct {
    int nodes;
    const int32_t *first, *count, *fail; /* per node */
    const float *pending, *output;       /* per node */
    const int32_t *edge_token, *edge_node; /* edges, sorted by token within a node */
} AsrBias;

AsrModel *asr_load(const char *path, int threads, char *err, size_t err_len);
void asr_free(AsrModel *m);
int asr_lang_count(const AsrModel *m);
int asr_piece_count(const AsrModel *m);
const char *asr_piece(const AsrModel *m, int i);
/* text settings of the file, e.g. "lang.0", "lang.0.full_stop", "vad_on"; NULL when absent */
const char *asr_text(const AsrModel *m, const char *key);
int asr_chunk_ms(const AsrModel *m);
int asr_has_head(const AsrModel *m);
/* token ids language `lang` may write; returns the count, *ids stays owned by the model */
int asr_lang_ids(const AsrModel *m, int lang, const int32_t **ids);
/* a non-zero *flag makes running calls return early with no tokens; NULL: never */
void asr_set_cancel(AsrModel *m, const volatile int32_t *flag);

/* Full-context pass in two steps, so one encoder run can serve both the end-of-turn head and the search.
 * asr_encode returns the number of 40 ms output frames (0: too short or cancelled) and keeps them in the model. */
int asr_encode(AsrModel *m, const float *pcm, int n, int lang);
/* Decodes what asr_encode kept: beam search, or greedy for beam 1. *out is owned by the model until its next call.
 * quiet: how much likelier (nats) than any text it must be that nothing was said before nothing is written. */
int asr_search(AsrModel *m, int beam, const AsrBias *bias, float quiet, const AsrToken **out);
/* P(the speaker has finished) for what asr_encode kept, or -1 without the head. */
float asr_head(AsrModel *m);

AsrStream *asr_stream_new(AsrModel *m, int lang);
int asr_stream_accept(AsrStream *s, const float *pcm, int n, const AsrToken **out);
void asr_stream_free(AsrStream *s);

Vad *vad_load(const uint8_t *onnx, size_t len, char *err, size_t err_len);
void vad_free(Vad *v);
VadState *vad_state_new(void);
void vad_state_free(VadState *s);
float vad_chunk(const Vad *v, VadState *s, const float *pcm512);

/* Which language is spoken: probabilities for speech-only audio (its first 30 s). Not thread safe. */
typedef struct Lid Lid;
Lid *lid_load(const uint8_t *data, size_t len, int threads, char *err, size_t err_len);
void lid_free(Lid *l);
int lid_count(const Lid *l);
/* "uk,ru": the code, then its close languages */
const char *lid_language(const Lid *l, int i);
void lid_predict(Lid *l, const float *pcm, int n, float *probs);
#endif
