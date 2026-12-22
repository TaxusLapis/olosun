#include "aap_host.h"

#include <android/log.h>
#include <pthread.h>
#include <semaphore.h>
#include <sys/resource.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <mutex>

#include "aap/core/host/audio-plugin-host.h"
#include "aap/core/host/plugin-instance.h"
#include "aap/ext/midi.h"

namespace {

// the client's list of instances has no lock, and plugins load and go on different threads
std::mutex instances;

constexpr size_t kMaxState = STATE_SHARED_MEMORY_SIZE - sizeof(int32_t);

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

int AapHost::instanceId() const { return instance_ ? instance_->getInstanceId() : -1; }

std::atomic<bool> AapHost::patient{false};

struct AapHost::Worker {
    aap::PluginClient *client;
    aap::RemotePluginInstance *instance;
    sem_t go{}, done{};
    int32_t frames = 0;
    std::atomic<bool> end{false};
    uint32_t blocks = 0, late = 0;
};

void *AapHost::work(void *worker) {
    auto *w = static_cast<Worker *>(worker);
    setpriority(PRIO_PROCESS, gettid(), -19);  // as urgent as Android lets an app's own audio thread be
    for (;;) {
        while (sem_wait(&w->go) != 0) {}
        if (w->end) break;
        w->instance->process(w->frames, 0);
        sem_post(&w->done);
    }
    // here and not in the destructor: these calls wait for the other app as well
    w->instance->deactivate();
    {
        std::lock_guard<std::mutex> guard(instances);
        w->client->destroyInstance(w->instance);
    }
    __android_log_print(ANDROID_LOG_INFO, "Olosun", "aap: %u of %u blocks late", w->late, w->blocks);
    sem_destroy(&w->go);
    sem_destroy(&w->done);
    delete w;
    return nullptr;
}

AapHost::~AapHost() {
    if (!worker_) return;
    worker_->end = true;  // after the block it may still be waiting for
    sem_post(&worker_->go);
}

// Audio thread. Whether the block handed to the worker is done. A plugin that is only late now and then gets the time the
// sound card's buffer may cover; giving up after one block left gaps in the sound of a healthy one.
bool AapHost::answered() {
    timespec until{};
    clock_gettime(CLOCK_MONOTONIC, &until);
    const int64_t ns = until.tv_nsec + (patient ? 2'000'000'000LL : 20'000'000LL);
    until.tv_sec += ns / 1'000'000'000;
    until.tv_nsec = ns % 1'000'000'000;
    int result;
    while ((result = sem_timedwait_monotonic_np(&worker_->done, &until)) != 0 && errno == EINTR) {}
    return result == 0;
}

bool AapHost::load(aap::PluginClient *client, const char *id, int sampleRate, const std::vector<uint8_t> &state) {
    client_ = client;
    rate_ = sampleRate;
    {
        std::lock_guard<std::mutex> guard(instances);
        const auto created = client->createInstance(id, true);
        if (!created.error.empty()) return fail(created.error.c_str());
        // The newest one. Looking it up by its number can find a dead one: an app that restarts counts from 0 again.
        instance_ = static_cast<aap::RemotePluginInstance *>(
            client->getInstanceByIndex(static_cast<int32_t>(client->getInstanceCount()) - 1));
    }
    if (!instance_) return fail("the plugin could not be created");
    auto *worker = new Worker{client, instance_};
    sem_init(&worker->go, 0, 0);
    sem_init(&worker->done, 0, 0);
    pthread_t thread;
    if (pthread_create(&thread, nullptr, work, worker) != 0) {
        delete worker;
        std::lock_guard<std::mutex> guard(instances);
        client->destroyInstance(instance_);
        instance_ = nullptr;
        return fail("no thread for the plugin");
    }
    pthread_detach(thread);
    worker_ = worker;

    instance_->prepare(kMaxFrames, sampleRate);
    if (instance_->getInstanceState() != aap::PLUGIN_INSTANTIATION_STATE_INACTIVE)
        return fail("the plugin did not prepare");
    const auto *audio = instance_->getBus(AAP_BUS_KIND_AUDIO, AAP_PORT_DIRECTION_OUTPUT, 0);
    eventPort_ = instance_->getMainEventPortIndex(AAP_PORT_DIRECTION_INPUT);
    eventOutPort_ = instance_->getMainEventPortIndex(AAP_PORT_DIRECTION_OUTPUT);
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

    bool restored = false;
    if (!state.empty() && state.size() < kMaxState)
        restored = instance_->getStandardExtensions()
                       .setState(const_cast<uint8_t *>(state.data()), static_cast<int32_t>(state.size())).isOk();

    instance_->activate();
    if (instance_->getInstanceState() != aap::PLUGIN_INSTANTIATION_STATE_ACTIVE)
        return fail("the plugin did not activate");
    if (restored) settle();
    return true;
}

bool AapHost::saveState(std::vector<uint8_t> &state) {
    if (!instance_) return false;
    const auto result = instance_->getStandardExtensions().getState();
    // the library cuts off what does not fit; half a state is worse than none
    if (!result.isOk() || result.value.data_size == 0 || result.value.data_size >= kMaxState) return false;
    const auto *data = static_cast<const uint8_t *>(result.value.data);
    state.assign(data, data + result.value.data_size);
    return true;
}

void AapHost::readTurns(const void *packets, int64_t bytes) {
    static constexpr int kWords[16] = {1, 1, 1, 2, 2, 4, 1, 1, 2, 2, 2, 3, 3, 4, 4, 4};  // by message type
    const auto *w = static_cast<const uint32_t *>(packets);
    for (int64_t left = bytes / 4; left > 0;) {
        const int n = kWords[w[0] >> 28];
        if (n > left) return;
        uint8_t group, channel, key, extra;
        uint16_t id;
        uint32_t value;
        if (n == 4 && aapReadMidi2ParameterSysex8(&group, &channel, &key, &extra, &id, &value, w[0], w[1], w[2], w[3]))
            for (const Param &p : params_)
                if (p.id == id) pluginTurned(id, aapParameterTransportUint32ToPlain(p.min, p.max, value));
        w += n;
        left -= n;
    }
}

bool AapHost::process(const NoteEvent *notes, uint32_t count, float *left, float *right, uint32_t frames) {
    auto *buffer = instance_->getAudioPluginBuffer();
    auto *header = static_cast<AAPMidiBufferHeader *>(buffer->get_buffer(buffer, eventPort_));
    auto *outLeft = static_cast<float *>(buffer->get_buffer(buffer, leftPort_));
    auto *outRight = static_cast<float *>(buffer->get_buffer(buffer, rightPort_));
    const int32_t size = buffer->get_buffer_size(buffer, eventPort_);
    if (!header || !outLeft || !outRight || size < static_cast<int32_t>(sizeof(AAPMidiBufferHeader))) return false;

    auto *said = eventOutPort_ < 0 ? nullptr
                                   : static_cast<AAPMidiBufferHeader *>(buffer->get_buffer(buffer, eventOutPort_));
    const auto heard = [&] {
        if (said) readTurns(said + 1, std::min<int64_t>(said->length, int64_t{buffer->get_buffer_size(buffer, eventOutPort_)} -
                                                                          static_cast<int64_t>(sizeof(AAPMidiBufferHeader))));
    };

    if (waiting_) {  // until the worker is back the buffers are not ours
        if (sem_trywait(&worker_->done) != 0) {
            ++worker_->late;
            for (uint32_t i = 0; i < count; ++i)
                if (notes[i].velocity <= 0) ended_.set(notes[i].key & 127);
            return false;
        }
        waiting_ = false;
        heard();
    }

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
    for (uint32_t key = 0; ended_.any() && key < 128; ++key) {
        if (!ended_[key]) continue;
        auto *w = out.take(2);
        if (!w) break;
        w[0] = 0x40800000u | key << 8;
        w[1] = 0;
        ended_.reset(key);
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
    if (said) said->length = 0;
    worker_->frames = static_cast<int32_t>(frames);
    ++worker_->blocks;
    sem_post(&worker_->go);
    if (!answered()) {
        ++worker_->late;
        waiting_ = true;
        return false;
    }
    heard();
    for (uint32_t i = 0; i < frames; ++i) {  // shared memory of an app that is not trusted
        left[i] = std::isfinite(outLeft[i]) ? outLeft[i] : 0.0f;
        right[i] = std::isfinite(outRight[i]) ? outRight[i] : 0.0f;
    }
    return true;
}
