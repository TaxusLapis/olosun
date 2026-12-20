#include "engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

Engine::Engine() {
    for (auto &g : gain_) g = 1.0f;
    applied_.fill(1.0f);
    for (auto &track : params_)
        for (int i = 0; i < Synth::kParamCount; ++i) track[i] = Synth::preset(i);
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
}

bool Engine::load(const char *wclapPath, const char *cacheDir, double sampleRate) {
    prepare(sampleRate);
    plugin_ = host_.load(wclapPath, cacheDir, sampleRate);
    return plugin_;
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

void Engine::render(float *out, uint32_t frames) {
    std::memset(out, 0, sizeof(float) * frames * 2);
    while (frames > 0) {
        const uint32_t n = std::min(frames, PluginHost::kMaxFrames);
        eventCount_.fill(0);

        if (lock_.try_lock()) {  // never wait on the control thread
            if (hasPending_) {
                releaseAll();  // the edit may have removed the note-off of a sounding note
                song_.swap(pending_);  // the old notes are freed later, on the control thread
                hasPending_ = false;
                usedTracks_ = std::max(usedTracks_, static_cast<int>(song_.size()));
            }
            for (int i = 0; i < kTracks * 2; ++i) {
                if (!newWave_[i]) continue;
                wave_[i].swap(pendingWave_[i]);
                synths_[i / 2].setTable(i % 2, wave_[i].get());
                newWave_[i] = false;
            }
            lock_.unlock();
        }
        const int command = command_.exchange(kNoCommand);
        if (command != kNoCommand) {
            releaseAll();
            running_ = command >= 0;
            if (running_) tick_ = command;
        }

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
            uint32_t done = 0;  // frames of this block already placed
            while (done < n) {
                double end = tick_ + (n - done) * ticksPerFrame;
                const bool wrap = looping && tick_ < loopEnd && end >= loopEnd;
                if (wrap) end = loopEnd;
                for (size_t t = 0; t < song_.size(); ++t) {
                    auto it = std::lower_bound(song_[t].begin(), song_[t].end(), tick_,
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
            }
            position_ = static_cast<int>(tick_);
        }

        for (int t = 0; t < usedTracks_; ++t) {
            // the gain glides over the block, so moving a fader does not crackle
            const float fromL = applied_[2 * t], fromR = applied_[2 * t + 1];
            const float toL = applied_[2 * t] = gain_[2 * t];
            const float toR = applied_[2 * t + 1] = gain_[2 * t + 1];
            if (!plugin_)
                for (int i = 0; i < Synth::kParamCount; ++i) synths_[t].set(i, params_[t][i]);
            if (!plugin_) synths_[t].render(events_[t].data(), eventCount_[t], left_, right_, n);
            else if (!host_.process(t, events_[t].data(), eventCount_[t], left_, right_, n)) continue;
            for (uint32_t i = 0; i < n; ++i) {
                const float x = static_cast<float>(i + 1) / n;
                out[2 * i] += left_[i] * (fromL + (toL - fromL) * x);
                out[2 * i + 1] += right_[i] * (fromR + (toR - fromR) * x);
            }
        }
        for (uint32_t i = 0; i < 2 * n; ++i) out[i] = std::clamp(out[i], -1.0f, 1.0f);

        out += 2 * n;
        frames -= n;
    }
}
