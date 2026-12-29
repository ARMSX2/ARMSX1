// The music for each Big Picture look: the same small synthesizer and tunes as Android's BigPictureSynth.kt and
// BigPictureSongs.kt, rendered into one seamless loop, so no audio files ship with the app. Every look plays a real
// melody over a string pad, organ or drone; most play twice, the second time with a harmony line.
// The melodies of the holidays are long out of copyright; the other tunes were written for the app.
#include "BigPictureArt.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace {

const int RATE = 24000;
const double PI = 3.14159265358979323846;

enum class Wave { NONE, SINE, TRIANGLE, SQUARE, SAW, ORGAN, FLUTE, CLARINET, BELL, PLUCK, SYNTH, STRINGS };
enum class Drum { KICK, SNARE, CLAP, HAT, SHAKER, SLEIGH, WOOD, TABLA, TAMB, RIM, GONG };

/// One piece of music. `chords` is one chord name per bar. A beat is 4 steps, or 3 when `triplet` (6/8 and jigs); a bar
/// is `beats` beats. Patterns are one bar long, one character per step: 'x' a hit, 'o' a soft hit (a high stroke for
/// tabla), '.' nothing; in `bassPattern` 'R' is the chord's root, 'F' its fifth, 'O' its octave. A tune is
/// "pitch:steps" tokens ("E5:4", "C#4:2", "r:4" for a rest).
struct Style {
    int root = 60;
    std::string chords;
    int bpm = 100;
    bool triplet = false;
    int beats = 4;
    std::string tune;
    bool repeatTune = true;
    bool harmony = true;
    Wave lead = Wave::SYNTH;
    float bright = 0.5f;
    float vibrato = 0;
    Wave bass = Wave::NONE;
    std::string bassPattern = "R...............";
    Wave pad = Wave::NONE;
    Wave arp = Wave::NONE;
    int arpEvery = 2;
    std::vector<std::pair<Drum, std::string>> drums;
    bool drone = false;
    float echo = 0.25f;
    int seed = 1;
};

/// Kotlin's Random(seed), so the noise in each instrument is the same as on Android.
class Random {
    uint32_t x, y, z = 0, w = 0, v, addend;
public:
    explicit Random(int32_t seed) : x((uint32_t)seed), y((uint32_t)(seed >> 31)), v(~x), addend((x << 10) ^ (y >> 4)) {
        for (int i = 0; i < 64; i++) next();
    }
    uint32_t next() {
        uint32_t t = x;
        t ^= t >> 2;
        x = y; y = z; z = w;
        const uint32_t v0 = v;
        w = v0;
        t = (t ^ (t << 1)) ^ v0 ^ (v0 << 4);
        v = t;
        addend += 362437;
        return t + addend;
    }
    float nextFloat() { return (float)(next() >> 8) / (float)(1 << 24); }
    double nextDouble() {
        const int64_t high = next() >> 6;
        const int64_t low = next() >> 5;
        return (double)((high << 27) + low) / (double)(1LL << 53);
    }
};

int mod(int a, int b) { return ((a % b) + b) % b; }
int rounded(double v) { return (int)floor(v + 0.5); }
float fsin(float v) { return (float)sin((double)v); }
float fexp(float v) { return (float)exp((double)v); }

int pitchClass(char c) {
    switch (c) { case 'C': return 0; case 'D': return 2; case 'E': return 4; case 'F': return 5; case 'G': return 7;
                 case 'A': return 9; case 'B': return 11; default: return -1; }
}

/// "C#5" to a MIDI note; -1 for a rest ("r").
int parsePitch(const std::string &name) {
    const int pc = name.empty() ? -1 : pitchClass(name[0]);
    if (pc < 0) return -1;
    size_t i = 1;
    int accidental = 0;
    for (; i < name.size() && (name[i] == '#' || name[i] == 'b'); i++) accidental += name[i] == '#' ? 1 : -1;
    return (atoi(name.c_str() + i) + 1) * 12 + pc + accidental;
}

/// "F#m7" to its notes, the root in the octave from `root` up.
std::vector<int> parseChord(const std::string &name, int root) {
    int pc = std::max(0, pitchClass(name[0]));
    size_t i = 1;
    if (i < name.size() && (name[i] == '#' || name[i] == 'b')) { pc += name[i] == '#' ? 1 : -1; i++; }
    const std::string quality = name.substr(i);
    const int base = root + mod(pc - root, 12);
    std::vector<int> notes = {base, base + (quality.rfind("m", 0) == 0 ? 3 : 4), base + 7};
    if (!quality.empty() && quality.back() == '7') notes.push_back(base + 10);
    return notes;
}

