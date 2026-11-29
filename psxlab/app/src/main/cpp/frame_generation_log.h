// Android-only frame generation diagnostics: one logcat line (tag PSXLabFrameGen) every two seconds while
// in-between pictures are being made, so a device run shows whether they are interpolated or only repeat
// the newest frame, and why (no motion estimate, or the scene-cut test firing).
#pragma once
#include <android/log.h>
#include <chrono>
#include <cstdint>
#include "frame_generation.h"

namespace psxfg {
struct FrameGenLog {
    uint64_t captures = 0, estimates = 0, interpolated = 0, newest = 0;
    std::chrono::steady_clock::time_point next{};
    void captured(bool estimate) { captures++; if (estimate) estimates++; }
    void presented(bool generated) { (generated ? interpolated : newest)++; }
    bool due() {
        auto now = std::chrono::steady_clock::now();
        if (now < next) return false;
        next = now + std::chrono::seconds(2);
        return true;
    }
    void report(const char* api, int w, int h, bool motion, uint32_t errorSum, uint32_t blocks, uint32_t zeroSum) const {
        __android_log_print(ANDROID_LOG_INFO, "PSXLabFrameGen",
            "%s %dx%d captures=%llu estimated=%llu interpolated=%llu newest=%llu motion=%d meanError=%.3f stillError=%.3f blocks=%u cut=%d",
            api, w, h, (unsigned long long)captures, (unsigned long long)estimates, (unsigned long long)interpolated,
            (unsigned long long)newest, motion ? 1 : 0, blocks ? errorSum / 1000.0 / blocks : 0.0,
            blocks ? zeroSum / 1000.0 / blocks : 0.0, blocks, sceneCut(errorSum, zeroSum, blocks) ? 1 : 0);
    }
};
}
