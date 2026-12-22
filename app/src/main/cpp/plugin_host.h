#pragma once
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "clap/all.h"
#include "clap/ext/draft/webview.h"
#include "note_event.h"


// One instance of a plugin instrument; this one is CLAP from a file, AapHost builds on it. WebCLAP plugins arrive as an ordinary CLAP factory through
// wclap-bridge. load() runs on any thread but the audio thread; a loaded host is then handed to the engine.
class PluginHost {
public:
    static constexpr uint32_t kMaxFrames = 1024;
    static constexpr uint32_t kMaxParams = 512;
    static constexpr uint32_t kKnobsPerBlock = 32;  // the rest follow in the next block

    struct Param {
        clap_id id;
        std::string name;
        double min, max, preset;
        bool stepped;
    };

    PluginHost() = default;
    PluginHost(const PluginHost &) = delete;
    virtual ~PluginHost();
    // path: a .wasm file, or a folder with module.wasm in it which the plugin may then read
    // state: from saveState(), empty for a fresh plugin
    bool load(const char *path, const char *cacheDir, double sampleRate, const std::vector<uint8_t> &state = {});
    // Everything the plugin remembers, not just its parameters. Slow; any thread but the audio thread. False if it cannot.
    virtual bool saveState(std::vector<uint8_t> &state);
    const std::string &error() const { return error_; }
    const std::vector<Param> &params() const { return params_; }

    // Any thread; the audio thread passes the value on with the next block.
    void setParam(uint32_t index, double value);

    // The plugin's own page (clap.webview). All of these may run on any thread but the audio thread.
    // Where the page starts, as a path for pageResource(); empty if the plugin has none.
    std::string pageUri();
    bool pageResource(const char *path, std::string &mime, std::vector<uint8_t> &data);
    void pageReceive(const uint8_t *data, uint32_t size);
    // Lets the plugin do what it asked the main thread for, and returns what it has to say to the page.
    std::vector<std::vector<uint8_t>> pagePoll();
    void pageClose();
    // Parameters the plugin changed itself since the last call, as (index, value).
    std::vector<std::pair<uint32_t, double>> takeChanged();

    // Audio thread. Fills left and right with frames <= kMaxFrames samples; false if nothing was produced.
    virtual bool process(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames);

protected:
    bool fail(const char *message);
    // Leaves out a parameter whose range is nonsense.
    void addParam(clap_id id, const char *name, double min, double max, double preset, bool stepped);
    void paramsComplete();
    // After a state was loaded, before the engine has the plugin: lets it report the values it now has, so that they
    // do not pass for turns made by hand later.
    void settle();
    // Audio thread: the plugin says a parameter has this value now.
    void pluginTurned(clap_id id, double value);

    std::vector<Param> params_;
    std::unique_ptr<std::atomic<double>[]> values_;
    std::unique_ptr<std::atomic<bool>[]> changed_;
    std::unique_ptr<std::atomic<bool>[]> turned_;  // by the plugin, not yet taken

private:
    void readParams();
    static const void *hostExtension(const clap_host_t *host, const char *id);
    static bool pageSend(const clap_host_t *host, const void *data, uint32_t size);
    static bool takeEvent(const clap_output_events_t *list, const clap_event_header_t *header);

    void *wclap_ = nullptr;
    const clap_plugin_t *plugin_ = nullptr;
    bool active_ = false;
    bool processing_ = false;
    clap_host_t host_{};
    uint32_t channels_ = 0;
    std::string error_;

    const clap_plugin_webview_t *page_ = nullptr;
    const clap_plugin_state_t *state_ = nullptr;
    std::mutex main_;    // CLAP's main-thread calls, one at a time
    std::mutex outbox_;  // taken inside main_, never the other way round
    std::vector<std::vector<uint8_t>> toPage_;
    bool pageOpen_ = false;
    std::atomic<bool> callbackWanted_{false};
};
