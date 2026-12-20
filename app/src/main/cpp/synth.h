#pragma once
#include <array>

#include "note_event.h"
#include "wavetable.h"

// The built-in synthesizer: two oscillators and a sub, two filters with saturation, amp and filter envelope.
// Own design in the spirit of virtual-analogue hardware. No Android code, one instance per track.
class Synth {
public:
    static constexpr int kVoices = 16;
    static constexpr int kSaws = 7;  // in one HyperSaw oscillator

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
        kFm,                 // how far oscillator 2 bends the phase of oscillator 1; same order as SynthParam in Sound.kt
        kParamCount
    };

    Synth();
    static float preset(int param);  // the value a new synth starts with
    void prepare(double sampleRate);
    void set(int param, float value);  // audio thread; out-of-range values are clamped

    // audio thread; the caller keeps the table alive while it is set, null removes it
    void setTable(int oscillator, const Wavetable *table) { tables_[oscillator & 1] = table; }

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
    };

    void noteOn(int key, float velocity);
    void noteOff(int key);
    void renderVoice(Voice &voice, float *left, float *right, uint32_t frames);
    float advance(Envelope &envelope, int attack) const;  // attack = index of the envelope's first parameter

    double sampleRate_ = 48000;
    const Wavetable *tables_[2] = {nullptr, nullptr};
    std::array<float, kParamCount> p_{};
    std::array<Voice, kVoices> voices_{};
    unsigned clock_ = 0;
};
