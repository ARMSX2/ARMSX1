package com.armsx2.ui.bigpicture

import com.armsx2.ui.bigpicture.BigPictureSynth.Drum
import com.armsx2.ui.bigpicture.BigPictureSynth.Style
import com.armsx2.ui.bigpicture.BigPictureSynth.Wave

/**
 * The music for each Big Picture look, keyed by [Look.key]. Every look plays a real melody, carried
 * by a sustained voice (a soft synth lead, flute, clarinet or organ) over a string pad, not bells.
 * Eight-bar tunes play twice, the second time with a harmony line, then the loop starts over.
 *
 * Holidays with a melody everyone knows that is long out of copyright play it: Jingle Bells (1857),
 * In the Hall of the Mountain King (Grieg, 1875), Auld Lang Syne (traditional), Greensleeves
 * (traditional), The Irish Washerwoman (traditional jig) and Grieg's "Morning Mood" (1875) for
 * spring. The other looks have original tunes written for them, each in a style of its own: a
 * pentatonic dizi-like flute for Lunar New Year, a bansuri over a tanpura drone with tabla for
 * Diwali (in raga Yaman), a klezmer clarinet in the freygish mode for Hanukkah, and so on.
 */
internal object BigPictureSongs {
    fun style(key: String): Style = when (key) {
        // Late night: a breathy flute over Dorian chords and a slow, heartbeat kick.
        "midnight" -> Style(
            root = 57, chords = "Am D Am D G D Em Am", bpm = 76,
            tune = "A4:6 C5:2 E5:8  F#5:4 E5:4 D5:4 A4:4  C5:6 D5:2 E5:4 G5:4  F#5:12 r:4 " +
                "G5:6 F#5:2 E5:4 D5:4  F#5:4 A5:4 F#5:4 D5:4  E5:6 D5:2 B4:4 G4:4  A4:12 r:4",
            lead = Wave.FLUTE, vibrato = 0.004f, density = 0f,
            bass = Wave.SINE, bassPattern = "R.........F.....", pad = Wave.STRINGS, bright = 0.3f,
            drums = mapOf(Drum.KICK to "x.........x.....", Drum.RIM to "........o......."),
            echo = 0.35f, seed = 2,
        )
        // Synthwave: a singing synth hook, octave-pumping bass, arpeggios, four-on-the-floor.
        "neon" -> Style(
            root = 52, chords = "Em C G D Em C G D", bpm = 108,
            tune = "B4:2 E5:2 G5:2 B5:4 A5:2 G5:2 F#5:2  G5:6 E5:2 C5:8 " +
                "D5:2 G5:2 B5:2 D6:4 C6:2 B5:2 A5:2  A5:6 F#5:2 D5:8 " +
                "B4:2 E5:2 G5:2 B5:4 A5:2 G5:2 B5:2  C6:6 B5:2 G5:8  B5:4 A5:4 G5:4 B5:4  A5:12 F#5:4",
            lead = Wave.SYNTH, bright = 0.55f, vibrato = 0.003f, density = 0f,
            bass = Wave.SAW, bassPattern = "R.O.R.O.R.O.R.O.", arp = Wave.SQUARE, arpEvery = 2, pad = Wave.STRINGS,
            drums = mapOf(
                Drum.KICK to "x...x...x...x...", Drum.SNARE to "....x.......x...", Drum.HAT to "..x...x...x...x.",
            ),
            echo = 0.25f, seed = 3,
        )
        // Warm dusk: a mellow lead over a strummed feel and organ, a lazy shaker.
        "ember" -> Style(
            root = 62, chords = "D C G D D C Am D", bpm = 82,
            tune = "F#5:4 A5:4 D6:6 C6:2  E5:8 G5:4 E5:4  D5:6 B4:2 G4:4 B4:4  A4:12 r:4 " +
                "F#5:4 A5:4 D6:4 E6:4  C6:6 B5:2 G5:4 E5:4  A5:6 G5:2 E5:4 C5:4  D5:12 r:4",
            lead = Wave.SYNTH, bright = 0.3f, vibrato = 0.004f, density = 0f,
            bass = Wave.TRIANGLE, bassPattern = "R.......F...R...", pad = Wave.ORGAN,
            drums = mapOf(Drum.KICK to "x.......x.......", Drum.SHAKER to "..o...o...o...o."),
            echo = 0.22f, seed = 4,
        )
        // Snowy daylight: a gentle, open tune over strings, no drums.
        "arctic" -> Style(
            root = 65, chords = "F Bb Dm C F Bb C F", bpm = 72,
            tune = "C5:4 F5:4 G5:4 A5:4  D6:8 C6:4 A5:4  A5:6 G5:2 F5:4 D5:4  G5:12 r:4 " +
                "C5:4 F5:4 G5:4 A5:4  F6:8 D6:4 C6:4  A5:6 G5:2 E5:4 G5:4  F5:12 r:4",
            lead = Wave.SYNTH, bright = 0.2f, vibrato = 0.004f, density = 0f,
            bass = Wave.SINE, bassPattern = "R.......F.......", pad = Wave.STRINGS,
            echo = 0.4f, seed = 5,
        )
        // Auld Lang Syne, at a party tempo with claps.
        "newyear" -> Style(
            root = 60, chords = "C G7 C F C G7 F C", bpm = 100,
            tune = "C5:6 C5:2 C5:4 E5:4  D5:6 C5:2 D5:4 E5:4  C5:6 C5:2 E5:4 G5:4  A5:12 A5:4 " +
                "G5:6 E5:2 E5:4 C5:4  D5:6 C5:2 D5:4 E5:4  C5:6 A4:2 A4:4 G4:4  C5:12 G4:4",
            lead = Wave.SYNTH, bright = 0.45f, vibrato = 0.003f, density = 0f,
            bass = Wave.SAW, bassPattern = "R...R...F...F...", pad = Wave.STRINGS,
            drums = mapOf(
                Drum.KICK to "x...x...x...x...", Drum.CLAP to "....x.......x...", Drum.HAT to "..o...o...o...o.",
            ),
            echo = 0.18f, seed = 6,
        )
        // Lunar New Year: a pentatonic tune on a dizi-like flute, woodblock, a gong each round.
        "lunar" -> Style(
            root = 55, chords = "G Em C D G Em D G", bpm = 100,
            tune = "D5:2 E5:2 G5:4 A5:4 G5:2 E5:2  E5:6 D5:2 B4:8  G4:2 A4:2 B4:4 D5:4 E5:4  D5:12 r:4 " +
                "D5:2 E5:2 G5:4 A5:4 B5:2 A5:2  G5:6 E5:2 D5:8  E5:4 D5:4 B4:4 A4:4  G4:12 r:4",
            lead = Wave.FLUTE, vibrato = 0.006f, density = 0f,
            bass = Wave.TRIANGLE, bassPattern = "R.......F.......", pad = Wave.STRINGS, bright = 0.3f,
            drums = mapOf(
                Drum.WOOD to "x..o..x...x.o...", Drum.KICK to "x.......x.......", Drum.GONG to "x...............",
            ),
            echo = 0.2f, seed = 7,
        )
        // Greensleeves, the old love song, on flute over strings.
        "valentine" -> Style(
            root = 57, chords = "Am C G Em Am E E Am C C G Em Am E Am Am", bpm = 84, beats = 3,
            tune = "C5:8 D5:4  E5:6 F5:2 E5:4  D5:8 B4:4  G4:6 A4:2 B4:4  C5:8 A4:4  A4:6 G#4:2 A4:4 " +
                "B4:8 G#4:4  E4:8 A4:4  C5:8 D5:4  E5:6 F5:2 E5:4  D5:8 B4:4  G4:6 A4:2 B4:4 " +
                "C5:6 B4:2 A4:4  G#4:6 F#4:2 G#4:4  A4:12  r:8 A4:4",
            repeatTune = false,
            lead = Wave.FLUTE, vibrato = 0.005f, density = 0f, bright = 0.3f,
            bass = Wave.SINE, bassPattern = "R.......F...", pad = Wave.STRINGS,
            echo = 0.25f, seed = 8,
        )
        // The Irish Washerwoman, a jig on tin whistle with a bodhrán-like beat.
        "stpatrick" -> Style(
            root = 55, chords = "G G D7 D7 G G D7 G", bpm = 104, triplet = true, beats = 2,
            tune = "B5:1 G5:1 G5:1 D5:1 G5:1 G5:1  B5:1 G5:1 B5:1 D6:1 C6:1 B5:1 " +
                "C6:1 A5:1 A5:1 E5:1 A5:1 A5:1  C6:1 A5:1 C6:1 E6:1 D6:1 C6:1 " +
                "B5:1 G5:1 G5:1 D5:1 G5:1 G5:1  B5:1 G5:1 B5:1 D6:1 C6:1 B5:1 " +
                "C6:1 B5:1 C6:1 A5:1 D6:1 C6:1  B5:1 G5:1 G5:1 G5:1 D6:1 C6:1",
            lead = Wave.FLUTE, vibrato = 0.003f, density = 0f, harmony = false,
            bass = Wave.TRIANGLE, bassPattern = "R..F..", pad = Wave.STRINGS, bright = 0.3f,
            drums = mapOf(Drum.KICK to "x..o..", Drum.SHAKER to "..o..o"),
            echo = 0.1f, seed = 9,
        )
        // Spring: Grieg's "Morning" on flute over strings.
        "easter" -> Style(
            root = 60, chords = "C C G C F C C G", bpm = 66, triplet = true, beats = 2,
            tune = "G5:2 E5:1 D5:2 C5:1  D5:2 E5:1 G5:2 E5:1  D5:2 C5:1 D5:1 E5:1 D5:1  E5:2 G5:1 E5:2 G5:1 " +
                "A5:2 E5:1 A5:2 G5:1  E5:2 D5:1 C5:3  G4:2 E4:1 D4:2 C4:1  D4:2 E4:1 C4:3",
            lead = Wave.FLUTE, vibrato = 0.004f, density = 0f,
            bass = Wave.SINE, bassPattern = "R.....", pad = Wave.STRINGS, bright = 0.3f,
            echo = 0.25f, seed = 10,
        )
        // In the Hall of the Mountain King on a spooky organ, then again a fifth higher.
        "halloween" -> Style(
            root = 57, chords = "Am E Am C Em B Em G", bpm = 104,
            tune = "A3:2 B3:2 C4:2 D4:2 E4:2 C4:2 E4:4  D#4:2 B3:2 D#4:4 D4:2 A#3:2 D4:4 " +
                "A3:2 B3:2 C4:2 D4:2 E4:2 C4:2 E4:2 A4:2  G4:2 E4:2 C4:2 E4:2 G4:8 " +
                "E4:2 F#4:2 G4:2 A4:2 B4:2 G4:2 B4:4  A#4:2 F#4:2 A#4:4 A4:2 F4:2 A4:4 " +
                "E4:2 F#4:2 G4:2 A4:2 B4:2 G4:2 B4:2 E5:2  D5:2 B4:2 G4:2 B4:2 D5:8",
            lead = Wave.ORGAN, vibrato = 0.006f, density = 0f, harmony = false,
            bass = Wave.SQUARE, bright = 0.3f, bassPattern = "R.R.R.R.R.R.R.R.", pad = Wave.ORGAN,
            drums = mapOf(Drum.KICK to "x.......x.......", Drum.SNARE to "....x.......x..."),
            echo = 0.3f, seed = 11,
        )
        // Harvest: a fiddle-like lead with a country lilt, shaker and a stomping kick.
        "harvest" -> Style(
            root = 57, chords = "A D A E F#m D E A", bpm = 86,
            tune = "E5:4 A5:4 C#6:4 B5:2 A5:2  F#5:8 A5:4 F#5:4  E5:4 C#5:4 E5:4 A5:4  G#5:12 r:4 " +
                "A5:4 F#5:4 C#6:6 B5:2  A5:4 F#5:4 D5:4 F#5:4  E5:6 F#5:2 G#5:4 B5:4  A5:12 r:4",
            lead = Wave.SYNTH, bright = 0.35f, vibrato = 0.005f, density = 0f,
            bass = Wave.TRIANGLE, bassPattern = "R...F...R...F...", pad = Wave.STRINGS,
            drums = mapOf(Drum.SHAKER to "x.o.x.o.x.o.x.o.", Drum.KICK to "x.......x......."),
            echo = 0.15f, seed = 12,
        )
        // Diwali: a bansuri-like flute in raga Yaman over a tanpura drone, with tabla.
        "diwali" -> Style(
            root = 60, chords = "C C D C C C G C", bpm = 90,
            tune = "B4:4 D5:4 E5:8  F#5:4 E5:2 D5:2 E5:8  F#5:4 A5:4 B5:4 A5:4  G5:6 F#5:2 E5:8 " +
                "E5:4 F#5:4 A5:4 B5:4  C6:8 B5:4 A5:4  B5:4 A5:4 F#5:4 D5:4  E5:4 D5:4 C5:8",
            lead = Wave.FLUTE, vibrato = 0.007f, density = 0f, harmony = false, drone = true,
            pad = Wave.STRINGS, bright = 0.25f,
            drums = mapOf(Drum.TABLA to "x..o.ox.x..o.o.."),
            echo = 0.22f, seed = 13,
        )
        // Hanukkah: a klezmer clarinet in the freygish mode, plucked bass, tambourine.
        "hanukkah" -> Style(
            root = 62, chords = "D Gm D Eb D Gm Cm D", bpm = 104,
            tune = "A4:4 D5:4 F#5:4 G5:2 F#5:2  G5:6 A5:2 Bb5:4 A5:4  F#5:4 Eb5:4 D5:8  Eb5:4 G5:4 Bb5:4 G5:4 " +
                "A5:4 F#5:2 G5:2 A5:4 D6:4  C6:4 Bb5:4 A5:4 G5:4  G5:4 Eb5:4 C5:4 Eb5:4  D5:12 r:4",
            lead = Wave.CLARINET, bright = 0.35f, vibrato = 0.005f, density = 0f,
            bass = Wave.TRIANGLE, bassPattern = "R...F...R...F...", pad = Wave.STRINGS,
            drums = mapOf(Drum.KICK to "x.......x.......", Drum.TAMB to "....x.......x..."),
            echo = 0.18f, seed = 14,
        )
        // Jingle Bells on a bright, warm lead, with sleigh bells.
        "christmas" -> Style(
            root = 60, chords = "C C C C F C D7 G C C C C F C G7 C", bpm = 120,
            tune = "E5:4 E5:4 E5:8  E5:4 E5:4 E5:8  E5:4 G5:4 C5:6 D5:2  E5:16 " +
                "F5:4 F5:4 F5:6 F5:2  F5:4 E5:4 E5:4 E5:2 E5:2  E5:4 D5:4 D5:4 E5:4  D5:8 G5:8 " +
                "E5:4 E5:4 E5:8  E5:4 E5:4 E5:8  E5:4 G5:4 C5:6 D5:2  E5:16 " +
                "F5:4 F5:4 F5:6 F5:2  F5:4 E5:4 E5:4 E5:2 E5:2  G5:4 G5:4 F5:4 D5:4  C5:16",
            repeatTune = false,
            lead = Wave.SYNTH, bright = 0.45f, vibrato = 0.003f, density = 0f,
            bass = Wave.TRIANGLE, bassPattern = "R...F...R...F...", pad = Wave.STRINGS,
            drums = mapOf(Drum.SLEIGH to "x.o.x.o.x.o.x.o.", Drum.KICK to "x.......x......."),
            echo = 0.18f, seed = 15,
        )
        // Steel, and anything unknown: a dreamy Lydian tune on a soft synth over strings.
        else -> Style(
            root = 60, chords = "C D Am G C D G C", bpm = 84,
            tune = "E5:4 G5:4 B5:6 A5:2  F#5:8 A5:4 D5:4  E5:6 C5:2 A4:4 C5:4  B4:8 D5:8 " +
                "E5:4 G5:4 C6:6 B5:2  A5:4 F#5:4 A5:4 D6:4  B5:6 A5:2 G5:4 D5:4  E5:12 r:4",
            lead = Wave.SYNTH, bright = 0.3f, vibrato = 0.004f, density = 0f,
            bass = Wave.SINE, bassPattern = "R.......F.......", pad = Wave.STRINGS,
            drums = mapOf(Drum.RIM to "........o......."),
            echo = 0.3f, seed = 1,
        )
    }
}
