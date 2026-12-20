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

static void run(char **argv) {
    Engine engine;
    if (!engine.load(argv[1], argv[2], kRate)) {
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
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    run(argv);
    wclap_global_deinit();  // otherwise the bridge's timer thread aborts the process on exit
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
