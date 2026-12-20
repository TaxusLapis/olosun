#pragma once
#include <vector>

// A user's waveform: one or more cycles of kSize samples, pre-filtered per octave so high notes do not alias.
// Built on the control thread; read() is for the audio thread.
class Wavetable {
public:
    static constexpr int kSize = 2048;
    static constexpr int kMaxFrames = 256;

    Wavetable(const float *samples, int frames);  // frames * kSize samples

    // phase 0..1, step = phase per output sample, position 0..1 from the first to the last frame
    float read(float phase, float step, float position) const;

private:
    static constexpr int kLevels = 11;  // level l keeps the harmonics up to 1024 >> l

    int frames_;
    std::vector<float> data_;  // [level][frame][kSize]
};
