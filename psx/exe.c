#include <stdio.h>
#include <string.h>

#include "exe.h"
#include "log.h"

int psx_exe_load(psx_cpu_t* cpu, const char* path) {
    if (!path)
        return 0;

    FILE* file = fopen(path, "rb");

    if (!file)
        return 1;

    // Read header. A short read is a failure, not "some bytes arrived".
    psx_exe_hdr_t hdr;

    if (fread((char*)&hdr, 1, sizeof(psx_exe_hdr_t), file) != sizeof(psx_exe_hdr_t)) {
        fclose(file);

        return 2;
    }

    if (memcmp(hdr.id, "PS-X EXE", 8) != 0) {
        log_error("'%s' is not a PS-X EXE", path);
        fclose(file);

        return 2;
    }

    // The header is untrusted: refuse anything that would land outside the RAM
    // allocation instead of writing past it. Same rule as psx_fastboot().
    const uint32_t offset = hdr.ramdest & 0x1fffffff;
    const size_t ram_size = cpu->bus->ram->size;

    if (!hdr.filesz || offset >= ram_size || hdr.filesz > (ram_size - offset)) {
        log_error("PS-X EXE '%s' header out of range (dest=%08x size=%u)",
                  path, hdr.ramdest, hdr.filesz);
        fclose(file);

        return 3;
    }

    // Seek to program start and read to RAM directly
    if (fseek(file, 0x800, SEEK_SET) != 0 ||
        !fread(cpu->bus->ram->buf + offset, 1, hdr.filesz, file)) {
        fclose(file);

        return 3;
    }

    fclose(file);

    psx_cpu_invalidate_range(cpu, offset, hdr.filesz);

    // Load initial register values
    cpu->pc = hdr.ipc;
    cpu->next_pc = cpu->pc + 4;
    cpu->r[28] = hdr.igp;

    if (hdr.ispb) {
        cpu->r[29] = hdr.ispb + hdr.ispoff;
        cpu->r[30] = cpu->r[29];
    }

    log_info("Loaded PS-X EXE file \"%s\" (PC=%08x SP=%08x (%08x) GP=%08x)",
             path, cpu->pc, cpu->r[29], hdr.ispb, cpu->r[28]);

    return 0;
}
