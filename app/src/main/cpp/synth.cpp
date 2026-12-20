#include "synth.h"

#include <algorithm>
#include <cmath>

namespace {

constexpr uint32_t kControlRate = 16;  // samples between filter updates
constexpr float kSilent = 1e-4f;

struct Range { float min, max, preset; };

// The preset is a bright, slightly detuned saw pluck-lead.
constexpr Range kRanges[Synth::kParamCount] = {
    {0, 5, 0}, {0.05f, 0.95f, 0.5f}, {0, 5, 0}, {0.05f, 0.95f, 0.5f}, {-36, 36, 0}, {-100, 100, 7},
    {0, 1, 0.5f}, {0, 1, 0.2f},
    {0, 2, 0}, {20, 20000, 2500}, {0, 1, 0.2f}, {0, 2, 0}, {20, 20000, 18000}, {0, 1, 0},
    {0, 1, 0},
    {0, 1, 0.1f}, {-6, 6, 2}, {0, 1, 0.5f},
    {0.001f, 10, 0.005f}, {0.001f, 10, 0.2f}, {0, 1, 0.8f}, {0.001f, 10, 0.2f},
    {0.001f, 10, 0.005f}, {0.001f, 10, 0.35f}, {0, 1, 0.2f}, {0.001f, 10, 0.3f},
    {0, 1, 0.8f},
    {0, 1, 0}, {0, 1, 0},
    {1, 8, 1}, {0, 1, 0.3f}, {0, 1, 0.7f},
    {0, 1, 0},
};

// Rounds off the step of a naive saw or pulse so that it folds back far less (PolyBLEP).
float blep(float phase, float step) {
    if (phase < step) {
        const float t = phase / step;
        return t + t - t * t - 1;
    }
    if (phase > 1 - step) {
        const float t = (phase - 1) / step;
        return t * t + t + t + 1;
    }
    return 0;
}

float oscillator(int wave, float phase, float step, float width) {
    switch (wave) {
        case 0: return 2 * phase - 1 - blep(phase, step);
        case 1: {
            float falling = phase - width;
            if (falling < 0) falling += 1;
            return (phase < width ? 1.0f : -1.0f) + blep(phase, step) - blep(falling, step);
        }
        case 2: return 4 * std::fabs(phase - 0.5f) - 1;
        default: return std::sin(2 * static_cast<float>(M_PI) * phase);
    }
}

// wave 4 without a loaded table falls back to the saw
float source(int wave, const Wavetable *table, float position, float phase, float step, float width) {
    if (wave == 4 && table) return table->read(phase, step, position);
    return oscillator(wave == 4 ? 0 : wave, phase, step, width);
}

// place of each saw in a HyperSaw, -1..1; slightly uneven so that the beats do not line up
constexpr float kSpread[Synth::kSaws] = {-1, -0.63f, -0.31f, 0, 0.29f, 0.65f, 1};

float frac(float x) { return x - std::floor(x); }

float saturate(float x, float drive) {
    if (drive <= 0) return x;
    const float gain = 1 + 8 * drive;
    return std::tanh(gain * x) / std::tanh(gain);
}

void wrap(float &phase) {
    if (phase >= 1) phase -= std::floor(phase);
}

}  // namespace

Synth::Synth() {
    for (int i = 0; i < kParamCount; ++i) p_[i] = kRanges[i].preset;
}

float Synth::preset(int param) { return kRanges[param].preset; }

void Synth::prepare(double sampleRate) {
    sampleRate_ = sampleRate;
    voices_ = {};
}

void Synth::set(int param, float value) {
    if (param < 0 || param >= kParamCount || !std::isfinite(value)) return;
    p_[param] = std::clamp(value, kRanges[param].min, kRanges[param].max);
}

// Trapezoidal state variable filter (A. Simper): stable at any cutoff while it moves.
void Synth::Filter::tune(float g, float resonance) {
    k = 2 - 1.94f * resonance;
    a1 = 1 / (1 + g * (g + k));
    a2 = g * a1;
    a3 = g * a2;
}

