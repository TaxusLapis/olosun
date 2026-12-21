#include "engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

Engine::Engine() {
    for (auto &g : gain_) g = 1.0f;
    applied_.fill(1.0f);
    for (auto &track : params_)
        for (int i = 0; i < Synth::kParamCount; ++i) track[i] = Synth::preset(i);
    for (auto &track : padParams_)
        for (int pad = 0; pad < DrumKit::kPads; ++pad) {
            constexpr float kPreset[DrumKit::kParamCount] = {0.8f, 0, 1, 0};
            for (int i = 0; i < DrumKit::kParamCount; ++i) track[pad * DrumKit::kParamCount + i] = kPreset[i];
        }
    for (auto &track : fxParams_)
        for (int i = 0; i < TrackFx::kParamCount; ++i) track[i] = TrackFx::preset(i);
}

void Engine::setDrums(int track, bool drums) {
    if (track >= 0 && track < kTracks) drums_[track] = drums;
}

void Engine::setPad(int track, int pad, int param, float value) {
    if (track >= 0 && track < kTracks && pad >= 0 && pad < DrumKit::kPads && param >= 0 && param < DrumKit::kParamCount)
        padParams_[track][pad * DrumKit::kParamCount + param] = value;
}

void Engine::setZones(int track, std::shared_ptr<const ZoneSet> zones) {
    if (track < 0 || track >= kTracks) return;
    std::lock_guard<std::mutex> guard(lock_);
    pendingZones_[track] = std::move(zones);
    newZones_[track] = true;
}

void Engine::setSample(int track, int pad, std::shared_ptr<const Sample> sample) {
    if (track < 0 || track >= kTracks || pad < 0 || pad >= DrumKit::kPads) return;
    std::lock_guard<std::mutex> guard(lock_);
    pendingSample_[track * DrumKit::kPads + pad] = std::move(sample);
    newSample_[track * DrumKit::kPads + pad] = true;
}

void Engine::setFx(int track, int param, float value) {
    if (track >= 0 && track < kTracks && param >= 0 && param < TrackFx::kParamCount) fxParams_[track][param] = value;
}

void Engine::setParam(int track, int param, float value) {
    if (track >= 0 && track < kTracks && param >= 0 && param < Synth::kParamCount) params_[track][param] = value;
}

void Engine::setWave(int track, int oscillator, std::shared_ptr<const Wavetable> table) {
    if (track < 0 || track >= kTracks || oscillator < 0 || oscillator > 1) return;
    std::lock_guard<std::mutex> guard(lock_);
    pendingWave_[2 * track + oscillator] = std::move(table);
    newWave_[2 * track + oscillator] = true;
}

void Engine::prepare(double sampleRate) {
    sampleRate_ = sampleRate;
    for (auto &synth : synths_) synth.prepare(sampleRate);
    for (auto &kit : kits_) kit.prepare(sampleRate);
    for (auto &fx : fx_) fx.prepare(sampleRate);
    limiter_.prepare(sampleRate);
}

void Engine::setPlugin(int track, std::shared_ptr<PluginHost> plugin) {
    if (track < 0 || track >= kTracks) return;
    std::lock_guard<std::mutex> guard(lock_);
    pendingPlugin_[track] = std::move(plugin);
    newPlugin_[track] = true;
}

void Engine::setNotes(std::vector<std::vector<SeqEvent>> tracks) {
    if (tracks.size() > kTracks) tracks.resize(kTracks);
    std::lock_guard<std::mutex> guard(lock_);
    pending_ = std::move(tracks);
    hasPending_ = true;
}

void Engine::setGain(int track, float left, float right) {
    if (track < 0 || track >= kTracks) return;
    gain_[2 * track] = left;
    gain_[2 * track + 1] = right;
}

void Engine::play(int fromTick) {
    command_ = fromTick < 0 ? -1 : fromTick;
    // visible to the control thread at once, before the next audio block
    playing_ = fromTick >= 0;
    if (fromTick >= 0) position_ = fromTick;
}

void Engine::live(int track, int key, float velocity) {
    if (track < 0 || track >= kTracks || key < 0 || key > 127) return;
    const uint32_t at = liveWritten_;
    const int strength = velocity > 0 ? std::clamp(static_cast<int>(std::lround(velocity * 127)), 1, 127) : 0;
    liveQueue_[at % kLive] = static_cast<uint32_t>(track) << 16 | static_cast<uint32_t>(key) << 8 | strength;
    liveWritten_ = at + 1;
}

