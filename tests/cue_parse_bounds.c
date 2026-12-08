#define _DARWIN_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "psx/dev/cdrom/cue.h"

static void parse_case(const char* text, int success) {
    char path[] = "/tmp/armsx-cue-XXXXXX";
    int fd = mkstemp(path);
    assert(fd >= 0);
    FILE* file = fdopen(fd, "wb");
    assert(file && fwrite(text, 1, strlen(text), file) == strlen(text) && fclose(file) == 0);
    cue_t* cue = cue_create();
    cue_init(cue);
    assert((cue_parse(cue, path) == CUE_OK) == success);
    cue_destroy(cue);
    assert(unlink(path) == 0);
}

/* Writes `sectors` sectors of `fill` to dir/name. */
static void write_bin(const char* dir, const char* name, unsigned sectors, unsigned char fill) {
    char path[512];
    static unsigned char sector[2352];
    snprintf(path, sizeof(path), "%s/%s", dir, name);
    FILE* file = fopen(path, "wb");
    assert(file);
    memset(sector, fill, sizeof(sector));
    for (unsigned i = 0; i < sectors; i++)
        assert(fwrite(sector, 1, sizeof(sector), file) == sizeof(sector));
    assert(fclose(file) == 0);
}

static cue_t* load_sheet(const char* dir, const char* text) {
    char path[512];
    snprintf(path, sizeof(path), "%s/game.cue", dir);
    FILE* file = fopen(path, "wb");
    assert(file && fwrite(text, 1, strlen(text), file) == strlen(text) && fclose(file) == 0);
    cue_t* cue = cue_create();
    cue_init(cue);
    assert(cue_parse(cue, path) == CUE_OK);
    assert(cue_load(cue, LD_FILE) == CUE_OK);
    return cue;
}

static unsigned char read_byte(cue_t* cue, uint32_t lba, int* status) {
    unsigned char buf[2352];
    memset(buf, 0xee, sizeof(buf));
    *status = cue_read(cue, lba, buf);
    return buf[100];
}

/* Track geometry. Every INDEX is relative to its FILE; a FILE continues the disc where
   the previous one stopped; track ranges are [INDEX 01, end). */
static void layout_cases(void) {
    char dir[] = "/tmp/armsx-cue-layout-XXXXXX";
    char path[512];
    int status;
    assert(mkdtemp(dir));
    write_bin(dir, "t1.bin", 1000, 0x11);
    write_bin(dir, "t2.bin", 500, 0x22);
    write_bin(dir, "t3.bin", 400, 0x33);

    /* One file per track, each audio file carrying its own 2-second pregap (Redump). */
    cue_t* cue = load_sheet(dir,
        "FILE \"t1.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n"
        "FILE \"t2.bin\" BINARY\n TRACK 02 AUDIO\n INDEX 00 00:00:00\n INDEX 01 00:02:00\n"
        "FILE \"t3.bin\" BINARY\n TRACK 03 AUDIO\n INDEX 00 00:00:00\n INDEX 01 00:02:00\n");
    assert(cue_get_track_lba(cue, 1) == 150);
    assert(cue_get_track_lba(cue, 2) == 1300);  /* file at 1150, INDEX 01 150 in */
    assert(cue_get_track_lba(cue, 3) == 1800);  /* file at 1650, not 1800 */
    assert(cue_get_track_lba(cue, 0) == 2050);  /* lead-out: 150 + 1000 + 500 + 400 */
    assert(read_byte(cue, 1300, &status) == 0x22 && status == TS_AUDIO);
    assert(read_byte(cue, 1649, &status) == 0x22 && status == TS_AUDIO);  /* last of t2 */
    assert(read_byte(cue, 1700, &status) == 0x00 && status == TS_PREGAP); /* t3 pregap */
    assert(read_byte(cue, 1800, &status) == 0x33 && status == TS_AUDIO);
    assert(read_byte(cue, 2049, &status) == 0x33 && status == TS_AUDIO);  /* last sector */
    (void)read_byte(cue, 2050, &status);
    assert(status == TS_FAR);
    cue_destroy(cue);

    /* Several tracks in one file. */
    cue = load_sheet(dir,
        "FILE \"t1.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n"
        " TRACK 02 AUDIO\n INDEX 00 00:08:00\n INDEX 01 00:10:00\n");
    assert(cue_get_track_lba(cue, 1) == 150);
    assert(cue_get_track_lba(cue, 2) == 900);
    assert(cue_get_track_lba(cue, 0) == 1150);
    assert(read_byte(cue, 899, &status) == 0x11 && status == TS_DATA);   /* was lost */
    assert(read_byte(cue, 900, &status) == 0x11 && status == TS_AUDIO);
    assert(read_byte(cue, 1149, &status) == 0x11 && status == TS_AUDIO); /* was TS_FAR */
    (void)read_byte(cue, 1150, &status);
    assert(status == TS_FAR);
    cue_destroy(cue);

    /* A multi-track file followed by another file: the second file must not overlap. */
    cue = load_sheet(dir,
        "FILE \"t1.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n"
        " TRACK 02 AUDIO\n INDEX 01 00:10:00\n"
        "FILE \"t2.bin\" BINARY\n TRACK 03 AUDIO\n INDEX 01 00:00:00\n");
    assert(cue_get_track_lba(cue, 3) == 1150);
    assert(read_byte(cue, 1150, &status) == 0x22 && status == TS_AUDIO);
    assert(cue_get_track_lba(cue, 0) == 1650);
    cue_destroy(cue);

    const char* names[] = {"t1.bin", "t2.bin", "t3.bin", "game.cue"};
    for (int i = 0; i < 4; i++) {
        snprintf(path, sizeof(path), "%s/%s", dir, names[i]);
        assert(unlink(path) == 0);
    }
    assert(rmdir(dir) == 0);
}

int main(void) {
    parse_case("FILE \"game.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n", 1);
    parse_case("\xef\xbb\xbf" "file \"game.bin\" binary\n track 01 mode2/2352\n index 01 00:00:00\n", 1);
    parse_case("FILE \"unterminated", 0);
    parse_case("FILE \"unterminated\n TRACK 01 MODE2/2352\n", 0);
    parse_case("TRACK 01 MODE2/2352\n", 0);
    parse_case("INDEX 01 00:00:00\n", 0);
    parse_case("FILE \"game.bin\" BINARY\n", 0);
    parse_case("FILE \"game.bin\" BINARY\n TRACK 999999999999999999999 MODE2/2352\n", 0);
    /* A track with no INDEX 01 has no position. */
    parse_case("FILE \"game.bin\" BINARY\n TRACK 01 MODE2/2352\n", 0);
    parse_case("FILE \"game.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 00 00:00:00\n", 0);
    layout_cases();
    char long_keyword[1024];
    memset(long_keyword, 'A', sizeof(long_keyword) - 1);
    long_keyword[sizeof(long_keyword) - 1] = 0;
    parse_case(long_keyword, 0);
    puts("CUE quoted-file, field bounds, ordering, BOM, case and track-layout checks passed");
    return 0;
}
