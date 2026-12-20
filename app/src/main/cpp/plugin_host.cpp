#include "plugin_host.h"

#include <algorithm>
#include <cstdlib>

#include "wclap-bridge.h"

namespace {

struct Events {
    const NoteEvent *notes;
    uint32_t count;
    clap_event_note_t current;  // the plugin copies each event before asking for the next
};

uint32_t eventCount(const clap_input_events_t *list) { return static_cast<Events *>(list->ctx)->count; }

const clap_event_header_t *eventGet(const clap_input_events_t *list, uint32_t index) {
    auto *events = static_cast<Events *>(list->ctx);
    const NoteEvent &n = events->notes[index];
    auto &e = events->current;
    e.header = {sizeof(clap_event_note_t), n.frame, CLAP_CORE_EVENT_SPACE_ID,
                static_cast<uint16_t>(n.velocity > 0 ? CLAP_EVENT_NOTE_ON : CLAP_EVENT_NOTE_OFF), 0};
    e.note_id = -1;
    e.port_index = 0;
    e.channel = 0;
    e.key = n.key;
    e.velocity = n.velocity;
    return &e.header;
}

bool dropEvent(const clap_output_events_t *, const clap_event_header_t *) { return true; }

}  // namespace

PluginHost::~PluginHost() {
    for (auto &i : instances_) {
        if (!i.plugin) continue;
        if (i.processing) i.plugin->stop_processing(i.plugin);
        i.plugin->deactivate(i.plugin);
        i.plugin->destroy(i.plugin);
    }
    if (wclap_) wclap_close(wclap_);
}

bool PluginHost::fail(const char *message) {
    error_ = message;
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
    host_.version = "0.2";
    host_.get_extension = [](const clap_host_t *, const char *) -> const void * { return nullptr; };
    // shortcut: host requests are ignored; restarts and main-thread callbacks come with the plugin screens.
    host_.request_restart = [](const clap_host_t *) {};
    host_.request_process = [](const clap_host_t *) {};
    host_.request_callback = [](const clap_host_t *) {};

    for (int i = 0; i < kInstances; ++i)
        if (!create(factory, i, sampleRate)) return false;
    return true;
}

bool PluginHost::create(const clap_plugin_factory_t *factory, int index, double sampleRate) {
    const clap_plugin_t *plugin =
        factory->create_plugin(factory, &host_, factory->get_plugin_descriptor(factory, 0)->id);
    if (!plugin) return fail("the plugin could not be created");
    auto reject = [&](const char *message) {
        plugin->destroy(plugin);
        return fail(message);
    };
    if (!plugin->init(plugin)) return reject("the plugin did not initialise");

    auto *ports = static_cast<const clap_plugin_audio_ports_t *>(plugin->get_extension(plugin, CLAP_EXT_AUDIO_PORTS));
    clap_audio_port_info_t info{};
    if (!ports || ports->count(plugin, true) != 0 || ports->count(plugin, false) != 1 ||
        !ports->get(plugin, 0, false, &info) || info.channel_count < 1 || info.channel_count > 2)
        return reject("not an instrument with one mono or stereo output");
    channels_ = info.channel_count;

    if (!plugin->activate(plugin, sampleRate, 1, kMaxFrames)) return reject("the plugin did not activate");
    instances_[index].plugin = plugin;
    return true;
}

bool PluginHost::process(int index, const NoteEvent *notes, uint32_t count, float *left, float *right,
                         uint32_t frames) {
    Instance &i = instances_[index];
    if (!i.plugin) return false;
    if (!i.processing) i.processing = i.plugin->start_processing(i.plugin);
    if (!i.processing) return false;

    Events events{notes, count, {}};
    clap_input_events_t in{&events, eventCount, eventGet};
    clap_output_events_t out{nullptr, dropEvent};

    float *channelData[2] = {left, right};
    clap_audio_buffer_t output{};
    output.data32 = channelData;
    output.channel_count = channels_;

    clap_process_t process{};
    process.steady_time = -1;
    process.frames_count = frames;
    process.audio_outputs = &output;
    process.audio_outputs_count = 1;
    process.in_events = &in;
    process.out_events = &out;

    std::fill(left, left + frames, 0.0f);
    std::fill(right, right + frames, 0.0f);
    if (i.plugin->process(i.plugin, &process) == CLAP_PROCESS_ERROR) return false;
    if (channels_ == 1) std::copy(left, left + frames, right);
    return true;
}
