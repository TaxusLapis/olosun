// Runs on the tablet: synth_test
#include <algorithm>
#include <cmath>
#include <cstdio>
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
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
