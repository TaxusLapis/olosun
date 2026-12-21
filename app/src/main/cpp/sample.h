#pragma once
#include <array>
#include <memory>
#include <vector>

// A loaded or generated recording: 48 kHz, one channel or two interleaved. Never changes once built.
struct Sample {
    static constexpr double kRate = 48000;

    std::vector<float> data;
    int channels = 1;

    size_t frames() const { return data.size() / channels; }

    // value at a fractional frame (4-point Hermite); outside the sample it holds the edge value
    float read(double at, int channel) const {
        const long long n = static_cast<long long>(frames()), i = static_cast<long long>(at);
        auto get = [&](long long f) {
            return data[static_cast<size_t>(f < 0 ? 0 : f >= n ? n - 1 : f) * channels + (channel < channels ? channel : 0)];
        };
        const float t = static_cast<float>(at - static_cast<double>(i));
        const float a = get(i - 1), b = get(i), c = get(i + 1), d = get(i + 2);
        const float c1 = 0.5f * (c - a), c2 = a - 2.5f * b + 2 * c - 0.5f * d, c3 = 0.5f * (d - a) + 1.5f * (b - c);
        return ((c3 * t + c2) * t + c1) * t + b;
    }
};

// One sample of the sampler instrument and the keys and velocities it answers to.
struct Zone {
    enum Param {  // same order as ZoneParam in Sampler.kt
        kRoot, kTune,                     // key the sample was recorded at; fine tune in cents
        kKeyLow, kKeyHigh, kVelLow, kVelHigh,  // velocities in 1..127
        kVolume, kPan,
        kStart, kEnd, kLoopStart, kLoopEnd,  // as shares of the sample
        kLoopMode, kReverse, kCrossfade,     // loop: 0 off, 1 forward, 2 back and forth; crossfade as share of the loop
        kParamCount
    };

    std::shared_ptr<const Sample> sample;
    std::array<float, kParamCount> p{};
};

using ZoneSet = std::vector<Zone>;
