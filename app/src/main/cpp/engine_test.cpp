// Runs on the tablet: engine_test <plugin.wasm> <cache dir>
#include <cmath>
#include <cstdio>
#include <vector>

#include "engine.h"
#include "wclap-bridge.h"

static constexpr double kRate = 48000;

struct Level { double left, right; };

static Level play(Engine &engine, double seconds) {
    std::vector<float> out(static_cast<size_t>(seconds * kRate) * 2, 1.0f);
    engine.render(out.data(), static_cast<uint32_t>(out.size() / 2));
    double l = 0, r = 0;
    for (size_t i = 0; i < out.size(); i += 2) {
        l += out[i] * out[i];
        r += out[i + 1] * out[i + 1];
    }
    return {std::sqrt(l * 2 / out.size()), std::sqrt(r * 2 / out.size())};
}

static int failures = 0;
#define CHECK(cond, value) \
    if (!(cond)) { printf("FAIL line %d: %s (got %g)\n", __LINE__, #cond, static_cast<double>(value)); ++failures; }

// plugin == false: the built-in synth
static void run(char **argv, bool plugin) {
    Engine engine;
    if (!plugin) {
        engine.prepare(kRate);
    } else if (!engine.load(argv[1], argv[2], kRate)) {
        printf("FAIL: load: %s\n", engine.error().c_str());
        ++failures;
        return;
    }
    const double quiet = 1e-3;
    Level l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);

    // one quarter note on the second beat (at 120 BPM: from 0.5 s to 1.0 s)
    engine.setTempo(120);
    engine.setNotes({{{96, 60, 0.8f}, {192, 60, 0}}, {}});
    engine.play(0);
    l = play(engine, 0.4);
    CHECK(l.left < quiet, l.left);
    l = play(engine, 0.4);
    CHECK(l.left > 0.02, l.left);
    CHECK(std::abs(engine.position() - 153) <= 3, engine.position());
    play(engine, 3.0);
    l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);

    // gain and pan
    engine.setGain(0, 1, 0);
    engine.play(96);
    play(engine, 0.03);  // a gain change glides over one block
    l = play(engine, 0.3);
    CHECK(l.left > 0.02, l.left);
    CHECK(l.right < quiet, l.right);
    engine.setGain(0, 1, 1);

    // stop releases a held note
    engine.stop();
    play(engine, 3.0);
    l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);
    CHECK(!engine.playing(), engine.playing());

    // the second track has its own instrument
    engine.setNotes({{}, {{0, 67, 0.8f}, {384, 67, 0}}});
    engine.setGain(1, 0, 0);
    engine.play(0);
    play(engine, 0.03);
    l = play(engine, 0.3);
    CHECK(l.left < quiet, l.left);
    engine.setGain(1, 1, 1);
    l = play(engine, 0.3);
    CHECK(l.left > 0.02, l.left);
    engine.stop();
    play(engine, 3.0);

    // a tapped note sounds while stopped and ends by itself
    engine.preview(0, 64);
    l = play(engine, 0.2);
    CHECK(l.left > 0.02, l.left);
    play(engine, 3.0);
    l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);

    // a loop: two beats (one second) that repeat, a note at the start of each pass
    engine.setNotes({{{0, 60, 0.8f}, {48, 60, 0}}, {}});
    engine.setLoop(0, 192);
    engine.play(0);
    play(engine, 0.7);  // the first pass: the note has long ended
    l = play(engine, 0.3);
    CHECK(l.left < quiet, l.left);
    l = play(engine, 0.2);  // 1.0 s to 1.2 s: the second pass has started the note again
    CHECK(l.left > 0.02, l.left);
    CHECK(std::abs(engine.position() - 38) <= 3, engine.position());
    // a note that is still held at the end of the loop is cut off there, and nothing hangs afterwards
    engine.setNotes({{{0, 60, 0.8f}, {2000, 60, 0}}, {}});
    engine.play(0);
    play(engine, 2.5);
    engine.setLoop(0, 0);
    engine.stop();
    play(engine, 3.0);
    l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);
    // without a loop the song runs on past the old end
    engine.setNotes({{{0, 60, 0.8f}, {48, 60, 0}}, {}});
    engine.play(0);
    play(engine, 1.2);
    CHECK(engine.position() > 200, engine.position());
    engine.stop();
    play(engine, 3.0);

    if (!plugin) {  // a knob reaches the synth of its own track
        engine.setParam(0, Synth::kVolume, 0);
        engine.preview(0, 64);
        l = play(engine, 0.2);
        CHECK(l.left < quiet, l.left);
        engine.setParam(0, Synth::kVolume, 0.8f);
        std::vector<float> wave(Wavetable::kSize);
        for (int i = 0; i < Wavetable::kSize; ++i) wave[i] = std::sin(2 * M_PI * i / Wavetable::kSize);
        engine.setWave(0, 0, std::make_shared<const Wavetable>(wave.data(), 1));
        engine.setParam(0, Synth::kOsc1Wave, 4);
        engine.preview(0, 64);
        l = play(engine, 0.2);
        CHECK(l.left > 0.02, l.left);
    }
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    run(argv, true);
    run(argv, false);
    wclap_global_deinit();  // otherwise the bridge's timer thread aborts the process on exit
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
