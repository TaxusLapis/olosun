#pragma once
#include <array>
#include <atomic>
#include <bitset>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "drums.h"
#include "fx.h"
#include "plugin_host.h"
#include "synth.h"

// A note on (velocity > 0) or off; ticks as in Song.kt.
struct SeqEvent {
    int32_t tick;
    uint8_t key;
    float velocity;
};

// Sequencer and mixer. Track i plays instrument i: the built-in synth, sampler or drum sampler, or a plugin,
// followed by its effects. A limiter sits on the sum. All methods except render() are for one control thread.
class Engine {
public:
    static constexpr int kTracks = 8;
    static constexpr int kTicksPerBeat = 96;

    Engine();
    void prepare(double sampleRate);  // built-in synths
    void setPlugin(int track, std::shared_ptr<PluginHost> plugin);  // loaded; null: no plugin

    void setNotes(std::vector<std::vector<SeqEvent>> tracks);  // each sorted by tick, offs first
    void setGain(int track, float left, float right);
    void setParam(int track, int param, float value);  // a knob of the built-in synth
    void setWave(int track, int oscillator, std::shared_ptr<const Wavetable> table);  // null removes it
    void setDrums(int track, bool drums);  // this track plays the drum sampler, not the synth
    void setPad(int track, int pad, int param, float value);
    void setSample(int track, int pad, std::shared_ptr<const Sample> sample);  // null: the built-in one
    void setZones(int track, std::shared_ptr<const ZoneSet> zones);  // makes the track a sampler; null: the synth
    void setFx(int track, int param, float value);
    void setCeiling(float decibels) { ceiling_ = decibels; }
    void setTempo(int bpm) { tempo_ = bpm; }
    void setLoop(int start, int end) { loopStart_ = start; loopEnd_ = end; }  // no loop unless end > start
    void play(int fromTick);
    void stop() { play(-1); }
    void preview(int track, int key) { preview_ = track << 8 | key; }
    // A note played by hand: velocity > 0 starts it, 0 ends it. It is not cut by edits or by stop.
    void live(int track, int key, float velocity);
    // The next play() first counts in one bar with the metronome.
    void setCountIn(bool on) { countIn_ = on; }
    void setMetronome(bool on) { metronome_ = on; }
    int position() const { return position_; }
    bool playing() const { return playing_; }

    void render(float *interleavedStereo, uint32_t frames);  // audio thread

private:
    static constexpr uint32_t kMaxEvents = 256;
    static constexpr uint32_t kLive = 256;  // notes played by hand waiting for the audio thread

    void add(int track, uint32_t frame, int key, float velocity);
    void releaseAll();
    void releaseStale();
    void takeLive();
    void click(float *out, uint32_t frames, double from, double ticksPerFrame);

    std::array<std::shared_ptr<PluginHost>, kTracks> pendingPlugin_, plugin_;
    std::array<bool, kTracks> newPlugin_{};
    std::array<Synth, kTracks> synths_;
    double sampleRate_ = 48000;

    std::mutex lock_;
    std::vector<std::vector<SeqEvent>> pending_;
    bool hasPending_ = false;

    std::array<DrumKit, kTracks> kits_;
    std::array<TrackFx, kTracks> fx_;
    Limiter limiter_;
    std::array<std::atomic<bool>, kTracks> drums_{};
    std::array<std::array<std::atomic<float>, DrumKit::kPads * DrumKit::kParamCount>, kTracks> padParams_;
    std::array<std::array<std::atomic<float>, TrackFx::kParamCount>, kTracks> fxParams_;
    std::atomic<float> ceiling_{-0.3f};
    // samples change hands like waves
    std::array<std::shared_ptr<const Sample>, kTracks * DrumKit::kPads> pendingSample_, sample_;
    std::array<std::shared_ptr<const ZoneSet>, kTracks> pendingZones_, zones_;
    std::array<bool, kTracks> newZones_{};
    std::array<bool, kTracks * DrumKit::kPads> newSample_{};

    std::array<std::atomic<uint32_t>, kLive> liveQueue_{};  // one writer, one reader
    std::atomic<uint32_t> liveWritten_{0};
    uint32_t liveRead_ = 0;
    std::atomic<bool> countIn_{false}, metronome_{false};
    double songFrom_ = 0;  // during the count-in the song is silent before this tick
    float clickPhase_ = 0, clickStep_ = 0, clickLevel_ = 0;

    std::atomic<int> tempo_{120};
    std::atomic<int> loopStart_{0}, loopEnd_{0};
    std::array<std::array<std::atomic<float>, Synth::kParamCount>, kTracks> params_;
    // waves change hands under lock_; the replaced table waits in pendingWave_ to be freed by the control thread
    std::array<std::shared_ptr<const Wavetable>, kTracks * 2> pendingWave_;
    std::array<bool, kTracks * 2> newWave_{};
    std::array<std::shared_ptr<const Wavetable>, kTracks * 2> wave_;  // audio thread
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
