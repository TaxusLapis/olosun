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
    {0.02f, 40, 5}, {0, 4, 0}, {0.02f, 40, 0.5f}, {0, 4, 1},
    {0, 5, 0}, {0, 9, 0}, {-1, 1, 0}, {0, 5, 0}, {0, 9, 2}, {-1, 1, 0},
    {0, 5, 0}, {0, 9, 4}, {-1, 1, 0}, {0, 5, 0}, {0, 9, 9}, {-1, 1, 0},
    {0, 1, 0}, {0, 1, 0}, {0.05f, 8, 0.8f}, {0, 1, 0}, {0.02f, 8, 0.3f},
    {0, 5, 0}, {0, 3, 2}, {1, 4, 1}, {0.05f, 1, 0.5f},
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
    for (auto &line : delay_) line.assign(static_cast<size_t>(sampleRate * 0.03) + 2, 0.0f);
    delayAt_ = 0;
    std::fill(&allpass_[0][0], &allpass_[0][0] + 8, 0.0f);
    feedback_[0] = feedback_[1] = 0;
    arpReset();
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

void Synth::setZones(const ZoneSet *zones) {
    if (zones == zones_) return;
    for (auto &v : voices_) {  // move sounding voices to the new zones; the old ones are about to go away
        const size_t i = v.zone && zones_ ? static_cast<size_t>(v.zone - zones_->data()) : 0;
        if (v.zone && zones && i < zones->size() && (*zones)[i].sample == v.zone->sample) {
            v.zone = &(*zones)[i];
        } else {
            v.amp = {};
            v.held = false;
            v.zone = nullptr;
        }
    }
    zones_ = zones;
}

// the same key again, else a free voice, else the quietest released one, else the oldest
Synth::Voice &Synth::take(int key) {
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
    return *pick;
}

void Synth::startVoice(int key, float velocity, const Zone *zone) {
    const int count = std::lround(p_[kUnison]);
    for (int n = 0; n < count; ++n) {
        Voice &v = take(key);
        // a sounding oscillator voice keeps phase and filter state, so it does not click; a sample starts over
        if (v.amp.stage == 0 || zone) {
            v = {};
            v.lfoHeld[0] = random();
            v.lfoHeld[1] = random();
            // different starting points, else a stack begins as one loud comb
            v.phase1 = v.phase2 = frac(n * 0.37f);
            for (int i = 0; i < kSaws; ++i) {
                v.saws1[i] = frac((i + n * kSaws) * 0.618f);
                v.saws2[i] = frac((i + n * kSaws) * 0.618f + 0.5f);
            }
        }
        v.zone = zone;
        if (zone) {
            const double frames = static_cast<double>(zone->sample->frames());
            v.direction = zone->p[Zone::kReverse] >= 0.5f ? -1 : 1;
            v.at = v.direction > 0 ? zone->p[Zone::kStart] * frames : std::max(0.0, zone->p[Zone::kEnd] * frames - 1);
        }
        v.key = key;
        v.held = true;
        v.velocity = velocity;
        v.age = clock_;
        v.offset = count == 1 ? 0 : 2.0f * n / (count - 1) - 1;
        v.level = 1 / std::sqrt(static_cast<float>(count));
        v.amp.stage = 1;
        v.filter.stage = 1;
    }
}

void Synth::noteOn(int key, float velocity) {
    ++clock_;  // voices of this note carry this age and are not taken twice
    if (!zones_) {
        startVoice(key, velocity, nullptr);
        return;
    }
    const int strength = std::clamp(static_cast<int>(std::lround(velocity * 127)), 1, 127);
    for (const Zone &zone : *zones_) {  // every zone that covers the note sounds, as layers
        if (!zone.sample || zone.sample->frames() < 2) continue;
        if (key < zone.p[Zone::kKeyLow] || key > zone.p[Zone::kKeyHigh]) continue;
        if (strength < zone.p[Zone::kVelLow] || strength > zone.p[Zone::kVelHigh]) continue;
        startVoice(key, velocity, &zone);
    }
}

