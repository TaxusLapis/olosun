#include <jni.h>
#include <oboe/Oboe.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <map>
#include <memory>
#include <string>
#include <vector>

#include "aap_host.h"
#include "engine.h"

namespace {

struct Audio : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
    Engine engine;
    std::shared_ptr<oboe::AudioStream> stream;
    int rate = 0;
    std::atomic<bool> offline{false};  // the engine is rendering a file, the device gets silence

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *, void *data, int32_t frames) override {
        if (offline) std::memset(data, 0, sizeof(float) * 2 * frames);
        else engine.render(static_cast<float *>(data), static_cast<uint32_t>(frames));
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

// recordings by their id, so that a zone or pad change does not copy the audio again; one control thread
std::map<std::string, std::shared_ptr<const Sample>> samples;

std::string text(JNIEnv *env, jstring s) {
    if (!s) return "";
    const char *chars = env->GetStringUTFChars(s, nullptr);
    std::string result = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return result;
}

std::shared_ptr<const Sample> sample(const std::string &id) {
    const auto found = samples.find(id);
    return found == samples.end() ? nullptr : found->second;
}

}  // namespace

static jbyteArray bytes(JNIEnv *env, const std::vector<uint8_t> &data) {
    jbyteArray array = env->NewByteArray(static_cast<jsize>(data.size()));
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(data.size()), reinterpret_cast<const jbyte *>(data.data()));
    return array;
}