// shortcut: more than kLive notes within one block are lost; no hand or keyboard is that fast
void Engine::takeLive() {
    for (const uint32_t written = liveWritten_; liveRead_ != written; ++liveRead_) {
        const uint32_t note = liveQueue_[liveRead_ % kLive];
        const int track = note >> 16, key = note >> 8 & 127;
        if (eventCount_[track] == kMaxEvents) continue;
        events_[track][eventCount_[track]++] = {0, static_cast<uint8_t>(key), (note & 127) / 127.0f};
        usedTracks_ = std::max(usedTracks_, track + 1);
    }
}

// A short beep on every beat, higher on the first of a bar.
void Engine::click(float *out, uint32_t frames, double from, double ticksPerFrame) {
    const float rate = static_cast<float>(sampleRate_);
    for (uint32_t i = 0; i < frames; ++i) {
        const double tick = from + i * ticksPerFrame;
        const double beat = std::ceil(tick / kTicksPerBeat) * kTicksPerBeat;
        if (ticksPerFrame > 0 && beat < tick + ticksPerFrame) {
            const bool first = std::fmod(beat, 4 * kTicksPerBeat) == 0;
            clickStep_ = 6.2831853f * (first ? 1600.0f : 1100.0f) / rate;
            clickPhase_ = 0;
            clickLevel_ = 0.35f;
        }
        if (clickLevel_ < 1e-4f) continue;
        const float x = clickLevel_ * std::sin(clickPhase_);
        clickPhase_ += clickStep_;
        clickLevel_ *= 1 - 90 / rate;
        out[2 * i] += x;
        out[2 * i + 1] += x;
    }
}

void Engine::add(int track, uint32_t frame, int key, float velocity) {
    if (eventCount_[track] == kMaxEvents) return;
    events_[track][eventCount_[track]++] = {frame, static_cast<uint8_t>(key), velocity};
    held_[track][key] = velocity > 0;
}

void Engine::releaseAll() {
    for (int t = 0; t < kTracks; ++t)
        for (int key = 0; key < 128; ++key)
            if (held_[t][key]) add(t, 0, key, 0);
}

// After an edit a sounding note goes on only if its end is still ahead in the new notes.
void Engine::releaseStale() {
    for (int t = 0; t < kTracks; ++t)
        for (int key = 0; key < 128; ++key) {
            if (!held_[t][key]) continue;
            bool ends = false;
            if (running_ && t < static_cast<int>(song_.size())) {
                auto it = std::lower_bound(song_[t].begin(), song_[t].end(), tick_,
                                           [](const SeqEvent &e, double tick) { return e.tick < tick; });
                while (it != song_[t].end() && it->key != key) ++it;
                ends = it != song_[t].end() && it->velocity <= 0;
            }
            if (!ends) add(t, 0, key, 0);
        }
}