// One output frame of a sampler voice, then moves on by `step` frames.
bool Synth::readZone(Voice &v, double step, float &left, float &right) const {
    const Zone &z = *v.zone;
    const Sample &s = *z.sample;
    const double frames = static_cast<double>(s.frames());
    const double first = z.p[Zone::kStart] * frames, last = std::max(first + 1, z.p[Zone::kEnd] * frames);
    const double from = std::clamp(z.p[Zone::kLoopStart] * frames, first, last);
    const double to = std::clamp(z.p[Zone::kLoopEnd] * frames, from, last);
    const double length = to - from;
    const int mode = length >= 2 ? static_cast<int>(std::lround(z.p[Zone::kLoopMode])) : 0;
    if (mode == 0 && (v.at >= last || v.at < first)) return false;

    left = s.read(v.at, 0);
    right = s.channels > 1 ? s.read(v.at, 1) : left;
    if (mode == 1) {  // fade the end of the loop into what leads up to its start
        const double fade = std::min<double>(z.p[Zone::kCrossfade] * length, from - first);
        if (fade >= 1 && v.at > to - fade && v.at < to) {
            const float w = static_cast<float>((v.at - (to - fade)) / fade);
            left += w * (s.read(v.at - length, 0) - left);
            right += w * (s.read(v.at - length, 1) - right);
        }
    } else if (mode == 0) {  // the last milliseconds fade, so a cut does not click
        const double rest = v.direction > 0 ? last - v.at : v.at - first;
        const float fade = static_cast<float>(std::min(1.0, rest / (64 * step)));
        left *= fade;
        right *= fade;
    }

    v.at += step * v.direction;
    if (mode == 1) {
        if (v.direction > 0 && v.at >= to) v.at = from + std::fmod(v.at - from, length);
        if (v.direction < 0 && v.at < from) v.at = to - std::fmod(to - v.at, length);
    } else if (mode == 2) {
        if (v.direction > 0 && v.at >= to) {
            v.at = std::max(from, 2 * to - v.at);
            v.direction = -1;
            v.looping = true;
        } else if (v.direction < 0 && v.at < from) {
            v.at = std::min(to, 2 * from - v.at);
            v.direction = 1;
            v.looping = true;
        }
    }
    return true;
}

void Synth::noteOff(int key) {
    for (auto &v : voices_) {
        if (!v.held || v.key != key) continue;
        v.held = false;
        v.amp.stage = 3;
        v.filter.stage = 3;
    }
}

float Synth::random() {
    seed_ ^= seed_ << 13;
    seed_ ^= seed_ >> 17;
    seed_ ^= seed_ << 5;
    return static_cast<float>(seed_ >> 8) / 8388608.0f - 1;
}

float Synth::lfo(const Voice &v, int which) const {
    const float phase = v.lfoPhase[which];
    switch (static_cast<int>(std::lround(p_[which ? kLfo2Shape : kLfo1Shape]))) {
        case 0: return std::sin(2 * static_cast<float>(M_PI) * phase);
        case 1: return 1 - 4 * std::fabs(frac(phase + 0.25f) - 0.5f);
        case 2: return 1 - 2 * phase;
        case 3: return phase < 0.5f ? 1.0f : -1.0f;
        default: return v.lfoHeld[which];
    }
}