static std::vector<uint8_t> bytes(JNIEnv *env, jbyteArray array) {
    std::vector<uint8_t> data(array ? env->GetArrayLength(array) : 0);
    if (array) env->GetByteArrayRegion(array, 0, static_cast<jsize>(data.size()), reinterpret_cast<jbyte *>(data.data()));
    return data;
}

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
JNI(void, setDrums)(JNIEnv *, jobject, jint track, jboolean drums) {
    if (audio) audio->engine.setDrums(track, drums);
}
// DrumKit::kParamCount values for each pad in turn
JNI(void, setPads)(JNIEnv *env, jobject, jint track, jfloatArray values) {
    if (!audio) return;
    const jsize n = std::min<jsize>(env->GetArrayLength(values), DrumKit::kPads * DrumKit::kParamCount);
    float v[DrumKit::kPads * DrumKit::kParamCount];
    env->GetFloatArrayRegion(values, 0, n, v);
    for (int i = 0; i < n; ++i) audio->engine.setPad(track, i / DrumKit::kParamCount, i % DrumKit::kParamCount, v[i]);
}
JNI(void, setFx)(JNIEnv *env, jobject, jint track, jfloatArray values) {
    if (!audio) return;
    const jsize n = std::min<jsize>(env->GetArrayLength(values), TrackFx::kParamCount);
    float v[TrackFx::kParamCount];
    env->GetFloatArrayRegion(values, 0, n, v);
    for (int i = 0; i < n; ++i) audio->engine.setFx(track, i, v[i]);
}
// Plugins are loaded on a background thread and handed over by their handle; 0 is no plugin.
// The handle owns one reference; the engine takes its own.
using Plugin = std::shared_ptr<PluginHost>;
JNI(jlong, loadPlugin)(JNIEnv *env, jobject, jstring path, jstring cacheDir, jbyteArray state) {
    if (!audio) return 0;
    auto host = std::make_shared<PluginHost>();
    host->load(text(env, path).c_str(), text(env, cacheDir).c_str(), audio->rate, bytes(env, state));
    return reinterpret_cast<jlong>(new Plugin(std::move(host)));
}
// client: an aap::PluginClient that is connected to the plugin's app
JNI(jlong, loadAap)(JNIEnv *env, jobject, jlong client, jstring id, jbyteArray state) {
    if (!audio || !client) return 0;
    auto host = std::make_shared<AapHost>();
    host->load(reinterpret_cast<aap::PluginClient *>(client), text(env, id).c_str(), audio->rate, bytes(env, state));
    return reinterpret_cast<jlong>(new Plugin(std::move(host)));
}
// -1 unless it is an installed plugin
JNI(jint, aapInstance)(JNIEnv *, jobject, jlong handle) {
    const auto *host = dynamic_cast<const AapHost *>(reinterpret_cast<Plugin *>(handle)->get());
    return host ? host->instanceId() : -1;
}
// empty if the plugin loaded
JNI(jstring, pluginError)(JNIEnv *env, jobject, jlong handle) {
    return env->NewStringUTF((*reinterpret_cast<Plugin *>(handle))->error().c_str());
}
JNI(jobjectArray, pluginNames)(JNIEnv *env, jobject, jlong handle) {
    const auto &params = (*reinterpret_cast<Plugin *>(handle))->params();
    jobjectArray names = env->NewObjectArray(static_cast<jsize>(params.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < params.size(); ++i) {
        std::string name = params[i].name;  // JNI wants valid UTF-8, and the file is not trusted
        for (auto &c : name)
            if (static_cast<unsigned char>(c) >= 0x80 || static_cast<unsigned char>(c) < 0x20) c = '?';
        jstring s = env->NewStringUTF(name.c_str());
        env->SetObjectArrayElement(names, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return names;
}
// five numbers for each parameter: id, lowest, highest, preset, stepped
JNI(jdoubleArray, pluginRanges)(JNIEnv *env, jobject, jlong handle) {
    const auto &params = (*reinterpret_cast<Plugin *>(handle))->params();
    std::vector<jdouble> out;
    for (const auto &p : params)
        out.insert(out.end(), {static_cast<double>(p.id), p.min, p.max, p.preset, p.stepped ? 1.0 : 0.0});
    jdoubleArray array = env->NewDoubleArray(static_cast<jsize>(out.size()));
    env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
    return array;
}
JNI(void, setPluginParam)(JNIEnv *, jobject, jlong handle, jint index, jdouble value) {
    if (handle) (*reinterpret_cast<Plugin *>(handle))->setParam(index, value);
}
// null if the plugin has none to give
JNI(jbyteArray, pluginState)(JNIEnv *env, jobject, jlong handle) {
    std::vector<uint8_t> state;
    return (*reinterpret_cast<Plugin *>(handle))->saveState(state) ? bytes(env, state) : nullptr;
}
// A second handle to the same plugin, so that its page stays valid while the track drops it.
JNI(jlong, sharePlugin)(JNIEnv *, jobject, jlong handle) {
    return reinterpret_cast<jlong>(new Plugin(*reinterpret_cast<Plugin *>(handle)));
}
JNI(jstring, pageUri)(JNIEnv *env, jobject, jlong handle) {
    std::string uri = (*reinterpret_cast<Plugin *>(handle))->pageUri();
    for (auto &c : uri)
        if (static_cast<unsigned char>(c) >= 0x7f || static_cast<unsigned char>(c) <= 0x20) return env->NewStringUTF("");
    return env->NewStringUTF(uri.c_str());
}
// null if the plugin has no such file; type[0] receives the media type
JNI(jbyteArray, pageResource)(JNIEnv *env, jobject, jlong handle, jstring path, jobjectArray type) {
    std::string mime;
    std::vector<uint8_t> data;
    if (!(*reinterpret_cast<Plugin *>(handle))->pageResource(text(env, path).c_str(), mime, data)) return nullptr;
    for (auto &c : mime)
        if (static_cast<unsigned char>(c) >= 0x7f || static_cast<unsigned char>(c) < 0x20) c = '?';
    env->SetObjectArrayElement(type, 0, env->NewStringUTF(mime.c_str()));
    return bytes(env, data);
}
JNI(void, pageReceive)(JNIEnv *env, jobject, jlong handle, jbyteArray message) {
    const auto data = bytes(env, message);
    (*reinterpret_cast<Plugin *>(handle))->pageReceive(data.data(), static_cast<uint32_t>(data.size()));
}
JNI(jobjectArray, pagePoll)(JNIEnv *env, jobject, jlong handle) {
    const auto messages = (*reinterpret_cast<Plugin *>(handle))->pagePoll();
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(messages.size()), env->FindClass("[B"), nullptr);
    for (size_t i = 0; i < messages.size(); ++i) {
        jbyteArray message = bytes(env, messages[i]);
        env->SetObjectArrayElement(out, static_cast<jsize>(i), message);
        env->DeleteLocalRef(message);
    }
    return out;
}
JNI(void, pageClose)(JNIEnv *, jobject, jlong handle) { (*reinterpret_cast<Plugin *>(handle))->pageClose(); }
// index and value for each parameter the plugin changed itself
JNI(jdoubleArray, pluginChanged)(JNIEnv *env, jobject, jlong handle) {
    std::vector<jdouble> out;
    for (const auto &[index, value] : (*reinterpret_cast<Plugin *>(handle))->takeChanged())
        out.insert(out.end(), {static_cast<double>(index), value});
    jdoubleArray array = env->NewDoubleArray(static_cast<jsize>(out.size()));
    env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
    return array;
}
JNI(void, setPlugin)(JNIEnv *, jobject, jint track, jlong handle) {
    if (audio) audio->engine.setPlugin(track, handle ? *reinterpret_cast<Plugin *>(handle) : nullptr);
}
JNI(void, freePlugin)(JNIEnv *, jobject, jlong handle) { delete reinterpret_cast<Plugin *>(handle); }
JNI(void, setCeiling)(JNIEnv *, jobject, jfloat decibels) {
    if (audio) audio->engine.setCeiling(decibels);
}
JNI(void, addSample)(JNIEnv *env, jobject, jstring id, jfloatArray data, jint channels) {
    if (channels < 1 || channels > 2) return;
    auto next = std::make_shared<Sample>();
    next->channels = channels;
    next->data.resize(static_cast<size_t>(env->GetArrayLength(data) / channels) * channels);
    env->GetFloatArrayRegion(data, 0, static_cast<jsize>(next->data.size()), next->data.data());
    samples[text(env, id)] = std::move(next);
}
// sounding pads and zones keep their own reference
JNI(void, clearSamples)(JNIEnv *, jobject) { samples.clear(); }
// an empty id returns the pad to the built-in sound
JNI(void, setPadSample)(JNIEnv *env, jobject, jint track, jint pad, jstring id) {
    if (audio) audio->engine.setSample(track, pad, sample(text(env, id)));
}
// Zone i plays ids[i] with Zone::kParamCount values from params; null ids: the track is not a sampler.
JNI(void, setZones)(JNIEnv *env, jobject, jint track, jobjectArray ids, jfloatArray params) {
    if (!audio) return;
    std::shared_ptr<ZoneSet> zones;
    if (ids) {
        const jsize count = std::min<jsize>(env->GetArrayLength(ids),
                                            env->GetArrayLength(params) / Zone::kParamCount);
        zones = std::make_shared<ZoneSet>(count);
        for (jsize i = 0; i < count; ++i) {
            auto id = static_cast<jstring>(env->GetObjectArrayElement(ids, i));
            (*zones)[i].sample = sample(text(env, id));
            env->DeleteLocalRef(id);
            env->GetFloatArrayRegion(params, i * Zone::kParamCount, Zone::kParamCount, (*zones)[i].p.data());
        }
    }
    audio->engine.setZones(track, std::move(zones));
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
    if (!audio || !audio->stream || audio->offline) return;
    if (active) audio->stream->requestStart();
    else audio->stream->requestPause();
}
// Stops the device and starts the engine afresh, so that it can be rendered into a file. Returns the sample rate.
JNI(void, live)(JNIEnv *, jobject, jint track, jint key, jfloat velocity) {
    if (audio) audio->engine.live(track, key, velocity);
}
JNI(void, setCountIn)(JNIEnv *, jobject, jboolean on) {
    if (audio) audio->engine.setCountIn(on);
}
JNI(void, setMetronome)(JNIEnv *, jobject, jboolean on) {
    if (audio) audio->engine.setMetronome(on);
}
JNI(jint, beginRender)(JNIEnv *, jobject) {
    if (!audio || !audio->stream) return 0;
    audio->offline = true;
    audio->stream->stop();  // returns once no callback runs any more
    AapHost::patient = true;
    audio->engine.stop();
    audio->engine.setMetronome(false);
    audio->engine.setCountIn(false);
    audio->engine.prepare(audio->rate);  // no voices or echoes left over
    return audio->rate;
}
// the next stereo frames of the song; only between beginRender and endRender
JNI(void, render)(JNIEnv *env, jobject, jfloatArray out) {
    if (!audio || !audio->offline) return;
    jfloat *samples = env->GetFloatArrayElements(out, nullptr);
    if (!samples) return;
    audio->engine.render(samples, static_cast<uint32_t>(env->GetArrayLength(out) / 2));
    env->ReleaseFloatArrayElements(out, samples, 0);
}
JNI(void, endRender)(JNIEnv *, jobject) {
    if (!audio || !audio->stream) return;
    audio->engine.stop();
    audio->engine.prepare(audio->rate);
    AapHost::patient = false;
    audio->offline = false;
    audio->stream->requestStart();
}
JNI(jint, position)(JNIEnv *, jobject) { return audio ? audio->engine.position() : 0; }
