#include "fx.h"

#include <algorithm>
#include <cmath>

namespace {

constexpr float kTwoPi = 6.2831853f;

struct Range { float min, max, preset; };

// every preset leaves the sound untouched
constexpr Range kRanges[TrackFx::kParamCount] = {
    {-18, 18, 0}, {-18, 18, 0}, {100, 8000, 1000}, {-18, 18, 0},
    {-48, 0, 0}, {1, 20, 4}, {0.001f, 0.2f, 0.01f}, {0.02f, 1, 0.15f}, {0, 24, 0},
    {0, 1, 0}, {0, 4, 1}, {0, 0.9f, 0.35f},
    {0, 1, 0}, {0, 1, 0.5f}, {0, 1, 0.5f},
};

// comb and all-pass lengths at 44.1 kHz from the public-domain Freeverb
constexpr int kCombLength[] = {1116, 1188, 1277, 1356, 1422, 1491};
constexpr int kPassLength[] = {556, 441};
constexpr double kEchoSeconds = 3;

float fromDecibels(float db) { return std::pow(10.0f, db / 20); }

}  // namespace

TrackFx::TrackFx() {
    for (int i = 0; i < kParamCount; ++i) p_[i] = kRanges[i].preset;
}

float TrackFx::preset(int param) { return kRanges[param].preset; }

void TrackFx::set(int param, float value) {
    if (param < 0 || param >= kParamCount || !std::isfinite(value)) return;
    p_[param] = std::clamp(value, kRanges[param].min, kRanges[param].max);
}

void TrackFx::prepare(double sampleRate) {
    sampleRate_ = sampleRate;
    bands_ = {};
    tuned_ = {};
    envelope_ = 0;
    for (auto &side : echo_) side.assign(static_cast<size_t>(sampleRate * kEchoSeconds), 0.0f);
    echoAt_ = 0;
    echoLow_[0] = echoLow_[1] = 0;
    const double scale = sampleRate / 44100;
    for (int side = 0; side < 2; ++side) {
        // the right side is a little longer, which makes the room wide
        for (int i = 0; i < kCombs; ++i)
            combs_[side][i] = {std::vector<float>(static_cast<size_t>((kCombLength[i] + 23 * side) * scale), 0.0f), 0, 0};
        for (int i = 0; i < kPasses; ++i)
            passes_[side][i] = {std::vector<float>(static_cast<size_t>((kPassLength[i] + 23 * side) * scale), 0.0f), 0, 0};
    }
    echoing_ = ringing_ = false;
}

// Shelves and bell from R. Bristow-Johnson's Audio EQ Cookbook.
void TrackFx::equalize(float *left, float *right, uint32_t frames) {
    const std::array<float, 4> wanted = {p_[kEqLow], p_[kEqMid], p_[kEqMidFreq], p_[kEqHigh]};
    if (wanted[0] == 0 && wanted[1] == 0 && wanted[3] == 0) {
        bands_ = {};
        tuned_ = {};
        return;
    }
    if (wanted != tuned_) {
        tuned_ = wanted;
        const float rate = static_cast<float>(sampleRate_);
        auto set = [](Biquad &f, float b0, float b1, float b2, float a0, float a1, float a2) {
            f.b0 = b0 / a0, f.b1 = b1 / a0, f.b2 = b2 / a0, f.a1 = a1 / a0, f.a2 = a2 / a0;
        };
        auto shelf = [&](Biquad &f, float hz, float db, float sign) {  // sign +1 low shelf, -1 high shelf
            const float A = std::pow(10.0f, db / 40), w = kTwoPi * hz / rate, c = std::cos(w) * sign;
            const float alpha = std::sin(w) * 0.7071f, r = 2 * std::sqrt(A) * alpha;
            set(f, A * ((A + 1) - (A - 1) * c + r), sign * 2 * A * ((A - 1) - (A + 1) * c),
                A * ((A + 1) - (A - 1) * c - r), (A + 1) + (A - 1) * c + r, sign * -2 * ((A - 1) + (A + 1) * c),
                (A + 1) + (A - 1) * c - r);
        };
        shelf(bands_[0], 200, wanted[0], 1);
        shelf(bands_[2], 4000, wanted[3], -1);
        const float A = std::pow(10.0f, wanted[1] / 40), w = kTwoPi * std::min(wanted[2], 0.45f * rate) / rate;
        const float alpha = std::sin(w) / 2;  // Q = 1
        set(bands_[1], 1 + alpha * A, -2 * std::cos(w), 1 - alpha * A, 1 + alpha / A, -2 * std::cos(w), 1 - alpha / A);
    }
    for (auto &band : bands_)
        for (uint32_t i = 0; i < frames; ++i) {
            left[i] = band.run(left[i], 0);
            right[i] = band.run(right[i], 1);
        }
}