float Synth::Filter::run(float in, int mode) {
    const float v3 = in - s2;
    const float band = a1 * s1 + a2 * v3;
    const float low = s2 + a2 * s1 + a3 * v3;
    s1 = 2 * band - s1;
    s2 = 2 * low - s2;
    return mode == 0 ? low : mode == 1 ? band : in - k * band - low;
}

float Synth::advance(Envelope &e, int attack) const {
    const float rate = static_cast<float>(sampleRate_);
    // decay and release close 99 % of the distance within their time
    auto toward = [&](float target, float time) { e.level += (target - e.level) * std::min(1.0f, 5 / (time * rate)); };
    switch (e.stage) {
        case 1:
            e.level += 1 / (p_[attack] * rate);
            if (e.level >= 1) {
                e.level = 1;
                e.stage = 2;
            }
            break;
        case 2: toward(p_[attack + 2], p_[attack + 1]); break;
        case 3:
            toward(0, p_[attack + 3]);
            if (e.level < kSilent) e = {};
            break;
        default: break;
    }
    return e.level;
}

void Synth::noteOn(int key, float velocity) {
    const int count = std::lround(p_[kUnison]);
    ++clock_;  // voices of this note carry this age and are not taken twice
    for (int n = 0; n < count; ++n) {
        // the same key again, else a free voice, else the quietest released one, else the oldest
        Voice *pick = nullptr;
        for (auto &v : voices_)
            if (v.age != clock_ && v.amp.stage != 0 && v.key == key && v.held) pick = &v;
        if (!pick)
            for (auto &v : voices_)
                if (v.amp.stage == 0) { pick = &v; break; }
        if (!pick)
            for (auto &v : voices_)
                if (v.age != clock_ && v.amp.stage == 3 && (!pick || v.amp.level < pick->amp.level)) pick = &v;
        if (!pick)
            pick = &*std::min_element(voices_.begin(), voices_.end(),
                                      [](const Voice &a, const Voice &b) { return a.age < b.age; });

        if (pick->amp.stage == 0) {  // a sounding voice keeps phase and filter state, so it does not click
            *pick = {};
            // different starting points, else a stack begins as one loud comb
            pick->phase1 = pick->phase2 = frac(n * 0.37f);
            for (int i = 0; i < kSaws; ++i) {
                pick->saws1[i] = frac((i + n * kSaws) * 0.618f);
                pick->saws2[i] = frac((i + n * kSaws) * 0.618f + 0.5f);
            }
        }
        pick->key = key;
        pick->held = true;
        pick->velocity = velocity;
        pick->age = clock_;
        pick->offset = count == 1 ? 0 : 2.0f * n / (count - 1) - 1;
        pick->level = 1 / std::sqrt(static_cast<float>(count));
        pick->amp.stage = 1;
        pick->filter.stage = 1;
    }
}

void Synth::noteOff(int key) {
    for (auto &v : voices_) {
        if (!v.held || v.key != key) continue;
        v.held = false;
        v.amp.stage = 3;
        v.filter.stage = 3;
    }
}

