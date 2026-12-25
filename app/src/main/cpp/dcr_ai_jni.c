/* Мост между DcrAiVoice.java и нейросетевым голосом (DCRNeuralVC + DCRAIVoiceCore из iOS-версии). */
#include <fcntl.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "DCRAIVoiceCore.h"
#include "DCRAIVoiceData.h"
#include "DCRNeuralVC.h"

typedef struct {
    void *map;
    size_t len;
    DCRNvc *nvc;
    DCRAIVCore *core;
} Ai;

static void ai_free(Ai *a) {
    if (!a) return;
    if (a->core) dcr_aiv_destroy(a->core);
    if (a->nvc) dcr_nvc_destroy(a->nvc);
    if (a->map) munmap(a->map, a->len);
    free(a);
}

#define FN(name) Java_com_dcr_hook_DcrAiVoice_##name

/* >0 — готово; иначе в err[0] лежит причина. */
JNIEXPORT jlong JNICALL FN(nLoad)(JNIEnv *env, jclass cl, jstring path, jobjectArray err) {
    (void)cl;
    char msg[256] = "";
    Ai *a = calloc(1, sizeof *a);
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    int fd = p ? open(p, O_RDONLY | O_CLOEXEC) : -1;
    if (p) (*env)->ReleaseStringUTFChars(env, path, p);
    struct stat st;
    if (a && fd >= 0 && fstat(fd, &st) == 0 && st.st_size > 0) {
        a->len = (size_t)st.st_size;
        a->map = mmap(NULL, a->len, PROT_READ, MAP_PRIVATE, fd, 0);
        if (a->map == MAP_FAILED) a->map = NULL;
    }
    if (fd >= 0) close(fd);
    if (a && a->map) {
        madvise(a->map, a->len, MADV_WILLNEED);
        a->nvc = dcr_nvc_create(a->map, a->len, msg, sizeof msg);
    } else {
        snprintf(msg, sizeof msg, "не открыть файл модели");
    }
    if (a && a->nvc) {
        DCRAIVEngine e;
        dcr_aiv_engine_from_nvc(&e, a->nvc);
        a->core = dcr_aiv_create(&e);
        if (!a->core) snprintf(msg, sizeof msg, "не запустился поток нейросети");
    }
    if (a && a->core) return (jlong)(intptr_t)a;
    ai_free(a);
    jstring s = (*env)->NewStringUTF(env, msg);
    if (s) (*env)->SetObjectArrayElement(env, err, 0, s);
    return 0;
}

JNIEXPORT void JNICALL FN(nFree)(JNIEnv *env, jclass cl, jlong h) {
    (void)env; (void)cl;
    ai_free((Ai *)(intptr_t)h);
}

JNIEXPORT void JNICALL FN(nVoice)(JNIEnv *env, jclass cl, jlong h, jint i) {
    (void)env; (void)cl;
    if (h && i >= 0 && i < DCR_AI_VOICE_COUNT) dcr_aiv_set_voice(((Ai *)(intptr_t)h)->core, kDCRAIVoices[i].spk, kDCRAIVoices[i].gain);
}

JNIEXPORT void JNICALL FN(nOptions)(JNIEnv *env, jclass cl, jlong h, jboolean saver, jboolean clarity) {
    (void)env; (void)cl;
    if (!h) return;
    dcr_aiv_set_battery_saver(((Ai *)(intptr_t)h)->core, saver);
    dcr_aiv_set_clarity(((Ai *)(intptr_t)h)->core, clarity);
}

/* Поток микрофона: mono[0..n) заменяется новым голосом. */
JNIEXPORT void JNICALL FN(nRender)(JNIEnv *env, jclass cl, jlong h, jfloatArray mono, jint n, jint rate) {
    (void)cl;
    if (!h || n <= 0 || n > (*env)->GetArrayLength(env, mono)) return;
    float buf[1024];
    for (jint off = 0; off < n;) {
        jint k = n - off > 1024 ? 1024 : n - off;
        (*env)->GetFloatArrayRegion(env, mono, off, k, buf);
        dcr_aiv_render(((Ai *)(intptr_t)h)->core, buf, (uint32_t)k, rate);
        (*env)->SetFloatArrayRegion(env, mono, off, k, buf);
        off += k;
    }
}

/* {состояние, фраз, задержка мс, нагрузка, опоздания мс, обработано с, услышано с, сбросов} */
JNIEXPORT void JNICALL FN(nStats)(JNIEnv *env, jclass cl, jlong h, jdoubleArray out) {
    (void)cl;
    if (!h) return;
    DCRAIVStats s;
    dcr_aiv_get_stats(((Ai *)(intptr_t)h)->core, &s);
    jdouble v[8] = {s.state, (double)s.sessions, s.delay_ms, s.rtf, s.late_ms, s.converted_seconds, s.heard_seconds, (double)s.overruns};
    (*env)->SetDoubleArrayRegion(env, out, 0, 8, v);
}