void TrackFx::compress(float *left, float *right, uint32_t frames) {
    const float rate = static_cast<float>(sampleRate_);
    const float threshold = p_[kCompThreshold], slope = 1 - 1 / p_[kCompRatio];
    const float attack = 1 - std::exp(-1 / (p_[kCompAttack] * rate));
    const float release = 1 - std::exp(-1 / (p_[kCompRelease] * rate));
    const float makeup = fromDecibels(p_[kCompGain]);
    if (threshold >= 0 && makeup == 1 && envelope_ == 0) return;
    for (uint32_t i = 0; i < frames; ++i) {
        const float peak = std::max(std::fabs(left[i]), std::fabs(right[i]));
        const float over = std::max(0.0f, 20 * std::log10(peak + 1e-9f) - threshold);
        envelope_ += (over - envelope_) * (over > envelope_ ? attack : release);
        if (envelope_ < 1e-3f) envelope_ = 0;
        const float gain = fromDecibels(-envelope_ * slope) * makeup;
        left[i] *= gain;
        right[i] *= gain;
    }
}

void TrackFx::delay(float *left, float *right, uint32_t frames) {
    const float mix = p_[kDelayMix];
    const size_t size = echo_[0].size();
    if (mix <= 0 || !size) {
        if (echoing_)  // turned off: the next echo starts from silence
            for (auto &side : echo_) std::fill(side.begin(), side.end(), 0.0f);
        echoing_ = false;
        return;
    }
    echoing_ = true;
    constexpr float kBeats[] = {0.25f, 0.5f, 0.75f, 1, 2};
    const double wanted = 60.0 / tempo_ * kBeats[std::lround(p_[kDelayTime])] * sampleRate_;
    const size_t back = std::clamp<size_t>(static_cast<size_t>(wanted), 1, size - 1);
    float *sides[2] = {left, right};
    for (uint32_t i = 0; i < frames; ++i) {
        for (int side = 0; side < 2; ++side) {
            const float late = echo_[side][(echoAt_ + size - back) % size];
            echoLow_[side] += 0.5f * (late - echoLow_[side]);  // each repeat a little duller
            echo_[side][echoAt_] = sides[side][i] + p_[kDelayFeedback] * echoLow_[side];
            sides[side][i] += mix * late;
        }
        echoAt_ = (echoAt_ + 1) % size;
    }
}

void TrackFx::reverb(float *left, float *right, uint32_t frames) {
    const float mix = p_[kReverbMix];
    if (mix <= 0 || combs_[0][0].data.empty()) {
        if (ringing_) {
            for (auto &side : combs_)
                for (auto &line : side) std::fill(line.data.begin(), line.data.end(), 0.0f), line.low = 0;
            for (auto &side : passes_)
                for (auto &line : side) std::fill(line.data.begin(), line.data.end(), 0.0f);
        }
        ringing_ = false;
        return;
    }
    ringing_ = true;
    const float feedback = 0.7f + 0.28f * p_[kReverbSize], damp = 0.4f * p_[kReverbDamp];
    float *sides[2] = {left, right};
    for (uint32_t i = 0; i < frames; ++i) {
        const float in = 0.03f * (left[i] + right[i]);
        for (int side = 0; side < 2; ++side) {
            float wet = 0;
            for (auto &line : combs_[side]) {
                const float y = line.data[line.at];
                line.low = y * (1 - damp) + line.low * damp;
                line.data[line.at] = in + line.low * feedback;
                if (++line.at == line.data.size()) line.at = 0;
                wet += y;
            }
            for (auto &line : passes_[side]) {
                const float y = line.data[line.at];
                line.data[line.at] = wet + y * 0.5f;
                if (++line.at == line.data.size()) line.at = 0;
                wet = y - wet;
            }
            sides[side][i] += mix * (wet * 2 - 0.3f * sides[side][i]);
        }
    }
}

void TrackFx::process(float *left, float *right, uint32_t frames) {
    equalize(left, right, frames);
    compress(left, right, frames);
    delay(left, right, frames);
    reverb(left, right, frames);
}

void Limiter::prepare(double sampleRate) {
    release_ = static_cast<float>(1 - std::exp(-1 / (0.1 * sampleRate)));
    gain_ = 1;
}

void Limiter::setCeiling(float decibels) {
    if (std::isfinite(decibels)) ceiling_ = fromDecibels(std::clamp(decibels, -24.0f, 0.0f));
}

// shortcut: no look-ahead, so a sudden peak bends the wave for a moment; add a delay line if that is heard
void Limiter::process(float *out, uint32_t frames) {
    for (uint32_t i = 0; i < frames; ++i) {
        const float peak = std::max(std::fabs(out[2 * i]), std::fabs(out[2 * i + 1]));
        const float wanted = peak > ceiling_ ? ceiling_ / peak : 1;
        gain_ = wanted < gain_ ? wanted : gain_ + (wanted - gain_) * release_;
        out[2 * i] *= gain_;
        out[2 * i + 1] *= gain_;
    }
}
