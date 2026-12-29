// Big Picture's moving backgrounds and holiday scenes, the same drawing code as Android's BigPictureLooks.kt,
// BigPictureHolidayDecor.kt and BigPictureHolidayScenes.kt. It draws into a list of shapes (see BigPictureArt.h).
// Everything is drawn from `loop` (0..1, repeating) and fixed scatters, so nothing is remembered between frames, and
// anything that repeats within a loop does so a whole number of times so the loop has no jump.
#include "BigPictureArt.h"
#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <utility>
#include <vector>

namespace {

const float PIF = 3.14159265358979323846f;
const float TAU = 2 * PIF;
const float TWO_PI = TAU;

/// `x % Mod{y}`: the remainder of two floats, with the sign of x.
struct Mod { float by; };
inline float operator%(float x, Mod m) { return fmodf(x, m.by); }

struct Offset { float x, y; Offset(float x, float y) : x(x), y(y) {} };
struct Size {
    float width, height, minDimension;
    Size(float w, float h) : width(w), height(h), minDimension(std::min(w, h)) {}
};
struct Color {
    float r, g, b, alpha;
    explicit Color(uint32_t c) : r((c >> 16 & 255) / 255.f), g((c >> 8 & 255) / 255.f), b((c & 255) / 255.f), alpha((c >> 24) / 255.f) {}
    Color a(float value) const { Color c = *this; c.alpha = value; return c; }
};
const Color White(0xFFFFFFFFu), Black(0xFF000000u), Transparent(0x00000000u);
std::vector<Color> rgbs(std::initializer_list<uint32_t> list) {
    std::vector<Color> out;
    for (uint32_t c : list) out.push_back(Color(c));
    return out;
}
using pairs = std::vector<std::pair<float, float>>;

struct Path {
    std::vector<float> data;
    int count = 0;
    void add(std::initializer_list<float> v) { data.insert(data.end(), v); count++; }
    void moveTo(float x, float y) { add({0, x, y}); }
    void lineTo(float x, float y) { add({1, x, y}); }
    void quadraticTo(float x1, float y1, float x, float y) { add({2, x1, y1, x, y}); }
    void cubicTo(float x1, float y1, float x2, float y2, float x, float y) { add({3, x1, y1, x2, y2, x, y}); }
    void close() { add({4}); }
};

enum Cap { Butt, Round };
struct Stroke {
    float width; Cap cap; float dash, gap;
    explicit Stroke(float width, Cap cap = Butt, float dash = 0, float gap = 0) : width(width), cap(cap), dash(dash), gap(gap) {}
};
struct CornerRadius { float r; explicit CornerRadius(float r) : r(r) {} };

struct Brush {
    std::vector<float> data;
    Brush(Color c) : data{0, c.r, c.g, c.b, c.alpha} {}
    Brush(std::initializer_list<float> head, std::vector<Color> stops) : data(head) {
        data.push_back((float)stops.size());
        // A fully transparent stop takes its neighbour's colour: fading to it must not pass through grey.
        for (size_t i = 0; i < stops.size(); i++) {
            Color c = stops[i];
            if (c.alpha == 0 && stops.size() > 1) c = stops[i > 0 ? i - 1 : 1].a(0);
            data.insert(data.end(), {c.r, c.g, c.b, c.alpha});
        }
    }
};
Brush linearGradient(std::vector<Color> stops, Offset from, Offset to) { return Brush({1, from.x, from.y, to.x, to.y}, stops); }
Brush verticalGradient(std::vector<Color> stops, float from, float to) { return Brush({1, 0, from, 0, to}, stops); }
Brush radialGradient(std::vector<Color> stops, Offset centre, float radius) { return Brush({2, centre.x, centre.y, radius}, stops); }

/// A fixed scatter in 0..1, the same every frame, so nothing needs remembering.
float scatter(int i, int salt) {
    float x = (float)sin((double)(i * 12.9898f + salt * 78.233f)) * 43758.547f;
    return x - floorf(x);
}

struct Scene {
    std::vector<float> &out;
    Size size;
    float dp;
    float matrix[6] = {1, 0, 0, 1, 0, 0};

    Scene(std::vector<float> &out, float width, float height, float dp) : out(out), size(width, height), dp(dp) {}
    float px(float value) const { return value * dp; }

    void put(std::initializer_list<float> v) { out.insert(out.end(), v); }
    void put(const std::vector<float> &v) { out.insert(out.end(), v.begin(), v.end()); }
    void setMatrix(const float *m) { std::copy(m, m + 6, matrix); out.push_back(0); out.insert(out.end(), m, m + 6); }
    void text(float loop) { put({2, size.height * 0.215f, size.height * 0.062f, (float)(int)(loop * 7)}); }

    /// Turns everything drawn while it is in scope by some degrees about a point.
    struct Turn {
        Scene &scene;
        float before[6];
        Turn(Scene &scene, float degrees, Offset c) : scene(scene) {
            const float *m = scene.matrix;
            std::copy(m, m + 6, before);
            float s = sinf(degrees * PIF / 180), k = cosf(degrees * PIF / 180);
            float tx = c.x - k * c.x + s * c.y, ty = c.y - s * c.x - k * c.y;
            float turned[6] = {m[0] * k + m[2] * s, m[1] * k + m[3] * s, m[2] * k - m[0] * s, m[3] * k - m[1] * s,
                               m[0] * tx + m[2] * ty + m[4], m[1] * tx + m[3] * ty + m[5]};
            scene.setMatrix(turned);
        }
        ~Turn() { scene.setMatrix(before); }
        Turn(const Turn &) = delete;
    };

    void finish(const Brush &brush) { put(brush.data); out.push_back(0); }
    void finish(const Brush &brush, Stroke s) { put(brush.data); put({std::max(s.width, 0.001f), (float)s.cap, s.dash, s.gap}); }
    void drawPath(const Path &p, const Brush &b) { put({1, 0, (float)p.count}); put(p.data); finish(b); }
    void drawPath(const Path &p, const Brush &b, Stroke s) { put({1, 0, (float)p.count}); put(p.data); finish(b, s); }
    void drawRect(const Brush &b, Offset o, Size s) { put({1, 1, o.x, o.y, s.width, s.height}); finish(b); }
    void drawRect(const Brush &b, Offset o, Size s, Stroke k) { put({1, 1, o.x, o.y, s.width, s.height}); finish(b, k); }
    void drawRoundRect(const Brush &b, Offset o, Size s, CornerRadius r) { put({1, 2, o.x, o.y, s.width, s.height, r.r}); finish(b); }
    void drawOval(const Brush &b, Offset o, Size s) { put({1, 3, o.x, o.y, s.width, s.height}); finish(b); }
    void drawOval(const Brush &b, Offset o, Size s, Stroke k) { put({1, 3, o.x, o.y, s.width, s.height}); finish(b, k); }
    void drawCircle(const Brush &b, float r, Offset c) { drawOval(b, Offset(c.x - r, c.y - r), Size(r * 2, r * 2)); }
    void drawCircle(const Brush &b, float r, Offset c, Stroke k) { drawOval(b, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), k); }
    void drawLine(const Brush &b, Offset from, Offset to, float width, Cap cap = Butt) {
        Path p;
        p.moveTo(from.x, from.y); p.lineTo(to.x, to.y);
        drawPath(p, b, Stroke(width, cap));
    }
    /// Degrees clockwise from three o'clock; `wedge` joins the ends to the centre.
    Path arc(float start, float sweep, bool wedge, Offset o, Size s) {
        Path p;
        float cx = o.x + s.width / 2, cy = o.y + s.height / 2, rx = s.width / 2, ry = s.height / 2;
        int parts = std::max(1, (int)ceilf(fabsf(sweep) / 90));
        float a = start * PIF / 180, step = sweep * PIF / 180 / parts, k = 4.f / 3 * tanf(step / 4);
        if (wedge) { p.moveTo(cx, cy); p.lineTo(cx + cosf(a) * rx, cy + sinf(a) * ry); }
        else p.moveTo(cx + cosf(a) * rx, cy + sinf(a) * ry);
        for (int i = 0; i < parts; i++, a += step) {
            float b = a + step;
            p.cubicTo(cx + (cosf(a) - k * sinf(a)) * rx, cy + (sinf(a) + k * cosf(a)) * ry,
                      cx + (cosf(b) + k * sinf(b)) * rx, cy + (sinf(b) - k * cosf(b)) * ry, cx + cosf(b) * rx, cy + sinf(b) * ry);
        }
        if (wedge) p.close();
        return p;
    }
    void drawArc(const Brush &b, float start, float sweep, bool wedge, Offset o, Size s) { drawPath(arc(start, sweep, wedge, o, s), b); }
    void drawArc(const Brush &b, float start, float sweep, bool wedge, Offset o, Size s, Stroke k) { drawPath(arc(start, sweep, wedge, o, s), b, k); }

    void pane(float cx, float cy, float w, float h, float tilt, float alpha, Color tint) {
        auto pw = size.width * w;
        auto ph = size.height * h;
        auto left = size.width * cx - pw / 2.f;
        auto top = size.height * cy - ph / 2.f;
        Turn turn(*this, tilt, Offset(left + pw / 2.f, top + ph / 2.f));
        drawRoundRect(
            verticalGradient({tint.a(alpha * 1.6f), tint.a(alpha * 0.2f)}, top, top + ph),
            Offset(left, top), Size(pw, ph), CornerRadius(px(18))
        );
    }

    /** Large soft lights rising slowly and swaying, like out-of-focus city lights. */
    void orbs(float loop, Color tint) {
        auto count = 11;
        for (int i = 0; i < count; i++) {
            auto r = size.minDimension * (0.05f + 0.10f * scatter(i, 1));
            // Whole laps per loop, so the loop restarting is not a visible jump.
            auto speed = (float)(1 + (int)(scatter(i, 2) * 2));
            auto y = ((scatter(i, 3) - loop * speed) % Mod{1.f} + 1.f) % Mod{1.f};
            auto cy = -r + y * (size.height + r * 2);
            auto cx = size.width * scatter(i, 4) + sinf((loop * 2.f * PIF * speed) + i) * r * 0.6f;
            auto alpha = 0.06f + 0.12f * scatter(i, 5);
            drawCircle(
                radialGradient({tint.a(alpha), Transparent}, Offset(cx, cy), r),
                r, Offset(cx, cy)
            );
        }
    }

    /** A floor grid below the horizon, rolling toward the viewer, with a glowing horizon line. */
    void grid(float loop, Color tint) {
        auto horizon = size.height * 0.60f;
        auto depth = size.height - horizon;
        auto stroke = px(1.5f);
        // Horizontal rows: spacing grows toward the bottom; the loop slides each into the next one's place.
        auto rows = 12;
        for (int k = 0; k < rows; k++) {
            auto p = (k + loop) / rows;
            auto y = horizon + depth * powf(p, 2.2f);
            drawLine(tint.a(0.10f + 0.45f * p), Offset(0.f, y), Offset(size.width, y), stroke);
        }
        // Columns converge on a vanishing point at the middle of the horizon.
        auto vanish = Offset(size.width / 2.f, horizon);
        auto columns = 18;
        for (int k = -columns; k <= columns; k++) {
            auto bottomX = size.width / 2.f + k * size.width / columns * 1.4f;
            drawLine(
                verticalGradient({tint.a(0.02f), tint.a(0.40f)}, horizon, size.height),
                vanish, Offset(bottomX, size.height), stroke
            );
        }
        drawRect(
            verticalGradient({Transparent, tint.a(0.22f), Transparent},
                horizon - px(40), horizon + px(18)
            ),
            Offset(0.f, horizon - px(40)), Size(size.width, px(58))
        );
        drawLine(tint.a(0.7f), Offset(0.f, horizon), Offset(size.width, horizon), px(2));
    }

    /** Three broad, slow waves of light across the lower half. */
    void ribbons(float loop, Color tint) {
        auto twoPi = 2.f * PIF;
        for (int band = 0; band < 3; band++) {
            auto base = size.height * (0.50f + band * 0.13f);
            auto amp = size.height * (0.05f + band * 0.015f);
            auto thick = size.height * (0.07f - band * 0.012f);
            auto phase = loop * twoPi * ((((band % 2 == 0)) ? 1.f : -1.f)) + band * 1.7f;
            auto waves = 1.2f + band * 0.35f;
            Path top;
            auto steps = 48;
            for (int s = 0; s <= steps; s++) {
                auto x = size.width * s / steps;
                auto y = base + amp * sinf(x / size.width * twoPi * waves + phase);
                if (s == 0) top.moveTo(x, y); else top.lineTo(x, y);
            }
            for (int s = steps; s >= 0; s--) {
                auto x = size.width * s / steps;
                auto y = base + thick + amp * sinf(x / size.width * twoPi * waves + phase + 0.6f);
                top.lineTo(x, y);
            }
            top.close();
            drawPath(top, verticalGradient({tint.a(0.16f - band * 0.03f), tint.a(0.02f)},
                base - amp, base + thick + amp
            ));
        }
    }

    /** Snow: small flakes falling at different speeds, drifting side to side; [sun] adds a cold sun. */
    void flakes(float loop, Color tint, bool sun = true) {
        auto count = 60;
        for (int i = 0; i < count; i++) {
            auto near = scatter(i, 6);
            auto r = px(1.2f + 3.2f * near);
            auto speed = (float)std::min(1 + (int)(near * 3), 3); // whole laps, see orbs
            auto y = ((scatter(i, 7) + loop * speed) % Mod{1.f}) * (size.height + r * 2) - r;
            auto x = size.width * scatter(i, 8) + sinf(loop * 2.f * PIF * 3.f + i) * px(14) * near;
            drawCircle(tint.a(0.35f + 0.5f * near), r, Offset(x, y));
        }
        if (!sun) return;
        // A thin frosted ring of light near the top, like sun through cold air.
        drawCircle(
            radialGradient({White.a(0.35f), Transparent},
                Offset(size.width * 0.78f, size.height * 0.12f), size.minDimension * 0.35f),
            size.minDimension * 0.35f, Offset(size.width * 0.78f, size.height * 0.12f)
        );
        drawCircle(White.a(0.18f), size.minDimension * 0.11f,
            Offset(size.width * 0.78f, size.height * 0.12f), Stroke(px(1.5f)));
    }

