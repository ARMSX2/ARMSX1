#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "../psx/dev/gpu.h"

int main(void) {
    static psx_gpu_t gpu;
    /* Captured SCPH-1001 boot: VRAM row 2, field lines 16 through 254. */
    gpu.display_mode = 0x27;
    gpu.disp_y = 2;
    gpu.disp_y1 = 16;
    gpu.disp_y2 = 255;
    assert(psx_gpu_display_height(&gpu) == 478);
    assert(gpu.disp_y + psx_gpu_display_height(&gpu) == 480);
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_height(&gpu) == 480);
    gpu.disp_y2 = 240;
    assert(psx_gpu_display_height(&gpu) == 448);
    gpu.disp_y2 = 272;
    assert(psx_gpu_display_height(&gpu) == 512);
    gpu.disp_y2 = 1023;
    assert(psx_gpu_display_height(&gpu) == 512);
    gpu.disp_y2 = 16;
    assert(psx_gpu_display_height(&gpu) == 0);
    gpu.disp_y2 = 0;
    assert(psx_gpu_display_height(&gpu) == 0);
    gpu.disp_y2 = 240;
    gpu.display_mode = 0x03;
    assert(psx_gpu_display_height(&gpu) == 224);
    gpu.display_mode = 0x07; /* High-resolution bit alone is not interlace. */
    assert(psx_gpu_display_height(&gpu) == 224);
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_height(&gpu) == 240);

    /* Vertical range opening above the first visible NTSC scanline (16): the rows that
       land in blanking are skipped, not shown as a bar across the top. */
    gpu.display_mode = 0x00;
    gpu.disp_y = 0;
    gpu.disp_y1 = 8;
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_hidden_lines(&gpu) == 8);
    assert(psx_gpu_display_y(&gpu) == 8);
    assert(psx_gpu_display_height(&gpu) == 240);
    gpu.disp_y2 = 248; /* picture shifted up: 8 rows lost off the top */
    assert(psx_gpu_display_y(&gpu) == 8);
    assert(psx_gpu_display_height(&gpu) == 232);
    gpu.disp_y1 = 16; /* the standard range is untouched */
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_hidden_lines(&gpu) == 0);
    assert(psx_gpu_display_y(&gpu) == 0);
    assert(psx_gpu_display_height(&gpu) == 240);
    gpu.disp_y1 = 24; /* a late start hides nothing */
    assert(psx_gpu_display_y(&gpu) == 0);
    gpu.display_mode = 0x24; /* 480i: two VRAM rows per hidden field line */
    gpu.disp_y1 = 8;
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_y(&gpu) == 16);
    assert(psx_gpu_display_height(&gpu) == 480);
    gpu.display_mode = 0x08; /* PAL: first visible scanline is 20 */
    gpu.disp_y1 = 16;
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_hidden_lines(&gpu) == 4);
    gpu.disp_y1 = 8; /* range entirely in blanking */
    gpu.disp_y2 = 12;
    gpu.display_mode = 0x00;
    assert(psx_gpu_display_height(&gpu) == 0);

    /* PAL progressive: 256-line ranges are shown whole, not clamped to the NTSC 240. */
    gpu.display_mode = 0x09; /* 320 wide, PAL */
    gpu.disp_y = 0;
    gpu.disp_y1 = 0x23;
    gpu.disp_y2 = 0x123;
    assert(psx_gpu_display_height(&gpu) == 256);
    gpu.disp_y2 = 0x23 + 400;
    assert(psx_gpu_display_height(&gpu) == 288);

    /* Horizontal range, GP1(06). Unset range: fall back to the mode width. */
    gpu.display_mode = 0x01; /* 320 wide, NTSC */
    gpu.disp_x = 100;
    gpu.disp_x1 = 0;
    gpu.disp_x2 = 0;
    assert(psx_gpu_display_width(&gpu) == 320);
    assert(psx_gpu_display_x(&gpu) == 100);
    /* The standard range in every mode. 368 fits 2560/7 columns, not 384. */
    gpu.disp_x1 = 0x260;
    gpu.disp_x2 = 0xc60;
    gpu.display_mode = 0x00; assert(psx_gpu_display_width(&gpu) == 256);
    gpu.display_mode = 0x01; assert(psx_gpu_display_width(&gpu) == 320);
    gpu.display_mode = 0x02; assert(psx_gpu_display_width(&gpu) == 512);
    gpu.display_mode = 0x03; assert(psx_gpu_display_width(&gpu) == 640);
    gpu.display_mode = 0x40; assert(psx_gpu_display_width(&gpu) == 364);
    gpu.display_mode = 0x01;
    assert(psx_gpu_display_hidden_columns(&gpu) == 0);
    /* Range opening 96 ticks (12 pixels) early and closing 96 late: the middle 320 columns. */
    gpu.disp_x1 = 0x260 - 96;
    gpu.disp_x2 = 0xc60 + 96;
    assert(psx_gpu_display_hidden_columns(&gpu) == 12);
    assert(psx_gpu_display_x(&gpu) == 112);
    assert(psx_gpu_display_width(&gpu) == 320);
    /* A narrowed range shows fewer columns instead of whatever sits to the right in VRAM. */
    gpu.disp_x1 = 0x260 + 128;
    gpu.disp_x2 = 0xc60 - 128;
    assert(psx_gpu_display_x(&gpu) == 100);
    assert(psx_gpu_display_width(&gpu) == 288);
    /* 24bpp: hidden columns are three bytes each. */
    gpu.display_mode = 0x11;
    gpu.disp_x1 = 0x260 - 96;
    gpu.disp_x2 = 0xc60;
    assert(psx_gpu_display_x_bytes(&gpu) == (100u * 2u) + (12u * 3u));

    /* Aspect correction: 1.0 for a full-screen picture, the picture's own share otherwise. */
    gpu.display_mode = 0x01;
    gpu.disp_x1 = 0x260;
    gpu.disp_x2 = 0xc60;
    gpu.disp_y1 = 16;
    gpu.disp_y2 = 256;
    assert(psx_gpu_display_aspect_correction(&gpu) == 1.0);
    gpu.disp_y2 = 255; /* within rounding of full screen */
    assert(psx_gpu_display_aspect_correction(&gpu) == 1.0);
    gpu.disp_y1 = 40;  /* 192-line letterboxed movie */
    gpu.disp_y2 = 232;
    assert(psx_gpu_display_height(&gpu) == 192);
    assert(psx_gpu_display_aspect_correction(&gpu) > 1.249 && psx_gpu_display_aspect_correction(&gpu) < 1.251);
    gpu.disp_y1 = 16;
    gpu.disp_y2 = 256;
    gpu.disp_x1 = 0x260 + 128; /* 10% narrower */
    gpu.disp_x2 = 0xc60 - 128;
    assert(psx_gpu_display_aspect_correction(&gpu) > 0.899 && psx_gpu_display_aspect_correction(&gpu) < 0.901);
    gpu.disp_x1 = 0;
    gpu.disp_x2 = 0;   /* unset */
    assert(psx_gpu_display_aspect_correction(&gpu) == 1.0);

    /* Row reads: start at the visible origin, wrap past the bottom of VRAM, never run off
       the end of a VRAM row. */
    {
        static uint16_t vram[1024 * 512];
        static uint16_t blank[1024 * 512];
        uint8_t row[16];
        gpu.vram = vram;
        gpu.empty = blank;
        gpu.gpustat = 0;
        gpu.display_mode = 0x01;
        gpu.disp_x1 = 0x260;
        gpu.disp_x2 = 0xc60;
        gpu.disp_y1 = 16;
        gpu.disp_y2 = 256;
        gpu.disp_x = 8;
        gpu.disp_y = 510;
        vram[8 + 510 * 1024] = 0x1111;
        vram[8 + 511 * 1024] = 0x2222;
        vram[8 + 0 * 1024] = 0x3333;   /* row 2 of the picture wraps to VRAM row 0 */
        vram[0] = 0x7777;              /* what the old "read from the VRAM origin" showed */
        psx_gpu_read_display_row(&gpu, 0, row, sizeof(row)); assert(row[0] == 0x11 && row[1] == 0x11);
        psx_gpu_read_display_row(&gpu, 1, row, sizeof(row)); assert(row[0] == 0x22);
        psx_gpu_read_display_row(&gpu, 2, row, sizeof(row)); assert(row[0] == 0x33);
        gpu.disp_x = 1020;             /* 4 pixels = 8 bytes left in the row */
        gpu.disp_y = 0;
        vram[1020] = 0x4444;
        vram[1024] = 0x5555;           /* next row: must not be read */
        memset(row, 0xee, sizeof(row));
        psx_gpu_read_display_row(&gpu, 0, row, sizeof(row));
        assert(row[0] == 0x44 && row[8] == 0x00 && row[15] == 0x00);
        gpu.gpustat = 0x800000;        /* display disabled: blank */
        psx_gpu_read_display_row(&gpu, 0, row, sizeof(row));
        assert(row[0] == 0x00);
    }
    puts("GPU display-height tests passed");
    return 0;
}
