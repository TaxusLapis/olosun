#pragma once
#include <cstdint>

// A note on (velocity > 0) or off, [frame] samples into the block.
struct NoteEvent {
    uint32_t frame;
    uint8_t key;
    float velocity;
};