std::vector<std::string> words(const std::string &text) {
    std::istringstream in(text);
    std::vector<std::string> out;
    for (std::string word; in >> word;) out.push_back(word);
    return out;
}

/// A feedback echo that wraps round the loop, as it will when the loop repeats.
void echo(std::vector<float> &buf, int delay, float feedback) {
    const int n = (int)buf.size();
    if (feedback <= 0 || delay <= 0 || delay >= n) return;
    std::vector<float> wet = buf;
    for (int pass = 0; pass < 3; pass++) {
        for (int i = 0; i < n; i++) wet[i] = buf[i] + feedback * wet[i >= delay ? i - delay : i - delay + n];
    }
    for (int i = 0; i < n; i++) buf[i] = buf[i] + (wet[i] - buf[i]) * 0.6f;
}

class Song {
    const Style s;
    Random rnd;
    const int stepsPerBeat, stepsPerBar;
    std::vector<std::vector<int>> chordList;
    int bars = 0, length = 0;
    double sps = 0;
    std::vector<float> tonal, drums;

public:
    explicit Song(const Style &style)
        : s(style), rnd(style.seed), stepsPerBeat(style.triplet ? 3 : 4), stepsPerBar(stepsPerBeat * style.beats) {
        for (const std::string &name : words(s.chords)) chordList.push_back(parseChord(name, s.root));
        bars = (int)chordList.size() * (s.repeatTune ? 2 : 1);
        sps = RATE * 60.0 / s.bpm / stepsPerBeat;
        length = rounded(bars * stepsPerBar * sps);
        tonal.assign(length, 0);
        drums.assign(length, 0);
    }

    std::vector<int16_t> render() {
        for (int bar = 0; bar < bars; bar++) {
            pad(bar);
            bass(bar);
            arp(bar);
            drone(bar);
            drumBar(bar);
        }
        playTune();
        echo(tonal, samples(stepsPerBeat * 0.75), s.echo);
        float peak = 0;
        for (int i = 0; i < length; i++) {
            tonal[i] += drums[i];
            peak = std::max(peak, fabsf(tonal[i]));
        }
        const float scale = peak > 0 ? 0.82f / peak : 0;
        std::vector<int16_t> out(length);
        for (int i = 0; i < length; i++) out[i] = (int16_t)std::min(32767, std::max(-32767, rounded(tonal[i] * scale * 32767.f)));
        return out;
    }

private:
    int at(double step) const { return mod(rounded(step * sps), length); }
    int samples(double steps) const { return std::max(1, rounded(steps * sps)); }
    const std::vector<int> &chord(int bar) const { return chordList[bar % chordList.size()]; }

    // --- Accompaniment ---

    void pad(int bar) {
        if (s.pad == Wave::NONE) return;
        for (int p : chord(bar)) note(at(bar * stepsPerBar), samples(stepsPerBar), s.root + mod(p - s.root, 12), 0.045f, s.pad, 0.35f, 0.6f);
    }

    void bass(int bar) {
        if (s.bass == Wave::NONE) return;
        const std::vector<int> &c = chord(bar);
        const int root = s.root - 12 + mod(c[0] - s.root, 12), fifth = c[2] - c[0];
        const std::string &pattern = s.bassPattern;
        for (int st = 0; st < stepsPerBar && st < (int)pattern.size(); st++) {
            int pitch;
            switch (pattern[st]) {
            case 'R': pitch = root; break;
            case 'F': pitch = root + fifth; break;
            case 'O': pitch = root + 12; break;
            default: continue;
            }
            int next = st + 1;
            while (next < stepsPerBar && next < (int)pattern.size() && pattern[next] == '.') next++;
            note(at(bar * stepsPerBar + st), samples((next - st) * 0.9), pitch, 0.2f, s.bass);
        }
    }

    void arp(int bar) {
        if (s.arp == Wave::NONE) return;
        std::vector<int> tones;
        for (int p : chord(bar)) tones.push_back(s.root + 12 + mod(p - s.root, 12));
        std::sort(tones.begin(), tones.end());
        tones.push_back(tones[0] + 12);
        int k = 0;
        for (int st = 0; st < stepsPerBar; st += s.arpEvery) {
            note(at(bar * stepsPerBar + st), samples(s.arpEvery * 0.9), tones[k++ % tones.size()], 0.055f, s.arp);
        }
    }

