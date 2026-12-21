// Drum sampler, track effects and limiter. Runs on the PC (scripts/host-test.bat) and on the tablet.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

#include "drums.h"
#include "fx.h"

static constexpr double kRate = 48000;
static int failures = 0;
#define CHECK(cond, value) \
    if (!(cond)) { printf("FAIL line %d: %s (got %g)\n", __LINE__, #cond, static_cast<double>(value)); ++failures; }

using Signal = std::vector<float>;

static double rms(const Signal &x, double from = 0, double to = 1e9) {
    const size_t a = static_cast<size_t>(from * kRate), b = std::min(x.size(), static_cast<size_t>(to * kRate));
    double sum = 0;
    for (size_t i = a; i < b; ++i) sum += x[i] * x[i];
    return std::sqrt(sum / (b - a));
}

static double peak(const Signal &x) {
    double top = 0;
    for (float v : x) top = std::max(top, std::fabs(static_cast<double>(v)));
    return top;
}

static Signal hit(DrumKit &kit, double seconds, std::vector<NoteEvent> events) {
    Signal l(static_cast<size_t>(seconds * kRate)), r(l.size());
    for (size_t at = 0; at < l.size(); at += 512) {
        const auto n = static_cast<uint32_t>(std::min<size_t>(512, l.size() - at));
        kit.render(events.data(), at ? 0 : static_cast<uint32_t>(events.size()), &l[at], &r[at], n);
    }
    return l;
}

static Signal sine(double hz, float level, double seconds) {
    Signal x(static_cast<size_t>(seconds * kRate));
    for (size_t i = 0; i < x.size(); ++i) x[i] = level * static_cast<float>(std::sin(2 * 3.14159265358979 * hz * i / kRate));
    return x;
}

static Signal through(TrackFx &fx, Signal x) {
    Signal r = x;
    for (size_t at = 0; at < x.size(); at += 512)
        fx.process(&x[at], &r[at], static_cast<uint32_t>(std::min<size_t>(512, x.size() - at)));
    return x;
}

static TrackFx fresh() {
    TrackFx fx;
    fx.prepare(kRate);
    return fx;
}

int main() {
    {  // every pad sounds, ends, and stays within range
        for (int pad = 0; pad < DrumKit::kPads; ++pad) {
            DrumKit kit;
            kit.prepare(kRate);
            auto x = hit(kit, 2, {{0, static_cast<uint8_t>(DrumKit::kKeys[pad]), 1}});
            CHECK(peak(x) > 0.2 && peak(x) <= 0.5, peak(x));
            CHECK(rms(x, 1.8) == 0, pad);
        }
        DrumKit kit;
        kit.prepare(kRate);
        CHECK(rms(hit(kit, 0.2, {{0, 60, 1}})) == 0, 60);  // a key without a pad
    }
    {  // the closed hat cuts the open one; decay shortens; level zero is silent
        DrumKit ringing, choked;
        for (DrumKit *k : {&ringing, &choked}) k->prepare(kRate);
        for (DrumKit *k : {&ringing, &choked}) hit(*k, 0.05, {{0, 46, 1}});
        const double open = rms(hit(ringing, 0.35, {}), 0.1);
        const double cut = rms(hit(choked, 0.35, {{0, 42, 1}}), 0.1);
        CHECK(cut < open / 10, cut / open);
        DrumKit s;
        s.prepare(kRate);
        s.set(9, DrumKit::kDecay, 0.1f);
        CHECK(rms(hit(s, 0.5, {{0, 36, 1}}), 0.1) == 0, 0);
        s.set(9, DrumKit::kLevel, 0);
        CHECK(rms(hit(s, 0.5, {{0, 36, 1}})) == 0, 0);
    }
    {  // a loaded sample replaces the built-in one, and tuning an octave up halves its length
        const Sample sample{sine(200, 0.8f, 0.5), 1};
        DrumKit kit;
        kit.prepare(kRate);
        kit.setSample(9, &sample);
        CHECK(rms(hit(kit, 1, {{0, 36, 1}}), 0.3, 0.45) > 0.1, 0);
        kit.set(9, DrumKit::kTune, 12);
        CHECK(rms(hit(kit, 1, {{0, 36, 1}}), 0.3, 0.45) == 0, 0);
    }
    {  // untouched effects leave the signal as it is
        TrackFx fx = fresh();
        const Signal in = sine(440, 0.5f, 0.2);
        CHECK(through(fx, in) == in, 0);
    }
    {  // EQ: the low shelf lifts a low tone and leaves a high one alone
        TrackFx fx = fresh();
        fx.set(TrackFx::kEqLow, 12);
        const double low = rms(through(fx, sine(50, 0.1f, 1)), 0.5) / (0.1 / std::sqrt(2.0));
        const double high = rms(through(fx, sine(6000, 0.1f, 1)), 0.5) / (0.1 / std::sqrt(2.0));
        CHECK(low > 3.3 && low < 4.3, low);
        CHECK(std::fabs(high - 1) < 0.05, high);
        TrackFx mid = fresh();
        mid.set(TrackFx::kEqMid, -18);
        const double dip = rms(through(mid, sine(1000, 0.5f, 1)), 0.5) / (0.5 / std::sqrt(2.0));
        CHECK(dip < 0.16, dip);
        TrackFx top = fresh();
        top.set(TrackFx::kEqHigh, -12);
        const double cut = rms(through(top, sine(12000, 0.1f, 1)), 0.5) / (0.1 / std::sqrt(2.0));
        CHECK(cut < 0.3, cut);
    }
    {  // compressor: 4:1 above -20 dB turns a 0 dB sine down by about 15 dB
        TrackFx fx = fresh();
        fx.set(TrackFx::kCompThreshold, -20);
        fx.set(TrackFx::kCompRelease, 1);
        const double out = rms(through(fx, sine(1000, 1, 1)), 0.5) * std::sqrt(2.0);
        CHECK(out > 0.15 && out < 0.23, out);
    }
    {  // delay: an eighth at 120 bpm comes back after 0.25 s
        TrackFx fx = fresh();
        fx.setTempo(120);
        fx.set(TrackFx::kDelayMix, 1);
        Signal click(static_cast<size_t>(kRate), 0.0f);
        click[0] = 1;
        const Signal x = through(fx, click);
        CHECK(x[12000] > 0.9 && rms(x, 0.01, 0.24) == 0, x[12000]);
        CHECK(x[24000] > 0.05, x[24000]);
    }
    {  // reverb rings on, dies away, and is gone once turned off
        TrackFx fx = fresh();
        fx.set(TrackFx::kReverbMix, 1);
        fx.set(TrackFx::kReverbSize, 1);
        Signal burst = sine(500, 0.8f, 0.1);
        burst.resize(static_cast<size_t>(8 * kRate), 0.0f);
        const Signal x = through(fx, burst);
        CHECK(rms(x, 0.3, 0.5) > 0.005, rms(x, 0.3, 0.5));
        CHECK(rms(x, 7.5) < rms(x, 0.3, 0.5) / 5, rms(x, 7.5));
        CHECK(peak(x) < 4, peak(x));
        fx.set(TrackFx::kReverbMix, 0);
        through(fx, Signal(512, 0.0f));
        fx.set(TrackFx::kReverbMix, 1);
        CHECK(rms(through(fx, Signal(4800, 0.0f))) == 0, 0);
    }
    {  // the limiter holds the ceiling and passes quiet sound untouched
        Limiter limiter;
        limiter.prepare(kRate);
        limiter.setCeiling(-6);
        std::vector<float> loud(2 * 4800, 2.0f), quiet(2 * 4800, 0.25f);
        limiter.process(loud.data(), 4800);
        CHECK(peak(loud) <= 0.502, peak(loud));
        limiter.prepare(kRate);
        limiter.process(quiet.data(), 4800);
        CHECK(quiet.back() == 0.25f, quiet.back());
    }
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
