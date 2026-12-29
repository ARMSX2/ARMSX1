// The drawn parts of Big Picture (its moving backgrounds and holiday scenes), as a list of shapes for Swift to draw.
#pragma once
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

// The layers, in the order of Android's Decor.
enum { BPDecorPanes, BPDecorOrbs, BPDecorGrid, BPDecorRibbons, BPDecorFlakes, BPDecorFireworks, BPDecorLanterns, BPDecorHearts,
       BPDecorClovers, BPDecorEggs, BPDecorBats, BPDecorLeaves, BPDecorLights, BPDecorLamps };

/// One frame of a moving layer. The result is a flat list of numbers, good until this thread's next call:
///   0, a, b, c, d, tx, ty                      the transform for the shapes after it
///   1, shape..., paint..., style...            one shape
///   2, y, textSize, shift                      "Happy New Year", centred across, `shift` steps along its colours
/// shape:  0, n, then n of (0 x y | 1 x y | 2 x1 y1 x y | 3 x1 y1 x2 y2 x y | 4) move, line, quad, cubic, close
///         1, x, y, w, h    2, x, y, w, h, radius    3, x, y, w, h     rectangle, rounded rectangle, oval
/// paint:  0, r, g, b, a    1, x0, y0, x1, y1, n, n * rgba    2, cx, cy, radius, n, n * rgba
/// style:  0 (filled)       width, round cap, dash, gap
const float *BPDecorFrame(int decor, float r, float g, float b, float sway, float loop, float width, float height, float dp, int *count);

/// A still picture of a look: sky, layer, glow and three cases. Colours are 0xAARRGGBB.
const float *BPLookPicture(int decor, uint32_t tint, uint32_t skyTop, uint32_t skyMid, uint32_t skyLow, uint32_t panelLight,
                           uint32_t panelDark, uint32_t panelEdge, uint32_t panelFill, uint32_t glow, int scanlines,
                           float width, float height, float dp, int *count);

/// The music for a look (BigPictureMusic.cpp): one seamless loop of 16-bit mono sound at 24 kHz. Free with BPFreeMusic.
int16_t *BPRenderMusic(const char *look, int *samples);
void BPFreeMusic(int16_t *music);

#ifdef __cplusplus
}
#endif
