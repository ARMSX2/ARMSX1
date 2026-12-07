// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdio>
#include <optional>
#include <string>
#include <vector>
#include <sys/stat.h>
#include "common/Pcsx2Types.h"
struct FILESYSTEM_STAT_DATA { s64 Size = 0; s64 ModificationTime = 0; };
namespace FileSystem {
inline bool StatFile(const char* path, FILESYSTEM_STAT_DATA* out) {
    struct stat s{};
    if (stat(path, &s) != 0 || !S_ISREG(s.st_mode)) return false;
    out->Size = s.st_size; out->ModificationTime = s.st_mtime; return true;
}
inline bool FileExists(const char* path) { FILESYSTEM_STAT_DATA s; return StatFile(path, &s); }
inline bool DeleteFilePath(const char* path) { return std::remove(path) == 0; }
inline std::optional<std::vector<u8>> ReadBinaryFile(const char* path) {
    FILESYSTEM_STAT_DATA s;
    if (!StatFile(path, &s) || s.Size < 0 || s.Size > (256ll << 20)) return std::nullopt;
    std::FILE* f = std::fopen(path, "rb");
    if (!f) return std::nullopt;
    std::vector<u8> data(static_cast<size_t>(s.Size));
    const size_t got = data.empty() ? 0 : std::fread(data.data(), 1, data.size(), f);
    std::fclose(f);
    if (got != data.size()) return std::nullopt;
    return data;
}
inline bool WriteBinaryFile(const char* path, const void* data, size_t size) {
    const std::string temp = std::string(path) + ".tmp";
    std::FILE* f = std::fopen(temp.c_str(), "wb");
    if (!f) return false;
    const bool ok = std::fwrite(data, 1, size, f) == size;
    if (std::fclose(f) != 0 || !ok || std::rename(temp.c_str(), path) != 0) { std::remove(temp.c_str()); return false; }
    return true;
}
}
