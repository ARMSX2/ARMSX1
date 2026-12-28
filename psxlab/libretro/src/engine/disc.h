// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Disc images as raw 2352-byte sectors at disc LBAs (00:02:00 is LBA 0). C++ port of PSX Lab's
// SectorSource, ChdSource/ChdTrackMap, CueDisc and the sector side of IsoDisc.
#pragma once
#include <array>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <optional>
#include <stdexcept>
#include <string>
#include <vector>

namespace psxlab {

struct DiscError:std::runtime_error {using std::runtime_error::runtime_error;};

inline int bcd(int n){return ((n/10)<<4)|(n%10);}

class SectorSource {
public:
    virtual ~SectorSource()=default;
    /** Raw 2352-byte data/audio sector; throws DiscError for an unreadable sector. */
    virtual void readSector(int lba,uint8_t* out)=0;
    virtual int sectorCount()const=0;
    /** Track 0 denotes lead-out; track addresses are INDEX 01 disc LBAs. */
    virtual int lastTrack()const{return 1;}
    virtual int trackStart(int track)const{if(track==0)return sectorCount();if(track==1)return 0;throw DiscError("No such disc track");}
    virtual int trackNumber(int)const{return 1;}
    virtual int trackIndex(int)const{return 1;}
    virtual int trackRelative(int lba)const{return lba<0?0:lba;}
    virtual bool audioTrack(int)const{return false;}
    /** LibCrypt: the sector's recorded (bad-CRC) Q subchannel exists. */
    virtual bool subchannelQ(int)const{return false;}
    /** Disc-region identifier inferred from the executable serial: 'A', 'E', 'I' or ' '. */
    char region=' ';
    std::string bootPath,serial;
};

/** Open a .chd, .cue, .pbp or .bin/.img/.iso (single data track) image; `disc` picks one disc of a
 *  multi-disc PBP (zero-based). Region, boot path and serial are filled in. */
std::unique_ptr<SectorSource> openDisc(const std::string& path,int disc=0);
/** How many discs an image holds: a multi-disc PBP's count, otherwise 1. */
int discCountOf(const std::string& path);

/** A file on disk, read with 64-bit offsets. */
class File {
    FILE* f=nullptr;
public:
    explicit File(const std::string& path);
    ~File(){if(f)fclose(f);}
    File(const File&)=delete;File& operator=(const File&)=delete;
    int64_t length();
    void read(int64_t offset,void* out,size_t bytes);
    FILE* handle(){return f;}
    FILE* release(){FILE* h=f;f=nullptr;return h;}
};
}  // namespace psxlab
