#include "plugin_host.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <vector>

#include "wclap-bridge.h"

namespace {

struct Events {
    clap_event_note_t note;
    uint32_t count;
};

uint32_t eventCount(const clap_input_events_t *list) { return static_cast<Events *>(list->ctx)->count; }
const clap_event_header_t *eventGet(const clap_input_events_t *list, uint32_t) {
    return &static_cast<Events *>(list->ctx)->note.header;
}
bool dropEvent(const clap_output_events_t *, const clap_event_header_t *) { return true; }

}  // namespace

PluginHost::~PluginHost() {
    if (plugin_) {
        if (processing_) plugin_->stop_processing(plugin_);
        plugin_->deactivate(plugin_);
        plugin_->destroy(plugin_);
    }
    if (wclap_) wclap_close(wclap_);
}

bool PluginHost::fail(const char *message) {
    error_ = message;
    if (plugin_) plugin_->destroy(plugin_);
    plugin_ = nullptr;
    return false;
}

bool PluginHost::load(const char *wclapPath, const char *cacheDir, double sampleRate) {
    // Wasmtime keeps its compile cache under HOME, which Android apps don't have.
    setenv("HOME", cacheDir, 1);
    // The time limit stops a runaway plugin from hanging the audio thread.
    static const bool engineOk = wclap_global_init(1000);
    if (!engineOk) return fail("WebAssembly engine did not start");

    wclap_ = wclap_open(wclapPath);
    if (!wclap_) return fail("could not open the plugin file");
    char message[256];
    if (wclap_get_error(wclap_, message, sizeof(message))) return fail(message);

    auto *factory = static_cast<const clap_plugin_factory_t *>(wclap_get_factory(wclap_, CLAP_PLUGIN_FACTORY_ID));
    if (!factory || factory->get_plugin_count(factory) == 0) return fail("the file contains no plugin");

    host_.clap_version = CLAP_VERSION;
    host_.name = "Olosun";
    host_.vendor = "Olosun";
    host_.url = "";
    host_.version = "0.1";
    host_.get_extension = [](const clap_host_t *, const char *) -> const void * { return nullptr; };
    // shortcut: host requests are ignored; restarts and main-thread callbacks come with the plugin screens.
    host_.request_restart = [](const clap_host_t *) {};
    host_.request_process = [](const clap_host_t *) {};
    host_.request_callback = [](const clap_host_t *) {};

    const clap_plugin_t *plugin = factory->create_plugin(factory, &host_, factory->get_plugin_descriptor(factory, 0)->id);
    if (!plugin) return fail("the plugin could not be created");
    plugin_ = plugin;
    if (!plugin_->init(plugin_)) return fail("the plugin did not initialise");

    auto *ports = static_cast<const clap_plugin_audio_ports_t *>(plugin_->get_extension(plugin_, CLAP_EXT_AUDIO_PORTS));
    clap_audio_port_info_t info{};
    if (!ports || ports->count(plugin_, true) != 0 || ports->count(plugin_, false) != 1 ||
        !ports->get(plugin_, 0, false, &info) || info.channel_count < 1 || info.channel_count > 2)
        return fail("not an instrument with one mono or stereo output");
    channels_ = info.channel_count;

    if (!plugin_->activate(plugin_, sampleRate, 1, kMaxFrames)) return fail("the plugin did not activate");
    return true;
}

void PluginHost::render(float *out, uint32_t frames) {
    std::memset(out, 0, sizeof(float) * frames * 2);
    if (!plugin_) return;
    if (!processing_) processing_ = plugin_->start_processing(plugin_);
    if (!processing_) return;

    float *channelData[2] = {left_, right_};
    while (frames > 0) {
        uint32_t n = std::min(frames, kMaxFrames);

        Events events{};
        bool wanted = wanted_;
        if (wanted != playing_) {
            playing_ = wanted;
            events.count = 1;
            events.note.header = {sizeof(clap_event_note_t), 0, CLAP_CORE_EVENT_SPACE_ID,
                                  static_cast<uint16_t>(wanted ? CLAP_EVENT_NOTE_ON : CLAP_EVENT_NOTE_OFF), 0};
            events.note.note_id = -1;
            events.note.port_index = 0;
            events.note.channel = 0;
            events.note.key = 60;
            events.note.velocity = 0.8;
        }
        clap_input_events_t in{&events, eventCount, eventGet};
        clap_output_events_t outEvents{nullptr, dropEvent};

        clap_audio_buffer_t output{};
        output.data32 = channelData;
        output.channel_count = channels_;

        clap_process_t process{};
        process.steady_time = -1;
        process.frames_count = n;
        process.audio_outputs = &output;
        process.audio_outputs_count = 1;
        process.in_events = &in;
        process.out_events = &outEvents;

        std::fill(left_, left_ + n, 0.0f);
        std::fill(right_, right_ + n, 0.0f);
        if (plugin_->process(plugin_, &process) == CLAP_PROCESS_ERROR) return;

        const float *right = channels_ == 2 ? right_ : left_;
        for (uint32_t i = 0; i < n; ++i) {
            out[2 * i] = left_[i];
            out[2 * i + 1] = right[i];
        }
        out += 2 * n;
        frames -= n;
    }
}
