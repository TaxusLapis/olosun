#pragma once
#include <array>
#include <cstdint>
#include <vector>

#include "note_event.h"
#include "sample.h"

// The drum sampler: ten pads, each playing one sample once per note. Own generated kit unless a pad has
// its own sample. No Android code, one instance per track.
class DrumKit {
public:
    static constexpr int kPads = 10;
    // General MIDI keys in pad order; same list and order as drumKeys in PianoRoll.kt
    static constexpr std::array<int, kPads> kKeys = {49, 51, 50, 46, 47, 45, 42, 39, 38, 36};
    static constexpr int kOpenHat = 3, kClosedHat = 6;

    enum Param { kLevel, kTune, kDecay, kPan, kParamCount };  // same order as PadParam in Kit.kt

    static const Sample &builtin(int pad);  // generated on first use; not on the audio thread
    void prepare(double sampleRate);
    void set(int pad, int param, float value);  // audio thread; out-of-range values are clamped
    // audio thread; the caller keeps the sample alive while it is set, null returns to the built-in one
    void setSample(int pad, const Sample *sample);
    // Audio thread. Overwrites left and right; events must be sorted by frame. Note offs do nothing.
    void render(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames);

private:
    struct Pad {
        std::array<float, kParamCount> p{0.8f, 0, 1, 0};
        const Sample *sample = nullptr;
        double at = -1;  // position in the sample, below zero while silent
        float velocity = 0;
    };
    void play(Pad &pad, float *left, float *right, uint32_t frames);

    double sampleRate_ = Sample::kRate;
    std::array<Pad, kPads> pads_{};
};
