// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <android/log.h>
#include <string>
#include <string_view>
struct LsfgConsole {
    template <typename... A> void Error(const char* f, A... a) const { __android_log_print(ANDROID_LOG_ERROR, "PSX-LSFG", f, a...); }
    template <typename... A> void Warning(const char* f, A... a) const { __android_log_print(ANDROID_LOG_WARN, "PSX-LSFG", f, a...); }
    template <typename... A> void WriteLn(const char* f, A... a) const { __android_log_print(ANDROID_LOG_INFO, "PSX-LSFG", f, a...); }
};
inline constexpr LsfgConsole Console{};
namespace fmt {
// The one shape the ported code uses: fmt::format("{}_{}", a, b).
inline std::string format(const char*, std::string_view a, std::string_view b) { return std::string(a) + "_" + std::string(b); }
}