    /// A tanpura-like cycle of plucked fifth and roots, one string per beat.
    void drone(int bar) {
        if (!s.drone) return;
        const int strings[4] = {s.root - 5, s.root, s.root, s.root - 12};
        for (int beat = 0; beat < s.beats; beat++) {
            note(at(bar * stepsPerBar + beat * stepsPerBeat), samples(stepsPerBeat * 4.0), strings[beat], 0.05f, Wave::PLUCK, -1, -1, 0, 0.7f);
        }
    }

    void drumBar(int bar) {
        for (const auto &[drum, pattern] : s.drums) {
            if (drum == Drum::GONG && bar % 8 != 0) continue;
            for (int st = 0; st < stepsPerBar && st < (int)pattern.size(); st++) {
                if (pattern[st] != '.') hit(at(bar * stepsPerBar + st), drum, pattern[st] == 'x');
            }
        }
    }

    // --- Melody ---

    /// The tune, note by note from the first downbeat; a pickup goes at the end of the last bar. With `repeatTune` it
    /// plays twice, the second time with a harmony line under it.
    void playTune() {
        const std::vector<std::string> tokens = words(s.tune);
        for (int pass = 0; pass < (s.repeatTune ? 2 : 1); pass++) {
            int step = pass * (int)chordList.size() * stepsPerBar;
            for (const std::string &token : tokens) {
                const size_t colon = token.find(':');
                const int steps = atoi(token.c_str() + colon + 1), pitch = parsePitch(token.substr(0, colon));
                if (pitch >= 0) {
                    note(at(step), samples(steps * 0.95), pitch, 0.19f * (step % stepsPerBeat == 0 ? 1.f : 0.85f), s.lead, -1, -1, s.vibrato);
                    if (s.harmony && (pass == 1 || !s.repeatTune)) {
                        const int lower = harmonyBelow(pitch, step / stepsPerBar);
                        if (lower >= 0) note(at(step), samples(steps * 0.95), lower, 0.1f, s.lead, -1, -1, s.vibrato);
                    }
                }
                step += steps;
            }
        }
    }

    /// The chord tone a third to a sixth under `pitch`: a harmony that always fits the bar. -1 for none.
    int harmonyBelow(int pitch, int bar) const {
        for (int p = pitch - 3; p >= pitch - 9; p--) {
            for (int tone : chord(bar)) if (mod(tone, 12) == mod(p, 12)) return p;
        }
        return -1;
    }

    // --- Sound ---

