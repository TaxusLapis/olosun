#pragma once
#include <array>
#include <vector>

#include "note_event.h"
#include "sample.h"
#include "wavetable.h"

// The built-in synthesizer: two oscillators and a sub, two filters with saturation, amp and filter envelope.
// Two LFOs, a modulation matrix, distortion, chorus, phaser and an arpeggiator.
// Own design in the spirit of virtual-analogue hardware. No Android code, one instance per track.
class Synth {
public:
    static constexpr int kVoices = 16;
    static constexpr int kSaws = 7;  // in one HyperSaw oscillator
    static constexpr int kSlots = 4;  // of the modulation matrix
    static constexpr int kArpKeys = 16;

    // what a matrix slot reads and what it moves; same order as the name lists in SynthPage.kt
    enum Source { kNoSource, kLfo1, kLfo2, kFilterEnvelope, kVelocity, kKey, kSourceCount };
    enum Target { kPitch, kPitch2, kCutoff, kResonance, kShape, kPosition, kBalance, kFmDepth, kLevel, kPan, kTargetCount };

    enum Param {
        kOsc1Wave, kOsc1Width, kOsc2Wave, kOsc2Width, kOsc2Semi, kOsc2Fine,  // wave: 0 saw, 1 pulse, 2 triangle, 3 sine, 4 own, 5 HyperSaw
        kOscMix, kSubLevel,
        kF1Mode, kF1Cutoff, kF1Reso, kF2Mode, kF2Cutoff, kF2Reso,  // mode: 0 low, 1 band, 2 high; cutoff in Hz
        kRouting,                                                   // 0 one after the other, 1 side by side
        kDrive, kEnvAmount, kKeyTrack,                              // envelope amount in octaves
        kAmpAttack, kAmpDecay, kAmpSustain, kAmpRelease,            // times in seconds
        kFilterAttack, kFilterDecay, kFilterSustain, kFilterRelease,
        kVolume,
        kOsc1Pos, kOsc2Pos,  // position in an own wavetable
        kUnison,             // voices per note
        kUniDetune, kUniWidth,
        kFm,                 // how far oscillator 2 bends the phase of oscillator 1
        kLfo1Rate, kLfo1Shape, kLfo2Rate, kLfo2Shape,  // rate in Hz; shape: 0 sine, 1 triangle, 2 saw, 3 square, 4 random
        kMod1Source, kMod1Target, kMod1Amount,         // slot n starts at kMod1Source + 3 * n
        kMod2Source, kMod2Target, kMod2Amount,
        kMod3Source, kMod3Target, kMod3Amount,
        kMod4Source, kMod4Target, kMod4Amount,
        kDistortion, kChorus, kChorusRate, kPhaser, kPhaserRate,
        kArpMode, kArpRate, kArpOctaves, kArpGate,  // mode: 0 off, 1 up, 2 down, 3 up and down, 4 random, 5 as played
        kParamCount  // same order as SynthParam in Sound.kt
    };

    Synth();
    static float preset(int param);  // the value a new synth starts with
    void prepare(double sampleRate);
    void set(int param, float value);  // audio thread; out-of-range values are clamped
    void setTempo(float bpm) { tempo_ = bpm; }  // audio thread; paces the arpeggiator

    // audio thread; the caller keeps the table alive while it is set, null removes it
    void setTable(int oscillator, const Wavetable *table) { tables_[oscillator & 1] = table; }

    // Audio thread; the caller keeps the zones alive while they are set. With zones this is the sampler: its voices
    // play samples instead of the oscillators, through the same filters, envelopes and modulation. null: the synth.
    void setZones(const ZoneSet *zones);

    // Audio thread. Overwrites left and right; events must be sorted by frame.
    void render(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames);

private:
    struct Envelope {
        float level = 0;
        int stage = 0;  // 0 idle, 1 attack, 2 decay and sustain, 3 release
    };
    struct Filter {
        float a1 = 0, a2 = 0, a3 = 0, k = 2, s1 = 0, s2 = 0;
        void tune(float g, float resonance);
        float run(float in, int mode);
    };
    struct Voice {
        int key = -1;
        bool held = false;
        float velocity = 0;
        float step1 = 0, step2 = 0;  // phase per sample
        float phase1 = 0, phase2 = 0, phaseSub = 0;
        std::array<float, kSaws> saws1{}, saws2{};  // HyperSaw phases
        float offset = 0;  // place in the unison stack, -1..1
        float level = 1;   // so that a stack is not louder than one voice
        unsigned age = 0;
        Envelope amp, filter;
        Filter f1, f2;
        const Zone *zone = nullptr;  // sampler voices only
        double at = 0;               // frame in the sample
        int direction = 1;
        bool looping = false;  // has reached the loop
        Filter f1r, f2r;       // right channel of a stereo sample
        float lfoPhase[2] = {0, 0};
        float lfoHeld[2] = {0, 0};  // the value of the random shape until the next cycle
    };

    void noteOn(int key, float velocity);
    void noteOff(int key);
    Voice &take(int key);  // the voice the next note should use
    void startVoice(int key, float velocity, const Zone *zone);
    bool readZone(Voice &voice, double step, float &left, float &right) const;  // false at the end of the sample
    void renderVoice(Voice &voice, float *left, float *right, uint32_t frames);
    float advance(Envelope &envelope, int attack) const;  // attack = index of the envelope's first parameter
    float random();  // -1..1
    float lfo(const Voice &voice, int which) const;
    void arpKey(const NoteEvent &event);
    void arpStep();
    void arpReset();
    void effects(float *left, float *right, uint32_t frames);

    double sampleRate_ = 48000;
    const Wavetable *tables_[2] = {nullptr, nullptr};
    std::array<float, kParamCount> p_{};
    std::array<Voice, kVoices> voices_{};
    unsigned clock_ = 0;
    unsigned seed_ = 1;
    float tempo_ = 120;
    const ZoneSet *zones_ = nullptr;

    struct ArpKey {
        int key;
        float velocity;
    };
    std::array<ArpKey, kArpKeys> arpKeys_{};  // in the order they were pressed
    int arpCount_ = 0, arpIndex_ = 0, arpSounding_ = -1;
    bool arpOn_ = false;
    double stepIn_ = 0, gateIn_ = 0;  // samples

    std::array<std::vector<float>, 2> delay_;  // chorus
    size_t delayAt_ = 0;
    float chorusPhase_ = 0, phaserPhase_ = 0;
    float allpass_[2][4] = {};
    float feedback_[2] = {};
};
