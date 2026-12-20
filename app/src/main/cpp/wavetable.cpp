#include "wavetable.h"

#include <algorithm>
#include <cmath>
#include <complex>

namespace {

// In-place radix-2 FFT; sign -1 forward, +1 inverse (unscaled).
void fft(std::vector<std::complex<float>> &x, float sign) {
    const size_t n = x.size();
    for (size_t i = 1, j = 0; i < n; ++i) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(x[i], x[j]);
    }
    for (size_t length = 2; length <= n; length <<= 1) {
        const std::complex<float> turn = std::polar(1.0f, sign * 2 * static_cast<float>(M_PI) / length);
        for (size_t start = 0; start < n; start += length) {
            std::complex<float> w = 1;
            for (size_t k = start; k < start + length / 2; ++k, w *= turn) {
                const std::complex<float> even = x[k], odd = x[k + length / 2] * w;
                x[k] = even + odd;
                x[k + length / 2] = even - odd;
            }
        }
    }
}

}  // namespace

Wavetable::Wavetable(const float *samples, int frames)
    : frames_(std::clamp(frames, 1, kMaxFrames)), data_(static_cast<size_t>(kLevels) * frames_ * kSize) {
    std::vector<std::complex<float>> spectrum(kSize), cycle(kSize);
    for (int f = 0; f < frames_; ++f) {
        for (int i = 0; i < kSize; ++i) spectrum[i] = samples[f * kSize + i];
        fft(spectrum, -1);
        for (int level = 0; level < kLevels; ++level) {
            const int top = std::min(1024 >> level, kSize / 2 - 1);
            cycle.assign(kSize, 0);  // bin 0 stays empty: no DC
            for (int h = 1; h <= top; ++h) {
                cycle[h] = spectrum[h];
                cycle[kSize - h] = spectrum[kSize - h];
            }
            fft(cycle, 1);
            float *out = &data_[(static_cast<size_t>(level) * frames_ + f) * kSize];
            for (int i = 0; i < kSize; ++i) out[i] = cycle[i].real() / kSize;
        }
    }
}

float Wavetable::read(float phase, float step, float position) const {
    int level = 0;
    while (level < kLevels - 1 && (1024 >> level) * step > 0.5f) ++level;
    const float at = position * (frames_ - 1);
    const int first = static_cast<int>(at), second = std::min(first + 1, frames_ - 1);
    const float index = phase * kSize;
    const int i = static_cast<int>(index) & (kSize - 1), j = (i + 1) & (kSize - 1);
    const float x = index - static_cast<int>(index);
    auto sample = [&](int frame) {
        const float *d = &data_[(static_cast<size_t>(level) * frames_ + frame) * kSize];
        return d[i] + (d[j] - d[i]) * x;
    };
    const float a = sample(first);
    return a + (sample(second) - a) * (at - first);
}