void Synth::renderVoice(Voice &v, float *left, float *right, uint32_t frames) {
    const float rate = static_cast<float>(sampleRate_);
    const float base = 440 * std::exp2((v.key - 69 + v.offset * p_[kUniDetune] * 0.5f) / 12.0f);
    const float detune2 = (p_[kOsc2Semi] + p_[kOsc2Fine] / 100) / 12;  // octaves
    const int wave1 = std::lround(p_[kOsc1Wave]), wave2 = std::lround(p_[kOsc2Wave]);
    const int mode1 = std::lround(p_[kF1Mode]), mode2 = std::lround(p_[kF2Mode]);
    const bool parallel = p_[kRouting] >= 0.5f;
    const float follow = p_[kKeyTrack] * (v.key - 60) / 12.0f;  // octaves
    const float lfoStep[2] = {p_[kLfo1Rate] / rate, p_[kLfo2Rate] / rate};

    // sampler voices: the sample at its recorded pitch on its root key
    float sampleBase = 0, sampleStep = 0, zoneLevel = 1, zonePan = 0;
    if (v.zone) {
        const Zone &z = *v.zone;
        const float semitones = v.key - z.p[Zone::kRoot] + z.p[Zone::kTune] / 100 + v.offset * p_[kUniDetune] * 0.5f;
        sampleBase = static_cast<float>(Sample::kRate / sampleRate_) * std::exp2(semitones / 12);
        zoneLevel = z.p[Zone::kVolume];
        zonePan = z.p[Zone::kPan];
    }

    float width1 = 0, width2 = 0, pos1 = 0, pos2 = 0, mix = 0, fm = 0, toLeft = 0, toRight = 0;
    // HyperSaw: each saw's detune as a frequency ratio
    std::array<float, kSaws> ratio1{}, ratio2{};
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
            std::array<float, kTargetCount> mod{};
            for (int slot = 0; slot < kSlots; ++slot) {
                const int at = kMod1Source + 3 * slot;
                float value = 0;
                switch (static_cast<int>(std::lround(p_[at]))) {
                    case kLfo1: value = lfo(v, 0); break;
                    case kLfo2: value = lfo(v, 1); break;
                    case kFilterEnvelope: value = envelope; break;
                    case kVelocity: value = v.velocity; break;
                    case kKey: value = std::clamp((v.key - 60) / 24.0f, -1.0f, 1.0f); break;
                    default: continue;
                }
                mod[std::lround(p_[at + 1])] += value * p_[at + 2];
            }
            // pitch is squared so that a little amount gives a fine vibrato; the full amount is two octaves
            auto pitch = [](float m) { return 2 * m * std::fabs(m); };
            v.step1 = std::min(base * std::exp2(pitch(mod[kPitch])) / rate, 0.45f);
            v.step2 = std::min(base * std::exp2(detune2 + pitch(mod[kPitch]) + pitch(mod[kPitch2])) / rate, 0.45f);
            width1 = std::clamp(p_[kOsc1Width] + 0.45f * mod[kShape], 0.05f, 0.95f);
            width2 = std::clamp(p_[kOsc2Width] + 0.45f * mod[kShape], 0.05f, 0.95f);
            pos1 = std::clamp(p_[kOsc1Pos] + mod[kPosition], 0.0f, 1.0f);
            pos2 = std::clamp(p_[kOsc2Pos] + mod[kPosition], 0.0f, 1.0f);
            mix = std::clamp(p_[kOscMix] + mod[kBalance], 0.0f, 1.0f);
            fm = std::clamp(p_[kFm] + mod[kFmDepth], 0.0f, 1.0f);
            fm *= fm;  // in cycles; squared so the low end of the knob stays fine
            const float pan = std::clamp(zonePan + v.offset * p_[kUniWidth] + mod[kPan], -1.0f, 1.0f);
            const float level = v.level * zoneLevel * std::clamp(1 + mod[kLevel], 0.0f, 2.0f);
            sampleStep = std::min(64.0f, sampleBase * std::exp2(pitch(mod[kPitch])));
            toLeft = level * (1 - std::max(0.0f, pan));
            toRight = level * (1 + std::min(0.0f, pan));
            for (int n = 0; (wave1 == 5 || wave2 == 5) && n < kSaws; ++n) {
                ratio1[n] = std::exp2(kSpread[n] * width1 / 24);  // +/- 50 cents at full spread
                ratio2[n] = std::exp2(kSpread[n] * width2 / 24);
            }

            const float shift = std::exp2(follow + p_[kEnvAmount] * envelope + 5 * mod[kCutoff]);
            auto g = [&](int cutoff) {
                return std::tan(static_cast<float>(M_PI) * std::clamp(p_[cutoff] * shift, 20.0f, 0.45f * rate) / rate);
            };
            v.f1.tune(g(kF1Cutoff), std::clamp(p_[kF1Reso] + mod[kResonance], 0.0f, 1.0f));
            v.f2.tune(g(kF2Cutoff), std::clamp(p_[kF2Reso] + mod[kResonance], 0.0f, 1.0f));
            if (v.zone) {
                v.f1r.tune(g(kF1Cutoff), std::clamp(p_[kF1Reso] + mod[kResonance], 0.0f, 1.0f));
                v.f2r.tune(g(kF2Cutoff), std::clamp(p_[kF2Reso] + mod[kResonance], 0.0f, 1.0f));
            }
        }
        envelope = advance(v.filter, kFilterAttack);
        for (int n = 0; n < 2; ++n) {
            v.lfoPhase[n] += lfoStep[n];
            if (v.lfoPhase[n] >= 1) {
                v.lfoPhase[n] -= 1;
                v.lfoHeld[n] = random();
            }
        }

        // drive and both filters, one after the other or side by side
        auto shape = [&](float x, Filter &first, Filter &second) {
            return parallel ? 0.5f * (first.run(saturate(x, p_[kDrive]), mode1) + second.run(saturate(x, p_[kDrive]), mode2))
                            : second.run(saturate(first.run(x, mode1), p_[kDrive]), mode2);
        };
        float l, r;
        if (v.zone) {
            const bool stereo = v.zone->sample->channels > 1;
            if (!readZone(v, sampleStep, l, r)) {
                v.amp = {};
                v.held = false;
                break;
            }
            l = shape(l, v.f1, v.f2);
            r = stereo ? shape(r, v.f1r, v.f2r) : l;
        } else {
            const float two = wave2 == 5 ? hyper(v.saws2, ratio2, v.step2, 0)
                                         : source(wave2, tables_[1], pos2, v.phase2, v.step2, width2);
            const float bend = fm * two;
            const float one = wave1 == 5 ? hyper(v.saws1, ratio1, v.step1, bend)
                                         : source(wave1, tables_[0], pos1, frac(v.phase1 + bend), v.step1, width1);
            const float x = (1 - mix) * one + mix * two + p_[kSubLevel] * oscillator(1, v.phaseSub, v.step1 / 2, 0.5f);
            wrap(v.phase1 += v.step1);
            wrap(v.phase2 += v.step2);
            wrap(v.phaseSub += v.step1 / 2);
            l = r = shape(x, v.f1, v.f2);
        }
        const float gain = advance(v.amp, kAmpAttack) * v.velocity;
        left[i] += l * gain * toLeft;
        right[i] += r * gain * toRight;
    }
}

