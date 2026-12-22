// Runs on the tablet: engine_test <plugin.wasm> <cache dir>
#include <cmath>
#include <cstring>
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

// A CBOR text (shorter than 24 bytes), and the messages of the clap.webview pages that Signalsmith's host knows.
static void put(std::vector<uint8_t> &out, const char *text) {
    out.push_back(static_cast<uint8_t>(0x60 + strlen(text)));
    out.insert(out.end(), text, text + strlen(text));
}
static void putNumber(std::vector<uint8_t> &out, double value) {
    uint64_t bits;
    memcpy(&bits, &value, sizeof(bits));
    out.push_back(0xfb);
    for (int shift = 56; shift >= 0; shift -= 8) out.push_back(static_cast<uint8_t>(bits >> shift));
}

// A plugin with its own page: the page loads, the plugin answers it, and a knob turned there arrives here.
static void checkPage(PluginHost &host, Engine &engine) {
    const std::string uri = host.pageUri();
    if (uri.empty()) return;
    printf("plugin page %s\n", uri.c_str());
    std::string mime;
    std::vector<uint8_t> data;
    CHECK(host.pageResource(uri.c_str(), mime, data) && mime.rfind("text/html", 0) == 0, data.size());

    std::vector<uint8_t> ready{0xa1};
    put(ready, "type");
    put(ready, "ready");
    host.pageReceive(ready.data(), ready.size());
    play(engine, 0.05);
    const size_t answers = host.pagePoll().size();
    CHECK(answers > 0, answers);

    const auto &param = host.params()[0];
    for (const char *type : {"begin", "value", "end"}) {
        const bool value = !strcmp(type, "value");
        std::vector<uint8_t> message{static_cast<uint8_t>(value ? 0xa3 : 0xa2)};
        put(message, "type");
        put(message, type);
        put(message, "id");
        message.push_back(0x1a);
        for (int shift = 24; shift >= 0; shift -= 8) message.push_back(static_cast<uint8_t>(param.id >> shift));
        if (value) {
            put(message, "value");
            putNumber(message, param.max);
        }
        host.pageReceive(message.data(), message.size());
    }
    play(engine, 0.05);
    const auto turned = host.takeChanged();
    CHECK(turned.size() == 1 && turned[0].first == 0 && turned[0].second == param.max, turned.size());
    host.setParam(0, param.preset);
    play(engine, 0.05);
    host.pageClose();
}

// What a plugin remembers goes into a new one, which does not report it as turned by hand.
static void checkState(char **argv) {
    PluginHost one;
    if (!one.load(argv[1], argv[2], kRate)) return;
    float left[256], right[256];
    const auto &param = one.params()[0];
    const double there = param.preset == param.min ? param.max : param.min;
    std::vector<uint8_t> before, state, again;
    if (!one.saveState(before)) {
        printf("the plugin has no state\n");
        return;
    }
    one.setParam(0, there);
    one.process(nullptr, 0, left, right, 256);
    CHECK(one.saveState(state) && state != before, state.size());
    PluginHost two;
    CHECK(two.load(argv[1], argv[2], kRate, state), 0);
    CHECK(two.saveState(again) && again == state, again.size());
    CHECK(two.takeChanged().empty(), 0);
    PluginHost three;  // a broken one does no harm
    CHECK(three.load(argv[1], argv[2], kRate, {1}), 0);
}

