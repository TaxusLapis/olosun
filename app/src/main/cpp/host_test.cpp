// Runs on the tablet: host_test <plugin.wasm> <cache dir>
#include <cmath>
#include <cstdio>
#include <vector>

#include "plugin_host.h"
#include "wclap-bridge.h"

static constexpr double kRate = 48000;

static double rms(PluginHost &host, double seconds) {
    std::vector<float> out(static_cast<size_t>(seconds * kRate) * 2, 1.0f);
    host.render(out.data(), static_cast<uint32_t>(out.size() / 2));
    double sum = 0;
    for (float s : out) sum += s * s;
    return std::sqrt(sum / out.size());
}

#define CHECK(cond, value) \
    if (!(cond)) { printf("FAIL: %s (got %g)\n", #cond, static_cast<double>(value)); return 1; }

static int run(char **argv) {
    PluginHost host;
    if (!host.load(argv[1], argv[2], kRate)) {
        printf("FAIL: load: %s\n", host.error().c_str());
        return 1;
    }
    double idle = rms(host, 0.1);
    CHECK(idle < 1e-4, idle);
    host.setNote(true);
    double held = rms(host, 0.5);
    CHECK(held > 1e-3, held);
    host.setNote(false);
    rms(host, 3.0);
    double released = rms(host, 0.1);
    CHECK(released < held / 10, released);
    printf("PASS: idle=%g held=%g released=%g\n", idle, held, released);
    return 0;
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    int result = run(argv);
    wclap_global_deinit();  // otherwise the bridge's timer thread aborts the process on exit
    return result;
}
