# Lossless Scaling frame generation (LSFG)

Runs the frame generation shaders from a user's own `Lossless.dll` (Lossless Scaling, Steam) on
Vulkan. Nothing from Lossless Scaling is shipped here: the shaders are read from the user's file.

## Origin and licence

The files in this folder (not `shim/` or `lsfg_platform.cpp`) are copied unchanged from ARMSX2
(`pcsx2/GS/Renderers/Vulkan/FrameGen`, commit ec01139), which ported them from Eden (eden-emu PR
#4263), which built them on lsfg-vk. Each file keeps its notice:

    Copyright 2026 Eden Emulator Project
    Copyright 2025 lsfg-vk
    SPDX-License-Identifier: GPL-3.0-or-later

The licence text is `COPYING.GPLv3`. **This code is GPL-3.0-or-later.** A build that includes it
must be distributed under the GPL as a whole, so it must not ship in a release under the ARMSX
Proprietary License. Keep it out of releases until ARMSX1's licence allows it.

## How it fits

The port includes PCSX2 headers. `shim/` provides stand-ins for the few it needs (settings, file
access, a framed cache file, the Vulkan device, five VMA calls), so the copied files build with no
edits and stay diffable against ARMSX2. `lsfg_platform.cpp` holds the stand-ins' definitions.
