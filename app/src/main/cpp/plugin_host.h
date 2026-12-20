#pragma once
#include <atomic>
#include <cstdint>
#include <string>

#include "clap/all.h"

// Hosts one CLAP instrument. WebCLAP plugins arrive as an ordinary CLAP factory through wclap-bridge.
class PluginHost {
public:
    static constexpr uint32_t kMaxFrames = 1024;

    ~PluginHost();
    bool load(const char *wclapPath, const char *cacheDir, double sampleRate);
    const std::string &error() const { return error_; }
    // shortcut: one fixed note, and an on+off within one audio block is lost; the sequencer replaces this with an event queue.
    void setNote(bool on) { wanted_ = on; }
    void render(float *interleavedStereo, uint32_t frames);  // audio thread

private:
    bool fail(const char *message);

    void *wclap_ = nullptr;
    const clap_plugin_t *plugin_ = nullptr;
    clap_host_t host_{};
    uint32_t channels_ = 0;
    std::string error_;
    std::atomic<bool> wanted_{false};
    bool playing_ = false;
    bool processing_ = false;
    float left_[kMaxFrames];
    float right_[kMaxFrames];
};
