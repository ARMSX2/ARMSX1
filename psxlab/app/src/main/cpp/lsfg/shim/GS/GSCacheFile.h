// SPDX-License-Identifier: GPL-3.0-or-later
// Stand-in for PCSX2's framed cache file: a small header (magic, kind, stamp digest, payload
// checksum and size) in front of the payload, written to a temporary file and renamed.
#pragma once
#include <cstring>
#include <string>
#include <string_view>
#include <vector>
#include "common/FileSystem.h"
#include "common/Pcsx2Types.h"
#include "GS/GSXXH.h"
namespace GSCacheFile {
inline constexpr u32 KIND_LSFG_SPIRV = 1;
enum class ReadResult { Ok, Missing, Invalid };
class Stamp {
public:
    void Add(std::string_view key, std::string_view value) { text.append(key).append("=").append(value).append(";"); }
    u64 GetDigest() const { return GSXXH3_64bits(text.data(), text.size()); }
private:
    std::string text;
};
/// Changes with every build, so a cache made by other code is never trusted.
inline std::string GetBuildId() { return std::string(__DATE__ " " __TIME__); }
inline std::string ShortName(u64 digest) {
    char name[17];
    std::snprintf(name, sizeof(name), "%08x", static_cast<u32>(digest ^ (digest >> 32)));
    return name;
}
/// PCSX2 removes caches left by other builds here; ARMSX1 keeps one fixed-size file per build,
/// so stale ones are left for the app's cache clearing.
inline void PruneOtherIdentities(const std::string&, std::string_view, const std::string&, int) {}
struct Frame { u32 magic, kind; u64 stamp, checksum, size; };
inline constexpr u32 FRAME_MAGIC = 0x46434c50;
inline bool WriteFramedFile(const std::string& path, u32 kind, const Stamp& stamp, const void* data, size_t size) {
    const Frame frame{FRAME_MAGIC, kind, stamp.GetDigest(), GSXXH3_64bits(data, size), size};
    std::vector<u8> out(sizeof(frame) + size);
    std::memcpy(out.data(), &frame, sizeof(frame));
    if (size) std::memcpy(out.data() + sizeof(frame), data, size);
    return FileSystem::WriteBinaryFile(path.c_str(), out.data(), out.size());
}
inline ReadResult ReadFramedFile(const std::string& path, u32 kind, const Stamp& stamp, std::vector<u8>* out) {
    std::optional<std::vector<u8>> file = FileSystem::ReadBinaryFile(path.c_str());
    if (!file) return ReadResult::Missing;
    Frame frame{};
    if (file->size() < sizeof(frame)) return ReadResult::Invalid;
    std::memcpy(&frame, file->data(), sizeof(frame));
    if (frame.magic != FRAME_MAGIC || frame.kind != kind || frame.stamp != stamp.GetDigest() ||
        frame.size != file->size() - sizeof(frame) ||
        frame.checksum != GSXXH3_64bits(file->data() + sizeof(frame), frame.size)) return ReadResult::Invalid;
    out->assign(file->begin() + sizeof(frame), file->end());
    return ReadResult::Ok;
}
}
