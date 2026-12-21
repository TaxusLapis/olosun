#include "plugin_host.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>

#include "wclap-bridge.h"

namespace {

// The events of one block: changed knobs at its start, then the notes.
struct Events {
    const clap_event_param_value_t *knobs;
    uint32_t knobCount;
    const NoteEvent *notes;
    uint32_t noteCount;
    clap_event_note_t current;  // the plugin copies each event before asking for the next
};

uint32_t eventCount(const clap_input_events_t *list) {
    const auto *events = static_cast<const Events *>(list->ctx);
    return events->knobCount + events->noteCount;
}

const clap_event_header_t *eventGet(const clap_input_events_t *list, uint32_t index) {
    auto *events = static_cast<Events *>(list->ctx);
    if (index < events->knobCount) return &events->knobs[index].header;
    const NoteEvent &n = events->notes[index - events->knobCount];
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

constexpr uint32_t kKnobsPerBlock = 32;  // the rest follow in the next block

}  // namespace

PluginHost::~PluginHost() {
    if (plugin_) {
        if (processing_) plugin_->stop_processing(plugin_);
        if (active_) plugin_->deactivate(plugin_);
        plugin_->destroy(plugin_);
    }
    if (wclap_) wclap_close(wclap_);
}

bool PluginHost::fail(const char *message) {
    error_ = message;
    return false;
}

bool PluginHost::load(const char *path, const char *cacheDir, double sampleRate) {
    // Wasmtime keeps its compile cache under HOME, which Android apps don't have.
    setenv("HOME", cacheDir, 1);
    // The time limit stops a runaway plugin from hanging the audio thread.
    static const bool engineOk = wclap_global_init(1000);
    if (!engineOk) return fail("WebAssembly engine did not start");

    wclap_ = wclap_open(path);
    if (!wclap_) return fail("could not open the plugin file");
    char message[256];
    if (wclap_get_error(wclap_, message, sizeof(message))) return fail(message);

    auto *factory = static_cast<const clap_plugin_factory_t *>(wclap_get_factory(wclap_, CLAP_PLUGIN_FACTORY_ID));
    if (!factory || factory->get_plugin_count(factory) == 0) return fail("the file contains no plugin");

    host_.clap_version = CLAP_VERSION;
    host_.name = "Olushun";
    host_.vendor = "Olushun";
    host_.url = "";
    host_.version = "0.2";
    host_.get_extension = [](const clap_host_t *, const char *) -> const void * { return nullptr; };
    // shortcut: host requests are ignored; restarts and main-thread callbacks come with the plugin screens.
    host_.request_restart = [](const clap_host_t *) {};
    host_.request_process = [](const clap_host_t *) {};
    host_.request_callback = [](const clap_host_t *) {};

    // shortcut: a file with several plugins offers only its first
    plugin_ = factory->create_plugin(factory, &host_, factory->get_plugin_descriptor(factory, 0)->id);
    if (!plugin_) return fail("the plugin could not be created");
    if (!plugin_->init(plugin_)) return fail("the plugin did not initialise");

    auto *ports = static_cast<const clap_plugin_audio_ports_t *>(plugin_->get_extension(plugin_, CLAP_EXT_AUDIO_PORTS));
    clap_audio_port_info_t info{};
    if (!ports || ports->count(plugin_, true) != 0 || ports->count(plugin_, false) != 1 ||
        !ports->get(plugin_, 0, false, &info) || info.channel_count < 1 || info.channel_count > 2)
        return fail("not an instrument with one mono or stereo output");
    channels_ = info.channel_count;

    readParams();
    active_ = plugin_->activate(plugin_, sampleRate, 1, kMaxFrames);
    if (!active_) return fail("the plugin did not activate");
    return true;
}

void PluginHost::readParams() {
    auto *ext = static_cast<const clap_plugin_params_t *>(plugin_->get_extension(plugin_, CLAP_EXT_PARAMS));
    if (!ext) return;
    const uint32_t count = std::min(ext->count(plugin_), kMaxParams);
    for (uint32_t i = 0; i < count; ++i) {
        clap_param_info_t info{};
        if (!ext->get_info(plugin_, i, &info)) continue;
        if (info.flags & (CLAP_PARAM_IS_HIDDEN | CLAP_PARAM_IS_READONLY)) continue;
        // the file is not trusted: the name may be unterminated, the range nonsense
        info.name[CLAP_NAME_SIZE - 1] = 0;
        if (!std::isfinite(info.min_value) || !std::isfinite(info.max_value) || !(info.min_value < info.max_value)) continue;
        double preset = info.default_value;
        if (!std::isfinite(preset)) preset = info.min_value;
        params_.push_back({info.id, info.name, info.min_value, info.max_value,
                           std::clamp(preset, info.min_value, info.max_value),
                           (info.flags & CLAP_PARAM_IS_STEPPED) != 0});
    }
    values_ = std::make_unique<std::atomic<double>[]>(params_.size());
    changed_ = std::make_unique<std::atomic<bool>[]>(params_.size());
    for (size_t i = 0; i < params_.size(); ++i) {
        values_[i] = params_[i].preset;
        changed_[i] = false;
    }
}

void PluginHost::setParam(uint32_t index, double value) {
    if (index >= params_.size() || !std::isfinite(value)) return;
    values_[index] = std::clamp(value, params_[index].min, params_[index].max);
    changed_[index] = true;
}

bool PluginHost::process(const NoteEvent *notes, uint32_t count, float *left, float *right, uint32_t frames) {
    if (!active_) return false;
    if (!processing_) processing_ = plugin_->start_processing(plugin_);
    if (!processing_) return false;

    clap_event_param_value_t knobs[kKnobsPerBlock];
    uint32_t knobCount = 0;
    for (size_t i = 0; i < params_.size() && knobCount < kKnobsPerBlock; ++i) {
        if (!changed_[i].exchange(false)) continue;
        auto &e = knobs[knobCount++];
        e = {};
        e.header = {sizeof(e), 0, CLAP_CORE_EVENT_SPACE_ID, CLAP_EVENT_PARAM_VALUE, 0};
        e.param_id = params_[i].id;
        e.note_id = -1;
        e.port_index = -1;
        e.channel = -1;
        e.key = -1;
        e.value = values_[i];
    }

    Events events{knobs, knobCount, notes, count, {}};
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
    if (plugin_->process(plugin_, &process) == CLAP_PROCESS_ERROR) return false;
    if (channels_ == 1) std::copy(left, left + frames, right);
    return true;
}
