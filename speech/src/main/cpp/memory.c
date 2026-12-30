#include "common.h"

static void oom(void) { abort(); }

void *bl_aligned(size_t bytes) {
    /* the raw pointer is kept just before the aligned block (works on every libc) */
    char *raw = malloc(bytes + BL_ALIGN + sizeof(void *));
    if (raw == NULL) oom();
    uintptr_t p = ((uintptr_t)raw + sizeof(void *) + BL_ALIGN - 1) & ~(uintptr_t)(BL_ALIGN - 1);
    ((void **)p)[-1] = raw;
    memset((void *)p, 0, bytes);
    return (void *)p;
}

void bl_aligned_free(void *p) {
    if (p != NULL) free(((void **)p)[-1]);
}

struct ArenaBlock { ArenaBlock *next, *prev; size_t cap, used; char *data; };

static ArenaBlock *block_new(size_t cap) {
    ArenaBlock *b = calloc(1, sizeof *b);
    if (b == NULL) oom();
    b->cap = cap;
    b->data = bl_aligned(cap);
    return b;
}

void *arena_alloc(Arena *a, size_t bytes) {
    bytes = (bytes + BL_ALIGN - 1) & ~(size_t)(BL_ALIGN - 1);
    if (a->head == NULL) a->head = block_new(BL_MAX(bytes, (size_t)1 << 22));
    ArenaBlock *b = a->head;
    while (b->used + bytes > b->cap) {
        if (b->next == NULL || b->next->cap < bytes) {
            ArenaBlock *n = block_new(BL_MAX(bytes, b->cap * 3 / 2));
            n->prev = b;
            n->next = b->next;
            if (b->next) b->next->prev = n;
            b->next = n;
        }
        b = b->next;
        b->used = 0;
        a->head = b;
    }
    void *p = b->data + b->used;
    b->used += bytes;
    return p;
}

float *arena_f(Arena *a, size_t n) { return arena_alloc(a, n * sizeof(float)); }
float *arena_fz(Arena *a, size_t n) { return memset(arena_f(a, n), 0, n * sizeof(float)); }

ArenaMark arena_mark(Arena *a) {
    if (a->head == NULL) a->head = block_new((size_t)1 << 22);
    return (ArenaMark){a->head, a->head->used};
}
void arena_reset(Arena *a, ArenaMark m) {
    a->head = m.block;
    a->head->used = m.used;
}
void arena_free(Arena *a) {
    ArenaBlock *b = a->head;
    if (b == NULL) return;
    while (b->prev) b = b->prev;
    while (b) {
        ArenaBlock *n = b->next;
        bl_aligned_free(b->data);
        free(b);
        b = n;
    }
    a->head = NULL;
}
