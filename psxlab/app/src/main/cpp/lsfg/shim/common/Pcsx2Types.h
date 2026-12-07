// SPDX-License-Identifier: GPL-3.0-or-later
// ARMSX1 stand-in for PCSX2's scalar aliases, so the frame generation code ported from ARMSX2
// (itself ported from Eden) compiles unchanged. See lsfg/README.md.
#pragma once
#include <cstddef>
#include <cstdint>
using u8 = std::uint8_t; using u16 = std::uint16_t; using u32 = std::uint32_t; using u64 = std::uint64_t;
using s8 = std::int8_t; using s16 = std::int16_t; using s32 = std::int32_t; using s64 = std::int64_t;
#define __forceinline_odr inline __attribute__((always_inline, unused))
#define __fi __attribute__((always_inline, unused))
