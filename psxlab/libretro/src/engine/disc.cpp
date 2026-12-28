// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "disc.h"
#include <libchdr/chd.h>
#include <algorithm>
#include <cctype>
#include <cstring>
#include <map>
#include <sstream>
#ifdef _WIN32
#include <windows.h>
#endif

namespace psxlab {

// ---- files ------------------------------------------------------------------------------------------
namespace {
FILE* openUtf8(const std::string& path){
#ifdef _WIN32
    int n=MultiByteToWideChar(CP_UTF8,0,path.c_str(),-1,nullptr,0);
    std::wstring wide(size_t(n>0?n:1),L'\0');
    if(n>0)MultiByteToWideChar(CP_UTF8,0,path.c_str(),-1,wide.data(),n);
    return _wfopen(wide.c_str(),L"rb");
#else
    return fopen(path.c_str(),"rb");
#endif
}
int seek64(FILE* f,int64_t offset){
#ifdef _WIN32
    return _fseeki64(f,offset,SEEK_SET);
#else
    return fseeko(f,off_t(offset),SEEK_SET);
#endif
}
int64_t tell64(FILE* f){
#ifdef _WIN32
    return _ftelli64(f);
#else
    return int64_t(ftello(f));
#endif
}
std::string upper(std::string s){for(char& c:s)c=char(std::toupper(static_cast<unsigned char>(c)));return s;}
std::string trim(const std::string& s){size_t a=s.find_first_not_of(" \t\r\n"),b=s.find_last_not_of(" \t\r\n");return a==std::string::npos?"":s.substr(a,b-a+1);}
std::string directoryOf(const std::string& path){size_t slash=path.find_last_of("/\\");return slash==std::string::npos?"":path.substr(0,slash+1);}
void rebuildHeader(uint8_t* raw,int lba,int headerMode){
    std::fill(raw+1,raw+11,uint8_t(255));raw[0]=raw[11]=0;int absolute=lba+150;
    raw[12]=uint8_t(bcd(absolute/4500));raw[13]=uint8_t(bcd(absolute/75%60));raw[14]=uint8_t(bcd(absolute%75));raw[15]=uint8_t(headerMode);
}
}

File::File(const std::string& path):f(openUtf8(path)){if(!f)throw DiscError("Cannot open "+path);}
int64_t File::length(){if(fseek(f,0,SEEK_END)!=0)return -1;return tell64(f);}
void File::read(int64_t offset,void* out,size_t bytes){
    if(seek64(f,offset)!=0||fread(out,1,bytes,f)!=bytes)throw DiscError("Disc read failed");
}

// ---- CHD (ChdSource.java, ChdTrackMap.java) ----------------------------------------------------------
namespace {
class ChdDisc final:public SectorSource {
    static constexpr int Unit=2448,Sector=2352,Padding=4;
    FILE* file=nullptr;chd_file* chd=nullptr;std::vector<uint8_t> hunk;uint32_t cached=UINT32_MAX;uint32_t hunkBytes=0;uint64_t logical=0;
    struct Track {bool audio;int start,index1,end,chdFirst,storedFirst,storedEnd;};
    std::vector<Track> tracks;int sectors=0;
    int track(int lba)const{for(int t=int(tracks.size())-1;t>0;t--)if(lba>=tracks[t].start)return t;return 0;}
    void readBytes(uint64_t offset,uint8_t* out,uint32_t length){
        if(offset>logical||length>logical-offset)throw DiscError("CHD read outside disc");
        uint32_t done=0;
        while(done<length){
            uint64_t at=offset+done;uint32_t index=uint32_t(at/hunkBytes),within=uint32_t(at%hunkBytes);
            if(cached!=index){chd_error e=chd_read(chd,index,hunk.data());if(e!=CHDERR_NONE)throw DiscError(chd_error_string(e));cached=index;}
            uint32_t n=std::min(hunkBytes-within,length-done);memcpy(out+done,hunk.data()+within,n);done+=n;
        }
    }
public:
    explicit ChdDisc(const std::string& path){
        File owner(path);
        chd_error e=chd_open_file(owner.handle(),CHD_OPEN_READ,nullptr,&chd);
        if(e!=CHDERR_NONE)throw DiscError(std::string("CHD: ")+chd_error_string(e));
        file=owner.release();
        const chd_header* h=chd_get_header(chd);
        if(h->hunkbytes==0||h->hunkbytes>16*1024*1024||h->unitbytes!=Unit)throw DiscError("Only CD CHDs with 2448-byte units are supported");
        hunkBytes=h->hunkbytes;logical=h->logicalbytes;hunk.resize(hunkBytes);
        // Track table from CHT2 (or older CHTR) metadata; without it keep the flat single-data-track layout.
        int lba=0,frame=0;char meta[256];
        for(uint32_t index=0;index<99;index++){
            uint32_t length=0,tag=0;uint8_t flags=0;memset(meta,0,sizeof meta);
            int number=0,frames=0,pregap=0,postgap=0;char type[64]={0},subtype[64]={0},pgtype[64]={0},pgsub[64]={0};
            if(chd_get_metadata(chd,CDROM_TRACK_METADATA2_TAG,index,meta,sizeof(meta)-1,&length,&tag,&flags)==CHDERR_NONE){
                if(sscanf(meta,CDROM_TRACK_METADATA2_FORMAT,&number,type,subtype,&frames,&pregap,pgtype,pgsub,&postgap)!=8)break;
            }else if(chd_get_metadata(chd,CDROM_TRACK_METADATA_TAG,index,meta,sizeof(meta)-1,&length,&tag,&flags)==CHDERR_NONE){
                if(sscanf(meta,CDROM_TRACK_METADATA_FORMAT,&number,type,subtype,&frames)!=4)break;
            }else break;
            if(number!=int(index)+1||frames<=0)break;
            bool stored=pgtype[0]=='V';
            if(pregap<0||postgap<0||(stored&&pregap>frames)){tracks.clear();break;}
            Track t{};t.audio=strcmp(type,"AUDIO")==0;t.start=lba;t.chdFirst=frame;
            if(stored){t.storedFirst=lba;t.index1=lba+pregap;}else{t.index1=lba+pregap;t.storedFirst=t.index1;}
            t.storedEnd=t.storedFirst+frames;lba=t.storedEnd+postgap;t.end=lba;
            frame+=frames+(Padding-frames%Padding)%Padding;tracks.push_back(t);
        }
        if(!tracks.empty()){
            int origin=tracks[0].index1;
            for(Track& t:tracks){t.start-=origin;t.index1-=origin;t.end-=origin;t.storedFirst-=origin;t.storedEnd-=origin;}
            sectors=tracks.back().end;
        }else sectors=int(logical/Unit);
    }
    ~ChdDisc()override{if(chd)chd_close(chd);if(file)fclose(file);}
    void readSector(int lba,uint8_t* out)override{
        if(tracks.empty()){if(lba<0)throw DiscError("Sector outside disc");readBytes(uint64_t(lba)*Unit,out,Sector);return;}
        int t=track(lba);const Track& tr=tracks[t];
        if(lba<tr.storedFirst||lba>=tr.storedEnd){memset(out,0,Sector);return;}
        readBytes(uint64_t(tr.chdFirst+(lba-tr.storedFirst))*Unit,out,Sector);
        // CHD keeps CD audio big-endian.
        if(tr.audio)for(int i=0;i+1<Sector;i+=2)std::swap(out[i],out[i+1]);
    }
    int sectorCount()const override{return sectors;}
    int lastTrack()const override{return tracks.empty()?1:int(tracks.size());}
    int trackStart(int number)const override{
        if(tracks.empty())return SectorSource::trackStart(number);
        if(number==0)return sectors;if(number<1||number>int(tracks.size()))throw DiscError("No such CHD track");return tracks[number-1].index1;
    }
    int trackNumber(int lba)const override{return tracks.empty()?1:track(lba)+1;}
    int trackIndex(int lba)const override{return tracks.empty()?1:lba<tracks[track(lba)].index1?0:1;}
    int trackRelative(int lba)const override{if(tracks.empty())return lba<0?0:lba;return std::abs(lba-tracks[track(lba)].index1);}
    bool audioTrack(int lba)const override{return !tracks.empty()&&tracks[track(lba)].audio;}
};

// ---- CUE/BIN (CueDisc.java) --------------------------------------------------------------------------
class CueDisc final:public SectorSource {
    struct Mode {int stride,headerMode;bool audio;};
    struct TrackFile {std::string name;std::unique_ptr<File> source;std::vector<int> tracks;};
    struct Track {int number;Mode mode;int file;std::map<int,int> indexes;int pregap=0,postgap=0,fileBegin=0,storedSectors=0,index0=0,index1=0,storedLba=0,end=0;int64_t byteBegin=0;bool hasPregap=false,hasPostgap=false;
        int first()const{auto it=indexes.find(0);return it!=indexes.end()?it->second:indexes.at(1);}};
    std::vector<TrackFile> files;std::vector<Track> tracks;int sectors=0;
    static Mode parseMode(const std::string& v){
        std::string u=upper(v);
        if(u=="AUDIO")return {2352,0,true};if(u=="MODE1/2352")return {2352,1,false};if(u=="MODE1/2048")return {2048,1,false};
        if(u=="MODE2/2352")return {2352,2,false};if(u=="MODE2/2336")return {2336,2,false};if(u=="MODE2/2048")return {2048,2,false};
        throw DiscError("Unsupported CUE track mode: "+v);
    }
    static int number(const std::string& text,int lo,int hi){char* end=nullptr;long n=strtol(text.c_str(),&end,10);if(!end||*end||n<lo||n>hi)throw DiscError("Invalid CUE number: "+text);return int(n);}
    static int time(const std::string& value){
        int m=0,s=0,f=0;char a=0,b=0;std::istringstream in(value);
        if(!(in>>m>>a>>s>>b>>f)||a!=':'||b!=':'||m<0||m>99||s<0||s>59||f<0||f>74)throw DiscError("Invalid CUE time: "+value);
        return m*4500+s*75+f;
    }
    int track(int lba)const{for(int i=int(tracks.size())-1;i>=0;i--)if(lba>=tracks[i].index0)return i;return 0;}
public:
    explicit CueDisc(const std::string& path){
        File cue(path);int64_t size=cue.length();if(size<=0||size>1024*1024)throw DiscError("Invalid CUE file");
        std::string text(size_t(size),'\0');cue.read(0,text.data(),text.size());
        if(text.size()>=3&&uint8_t(text[0])==0xef&&uint8_t(text[1])==0xbb&&uint8_t(text[2])==0xbf)text.erase(0,3);
        std::istringstream lines(text);std::string row;int file=-1,current=-1;
        while(std::getline(lines,row)){
            std::string line=trim(row);if(line.empty())continue;
            std::istringstream words(line);std::string command;words>>command;command=upper(command);
            if(command=="REM"||command=="TITLE"||command=="PERFORMER"||command=="SONGWRITER"||command=="CATALOG"||command=="FLAGS"||command=="ISRC"||command=="CDTEXTFILE")continue;
            if(command=="FILE"){
                std::string rest=trim(line.substr(4)),name,type;
                if(!rest.empty()&&rest[0]=='"'){size_t close=rest.find('"',1);if(close==std::string::npos)throw DiscError("Invalid FILE entry");name=rest.substr(1,close-1);type=trim(rest.substr(close+1));}
                else{std::istringstream r(rest);r>>name>>type;}
                if(upper(type)!="BINARY")throw DiscError("Unsupported CUE file type: "+type);
                files.push_back(TrackFile{name,nullptr,{}});file=int(files.size())-1;current=-1;
            }else if(command=="TRACK"){
                std::string n,mode;words>>n>>mode;if(file<0)throw DiscError("TRACK requires a FILE");
                int number=CueDisc::number(n,1,99);if(number!=int(tracks.size())+1)throw DiscError("CUE tracks must be numbered consecutively");
                Track t{};t.number=number;t.mode=parseMode(mode);t.file=file;tracks.push_back(t);files[file].tracks.push_back(int(tracks.size())-1);current=int(tracks.size())-1;
            }else if(command=="INDEX"){
                std::string n,at;words>>n>>at;if(current<0)throw DiscError("INDEX requires a TRACK");
                tracks[current].indexes[number(n,0,99)]=time(at);
            }else if(command=="PREGAP"||command=="POSTGAP"){
                std::string at;words>>at;if(current<0)throw DiscError(command+" requires a TRACK");
                if(command=="PREGAP"){tracks[current].hasPregap=true;tracks[current].pregap=time(at);}else{tracks[current].hasPostgap=true;tracks[current].postgap=time(at);}
            }else throw DiscError("Unsupported CUE directive: "+command);
        }
        if(tracks.empty())throw DiscError("CUE contains no tracks");
        for(const Track& t:tracks)if(!t.indexes.count(1))throw DiscError("CUE track is missing INDEX 01");
        std::string base=directoryOf(path);
        for(TrackFile& f:files){
            if(f.tracks.empty())throw DiscError("CUE FILE has no tracks: "+f.name);
            std::string name=f.name;for(char& c:name)if(c=='\\')c='/';
            f.source=std::make_unique<File>(base+name);int64_t length=f.source->length();
            int64_t byteAt=0;int previousFrame=0;Mode previousMode=tracks[f.tracks[0]].mode;
            for(size_t i=0;i<f.tracks.size();i++){
                Track& t=tracks[f.tracks[i]];t.fileBegin=t.first();
                if(t.fileBegin<previousFrame)throw DiscError("Overlapping CUE track indexes");
                byteAt+=int64_t(t.fileBegin-previousFrame)*previousMode.stride;t.byteBegin=byteAt;
                int stored;
                if(i+1<f.tracks.size()){int end=tracks[f.tracks[i+1]].first();if(end<=t.indexes.at(1))throw DiscError("Overlapping or empty CUE track");stored=end-t.fileBegin;}
                else{int64_t remaining=length-byteAt;if(remaining<=0||remaining%t.mode.stride!=0)throw DiscError("Truncated or misaligned CUE track: "+f.name);stored=int(remaining/t.mode.stride);}
                t.storedSectors=stored;previousFrame=t.fileBegin;previousMode=t.mode;
            }
        }
        const Track& first=tracks[0];int64_t cursor=-int64_t(first.pregap)-(first.indexes.at(1)-first.fileBegin);
        for(Track& t:tracks){
            int storedGap=t.indexes.at(1)-t.fileBegin;if(storedGap<0)throw DiscError("Invalid CUE INDEX 00/01 ordering");
            t.index0=int(cursor);cursor+=t.pregap;t.storedLba=int(cursor);cursor+=storedGap;t.index1=int(cursor);
            cursor+=int64_t(t.storedSectors)-storedGap+t.postgap;t.end=int(cursor);
        }
        if(cursor<=0)throw DiscError("Empty CUE disc");sectors=int(cursor);
    }
    void readSector(int lba,uint8_t* out)override{
        if(lba<0||lba>=sectors)throw DiscError("Sector outside CUE disc");
        const Track& t=tracks[track(lba)];int offset=lba-t.storedLba;int stride=t.mode.stride;
        uint8_t bytes[2352];
        if(offset>=0&&offset<t.storedSectors)files[t.file].source->read(t.byteBegin+int64_t(offset)*stride,bytes,size_t(stride));else memset(bytes,0,size_t(stride));
        if(stride==2352){memcpy(out,bytes,2352);return;}
        memset(out,0,2352);rebuildHeader(out,lba,t.mode.headerMode);
        int at=(t.mode.headerMode==2&&stride==2048)?24:16;if(at==24)out[18]=out[22]=8;
        memcpy(out+at,bytes,size_t(stride));
    }
    int sectorCount()const override{return sectors;}
    int lastTrack()const override{return int(tracks.size());}
    int trackStart(int number)const override{if(number==0)return sectors;if(number<1||number>int(tracks.size()))throw DiscError("No such CUE track");return tracks[number-1].index1;}
    int trackNumber(int lba)const override{return tracks[track(lba)].number;}
    bool audioTrack(int lba)const override{return tracks[track(lba)].mode.audio;}
    int trackIndex(int lba)const override{
        const Track& t=tracks[track(lba)];if(lba<t.index1)return 0;int result=1;int fileFrame=t.fileBegin+(lba-t.storedLba);
        for(const auto& index:t.indexes)if(index.first>1&&fileFrame>=index.second)result=index.first;
        return result;
    }
    int trackRelative(int lba)const override{const Track& t=tracks[track(lba)];return lba<t.index1?t.index1-lba:lba-t.index1;}
};

// ---- PBP (PbpDisc.java): unencrypted PS1 PSISOIMG/PSTITLEIMG eboots, 16-sector raw-deflate blocks -----
}  // namespace
extern "C" size_t tinfl_decompress_mem_to_mem(void* out,size_t outLength,const void* in,size_t inLength,int flags);  // miniz, via libchdr
namespace {
class PbpDisc final:public SectorSource {
    static constexpr int Sector=2352,BlockSectors=16,BlockBytes=Sector*BlockSectors,MaxBlocks=32256;
    std::unique_ptr<File> file;int64_t fileLength=0;
    std::vector<int64_t> offsets;std::vector<int> sizes,starts,pregaps;std::vector<bool> audio;
    int sectors=0,count=0,cachedBlock=-1;
    std::vector<uint8_t> cache=std::vector<uint8_t>(BlockBytes);
    static uint32_t u32(const uint8_t* b){return uint32_t(b[0])|(uint32_t(b[1])<<8)|(uint32_t(b[2])<<16)|(uint32_t(b[3])<<24);}
    static int bcdValue(uint8_t v){if((v&15)>9||(v>>4)>9)throw DiscError("Invalid BCD in PBP track table");return (v>>4)*10+(v&15);}
    static int time(const uint8_t* b){int m=bcdValue(b[0]),s=bcdValue(b[1]),f=bcdValue(b[2]);if(s>=60||f>=75)throw DiscError("Invalid PBP track time");return m*4500+s*75+f;}
    std::vector<uint8_t> read(int64_t at,size_t size){
        if(at<0||at>fileLength-int64_t(size))throw DiscError("PBP section extends past the file");
        std::vector<uint8_t> data(size);file->read(at,data.data(),size);return data;
    }
    static bool startsWith(const std::vector<uint8_t>& bytes,const char* text,size_t n){return bytes.size()>=n&&memcmp(bytes.data(),text,n)==0;}
    void block(int index){
        if(cachedBlock==index)return;
        cachedBlock=-1;
        if(sizes[index]==0)throw DiscError("PBP has no stored data for block "+std::to_string(index));
        auto compressed=read(offsets[index],size_t(sizes[index]));
        size_t expected=size_t(std::min(BlockSectors,sectors-index*BlockSectors))*Sector;
        std::fill(cache.begin(),cache.end(),0);
        if(compressed.size()==size_t(BlockBytes))memcpy(cache.data(),compressed.data(),compressed.size());
        else{
            size_t used=tinfl_decompress_mem_to_mem(cache.data(),cache.size(),compressed.data(),compressed.size(),0);
            if(used==size_t(-1)||used<expected)throw DiscError("Invalid compressed PBP block "+std::to_string(index));
        }
        cachedBlock=index;
    }
    int track(int lba)const{for(int i=int(starts.size())-1;i>=0;i--)if(lba>=pregaps[size_t(i)])return i;return 0;}
public:
    PbpDisc(const std::string& path,int disc):file(std::make_unique<File>(path)){
        fileLength=file->length();
        auto header=read(0,40);
        if(!(header[0]==0&&header[1]=='P'&&header[2]=='B'&&header[3]=='P'))throw DiscError("Not a PBP container");
        int64_t psar=u32(&header[36]);if(psar<40)throw DiscError("Invalid PBP disc section offset");
        auto signature=read(psar,16);std::vector<int64_t> discs;
        if(startsWith(signature,"PSTITLEIMG000000",16)){
            auto table=read(psar+0x200,20);
            if(startsWith(table,"\0PGD",4))throw DiscError("Encrypted PSN PBP images are not supported; use an unencrypted PS1 disc image");
            for(int i=0;i<5;i++){int64_t offset=u32(&table[size_t(i)*4]);if(offset==0)break;discs.push_back(psar+offset);}
            if(discs.empty())throw DiscError("PBP contains no discs");
        }else if(startsWith(signature,"PSISOIMG0000",12))discs.push_back(psar);
        else throw DiscError("PBP does not contain an unencrypted PS1 disc; PSP applications are not PlayStation discs");
        count=int(discs.size());
        if(disc<0||disc>=count)throw DiscError("PBP disc index is out of range");
        int64_t base=discs[size_t(disc)];
        if(!startsWith(read(base,12),"PSISOIMG0000",12))throw DiscError("Invalid PBP PS1 disc header");
        if(startsWith(read(base+0x400,4),"\0PGD",4))throw DiscError("Encrypted PSN PBP images are not supported; use an unencrypted PS1 disc image");
        auto toc=read(base+0x800,1020);
        if(toc[2]!=0xa0||toc[12]!=0xa1||toc[22]!=0xa2)throw DiscError("Invalid PBP track table");
        int first=bcdValue(toc[7]),last=bcdValue(toc[17]);if(first!=1||last<1||last>99)throw DiscError("Invalid PBP track range");
        starts.resize(size_t(last));pregaps.resize(size_t(last));audio.resize(size_t(last));
        int origin=time(&toc[37]),leadout=time(&toc[27]);
        sectors=leadout-origin;if(sectors<=0||sectors>MaxBlocks*BlockSectors)throw DiscError("Invalid PBP disc length");
        for(int i=0;i<last;i++){
            size_t at=size_t(i+3)*10;if(bcdValue(toc[at+2])!=i+1)throw DiscError("Invalid PBP track numbering");
            starts[size_t(i)]=time(&toc[at+7])-origin;pregaps[size_t(i)]=time(&toc[at+3])-origin;audio[size_t(i)]=toc[at]==1;
            if(starts[size_t(i)]<0||starts[size_t(i)]>=sectors||(i>0&&(pregaps[size_t(i)]<starts[size_t(i-1)]||starts[size_t(i)]<pregaps[size_t(i)])))throw DiscError("Invalid PBP track position");
        }
        int64_t data=base+u32(read(base+0xbfc,4).data());int blocks=(sectors+BlockSectors-1)/BlockSectors;
        int64_t tableEnd=base+0x4000+int64_t(blocks)*32;if(data<tableEnd||data>fileLength)throw DiscError("Invalid PBP compressed-data offset");
        auto table=read(base+0x4000,size_t(blocks)*32);offsets.resize(size_t(blocks));sizes.resize(size_t(blocks));
        for(int i=0;i<blocks;i++){
            offsets[size_t(i)]=data+u32(&table[size_t(i)*32]);sizes[size_t(i)]=table[size_t(i)*32+4]|(table[size_t(i)*32+5]<<8);
            // Some conversions leave unused tail blocks absent: reject a missing block only when it is read.
            if(sizes[size_t(i)]==0&&i!=0)continue;
            if(sizes[size_t(i)]==0||offsets[size_t(i)]<data||offsets[size_t(i)]>fileLength-sizes[size_t(i)])throw DiscError("Invalid or missing PBP data block "+std::to_string(i));
        }
    }
    int discCount()const{return count;}
    void readSector(int lba,uint8_t* out)override{
        if(lba<0||lba>=sectors)throw DiscError("Sector outside PBP disc");
        block(lba/BlockSectors);memcpy(out,cache.data()+size_t(lba%BlockSectors)*Sector,Sector);
    }
    int sectorCount()const override{return sectors;}
    int lastTrack()const override{return int(starts.size());}
    int trackStart(int number)const override{if(number==0)return sectors;if(number<1||number>int(starts.size()))throw DiscError("No such PBP track");return starts[size_t(number-1)];}
    int trackNumber(int lba)const override{return track(lba)+1;}
    int trackIndex(int lba)const override{return lba<starts[size_t(track(lba))]?0:1;}
    int trackRelative(int lba)const override{return std::abs(lba-starts[size_t(track(lba))]);}
    bool audioTrack(int lba)const override{return audio[size_t(track(lba))];}
};

// ---- single-track image (IsoDisc.java layouts) --------------------------------------------------------
class ImageDisc final:public SectorSource {
    std::unique_ptr<File> file;int stride=2352,dataOffset=24,sectors=0;
public:
    explicit ImageDisc(const std::string& path):file(std::make_unique<File>(path)){
        int64_t length=file->length();
        static const int layouts[5][2]={{2048,0},{2352,24},{2352,16},{2448,24},{2448,16}};
        for(const auto& layout:layouts){
            uint8_t pvd[8];
            try{file->read(16LL*layout[0]+layout[1],pvd,8);}catch(const DiscError&){continue;}
            if(pvd[0]==1&&memcmp(pvd+1,"CD001",5)==0&&pvd[6]==1){stride=layout[0];dataOffset=layout[1];sectors=int(length/stride);return;}
        }
        throw DiscError("No ISO9660 filesystem at track 1");
    }
    void readSector(int lba,uint8_t* out)override{
        if(lba<0||lba>=sectors)throw DiscError("Sector outside disc");
        if(stride!=2048){file->read(int64_t(lba)*stride,out,2352);return;}
        // Cooked ISO lacks sync/header/ECC: rebuild the header, preserve all user data.
        memset(out,0,2352);rebuildHeader(out,lba,1);file->read(int64_t(lba)*2048,out+16,2048);
    }
    int sectorCount()const override{return sectors;}
};

// ---- ISO9660 boot path and region (IsoDisc.readBootPath/region) ---------------------------------------
struct Iso {
    SectorSource& disc;
    std::vector<uint8_t> sector(int lba){std::vector<uint8_t> raw(2352);disc.readSector(lba,raw.data());int offset=raw[15]==2?24:16;return std::vector<uint8_t>(raw.begin()+offset,raw.begin()+offset+2048);}
    static uint32_t le(const uint8_t* b){return uint32_t(b[0])|(uint32_t(b[1])<<8)|(uint32_t(b[2])<<16)|(uint32_t(b[3])<<24);}
    std::vector<uint8_t> contents(uint32_t first,uint32_t size){
        if(size>2*1024*1024+2048)throw DiscError("ISO entry exceeds size limit");
        std::vector<uint8_t> out(size);for(uint32_t at=0;at<size;at+=2048){auto block=sector(int(first+at/2048));memcpy(out.data()+at,block.data(),std::min<uint32_t>(2048,size-at));}
        return out;
    }
    static std::string normalize(std::string s){size_t semi=s.find(';');if(semi!=std::string::npos)s.resize(semi);return upper(s);}
    bool find(const std::string& path,uint32_t& first,uint32_t& size){
        auto pvd=sector(16);if(pvd[0]!=1||memcmp(pvd.data()+1,"CD001",5)!=0)return false;
        first=le(&pvd[156+2]);size=le(&pvd[156+10]);bool directory=true;
        std::string rest=path;for(char& c:rest)if(c=='\\')c='/';
        std::istringstream parts(rest);std::string part;
        while(std::getline(parts,part,'/')){
            if(part.empty())continue;if(!directory)return false;
            auto dir=contents(first,size);bool found=false;
            for(size_t p=0;p<dir.size();){
                int n=dir[p];if(n==0){p=(p/2048+1)*2048;continue;}
                if(p+33>dir.size()||n<34)break;
                int nameSize=dir[p+32];std::string name(reinterpret_cast<const char*>(&dir[p+33]),size_t(std::min<int>(nameSize,int(dir.size()-p-33))));
                if(normalize(name)==normalize(part)){first=le(&dir[p+2]);size=le(&dir[p+10]);directory=(dir[p+25]&2)!=0;found=true;break;}
                p+=size_t(n);
            }
            if(!found)return false;
        }
        return true;
    }
};
void identify(SectorSource& disc){
    try{
        Iso iso{disc};uint32_t first=0,size=0;disc.bootPath="PSX.EXE";
        if(iso.find("SYSTEM.CNF",first,size)&&size<65536){
            auto bytes=iso.contents(first,size);std::string cnf(bytes.begin(),bytes.end());std::istringstream lines(cnf);std::string line;
            while(std::getline(lines,line)){
                std::string u=upper(trim(line));if(u.rfind("BOOT",0)!=0)continue;
                size_t colon=u.find("CDROM:");if(colon==std::string::npos)continue;
                std::string value=trim(line.substr(colon+6));size_t space=value.find_first_of(" \t");if(space!=std::string::npos)value.resize(space);
                disc.bootPath=value;break;
            }
        }
    }catch(const DiscError&){disc.bootPath.clear();}
    std::string name=upper(disc.bootPath);
    auto has=[&](const char* a,const char* b){return name.find(a)!=std::string::npos||name.find(b)!=std::string::npos;};
    disc.region=has("SCUS_","SLUS_")?'A':has("SCES_","SLES_")?'E':(has("SCPS_","SLPS_")||has("SCPM_","SLPM_"))?'I':' ';
    // SCUS_946.00;1 -> SCUS-94600
    std::string base=name;size_t slash=base.find_last_of("\\/:");if(slash!=std::string::npos)base=base.substr(slash+1);
    size_t semi=base.find(';');if(semi!=std::string::npos)base.resize(semi);
    std::string serial;for(char c:base){if(c=='_')serial+='-';else if(c!='.')serial+=c;}
    disc.serial=serial=="PSXEXE"?"":serial;
}
}  // namespace

int discCountOf(const std::string& path){
    std::string lower=path;for(char& c:lower)c=char(std::tolower(static_cast<unsigned char>(c)));
    if(lower.size()<4||lower.compare(lower.size()-4,4,".pbp")!=0)return 1;
    return PbpDisc(path,0).discCount();
}

std::unique_ptr<SectorSource> openDisc(const std::string& path,int discIndex){
    std::string lower=path;for(char& c:lower)c=char(std::tolower(static_cast<unsigned char>(c)));
    auto ends=[&](const char* suffix){size_t n=strlen(suffix);return lower.size()>=n&&lower.compare(lower.size()-n,n,suffix)==0;};
    std::unique_ptr<SectorSource> disc;
    if(ends(".chd"))disc=std::make_unique<ChdDisc>(path);
    else if(ends(".cue"))disc=std::make_unique<CueDisc>(path);
    else if(ends(".pbp"))disc=std::make_unique<PbpDisc>(path,discIndex);
    else disc=std::make_unique<ImageDisc>(path);
    identify(*disc);
    return disc;
}
}  // namespace psxlab