    void glow(Color colour, Offset centre, float radius) {
        if (radius <= 0.f) return;
        drawCircle(radialGradient({colour, Transparent}, centre, radius), radius, centre);
    }

    /** A candle or lamp flame: a teardrop with a hot core, flickering in height. */
    void flame(Offset base, float height, float flicker) {
        auto h = height * flicker;
        auto w = height * 0.42f;
        glow(Color(0xFFFFB347u).a(0.35f), Offset(base.x, base.y - h * 0.5f), height * 1.6f);
        auto drop = [&](float scale, Color colour) {
            auto hh = h * scale;
            auto ww = w * scale;
            Path path;
                path.moveTo(base.x, base.y - hh);
                path.cubicTo(base.x + ww * 0.9f, base.y - hh * 0.45f, base.x + ww * 0.6f, base.y, base.x, base.y);
                path.cubicTo(base.x - ww * 0.6f, base.y, base.x - ww * 0.9f, base.y - hh * 0.45f, base.x, base.y - hh);
                path.close();
            drawPath(path, colour);
        };
        drop(1.f, Color(0xFFFF9A2Eu));
        drop(0.55f, Color(0xFFFFF2B0u));
    }

    Path heartPath(Offset c, float s) {
        Path p;
        p.moveTo(c.x, c.y + s * 0.8f);
        p.cubicTo(c.x - s * 1.2f, c.y, c.x - s * 0.6f, c.y - s * 0.95f, c.x, c.y - s * 0.35f);
        p.cubicTo(c.x + s * 0.6f, c.y - s * 0.95f, c.x + s * 1.2f, c.y, c.x, c.y + s * 0.8f);
        p.close();
        return p;
    }

    /** New Year: fireworks rising and bursting, one after another, in party colours. */
    void fireworks(float loop, Color tint) {
        skylineScene(loop);
        std::vector<Color> colours = {tint, Color(0xFFFF6FA8u), Color(0xFF6FE3FFu), Color(0xFFB8FF7Au), White, Color(0xFFFF9F45u)};
        for (int i = 0; i < 6; i++) {
            auto p = (loop + i / 6.f + scatter(i, 11) * 0.08f) % Mod{1.f};
            auto ox = size.width * (0.1f + 0.8f * scatter(i, 12));
            auto oy = size.height * (0.12f + 0.32f * scatter(i, 13));
            auto colour = colours[i % colours.size()];
            if (p < 0.22f) {
                // The rocket climbing, easing off as it nears the top.
                auto q = p / 0.22f;
                auto y = size.height + (oy - size.height) * (1 - (1 - q) * (1 - q));
                drawLine(colour.a(0.25f), Offset(ox, y), Offset(ox, y + px(26)), px(2));
                drawCircle(colour.a(0.85f), px(2.5f), Offset(ox, y));
            } else {
                auto q = (p - 0.22f) / 0.78f;
                auto radius = size.minDimension * (0.10f + 0.10f * scatter(i, 14)) * (1 - powf(1 - q, 3));
                auto fade = powf(1 - q, 1.5f);
                auto drop = q * q * px(30);
                glow(colour.a(0.18f * fade), Offset(ox, oy), radius * 1.4f + 1.f);
                auto sparks = 28;
                for (int k = 0; k < sparks; k++) {
                    auto a = TWO_PI * k / sparks;
                    drawCircle(
                        colour.a(0.85f * fade), px(2.6f * (1 - q * 0.5f)),
                        Offset(ox + cosf(a) * radius, oy + sinf(a) * radius + drop)
                    );
                }
            }
        }
    }

    /** Lunar New Year: red lanterns swaying from the top, small sky lanterns drifting up. */
    void lanterns(float loop, Color tint) {
        pagodaScene(loop);
        auto gold = Color(0xFFFFC94Du);
        for (int i = 0; i < 8; i++) {
            auto y = 1.f - (scatter(i, 23) + loop) % Mod{1.f};
            auto cx = size.width * scatter(i, 24) + sinf(loop * TWO_PI * 3 + i) * px(10);
            auto cy = size.height * (0.3f + 0.7f * y);
            auto r = px(3.f + 4.f * scatter(i, 25));
            glow(gold.a(0.5f), Offset(cx, cy), r * 3);
            drawRoundRect(Color(0xFFFFB347u).a(0.8f), Offset(cx - r * 0.7f, cy - r), Size(r * 1.4f, r * 2.f),
                CornerRadius(r * 0.5f));
        }
        auto count = 7;
        for (int i = 0; i < count; i++) {
            auto x = size.width * (i + 0.5f) / count;
            auto string = size.height * (0.05f + 0.09f * scatter(i, 21));
            auto w = size.minDimension * (0.07f + 0.025f * scatter(i, 22));
            auto h = w * 1.25f;
            auto swing = sinf(loop * TWO_PI * 5 + i * 1.3f) * 5.f;
            { Turn turn(*this, swing, Offset(x, 0.f));
                drawLine(gold.a(0.6f), Offset(x, 0.f), Offset(x, string), px(1.5f));
                glow(tint.a(0.35f), Offset(x, string + h / 2), h * 1.3f);
                drawRect(gold, Offset(x - w * 0.3f, string), Size(w * 0.6f, h * 0.1f));
                drawOval(tint, Offset(x - w / 2, string + h * 0.08f), Size(w, h * 0.84f));
                for (int rib = 1; rib <= 2; rib++) {
                    auto rw = w * 0.32f * rib;
                    drawOval(Black.a(0.18f), Offset(x - rw / 2, string + h * 0.08f), Size(rw, h * 0.84f),
                        Stroke(px(1)));
                }
                drawRect(gold, Offset(x - w * 0.3f, string + h * 0.9f), Size(w * 0.6f, h * 0.1f));
                drawLine(gold.a(0.8f), Offset(x, string + h), Offset(x, string + h * 1.35f), px(2));
            }
        }
    }

    /** Valentine's: hearts rising and swaying. */
    void hearts(float loop, Color tint) {
        heartScene();
        for (int i = 0; i < 16; i++) {
            auto s = size.minDimension * (0.025f + 0.045f * scatter(i, 31));
            auto speed = (float)(1 + (int)(scatter(i, 32) * 2));
            auto y = ((scatter(i, 33) - loop * speed) % Mod{1.f} + 1.f) % Mod{1.f};
            auto cy = -s * 2 + y * (size.height + s * 4);
            auto cx = size.width * scatter(i, 34) + sinf(loop * TWO_PI * speed * 2 + i) * s * 0.8f;
            auto tilt = sinf(loop * TWO_PI * speed + i) * 12.f;
            { Turn turn(*this, tilt, Offset(cx, cy));
                drawPath(heartPath(Offset(cx, cy), s), tint.a(0.10f + 0.22f * scatter(i, 35)));
            }
        }
    }

    /** St Patrick's: shamrocks tumbling down; each leaf is a little heart pointing in. */
    void clovers(float loop, Color tint) {
        rainbowScene();
        for (int i = 0; i < 18; i++) {
            auto s = size.minDimension * (0.018f + 0.03f * scatter(i, 41));
            auto speed = (float)(1 + (int)(scatter(i, 42) * 2));
            auto y = (scatter(i, 43) + loop * speed) % Mod{1.f};
            auto cy = -s * 3 + y * (size.height + s * 6);
            auto cx = size.width * scatter(i, 44) + sinf(loop * TWO_PI * speed * 2 + i) * s * 2;
            auto spin = loop * 360.f * speed * ((((i % 2 == 0)) ? 1 : -1)) + scatter(i, 45) * 360.f;
            auto colour = tint.a(0.18f + 0.25f * scatter(i, 46));
            auto c = Offset(cx, cy);
            { Turn turn(*this, spin, c);
                drawLine(colour, c, Offset(cx + s * 0.25f, cy + s * 1.4f), s * 0.16f);
                for (int k = 0; k < 3; k++) {
                    // A heart above the centre points its tip down at it, lobes outward.
                    { Turn turn(*this, k * 120.f, c); drawPath(heartPath(Offset(cx, cy - s * 0.55f), s * 0.5f), colour); }
                }
            }
        }
    }

    /** Easter: pastel painted eggs floating up and rocking. */
    void eggs(float loop, Color) {
        meadowScene(loop);
        auto pastel = rgbs({0xFFFFB3C7u, 0xFFB3E5FFu, 0xFFC9F2B0u, 0xFFFFE9A8u, 0xFFD9C2FFu, 0xFFFFC9A8u});
        for (int i = 0; i < 11; i++) {
            auto w = size.minDimension * (0.05f + 0.04f * scatter(i, 51));
            auto h = w * 1.3f;
            auto y = ((scatter(i, 52) - loop) % Mod{1.f} + 1.f) % Mod{1.f};
            auto cy = -h + y * (size.height + h * 2);
            auto cx = size.width * scatter(i, 53) + sinf(loop * TWO_PI * 2 + i) * w * 0.5f;
            auto tilt = sinf(loop * TWO_PI * 3 + i) * 14.f;
            auto base = pastel[i % pastel.size()];
            auto stripe = pastel[(i + 3) % pastel.size()];
            { Turn turn(*this, tilt, Offset(cx, cy));
                drawOval(base.a(0.6f), Offset(cx - w / 2, cy - h / 2), Size(w, h));
                Path zig;
                auto steps = 8;
                for (int k = 0; k <= steps; k++) {
                    auto x = cx - w * 0.47f + w * 0.94f * k / steps;
                    auto yy = cy + ((((k % 2 == 0)) ? -1 : 1)) * h * 0.06f;
                    if (k == 0) zig.moveTo(x, yy); else zig.lineTo(x, yy);
                }
                drawPath(zig, stripe, Stroke(px(2)));
                drawCircle(White.a(0.75f), w * 0.06f, Offset(cx - w * 0.18f, cy - h * 0.22f));
                drawCircle(White.a(0.75f), w * 0.06f, Offset(cx + w * 0.16f, cy + h * 0.25f));
                drawOval(White.a(0.35f), Offset(cx - w * 0.3f, cy - h * 0.4f), Size(w * 0.22f, h * 0.3f));
            }
        }
    }

    /** Halloween: a big moon, and bats flapping across it. */
    void bats(float loop, Color tint) {
        hauntedScene(loop);
        auto moon = Offset(size.width * 0.8f, size.height * 0.2f);
        auto moonR = size.minDimension * 0.13f;
        glow(tint.a(0.35f), moon, moonR * 2.6f);
        drawCircle(tint.a(0.9f), moonR, moon);
        drawCircle(Black.a(0.06f), moonR * 0.22f, Offset(moon.x - moonR * 0.3f, moon.y - moonR * 0.2f));
        drawCircle(Black.a(0.05f), moonR * 0.14f, Offset(moon.x + moonR * 0.35f, moon.y + moonR * 0.3f));
        // The witch flies in front of the moon.
        witch(loop);
        auto bat = Color(0xFF0A0510u);
        for (int i = 0; i < 8; i++) {
            auto s = size.minDimension * (0.018f + 0.022f * scatter(i, 61));
            auto speed = (float)(1 + (int)(scatter(i, 62) * 2));
            auto x = (scatter(i, 63) + loop * speed) % Mod{1.f} * (size.width + s * 8) - s * 4;
            auto y = size.height * (0.08f + 0.5f * scatter(i, 64)) + sinf(loop * TWO_PI * speed * 3 + i) * s * 2;
            auto flap = sinf(loop * TWO_PI * 56.f + i * 1.7f);
            Path wings;
            for (int side : {-1, 1}) {
                wings.moveTo(x, y);
                wings.lineTo(x + side * s * 0.9f, y - s * 0.5f - s * 0.5f * flap);
                wings.lineTo(x + side * s * 2.0f, y - s * 0.1f - s * 0.9f * flap);
                wings.lineTo(x + side * s * 1.5f, y + s * 0.15f - s * 0.4f * flap);
                wings.lineTo(x + side * s * 1.0f, y + s * 0.05f - s * 0.2f * flap);
                wings.lineTo(x + side * s * 0.5f, y + s * 0.3f);
                wings.close();
            }
            drawPath(wings, bat.a(0.85f));
            drawOval(bat, Offset(x - s * 0.28f, y - s * 0.3f), Size(s * 0.56f, s * 0.8f));
            Path ears;
                ears.moveTo(x - s * 0.22f, y - s * 0.2f); ears.lineTo(x - s * 0.15f, y - s * 0.55f); ears.lineTo(x - s * 0.05f, y - s * 0.25f);
                ears.moveTo(x + s * 0.22f, y - s * 0.2f); ears.lineTo(x + s * 0.15f, y - s * 0.55f); ears.lineTo(x + s * 0.05f, y - s * 0.25f);
            drawPath(ears, bat);
        }
    }

    /** Harvest: autumn leaves spinning down. */
    void leaves(float loop, Color tint) {
        farmScene();
        std::vector<Color> colours = {tint, Color(0xFFC23B22u), Color(0xFFE8B23Au), Color(0xFF8A4B1Eu), Color(0xFFD9661Fu)};
        for (int i = 0; i < 22; i++) {
            auto s = size.minDimension * (0.015f + 0.025f * scatter(i, 71));
            auto speed = (float)std::min(1 + (int)(scatter(i, 72) * 3), 3);
            auto y = (scatter(i, 73) + loop * speed) % Mod{1.f};
            auto cy = -s * 2 + y * (size.height + s * 4);
            auto cx = size.width * scatter(i, 74) + sinf(loop * TWO_PI * speed * 2 + i) * s * 3;
            auto spin = loop * 360.f * speed * ((((i % 2 == 0)) ? 1 : -1)) + scatter(i, 75) * 360.f;
            auto colour = colours[i % colours.size()].a(0.5f + 0.35f * scatter(i, 76));
            { Turn turn(*this, spin, Offset(cx, cy));
                Path leaf;
                    leaf.moveTo(cx, cy - s);
                    leaf.cubicTo(cx + s * 0.7f, cy - s * 0.5f, cx + s * 0.7f, cy + s * 0.5f, cx, cy + s);
                    leaf.cubicTo(cx - s * 0.7f, cy + s * 0.5f, cx - s * 0.7f, cy - s * 0.5f, cx, cy - s);
                    leaf.close();
                drawPath(leaf, colour);
                drawLine(Black.a(0.2f), Offset(cx, cy - s * 0.85f), Offset(cx, cy + s * 1.3f), px(1));
            }
        }
    }

