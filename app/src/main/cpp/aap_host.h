#pragma once
#include <bitset>

#include "plugin_host.h"

namespace aap {
class PluginClient;
class RemotePluginInstance;
}

// An instrument from another app (AAP, Audio Plugins For Android). It runs in that app's process and fills shared
// memory, so a crash there only silences the track. A thread of its own waits for that app, so one that hangs holds
// up the sound for 20 ms once and then only silences the track too, until it answers again.
class AapHost : public PluginHost {
public:
    ~AapHost() override;
    // The client must be connected to the plugin's app already, and outlive this.
    bool load(aap::PluginClient *client, const char *id, int sampleRate, const std::vector<uint8_t> &state = {});
    bool saveState(std::vector<uint8_t> &state) override;
    bool process(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames) override;
    // The number the plugin's app knows this instance by.
    int instanceId() const;

    // While a file is rendered nobody is listening: wait longer.
    static std::atomic<bool> patient;

private:
    struct Worker;
    static void *work(void *worker);
    bool answered();
    void readTurns(const void *packets, int64_t bytes);

    aap::PluginClient *client_ = nullptr;
    aap::RemotePluginInstance *instance_ = nullptr;
    Worker *worker_ = nullptr;  // frees itself and the instance once told to end
    bool waiting_ = false;      // it has not returned from a block yet
    std::bitset<128> ended_;    // keys released meanwhile
    int rate_ = 0;
    int eventPort_ = -1, eventOutPort_ = -1, leftPort_ = -1, rightPort_ = -1;
};