    void note(int start, int count, int midi, float gain, Wave wave, float attack = -1, float release = -1, float vibrato = 0,
              float brightOverride = -1) {
        const double freq = 440.0 * pow(2.0, (midi - 69) / 12.0);
        const float bright = brightOverride >= 0 ? brightOverride : s.bright;
        float a = 0.004f, sustain = 0.6f, r = 0.12f, lpK = 0.08f + 0.8f * bright;
        switch (wave) {
        case Wave::FLUTE: a = 0.06f; sustain = 0.85f; break;
        case Wave::ORGAN: a = 0.02f; sustain = 0.85f; break;
        case Wave::CLARINET: a = 0.03f; sustain = 0.8f; lpK = 0.04f + 0.3f * bright; break;
        case Wave::SYNTH: a = 0.025f; sustain = 0.8f; r = 0.18f; lpK = 0.05f + 0.45f * bright; break;
        case Wave::STRINGS: a = 0.25f; sustain = 0.85f; r = 0.5f; lpK = 0.05f + 0.25f * bright; break;
        case Wave::SINE: a = 0.01f; r = 0.25f; break;
        case Wave::SAW: a = 0.01f; break;
        case Wave::PLUCK: sustain = 1; r = 0.08f; break;
        case Wave::BELL: sustain = 1; r = 0.6f; break;
        default: break;
        }
        if (attack >= 0) a = attack;
        if (release >= 0) r = release;
        lpK = std::min(1.f, std::max(0.02f, lpK));
        const float d = 0.18f;
        const int releaseSamples = std::max(1, (int)(r * RATE)), total = count + releaseSamples;
        auto envAt = [&](float t) {
            if (t < a) return t / a;
            if (t < a + d) return 1.f - (1.f - sustain) * (t - a) / d;
            return sustain;
        };
        const float offLevel = envAt(count / (float)RATE);
        std::vector<float> ring;
        if (wave == Wave::PLUCK) {
            ring.resize(std::max(2, rounded(RATE / freq)));
            for (float &v : ring) v = rnd.nextFloat() * 2.f - 1.f;
        }
        const float blend = 0.5f + 0.4f * bright, damp = std::min(0.994f + 0.005f * bright, 0.9995f);
        size_t ringIdx = 0;
        double phase = 0, modPhase = 0, phase2 = 0;
        float lp = 0;
        const float twoPi = (float)(2 * PI);
        for (int i = 0; i < total; i++) {
            const float t = i / (float)RATE;
            float env = i < count ? envAt(t) : offLevel * (1.f - (float)(i - count) / releaseSamples);
            if (wave == Wave::BELL) env *= fexp(-t * 2.4f);
            const double f = vibrato > 0 && t > 0.15f ? freq * (1.0 + vibrato * sin(2 * PI * 5.5 * t)) : freq;
            phase += f / RATE;
            if (phase >= 1) phase -= 1;
            const float p = (float)phase;
            float x = 0;
            switch (wave) {
            case Wave::SINE: x = fsin(twoPi * p); break;
            case Wave::TRIANGLE: x = 1.f - 4.f * fabsf(p - 0.5f); break;
            case Wave::SQUARE: case Wave::CLARINET: x = p < 0.5f ? 0.6f : -0.6f; break;
            case Wave::SAW: x = (2.f * p - 1.f) * 0.7f; break;
            // Two slightly detuned saws: a soft ensemble that swells in and sustains.
            // A warm lead: square and saw, a touch apart, so it sings rather than beeps.
            case Wave::STRINGS: case Wave::SYNTH: {
                phase2 += f * (wave == Wave::STRINGS ? 1.006 : 1.003) / RATE;
                if (phase2 >= 1) phase2 -= 1;
                const float q = (float)phase2;
                x = wave == Wave::STRINGS ? ((2.f * p - 1.f) + (2.f * q - 1.f)) * 0.4f : (p < 0.5f ? 0.5f : -0.5f) + (2.f * q - 1.f) * 0.45f;
                break;
            }
            case Wave::ORGAN: x = (fsin(twoPi * p) + 0.5f * fsin(2 * twoPi * p) + 0.3f * fsin(3 * twoPi * p)) * 0.55f; break;
            case Wave::FLUTE: x = fsin(twoPi * p) + 0.12f * fsin(2 * twoPi * p) + 0.03f * (rnd.nextFloat() - 0.5f); break;
            case Wave::BELL:
                modPhase += f * 3.5 / RATE;
                if (modPhase >= 1) modPhase -= 1;
                x = fsin(twoPi * p + 2.6f * fexp(-t * 5.f) * fsin(twoPi * (float)modPhase));
                break;
            case Wave::PLUCK: {
                const size_t next = (ringIdx + 1) % ring.size();
                const float out = ring[ringIdx];
                ring[ringIdx] = damp * (blend * ring[ringIdx] + (1.f - blend) * ring[next]);
                ringIdx = next;
                x = out * 0.8f;
                break;
            }
            case Wave::NONE: break;
            }
            if (wave == Wave::SQUARE || wave == Wave::SAW || wave == Wave::CLARINET || wave == Wave::STRINGS || wave == Wave::SYNTH) {
                lp += lpK * (x - lp);
                x = lp;
            }
            tonal[(start + i) % length] += x * env * gain;
        }
    }

