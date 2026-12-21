#pragma once
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "clap/all.h"
#include "note_event.h"


// One instance of a CLAP instrument from a file. WebCLAP plugins arrive as an ordinary CLAP factory through
// wclap-bridge. load() runs on any thread but the audio thread; a loaded host is then handed to the engine.
class PluginHost {
public:
    static constexpr uint32_t kMaxFrames = 1024;
    static constexpr uint32_t kMaxParams = 512;

    struct Param {
        clap_id id;
        std::string name;
        double min, max, preset;
        bool stepped;
    };

    PluginHost() = default;
    PluginHost(const PluginHost &) = delete;
    ~PluginHost();
    // path: a .wasm file, or a folder with module.wasm in it which the plugin may then read
    bool load(const char *path, const char *cacheDir, double sampleRate);
    const std::string &error() const { return error_; }
    const std::vector<Param> &params() const { return params_; }

    // Any thread; the audio thread passes the value on with the next block.
    void setParam(uint32_t index, double value);

    // Audio thread. Fills left and right with frames <= kMaxFrames samples; false if nothing was produced.
    bool process(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames);

private:
    bool fail(const char *message);
    void readParams();

    void *wclap_ = nullptr;
    const clap_plugin_t *plugin_ = nullptr;
    bool active_ = false;
    bool processing_ = false;
    clap_host_t host_{};
    uint32_t channels_ = 0;
    std::string error_;
    std::vector<Param> params_;
    std::unique_ptr<std::atomic<double>[]> values_;
    std::unique_ptr<std::atomic<bool>[]> changed_;
};
