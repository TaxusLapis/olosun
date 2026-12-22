#include "plugin_host.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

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

constexpr size_t kMaxResource = 32 << 20;
constexpr uint32_t kMaxMessage = 1 << 20;
constexpr size_t kMaxQueued = 512;

int64_t collect(const clap_ostream_t *stream, const void *buffer, uint64_t size) {
    auto *data = static_cast<std::vector<uint8_t> *>(stream->ctx);
    if (size > kMaxResource - data->size()) return -1;
    const auto *bytes = static_cast<const uint8_t *>(buffer);
    data->insert(data->end(), bytes, bytes + size);
    return static_cast<int64_t>(size);
}

struct Reader {
    const std::vector<uint8_t> &data;
    size_t at = 0;
};

int64_t supply(const clap_istream_t *stream, void *buffer, uint64_t size) {
    auto *reader = static_cast<Reader *>(stream->ctx);
    const size_t n = std::min<uint64_t>(size, reader->data.size() - reader->at);
    std::copy_n(reader->data.data() + reader->at, n, static_cast<uint8_t *>(buffer));
    reader->at += n;
    return static_cast<int64_t>(n);
}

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

bool PluginHost::load(const char *path, const char *cacheDir, double sampleRate, const std::vector<uint8_t> &state) {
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
    host_.host_data = this;
    host_.get_extension = hostExtension;
    // shortcut: restart and process requests are ignored, the engine processes every block anyway
    host_.request_restart = [](const clap_host_t *) {};
    host_.request_process = [](const clap_host_t *) {};
    host_.request_callback = [](const clap_host_t *host) {
        static_cast<PluginHost *>(host->host_data)->callbackWanted_ = true;
    };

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
    state_ = static_cast<const clap_plugin_state_t *>(plugin_->get_extension(plugin_, CLAP_EXT_STATE));
    bool restored = false;
    if (state_ && !state.empty()) {
        Reader reader{state};
        const clap_istream_t stream{&reader, supply};
        restored = state_->load(plugin_, &stream);  // one it does not understand leaves it as it was
    }
    active_ = plugin_->activate(plugin_, sampleRate, 1, kMaxFrames);
    if (!active_) return fail("the plugin did not activate");
    page_ = static_cast<const clap_plugin_webview_t *>(plugin_->get_extension(plugin_, CLAP_EXT_WEBVIEW));
    if (restored) settle();
    return true;
}

bool PluginHost::saveState(std::vector<uint8_t> &state) {
    std::lock_guard<std::mutex> lock(main_);
    state.clear();
    const clap_ostream_t stream{&state, collect};
    return active_ && state_ && state_->save(plugin_, &stream) && !state.empty();
}

void PluginHost::settle() {
    float left[256], right[256];
    for (int i = 0; i < 4; ++i) process(nullptr, 0, left, right, 256);
    takeChanged();
}

void PluginHost::readParams() {
    auto *ext = static_cast<const clap_plugin_params_t *>(plugin_->get_extension(plugin_, CLAP_EXT_PARAMS));
    if (!ext) return;
    const uint32_t count = std::min(ext->count(plugin_), kMaxParams);
    for (uint32_t i = 0; i < count; ++i) {
        clap_param_info_t info{};
        if (!ext->get_info(plugin_, i, &info)) continue;
        if (info.flags & (CLAP_PARAM_IS_HIDDEN | CLAP_PARAM_IS_READONLY)) continue;
        info.name[CLAP_NAME_SIZE - 1] = 0;  // the file is not trusted
        addParam(info.id, info.name, info.min_value, info.max_value, info.default_value,
                 (info.flags & CLAP_PARAM_IS_STEPPED) != 0);
    }
    paramsComplete();
}

void PluginHost::addParam(clap_id id, const char *name, double min, double max, double preset, bool stepped) {
    if (params_.size() >= kMaxParams || !std::isfinite(min) || !std::isfinite(max) || !(min < max)) return;
    params_.push_back({id, name, min, max, std::clamp(std::isfinite(preset) ? preset : min, min, max), stepped});
}