// plugin == false: the built-in synth
static void run(char **argv, bool plugin) {
    Engine engine;
    engine.prepare(kRate);
    std::shared_ptr<PluginHost> first;
    if (plugin) {  // the plugin on the first two tracks
        for (int track = 0; track < 2; ++track) {
            auto host = std::make_shared<PluginHost>();
            if (!host->load(argv[1], argv[2], kRate)) {
                printf("FAIL: load: %s\n", host->error().c_str());
                ++failures;
                return;
            }
            CHECK(!host->params().empty(), host->params().size());
            if (track == 0) first = host;
            engine.setPlugin(track, std::move(host));
        }
    }
    const double quiet = 1e-3;
    Level l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);
    if (first) checkPage(*first, engine);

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
    // an edit during playback lets a sounding note ring whose end is still there, and stops one whose end is gone
    engine.setNotes({{{0, 60, 0.8f}, {2000, 60, 0}}, {}});
    engine.play(0);
    play(engine, 0.5);
    engine.setNotes({{{0, 60, 0.8f}, {960, 72, 0.8f}, {970, 72, 0}, {2000, 60, 0}}, {}});
    play(engine, 0.5);
    l = play(engine, 0.3);
    CHECK(l.left > 0.02, l.left);
    engine.setNotes({{}, {}});
    play(engine, 3.0);
    l = play(engine, 0.1);
    CHECK(l.left < quiet, l.left);
    engine.stop();
    play(engine, 0.1);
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

        // a drum track: the kick sounds, a loaded silent sample replaces it, effects and limiter are in the path
        engine.setDrums(1, true);
        engine.preview(1, 36);
        l = play(engine, 0.2);
        CHECK(l.left > 0.02, l.left);
        play(engine, 2.0);
        engine.setSample(1, 9, std::make_shared<const Sample>(Sample{std::vector<float>(4800, 0.0f), 1}));
        engine.preview(1, 36);
        l = play(engine, 0.2);
        CHECK(l.left < quiet, l.left);
        engine.setSample(1, 9, nullptr);
        engine.setFx(1, TrackFx::kReverbMix, 1);
        engine.preview(1, 36);
        play(engine, 0.7);  // the kick itself has ended, the room has not
        l = play(engine, 0.2);
        CHECK(l.left > 1e-4, l.left);
        engine.setFx(1, TrackFx::kReverbMix, 0);
        engine.setCeiling(-24);
        play(engine, 1.0);
        engine.preview(1, 36);
        l = play(engine, 0.2);
        CHECK(l.left > 0.005 && l.left < 0.064, l.left);

        // notes played by hand sound until released, and neither stop nor an edit cuts them
        engine.setCeiling(0);
        engine.live(0, 60, 0.8f);
        engine.setNotes({{}, {}});
        engine.stop();
        play(engine, 0.5);
        l = play(engine, 0.2);
        CHECK(l.left > 0.02, l.left);
        engine.live(0, 60, 0);
        play(engine, 3.0);
        l = play(engine, 0.1);
        CHECK(l.left < quiet, l.left);

        // count-in: one bar of clicks with the song silent, then the song from the asked tick
        engine.setNotes({{{0, 48, 0.8f}, {384, 48, 0}}, {}});
        engine.setGain(0, 0, 0);
        engine.setCountIn(true);
        engine.play(0);
        l = play(engine, 0.04);
        CHECK(l.left > 0.02, l.left);  // the click itself
        CHECK(engine.position() < 0, engine.position());
        play(engine, 2.0);
        CHECK(std::abs(engine.position() - 8) <= 3, engine.position());
        engine.setGain(0, 1, 1);
        l = play(engine, 0.3);
        CHECK(l.left > 0.02, l.left);
        engine.stop();
        play(engine, 3.0);

        // a sampler track: silent without zones, sounds with one
        engine.setCeiling(0);
        engine.setDrums(1, false);
        engine.setZones(1, std::make_shared<const ZoneSet>());
        play(engine, 1.0);
        engine.preview(1, 60);
        l = play(engine, 0.2);
        CHECK(l.left < quiet, l.left);
        Zone zone;
        zone.sample = std::make_shared<const Sample>(Sample{wave, 1});
        zone.p = {60, 0, 0, 127, 1, 127, 1, 0, 0, 1, 0, 1, 1, 0, 0};
        engine.setZones(1, std::make_shared<const ZoneSet>(ZoneSet{zone}));
        engine.preview(1, 60);
        l = play(engine, 0.2);
        CHECK(l.left > 0.02, l.left);
        engine.setZones(1, nullptr);
    }
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    run(argv, true);
    run(argv, false);
    checkState(argv);
    wclap_global_deinit();  // otherwise the bridge's timer thread aborts the process on exit
    if (!failures) printf("PASS\n");
    return failures ? 1 : 0;
}
