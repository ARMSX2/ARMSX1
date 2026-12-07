// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <string>
#include <string_view>
namespace Path {
inline std::string Combine(std::string_view base, std::string_view next) {
    std::string out(base);
    if (!out.empty() && out.back() != '/') out += '/';
    return out + std::string(next);
}
}
