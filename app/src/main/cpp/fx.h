#pragma once
#include <array>
#include <cstdint>
#include <vector>

// The effects of one track, in this order: EQ, compressor, delay, reverb. No Android code.
class TrackFx {
public:
    enum Param {  // same order as FxParam in Fx.kt
        kEqLow, kEqMid, kEqMidFreq, kEqHigh,                      // gains in dB
        kCompThreshold, kCompRatio, kCompAttack, kCompRelease, kCompGain,  // dB, :1, seconds, seconds, dB
        kDelayMix, kDelayTime, kDelayFeedback,                    // time: 0 1/16, 1 1/8, 2 3/16, 3 1/4, 4 1/2
        kReverbMix, kReverbSize, kReverbDamp,
        kParamCount
    };

    TrackFx();
    static float preset(int param);
    void prepare(double sampleRate);
    void set(int param, float value);  // audio thread; out-of-range values are clamped
    void setTempo(float bpm) { tempo_ = bpm; }
    void process(float *left, float *right, uint32_t frames);  // audio thread

private:
    struct Biquad {
        float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
        float z1[2] = {}, z2[2] = {};
        float run(float x, int side) {
            const float y = b0 * x + z1[side];
            z1[side] = b1 * x - a1 * y + z2[side];
            z2[side] = b2 * x - a2 * y;
            return y;
        }
    };
    // one delay line read where it is written
    struct Line {
        std::vector<float> data;
        size_t at = 0;
        float low = 0;
    };

    void equalize(float *left, float *right, uint32_t frames);
    void compress(float *left, float *right, uint32_t frames);
    void delay(float *left, float *right, uint32_t frames);
    void reverb(float *left, float *right, uint32_t frames);

    static constexpr int kCombs = 6, kPasses = 2;

    double sampleRate_ = 48000;
    float tempo_ = 120;
    std::array<float, kParamCount> p_{};
    std::array<Biquad, 3> bands_{};
    std::array<float, 4> tuned_{};  // the EQ settings the bands were computed for
    float envelope_ = 0;            // compressor, in dB over the threshold
    std::array<std::vector<float>, 2> echo_;
    size_t echoAt_ = 0;
    float echoLow_[2] = {};
    std::array<std::array<Line, kCombs>, 2> combs_;
    std::array<std::array<Line, kPasses>, 2> passes_;
    bool echoing_ = false, ringing_ = false;  // whether delay and reverb hold something
};

// Keeps the sum of all tracks under the ceiling: turns down at once, comes back slowly.
class Limiter {
public:
    void prepare(double sampleRate);
    void setCeiling(float decibels);
    void process(float *interleavedStereo, uint32_t frames);

private:
    float ceiling_ = 0.966f, gain_ = 1, release_ = 0.0003f;
};
