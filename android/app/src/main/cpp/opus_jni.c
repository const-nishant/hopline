// JNI bridge between app.hopline.audio.OpusNative and libopus.
// Every function receives an opaque handle created by the matching *Create call.

#include <jni.h>
#include <stdint.h>
#include <opus.h>

#define SAMPLE_RATE 16000
#define CHANNELS 1
#define FRAME_SAMPLES 320
// Decoding straight to 48 kHz, the usual native output rate, lets Android use its low-latency
// output path; Opus decodes a 16 kHz stream at any of its supported rates.
#define PLAYBACK_RATE 48000
#define PLAYBACK_FRAME_SAMPLES 960
#define MAX_PACKET_BYTES 400

static OpusEncoder *as_encoder(jlong handle) { return (OpusEncoder *) (intptr_t) handle; }

static OpusDecoder *as_decoder(jlong handle) { return (OpusDecoder *) (intptr_t) handle; }

JNIEXPORT jlong JNICALL
Java_app_hopline_audio_OpusNative_encoderCreate(JNIEnv *env, jobject self, jint bitrate) {
    (void) env;
    (void) self;
    int err = OPUS_OK;
    OpusEncoder *enc = opus_encoder_create(SAMPLE_RATE, CHANNELS, OPUS_APPLICATION_VOIP, &err);
    if (err != OPUS_OK || enc == NULL) return 0;
    opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_encoder_ctl(enc, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(enc, OPUS_SET_PACKET_LOSS_PERC(10));
    opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(5));
    return (jlong) (intptr_t) enc;
}

JNIEXPORT jint JNICALL
Java_app_hopline_audio_OpusNative_encode(JNIEnv *env, jobject self, jlong handle, jshortArray pcm,
                                         jbyteArray out) {
    (void) self;
    opus_int16 samples[FRAME_SAMPLES];
    unsigned char packet[MAX_PACKET_BYTES];
    if ((*env)->GetArrayLength(env, pcm) != FRAME_SAMPLES) return OPUS_BAD_ARG;
    (*env)->GetShortArrayRegion(env, pcm, 0, FRAME_SAMPLES, samples);
    jint capacity = (*env)->GetArrayLength(env, out);
    if (capacity > MAX_PACKET_BYTES) capacity = MAX_PACKET_BYTES;
    int n = opus_encode(as_encoder(handle), samples, FRAME_SAMPLES, packet, capacity);
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) packet);
    return n;
}

JNIEXPORT jint JNICALL
Java_app_hopline_audio_OpusNative_encoderSetBitrate(JNIEnv *env, jobject self, jlong handle, jint bitrate) {
    (void) env;
    (void) self;
    return opus_encoder_ctl(as_encoder(handle), OPUS_SET_BITRATE(bitrate));
}

JNIEXPORT jint JNICALL
Java_app_hopline_audio_OpusNative_encoderSetLoss(JNIEnv *env, jobject self, jlong handle, jint percent) {
    (void) env;
    (void) self;
    return opus_encoder_ctl(as_encoder(handle), OPUS_SET_PACKET_LOSS_PERC(percent));
}

JNIEXPORT void JNICALL
Java_app_hopline_audio_OpusNative_encoderDestroy(JNIEnv *env, jobject self, jlong handle) {
    (void) env;
    (void) self;
    opus_encoder_destroy(as_encoder(handle));
}

JNIEXPORT jlong JNICALL
Java_app_hopline_audio_OpusNative_decoderCreate(JNIEnv *env, jobject self) {
    (void) env;
    (void) self;
    int err = OPUS_OK;
    OpusDecoder *dec = opus_decoder_create(PLAYBACK_RATE, CHANNELS, &err);
    if (err != OPUS_OK || dec == NULL) return 0;
    return (jlong) (intptr_t) dec;
}

// packet == NULL runs packet-loss concealment; fec != 0 decodes the previous frame from the
// in-band FEC data carried by packet.
JNIEXPORT jint JNICALL
Java_app_hopline_audio_OpusNative_decode(JNIEnv *env, jobject self, jlong handle, jbyteArray packet,
                                         jboolean fec, jshortArray out) {
    (void) self;
    opus_int16 samples[PLAYBACK_FRAME_SAMPLES];
    unsigned char data[MAX_PACKET_BYTES];
    const unsigned char *input = NULL;
    opus_int32 length = 0;
    if (packet != NULL) {
        length = (*env)->GetArrayLength(env, packet);
        if (length > MAX_PACKET_BYTES) return OPUS_BAD_ARG;
        (*env)->GetByteArrayRegion(env, packet, 0, length, (jbyte *) data);
        input = data;
    }
    if ((*env)->GetArrayLength(env, out) < PLAYBACK_FRAME_SAMPLES) return OPUS_BAD_ARG;
    int n = opus_decode(as_decoder(handle), input, length, samples, PLAYBACK_FRAME_SAMPLES, fec ? 1 : 0);
    if (n > 0) (*env)->SetShortArrayRegion(env, out, 0, n, samples);
    return n;
}

JNIEXPORT void JNICALL
Java_app_hopline_audio_OpusNative_decoderDestroy(JNIEnv *env, jobject self, jlong handle) {
    (void) env;
    (void) self;
    opus_decoder_destroy(as_decoder(handle));
}
