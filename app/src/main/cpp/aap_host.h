#pragma once
#include "plugin_host.h"

namespace aap {
class PluginClient;
class RemotePluginInstance;
}

// An instrument from another app (AAP, Audio Plugins For Android). It runs in that app's process and fills shared
// memory, so a crash there only silences the track.
class AapHost : public PluginHost {
public:
    ~AapHost() override;
    // The client must be connected to the plugin's app already, and outlive this.
    bool load(aap::PluginClient *client, const char *id, int sampleRate);
    bool process(const NoteEvent *events, uint32_t count, float *left, float *right, uint32_t frames) override;
    // The number the plugin's app knows this instance by.
    int instanceId() const;

private:
    void readTurns(const void *packets, int64_t bytes);

    aap::PluginClient *client_ = nullptr;
    aap::RemotePluginInstance *instance_ = nullptr;
    int rate_ = 0;
    int eventPort_ = -1, eventOutPort_ = -1, leftPort_ = -1, rightPort_ = -1;
};