    /** Christmas: snow falling, under swags of coloured lights that twinkle. */
    void lights(float loop, Color tint) {
        villageScene(loop);
        flakes(loop, tint, false);
        auto colours = rgbs({0xFFFF3B3Bu, 0xFF3BD16Fu, 0xFFFFD23Bu, 0xFF3BA8FFu, 0xFFFF7AE0u});
        auto swags = 3;
        auto bulbs = 7;
        auto sag = size.height * 0.06f;
        for (int sw = 0; sw < swags; sw++) {
            auto x0 = size.width * sw / swags;
            auto x1 = size.width * (sw + 1) / swags;
            Path wire;
                wire.moveTo(x0, 0.f);
                wire.cubicTo(x0 + (x1 - x0) / 3.f, sag * 1.33f, x0 + (x1 - x0) * 2.f / 3.f, sag * 1.33f, x1, 0.f);
            drawPath(wire, Color(0xFF14261Au).a(0.85f), Stroke(px(2)));
            for (int b = 1; b < bulbs; b++) {
                auto u = b / (float)bulbs;
                auto bx = x0 + (x1 - x0) * u;
                auto by = 4.f * sag * u * (1 - u);
                auto n = sw * bulbs + b;
                auto colour = colours[n % colours.size()];
                auto twinkle = 0.55f + 0.45f * sinf(loop * TWO_PI * 12 + n * 2.1f);
                auto r = px(5);
                glow(colour.a(0.45f * twinkle), Offset(bx, by + r), r * 4);
                drawRect(Color(0xFF2A3A2Au), Offset(bx - r * 0.35f, by), Size(r * 0.7f, r * 0.6f));
                drawOval(colour.a(0.6f + 0.4f * twinkle), Offset(bx - r * 0.7f, by + r * 0.5f), Size(r * 1.4f, r * 2.f));
            }
        }
    }

    /** Diwali: a row of glowing oil lamps along the bottom, sparks drifting up. */
    void lamps(float loop, Color tint) {
        palaceScene(loop);
        for (int i = 0; i < 40; i++) {
            auto near = scatter(i, 91);
            auto speed = (float)(1 + (int)(near * 2));
            auto y = 1.f - (scatter(i, 92) + loop * speed) % Mod{1.f};
            auto x = size.width * scatter(i, 93) + sinf(loop * TWO_PI * 4 + i) * px(8);
            drawCircle(tint.a(0.25f + 0.5f * near), px(1.f + 2.f * near), Offset(x, y * size.height));
        }
        auto count = 9;
        auto w = size.minDimension * 0.07f;
        for (int k = 0; k < count; k++) {
            auto x = size.width * (k + 0.5f) / count;
            auto rim = size.height * 0.97f - w * 0.35f;
            glow(tint.a(0.3f), Offset(x, rim - w * 0.3f), w * 2.2f);
            drawArc(Color(0xFFB5541Eu), 0.f, 180.f, true, Offset(x - w / 2, rim - w * 0.3f), Size(w, w * 0.6f));
            drawLine(Color(0xFFFFB066u), Offset(x - w / 2, rim), Offset(x + w / 2, rim), px(2));
            flame(Offset(x + w * 0.28f, rim), w * 0.55f, 0.85f + 0.15f * sinf(loop * TWO_PI * 80 + k * 2.3f));
        }
    }

    /** The height of a rolling hill at [xFrac] across the screen, in pixels from the top. */
    float hillY(float xFrac, float top, float amp, float waves, float phase) {
        return size.height * top - amp * size.height * sinf(xFrac * TAU * waves + phase);
    }

    /** A rolling hill filled to the bottom of the screen. */
    void hill(float top, float amp, float waves, float phase, Color colour) {
        Path path;
            path.moveTo(0.f, size.height);
            auto steps = 48;
            for (int s = 0; s <= steps; s++) {
                auto f = s / (float)steps;
                path.lineTo(size.width * f, hillY(f, top, amp, waves, phase));
            }
            path.lineTo(size.width, size.height);
            path.close();
        drawPath(path, colour);
    }

    void triangle(Offset a, Offset b, Offset c, Color colour) {
        Path p;
        p.moveTo(a.x, a.y); p.lineTo(b.x, b.y); p.lineTo(c.x, c.y); p.close();
        drawPath(p, colour);
    }

