// JNI bridge between app.hopline.audio.DenoiseNative and RNNoise.
// RNNoise works on 10 ms frames at 48 kHz, as floats on the 16-bit sample scale; one call here
// cleans a 20 ms capture frame in place as two such frames.

#include <jni.h>
#include <stdint.h>
#include <rnnoise.h>

#define CAPTURE_FRAME_SAMPLES 960

static DenoiseState *as_state(jlong handle) { return (DenoiseState *) (intptr_t) handle; }

static short to_short(float v) {
    if (v > 32767.0f) return 32767;
    if (v < -32768.0f) return -32768;
    return (short) v;
}

JNIEXPORT jlong JNICALL
Java_app_hopline_audio_DenoiseNative_create(JNIEnv *env, jobject self) {
    (void) env;
    (void) self;
    if (rnnoise_get_frame_size() * 2 != CAPTURE_FRAME_SAMPLES) return 0;
    return (jlong) (intptr_t) rnnoise_create(NULL);
}

// Returns the larger of the two voice probabilities (0 to 1), or -1 for a wrong frame size.
JNIEXPORT jfloat JNICALL
Java_app_hopline_audio_DenoiseNative_process(JNIEnv *env, jobject self, jlong handle, jshortArray pcm) {
    (void) self;
    if ((*env)->GetArrayLength(env, pcm) != CAPTURE_FRAME_SAMPLES) return -1.0f;
    short samples[CAPTURE_FRAME_SAMPLES];
    float in[CAPTURE_FRAME_SAMPLES / 2];
    float out[CAPTURE_FRAME_SAMPLES / 2];
    (*env)->GetShortArrayRegion(env, pcm, 0, CAPTURE_FRAME_SAMPLES, samples);
    float voice = 0.0f;
    for (int half = 0; half < 2; half++) {
        short *frame = samples + half * (CAPTURE_FRAME_SAMPLES / 2);
        for (int i = 0; i < CAPTURE_FRAME_SAMPLES / 2; i++) in[i] = frame[i];
        float p = rnnoise_process_frame(as_state(handle), out, in);
        if (p > voice) voice = p;
        for (int i = 0; i < CAPTURE_FRAME_SAMPLES / 2; i++) frame[i] = to_short(out[i]);
    }
    (*env)->SetShortArrayRegion(env, pcm, 0, CAPTURE_FRAME_SAMPLES, samples);
    return voice;
}

JNIEXPORT void JNICALL
Java_app_hopline_audio_DenoiseNative_destroy(JNIEnv *env, jobject self, jlong handle) {
    (void) env;
    (void) self;
    if (handle != 0) rnnoise_destroy(as_state(handle));
}
