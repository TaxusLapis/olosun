#include <jni.h>
#include <oboe/Oboe.h>

#include <memory>
#include <string>
#include <vector>

#include "engine.h"

namespace {

struct Audio : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
    Engine engine;
    std::shared_ptr<oboe::AudioStream> stream;
    int rate = 0;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *, void *data, int32_t frames) override {
        engine.render(static_cast<float *>(data), static_cast<uint32_t>(frames));
        return oboe::DataCallbackResult::Continue;
    }

    // Headphones plugged or unplugged: open a new stream at the rate the instruments already run at.
    void onErrorAfterClose(oboe::AudioStream *, oboe::Result error) override {
        if (error == oboe::Result::ErrorDisconnected && open()) stream->requestStart();
    }

    bool open() {
        oboe::AudioStreamBuilder builder;
        builder.setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setDataCallback(this)
            ->setErrorCallback(this);
        if (rate) builder.setSampleRate(rate)->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium);
        return builder.openStream(stream) == oboe::Result::OK;
    }

    std::string start(const char *wclapPath, const char *cacheDir) {
        if (!open()) return "no audio output";
        rate = stream->getSampleRate();
        if (!engine.load(wclapPath, cacheDir, rate)) return engine.error();
        if (stream->requestStart() != oboe::Result::OK) return "audio did not start";
        return "";
    }
};

Audio *audio = nullptr;  // lives as long as the process

}  // namespace

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_io_github_taxuslapis_olosun_Engine_##name

// Returns null on success, otherwise the reason.
JNI(jstring, start)(JNIEnv *env, jobject, jstring path, jstring cacheDir) {
    if (audio) return nullptr;
    const char *p = env->GetStringUTFChars(path, nullptr);
    const char *c = env->GetStringUTFChars(cacheDir, nullptr);
    auto *next = new Audio();
    std::string error = next->start(p, c);
    env->ReleaseStringUTFChars(path, p);
    env->ReleaseStringUTFChars(cacheDir, c);
    if (error.empty()) {
        audio = next;
        return nullptr;
    }
    delete next;
    return env->NewStringUTF(error.c_str());
}

// Track i owns the events [ends[i-1], ends[i]).
JNI(void, setNotes)(JNIEnv *env, jobject, jintArray ticks, jintArray keys, jfloatArray velocities, jintArray ends) {
    if (!audio) return;
    const jsize total = env->GetArrayLength(ticks);
    std::vector<jint> t(total), k(total), e(env->GetArrayLength(ends));
    std::vector<jfloat> v(total);
    env->GetIntArrayRegion(ticks, 0, total, t.data());
    env->GetIntArrayRegion(keys, 0, total, k.data());
    env->GetFloatArrayRegion(velocities, 0, total, v.data());
    env->GetIntArrayRegion(ends, 0, static_cast<jsize>(e.size()), e.data());

    std::vector<std::vector<SeqEvent>> tracks(e.size());
    jint from = 0;
    for (size_t i = 0; i < e.size(); ++i) {
        for (jint j = from; j < e[i] && j < total; ++j)
            tracks[i].push_back({t[j], static_cast<uint8_t>(k[j] & 127), v[j]});
        from = e[i];
    }
    audio->engine.setNotes(std::move(tracks));
}

JNI(void, setGain)(JNIEnv *, jobject, jint track, jfloat left, jfloat right) {
    if (audio) audio->engine.setGain(track, left, right);
}
JNI(void, setTempo)(JNIEnv *, jobject, jint bpm) {
    if (audio) audio->engine.setTempo(bpm);
}
JNI(void, play)(JNIEnv *, jobject, jint fromTick) {
    if (audio) audio->engine.play(fromTick);
}
JNI(void, stop)(JNIEnv *, jobject) {
    if (audio) audio->engine.stop();
}
JNI(void, preview)(JNIEnv *, jobject, jint track, jint key) {
    if (audio && key >= 0 && key < 128 && track >= 0) audio->engine.preview(track, key);
}
JNI(void, setActive)(JNIEnv *, jobject, jboolean active) {
    if (!audio || !audio->stream) return;
    if (active) audio->stream->requestStart();
    else audio->stream->requestPause();
}
JNI(jint, position)(JNIEnv *, jobject) { return audio ? audio->engine.position() : 0; }