    /** A grid of windows, some lit; a few lit ones blink on and off slowly. */
    void windows(float left, float top, float w, float h, int cols, int rows, Color lit, int seed, float loop) {
        if (cols <= 0 || rows <= 0) return;
        auto cw = w / cols;
        auto ch = h / rows;
        for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) {
            auto s = scatter(seed * 37 + r * 11 + c, 101);
            auto on = s > 0.4f;
            if (s > 0.93f) on = sinf(loop * TAU * 3 + seed + r + c) > 0.f;
            if (on) drawRect(lit.a(0.55f + 0.4f * s), Offset(left + c * cw + cw * 0.25f, top + r * ch + ch * 0.25f),
                Size(cw * 0.5f, ch * 0.5f));
        }
    }

    void pine(float x, float baseY, float h, Color colour, bool snow) {
        drawRect(Color(0xFF2A1A10u), Offset(x - h * 0.04f, baseY - h * 0.14f), Size(h * 0.08f, h * 0.14f));
        for (int k = 0; k < 3; k++) {
            auto bottom = baseY - h * 0.1f - k * h * 0.25f;
            auto top = bottom - h * 0.42f;
            auto half = h * (0.34f - k * 0.08f);
            triangle(Offset(x - half, bottom), Offset(x, top), Offset(x + half, bottom), colour);
            if (snow) {
                triangle(Offset(x - half * 0.38f, top + h * 0.16f), Offset(x, top), Offset(x + half * 0.38f, top + h * 0.16f),
                    White.a(0.85f));
            }
        }
    }

    void cottage(float x, float baseY, float w, Color wall, Color roof, Color lit, bool snow) {
        auto h = w * 0.6f;
        drawRect(roof, Offset(x + w * 0.18f, baseY - h - w * 0.42f), Size(w * 0.12f, w * 0.3f)); // chimney
        drawRect(wall, Offset(x - w / 2, baseY - h), Size(w, h));
        triangle(Offset(x - w * 0.62f, baseY - h), Offset(x, baseY - h - w * 0.45f), Offset(x + w * 0.62f, baseY - h), roof);
        if (snow) {
            Path snowCap;
                snowCap.moveTo(x - w * 0.62f, baseY - h); snowCap.lineTo(x, baseY - h - w * 0.45f); snowCap.lineTo(x + w * 0.62f, baseY - h);
                snowCap.lineTo(x + w * 0.5f, baseY - h - w * 0.05f); snowCap.lineTo(x, baseY - h - w * 0.36f); snowCap.lineTo(x - w * 0.5f, baseY - h - w * 0.05f);
                snowCap.close();
            drawPath(snowCap, White.a(0.9f));
        }
        auto win = w * 0.16f;
        for (int side : {-1, 1}) {
            auto cx = x + side * w * 0.27f;
            drawCircle(radialGradient({lit.a(0.45f), Transparent}, Offset(cx, baseY - h * 0.55f), win * 2.2f),
                win * 2.2f, Offset(cx, baseY - h * 0.55f));
            drawRect(lit, Offset(cx - win / 2, baseY - h * 0.55f - win / 2), Size(win, win));
        }
        drawRect(roof, Offset(x - w * 0.08f, baseY - h * 0.5f), Size(w * 0.16f, h * 0.5f)); // door
    }

    /** A curving branch and its forks, for the dead tree. */
    void branch(Offset start, float angle, float length, float width, int depth, Color colour) {
        auto end = Offset(start.x + cosf(angle) * length, start.y + sinf(angle) * length);
        drawLine(colour, start, end, width, Round);
        if (depth > 0) {
            branch(end, angle - 0.5f, length * 0.68f, width * 0.62f, depth - 1, colour);
            branch(end, angle + 0.38f, length * 0.6f, width * 0.62f, depth - 1, colour);
        }
    }

    /** A pumpkin; carved ones have a glowing face that flickers like a candle inside. */
    void pumpkin(Offset c, float r, bool carved, float flicker) {
        if (carved) {
            drawCircle(radialGradient({Color(0xFFFFB02Eu).a(0.35f * flicker), Transparent}, c, r * 2.4f),
                r * 2.4f, c);
        }
        drawRect(Color(0xFF4A5A1Eu), Offset(c.x - r * 0.08f, c.y - r * 1.05f), Size(r * 0.16f, r * 0.3f));
        for (int k = -1; k <= 1; k++) {
            drawOval((((k == 0)) ? Color(0xFFE8771Eu) : Color(0xFFC9601Au)),
                Offset(c.x - r * 0.62f + k * r * 0.42f, c.y - r * 0.82f), Size(r * 1.24f, r * 1.64f));
        }
        if (carved) {
            auto face = Color(0xFFFFE07Au).a(0.7f + 0.3f * flicker);
            for (int side : {-1, 1}) {
                triangle(Offset(c.x + side * r * 0.42f, c.y - r * 0.1f), Offset(c.x + side * r * 0.25f, c.y - r * 0.42f),
                    Offset(c.x + side * r * 0.08f, c.y - r * 0.1f), face);
            }
            Path mouth;
                mouth.moveTo(c.x - r * 0.5f, c.y + r * 0.18f);
                mouth.lineTo(c.x - r * 0.3f, c.y + r * 0.32f); mouth.lineTo(c.x - r * 0.15f, c.y + r * 0.2f);
                mouth.lineTo(c.x, c.y + r * 0.34f); mouth.lineTo(c.x + r * 0.15f, c.y + r * 0.2f);
                mouth.lineTo(c.x + r * 0.3f, c.y + r * 0.32f); mouth.lineTo(c.x + r * 0.5f, c.y + r * 0.18f);
                mouth.lineTo(c.x + r * 0.3f, c.y + r * 0.55f); mouth.lineTo(c.x - r * 0.3f, c.y + r * 0.55f);
                mouth.close();
            drawPath(mouth, face);
        }
    }

    void flower(Offset c, float r, Color petal, Color centre) {
        for (int k = 0; k < 5; k++) {
            auto a = k * TAU / 5;
            drawCircle(petal, r * 0.55f, Offset(c.x + cosf(a) * r * 0.6f, c.y + sinf(a) * r * 0.6f));
        }
        drawCircle(centre, r * 0.4f, c);
    }

    /** An onion dome sitting on [base], [w] wide. */
    void dome(Offset base, float w, Color colour) {
        auto h = w * 1.25f;
        Path path;
            path.moveTo(base.x - w / 2, base.y);
            path.cubicTo(base.x - w * 0.75f, base.y - h * 0.45f, base.x - w * 0.15f, base.y - h * 0.62f, base.x, base.y - h);
            path.cubicTo(base.x + w * 0.15f, base.y - h * 0.62f, base.x + w * 0.75f, base.y - h * 0.45f, base.x + w / 2, base.y);
            path.close();
        drawPath(path, colour);
        drawLine(colour, Offset(base.x, base.y - h), Offset(base.x, base.y - h * 1.18f), w * 0.05f);
    }

    // --- The scenes ---

    /** New Year: a city skyline with lit windows under the fireworks. */
    void skylineScene(float loop) {
        auto building = Color(0xFF070A1Cu);
        auto lit = Color(0xFFFFD98Au);
        streamers();
        happyNewYear(loop);
        searchlights(loop);
        ferrisWheel(Offset(size.width * 0.86f, size.height * 0.62f), size.height * 0.2f, loop);
        auto x = -size.width * 0.02f;
        auto i = 0;
        while (x < size.width) {
            auto w = size.width * (0.05f + 0.06f * scatter(i, 111));
            auto h = size.height * (0.12f + 0.22f * scatter(i, 112));
            auto top = size.height - h;
            // Leave the middle for the clock tower, and the right for the big wheel's base.
            if (x + w > size.width * 0.44f && x < size.width * 0.56f) { x += w + size.width * 0.004f; i++; continue; }
            drawRect(building, Offset(x, top), Size(w, h));
            if (scatter(i, 113) > 0.7f) drawLine(building, Offset(x + w / 2, top), Offset(x + w / 2, top - h * 0.18f), px(2));
            windows(x + w * 0.08f, top + h * 0.06f, w * 0.84f, h * 0.9f, std::max((int)(w / px(9)), 2),
                std::max((int)(h / px(11)), 2), lit, i, loop);
            x += w + size.width * 0.004f;
            i++;
        }
        clockTower(Offset(size.width * 0.5f, size.height), size.height * 0.46f, lit);
        confetti(loop);
        champagne(Offset(size.width * 0.07f, size.height * 0.98f), size.height * 0.14f, loop);
    }

    /** "Happy New Year" in big bold letters, each a different bright colour, shimmering along the word. */
    void happyNewYear(float loop) { text(loop); }

    /** Searchlight beams sweeping up into the sky from behind the city. */
    void searchlights(float loop) {
        for (int k = 0; k < 4; k++) {
            auto base = Offset(size.width * (0.15f + 0.23f * k), size.height * 0.95f);
            auto a = -PIF / 2 + sinf(loop * TAU + k * 1.6f) * 0.45f;
            auto len = size.height * 1.1f;
            auto spread = 0.06f;
            auto tip1 = Offset(base.x + cosf(a - spread) * len, base.y + sinf(a - spread) * len);
            auto tip2 = Offset(base.x + cosf(a + spread) * len, base.y + sinf(a + spread) * len);
            Path beam; beam.moveTo(base.x, base.y); beam.lineTo(tip1.x, tip1.y); beam.lineTo(tip2.x, tip2.y); beam.close();
            drawPath(beam, linearGradient({Color(0xFFFFF3C4u).a(0.18f), Transparent}, base,
                Offset(base.x + cosf(a) * len, base.y + sinf(a) * len)));
        }
    }

    /** A lit-up big wheel, slowly turning (one spoke-step a loop, so the loop has no jump). */
    void ferrisWheel(Offset c, float r, float loop) {
        auto frame = Color(0xFF0B1030u);
        auto spokes = 12;
        auto turn = loop * TAU / spokes;
        drawLine(frame, c, Offset(c.x - r * 0.55f, size.height), r * 0.06f);
        drawLine(frame, c, Offset(c.x + r * 0.55f, size.height), r * 0.06f);
        drawCircle(frame, r, c, Stroke(r * 0.05f));
        auto colours = rgbs({0xFFFF4081u, 0xFFFFEB3Bu, 0xFF40C4FFu, 0xFF69F0AEu});
        for (int k = 0; k < spokes; k++) {
            auto a = turn + k * TAU / spokes;
            auto end = Offset(c.x + cosf(a) * r, c.y + sinf(a) * r);
            drawLine(frame, c, end, r * 0.02f);
            // A lit car hanging at each spoke, and bulbs round the rim.
            drawCircle(colours[k % colours.size()].a(0.9f), r * 0.07f, Offset(end.x, end.y + r * 0.08f));
            auto bulb = Offset(c.x + cosf(a + TAU / spokes / 2) * r, c.y + sinf(a + TAU / spokes / 2) * r);
            drawCircle(Color(0xFFFFF3C4u), r * 0.025f, bulb);
        }
        drawCircle(Color(0xFFFFD54Fu), r * 0.08f, c);
    }

    /** A clock tower, its lit face a minute to midnight. */
    void clockTower(Offset base, float h, Color lit) {
        auto stone = Color(0xFF0A0E24u);
        auto w = h * 0.2f;
        drawRect(stone, Offset(base.x - w / 2.f, base.y - h), Size(w, h));
        triangle(Offset(base.x - w * 0.6f, base.y - h), Offset(base.x, base.y - h - w * 1.4f), Offset(base.x + w * 0.6f, base.y - h), stone);
        windows(base.x - w * 0.35f, base.y - h * 0.55f, w * 0.7f, h * 0.5f, 2, 5, lit, 77, 0.f);
        auto face = Offset(base.x, base.y - h * 0.82f);
        auto fr = w * 0.38f;
        drawCircle(radialGradient({lit.a(0.5f), Transparent}, face, fr * 2.4f), fr * 2.4f, face);
        drawCircle(Color(0xFFFFF4D6u), fr, face);
        for (int k = 0; k < 12; k++) {
            auto a = k * TAU / 12;
            drawLine(Color(0xFF3A2A10u), Offset(face.x + cosf(a) * fr * 0.8f, face.y + sinf(a) * fr * 0.8f),
                Offset(face.x + cosf(a) * fr * 0.92f, face.y + sinf(a) * fr * 0.92f), fr * 0.05f);
        }
        // Hour hand at twelve, minute hand a minute before it.
        drawLine(Color(0xFF1A1206u), face, Offset(face.x, face.y - fr * 0.5f), fr * 0.09f, Round);
        auto m = -PIF / 2 - TAU / 60;
        drawLine(Color(0xFF1A1206u), face, Offset(face.x + cosf(m) * fr * 0.78f, face.y + sinf(m) * fr * 0.78f), fr * 0.06f, Round);
    }

    /** Party streamers swagged across the top of the screen. */
    void streamers() {
        auto colours = rgbs({0xFFFF4081u, 0xFFFFEB3Bu, 0xFF40C4FFu, 0xFF69F0AEu, 0xFFFFAB40u});
        auto swags = 4;
        for (int k = 0; k < swags; k++) {
            auto x0 = size.width * k / swags;
            auto x1 = size.width * (k + 1) / swags;
            auto sag = size.height * (0.07f + 0.02f * (k % 2));
            Path path;
                path.moveTo(x0, 0.f);
                path.quadraticTo((x0 + x1) / 2.f, sag * 2.f, x1, 0.f);
            drawPath(path, colours[k % colours.size()], Stroke(px(4), Round));
            drawPath(path, colours[(k + 2) % colours.size()].a(0.7f), Stroke(px(1.5f), Butt, px(3.6f), px(5)));
        }
    }

    /** Confetti tumbling down over everything. */
    void confetti(float loop) {
        auto colours = rgbs({0xFFFF5252u, 0xFFFFEB3Bu, 0xFF40C4FFu, 0xFF69F0AEu, 0xFFFF4081u, 0xFFFFAB40u, 0xFFE040FBu});
        for (int i = 0; i < 70; i++) {
            auto y = ((scatter(i, 241) + loop) % Mod{1.f}) * (size.height + 20.f) - 10.f;
            auto x = size.width * scatter(i, 242) + sinf(loop * TAU * 2 + i) * px(10);
            auto w = px(3.f + 4.f * scatter(i, 243));
            auto c = Offset(x, y);
            { Turn turn(*this, loop * 360.f * (1 + i % 3) + i * 37.f, c);
                drawRect(colours[i % colours.size()].a(0.9f), Offset(c.x - w / 2, c.y - w / 4), Size(w, w / 2));
            }
        }
    }

    /** Two champagne glasses clinking in the front corner, bubbles rising from them. */
    void champagne(Offset base, float h, float loop) {
        auto glass = Color(0xFFE8F1FFu).a(0.55f);
        auto fizz = Color(0xFFFFE082u);
        for (int side : {-1, 1}) {
            auto x = base.x + side * h * 0.22f;
            auto tilt = side * 12.f;
            { Turn turn(*this, tilt, Offset(x, base.y));
                drawLine(glass, Offset(x - h * 0.12f, base.y), Offset(x + h * 0.12f, base.y), h * 0.03f, Round);
                drawLine(glass, Offset(x, base.y), Offset(x, base.y - h * 0.45f), h * 0.03f);
                auto bowlTop = base.y - h;
                Path bowl;
                    bowl.moveTo(x - h * 0.13f, bowlTop);
                    bowl.lineTo(x + h * 0.13f, bowlTop);
                    bowl.quadraticTo(x + h * 0.13f, base.y - h * 0.45f, x, base.y - h * 0.45f);
                    bowl.quadraticTo(x - h * 0.13f, base.y - h * 0.45f, x - h * 0.13f, bowlTop);
                    bowl.close();
                drawPath(bowl, fizz.a(0.75f));
                drawPath(bowl, glass, Stroke(h * 0.015f));
                for (int k = 0; k < 5; k++) {
                    auto p = (loop * 2 + k / 5.f) % Mod{1.f};
                    drawCircle(White.a(0.8f * (1.f - p)), h * 0.012f,
                        Offset(x + (scatter(k + side * 5, 251) - 0.5f) * h * 0.14f, base.y - h * 0.5f - p * h * 0.45f));
                }
            }
        }
        // The clink: a little burst where the rims meet.
        auto clink = Offset(base.x, base.y - h * 1.02f);
        for (int k = 0; k < 6; k++) {
            auto a = k * TAU / 6;
            drawLine(Color(0xFFFFF59Du).a(0.8f), Offset(clink.x + cosf(a) * h * 0.06f, clink.y + sinf(a) * h * 0.06f),
                Offset(clink.x + cosf(a) * h * 0.12f, clink.y + sinf(a) * h * 0.12f), h * 0.015f, Round);
        }
    }

    /** Lunar New Year: misty mountains and two pagodas. */
    void pagodaScene(float loop) {
        hill(0.72f, 0.06f, 1.3f, 0.4f, Color(0xFF5A1018u).a(0.55f));
        hill(0.8f, 0.04f, 2.1f, 1.7f, Color(0xFF3A0810u).a(0.8f));
        for (auto [frac, scale] : pairs{{0.12f, 1.f}, {0.9f, 0.8f}}) {
            auto x = size.width * frac;
            auto baseY = size.height * 0.98f;
            auto h = size.height * 0.34f * scale;
            auto tiers = 4;
            auto tierH = h / (tiers + 0.6f);
            auto body = Color(0xFF240408u);
            for (int k = 0; k < tiers; k++) {
                auto bottom = baseY - k * tierH;
                auto bw = h * (0.3f - k * 0.045f);
                drawRect(body, Offset(x - bw / 2, bottom - tierH * 0.62f), Size(bw, tierH * 0.62f));
                windows(x - bw * 0.35f, bottom - tierH * 0.55f, bw * 0.7f, tierH * 0.45f, 3, 1, Color(0xFFFFC94Du), k + 40, loop);
                auto y = bottom - tierH * 0.62f;
                auto half = bw * 0.82f;
                Path roof;
                    roof.moveTo(x - half * 1.2f, y - tierH * 0.14f);
                    roof.cubicTo(x - half * 0.75f, y + tierH * 0.02f, x - half * 0.4f, y - tierH * 0.22f, x, y - tierH * 0.4f);
                    roof.cubicTo(x + half * 0.4f, y - tierH * 0.22f, x + half * 0.75f, y + tierH * 0.02f, x + half * 1.2f, y - tierH * 0.14f);
                    roof.lineTo(x + half * 0.9f, y);
                    roof.lineTo(x - half * 0.9f, y);
                    roof.close();
                drawPath(roof, Color(0xFF14020Au));
            }
            auto top = baseY - tiers * tierH - tierH * 0.3f;
            drawLine(Color(0xFF14020Au), Offset(x, top + tierH * 0.3f), Offset(x, top - tierH * 0.5f), px(3));
        }
    }

    /** Valentine's: rose-coloured hills with little flowers, and a glowing heart in the sky. */
    void heartScene() {
        auto c = Offset(size.width * 0.16f, size.height * 0.2f);
        auto s = size.minDimension * 0.09f;
        drawCircle(radialGradient({Color(0xFFFFB3C9u).a(0.45f), Transparent}, c, s * 3.f), s * 3.f, c);
        Path heart;
            heart.moveTo(c.x, c.y + s * 0.8f);
            heart.cubicTo(c.x - s * 1.2f, c.y, c.x - s * 0.6f, c.y - s * 0.95f, c.x, c.y - s * 0.35f);
            heart.cubicTo(c.x + s * 0.6f, c.y - s * 0.95f, c.x + s * 1.2f, c.y, c.x, c.y + s * 0.8f);
            heart.close();
        drawPath(heart, Color(0xFFFFD6E2u).a(0.85f));
        hill(0.78f, 0.05f, 1.2f, 0.9f, Color(0xFF6E1A3Cu).a(0.75f));
        hill(0.86f, 0.035f, 1.9f, 2.4f, Color(0xFF4A0C26u));
        for (int i = 0; i < 26; i++) {
            auto f = scatter(i, 121);
            auto y = hillY(f, 0.86f, 0.035f, 1.9f, 2.4f) + size.height * 0.03f * (0.3f + scatter(i, 122));
            flower(Offset(size.width * f, y), px(3.f + 3.f * scatter(i, 123)),
                (i % 2 == 0) ? Color(0xFFFF7AA2u) : Color(0xFFFFC2D4u), Color(0xFFFFE08Au));
        }
    }

    /** St Patrick's: rolling green hills, a rainbow, and a pot of gold at its end. */
    void rainbowScene() {
        auto centre = Offset(size.width * 0.62f, size.height * 0.92f);
        auto bands = rgbs({0xFFFF4D4Du, 0xFFFF9E3Du, 0xFFFFE14Du, 0xFF5BD65Bu, 0xFF4DA6FFu, 0xFF6B5BFFu, 0xFFB05BFFu});
        auto outer = size.minDimension * 0.62f;
        auto band = size.minDimension * 0.022f;
        for (int k = 0; k < (int)bands.size(); k++) {
            auto colour = bands[k];
            auto r = outer - k * band;
            drawArc(colour.a(0.32f), 180.f, 180.f, false, Offset(centre.x - r, centre.y - r), Size(r * 2, r * 2),
                Stroke(band));
        }
        hill(0.78f, 0.05f, 1.1f, 0.3f, Color(0xFF2E8A3Eu));
        hill(0.86f, 0.04f, 1.7f, 2.2f, Color(0xFF1E6A2Cu));
        // The pot where the rainbow comes down on the right.
        auto potX = centre.x + outer - band * 3;
        auto potY = hillY(potX / size.width, 0.86f, 0.04f, 1.7f, 2.2f) + px(6);
        auto pr = size.minDimension * 0.035f;
        for (int k = 0; k < 7; k++) {
            drawCircle(Color(0xFFFFD23Bu), pr * 0.32f, Offset(potX - pr * 0.6f + k * pr * 0.2f, potY - pr * 1.05f - (k % 2) * pr * 0.15f));
        }
        drawOval(Color(0xFF151515u), Offset(potX - pr, potY - pr), Size(pr * 2, pr * 1.6f));
        drawRect(Color(0xFF151515u), Offset(potX - pr * 1.1f, potY - pr * 1.05f), Size(pr * 2.2f, pr * 0.22f));
    }

    /** Easter: a sunny meadow with flowers, eggs in the grass and a bunny. */
    void meadowScene(float loop) {
        auto sun = Offset(size.width * 0.12f, size.height * 0.16f);
        auto sr = size.minDimension * 0.07f;
        for (int k = 0; k < 12; k++) {
            auto a = k * TAU / 12 + loop * TAU;
            drawLine(Color(0xFFFFE27Au).a(0.5f), Offset(sun.x + cosf(a) * sr * 1.3f, sun.y + sinf(a) * sr * 1.3f),
                Offset(sun.x + cosf(a) * sr * 1.9f, sun.y + sinf(a) * sr * 1.9f), px(3), Round);
        }
        drawCircle(Color(0xFFFFE27Au), sr, sun);
        hill(0.78f, 0.04f, 1.2f, 0.6f, Color(0xFFB8E6A0u));
        blossomTree(size.width * 0.1f, hillY(0.1f, 0.78f, 0.04f, 1.2f, 0.6f) + px(6), size.height * 0.36f, loop);
        hill(0.86f, 0.03f, 1.8f, 2.0f, Color(0xFF8ED07Au));
        auto petals = rgbs({0xFFFFFFFFu, 0xFFFFB3C7u, 0xFFD9C2FFu, 0xFFFFE9A8u});
        for (int i = 0; i < 30; i++) {
            auto f = scatter(i, 131);
            auto y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + size.height * 0.04f * (0.2f + scatter(i, 132));
            flower(Offset(size.width * f, y), px(3.f + 3.f * scatter(i, 133)), petals[i % petals.size()], Color(0xFFFFD23Bu));
        }
        auto eggColours = rgbs({0xFFFFB3C7u, 0xFFB3E5FFu, 0xFFFFE9A8u, 0xFFD9C2FFu, 0xFFC8F0B0u});
        // Painted eggs dotted about the grass.
        for (int i = 0; i < 4; i++) {
            auto f = 0.22f + i * 0.17f;
            auto w = size.minDimension * 0.034f;
            auto y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + w * 0.5f;
            paintedEgg(Offset(size.width * f, y - w * 0.65f), w, eggColours[i], eggColours[(i + 2) % eggColours.size()], i);
        }
        // A basket of painted eggs, left of centre.
        auto basketX = size.width * 0.34f;
        eggBasket(Offset(basketX, hillY(0.34f, 0.86f, 0.03f, 1.8f, 2.0f) + px(6)), size.minDimension * 0.15f, eggColours);
        // A chick hatching, right of centre.
        auto chickX = size.width * 0.62f;
        hatchingChick(Offset(chickX, hillY(0.62f, 0.86f, 0.03f, 1.8f, 2.0f) + px(4)), size.minDimension * 0.06f, loop);
        // A bunny hopping to and fro across the right of the meadow.
        auto hop = (sinf(loop * TAU * 2) + 1.f) / 2.f;
        auto bx = size.width * (0.72f + 0.18f * hop);
        auto facingRight = cosf(loop * TAU * 2) > 0.f;
        auto lift = fabsf(sinf(loop * TAU * 16)) * size.minDimension * 0.03f;
        bunny(Offset(bx, hillY(bx / size.width, 0.86f, 0.03f, 1.8f, 2.0f) + px(4) - lift), size.minDimension * 0.05f,
            facingRight, lift > size.minDimension * 0.01f);
        // Tulips and daffodils along the front.
        for (int i = 0; i < 9; i++) {
            auto f = 0.03f + i * 0.118f + 0.02f * scatter(i, 191);
            auto base = Offset(size.width * f, size.height * 0.995f);
            auto h = size.height * (0.07f + 0.03f * scatter(i, 192));
            if (i % 2 == 0) tulip(base, h, rgbs({0xFFE53935u, 0xFFFF7AA2u, 0xFFFFB300u})[i / 2 % 3]);
            else daffodil(base, h);
        }
        butterfly(loop, 0);
        butterfly(loop, 1);
    }

    /** A cherry blossom tree in full flower, petals drifting down from it. */
    void blossomTree(float x, float baseY, float h, float loop) {
        auto bark = Color(0xFF6D4C41u);
        branch(Offset(x, baseY), -PIF / 2 + 0.05f, h * 0.38f, h * 0.06f, 3, bark);
        auto pinks = rgbs({0xFFFFC1D6u, 0xFFFFA8C5u, 0xFFFFD6E4u, 0xFFF48FB1u});
        // Clouds of blossom over the branches.
        for (int i = 0; i < 26; i++) {
            auto a = scatter(i, 201) * TAU;
            auto d = h * 0.3f * sqrtf(scatter(i, 202));
            auto c = Offset(x + cosf(a) * d * 1.3f, baseY - h * 0.62f + sinf(a) * d * 0.7f);
            drawCircle(pinks[i % pinks.size()].a(0.92f), h * (0.07f + 0.05f * scatter(i, 203)), c);
        }
        for (int i = 0; i < 14; i++) {
            auto c = Offset(x + (scatter(i, 204) - 0.5f) * h * 0.8f, baseY - h * 0.62f + (scatter(i, 205) - 0.5f) * h * 0.4f);
            flower(c, h * 0.025f, White, Color(0xFFFF80ABu));
        }
        // Petals drifting down and to the right.
        for (int i = 0; i < 10; i++) {
            auto p = (loop * 3 + scatter(i, 206)) % Mod{1.f};
            auto px = x + (scatter(i, 207) - 0.3f) * h * 0.8f + p * h * 0.9f + sinf(p * TAU * 2 + i) * h * 0.05f;
            auto py = baseY - h * 0.55f + p * h * 0.6f;
            drawOval(pinks[i % pinks.size()].a(0.85f * (1.f - p * 0.6f)), Offset(px, py), Size(h * 0.025f, h * 0.016f));
        }
    }

    /** An egg painted with a zigzag band, stripes or dots, by [style]. */
    void paintedEgg(Offset c, float w, Color base, Color paint, int style) {
        auto h = w * 1.3f;
        drawOval(base, Offset(c.x - w / 2, c.y - h / 2), Size(w, h));
        switch (style % 3) {
            case 0: {
                Path zig;
                auto steps = 6;
                for (int k = 0; k <= steps; k++) {
                    auto x = c.x - w * 0.46f + w * 0.92f * k / steps;
                    auto y = c.y + ((((k % 2 == 0)) ? -1 : 1)) * h * 0.06f;
                    if (k == 0) zig.moveTo(x, y); else zig.lineTo(x, y);
                }
                drawPath(zig, paint, Stroke(w * 0.1f));
            }
            break;
            case 1: {
                drawRect(paint, Offset(c.x - w * 0.48f, c.y - h * 0.18f), Size(w * 0.96f, h * 0.08f));
                drawRect(paint, Offset(c.x - w * 0.45f, c.y + h * 0.1f), Size(w * 0.9f, h * 0.08f));
            }
            break;
            default: for (int k = 0; k < 5; k++) {
                drawCircle(paint, w * 0.08f, Offset(c.x + (scatter(k, 211) - 0.5f) * w * 0.6f, c.y + (scatter(k, 212) - 0.5f) * h * 0.6f));
            }
        }
        drawOval(White.a(0.4f), Offset(c.x - w * 0.3f, c.y - h * 0.38f), Size(w * 0.2f, h * 0.28f));
    }

    /** A woven basket heaped with painted eggs on a bed of grass. */
    void eggBasket(Offset base, float w, const std::vector<Color>& colours) {
        auto h = w * 0.5f;
        auto top = base.y - h;
        // The handle behind the eggs.
        drawArc(Color(0xFFA1887Fu), 180.f, 180.f, false, Offset(base.x - w * 0.42f, top - w * 0.42f), Size(w * 0.84f, w * 0.84f),
            Stroke(w * 0.05f));
        // The eggs, heaped up.
        auto ew = w * 0.17f;
        for (int k = 0; k < 6; k++) {
            auto ex = base.x - w * 0.33f + (k % 4) * w * 0.22f + ((((k >= 4)) ? w * 0.11f : 0.f));
            auto ey = top - ((((k >= 4)) ? ew * 0.95f : ew * 0.35f));
            paintedEgg(Offset(ex, ey), ew, colours[k % colours.size()], colours[(k + 2) % colours.size()], k);
        }
        // Grass spilling over the rim.
        for (int k = 0; k < 14; k++) {
            auto gx = base.x - w * 0.5f + w * k / 13.f;
            drawLine(Color(0xFF7CB342u), Offset(gx, top + h * 0.1f), Offset(gx + w * 0.02f, top - h * 0.18f), w * 0.025f,
                Round);
        }
        // The basket, with a woven pattern.
        Path basket;
            basket.moveTo(base.x - w * 0.5f, top);
            basket.lineTo(base.x + w * 0.5f, top);
            basket.lineTo(base.x + w * 0.4f, base.y);
            basket.lineTo(base.x - w * 0.4f, base.y);
            basket.close();
        drawPath(basket, Color(0xFFC08A55u));
        for (int k = 1; k < 4; k++) {
            auto y = top + h * k / 4.f;
            drawLine(Color(0xFF8D5A2Bu), Offset(base.x - w * (0.5f - 0.1f * k / 4.f), y), Offset(base.x + w * (0.5f - 0.1f * k / 4.f), y), w * 0.02f);
        }
        for (int k = 0; k <= 8; k++) {
            auto tx = base.x - w * 0.5f + w * k / 8.f;
            drawLine(Color(0xFF8D5A2Bu).a(0.6f), Offset(tx, top), Offset(base.x + (tx - base.x) * 0.8f, base.y), w * 0.012f);
        }
        drawRoundRect(Color(0xFFA0703Fu), Offset(base.x - w * 0.53f, top - h * 0.06f), Size(w * 1.06f, h * 0.14f), CornerRadius(h * 0.07f));
    }

    /** A fluffy chick peeping out of a cracked egg, bobbing a little. */
    void hatchingChick(Offset base, float w, float loop) {
        auto bob = sinf(loop * TAU * 10) * w * 0.05f;
        auto shell = Color(0xFFFFF8E1u);
        // The bottom half of the shell, with a jagged rim.
        drawArc(shell, 0.f, 180.f, true, Offset(base.x - w * 0.55f, base.y - w * 0.9f), Size(w * 1.1f, w * 1.1f));
        // The chick.
        auto body = Offset(base.x, base.y - w * 0.55f + bob);
        drawCircle(Color(0xFFFFE04Du), w * 0.42f, body);
        auto head = Offset(base.x + w * 0.05f, body.y - w * 0.45f);
        drawCircle(Color(0xFFFFE04Du), w * 0.28f, head);
        drawCircle(Color(0xFF212121u), w * 0.05f, Offset(head.x + w * 0.08f, head.y - w * 0.04f));
        triangle(Offset(head.x + w * 0.22f, head.y), Offset(head.x + w * 0.4f, head.y + w * 0.05f), Offset(head.x + w * 0.22f, head.y + w * 0.1f), Color(0xFFFF8F00u));
        // The top of the shell, tipped back like a cap.
        drawArc(shell, 180.f, 180.f, true, Offset(head.x - w * 0.42f, head.y - w * 0.5f), Size(w * 0.84f, w * 0.6f));
        Path rim;
            rim.moveTo(base.x - w * 0.55f, base.y - w * 0.35f);
            for (int k = 1; k <= 8; k++) rim.lineTo(base.x - w * 0.55f + w * 1.1f * k / 8.f, base.y - w * 0.35f + ((((k % 2 == 0)) ? 0.f : -w * 0.12f)));
        drawPath(rim, shell, Stroke(w * 0.06f));
    }

    /** A white bunny, facing either way, its ears laid back in the air mid-hop. */
    void bunny(Offset base, float b, bool facingRight, bool midHop) {
        auto dir = (((facingRight)) ? 1.f : -1.f);
        auto fur = Color(0xFFF7F2ECu);
        drawOval(fur, Offset(base.x - b * 0.7f, base.y - b * 1.1f), Size(b * 1.4f, b * 1.1f));
        auto head = Offset(base.x + dir * b * 0.55f, base.y - b * 1.25f);
        drawCircle(fur, b * 0.42f, head);
        auto tilt = (((midHop)) ? -dir * 0.35f : 0.f);
        for (int side : {0, 1}) {
            auto ex = head.x + dir * (b * (-0.12f + side * 0.22f));
            auto earTop = Offset(ex - dir * tilt * b, head.y - b * 1.1f);
            drawLine(fur, Offset(ex, head.y - b * 0.25f), earTop, b * 0.22f, Round);
            drawLine(Color(0xFFFFC2D4u), Offset(ex, head.y - b * 0.35f), Offset(earTop.x, earTop.y + b * 0.12f), b * 0.09f, Round);
        }
        drawCircle(Color(0xFF3E2723u), b * 0.06f, Offset(head.x + dir * b * 0.18f, head.y - b * 0.06f));
        drawCircle(Color(0xFFFF8FABu), b * 0.05f, Offset(head.x + dir * b * 0.38f, head.y + b * 0.06f));
        drawCircle(White, b * 0.2f, Offset(base.x - dir * b * 0.72f, base.y - b * 0.6f));
    }

    void tulip(Offset base, float h, Color colour) {
        auto stem = Color(0xFF558B2Fu);
        drawLine(stem, base, Offset(base.x, base.y - h * 0.75f), h * 0.05f);
        drawOval(stem, Offset(base.x - h * 0.22f, base.y - h * 0.4f), Size(h * 0.2f, h * 0.36f));
        auto top = base.y - h;
        Path cup;
            cup.moveTo(base.x - h * 0.16f, top + h * 0.05f);
            cup.lineTo(base.x - h * 0.08f, top + h * 0.12f);
            cup.lineTo(base.x, top);
            cup.lineTo(base.x + h * 0.08f, top + h * 0.12f);
            cup.lineTo(base.x + h * 0.16f, top + h * 0.05f);
            cup.quadraticTo(base.x + h * 0.17f, top + h * 0.3f, base.x, top + h * 0.3f);
            cup.quadraticTo(base.x - h * 0.17f, top + h * 0.3f, base.x - h * 0.16f, top + h * 0.05f);
            cup.close();
        drawPath(cup, colour);
    }

    void daffodil(Offset base, float h) {
        auto stem = Color(0xFF558B2Fu);
        drawLine(stem, base, Offset(base.x, base.y - h * 0.8f), h * 0.05f);
        drawLine(stem, Offset(base.x, base.y), Offset(base.x - h * 0.2f, base.y - h * 0.5f), h * 0.06f, Round);
        auto c = Offset(base.x, base.y - h * 0.85f);
        for (int k = 0; k < 6; k++) {
            auto a = k * TAU / 6;
            drawCircle(Color(0xFFFFF59Du), h * 0.1f, Offset(c.x + cosf(a) * h * 0.11f, c.y + sinf(a) * h * 0.11f));
        }
        drawCircle(Color(0xFFFFB300u), h * 0.08f, c);
    }

    /** A butterfly fluttering about over the meadow, wings beating. */
    void butterfly(float loop, int n) {
        auto t = loop * TAU * (2 + n);
        auto c = Offset(
            size.width * (0.35f + 0.25f * n + 0.12f * sinf(t + n)),
            size.height * (0.58f + 0.08f * sinf(t * 1.7f + n * 2))
        );
        auto s = size.minDimension * 0.022f;
        auto beat = 0.35f + 0.65f * fabsf(sinf(loop * TAU * 60 + n));
        auto wing = (((n == 0)) ? Color(0xFFFFB74Du) : Color(0xFFBA68C8u));
        for (int side : {-1, 1}) {
            drawOval(wing, Offset(c.x + ((((side < 0)) ? -s * 1.1f * beat : 0.f)), c.y - s), Size(s * 1.1f * beat, s * 1.1f));
            drawOval(wing.a(0.85f), Offset(c.x + ((((side < 0)) ? -s * 0.8f * beat : 0.f)), c.y), Size(s * 0.8f * beat, s * 0.8f));
        }
        drawLine(Color(0xFF3E2723u), Offset(c.x, c.y - s * 0.9f), Offset(c.x, c.y + s * 0.7f), s * 0.18f, Round);
    }

    /** Halloween: a haunted house on a hill, a dead tree, gravestones and jack-o'-lanterns. */
    void hauntedScene(float loop) {
        auto ground = Color(0xFF0A0510u);
        spiderWeb(loop);
        hill(0.74f, 0.07f, 0.8f, 2.4f, Color(0xFF140A1Eu));
        // The house on the hill, left of centre.
        auto hx = size.width * 0.2f;
        auto hy = hillY(0.2f, 0.74f, 0.07f, 0.8f, 2.4f) + px(4);
        auto hw = size.minDimension * 0.22f;
        auto house = Color(0xFF0C0612u);
        drawRect(house, Offset(hx - hw / 2, hy - hw * 0.55f), Size(hw, hw * 0.55f));
        triangle(Offset(hx - hw * 0.6f, hy - hw * 0.55f), Offset(hx, hy - hw * 0.95f), Offset(hx + hw * 0.6f, hy - hw * 0.55f), house);
        drawRect(house, Offset(hx - hw * 0.62f, hy - hw * 0.95f), Size(hw * 0.2f, hw * 0.45f));
        triangle(Offset(hx - hw * 0.68f, hy - hw * 0.95f), Offset(hx - hw * 0.52f, hy - hw * 1.3f), Offset(hx - hw * 0.36f, hy - hw * 0.95f), house);
        auto glow = Color(0xFFFFB347u);
        int n = -1;
        for (auto pos : pairs{{-0.28f, 0.38f}, {0.0f, 0.38f}, {0.28f, 0.38f}, {-0.52f, 0.8f}}) {
            n++;
            auto on = n != 1 || sinf(loop * TAU * 4) > -0.3f;
            if (!on) continue;
            auto wx = hx + hw * pos.first;
            auto wy = hy - hw * pos.second;
            drawCircle(radialGradient({glow.a(0.4f), Transparent}, Offset(wx, wy), hw * 0.16f),
                hw * 0.16f, Offset(wx, wy));
            drawRect(glow, Offset(wx - hw * 0.045f, wy - hw * 0.06f), Size(hw * 0.09f, hw * 0.12f));
        }
        // A dead tree on the right of the hill.
        auto tx = size.width * 0.7f;
        auto ty = hillY(0.7f, 0.74f, 0.07f, 0.8f, 2.4f) + px(6);
        branch(Offset(tx, ty), -PIF / 2 - 0.08f, size.height * 0.13f, size.minDimension * 0.022f, 4, ground);
        hill(0.88f, 0.025f, 1.6f, 0.7f, ground);
        // Gravestones along the front.
        for (int i = 0; i < 5; i++) {
            auto gx = size.width * (0.36f + i * 0.08f + 0.02f * scatter(i, 141));
            auto gw = size.minDimension * (0.03f + 0.012f * scatter(i, 142));
            auto gy = hillY(gx / size.width, 0.88f, 0.025f, 1.6f, 0.7f) + px(6);
            auto stone = Color(0xFF3A3346u);
            drawRect(stone, Offset(gx - gw / 2, gy - gw * 1.2f), Size(gw, gw * 1.2f));
            drawCircle(stone, gw / 2, Offset(gx, gy - gw * 1.2f));
            if (i % 2 == 0) {
                drawLine(Color(0xFF221C2Cu), Offset(gx, gy - gw * 1.45f), Offset(gx, gy - gw * 0.7f), px(2));
                drawLine(Color(0xFF221C2Cu), Offset(gx - gw * 0.22f, gy - gw * 1.2f), Offset(gx + gw * 0.22f, gy - gw * 1.2f), px(2));
            }
            // A black cat arching its back on the middle stone.
            if (i == 2) blackCat(Offset(gx, gy - gw * 1.7f), gw * 0.9f, loop);
        }
        // Ghosts floating over the graveyard.
        for (int k = 0; k < 3; k++) {
            auto gx = size.width * (0.42f + k * 0.12f) + sinf(loop * TAU * (1 + k) + k) * size.width * 0.02f;
            auto gy = size.height * (0.6f - 0.04f * k) + sinf(loop * TAU * (2 + k) + k * 2) * size.height * 0.02f;
            ghost(Offset(gx, gy), size.minDimension * (0.05f - 0.008f * k), loop, k);
        }
        // A cauldron bubbling green, left of the graves.
        cauldron(Offset(size.width * 0.28f, hillY(0.28f, 0.88f, 0.025f, 1.6f, 0.7f) + px(10)), size.minDimension * 0.09f, loop);
        // Jack-o'-lanterns in the front corners.
        auto r = size.minDimension * 0.045f;
        n = -1;
        for (float f : {0.08f, 0.15f, 0.88f, 0.94f}) {
            n++;
            auto py = hillY(f, 0.88f, 0.025f, 1.6f, 0.7f) + r * 1.1f;
            auto flicker = 0.75f + 0.25f * sinf(loop * TAU * 70 + n * 2.1f);
            pumpkin(Offset(size.width * f, py), r * ((((n % 2 == 0)) ? 1.f : 0.75f)), true, flicker);
        }
        groundFog(loop);
    }

    /** A cobweb in the top-left corner, a spider letting itself down on a thread and back up. */
    void spiderWeb(float loop) {
        auto silk = Color(0xFFE6E0F0u).a(0.35f);
        auto corner = Offset(0.f, 0.f);
        auto reach = size.minDimension * 0.32f;
        auto spokes = 6;
        std::vector<float> angles;
        for (int k = 0; k <= spokes; k++) angles.push_back((PIF / 2) * k / spokes);
        for (float a : angles) {
            drawLine(silk, corner, Offset(cosf(a) * reach, sinf(a) * reach), px(1.2f));
        }
        for (int ring = 1; ring <= 5; ring++) {
            auto d = reach * ring / 5.5f;
            Path path;
            for (int k = 0; k <= spokes; k++) {
                float a = angles[k];
                auto p = Offset(cosf(a) * d, sinf(a) * d);
                if (k == 0) path.moveTo(p.x, p.y); else {
                    auto prev = angles[k - 1];
                    auto mid = (a + prev) / 2;
                    path.quadraticTo(cosf(mid) * d * 0.88f, sinf(mid) * d * 0.88f, p.x, p.y);
                }
            }
            drawPath(path, silk, Stroke(px(1)));
        }
        // The spider on its thread.
        auto anchor = Offset(reach * 0.55f, reach * 0.3f);
        auto drop = reach * (0.35f + 0.3f * (0.5f + 0.5f * sinf(loop * TAU * 2)));
        auto body = Offset(anchor.x, anchor.y + drop);
        drawLine(silk, anchor, body, px(1));
        auto s = size.minDimension * 0.014f;
        auto ink = Color(0xFF07030Cu);
        for (int side : {-1, 1}) for (int k = 0; k < 4; k++) {
            auto ky = body.y - s * 0.6f + k * s * 0.45f;
            drawLine(ink, Offset(body.x, ky), Offset(body.x + side * s * 1.9f, ky + (k - 1.5f) * s * 0.5f), s * 0.22f, Round);
        }
        drawCircle(ink, s, body);
        drawCircle(ink, s * 0.6f, Offset(body.x, body.y - s * 1.2f));
    }

    /** A witch on her broomstick, a silhouette flying across the sky (past the moon) now and then. */
    void witch(float loop) {
        auto p = (loop * 1.4f) % Mod{1.4f};
        if (p > 1.f) return;
        auto s = size.minDimension * 0.05f;
        auto x = size.width + s * 4 - p * (size.width + s * 10);
        auto y = size.height * 0.24f + sinf(p * TAU * 2) * s * 0.8f;
        auto ink = Color(0xFF07030Cu);
        // The broom: a long handle and a bristly brush behind her.
        drawLine(ink, Offset(x - s * 1.6f, y + s * 0.3f), Offset(x + s * 2.6f, y + s * 0.1f), s * 0.12f, Round);
        triangle(Offset(x + s * 2.2f, y + s * 0.1f), Offset(x + s * 3.4f, y - s * 0.35f), Offset(x + s * 3.4f, y + s * 0.6f), ink);
        // Her cloak streaming out behind, her body and her pointed hat.
        triangle(Offset(x - s * 0.2f, y - s * 0.9f), Offset(x + s * 1.4f, y - s * 0.2f), Offset(x + s * 0.2f, y + s * 0.3f), ink);
        drawOval(ink, Offset(x - s * 0.55f, y - s * 0.95f), Size(s * 0.9f, s * 1.2f));
        drawCircle(ink, s * 0.3f, Offset(x - s * 0.35f, y - s * 1.15f));
        triangle(Offset(x - s * 0.85f, y - s * 1.3f), Offset(x + s * 0.15f, y - s * 1.3f), Offset(x - s * 0.15f, y - s * 2.2f), ink);
        drawLine(ink, Offset(x - s * 1.0f, y - s * 1.3f), Offset(x + s * 0.3f, y - s * 1.3f), s * 0.1f);
    }

    /** A sheet ghost with hollow eyes and a wavy hem, bobbing as it floats. */
    void ghost(Offset c, float s, float loop, int n) {
        auto sheet = Color(0xFFF2F0FFu).a(0.82f);
        drawCircle(radialGradient({Color(0xFFE0D8FFu).a(0.25f), Transparent}, c, s * 2.2f), s * 2.2f, c);
        Path body;
            body.moveTo(c.x - s, c.y);
            body.cubicTo(c.x - s, c.y - s * 1.6f, c.x + s, c.y - s * 1.6f, c.x + s, c.y);
            body.lineTo(c.x + s, c.y + s * 1.1f);
            auto waves = 4;
            for (int k = waves; k >= 1; k--) {
                auto x0 = c.x - s + 2 * s * k / waves;
                auto x1 = c.x - s + 2 * s * (k - 1) / waves;
                auto dip = c.y + s * 1.1f + (((((k + n) % 2 == 0)) ? s * 0.25f : -s * 0.05f)) + sinf(loop * TAU * 6 + k) * s * 0.08f;
                body.quadraticTo((x0 + x1) / 2, dip, x1, c.y + s * 1.1f);
            }
            body.close();
        drawPath(body, sheet);
        drawOval(Color(0xFF14082Au), Offset(c.x - s * 0.5f, c.y - s * 0.55f), Size(s * 0.3f, s * 0.42f));
        drawOval(Color(0xFF14082Au), Offset(c.x + s * 0.2f, c.y - s * 0.55f), Size(s * 0.3f, s * 0.42f));
        drawOval(Color(0xFF14082Au), Offset(c.x - s * 0.18f, c.y + s * 0.05f), Size(s * 0.36f, s * 0.3f));
    }

    /** A black cauldron on the boil: green brew, a glow, bubbles rising and popping. */
    void cauldron(Offset base, float w, float loop) {
        auto brew = Color(0xFF76FF03u);
        auto rim = Offset(base.x, base.y - w * 0.62f);
        drawCircle(radialGradient({brew.a(0.35f), Transparent}, rim, w * 1.1f), w * 1.1f, rim);
        // Its legs, the pot and the brew in the mouth.
        auto iron = Color(0xFF151018u);
        drawLine(iron, Offset(base.x - w * 0.35f, base.y - w * 0.2f), Offset(base.x - w * 0.42f, base.y), w * 0.06f);
        drawLine(iron, Offset(base.x + w * 0.35f, base.y - w * 0.2f), Offset(base.x + w * 0.42f, base.y), w * 0.06f);
        drawOval(iron, Offset(base.x - w * 0.5f, base.y - w * 0.7f), Size(w, w * 0.62f));
        drawOval(brew, Offset(base.x - w * 0.42f, rim.y - w * 0.07f), Size(w * 0.84f, w * 0.16f));
        drawOval(iron, Offset(base.x - w * 0.5f, rim.y - w * 0.09f), Size(w, w * 0.2f), Stroke(w * 0.06f));
        // Bubbles rising and fading.
        for (int k = 0; k < 6; k++) {
            auto p = (loop * 4 + k / 6.f) % Mod{1.f};
            auto bx = base.x + (scatter(k, 221) - 0.5f) * w * 0.6f + sinf(p * TAU + k) * w * 0.05f;
            auto by = rim.y - p * w * 0.9f;
            drawCircle(brew.a(0.7f * (1.f - p)), w * (0.04f + 0.03f * scatter(k, 222)), Offset(bx, by), Stroke(w * 0.015f));
        }
    }

    /** A black cat arching its back, its eyes glowing and blinking now and then. */
    void blackCat(Offset base, float s, float loop) {
        auto ink = Color(0xFF050208u);
        Path body;
            body.moveTo(base.x - s, base.y);
            body.cubicTo(base.x - s * 0.9f, base.y - s * 1.2f, base.x + s * 0.5f, base.y - s * 1.2f, base.x + s * 0.7f, base.y);
            body.close();
        drawPath(body, ink);
        auto head = Offset(base.x + s * 0.8f, base.y - s * 0.55f);
        drawCircle(ink, s * 0.38f, head);
        triangle(Offset(head.x - s * 0.3f, head.y - s * 0.2f), Offset(head.x - s * 0.22f, head.y - s * 0.62f), Offset(head.x - s * 0.02f, head.y - s * 0.3f), ink);
        triangle(Offset(head.x + s * 0.3f, head.y - s * 0.2f), Offset(head.x + s * 0.22f, head.y - s * 0.62f), Offset(head.x + s * 0.02f, head.y - s * 0.3f), ink);
        // The tail curling up.
        Path tail;
            tail.moveTo(base.x - s * 0.95f, base.y - s * 0.1f);
            tail.cubicTo(base.x - s * 1.6f, base.y - s * 0.4f, base.x - s * 1.2f, base.y - s * 1.5f, base.x - s * 1.5f, base.y - s * 1.7f);
        drawPath(tail, ink, Stroke(s * 0.14f, Round));
        if (sinf(loop * TAU * 3) > -0.92f) {
            for (int side : {-1, 1}) {
                drawOval(Color(0xFFC6FF00u), Offset(head.x + side * s * 0.15f - s * 0.07f, head.y - s * 0.08f), Size(s * 0.14f, s * 0.1f));
            }
        }
    }

    /** Low mist drifting along the ground. */
    void groundFog(float loop) {
        for (int k = 0; k < 9; k++) {
            auto w = size.width * 0.35f;
            auto x = ((scatter(k, 231) + loop * ((((k % 2 == 0)) ? 1.f : -1.f))) % Mod{1.f} + 1.f) % Mod{1.f} * (size.width + w) - w / 2.f;
            auto y = size.height * (0.86f + 0.1f * scatter(k, 232));
            drawOval(
                radialGradient({Color(0xFFB8A9D9u).a(0.18f), Transparent}, Offset(x, y), w / 2.f),
                Offset(x - w / 2.f, y - w * 0.12f), Size(w, w * 0.24f)
            );
        }
    }

    /** Harvest: fields with crop rows, a red barn, haystacks and pumpkins. */
    void farmScene() {
        hill(0.76f, 0.04f, 1.0f, 0.5f, Color(0xFF7A5A1Eu));
        // Crop rows across the far field.
        for (int k = 0; k < 8; k++) {
            auto f = k / 8.f;
            drawLine(Color(0xFF5E4214u).a(0.6f), Offset(0.f, hillY(0.f, 0.78f + f * 0.08f, 0.04f, 1.f, 0.5f)),
                Offset(size.width, hillY(1.f, 0.78f + f * 0.08f, 0.04f, 1.f, 0.5f)), px(2));
        }
        // The barn, right of centre.
        auto bx = size.width * 0.78f;
        auto by = hillY(0.78f, 0.76f, 0.04f, 1.f, 0.5f) + px(6);
        auto bw = size.minDimension * 0.2f;
        auto red = Color(0xFF8E1E14u);
        drawRect(red, Offset(bx - bw / 2, by - bw * 0.55f), Size(bw, bw * 0.55f));
        Path roof;
            roof.moveTo(bx - bw * 0.56f, by - bw * 0.55f);
            roof.lineTo(bx - bw * 0.42f, by - bw * 0.82f);
            roof.lineTo(bx, by - bw * 0.98f);
            roof.lineTo(bx + bw * 0.42f, by - bw * 0.82f);
            roof.lineTo(bx + bw * 0.56f, by - bw * 0.55f);
            roof.close();
        drawPath(roof, Color(0xFF4A120Cu));
        auto door = Size(bw * 0.3f, bw * 0.34f);
        auto doorTop = Offset(bx - door.width / 2, by - door.height);
        drawRect(Color(0xFF5E140Eu), doorTop, door);
        auto trim = Color(0xFFF2E6D0u);
        drawRect(trim, doorTop, door, Stroke(px(2)));
        drawLine(trim, doorTop, Offset(doorTop.x + door.width, doorTop.y + door.height), px(2));
        drawLine(trim, Offset(doorTop.x + door.width, doorTop.y), Offset(doorTop.x, doorTop.y + door.height), px(2));
        // Haystacks on the left.
        for (int i = 0; i < 3; i++) {
            auto hx = size.width * (0.08f + i * 0.1f);
            auto hy = hillY(hx / size.width, 0.76f, 0.04f, 1.f, 0.5f) + px(8);
            auto r = size.minDimension * (0.05f - i * 0.008f);
            drawArc(Color(0xFFE0B04Au), 180.f, 180.f, true, Offset(hx - r, hy - r), Size(r * 2, r * 2));
            for (int k = 1; k <= 2; k++) drawArc(Color(0xFFB8862Eu), 200.f, 140.f, false, Offset(hx - r * k / 3.f, hy - r * k / 3.f),
                Size(r * 2 * k / 3.f, r * 2 * k / 3.f), Stroke(px(1.5f)));
        }
        hill(0.9f, 0.02f, 1.5f, 1.4f, Color(0xFF4A3410u));
        // A fence and a row of pumpkins in front.
        auto fence = Color(0xFF2A1C0Cu);
        auto fenceY = size.height * 0.9f;
        drawLine(fence, Offset(0.f, fenceY - px(18)), Offset(size.width, fenceY - px(18)), px(3));
        auto x = px(10);
        while (x < size.width) {
            drawLine(fence, Offset(x, fenceY), Offset(x, fenceY - px(28)), px(4));
            x += px(46);
        }
        auto r = size.minDimension * 0.032f;
        for (int i = 0; i < 6; i++) {
            pumpkin(Offset(size.width * (0.06f + i * 0.17f + 0.03f * scatter(i, 151)), size.height * 0.95f),
                r * (0.8f + 0.4f * scatter(i, 152)), false, 0.f);
        }
    }

    /** Diwali: a palace with onion domes and glowing arches, behind the lamps. */
    void palaceScene(float loop) {
        auto stone = Color(0xFF2A0828u);
        auto lit = Color(0xFFFFC24Du);
        auto cx = size.width * 0.5f;
        auto baseY = size.height * 0.93f;
        auto w = size.width * 0.62f;
        auto h = size.height * 0.12f;
        drawRect(stone, Offset(cx - w / 2, baseY - h), Size(w, h));
        // A row of glowing arches along the front.
        auto arches = 9;
        for (int k = 0; k < arches; k++) {
            auto ax = cx - w / 2 + w * (k + 0.5f) / arches;
            auto aw = w / arches * 0.42f;
            auto ah = h * 0.55f;
            auto top = baseY - h * 0.18f - ah;
            auto flicker = 0.75f + 0.25f * sinf(loop * TAU * 40 + k * 1.3f);
            drawCircle(radialGradient({lit.a(0.35f * flicker), Transparent}, Offset(ax, top + ah * 0.6f), aw * 1.6f),
                aw * 1.6f, Offset(ax, top + ah * 0.6f));
            drawRect(lit.a(0.75f * flicker), Offset(ax - aw / 2, top + aw / 2), Size(aw, ah - aw / 2));
            drawCircle(lit.a(0.75f * flicker), aw / 2, Offset(ax, top + aw / 2));
        }
        // The great dome, two smaller ones, and minarets at the ends.
        drawRect(stone, Offset(cx - w * 0.14f, baseY - h * 1.5f), Size(w * 0.28f, h * 0.5f));
        dome(Offset(cx, baseY - h * 1.5f), w * 0.24f, stone);
        for (int side : {-1, 1}) {
            dome(Offset(cx + side * w * 0.3f, baseY - h), w * 0.11f, stone);
            auto mx = cx + side * w * 0.52f;
            drawRect(stone, Offset(mx - w * 0.018f, baseY - h * 2.1f), Size(w * 0.036f, h * 2.1f));
            dome(Offset(mx, baseY - h * 2.1f), w * 0.05f, stone);
        }
    }

    /** Christmas: a snowy village with pine trees and a cottage with warm windows. */
    void villageScene(float loop) {
        santaSleigh(loop);
        hill(0.76f, 0.05f, 1.1f, 0.8f, Color(0xFFB9CCE6u));
        // Decorated trees along the far hill, leaving room for the cottage.
        for (int i = 0; i < 7; i++) {
            auto f = 0.04f + i * 0.15f + 0.03f * scatter(i, 171);
            if (f >= 0.38f && f <= 0.66f) continue;
            auto y = hillY(f, 0.76f, 0.05f, 1.1f, 0.8f) + px(6);
            christmasTree(size.width * f, y, size.height * (0.13f + 0.07f * scatter(i, 172)), Color(0xFF0E3A26u), loop, i);
        }
        auto cx = size.width * 0.5f;
        auto cottageY = hillY(0.5f, 0.76f, 0.05f, 1.1f, 0.8f) + px(8);
        auto cottageW = size.minDimension * 0.16f;
        chimneySmoke(Offset(cx + cottageW * 0.24f, cottageY - cottageW * 0.6f - cottageW * 0.42f), cottageW, loop);
        cottage(cx, cottageY, cottageW, Color(0xFF5A2A1Au), Color(0xFF3A160Eu), Color(0xFFFFD27Au), true);
        wreath(Offset(cx, cottageY - cottageW * 0.6f * 0.68f), cottageW * 0.1f);
        // The big tree beside the cottage, with presents under it.
        auto bigX = cx + cottageW * 1.05f;
        auto bigY = hillY(bigX / size.width, 0.76f, 0.05f, 1.1f, 0.8f) + px(8);
        christmasTree(bigX, bigY, size.height * 0.26f, Color(0xFF0F4A2Cu), loop, 40);
        presents(bigX, bigY, size.height * 0.26f);
        hill(0.88f, 0.025f, 1.7f, 2.3f, Color(0xFFE6EEF8u));
        snowman(size.width * 0.72f, hillY(0.72f, 0.88f, 0.025f, 1.7f, 2.3f) + px(10), size.height * 0.13f);
        for (int i = 0; i < 4; i++) {
            auto f = (((i < 2)) ? 0.03f + i * 0.08f : 0.84f + (i - 2) * 0.1f);
            auto y = hillY(f, 0.88f, 0.025f, 1.7f, 2.3f) + px(8);
            christmasTree(size.width * f, y, size.height * 0.2f, Color(0xFF0A2E1Eu), loop, 20 + i);
        }
    }

    /** A five-pointed star centred on [c]. */
    Path starPath(Offset c, float outer, float inner) {
        Path p;
        for (int k = 0; k < 10; k++) {
            auto r = (((k % 2 == 0)) ? outer : inner);
            auto a = -PIF / 2 + k * PIF / 5;
            auto x = c.x + cosf(a) * r;
            auto y = c.y + sinf(a) * r;
            if (k == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        return p;
    }

    /**
     * A decorated Christmas tree: snow-capped tiers with a gold garland swagged across each, baubles,
     * twinkling lights, and a glowing star on top. [seed] keeps each tree's decorations its own.
     */
    void christmasTree(float x, float baseY, float h, Color colour, float loop, int seed) {
        pine(x, baseY, h, colour, true);
        auto baubles = rgbs({0xFFE53935u, 0xFFFFC93Cu, 0xFF42A5F5u, 0xFFE0E0E0u, 0xFFAB47BCu});
        for (int k = 0; k < 3; k++) {
            auto bottom = baseY - h * 0.1f - k * h * 0.25f;
            auto top = bottom - h * 0.42f;
            auto half = h * (0.34f - k * 0.08f);
            // The garland: a gold swag from low on one side to higher on the other.
            auto gy = bottom - h * 0.1f;
            Path garland;
                garland.moveTo(x - half * 0.78f, gy);
                garland.quadraticTo(x, gy + h * 0.06f, x + half * 0.62f, gy - h * 0.08f);
            drawPath(garland, Color(0xFFFFD54Fu).a(0.9f), Stroke(h * 0.012f, Round));
            // Baubles along the tier, inside its edges.
            for (int b = 0; b < 3; b++) {
                auto t = (b + 0.5f) / 3.f;
                auto by = bottom - h * 0.04f - scatter(seed * 7 + k * 3 + b, 181) * h * 0.12f;
                auto widthAt = half * std::min(1.f, std::max(0.2f, (by - top) / (bottom - top)));
                auto bx = x - widthAt * 0.8f + widthAt * 1.6f * t;
                auto r = h * 0.028f;
                drawCircle(baubles[(seed + k * 3 + b) % baubles.size()], r, Offset(bx, by));
                drawCircle(White.a(0.6f), r * 0.35f, Offset(bx - r * 0.3f, by - r * 0.3f));
            }
            // Little twinkling lights.
            for (int l = 0; l < 4; l++) {
                auto lt = scatter(seed * 11 + k * 4 + l, 183);
                auto ly = top + (bottom - top) * (0.35f + 0.6f * scatter(seed * 13 + k * 4 + l, 184));
                auto widthAt = half * ((ly - top) / (bottom - top));
                auto lx = x - widthAt * 0.85f + widthAt * 1.7f * lt;
                auto twinkle = 0.4f + 0.6f * (0.5f + 0.5f * sinf(loop * TAU * 9 + seed + k * 4 + l));
                drawCircle(Color(0xFFFFF3B0u).a(twinkle), h * 0.012f, Offset(lx, ly));
            }
        }
        // The star on top.
        auto tip = Offset(x, baseY - h * 0.1f - 2 * h * 0.25f - h * 0.42f);
        drawCircle(radialGradient({Color(0xFFFFE082u).a(0.55f), Transparent}, tip, h * 0.14f),
            h * 0.14f, tip);
        drawPath(starPath(tip, h * 0.06f, h * 0.025f), Color(0xFFFFD54Fu));
    }

    /** Wrapped presents with ribbons, at the foot of a tree [h] tall standing at [x]. */
    void presents(float x, float baseY, float h) {
        struct Box { float dx, side; uint32_t colour; };
        const Box boxes[] = {
            {-0.22f, 0.13f, 0xFFE53935u}, {0.02f, 0.1f, 0xFF43A047u},
            {0.2f, 0.12f, 0xFF1E88E5u}, {-0.06f, 0.08f, 0xFFFFC93Cu},
        };
        for (auto [dx, side, colour] : boxes) {
            auto s = h * side;
            auto left = x + h * dx - s / 2.f;
            auto top = baseY - s;
            drawRoundRect(Color(colour), Offset(left, top), Size(s, s), CornerRadius(s * 0.06f));
            auto ribbon = (((colour == 0xFFFFC93Cu)) ? Color(0xFFE53935u) : Color(0xFFFFF3E0u));
            drawRect(ribbon, Offset(left + s * 0.42f, top), Size(s * 0.16f, s));
            drawRect(ribbon, Offset(left, top + s * 0.42f), Size(s, s * 0.16f));
            drawCircle(ribbon, s * 0.12f, Offset(left + s * 0.38f, top));
            drawCircle(ribbon, s * 0.12f, Offset(left + s * 0.62f, top));
        }
    }

    /** A green wreath with a red bow, centred on [c]. */
    void wreath(Offset c, float r) {
        drawCircle(Color(0xFF1B5E20u), r, c, Stroke(r * 0.55f));
        for (int k = 0; k < 6; k++) {
            auto a = k * TAU / 6;
            drawCircle(Color(0xFFE53935u), r * 0.13f, Offset(c.x + cosf(a) * r, c.y + sinf(a) * r));
        }
        triangle(Offset(c.x, c.y + r * 0.9f), Offset(c.x - r * 0.5f, c.y + r * 0.6f), Offset(c.x - r * 0.5f, c.y + r * 1.2f), Color(0xFFC62828u));
        triangle(Offset(c.x, c.y + r * 0.9f), Offset(c.x + r * 0.5f, c.y + r * 0.6f), Offset(c.x + r * 0.5f, c.y + r * 1.2f), Color(0xFFC62828u));
    }

    /** Soft puffs of smoke rising and spreading from a chimney at [top]. */
    void chimneySmoke(Offset top, float w, float loop) {
        for (int k = 0; k < 5; k++) {
            auto p = (loop * 6 + k / 5.f) % Mod{1.f};
            auto c = Offset(top.x + w * 0.2f * p + sinf(p * TAU) * w * 0.05f, top.y - w * 0.9f * p);
            drawCircle(Color(0xFFDDE4EEu).a(0.45f * (1.f - p)), w * (0.06f + 0.12f * p), c);
        }
    }

    /** A snowman with a top hat, a scarf, a carrot nose and stick arms. */
    void snowman(float x, float baseY, float h) {
        auto white = Color(0xFFF7FAFFu);
        auto shade = Color(0xFFCCD8E8u);
        auto r1 = h * 0.26f;
        auto r2 = h * 0.19f;
        auto r3 = h * 0.14f;
        auto c1 = Offset(x, baseY - r1);
        auto c2 = Offset(x, c1.y - r1 - r2 * 0.75f);
        auto c3 = Offset(x, c2.y - r2 - r3 * 0.75f);
        auto stick = Color(0xFF5D4037u);
        drawLine(stick, Offset(x - r2 * 0.8f, c2.y), Offset(x - r2 * 2.0f, c2.y - r2 * 0.8f), h * 0.02f, Round);
        drawLine(stick, Offset(x + r2 * 0.8f, c2.y), Offset(x + r2 * 2.0f, c2.y - r2 * 0.6f), h * 0.02f, Round);
        for (auto [c, r] : {std::pair<Offset, float>{c1, r1}, {c2, r2}, {c3, r3}}) {
            drawCircle(shade, r, Offset(c.x + r * 0.06f, c.y + r * 0.06f));
            drawCircle(white, r, c);
        }
        // Coal buttons, eyes and the carrot nose.
        for (int k = 0; k < 3; k++) drawCircle(Color(0xFF263238u), h * 0.018f, Offset(x, c2.y - r2 * 0.45f + k * r2 * 0.45f));
        drawCircle(Color(0xFF263238u), h * 0.016f, Offset(x - r3 * 0.35f, c3.y - r3 * 0.2f));
        drawCircle(Color(0xFF263238u), h * 0.016f, Offset(x + r3 * 0.35f, c3.y - r3 * 0.2f));
        triangle(Offset(x, c3.y), Offset(x, c3.y + r3 * 0.22f), Offset(x + r3 * 0.85f, c3.y + r3 * 0.12f), Color(0xFFFF8F00u));
        // The scarf.
        drawRoundRect(Color(0xFFD32F2Fu), Offset(x - r3 * 1.05f, c3.y + r3 * 0.72f), Size(r3 * 2.1f, r3 * 0.32f), CornerRadius(r3 * 0.12f));
        drawRoundRect(Color(0xFFD32F2Fu), Offset(x + r3 * 0.35f, c3.y + r3 * 0.8f), Size(r3 * 0.34f, r3 * 1.0f), CornerRadius(r3 * 0.12f));
        // The top hat.
        auto hat = Color(0xFF212121u);
        drawRect(hat, Offset(x - r3 * 1.0f, c3.y - r3 * 0.9f), Size(r3 * 2.0f, r3 * 0.16f));
        drawRect(hat, Offset(x - r3 * 0.62f, c3.y - r3 * 1.8f), Size(r3 * 1.24f, r3 * 0.95f));
        drawRect(Color(0xFFD32F2Fu), Offset(x - r3 * 0.62f, c3.y - r3 * 1.05f), Size(r3 * 1.24f, r3 * 0.14f));
    }

    /** Santa's sleigh and reindeer, a silhouette crossing the sky once a loop (Rudolph's nose glowing). */
    void santaSleigh(float loop) {
        auto p = (loop * 1.5f) % Mod{1.5f};
        if (p > 1.f) return; // a while with no sleigh before it comes round again
        auto s = size.minDimension * 0.045f;
        auto x = -s * 14 + p * (size.width + s * 20);
        auto y = size.height * 0.16f + sinf(p * TAU * 2) * s * 0.6f;
        auto ink = Color(0xFF0B1630u).a(0.85f);
        // The sleigh, with Santa and his sack.
        Path sleigh;
            sleigh.moveTo(x - s * 2.2f, y - s * 0.2f);
            sleigh.lineTo(x + s * 0.6f, y - s * 0.2f);
            sleigh.quadraticTo(x + s * 1.2f, y - s * 0.2f, x + s * 1.3f, y - s * 1.0f);
            sleigh.lineTo(x + s * 1.6f, y - s * 1.0f);
            sleigh.lineTo(x + s * 1.4f, y + s * 0.4f);
            sleigh.lineTo(x - s * 2.0f, y + s * 0.4f);
            sleigh.close();
        drawPath(sleigh, ink);
        drawLine(ink, Offset(x - s * 2.6f, y + s * 0.7f), Offset(x + s * 1.8f, y + s * 0.7f), s * 0.12f, Round);
        drawCircle(ink, s * 0.55f, Offset(x - s * 0.4f, y - s * 0.75f));   // Santa
        drawCircle(ink, s * 0.32f, Offset(x - s * 0.25f, y - s * 1.45f));  // his head
        drawCircle(ink, s * 0.7f, Offset(x - s * 1.6f, y - s * 0.75f));    // the sack
        // Three pairs of reindeer ahead, joined by the reins; the leader is Rudolph.
        for (int k = 0; k < 3; k++) {
            auto rx = x + s * (3.4f + k * 2.4f);
            auto ry = y - s * 0.4f + sinf(loop * TAU * 12 + k) * s * 0.15f;
            drawLine(ink, Offset(x + s * 1.4f, y - s * 0.3f), Offset(rx, ry), s * 0.06f);
            drawOval(ink, Offset(rx - s * 0.9f, ry - s * 0.3f), Size(s * 1.8f, s * 0.6f));       // body
            drawCircle(ink, s * 0.28f, Offset(rx + s * 1.0f, ry - s * 0.55f));                  // head
            drawLine(ink, Offset(rx - s * 0.6f, ry + s * 0.2f), Offset(rx - s * 0.9f, ry + s * 0.7f), s * 0.1f);
            drawLine(ink, Offset(rx + s * 0.6f, ry + s * 0.2f), Offset(rx + s * 0.9f, ry + s * 0.7f), s * 0.1f);
            drawLine(ink, Offset(rx + s * 0.9f, ry - s * 0.8f), Offset(rx + s * 0.7f, ry - s * 1.25f), s * 0.08f); // antler
            drawLine(ink, Offset(rx + s * 1.1f, ry - s * 0.8f), Offset(rx + s * 1.3f, ry - s * 1.25f), s * 0.08f);
            if (k == 2) {
                auto nose = Offset(rx + s * 1.28f, ry - s * 0.5f);
                drawCircle(radialGradient({Color(0xFFFF5252u).a(0.6f), Transparent}, nose, s * 0.6f),
                    s * 0.6f, nose);
                drawCircle(Color(0xFFFF1744u), s * 0.12f, nose);
            }
        }
    }

    void decor(int kind, Color tint, float sway, float loop) {
        switch (kind) {
        case BPDecorPanes:
            pane(0.18f + 0.30f * sway, 0.22f, 0.55f, 0.20f, -9.f, 0.07f, tint);
            pane(0.85f - 0.40f * sway, 0.48f, 0.70f, 0.16f, 6.f, 0.05f, tint);
            pane(0.30f + 0.25f * sway, 0.78f, 0.60f, 0.22f, -4.f, 0.06f, tint);
            break;
        case BPDecorOrbs: orbs(loop, tint); break;
        case BPDecorGrid: grid(loop, tint); break;
        case BPDecorRibbons: ribbons(loop, tint); break;
        case BPDecorFlakes: flakes(loop, tint); break;
        case BPDecorFireworks: fireworks(loop, tint); break;
        case BPDecorLanterns: lanterns(loop, tint); break;
        case BPDecorHearts: hearts(loop, tint); break;
        case BPDecorClovers: clovers(loop, tint); break;
        case BPDecorEggs: eggs(loop, tint); break;
        case BPDecorBats: bats(loop, tint); break;
        case BPDecorLeaves: leaves(loop, tint); break;
        case BPDecorLights: lights(loop, tint); break;
        case BPDecorLamps: lamps(loop, tint); break;
        }
    }
};

std::vector<float> &fresh() {
    static thread_local std::vector<float> list;
    list.clear();
    return list;
}

}  // namespace

