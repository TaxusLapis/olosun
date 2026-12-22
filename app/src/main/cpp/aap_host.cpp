#include "aap_host.h"

#include <algorithm>
#include <cmath>
#include <mutex>

#include "aap/core/host/audio-plugin-host.h"
#include "aap/core/host/plugin-instance.h"
#include "aap/ext/midi.h"

namespace {

// the client's list of instances has no lock, and plugins load and go on different threads
std::mutex instances;

constexpr uint32_t kTicksPerSecond = 31250;  // of a MIDI 2.0 jitter reduction timestamp

// Writes MIDI 2.0 packets behind the header of a port; a packet that does not fit is dropped whole.
struct Packets {
    uint32_t *words;
    uint32_t capacity;
    uint32_t count = 0;

    uint32_t *take(uint32_t n) {
        if (n > capacity - count) return nullptr;
        count += n;
        return words + count - n;
    }
};

}  // namespace

AapHost::~AapHost() {
    if (!instance_) return;
    instance_->deactivate();
    std::lock_guard<std::mutex> guard(instances);
    client_->destroyInstance(instance_);
}

bool AapHost::load(aap::PluginClient *client, const char *id, int sampleRate) {
    client_ = client;
    rate_ = sampleRate;
    {
        std::lock_guard<std::mutex> guard(instances);
        const auto created = client->createInstance(id, true);
        if (!created.error.empty()) return fail(created.error.c_str());
        instance_ = static_cast<aap::RemotePluginInstance *>(client->getInstance(id, created.value));
    }
    if (!instance_) return fail("the plugin could not be created");

    instance_->prepare(kMaxFrames, sampleRate);
    if (instance_->getInstanceState() != aap::PLUGIN_INSTANTIATION_STATE_INACTIVE)
        return fail("the plugin did not prepare");
    const auto *audio = instance_->getBus(AAP_BUS_KIND_AUDIO, AAP_PORT_DIRECTION_OUTPUT, 0);
    eventPort_ = instance_->getMainEventPortIndex(AAP_PORT_DIRECTION_INPUT);
    if (!audio || audio->getChannelCount() < 1 || eventPort_ < 0)
        return fail("not an instrument with an audio output");
    leftPort_ = audio->getPortIndex(0);
    rightPort_ = audio->getPortIndex(audio->getChannelCount() > 1 ? 1 : 0);

    const int count = instance_->getNumParameters();
    for (int i = 0; i < count; ++i)
        if (const auto *p = instance_->getParameter(i))
            addParam(static_cast<clap_id>(p->getId()), p->getName(), p->getMinimumValue(), p->getMaximumValue(),
                     p->getDefaultValue(), p->getEnumCount() > 0);
    paramsComplete();

    instance_->activate();
    if (instance_->getInstanceState() != aap::PLUGIN_INSTANTIATION_STATE_ACTIVE)
        return fail("the plugin did not activate");
    return true;
}

// shortcut: this waits for the other app; one that hangs stalls the sound. AAP offers no timeout to act on yet.
bool AapHost::process(const NoteEvent *notes, uint32_t count, float *left, float *right, uint32_t frames) {
    auto *buffer = instance_->getAudioPluginBuffer();
    auto *header = static_cast<AAPMidiBufferHeader *>(buffer->get_buffer(buffer, eventPort_));
    auto *outLeft = static_cast<float *>(buffer->get_buffer(buffer, leftPort_));
    auto *outRight = static_cast<float *>(buffer->get_buffer(buffer, rightPort_));
    const int32_t size = buffer->get_buffer_size(buffer, eventPort_);
    if (!header || !outLeft || !outRight || size < static_cast<int32_t>(sizeof(AAPMidiBufferHeader))) return false;

    Packets out{reinterpret_cast<uint32_t *>(header + 1),
                static_cast<uint32_t>((size - sizeof(AAPMidiBufferHeader)) / sizeof(uint32_t))};
    uint32_t knobs = 0;
    for (size_t i = 0; i < params_.size() && knobs < kKnobsPerBlock; ++i) {
        if (!changed_[i].exchange(false)) continue;
        ++knobs;
        if (auto *w = out.take(4))
            aapMidi2ParameterSysex8(w, w + 1, w + 2, w + 3, 0, 0, 0, 0, static_cast<uint16_t>(params_[i].id),
                                    aapParameterPlainToTransportUint32(params_[i].min, params_[i].max, values_[i]));
    }
    uint32_t ticks = 0;
    for (uint32_t i = 0; i < count; ++i) {
        const NoteEvent &n = notes[i];
        const auto at = static_cast<uint32_t>((uint64_t{n.frame} * kTicksPerSecond + rate_ - 1) / rate_);
        const bool wait = at > ticks;
        auto *w = out.take(wait ? 3 : 2);
        if (!w) break;
        if (wait) {
            *w++ = 0x00200000u | std::min(at - ticks, 0xffffu);
            ticks = at;
        }
        const bool on = n.velocity > 0;
        w[0] = (on ? 0x40900000u : 0x40800000u) | static_cast<uint32_t>(n.key & 127) << 8;
        w[1] = static_cast<uint32_t>(std::lround(std::clamp(n.velocity, 0.0f, 1.0f) * 65535.0f)) << 16;
    }
    header->time_options = 0;
    header->length = out.count * sizeof(uint32_t);

    // if the other app is gone nothing is written; without this the last block would sound for ever
    std::fill(outLeft, outLeft + frames, 0.0f);
    std::fill(outRight, outRight + frames, 0.0f);
    instance_->process(static_cast<int32_t>(frames), 0);
    for (uint32_t i = 0; i < frames; ++i) {  // shared memory of an app that is not trusted
        left[i] = std::isfinite(outLeft[i]) ? outLeft[i] : 0.0f;
        right[i] = std::isfinite(outRight[i]) ? outRight[i] : 0.0f;
    }
    return true;
}
