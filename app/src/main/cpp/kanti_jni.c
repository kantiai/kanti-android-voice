/* The bridge between the app and Kanti Tiny. Copyright 2026 Kanti AI, Apache-2.0.
 *
 * The engine keeps its working memory in static buffers, so one sentence is made at a time (g_lock).
 * Every sentence has a number. kanti_stop(n) ends the sentence with that number and all older ones: the engine asks
 * kanti_poll() at each audio callback and leaves with longjmp. That is safe because Tiny takes no locks and refills every buffer again at the start of the next sentence. */
#include <jni.h>
#include <pthread.h>
#include <setjmp.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "kt.h"
#include "g2p.h"
#include "sonic.h"

#define SEED 0x5EED1234u        /* the seed of the reference samples */
#define FN(ret, name) JNIEXPORT ret JNICALL Java_com_kantiai_voice_Engine_##name

int second_load(const void *, size_t);
int second_say(const char *, uint32_t, kt_sink, void *);

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static atomic_long g_stopped;
static long g_job;
static jmp_buf g_leave;
static int g_ready;

typedef struct { int16_t *p; size_t n, cap; } pcm_t;
static pcm_t g_out;             /* keeps its size between sentences */

void kanti_poll(void) {
    if (g_job && atomic_load_explicit(&g_stopped, memory_order_relaxed) >= g_job) longjmp(g_leave, 1);
}

static void sink(const int16_t *pcm, int n, void *user) {
    (void)user;
    kanti_poll();
    if (g_out.n + (size_t)n > g_out.cap) {
        const size_t cap = (g_out.cap ? g_out.cap : 240000) * 2;
        int16_t *p = realloc(g_out.p, cap * sizeof *p);
        if (!p) longjmp(g_leave, 2);
        g_out.p = p; g_out.cap = cap;
    }
    memcpy(g_out.p + g_out.n, pcm, (size_t)n * sizeof *pcm);
    g_out.n += (size_t)n;
}

FN(void, load)(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    pthread_mutex_lock(&g_lock);
    if (!g_ready) {
        kt_init();
        g_ready = 1;
    }
    pthread_mutex_unlock(&g_lock);
}

/* UTF-8 with a zero at the end. Returns 24 kHz samples, an empty array when there is nothing
 * to say, or null when the sentence was stopped. */
FN(jshortArray, make)(JNIEnv *env, jclass c, jbyteArray text, jlong job, jboolean second) {
    (void)c;
    const jsize n = (*env)->GetArrayLength(env, text);
    char *s = malloc((size_t)n + 1);
    if (!s) return NULL;
    (*env)->GetByteArrayRegion(env, text, 0, n, (jbyte *)s); s[n] = 0;
    pthread_mutex_lock(&g_lock);
    jshortArray out = NULL;
    g_out.n = 0; g_job = (long)job;
    const int left = setjmp(g_leave);
    if (!left) {
        kanti_poll();
        if (g_ready) (second ? second_say : kt_say)(s, SEED, sink, NULL);
    }
    g_job = 0;
    if (!left && g_ready && (out = (*env)->NewShortArray(env, (jsize)g_out.n)) != NULL && g_out.n)
        (*env)->SetShortArrayRegion(env, out, 0, (jsize)g_out.n, g_out.p);
    pthread_mutex_unlock(&g_lock);
    free(s);
    return out;
}

/* No g_lock here. Kotlin serializes writers and holds a read lease across
 * all the lines of a sentence. The updater never writes the speaking bank. */
FN(jboolean, prepare)(JNIEnv *env, jclass c, jbyteArray file, jboolean second) {
    (void)c;
    jsize n = file ? (*env)->GetArrayLength(env, file) : 0;
    jbyte *p = file ? (*env)->GetByteArrayElements(env, file, NULL) : NULL;
    if (file && !p) return JNI_FALSE;
    int result = (second ? second_load : kt_load)(p, (size_t)n);
    if (p) (*env)->ReleaseByteArrayElements(env, file, p, JNI_ABORT);
    return result == 0;
}

#define TRIAL_MAX (24000 * 10)
static void collect(const int16_t *p, int n, void *user) {
    pcm_t *buf = user;
    if (buf->n + (size_t)n <= buf->cap)
        memcpy(buf->p + buf->n, p, (size_t)n * sizeof *p);
    buf->n += (size_t)n;
}

FN(jbyteArray, trial)(JNIEnv *env, jclass c, jboolean second) {
    (void)c;
    pcm_t buf = {malloc(TRIAL_MAX * sizeof(int16_t)), 0, TRIAL_MAX};
    if (!buf.p) return NULL;
    int n = (second ? second_say : kt_say)("Hello, Kanti.", 1, collect, &buf);
    jbyteArray out = NULL;
    if (n > 0 && (size_t)n == buf.n && buf.n <= buf.cap) {
        out = (*env)->NewByteArray(env, 2*n);
        if (out) (*env)->SetByteArrayRegion(env, out, 0, 2*n, (jbyte *)buf.p);
    }
    free(buf.p);
    return out;
}

FN(void, halt)(JNIEnv *env, jclass c, jlong job) {
    (void)env; (void)c;
    long now = atomic_load(&g_stopped);
    while (now < (long)job && !atomic_compare_exchange_weak(&g_stopped, &now, (long)job)) {}
}

/* ---- speed and pitch, with the Sonic library ---- */
FN(jlong, sonicOpen)(JNIEnv *env, jclass c, jint rate) { (void)env; (void)c; return (jlong)(intptr_t)sonicCreateStream(rate, 1); }
FN(void, sonicClose)(JNIEnv *env, jclass c, jlong s) { (void)env; (void)c; sonicDestroyStream((sonicStream)(intptr_t)s); }
FN(void, sonicSet)(JNIEnv *env, jclass c, jlong s, jfloat speed, jfloat pitch) {
    (void)env; (void)c;
    sonicSetSpeed((sonicStream)(intptr_t)s, speed); sonicSetPitch((sonicStream)(intptr_t)s, pitch);
}
/* n samples from at go in, everything that is ready comes out. last: also what is still inside. */
FN(jshortArray, sonicPut)(JNIEnv *env, jclass c, jlong h, jshortArray in, jint at, jint n, jboolean last) {
    (void)c;
    sonicStream s = (sonicStream)(intptr_t)h;
    int ok = 1;
    if (n > 0) {
        jshort *p = (*env)->GetShortArrayElements(env, in, NULL);
        if (!p) return NULL;
        ok = sonicWriteShortToStream(s, p + at, n);
        (*env)->ReleaseShortArrayElements(env, in, p, JNI_ABORT);
    }
    if (ok && last) ok = sonicFlushStream(s);
    if (!ok) return NULL;
    const int ready = sonicSamplesAvailable(s);
    jshortArray out = (*env)->NewShortArray(env, ready);
    if (!out || !ready) return out;
    jshort *q = (*env)->GetShortArrayElements(env, out, NULL);
    if (!q) return NULL;
    sonicReadShortFromStream(s, q, ready);
    (*env)->ReleaseShortArrayElements(env, out, q, 0);
    return out;
}
