#pragma once
#include <cstdint>
#include <string>

#include "clap/all.h"

// A note on (velocity > 0) or off, [frame] samples into the block.
struct NoteEvent {
    uint32_t frame;
    uint8_t key;
    float velocity;
};

// One CLAP instrument file with several instances. WebCLAP plugins arrive as an ordinary CLAP factory
// through wclap-bridge. All instances are created at load time, so the audio thread is never held up later.
class PluginHost {
public:
    static constexpr uint32_t kMaxFrames = 1024;
    static constexpr int kInstances = 8;

    ~PluginHost();
    bool load(const char *wclapPath, const char *cacheDir, double sampleRate);
    const std::string &error() const { return error_; }

    // Audio thread. Fills left and right with frames <= kMaxFrames samples; false if nothing was produced.
    bool process(int instance, const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames);

private:
    bool fail(const char *message);
    bool create(const clap_plugin_factory_t *factory, int index, double sampleRate);

    struct Instance {
        const clap_plugin_t *plugin = nullptr;
        bool processing = false;
    };

    void *wclap_ = nullptr;
    Instance instances_[kInstances];
    clap_host_t host_{};
    uint32_t channels_ = 0;
    std::string error_;
};
