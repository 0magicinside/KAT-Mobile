// Offline file diagnostics only. All supported Android targets are little-endian.
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <math.h>

static inline double value(const uint8_t *p, int format) {
    switch (format) {
    case 0: return (int8_t)*p / 128.0;
    case 1: return (*p - 127.5) / 128.0;
    case 2: {
        int16_t v;
        memcpy(&v, p, sizeof(v));
        return v / 32768.0;
    }
    default: {
        float v;
        memcpy(&v, p, sizeof(v));
        return v;
    }
    }
}

// Bound the critical region to one 128 KiB block. No I/O or JNI calls while pinned.
JNIEXPORT jboolean JNICALL Java_app_katmobile_RecordingStats_read(
        JNIEnv *env, jobject self, jbyteArray bytes, jint pairs, jint format, jdoubleArray out) {
    (void)self;
    if (!bytes || !out || format < 0 || format > 3 || pairs < 1) return JNI_FALSE;
    int step = format < 2 ? 1 : format == 2 ? 2 : 4;
    if (pairs > 131072 / (2 * step) ||
        pairs * 2 * step > (*env)->GetArrayLength(env, bytes) ||
        (*env)->GetArrayLength(env, out) < 8) return JNI_FALSE;
    const double high[] = {127.0/128, 127.5/128, 32767.0/32768, 1.0};
    const double low = format == 1 ? -high[1] : -1;
    double s[] = {0,0,INFINITY,-INFINITY,INFINITY,-INFINITY,0,0};
    uint8_t *p = (*env)->GetPrimitiveArrayCritical(env, bytes, NULL);
    if (!p) return JNI_FALSE;
    for (int k = 0; k < pairs; ++k) {
        const uint8_t *a = p + k * 2 * step;
        double i = value(a, format), q = value(a + step, format);
        if (!isfinite(i) || !isfinite(q)) { ++s[7]; continue; }
        s[0] += i;
        s[1] += q;
        if (i < s[2]) s[2] = i;
        if (i > s[3]) s[3] = i;
        if (q < s[4]) s[4] = q;
        if (q > s[5]) s[5] = q;
        if (i <= low || i >= high[format] || q <= low || q >= high[format]) ++s[6];
    }
    (*env)->ReleasePrimitiveArrayCritical(env, bytes, p, JNI_ABORT);
    (*env)->SetDoubleArrayRegion(env, out, 0, 8, s);
    return JNI_TRUE;
}