void PluginHost::paramsComplete() {
    values_ = std::make_unique<std::atomic<double>[]>(params_.size());
    changed_ = std::make_unique<std::atomic<bool>[]>(params_.size());
    turned_ = std::make_unique<std::atomic<bool>[]>(params_.size());
    for (size_t i = 0; i < params_.size(); ++i) {
        values_[i] = params_[i].preset;
        changed_[i] = false;
        turned_[i] = false;
    }
}

const void *PluginHost::hostExtension(const clap_host_t *, const char *id) {
    static const clap_host_webview_t webview{pageSend};
    return std::strcmp(id, CLAP_EXT_WEBVIEW) ? nullptr : &webview;
}

bool PluginHost::pageSend(const clap_host_t *host, const void *data, uint32_t size) {
    auto *self = static_cast<PluginHost *>(host->host_data);
    std::lock_guard<std::mutex> lock(self->outbox_);
    if (!self->pageOpen_ || size > kMaxMessage || self->toPage_.size() >= kMaxQueued) return false;
    const auto *bytes = static_cast<const uint8_t *>(data);
    self->toPage_.emplace_back(bytes, bytes + size);
    return true;
}

std::string PluginHost::pageUri() {
    std::lock_guard<std::mutex> lock(main_);
    if (!active_ || !page_) return "";
    char uri[1024] = {};
    if (page_->get_uri(plugin_, uri, sizeof(uri)) <= 0) return "";
    uri[sizeof(uri) - 1] = 0;
    if (uri[0] != '/') return "";  // only pages the plugin serves itself
    std::lock_guard<std::mutex> out(outbox_);
    pageOpen_ = true;
    return uri;
}

bool PluginHost::pageResource(const char *path, std::string &mime, std::vector<uint8_t> &data) {
    std::lock_guard<std::mutex> lock(main_);
    if (!page_) return false;
    char type[256] = {};
    clap_ostream_t stream{&data, collect};
    if (!page_->get_resource(plugin_, path, type, sizeof(type), &stream)) return false;
    type[sizeof(type) - 1] = 0;
    mime = type;
    return true;
}

void PluginHost::pageReceive(const uint8_t *data, uint32_t size) {
    std::lock_guard<std::mutex> lock(main_);
    if (page_ && size <= kMaxMessage) page_->receive(plugin_, data, size);
}

std::vector<std::vector<uint8_t>> PluginHost::pagePoll() {
    {
        std::lock_guard<std::mutex> lock(main_);
        // shortcut: no clap timers; a plugin that animates its page from one needs them
        if (plugin_ && callbackWanted_.exchange(false)) plugin_->on_main_thread(plugin_);
    }
    std::lock_guard<std::mutex> out(outbox_);
    return std::exchange(toPage_, {});
}

void PluginHost::pageClose() {
    std::lock_guard<std::mutex> out(outbox_);
    pageOpen_ = false;
    toPage_.clear();
}

std::vector<std::pair<uint32_t, double>> PluginHost::takeChanged() {
    std::vector<std::pair<uint32_t, double>> result;
    for (size_t i = 0; i < params_.size(); ++i)
        if (turned_[i].exchange(false)) result.emplace_back(static_cast<uint32_t>(i), values_[i].load());
    return result;
}

bool PluginHost::takeEvent(const clap_output_events_t *list, const clap_event_header_t *header) {
    if (header->space_id != CLAP_CORE_EVENT_SPACE_ID || header->type != CLAP_EVENT_PARAM_VALUE ||
        header->size < sizeof(clap_event_param_value_t))
        return true;
    const auto *event = reinterpret_cast<const clap_event_param_value_t *>(header);
    static_cast<PluginHost *>(list->ctx)->pluginTurned(event->param_id, event->value);
    return true;
}

void PluginHost::pluginTurned(clap_id id, double value) {
    for (size_t i = 0; i < params_.size(); ++i) {
        const Param &p = params_[i];
        if (p.id != id) continue;
        // some plugins repeat what they were just sent, a little rounded; that is no turn
        if (!std::isfinite(value) || std::abs(value - values_[i]) <= (p.max - p.min) * 1e-6) return;
        values_[i] = std::clamp(value, p.min, p.max);
        turned_[i] = true;
        return;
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
    clap_output_events_t out{this, takeEvent};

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
