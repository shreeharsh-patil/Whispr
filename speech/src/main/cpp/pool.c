#include <pthread.h>
#include <stdatomic.h>

#include "common.h"

/* Workers spin briefly between steps (a layer issues many short ones), then sleep on a condition variable. */
#define SPIN 4000

struct Pool {
    int threads;
    pthread_t *ids;
    pthread_mutex_t mu;
    pthread_cond_t wake;
    atomic_uint gen;
    atomic_int next, done, sleeping, stop, active;
    int n;
    PoolTask task;
    void *ctx;
};

static inline void relax(void) {
#if defined(__aarch64__)
    __asm__ __volatile__("yield");
#elif defined(__x86_64__)
    __builtin_ia32_pause();
#endif
}

static void drain(Pool *p) {
    for (;;) {
        int i = atomic_fetch_add(&p->next, 1);
        if (i >= p->n) return;
        p->task(p->ctx, i);
        atomic_fetch_add(&p->done, 1);
    }
}

static void *worker(void *arg) {
    Pool *p = arg;
    unsigned seen = 0;
    for (;;) {
        int spun = 0;
        while (atomic_load(&p->gen) == seen && !atomic_load(&p->stop)) {
            if (++spun < SPIN) { relax(); continue; }
            pthread_mutex_lock(&p->mu);
            atomic_fetch_add(&p->sleeping, 1);
            while (atomic_load(&p->gen) == seen && !atomic_load(&p->stop)) pthread_cond_wait(&p->wake, &p->mu);
            atomic_fetch_sub(&p->sleeping, 1);
            pthread_mutex_unlock(&p->mu);
        }
        if (atomic_load(&p->stop)) return NULL;
        seen = atomic_load(&p->gen);
        drain(p);
        atomic_fetch_sub(&p->active, 1);
    }
}

Pool *pool_new(int threads) {
    if (threads <= 1) return NULL;
    Pool *p = calloc(1, sizeof *p);
    if (p == NULL) return NULL;
    p->ids = calloc((size_t)threads, sizeof *p->ids);
    pthread_mutex_init(&p->mu, NULL);
    pthread_cond_init(&p->wake, NULL);
    p->threads = 1;
    for (int i = 0; p->ids != NULL && i < threads - 1; i++) {
        if (pthread_create(&p->ids[i], NULL, worker, p) != 0) break;
        p->threads++;
    }
    return p;
}

int pool_threads(const Pool *p) { return p ? p->threads : 1; }

void pool_run(Pool *p, int n, PoolTask task, void *ctx) {
    if (p == NULL || p->threads == 1 || n <= 1) {
        for (int i = 0; i < n; i++) task(ctx, i);
        return;
    }
    p->n = n;
    p->task = task;
    p->ctx = ctx;
    atomic_store(&p->done, 0);
    atomic_store(&p->next, 0);
    atomic_store(&p->active, p->threads - 1);
    pthread_mutex_lock(&p->mu);
    atomic_fetch_add(&p->gen, 1);
    if (atomic_load(&p->sleeping) > 0) pthread_cond_broadcast(&p->wake);
    pthread_mutex_unlock(&p->mu);
    drain(p);
    /* every worker must leave this step before the next one may reuse its fields */
    while (atomic_load(&p->active) > 0) relax();
}

void pool_free(Pool *p) {
    if (p == NULL) return;
    pthread_mutex_lock(&p->mu);
    atomic_store(&p->stop, 1);
    pthread_cond_broadcast(&p->wake);
    pthread_mutex_unlock(&p->mu);
    for (int i = 0; i < p->threads - 1; i++) pthread_join(p->ids[i], NULL);
    pthread_cond_destroy(&p->wake);
    pthread_mutex_destroy(&p->mu);
    free(p->ids);
    free(p);
}
