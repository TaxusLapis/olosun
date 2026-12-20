#include <jni.h>
#include <oboe/Oboe.h>

#include <memory>
#include <string>

#include "plugin_host.h"

namespace {

// shortcut: one stream for the life of the process, not reopened when the audio device changes; step 2's engine handles that.
struct Audio : oboe::AudioStreamDataCallback {
    PluginHost host;
    std::shared_ptr<oboe::AudioStream> stream;

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *, void *data, int32_t frames) override {
        host.render(static_cast<float *>(data), static_cast<uint32_t>(frames));
        return oboe::DataCallbackResult::Continue;
    }

    std::string start(const char *wclapPath, const char *cacheDir) {
        oboe::AudioStreamBuilder builder;
        builder.setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setDataCallback(this);
        oboe::Result result = builder.openStream(stream);
        if (result != oboe::Result::OK) return oboe::convertToText(result);
        if (!host.load(wclapPath, cacheDir, stream->getSampleRate())) return host.error();
        result = stream->requestStart();
        if (result != oboe::Result::OK) return oboe::convertToText(result);
        return "";
    }
};

Audio *audio = nullptr;

}  // namespace

// Returns null on success, otherwise the reason. Call from one thread at a time.
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_taxuslapis_olosun_Engine_start(JNIEnv *env, jobject, jstring path, jstring cacheDir) {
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

extern "C" JNIEXPORT void JNICALL
Java_io_github_taxuslapis_olosun_Engine_setNote(JNIEnv *, jobject, jboolean on) {
    if (audio) audio->host.setNote(on);
}
