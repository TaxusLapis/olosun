#include "drums.h"

#include <algorithm>
#include <cmath>

namespace {

constexpr float kTwoPi = 6.2831853f;

struct Noise {
    uint32_t seed;
    float next() {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        return static_cast<float>(seed >> 8) / 8388608.0f - 1;
    }
};

// one-pole high-pass, enough to take the body out of noise
struct HighPass {
    float a, low = 0;
    explicit HighPass(float hz) : a(1 - std::exp(-kTwoPi * hz / static_cast<float>(Sample::kRate))) {}
    float run(float x) {
        low += a * (x - low);
        return x - low;
    }
};

// Six square waves at unrelated pitches, the classic recipe for cymbals.
float metal(float t) {
    float sum = 0;
    for (float hz : {205.3f, 304.4f, 369.6f, 522.7f, 540.0f, 800.0f}) {
        const float x = t * hz * 1.6f;
        sum += x - std::floor(x) < 0.5f ? 1.0f : -1.0f;
    }
    return sum / 6;
}

// sine falling from `from` to `to` Hz, as a drum head does when struck
float drop(float t, float from, float to, float speed) {
    return std::sin(kTwoPi * (to * t + (from - to) * (1 - std::exp(-t * speed)) / speed));
}

std::vector<float> make(float seconds, int pad) {
    std::vector<float> out(static_cast<size_t>(seconds * Sample::kRate));
    Noise noise{0x9e3779b9u + static_cast<uint32_t>(pad)};
    HighPass high(pad == 7 ? 900.0f : pad == 8 ? 1500.0f : 7000.0f), again(pad == 7 ? 900.0f : 7000.0f);
    for (size_t i = 0; i < out.size(); ++i) {
        const float t = static_cast<float>(i / Sample::kRate);
        const float n = noise.next();
        float x = 0;
        switch (DrumKit::kKeys[pad]) {
            case 36: x = drop(t, 160, 45, 30) * std::exp(-t * 9) + 0.3f * n * std::exp(-t * 500); break;
            case 38: x = 0.6f * drop(t, 260, 180, 40) * std::exp(-t * 22) + 0.8f * high.run(n) * std::exp(-t * 17); break;
            case 39: {  // three hands a few milliseconds apart, then the room
                const float burst = t < 0.03f ? std::exp(-std::fmod(t, 0.01f) * 350) : std::exp(-(t - 0.03f) * 20);
                x = again.run(high.run(n)) * burst;
                break;
            }
            case 42: x = again.run(high.run(0.7f * metal(t) + 0.5f * n)) * std::exp(-t * 70); break;
            case 46: x = again.run(high.run(0.7f * metal(t) + 0.5f * n)) * std::exp(-t * 9); break;
            case 45: x = drop(t, 140, 90, 20) * std::exp(-t * 9) + 0.15f * n * std::exp(-t * 80); break;
            case 47: x = drop(t, 200, 130, 20) * std::exp(-t * 10) + 0.15f * n * std::exp(-t * 80); break;
            case 50: x = drop(t, 270, 180, 20) * std::exp(-t * 11) + 0.15f * n * std::exp(-t * 80); break;
            case 49: x = high.run(0.5f * metal(t * 1.3f) + 0.8f * n) * std::exp(-t * 2.8f); break;
            default:  // ride: mostly metal with a bell tone
                x = high.run(metal(t) + 0.15f * n) * std::exp(-t * 3.5f) + 0.15f * std::sin(kTwoPi * 880 * t) * std::exp(-t * 6);
        }
        out[i] = x;
    }
    float peak = 0;
    for (float v : out) peak = std::max(peak, std::fabs(v));
    const size_t tail = std::min<size_t>(480, out.size());  // ends in silence, so it does not click
    for (size_t i = 0; i < out.size(); ++i) {
        out[i] *= 0.9f / peak;
        if (i >= out.size() - tail) out[i] *= static_cast<float>(out.size() - 1 - i) / tail;
    }
    return out;
}

}  // namespace

const Sample &DrumKit::builtin(int pad) {
    static const std::array<Sample, kPads> kit = [] {
        constexpr float kSeconds[kPads] = {1.6f, 1.2f, 0.5f, 0.5f, 0.55f, 0.6f, 0.12f, 0.35f, 0.35f, 0.6f};
        std::array<Sample, kPads> all;
        for (int i = 0; i < kPads; ++i) all[i].data = make(kSeconds[i], i);
        return all;
    }();
    return kit[pad];
}

void DrumKit::prepare(double sampleRate) {
    sampleRate_ = sampleRate;
    for (int i = 0; i < kPads; ++i) {
        builtin(i);
        pads_[i].at = -1;
    }
}

void DrumKit::set(int pad, int param, float value) {
    constexpr float kMin[kParamCount] = {0, -24, 0.02f, -1}, kMax[kParamCount] = {1, 24, 1, 1};
    if (pad < 0 || pad >= kPads || param < 0 || param >= kParamCount || !std::isfinite(value)) return;
    pads_[pad].p[param] = std::clamp(value, kMin[param], kMax[param]);
}

void DrumKit::setSample(int pad, const Sample *sample) {
    if (pad < 0 || pad >= kPads || pads_[pad].sample == sample) return;
    pads_[pad].sample = sample;
    pads_[pad].at = -1;
}

void DrumKit::play(Pad &pad, float *left, float *right, uint32_t frames) {
    const Sample &s = pad.sample ? *pad.sample : builtin(static_cast<int>(&pad - pads_.data()));
    const double step = std::exp2(pad.p[kTune] / 12) * Sample::kRate / sampleRate_;
    // a shortened pad fades out over its share of the sample
    const double length = pad.p[kDecay] * s.frames();
    const bool shortened = pad.p[kDecay] < 1;
    const float level = 0.5f * pad.p[kLevel] * pad.velocity;
    const float toLeft = level * (1 - std::max(0.0f, pad.p[kPan])), toRight = level * (1 + std::min(0.0f, pad.p[kPan]));
    for (uint32_t i = 0; i < frames; ++i) {
        if (pad.at + 1 >= static_cast<double>(s.frames()) || pad.at >= length) {
            pad.at = -1;
            return;
        }
        float fade = 1;
        if (shortened) {
            const float rest = static_cast<float>(1 - pad.at / length);
            fade = rest * rest;
        }
        const float x = s.read(pad.at, 0);
        left[i] += x * fade * toLeft;
        right[i] += (s.channels > 1 ? s.read(pad.at, 1) : x) * fade * toRight;
        pad.at += step;
    }
}

void DrumKit::render(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames) {
    std::fill(left, left + frames, 0.0f);
    std::fill(right, right + frames, 0.0f);
    uint32_t done = 0, next = 0;
    while (done < frames) {
        for (; next < count && events[next].frame <= done; ++next) {
            const NoteEvent &e = events[next];
            const auto key = std::find(kKeys.begin(), kKeys.end(), e.key);
            if (e.velocity <= 0 || key == kKeys.end()) continue;
            const int pad = static_cast<int>(key - kKeys.begin());
            pads_[pad].at = 0;
            pads_[pad].velocity = e.velocity;
            if (pad == kClosedHat) pads_[kOpenHat].at = -1;  // closing the hat ends the open one
        }
        const uint32_t until = next < count ? std::min(events[next].frame, frames) : frames;
        for (auto &pad : pads_)
            if (pad.at >= 0) play(pad, left + done, right + done, until - done);
        done = until;
    }
}