    void hit(int start, Drum drum, bool accent) {
        float seconds = 0, base = 0;
        switch (drum) {
        case Drum::KICK: seconds = 0.3f; base = 0.5f; break;
        case Drum::SNARE: seconds = 0.2f; base = 0.28f; break;
        case Drum::CLAP: seconds = 0.2f; base = 0.3f; break;
        case Drum::HAT: seconds = 0.05f; base = 0.12f; break;
        case Drum::SHAKER: seconds = 0.08f; base = 0.1f; break;
        case Drum::SLEIGH: seconds = 0.14f; base = 0.14f; break;
        case Drum::WOOD: seconds = 0.08f; base = 0.22f; break;
        case Drum::TABLA: seconds = 0.35f; base = 0.35f; break;
        case Drum::TAMB: seconds = 0.16f; base = 0.14f; break;
        case Drum::RIM: seconds = 0.05f; base = 0.18f; break;
        case Drum::GONG: seconds = 4; base = 0.25f; break;
        }
        const float gain = base * (accent || drum == Drum::TABLA ? 1.f : 0.55f);
        const int n = (int)(seconds * RATE);
        const double twoPi = 2 * PI;
        double phase = 0;
        float lp = 0;
        double jingles[3];
        for (double &j : jingles) j = 2500.0 + rnd.nextDouble() * 2500.0;
        for (int i = 0; i < n; i++) {
            const float t = i / (float)RATE;
            const float noise = rnd.nextFloat() * 2.f - 1.f;
            lp += 0.35f * (noise - lp);
            const float hiss = noise - lp;
            float x = 0;
            switch (drum) {
            case Drum::KICK:
                phase += (45.0 + 75.0 * exp(-t * 30.0)) / RATE;
                x = (float)(sin(twoPi * phase) * exp(-t * 9.0));
                break;
            case Drum::SNARE: x = hiss * fexp(-t * 18.f) * 0.7f + (float)(sin(twoPi * 185 * t) * exp(-t * 25.0)) * 0.4f; break;
            case Drum::CLAP: {
                const float bursts = fexp(-fabsf(t) * 220.f) + fexp(-fabsf(t - 0.011f) * 220.f) + fexp(-fabsf(t - 0.022f) * 220.f);
                x = hiss * (bursts * 0.6f + fexp(-t * 14.f) * 0.45f);
                break;
            }
            case Drum::HAT: x = hiss * fexp(-t * 90.f); break;
            case Drum::SHAKER: x = hiss * std::min(1.f, t / 0.01f) * fexp(-t * 45.f); break;
            case Drum::SLEIGH: case Drum::TAMB: {
                double ring = 0;
                for (double j : jingles) ring += sin(twoPi * j * t);
                x = hiss * fexp(-t * (drum == Drum::SLEIGH ? 30.f : 22.f)) * 0.6f + (float)(ring * exp(-t * 24.0)) * 0.12f;
                break;
            }
            case Drum::WOOD: x = (float)(sin(twoPi * 820 * t) * exp(-t * 55.0) + 0.4 * sin(twoPi * 1400 * t) * exp(-t * 70.0)); break;
            case Drum::TABLA:
                if (accent) {
                    phase += (190.0 + 70.0 * exp(-t * 12.0)) / RATE;
                    x = (float)(sin(twoPi * phase) * exp(-t * 7.0));
                } else {
                    x = (float)(sin(twoPi * 620 * t) * exp(-t * 28.0) + 0.3 * sin(twoPi * 1240 * t) * exp(-t * 40.0));
                }
                break;
            case Drum::RIM: x = (float)(sin(twoPi * 1700 * t) * exp(-t * 90.0)) + noise * fexp(-t * 120.f) * 0.3f; break;
            case Drum::GONG: {
                const double partials[4] = {1.0, 2.1, 2.9, 4.3};
                double g = 0;
                for (int k = 0; k < 4; k++) g += sin(twoPi * 98.0 * partials[k] * t) * exp(-t * (0.7 + k * 0.4)) / (k + 1);
                x = (float)(g * std::min(1.0, t / 0.02));
                break;
            }
            }
            drums[(start + i) % length] += x * gain;
        }
    }
};