void Synth::arpReset() {
    arpCount_ = arpIndex_ = 0;
    arpSounding_ = -1;
    stepIn_ = gateIn_ = 0;
}

// Keeps the list of held keys; the steps play them.
void Synth::arpKey(const NoteEvent &e) {
    int at = 0;
    while (at < arpCount_ && arpKeys_[at].key != e.key) ++at;
    if (e.velocity > 0) {
        if (at == kArpKeys) return;
        arpKeys_[at] = {e.key, e.velocity};
        if (at == arpCount_) ++arpCount_;
        return;
    }
    if (at == arpCount_) return;
    std::copy(arpKeys_.begin() + at + 1, arpKeys_.begin() + arpCount_, arpKeys_.begin() + at);
    if (--arpCount_ == 0) {
        if (arpSounding_ >= 0) noteOff(arpSounding_);
        arpReset();
    }
}

void Synth::arpStep() {
    constexpr double kBeats[] = {1, 0.5, 0.25, 0.125};
    const double length = 60.0 / tempo_ * sampleRate_ * kBeats[std::lround(p_[kArpRate])];
    const int mode = std::lround(p_[kArpMode]);
    std::array<ArpKey, kArpKeys> keys = arpKeys_;
    if (mode != 5)
        std::sort(keys.begin(), keys.begin() + arpCount_, [](const ArpKey &a, const ArpKey &b) { return a.key < b.key; });

    const int total = arpCount_ * static_cast<int>(std::lround(p_[kArpOctaves]));
    int i = arpIndex_ % total;
    if (mode == 2) i = total - 1 - i;
    if (mode == 3 && total > 1) {
        i = arpIndex_ % (2 * total - 2);
        if (i >= total) i = 2 * total - 2 - i;
    }
    if (mode == 4) i = std::min(total - 1, static_cast<int>((random() + 1) * 0.5f * total));
    ++arpIndex_;

    if (arpSounding_ >= 0) noteOff(arpSounding_);
    const int key = keys[i % arpCount_].key + 12 * (i / arpCount_);
    arpSounding_ = key < 128 ? key : -1;
    if (arpSounding_ >= 0) noteOn(key, keys[i % arpCount_].velocity);
    stepIn_ += length;
    gateIn_ = length * p_[kArpGate];
}

