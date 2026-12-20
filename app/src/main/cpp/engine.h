#pragma once
#include <array>
#include <atomic>
#include <bitset>
#include <mutex>
#include <string>
#include <vector>

#include "plugin_host.h"

// A note on (velocity > 0) or off; ticks as in Song.kt.
struct SeqEvent {
    int32_t tick;
    uint8_t key;
    float velocity;
};

// Sequencer and mixer. Track i plays instrument i. All methods except render() are for one control thread.
class Engine {
public:
    static constexpr int kTracks = PluginHost::kInstances;
    static constexpr int kTicksPerBeat = 96;

    Engine();
    bool load(const char *wclapPath, const char *cacheDir, double sampleRate);
    const std::string &error() const { return host_.error(); }

    void setNotes(std::vector<std::vector<SeqEvent>> tracks);  // each sorted by tick, offs first
    void setGain(int track, float left, float right);
    void setTempo(int bpm) { tempo_ = bpm; }
    void play(int fromTick);
    void stop() { play(-1); }
    void preview(int track, int key) { preview_ = track << 8 | key; }
    int position() const { return position_; }
    bool playing() const { return playing_; }

    void render(float *interleavedStereo, uint32_t frames);  // audio thread

private:
    static constexpr uint32_t kMaxEvents = 256;

    void add(int track, uint32_t frame, int key, float velocity);
    void releaseAll();

    PluginHost host_;
    double sampleRate_ = 48000;

    std::mutex lock_;
    std::vector<std::vector<SeqEvent>> pending_;
    bool hasPending_ = false;

    std::atomic<int> tempo_{120};
    std::atomic<int> command_{kNoCommand};  // tick to play from, or -1 to stop
    std::atomic<int> preview_{-1};
    std::atomic<int> position_{0};
    std::atomic<bool> playing_{false};
    std::array<std::atomic<float>, kTracks * 2> gain_;
    static constexpr int kNoCommand = -2;

    // audio thread only
    std::vector<std::vector<SeqEvent>> song_;
    double tick_ = 0;
    bool running_ = false;
    int usedTracks_ = 1;
    int previewing_ = -1;
    int previewFrames_ = 0;
    std::array<std::bitset<128>, kTracks> held_;
    std::array<float, kTracks * 2> applied_{};
    std::array<std::array<NoteEvent, kMaxEvents>, kTracks> events_;
    std::array<uint32_t, kTracks> eventCount_{};
    float left_[PluginHost::kMaxFrames];
    float right_[PluginHost::kMaxFrames];
};
