// Runs on the tablet: synth_test
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <memory>
#include <utility>
#include <vector>

#include "synth.h"

static constexpr double kRate = 48000;
static int failures = 0;
#define CHECK(cond, value) \
    if (!(cond)) { printf("FAIL line %d: %s (got %g)\n", __LINE__, #cond, static_cast<double>(value)); ++failures; }

static std::vector<float> play(Synth &synth, double seconds, std::vector<NoteEvent> events = {}) {
    std::vector<float> out(static_cast<size_t>(seconds * kRate)), right(out.size());
    for (size_t at = 0; at < out.size(); at += 512) {
        const auto n = static_cast<uint32_t>(std::min<size_t>(512, out.size() - at));
        synth.render(events.data(), at ? 0 : static_cast<uint32_t>(events.size()), &out[at], &right[at], n);
    }
    return out;
}

static std::pair<std::vector<float>, std::vector<float>> stereo(Synth &synth, double seconds,
                                                                std::vector<NoteEvent> events) {
    std::vector<float> l(static_cast<size_t>(seconds * kRate)), r(l.size());
    for (size_t at = 0; at < l.size(); at += 512) {
        const auto n = static_cast<uint32_t>(std::min<size_t>(512, l.size() - at));
        synth.render(events.data(), at ? 0 : static_cast<uint32_t>(events.size()), &l[at], &r[at], n);
    }
    return {l, r};
}

static double rms(const std::vector<float> &x) {
    double sum = 0;
    for (float v : x) sum += v * v;
    return std::sqrt(sum / x.size());
}

// Amplitude of one frequency (Goertzel with a Hann window).
static double at(const std::vector<float> &x, double hz) {
    const double step = 2 * M_PI * hz / kRate;
    double re = 0, im = 0;
    for (size_t i = 0; i < x.size(); ++i) {
        const double v = x[i] * (0.5 - 0.5 * std::cos(2 * M_PI * i / x.size()));
        re += v * std::cos(step * i);
        im += v * std::sin(step * i);
    }
    return 4 * std::sqrt(re * re + im * im) / x.size();
}

// One plain saw, filters wide open, no extras.
static Synth plain() {
    Synth s;
    s.prepare(kRate);
    s.set(Synth::kOscMix, 0);
    s.set(Synth::kSubLevel, 0);
    s.set(Synth::kF1Cutoff, 20000);
    s.set(Synth::kF1Reso, 0);
    s.set(Synth::kF2Cutoff, 20000);
    s.set(Synth::kDrive, 0);
    s.set(Synth::kEnvAmount, 0);
    s.set(Synth::kKeyTrack, 0);
    s.set(Synth::kAmpSustain, 1);
    s.set(Synth::kAmpRelease, 0.1f);
    return s;
}

static const std::vector<NoteEvent> kA4 = {{0, 69, 0.8f}};

int main() {
    {
        Synth s = plain();
        CHECK(rms(play(s, 0.1)) == 0, rms(play(s, 0.1)));
        auto x = play(s, 0.5, kA4);
        CHECK(at(x, 440) > 0.05, at(x, 440));
        CHECK(at(x, 466) < at(x, 440) / 50, at(x, 466));
        play(s, 0.5, {{0, 69, 0}});
        CHECK(rms(play(s, 0.1)) < 1e-4, rms(play(s, 0.1)));
    }
    {  // the low-pass takes the high harmonics away
        Synth open = plain(), dark = plain();
        dark.set(Synth::kF1Cutoff, 500);
        const double a = at(play(open, 0.5, kA4), 3520), b = at(play(dark, 0.5, kA4), 3520);
        CHECK(b < a / 10, b / a);
    }
    {  // sub oscillator one octave down
        Synth s = plain();
        s.set(Synth::kSubLevel, 1);
        auto x = play(s, 0.5, kA4);
        CHECK(at(x, 220) > 0.05, at(x, 220));
    }
    {  // second oscillator, a fifth up
        Synth s = plain();
        s.set(Synth::kOscMix, 1);
        s.set(Synth::kOsc2Semi, 7);
        s.set(Synth::kOsc2Fine, 0);
        auto x = play(s, 0.5, kA4);
        CHECK(at(x, 659.26) > 0.05, at(x, 659.26));
        CHECK(at(x, 440) < 0.005, at(x, 440));
    }
    {  // the filter envelope opens and closes the sound
        Synth s = plain();
        s.set(Synth::kF1Cutoff, 300);
        s.set(Synth::kEnvAmount, 5);
        s.set(Synth::kFilterDecay, 0.2f);
        s.set(Synth::kFilterSustain, 0);
        const double early = at(play(s, 0.05, kA4), 3520);
        play(s, 0.6);
        const double late = at(play(s, 0.05), 3520);
        CHECK(late < early / 10, late / early);
    }
    {  // high notes must not fold back as a clearly audible wrong pitch
        Synth s = plain();
        auto x = play(s, 0.5, {{0, 111, 0.8f}});  // 4978 Hz; its 7th harmonic folds to 13153 Hz
        CHECK(at(x, 13153) < at(x, 4978) / 18, at(x, 13153) / at(x, 4978));
    }
    {  // high-pass then low-pass cuts both ends; side by side they let everything through
        Synth serial = plain(), parallel = plain();
        for (Synth *s : {&serial, &parallel}) {
            s->set(Synth::kF1Mode, 2);
            s->set(Synth::kF1Cutoff, 4000);
            s->set(Synth::kF2Cutoff, 500);
        }
        parallel.set(Synth::kRouting, 1);
        const double a = at(play(serial, 0.5, kA4), 440), b = at(play(parallel, 0.5, kA4), 440);
        CHECK(a < b / 10, a / b);
    }
    {  // everything turned up, more notes than voices: stays bounded and nothing hangs
        Synth s = plain();
        s.set(Synth::kSubLevel, 1);
        s.set(Synth::kOscMix, 0.5f);
        s.set(Synth::kF1Reso, 1);
        s.set(Synth::kF2Reso, 1);
        s.set(Synth::kF1Cutoff, 900);
        s.set(Synth::kDrive, 1);
        s.set(Synth::kOsc1Wave, 5);
        s.set(Synth::kOsc2Wave, 5);
        s.set(Synth::kUnison, 8);
        s.set(Synth::kUniDetune, 1);
        s.set(Synth::kFm, 1);
        std::vector<NoteEvent> on, off;
        for (uint8_t k = 40; k < 60; ++k) {
            on.push_back({0, k, 1});
            off.push_back({0, k, 0});
        }
        double peak = 0;
        for (float v : play(s, 0.5, on)) peak = std::max(peak, std::fabs(static_cast<double>(v)));
        CHECK(std::isfinite(peak) && peak < 40, peak);
        play(s, 1.0, off);
        CHECK(rms(play(s, 0.1)) < 1e-4, rms(play(s, 0.1)));
    }
    {  // own waveforms: a single cycle holding only the third harmonic, and morphing to a second frame
        std::vector<float> frames(2 * Wavetable::kSize);
        for (int i = 0; i < Wavetable::kSize; ++i) {
            frames[i] = std::sin(2 * M_PI * 3 * i / Wavetable::kSize);
            frames[Wavetable::kSize + i] = std::sin(2 * M_PI * 5 * i / Wavetable::kSize);
        }
        const Wavetable table(frames.data(), 2);
        Synth first = plain(), second = plain();
        for (Synth *s : {&first, &second}) {
            s->setTable(0, &table);
            s->set(Synth::kOsc1Wave, 4);
        }
        second.set(Synth::kOsc1Pos, 1);
        auto a = play(first, 0.5, kA4), b = play(second, 0.5, kA4);
        CHECK(at(a, 1320) > 0.05 && at(a, 440) < 0.005, at(a, 1320));
        CHECK(at(b, 2200) > 0.05 && at(b, 1320) < 0.005, at(b, 2200));
    }
    {  // an own waveform with all harmonics must not fold back either
        std::vector<float> saw(Wavetable::kSize);
        for (int i = 0; i < Wavetable::kSize; ++i) saw[i] = 2.0f * i / Wavetable::kSize - 1;
        const Wavetable table(saw.data(), 1);
        Synth s = plain();
        s.setTable(0, &table);
        s.set(Synth::kOsc1Wave, 4);
        auto x = play(s, 0.5, {{0, 111, 0.8f}});
        CHECK(at(x, 4978) > 0.02, at(x, 4978));
        CHECK(at(x, 13153) < at(x, 4978) / 18, at(x, 13153) / at(x, 4978));
    }
    {  // HyperSaw: detuned saws around the note, the outermost at +/- 50 cents times the spread
        Synth one = plain(), hyper = plain();
        hyper.set(Synth::kOsc1Wave, 5);
        hyper.set(Synth::kOsc1Width, 0.95f);
        const double outer = 440 * std::exp2(47.5 / 1200);
        const double a = at(play(one, 1.0, kA4), outer), b = at(play(hyper, 1.0, kA4), outer);
        CHECK(b > 0.01 && a < 0.002, b);
    }
    {  // unison: two voices, detuned apart and placed left and right
        Synth s = plain();
        s.set(Synth::kUnison, 2);
        s.set(Synth::kUniDetune, 1);
        s.set(Synth::kUniWidth, 1);
        auto [l, r] = stereo(s, 1.0, kA4);
        const double down = 440 * std::exp2(-50 / 1200.0), up = 440 * std::exp2(50 / 1200.0);
        CHECK(at(l, down) > 0.03 && at(r, down) < 0.002, at(r, down));
        CHECK(at(r, up) > 0.03 && at(l, up) < 0.002, at(l, up));
        stereo(s, 0.5, {{0, 69, 0}});  // one note off releases both voices
        CHECK(rms(play(s, 0.1)) < 1e-4, rms(play(s, 0.1)));
    }
    {  // without width both sides are equal
        Synth s = plain();
        s.set(Synth::kUnison, 5);
        s.set(Synth::kUniWidth, 0);
        auto [l, r] = stereo(s, 0.2, kA4);
        CHECK(l == r && rms(l) > 0.02, rms(l));
    }
    {  // FM: the second oscillator bends the first and adds harmonics
        Synth pure = plain(), bent = plain();
        for (Synth *s : {&pure, &bent}) {
            s->set(Synth::kOsc1Wave, 3);
            s->set(Synth::kOsc2Wave, 3);
            s->set(Synth::kOsc2Fine, 0);
        }
        bent.set(Synth::kFm, 0.5f);
        const double a = at(play(pure, 0.5, kA4), 880), b = at(play(bent, 0.5, kA4), 880);
        CHECK(b > 0.03 && a < 0.002, b);
    }
    {  // LFO on the pitch: a slow square switches between two notes
        Synth s = plain();
        s.set(Synth::kLfo1Rate, 1);
        s.set(Synth::kLfo1Shape, 3);
        s.set(Synth::kMod1Source, Synth::kLfo1);
        s.set(Synth::kMod1Target, Synth::kPitch);
        s.set(Synth::kMod1Amount, 0.5f);  // half an octave each way
        auto high = play(s, 0.45, kA4);
        play(s, 0.1);
        auto low = play(s, 0.4);
        CHECK(at(high, 440 * std::sqrt(2.0)) > 0.05, at(high, 440 * std::sqrt(2.0)));
        CHECK(at(low, 440 / std::sqrt(2.0)) > 0.05, at(low, 440 / std::sqrt(2.0)));
    }
    {  // velocity on the cutoff: soft notes stay dark
        Synth s = plain();
        s.set(Synth::kF1Cutoff, 200);
        s.set(Synth::kMod1Source, Synth::kVelocity);
        s.set(Synth::kMod1Target, Synth::kCutoff);
        s.set(Synth::kMod1Amount, 1);
        auto loud = play(s, 0.3, {{0, 69, 1}});
        play(s, 0.5, {{0, 69, 0}});
        auto soft = play(s, 0.3, {{0, 69, 0.2f}});
        CHECK(at(loud, 2200) / at(loud, 440) > 10 * at(soft, 2200) / at(soft, 440), at(loud, 2200) / at(loud, 440));
    }
    {  // every source on every target with every effect: stays bounded, and ends when released
        Synth s = plain();
        for (int source = 1; source < Synth::kSourceCount; ++source)
            for (int target = 0; target < Synth::kTargetCount; ++target) {
                for (int slot = 0; slot < Synth::kSlots; ++slot) {
                    s.set(Synth::kMod1Source + 3 * slot, source);
                    s.set(Synth::kMod1Target + 3 * slot, target);
                    s.set(Synth::kMod1Amount + 3 * slot, slot % 2 ? -1 : 1);
                }
                s.set(Synth::kLfo1Shape, target % 5);
                s.set(Synth::kOsc1Wave, target % 6);
                s.set(Synth::kDistortion, 1);
                s.set(Synth::kChorus, 1);
                s.set(Synth::kPhaser, 1);
                double peak = 0;
                for (float v : play(s, 0.05, {{0, 30, 1}, {0, 100, 1}})) peak = std::max(peak, std::fabs(static_cast<double>(v)));
                CHECK(std::isfinite(peak) && peak < 10, peak);
                play(s, 0.3, {{0, 30, 0}, {0, 100, 0}});
                CHECK(rms(play(s, 0.1)) < 1e-3, rms(play(s, 0.1)));
            }
    }
    {  // distortion adds harmonics to a sine
        Synth clean = plain(), dirty = plain();
        for (Synth *s : {&clean, &dirty}) s->set(Synth::kOsc1Wave, 3);
        dirty.set(Synth::kDistortion, 0.8f);
        const double a = at(play(clean, 0.5, kA4), 1320), b = at(play(dirty, 0.5, kA4), 1320);
        CHECK(b > 0.01 && a < 0.002, b);
    }
    {  // chorus and phaser change the sound and make the two sides differ
        for (int effect : {Synth::kChorus, Synth::kPhaser}) {
            Synth s = plain();
            s.set(effect, 1);
            auto [l, r] = stereo(s, 0.5, kA4);
            CHECK(l != r && rms(l) > 0.02, effect);
        }
    }
    {  // arpeggiator: up through two octaves in sixteenths at 120 bpm, one step is 0.125 s
        Synth s = plain();
        s.set(Synth::kOsc1Wave, 3);
        s.set(Synth::kAmpRelease, 0.001f);
        s.set(Synth::kArpMode, 1);
        s.set(Synth::kArpRate, 2);
        s.set(Synth::kArpOctaves, 2);
        s.set(Synth::kArpGate, 0.8f);
        s.setTempo(120);
        const std::vector<NoteEvent> chord = {{0, 76, 1}, {0, 69, 1}};
        const double expected[] = {440, 659.26, 880, 1318.5, 440};
        for (int step = 0; step < 5; ++step) {
            auto x = play(s, 0.09, step ? std::vector<NoteEvent>{} : chord);
            CHECK(at(x, expected[step]) > 0.05, step);
            play(s, 0.035);
        }
        play(s, 0.2, {{0, 76, 0}, {0, 69, 0}});
        CHECK(rms(play(s, 0.3)) < 1e-4, rms(play(s, 0.3)));
    }
    {  // switching the arpeggiator on or off under a held key leaves nothing sounding
        for (int from : {0, 1}) {
            Synth s = plain();
            s.set(Synth::kArpMode, from);
            play(s, 0.1, kA4);
            s.set(Synth::kArpMode, 1 - from);
            play(s, 0.3);
            play(s, 0.3, {{0, 69, 0}});
            CHECK(rms(play(s, 0.3)) < 1e-4, from);
        }
    }
    {  // sampler: pitch follows the root key, stereo stays stereo, zones are picked by key and velocity
        auto tone = [](double left, double right, size_t frames) {
            auto s = std::make_shared<Sample>();
            s->channels = 2;
            for (size_t i = 0; i < frames; ++i) {
                s->data.push_back(static_cast<float>(std::sin(2 * M_PI * left * i / kRate)));
                s->data.push_back(static_cast<float>(std::sin(2 * M_PI * right * i / kRate)));
            }
            return s;
        };
        auto zone = [](std::shared_ptr<const Sample> sample) {
            Zone z;
            z.sample = std::move(sample);
            z.p = {69, 0, 0, 127, 1, 127, 1, 0, 0, 1, 0, 1, 0, 0, 0};
            return z;
        };
        ZoneSet set = {zone(tone(440, 550, 48000))};
        Synth s = plain();
        s.setZones(&set);
        auto [l, r] = stereo(s, 0.5, {{0, 81, 1}});  // an octave above the root
        CHECK(at(l, 880) > 0.05 && at(r, 1100) > 0.05 && at(l, 1100) < 0.002, at(l, 880));
        play(s, 0.3);
        CHECK(rms(play(s, 0.1)) == 0, rms(play(s, 0.1)));  // without a loop the sample ends

        ZoneSet split = {zone(tone(440, 440, 48000)), zone(tone(1000, 1000, 48000))};
        split[0].p[Zone::kKeyHigh] = 69;
        split[0].p[Zone::kVelHigh] = 64;
        split[1].p[Zone::kKeyLow] = 70;
        Synth two = plain();
        two.setZones(&split);
        CHECK(rms(play(two, 0.1, {{0, 69, 1}})) == 0, 1);  // too loud for the only zone on that key
        CHECK(at(play(two, 0.2, {{0, 69, 0.4f}}), 440) > 0.02, 0);
        split[0].p[Zone::kVelHigh] = 127;
        two.setZones(nullptr);
        two.setZones(&split);
        auto x = play(two, 0.2, {{0, 70, 1}});
        CHECK(at(x, 1000 * std::exp2(1 / 12.0)) > 0.05, 0);

        for (int mode : {1, 2})
            for (int reverse : {0, 1}) {  // a looped sample keeps sounding while held and ends when released
                ZoneSet looped = {zone(tone(480, 480, 4800))};
                looped[0].p[Zone::kLoopMode] = static_cast<float>(mode);
                looped[0].p[Zone::kLoopStart] = 0.3f;
                looped[0].p[Zone::kLoopEnd] = 0.9f;
                looped[0].p[Zone::kReverse] = static_cast<float>(reverse);
                looped[0].p[Zone::kCrossfade] = 0.3f;
                Synth loop = plain();
                loop.setZones(&looped);
                play(loop, 1.0, kA4);
                CHECK(at(play(loop, 0.2), 480) > 0.05, mode * 10 + reverse);
                play(loop, 0.5, {{0, 69, 0}});
                CHECK(rms(play(loop, 0.1)) < 1e-4, mode * 10 + reverse);
            }

        ZoneSet edges = {zone(tone(440, 440, 2))};  // the shortest sample there is, every odd setting
        edges[0].p = {0, 100, 0, 127, 1, 127, 1, 1, 0.9f, 0.1f, 0.9f, 0.1f, 2, 1, 1};
        Synth odd = plain();
        odd.setZones(&edges);
        for (float v : play(odd, 0.1, {{0, 127, 1}})) CHECK(std::isfinite(v), v);
    }
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