/// The song for a look, by its key; the first one for "steel" and anything unknown.
Style styleFor(const std::string &key) {
    Style s;
    if (key == "midnight") {
        // Late night: a breathy flute over Dorian chords and a slow, heartbeat kick.
        s.root = 57; s.chords = "Am D Am D G D Em Am"; s.bpm = 76;
        s.tune = "A4:6 C5:2 E5:8  F#5:4 E5:4 D5:4 A4:4  C5:6 D5:2 E5:4 G5:4  F#5:12 r:4 "
             "G5:6 F#5:2 E5:4 D5:4  F#5:4 A5:4 F#5:4 D5:4  E5:6 D5:2 B4:4 G4:4  A4:12 r:4";
        s.lead = Wave::FLUTE; s.vibrato = 0.004f; s.bass = Wave::SINE; s.bassPattern = "R.........F.....";
        s.pad = Wave::STRINGS; s.bright = 0.3f; s.drums = {{Drum::KICK, "x.........x....."}, {Drum::RIM, "........o......."}};
        s.echo = 0.35f; s.seed = 2;
    } else if (key == "neon") {
        // Synthwave: a singing synth hook, octave-pumping bass, arpeggios, four-on-the-floor.
        s.root = 52; s.chords = "Em C G D Em C G D"; s.bpm = 108;
        s.tune = "B4:2 E5:2 G5:2 B5:4 A5:2 G5:2 F#5:2  G5:6 E5:2 C5:8 "
             "D5:2 G5:2 B5:2 D6:4 C6:2 B5:2 A5:2  A5:6 F#5:2 D5:8 "
             "B4:2 E5:2 G5:2 B5:4 A5:2 G5:2 B5:2  C6:6 B5:2 G5:8  B5:4 A5:4 G5:4 B5:4  A5:12 F#5:4";
        s.lead = Wave::SYNTH; s.bright = 0.55f; s.vibrato = 0.003f; s.bass = Wave::SAW; s.bassPattern = "R.O.R.O.R.O.R.O.";
        s.arp = Wave::SQUARE; s.arpEvery = 2; s.pad = Wave::STRINGS;
        s.drums = {{Drum::KICK, "x...x...x...x..."}, {Drum::SNARE, "....x.......x..."}, {Drum::HAT, "..x...x...x...x."}};
        s.echo = 0.25f; s.seed = 3;
    } else if (key == "ember") {
        // Warm dusk: a mellow lead over a strummed feel and organ, a lazy shaker.
        s.root = 62; s.chords = "D C G D D C Am D"; s.bpm = 82;
        s.tune = "F#5:4 A5:4 D6:6 C6:2  E5:8 G5:4 E5:4  D5:6 B4:2 G4:4 B4:4  A4:12 r:4 "
             "F#5:4 A5:4 D6:4 E6:4  C6:6 B5:2 G5:4 E5:4  A5:6 G5:2 E5:4 C5:4  D5:12 r:4";
        s.lead = Wave::SYNTH; s.bright = 0.3f; s.vibrato = 0.004f; s.bass = Wave::TRIANGLE;
        s.bassPattern = "R.......F...R..."; s.pad = Wave::ORGAN;
        s.drums = {{Drum::KICK, "x.......x......."}, {Drum::SHAKER, "..o...o...o...o."}}; s.echo = 0.22f; s.seed = 4;
    } else if (key == "arctic") {
        // Snowy daylight: a gentle, open tune over strings, no drums.
        s.root = 65; s.chords = "F Bb Dm C F Bb C F"; s.bpm = 72;
        s.tune = "C5:4 F5:4 G5:4 A5:4  D6:8 C6:4 A5:4  A5:6 G5:2 F5:4 D5:4  G5:12 r:4 "
             "C5:4 F5:4 G5:4 A5:4  F6:8 D6:4 C6:4  A5:6 G5:2 E5:4 G5:4  F5:12 r:4";
        s.lead = Wave::SYNTH; s.bright = 0.2f; s.vibrato = 0.004f; s.bass = Wave::SINE; s.bassPattern = "R.......F.......";
        s.pad = Wave::STRINGS; s.echo = 0.4f; s.seed = 5;
    } else if (key == "newyear") {
        // Auld Lang Syne, at a party tempo with claps.
        s.root = 60; s.chords = "C G7 C F C G7 F C"; s.bpm = 100;
        s.tune = "C5:6 C5:2 C5:4 E5:4  D5:6 C5:2 D5:4 E5:4  C5:6 C5:2 E5:4 G5:4  A5:12 A5:4 "
             "G5:6 E5:2 E5:4 C5:4  D5:6 C5:2 D5:4 E5:4  C5:6 A4:2 A4:4 G4:4  C5:12 G4:4";
        s.lead = Wave::SYNTH; s.bright = 0.45f; s.vibrato = 0.003f; s.bass = Wave::SAW; s.bassPattern = "R...R...F...F...";
        s.pad = Wave::STRINGS;
        s.drums = {{Drum::KICK, "x...x...x...x..."}, {Drum::CLAP, "....x.......x..."}, {Drum::HAT, "..o...o...o...o."}};
        s.echo = 0.18f; s.seed = 6;
    } else if (key == "lunar") {
        // Lunar New Year: a pentatonic tune on a dizi-like flute, woodblock, a gong each round.
        s.root = 55; s.chords = "G Em C D G Em D G"; s.bpm = 100;
        s.tune = "D5:2 E5:2 G5:4 A5:4 G5:2 E5:2  E5:6 D5:2 B4:8  G4:2 A4:2 B4:4 D5:4 E5:4  D5:12 r:4 "
             "D5:2 E5:2 G5:4 A5:4 B5:2 A5:2  G5:6 E5:2 D5:8  E5:4 D5:4 B4:4 A4:4  G4:12 r:4";
        s.lead = Wave::FLUTE; s.vibrato = 0.006f; s.bass = Wave::TRIANGLE; s.bassPattern = "R.......F.......";
        s.pad = Wave::STRINGS; s.bright = 0.3f;
        s.drums = {{Drum::WOOD, "x..o..x...x.o..."}, {Drum::KICK, "x.......x......."}, {Drum::GONG, "x..............."}};
        s.echo = 0.2f; s.seed = 7;
    } else if (key == "valentine") {
        // Greensleeves, the old love song, on flute over strings.
        s.root = 57; s.chords = "Am C G Em Am E E Am C C G Em Am E Am Am"; s.bpm = 84; s.beats = 3;
        s.tune = "C5:8 D5:4  E5:6 F5:2 E5:4  D5:8 B4:4  G4:6 A4:2 B4:4  C5:8 A4:4  A4:6 G#4:2 A4:4 "
             "B4:8 G#4:4  E4:8 A4:4  C5:8 D5:4  E5:6 F5:2 E5:4  D5:8 B4:4  G4:6 A4:2 B4:4 "
             "C5:6 B4:2 A4:4  G#4:6 F#4:2 G#4:4  A4:12  r:8 A4:4";
        s.repeatTune = false; s.lead = Wave::FLUTE; s.vibrato = 0.005f; s.bright = 0.3f; s.bass = Wave::SINE;
        s.bassPattern = "R.......F..."; s.pad = Wave::STRINGS; s.echo = 0.25f; s.seed = 8;
    } else if (key == "stpatrick") {
        // The Irish Washerwoman, a jig on tin whistle with a bodhrán-like beat.
        s.root = 55; s.chords = "G G D7 D7 G G D7 G"; s.bpm = 104; s.triplet = true; s.beats = 2;
        s.tune = "B5:1 G5:1 G5:1 D5:1 G5:1 G5:1  B5:1 G5:1 B5:1 D6:1 C6:1 B5:1 "
             "C6:1 A5:1 A5:1 E5:1 A5:1 A5:1  C6:1 A5:1 C6:1 E6:1 D6:1 C6:1 "
             "B5:1 G5:1 G5:1 D5:1 G5:1 G5:1  B5:1 G5:1 B5:1 D6:1 C6:1 B5:1 "
             "C6:1 B5:1 C6:1 A5:1 D6:1 C6:1  B5:1 G5:1 G5:1 G5:1 D6:1 C6:1";
        s.lead = Wave::FLUTE; s.vibrato = 0.003f; s.harmony = false; s.bass = Wave::TRIANGLE; s.bassPattern = "R..F..";
        s.pad = Wave::STRINGS; s.bright = 0.3f; s.drums = {{Drum::KICK, "x..o.."}, {Drum::SHAKER, "..o..o"}}; s.echo = 0.1f;
        s.seed = 9;
    } else if (key == "easter") {
        // Spring: Grieg's "Morning" on flute over strings.
        s.root = 60; s.chords = "C C G C F C C G"; s.bpm = 66; s.triplet = true; s.beats = 2;
        s.tune = "G5:2 E5:1 D5:2 C5:1  D5:2 E5:1 G5:2 E5:1  D5:2 C5:1 D5:1 E5:1 D5:1  E5:2 G5:1 E5:2 G5:1 "
             "A5:2 E5:1 A5:2 G5:1  E5:2 D5:1 C5:3  G4:2 E4:1 D4:2 C4:1  D4:2 E4:1 C4:3";
        s.lead = Wave::FLUTE; s.vibrato = 0.004f; s.bass = Wave::SINE; s.bassPattern = "R....."; s.pad = Wave::STRINGS;
        s.bright = 0.3f; s.echo = 0.25f; s.seed = 10;
    } else if (key == "halloween") {
        // In the Hall of the Mountain King on a spooky organ, then again a fifth higher.
        s.root = 57; s.chords = "Am E Am C Em B Em G"; s.bpm = 104;
        s.tune = "A3:2 B3:2 C4:2 D4:2 E4:2 C4:2 E4:4  D#4:2 B3:2 D#4:4 D4:2 A#3:2 D4:4 "
             "A3:2 B3:2 C4:2 D4:2 E4:2 C4:2 E4:2 A4:2  G4:2 E4:2 C4:2 E4:2 G4:8 "
             "E4:2 F#4:2 G4:2 A4:2 B4:2 G4:2 B4:4  A#4:2 F#4:2 A#4:4 A4:2 F4:2 A4:4 "
             "E4:2 F#4:2 G4:2 A4:2 B4:2 G4:2 B4:2 E5:2  D5:2 B4:2 G4:2 B4:2 D5:8";
        s.lead = Wave::ORGAN; s.vibrato = 0.006f; s.harmony = false; s.bass = Wave::SQUARE; s.bright = 0.3f;
        s.bassPattern = "R.R.R.R.R.R.R.R."; s.pad = Wave::ORGAN;
        s.drums = {{Drum::KICK, "x.......x......."}, {Drum::SNARE, "....x.......x..."}}; s.echo = 0.3f; s.seed = 11;
    } else if (key == "harvest") {
        // Harvest: a fiddle-like lead with a country lilt, shaker and a stomping kick.
        s.root = 57; s.chords = "A D A E F#m D E A"; s.bpm = 86;
        s.tune = "E5:4 A5:4 C#6:4 B5:2 A5:2  F#5:8 A5:4 F#5:4  E5:4 C#5:4 E5:4 A5:4  G#5:12 r:4 "
             "A5:4 F#5:4 C#6:6 B5:2  A5:4 F#5:4 D5:4 F#5:4  E5:6 F#5:2 G#5:4 B5:4  A5:12 r:4";
        s.lead = Wave::SYNTH; s.bright = 0.35f; s.vibrato = 0.005f; s.bass = Wave::TRIANGLE;
        s.bassPattern = "R...F...R...F..."; s.pad = Wave::STRINGS;
        s.drums = {{Drum::SHAKER, "x.o.x.o.x.o.x.o."}, {Drum::KICK, "x.......x......."}}; s.echo = 0.15f; s.seed = 12;
    } else if (key == "diwali") {
        // Diwali: a bansuri-like flute in raga Yaman over a tanpura drone, with tabla.
        s.root = 60; s.chords = "C C D C C C G C"; s.bpm = 90;
        s.tune = "B4:4 D5:4 E5:8  F#5:4 E5:2 D5:2 E5:8  F#5:4 A5:4 B5:4 A5:4  G5:6 F#5:2 E5:8 "
             "E5:4 F#5:4 A5:4 B5:4  C6:8 B5:4 A5:4  B5:4 A5:4 F#5:4 D5:4  E5:4 D5:4 C5:8";
        s.lead = Wave::FLUTE; s.vibrato = 0.007f; s.harmony = false; s.drone = true; s.pad = Wave::STRINGS; s.bright = 0.25f;
        s.drums = {{Drum::TABLA, "x..o.ox.x..o.o.."}}; s.echo = 0.22f; s.seed = 13;
    } else if (key == "christmas") {
        // Jingle Bells on a bright, warm lead, with sleigh bells.
        s.root = 60; s.chords = "C C C C F C D7 G C C C C F C G7 C"; s.bpm = 120;
        s.tune = "E5:4 E5:4 E5:8  E5:4 E5:4 E5:8  E5:4 G5:4 C5:6 D5:2  E5:16 "
             "F5:4 F5:4 F5:6 F5:2  F5:4 E5:4 E5:4 E5:2 E5:2  E5:4 D5:4 D5:4 E5:4  D5:8 G5:8 "
             "E5:4 E5:4 E5:8  E5:4 E5:4 E5:8  E5:4 G5:4 C5:6 D5:2  E5:16 "
             "F5:4 F5:4 F5:6 F5:2  F5:4 E5:4 E5:4 E5:2 E5:2  G5:4 G5:4 F5:4 D5:4  C5:16";
        s.repeatTune = false; s.lead = Wave::SYNTH; s.bright = 0.45f; s.vibrato = 0.003f; s.bass = Wave::TRIANGLE;
        s.bassPattern = "R...F...R...F..."; s.pad = Wave::STRINGS;
        s.drums = {{Drum::SLEIGH, "x.o.x.o.x.o.x.o."}, {Drum::KICK, "x.......x......."}}; s.echo = 0.18f; s.seed = 15;
    } else {
        // Steel, and anything unknown: a dreamy Lydian tune on a soft synth over strings.
        s.root = 60; s.chords = "C D Am G C D G C"; s.bpm = 84;
        s.tune = "E5:4 G5:4 B5:6 A5:2  F#5:8 A5:4 D5:4  E5:6 C5:2 A4:4 C5:4  B4:8 D5:8 "
             "E5:4 G5:4 C6:6 B5:2  A5:4 F#5:4 A5:4 D6:4  B5:6 A5:2 G5:4 D5:4  E5:12 r:4";
        s.lead = Wave::SYNTH; s.bright = 0.3f; s.vibrato = 0.004f; s.bass = Wave::SINE; s.bassPattern = "R.......F.......";
        s.pad = Wave::STRINGS; s.drums = {{Drum::RIM, "........o......."}}; s.echo = 0.3f; s.seed = 1;
    }
    return s;
}

}  // namespace

int16_t *BPRenderMusic(const char *look, int *samples) {
    const std::vector<int16_t> loop = Song(styleFor(look)).render();
    *samples = (int)loop.size();
    int16_t *out = (int16_t *)malloc(loop.size() * sizeof(int16_t));
    if (out) memcpy(out, loop.data(), loop.size() * sizeof(int16_t));
    return out;
}

void BPFreeMusic(int16_t *music) { free(music); }
