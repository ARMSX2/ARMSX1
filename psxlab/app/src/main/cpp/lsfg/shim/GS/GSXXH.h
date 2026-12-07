// SPDX-License-Identifier: GPL-3.0-or-later
// Stand-in for PCSX2's XXH3 helper. Only used to notice that Lossless.dll changed, so any hash
// that is stable across runs does: this is FNV-1a.
#pragma once
#include "common/Pcsx2Types.h"
inline u64 GSXXH3_64bits(const void* data, size_t size) {
    const u8* p = static_cast<const u8*>(data);
    u64 h = 1469598103934665603ull;
    for (size_t i = 0; i < size; i++) { h ^= p[i]; h *= 1099511628211ull; }
    return h;
}
