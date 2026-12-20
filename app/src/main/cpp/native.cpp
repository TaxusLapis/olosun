#include <jni.h>
#include <oboe/Oboe.h>

#include <algorithm>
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

    std::string start() {
        if (!open()) return "no audio output";
        rate = stream->getSampleRate();
        engine.prepare(rate);
        if (stream->requestStart() != oboe::Result::OK) return "audio did not start";
        return "";
    }
};

Audio *audio = nullptr;  // lives as long as the process

}  // namespace

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_io_github_taxuslapis_olosun_Engine_##name

// Returns null on success, otherwise the reason.
JNI(jstring, start)(JNIEnv *env, jobject) {
    if (audio) return nullptr;
    auto *next = new Audio();
    std::string error = next->start();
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
JNI(void, setParams)(JNIEnv *env, jobject, jint track, jfloatArray values) {
    if (!audio) return;
    const jsize n = std::min<jsize>(env->GetArrayLength(values), Synth::kParamCount);
    float v[Synth::kParamCount];
    env->GetFloatArrayRegion(values, 0, n, v);
    for (int i = 0; i < n; ++i) audio->engine.setParam(track, i, v[i]);
}
// samples holds whole frames of Wavetable::kSize; null removes the wave
JNI(void, setWave)(JNIEnv *env, jobject, jint track, jint oscillator, jfloatArray samples) {
    if (!audio) return;
    std::shared_ptr<const Wavetable> table;
    if (samples) {
        const jsize frames = std::min<jsize>(env->GetArrayLength(samples) / Wavetable::kSize, Wavetable::kMaxFrames);
        if (frames > 0) {
            std::vector<float> data(static_cast<size_t>(frames) * Wavetable::kSize);
            env->GetFloatArrayRegion(samples, 0, static_cast<jsize>(data.size()), data.data());
            table = std::make_shared<const Wavetable>(data.data(), frames);
        }
    }
    audio->engine.setWave(track, oscillator, std::move(table));
}
JNI(void, setTempo)(JNIEnv *, jobject, jint bpm) {
    if (audio) audio->engine.setTempo(bpm);
}
JNI(void, setLoop)(JNIEnv *, jobject, jint start, jint end) {
    if (audio) audio->engine.setLoop(start, end);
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
