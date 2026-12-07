// SPDX-License-Identifier: GPL-3.0-or-later
// The handful of PCSX2 settings the ported frame generation code reads, filled in by ARMSX1.
#pragma once
#include <string>
#include "common/Pcsx2Types.h"
struct LsfgConfig {
    bool LsfgEnabled = false;
    /// Output frames per rendered frame: 2, 3 or 4.
    u32 LsfgMultiplier = 2;
    /// Output rate to hold, or 0 for a fixed multiplier.
    u32 LsfgTargetRate = 0;
    /// Motion detail in percent, 25..100.
    u8 LsfgFlowScale = 100;
    bool LsfgFp16 = false;
    std::string LsfgDllPath;
};
extern LsfgConfig GSConfig;
namespace EmuFolders { extern std::string Cache; }