void Engine::render(float *out, uint32_t frames) {
    std::memset(out, 0, sizeof(float) * frames * 2);
    while (frames > 0) {
        const uint32_t n = std::min(frames, PluginHost::kMaxFrames);
        eventCount_.fill(0);

        if (lock_.try_lock()) {  // never wait on the control thread
            if (hasPending_) {
                song_.swap(pending_);  // the old notes are freed later, on the control thread
                releaseStale();
                hasPending_ = false;
                usedTracks_ = std::max(usedTracks_, static_cast<int>(song_.size()));
            }
            for (int i = 0; i < kTracks; ++i) {
                if (!newPlugin_[i]) continue;
                plugin_[i].swap(pendingPlugin_[i]);
                newPlugin_[i] = false;
                usedTracks_ = std::max(usedTracks_, i + 1);
            }
            for (int i = 0; i < kTracks * 2; ++i) {
                if (!newWave_[i]) continue;
                wave_[i].swap(pendingWave_[i]);
                synths_[i / 2].setTable(i % 2, wave_[i].get());
                newWave_[i] = false;
            }
            for (int i = 0; i < kTracks * DrumKit::kPads; ++i) {
                if (!newSample_[i]) continue;
                sample_[i].swap(pendingSample_[i]);
                kits_[i / DrumKit::kPads].setSample(i % DrumKit::kPads, sample_[i].get());
                newSample_[i] = false;
            }
            for (int i = 0; i < kTracks; ++i) {
                if (!newZones_[i]) continue;
                zones_[i].swap(pendingZones_[i]);
                synths_[i].setZones(zones_[i].get());
                newZones_[i] = false;
            }
            lock_.unlock();
        }
        takeLive();  // at frame 0, like the tapped notes below
        const int command = command_.exchange(kNoCommand);
        if (command != kNoCommand) {
            releaseAll();
            running_ = command >= 0;
            if (running_) {
                tick_ = songFrom_ = command;
                if (countIn_.exchange(false)) tick_ -= 4 * kTicksPerBeat;
            }
        }
        double clickFrom = 0, clickRate = 0;

        // tapped notes first: they sit at frame 0 and CLAP wants events in time order
        if (previewing_ >= 0 && (previewFrames_ -= static_cast<int>(n)) <= 0) {
            add(previewing_ >> 8, 0, previewing_ & 127, 0);
            previewing_ = -1;
        }
        const int preview = preview_.exchange(-1);
        if (preview >= 0 && (preview >> 8) < kTracks) {
            if (previewing_ >= 0) add(previewing_ >> 8, 0, previewing_ & 127, 0);
            previewing_ = preview;
            previewFrames_ = static_cast<int>(sampleRate_ / 4);
            usedTracks_ = std::max(usedTracks_, (preview >> 8) + 1);
            add(preview >> 8, 0, preview & 127, 0.8f);
        }

        if (running_) {
            const double ticksPerFrame = tempo_ * kTicksPerBeat / 60.0 / sampleRate_;
            const int loopStart = loopStart_, loopEnd = loopEnd_;
            const bool looping = loopStart >= 0 && loopEnd > loopStart;
            if (metronome_ || tick_ < songFrom_) {
                clickFrom = tick_;
                clickRate = ticksPerFrame;
            }
            uint32_t done = 0;  // frames of this block already placed
            while (done < n) {
                double end = tick_ + (n - done) * ticksPerFrame;
                const bool wrap = looping && tick_ < loopEnd && end >= loopEnd;
                if (wrap) end = loopEnd;
                for (size_t t = 0; t < song_.size(); ++t) {
                    auto it = std::lower_bound(song_[t].begin(), song_[t].end(), std::max(tick_, songFrom_),
                                               [](const SeqEvent &e, double tick) { return e.tick < tick; });
                    for (; it != song_[t].end() && it->tick < end; ++it) {
                        const auto frame = done + static_cast<uint32_t>((it->tick - tick_) / ticksPerFrame);
                        add(static_cast<int>(t), std::min(frame, n - 1), it->key, it->velocity);
                    }
                }
                if (!wrap) {
                    tick_ = end;
                    break;
                }
                // at the end of the loop notes still held stop, then the next pass begins
                done = std::min(n, done + std::max<uint32_t>(1, static_cast<uint32_t>(std::ceil((end - tick_) / ticksPerFrame))));
                for (int t = 0; t < kTracks; ++t)
                    for (int key = 0; key < 128; ++key)
                        if (held_[t][key]) add(t, std::min(done, n - 1), key, 0);
                tick_ = loopStart;
                songFrom_ = 0;
            }
            position_ = static_cast<int>(tick_);
        }

        for (int t = 0; t < usedTracks_; ++t) {
            // the gain glides over the block, so moving a fader does not crackle
            const float fromL = applied_[2 * t], fromR = applied_[2 * t + 1];
            const float toL = applied_[2 * t] = gain_[2 * t];
            const float toR = applied_[2 * t + 1] = gain_[2 * t + 1];
            const bool drums = !plugin_[t] && drums_[t];
            const float tempo = static_cast<float>(tempo_);
            if (drums) {
                for (int i = 0; i < DrumKit::kPads * DrumKit::kParamCount; ++i)
                    kits_[t].set(i / DrumKit::kParamCount, i % DrumKit::kParamCount, padParams_[t][i]);
                kits_[t].render(events_[t].data(), eventCount_[t], left_, right_, n);
            } else if (!plugin_[t]) {
                for (int i = 0; i < Synth::kParamCount; ++i) synths_[t].set(i, params_[t][i]);
                synths_[t].setTempo(tempo);
                synths_[t].render(events_[t].data(), eventCount_[t], left_, right_, n);
            } else if (!plugin_[t]->process(events_[t].data(), eventCount_[t], left_, right_, n)) {
                continue;
            }
            for (int i = 0; i < TrackFx::kParamCount; ++i) fx_[t].set(i, fxParams_[t][i]);
            fx_[t].setTempo(tempo);
            fx_[t].process(left_, right_, n);
            for (uint32_t i = 0; i < n; ++i) {
                const float x = static_cast<float>(i + 1) / n;
                out[2 * i] += left_[i] * (fromL + (toL - fromL) * x);
                out[2 * i + 1] += right_[i] * (fromR + (toR - fromR) * x);
            }
        }
        click(out, n, clickFrom, clickRate);
        limiter_.setCeiling(ceiling_);
        limiter_.process(out, n);
        for (uint32_t i = 0; i < 2 * n; ++i) out[i] = std::clamp(out[i], -1.0f, 1.0f);

        out += 2 * n;
        frames -= n;
    }
}