void Synth::renderVoice(Voice &v, float *left, float *right, uint32_t frames) {
    const float rate = static_cast<float>(sampleRate_);
    const float base = 440 * std::exp2((v.key - 69 + v.offset * p_[kUniDetune] * 0.5f) / 12.0f);
    v.step1 = std::min(base / rate, 0.45f);
    v.step2 = std::min(base * std::exp2((p_[kOsc2Semi] + p_[kOsc2Fine] / 100) / 12) / rate, 0.45f);
    const int wave1 = std::lround(p_[kOsc1Wave]), wave2 = std::lround(p_[kOsc2Wave]);
    const int mode1 = std::lround(p_[kF1Mode]), mode2 = std::lround(p_[kF2Mode]);
    const bool parallel = p_[kRouting] >= 0.5f;
    const float follow = p_[kKeyTrack] * (v.key - 60) / 12.0f;  // octaves

    const float pan = v.offset * p_[kUniWidth];
    const float toLeft = v.level * (1 - std::max(0.0f, pan)), toRight = v.level * (1 + std::min(0.0f, pan));
    const float fm = p_[kFm] * p_[kFm];  // in cycles; squared so the low end of the knob stays fine

    // HyperSaw: each saw's detune as a frequency ratio
    std::array<float, kSaws> ratio1{}, ratio2{};
    for (int i = 0; i < kSaws; ++i) {
        ratio1[i] = std::exp2(kSpread[i] * p_[kOsc1Width] / 24);  // +/- 50 cents at full spread
        ratio2[i] = std::exp2(kSpread[i] * p_[kOsc2Width] / 24);
    }
    auto hyper = [](std::array<float, kSaws> &phases, const std::array<float, kSaws> &ratios, float step, float bend) {
        float sum = 0;
        for (int i = 0; i < kSaws; ++i) {
            const float s = std::min(step * ratios[i], 0.45f);
            sum += oscillator(0, frac(phases[i] + bend), s, 0);
            wrap(phases[i] += s);
        }
        return sum * 0.378f;  // 1 / sqrt(7)
    };

    float envelope = v.filter.level;
    for (uint32_t i = 0; i < frames && v.amp.stage != 0; ++i) {
        if (i % kControlRate == 0) {
            const float shift = std::exp2(follow + p_[kEnvAmount] * envelope);
            auto g = [&](int cutoff) {
                return std::tan(static_cast<float>(M_PI) * std::clamp(p_[cutoff] * shift, 20.0f, 0.45f * rate) / rate);
            };
            v.f1.tune(g(kF1Cutoff), p_[kF1Reso]);
            v.f2.tune(g(kF2Cutoff), p_[kF2Reso]);
        }
        envelope = advance(v.filter, kFilterAttack);

        const float two = wave2 == 5 ? hyper(v.saws2, ratio2, v.step2, 0)
                                     : source(wave2, tables_[1], p_[kOsc2Pos], v.phase2, v.step2, p_[kOsc2Width]);
        const float bend = fm * two;
        const float one = wave1 == 5 ? hyper(v.saws1, ratio1, v.step1, bend)
                                     : source(wave1, tables_[0], p_[kOsc1Pos], frac(v.phase1 + bend), v.step1,
                                              p_[kOsc1Width]);
        float x = (1 - p_[kOscMix]) * one + p_[kOscMix] * two +
                  p_[kSubLevel] * oscillator(1, v.phaseSub, v.step1 / 2, 0.5f);
        wrap(v.phase1 += v.step1);
        wrap(v.phase2 += v.step2);
        wrap(v.phaseSub += v.step1 / 2);

        x = parallel ? 0.5f * (v.f1.run(saturate(x, p_[kDrive]), mode1) + v.f2.run(saturate(x, p_[kDrive]), mode2))
                     : v.f2.run(saturate(v.f1.run(x, mode1), p_[kDrive]), mode2);
        const float y = x * advance(v.amp, kAmpAttack) * v.velocity;
        left[i] += y * toLeft;
        right[i] += y * toRight;
    }
}

void Synth::render(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames) {
    std::fill(left, left + frames, 0.0f);
    std::fill(right, right + frames, 0.0f);
    uint32_t done = 0, next = 0;
    while (done < frames) {
        for (; next < count && events[next].frame <= done; ++next) {
            const NoteEvent &e = events[next];
            if (e.velocity > 0) noteOn(e.key, e.velocity);
            else noteOff(e.key);
        }
        const uint32_t until = next < count ? std::min(events[next].frame, frames) : frames;
        for (auto &v : voices_)
            if (v.amp.stage != 0) renderVoice(v, left + done, right + done, until - done);
        done = until;
    }
    const float level = 0.3f * p_[kVolume];  // headroom for chords
    for (uint32_t i = 0; i < frames; ++i) {
        left[i] *= level;
        right[i] *= level;
    }
}