const float *BPDecorFrame(int decor, float r, float g, float b, float sway, float loop, float width, float height, float dp, int *count) {
    std::vector<float> &list = fresh();
    Color tint(0xFFFFFFFFu);
    tint.r = r; tint.g = g; tint.b = b;
    Scene(list, width, height, dp).decor(decor, tint, sway, loop);
    *count = (int)list.size();
    return list.data();
}

const float *BPLookPicture(int decor, uint32_t tint, uint32_t skyTop, uint32_t skyMid, uint32_t skyLow, uint32_t panelLight,
                           uint32_t panelDark, uint32_t panelEdge, uint32_t panelFill, uint32_t glow, int scanlines,
                           float width, float height, float dp, int *count) {
    std::vector<float> &list = fresh();
    Scene s(list, width, height, dp);
    const Offset origin(0, 0);
    const Size size = s.size;
    const float middle = size.height * 0.55f;
    s.drawRect(verticalGradient({Color(skyTop), Color(skyMid)}, 0, middle), origin, Size(size.width, middle));
    s.drawRect(verticalGradient({Color(skyMid), Color(skyLow)}, middle, size.height), Offset(0, middle), Size(size.width, size.height - middle));
    s.decor(decor, Color(tint), 0.5f, 0.37f);  // early in each loop, with fireworks mid-burst
    const Offset c(size.width / 2, size.height * 0.48f);
    s.drawCircle(radialGradient({Color(glow).a(0.3f), Transparent}, c, size.width * 0.32f), size.width * 0.32f, c);
    // Three cases: the middle one large, the others smaller and to either side.
    for (auto [offset, scale] : pairs{{-1.f, 0.62f}, {1.f, 0.62f}, {0.f, 1.f}}) {
        const float side = size.height * 0.42f * scale;
        const float cx = c.x + offset * size.height * 0.42f * 0.95f;
        const Offset at(cx - side / 2, c.y - side / 2);
        const CornerRadius r(side * 0.09f);
        if (offset == 0) {
            s.drawRoundRect(Color(glow).a(0.45f), Offset(at.x - s.px(8), at.y - s.px(8)), Size(side + s.px(16), side + s.px(16)),
                            CornerRadius(side * 0.14f));
        }
        s.drawRoundRect(Color(panelEdge), at, Size(side, side), r);
        s.drawRoundRect(Color(panelLight), at, Size(side * 0.97f, side * 0.97f), r);
        s.drawRoundRect(linearGradient({Color(panelFill), Color(panelDark)}, at, Offset(at.x + side, at.y + side)),
                        Offset(at.x + side * 0.03f, at.y + side * 0.03f), Size(side * 0.94f, side * 0.94f), r);
        // Where the box art would be.
        s.drawRoundRect(verticalGradient({Color(skyMid), Color(skyTop)}, at.y, at.y + side),
                        Offset(at.x + side * 0.1f, at.y + side * 0.1f), Size(side * 0.8f, side * 0.8f), CornerRadius(side * 0.04f));
    }
    if (scanlines) for (float y = 0; y < size.height; y += s.px(3)) s.drawRect(Black.a(0.10f), Offset(0, y), Size(size.width, 1));
    *count = (int)list.size();
    return list.data();
}
