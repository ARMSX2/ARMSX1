/* psx_exe_load() must refuse a header that would write outside RAM, a short or foreign
   file, and a missing one -- and must leave the machine untouched when it does. */
#define _DARWIN_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#include <unistd.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include "psx/exe.h"
void psx_cpu_invalidate_range(psx_cpu_t* c, uint32_t a, uint32_t b) { (void)c;(void)a;(void)b; }
static void mk(const char* path, const char* id, uint32_t dest, uint32_t size, size_t body) {
    static unsigned char h[0x800]; memset(h,0,sizeof h); psx_exe_hdr_t hd; memset(&hd,0,sizeof hd);
    memcpy(hd.id,id,8); hd.ipc=0x80010000; hd.ramdest=dest; hd.filesz=size; memcpy(h,&hd,sizeof hd);
    FILE* f=fopen(path,"wb"); fwrite(h,1,sizeof h,f); for(size_t i=0;i<body;i++) fputc(0xAB,f); fclose(f); }
int main(void){
    static psx_cpu_t cpu; static psx_bus_t bus; static psx_ram_t ram;
    ram.size=0x200000; ram.buf=malloc(ram.size); memset(ram.buf,0,ram.size); bus.ram=&ram; cpu.bus=&bus;
    char path[] = "/tmp/armsx-exe-XXXXXX"; int fd = mkstemp(path); assert(fd >= 0); close(fd); const char* p = path;
    mk(p,"PS-X EXE",0x80010000,0x800,0x800); assert(psx_exe_load(&cpu,p)==0); assert(ram.buf[0x10000]==0xAB && cpu.pc==0x80010000);
    mk(p,"PS-X EXE",0xa0010000,0x800,0x800); assert(psx_exe_load(&cpu,p)==0);            /* KSEG1 mirror */
    mk(p,"PS-X EXE",0x801ff000,0x2000,0x2000); assert(psx_exe_load(&cpu,p)==3);          /* runs past RAM */
    mk(p,"PS-X EXE",0x80300000,0x800,0x800); assert(psx_exe_load(&cpu,p)==3);            /* starts past RAM */
    mk(p,"PS-X EXE",0x80010000,0xfffff000u,0x800); assert(psx_exe_load(&cpu,p)==3);      /* huge size */
    mk(p,"NOTANEXE",0x80010000,0x800,0x800); assert(psx_exe_load(&cpu,p)==2);
    FILE* f=fopen(p,"wb"); fputs("short",f); fclose(f); assert(psx_exe_load(&cpu,p)==2);
    assert(unlink(p)==0); assert(psx_exe_load(&cpu,p)==1);
    puts("exe loader checks passed"); return 0; }