// Distortion, chorus and phaser over the sum of all voices.
void Synth::effects(float *left, float *right, uint32_t frames) {
    const float rate = static_cast<float>(sampleRate_);
    const float drive = p_[kDistortion], chorus = p_[kChorus], phaser = p_[kPhaser];
    if (drive > 0) {
        const float gain = 1 + 20 * drive * drive, wet = std::min(1.0f, 4 * drive);
        for (float *side : {left, right})
            for (uint32_t i = 0; i < frames; ++i)
                side[i] += wet * (0.8f * std::tanh(gain * side[i]) - side[i]);
    }
    const size_t size = delay_[0].size();
    float coefficient[2] = {0, 0};
    for (uint32_t i = 0; size && i < frames; ++i) {
        if (i % kControlRate == 0) {
            for (int side = 0; side < 2; ++side) {
                // the two sides sweep a quarter cycle apart, which widens the sound
                const float sweep = std::sin(2 * static_cast<float>(M_PI) * (phaserPhase_ + 0.25f * side));
                const float t = std::tan(static_cast<float>(M_PI) * 900 * std::exp2(2.2f * sweep) / rate);
                coefficient[side] = (t - 1) / (t + 1);
            }
        }
        for (int side = 0; side < 2; ++side) {
            float &x = (side ? right : left)[i];
            // the line always runs, so turning the chorus up does not play something old
            delay_[side][delayAt_] = x;
            if (chorus > 0) {
                const float sweep = std::sin(2 * static_cast<float>(M_PI) * (chorusPhase_ + 0.25f * side));
                float from = static_cast<float>(delayAt_) - (0.012f + 0.006f * sweep) * rate;
                if (from < 0) from += size;
                const size_t a = static_cast<size_t>(from);
                const float part = from - a;
                const float late = delay_[side][a % size] * (1 - part) + delay_[side][(a + 1) % size] * part;
                x += chorus * (0.7f * late - 0.4f * x);
            }
            if (phaser > 0) {
                float y = x + 0.5f * feedback_[side];
                for (float &state : allpass_[side]) {
                    const float out = coefficient[side] * y + state;
                    state = y - coefficient[side] * out;
                    y = out;
                }
                feedback_[side] = y;
                x += phaser * (0.7f * y - 0.3f * x);
            }
        }
        delayAt_ = (delayAt_ + 1) % size;
        wrap(chorusPhase_ += p_[kChorusRate] / rate);
        wrap(phaserPhase_ += p_[kPhaserRate] / rate);
    }
}

void Synth::render(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames) {
    std::fill(left, left + frames, 0.0f);
    std::fill(right, right + frames, 0.0f);
    const bool arp = std::lround(p_[kArpMode]) != 0;
    if (arp != arpOn_) {  // notes held the other way would never be released
        for (auto &v : voices_)
            if (v.held) noteOff(v.key);
        arpReset();
        arpOn_ = arp;
    }
    uint32_t done = 0, next = 0;
    while (done < frames) {
        for (; next < count && events[next].frame <= done; ++next) {
            const NoteEvent &e = events[next];
            if (arp) arpKey(e);
            else if (e.velocity > 0) noteOn(e.key, e.velocity);
            else noteOff(e.key);
        }
        uint32_t until = next < count ? std::min(events[next].frame, frames) : frames;
        if (arpCount_ > 0) {
            if (arpSounding_ >= 0 && gateIn_ <= 0) {
                noteOff(arpSounding_);
                arpSounding_ = -1;
            }
            if (stepIn_ <= 0) arpStep();
            double soon = stepIn_;
            if (arpSounding_ >= 0) soon = std::min(soon, gateIn_);
            until = std::min(until, done + std::max<uint32_t>(1, static_cast<uint32_t>(std::ceil(soon))));
        }
        for (auto &v : voices_)
            if (v.amp.stage != 0) renderVoice(v, left + done, right + done, until - done);
        if (arpCount_ > 0) {
            stepIn_ -= until - done;
            gateIn_ -= until - done;
        }
        done = until;
    }
    effects(left, right, frames);
    const float level = 0.3f * p_[kVolume];  // headroom for chords
    for (uint32_t i = 0; i < frames; ++i) {
        left[i] *= level;
        right[i] *= level;
    }
}
