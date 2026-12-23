#include <android/log.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "opus.h"
#include "sonic.h"

typedef struct {
    OpusDecoder *decoder;
    int sample_rate;
} PaySpeakOpusHandle;

static uint16_t read_u16_le(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static int is_valid_opus_sr(int sr) {
    return sr == 8000 || sr == 12000 || sr == 16000 || sr == 24000 || sr == 48000;
}

JNIEXPORT jlong JNICALL
Java_com_pp_payspeak_core_speech_voicepack_OpusNativeDecoder_nativeCreateDecoder(
    JNIEnv *env, jclass clazz, jint sample_rate_hz) {
    (void)env;
    (void)clazz;
    if (!is_valid_opus_sr(sample_rate_hz)) {
        return 0L;
    }
    int err = OPUS_OK;
    OpusDecoder *dec = opus_decoder_create(sample_rate_hz, 1, &err);
    if (err != OPUS_OK || dec == NULL) {
        return 0L;
    }
    PaySpeakOpusHandle *h = (PaySpeakOpusHandle *)malloc(sizeof(PaySpeakOpusHandle));
    if (h == NULL) {
        opus_decoder_destroy(dec);
        return 0L;
    }
    h->decoder = dec;
    h->sample_rate = sample_rate_hz;
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL
Java_com_pp_payspeak_core_speech_voicepack_OpusNativeDecoder_nativeDestroyDecoder(
    JNIEnv *env, jclass clazz, jlong handle_ptr) {
    (void)env;
    (void)clazz;
    if (handle_ptr == 0L) return;
    PaySpeakOpusHandle *h = (PaySpeakOpusHandle *)(intptr_t)handle_ptr;
    if (h->decoder != NULL) {
        opus_decoder_destroy(h->decoder);
    }
    free(h);
}

JNIEXPORT jshortArray JNICALL
Java_com_pp_payspeak_core_speech_voicepack_OpusNativeDecoder_nativeDecodeClip(
    JNIEnv *env, jclass clazz, jlong handle_ptr,
    jbyteArray clip_bytes, jint offset, jint length, jint expected_samples_24k) {
    (void)clazz;
    if (handle_ptr == 0L || clip_bytes == NULL || offset < 0 || length < 4) {
        return NULL;
    }
    PaySpeakOpusHandle *h = (PaySpeakOpusHandle *)(intptr_t)handle_ptr;
    const jsize arr_len = (*env)->GetArrayLength(env, clip_bytes);
    if (offset + length > arr_len) {
        return NULL;
    }

    jbyte *raw = (*env)->GetByteArrayElements(env, clip_bytes, NULL);
    if (raw == NULL) {
        return NULL;
    }
    const uint8_t *p = (const uint8_t *)(raw + offset);
    const uint8_t *end = p + length;

    uint16_t pre_skip_24k = read_u16_le(p);
    p += 2;

    // Reset state between independent clips so no cross-clip filter bleed occurs
    opus_decoder_ctl(h->decoder, OPUS_RESET_STATE);

    const int max_frame_samples = (h->sample_rate * 120) / 1000; // Opus max 120 ms
    const int scale_num = h->sample_rate;
    const int pre_skip_out = (int)(((int64_t)pre_skip_24k * scale_num) / 24000);
    const int64_t max_clip_samples = (int64_t)h->sample_rate * 45;
    const int64_t target_out_64 = expected_samples_24k > 0
        ? (((int64_t)expected_samples_24k * scale_num) / 24000)
        : 0;
    const int target_out = (int)(target_out_64 > max_clip_samples ? max_clip_samples : target_out_64);

    int cap = (target_out > 0 ? target_out : h->sample_rate * 2) + pre_skip_out + max_frame_samples;
    if (cap > (int)max_clip_samples) cap = (int)max_clip_samples; // hard safety cap: 45 s per clip
    int16_t *out_buf = (int16_t *)malloc((size_t)cap * sizeof(int16_t));
    int16_t *frame_buf = (int16_t *)malloc((size_t)max_frame_samples * sizeof(int16_t));
    if (out_buf == NULL || frame_buf == NULL) {
        free(out_buf);
        free(frame_buf);
        (*env)->ReleaseByteArrayElements(env, clip_bytes, raw, JNI_ABORT);
        return NULL;
    }

    int written = 0;
    int decode_ok = 1;
    while (p + 2 <= end) {
        uint16_t pkt_len = read_u16_le(p);
        p += 2;
        if (pkt_len == 0 || p + pkt_len > end) {
            decode_ok = 0;
            break;
        }
        int decoded = opus_decode(h->decoder, p, (opus_int32)pkt_len, frame_buf, max_frame_samples, 0);
        p += pkt_len;
        if (decoded < 0) {
            decode_ok = 0;
            break;
        }
        if (written + decoded > cap) {
            int new_cap = cap * 2;
            if (new_cap > h->sample_rate * 60) {
                decode_ok = 0;
                break;
            }
            int16_t *grown = (int16_t *)realloc(out_buf, (size_t)new_cap * sizeof(int16_t));
            if (grown == NULL) {
                decode_ok = 0;
                break;
            }
            out_buf = grown;
            cap = new_cap;
        }
        memcpy(out_buf + written, frame_buf, (size_t)decoded * sizeof(int16_t));
        written += decoded;
    }

    free(frame_buf);
    (*env)->ReleaseByteArrayElements(env, clip_bytes, raw, JNI_ABORT);

    if (!decode_ok || written <= pre_skip_out) {
        free(out_buf);
        return NULL;
    }

    int start = pre_skip_out;
    int avail = written - start;
    int final_len = (target_out > 0 && target_out < avail) ? target_out : avail;
    if (final_len <= 0) {
        free(out_buf);
        return NULL;
    }

    jshortArray res = (*env)->NewShortArray(env, final_len);
    if (res != NULL) {
        (*env)->SetShortArrayRegion(env, res, 0, final_len, out_buf + start);
    }
    free(out_buf);
    return res;
}

JNIEXPORT jshortArray JNICALL
Java_com_pp_payspeak_core_speech_voicepack_OpusNativeDecoder_nativeTimeStretch(
    JNIEnv *env, jclass clazz, jshortArray pcm, jint sample_rate_hz, jfloat speed) {
    (void)clazz;
    if (pcm == NULL || sample_rate_hz <= 0) return pcm;
    if (speed > 0.98f && speed < 1.02f) return pcm;
    if (speed < 0.5f) speed = 0.5f;
    if (speed > 2.0f) speed = 2.0f;

    jsize in_len = (*env)->GetArrayLength(env, pcm);
    if (in_len == 0) return pcm;

    jshort *in_samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (in_samples == NULL) return pcm;

    sonicStream st = sonicCreateStream(sample_rate_hz, 1);
    if (st == NULL) {
        __android_log_print(ANDROID_LOG_WARN, "PaySpeakSonic", "sonicCreateStream failed sr=%d", sample_rate_hz);
        (*env)->ReleaseShortArrayElements(env, pcm, in_samples, JNI_ABORT);
        return pcm;
    }
    sonicSetSpeed(st, speed);
    sonicSetPitch(st, 1.0f);
    sonicSetRate(st, 1.0f);
    sonicSetQuality(st, 1);

    sonicWriteShortToStream(st, in_samples, in_len);
    sonicFlushStream(st);
    (*env)->ReleaseShortArrayElements(env, pcm, in_samples, JNI_ABORT);

    int out_est = (int)((float)in_len / speed) + sample_rate_hz / 4;
    if (out_est < 64) out_est = 64;
    short *out_buf = (short *)malloc((size_t)out_est * sizeof(short));
    if (out_buf == NULL) {
        __android_log_print(ANDROID_LOG_WARN, "PaySpeakSonic", "malloc failed out_est=%d", out_est);
        sonicDestroyStream(st);
        return pcm;
    }
    int total = 0;
    while (1) {
        int avail = sonicSamplesAvailable(st);
        if (avail <= 0) break;
        if (total + avail > out_est) {
            int new_est = total + avail + 4096;
            short *grown = (short *)realloc(out_buf, (size_t)new_est * sizeof(short));
            if (grown == NULL) break;
            out_buf = grown;
            out_est = new_est;
        }
        int got = sonicReadShortFromStream(st, out_buf + total, out_est - total);
        if (got <= 0) break;
        total += got;
    }
    sonicDestroyStream(st);

    if (total <= 0) {
        __android_log_print(ANDROID_LOG_WARN, "PaySpeakSonic", "empty output in_len=%d speed=%.2f", (int)in_len, speed);
        free(out_buf);
        return pcm;
    }
    jshortArray res = (*env)->NewShortArray(env, total);
    if (res != NULL) {
        (*env)->SetShortArrayRegion(env, res, 0, total, out_buf);
    }
    free(out_buf);
    return res;
}
