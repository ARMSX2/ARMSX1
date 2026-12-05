package com.armsx2.ui.bigpicture

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A small offline synthesizer. Each Big Picture look's music is composed from a short [Style]
 * (key, scale, chords, tempo, instruments, drum patterns) and rendered here into one seamless loop,
 * so no audio files ship with the app and every look can have its own tune.
 *
 * A look either plays a written tune (a public-domain melody that belongs to its holiday) or has
 * one composed: the 8-bar chord progression twice, with a melody built from a two-bar motif
 * (stated, varied, restated, then resolved), so it reads as a tune rather than noodling.
 * Notes that ring past the end wrap round to the start, so the loop has no seam.
 */
internal object BigPictureSynth {
    const val RATE = 24_000

    enum class Wave { SINE, TRIANGLE, SQUARE, SAW, ORGAN, FLUTE, CLARINET, BELL, PLUCK, SYNTH, STRINGS }
    enum class Drum { KICK, SNARE, CLAP, HAT, SHAKER, SLEIGH, WOOD, TABLA, TAMB, RIM, GONG }

    /**
     * One piece of music. [melodyScale] is semitones above [root]. [chords] is one chord name per
     * bar ("C", "Am", "G7", "F#m", "Bdim"). A beat is 4 steps, or 3 when [triplet] (6/8 and jigs);
     * a bar is [beats] beats. Patterns are one bar long, one character per step: 'x' a hit, 'o' a
     * soft hit (a high stroke for tabla), '.' nothing. In [bassPattern], 'R' is the chord root,
     * 'F' its fifth, 'O' its octave.
     *
     * With a [tune] the melody is that tune and the loop is as long as [chords]; without one it is
     * composed from [melodyScale] and the loop is [chords] played twice (eight chords expected).
     * A tune is "pitch:steps" tokens ("E5:4", "C#4:2", "Bb3:6", "r:4" for a rest).
     */
    class Style(
        val root: Int,
        val melodyScale: IntArray = MAJOR,
        val chords: String,
        val bpm: Int,
        val triplet: Boolean = false,
        val beats: Int = 4,
        val tune: String? = null,
        /** A tune plays twice, the second time with [harmony] under it. */
        val repeatTune: Boolean = true,
        val harmony: Boolean = true,
        val lead: Wave,
        val leadOctave: Int = 12,
        val density: Float,
        val bright: Float = 0.5f,
        val vibrato: Float = 0f,
        val bass: Wave? = null,
        val bassPattern: String = "R...............",
        val pad: Wave? = null,
        val arp: Wave? = null,
        val arpEvery: Int = 2,
        val drums: Map<Drum, String> = emptyMap(),
        val drone: Boolean = false,
        val echo: Float = 0.25f,
        val seed: Int,
    )

    val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    val MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 10)
    val DORIAN = intArrayOf(0, 2, 3, 5, 7, 9, 10)
    val MIXOLYDIAN = intArrayOf(0, 2, 4, 5, 7, 9, 10)
    val LYDIAN = intArrayOf(0, 2, 4, 6, 7, 9, 11)
    val HARMONIC_MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 11)
    val PHRYGIAN_DOMINANT = intArrayOf(0, 1, 4, 5, 7, 8, 10)
    val PENTATONIC_MAJOR = intArrayOf(0, 2, 4, 7, 9)

    /** The finished loop as 16-bit mono PCM at [RATE]. Takes well under a second. */
    fun render(style: Style): ShortArray = Song(style).render()

    private class Motif(val onsets: IntArray, val moves: IntArray)

    private class Song(val s: Style) {
        val rnd = Random(s.seed)
        val stepsPerBeat = if (s.triplet) 3 else 4
        val stepsPerBar = stepsPerBeat * s.beats
        val chordList: List<IntArray> = s.chords.trim().split(' ').filter { it.isNotEmpty() }.map { parseChord(it, s.root) }
        val bars = if (s.tune != null && !s.repeatTune) chordList.size else chordList.size * 2
        val sps = RATE * 60.0 / s.bpm / stepsPerBeat
        val length = (bars * stepsPerBar * sps).roundToInt()
        val tonal = FloatArray(length)
        val drums = FloatArray(length)

        /** The melody's notes: every pitch of [Style.melodyScale] in the lead's register. */
        val pool: IntArray = ((s.root + s.leadOctave - 3)..(s.root + s.leadOctave + 15))
            .filter { (it - s.root).mod(12) in s.melodyScale }.toIntArray()

        fun at(step: Double): Int = (step * sps).roundToInt().mod(length)
        fun samples(steps: Double): Int = max(1, (steps * sps).roundToInt())

        fun chord(bar: Int): IntArray = chordList[bar % chordList.size]

        fun render(): ShortArray {
            for (bar in 0 until bars) {
                pad(bar)
                bass(bar)
                arp(bar)
                drone(bar)
                drumBar(bar)
            }
            melody()
            echo(tonal, samples(stepsPerBeat * 0.75), s.echo)
            var peak = 0f
            for (i in 0 until length) {
                tonal[i] += drums[i]
                peak = max(peak, abs(tonal[i]))
            }
            val scale = if (peak > 0f) 0.82f / peak else 0f
            return ShortArray(length) { (tonal[it] * scale * 32767f).roundToInt().coerceIn(-32767, 32767).toShort() }
        }

        // --- Accompaniment ---

        fun pad(bar: Int) {
            val wave = s.pad ?: return
            for (p in chord(bar)) {
                val pitch = s.root + (p - s.root).mod(12)
                note(tonal, at((bar * stepsPerBar).toDouble()), samples(stepsPerBar.toDouble()), pitch, 0.045f, wave,
                    attack = 0.35f, release = 0.6f)
            }
        }

        fun bass(bar: Int) {
            val wave = s.bass ?: return
            val c = chord(bar)
            val bassRoot = s.root - 12 + (c[0] - s.root).mod(12)
            val fifth = c[2] - c[0]
            val pattern = s.bassPattern
            for (st in 0 until stepsPerBar) {
                val ch = pattern.getOrNull(st) ?: break
                val pitch = when (ch) {
                    'R' -> bassRoot
                    'F' -> bassRoot + fifth
                    'O' -> bassRoot + 12
                    else -> continue
                }
                var next = st + 1
                while (next < stepsPerBar && pattern.getOrNull(next) == '.') next++
                note(tonal, at((bar * stepsPerBar + st).toDouble()), samples((next - st) * 0.9), pitch, 0.2f, wave)
            }
        }

        fun arp(bar: Int) {
            val wave = s.arp ?: return
            val tones = chord(bar).map { s.root + 12 + (it - s.root).mod(12) }.sorted().let { it + (it[0] + 12) }
            var k = 0
            for (st in 0 until stepsPerBar step s.arpEvery) {
                note(tonal, at((bar * stepsPerBar + st).toDouble()), samples(s.arpEvery * 0.9), tones[k % tones.size],
                    0.055f, wave)
                k++
            }
        }

        /** A tanpura-like cycle of plucked fifth and roots, one string per beat. */
        fun drone(bar: Int) {
            if (!s.drone) return
            val strings = intArrayOf(s.root - 5, s.root, s.root, s.root - 12)
            for (beat in 0 until s.beats) {
                note(tonal, at((bar * stepsPerBar + beat * stepsPerBeat).toDouble()), samples(stepsPerBeat * 4.0),
                    strings[beat], 0.05f, Wave.PLUCK, brightOverride = 0.7f)
            }
        }

        fun drumBar(bar: Int) {
            for ((drum, pattern) in s.drums) {
                if (drum == Drum.GONG && bar % 8 != 0) continue
                for (st in 0 until stepsPerBar) {
                    val ch = pattern.getOrNull(st) ?: break
                    if (ch == '.') continue
                    hit(at((bar * stepsPerBar + st).toDouble()), drum, accent = ch == 'x')
                }
            }
        }

        // --- Melody ---

        fun motif(): Motif {
            val onsets = ArrayList<Int>()
            for (st in 0 until stepsPerBar * 2) {
                val inBeat = st % stepsPerBeat
                val weight = when {
                    inBeat == 0 -> 1f
                    !s.triplet && inBeat == 2 -> 0.55f
                    else -> 0.2f
                }
                if (st == 0 || rnd.nextFloat() < s.density * weight) onsets.add(st)
            }
            return Motif(onsets.toIntArray(), IntArray(onsets.size) { move() })
        }

        /** Mostly steps, some leaps, a few repeats: how a singable line moves. */
        fun move(): Int = MOVES[rnd.nextInt(MOVES.size)]

        fun vary(m: Motif) = Motif(m.onsets, IntArray(m.moves.size) { if (rnd.nextFloat() < 0.35f) move() else m.moves[it] })

        fun melody() {
            s.tune?.let { playTune(it); return }
            val main = motif()
            val varied = vary(main)
            val second = vary(vary(main))
            val half = chordList.size
            for (h in 0 until 2) {
                val base = h * half
                phrase(main, base, cadence = false)
                phrase(varied, base + 2, cadence = false)
                phrase(if (h == 0) main else second, base + 4, cadence = false)
                phrase(main, base + 6, cadence = true)
            }
        }

        fun phrase(m: Motif, startBar: Int, cadence: Boolean) {
            var idx = nearestChordTone(pool.size / 2, startBar)
            for ((j, st) in m.onsets.withIndex()) {
                if (cadence && st >= stepsPerBar) break
                if (j > 0) idx = reflect(idx + m.moves[j])
                val bar = startBar + st / stepsPerBar
                val strong = st % stepsPerBeat == 0
                if (strong) idx = nearestChordTone(idx, bar)
                val limit = if (cadence) stepsPerBar else stepsPerBar * 2
                val next = if (j + 1 < m.onsets.size) min(m.onsets[j + 1], limit) else limit
                val dur = (next - st).coerceIn(1, stepsPerBeat * 3)
                val velocity = (if (strong) 1f else 0.78f) * (0.92f + rnd.nextFloat() * 0.16f)
                lead(startBar * stepsPerBar + st, dur * 0.92, pool[idx], velocity)
            }
            if (cadence) {
                // Resolve: one long note on the last chord's root.
                val bar = startBar + 1
                val rootPc = chord(bar)[0].mod(12)
                val target = pool.indices.filter { pool[it].mod(12) == rootPc }.minByOrNull { abs(it - idx) } ?: idx
                lead(bar * stepsPerBar, stepsPerBar * 0.85, pool[target], 0.95f)
            }
        }

        /**
         * A written tune, note by note from the first downbeat; a pickup goes at the end of the last
         * bar. With [Style.repeatTune] it plays twice, the second time with a harmony line under it.
         */
        fun playTune(tune: String) {
            val tokens = tune.trim().split(' ', '\n').filter { it.isNotEmpty() }
            val passes = if (s.repeatTune) 2 else 1
            for (pass in 0 until passes) {
                var step = pass * chordList.size * stepsPerBar
                for (token in tokens) {
                    val (name, steps) = token.split(':').let { it[0] to it[1].toInt() }
                    parsePitch(name)?.let { pitch ->
                        val strong = step % stepsPerBeat == 0
                        lead(step, steps * 0.95, pitch, if (strong) 1f else 0.85f)
                        if (s.harmony && (pass == 1 || !s.repeatTune)) {
                            harmonyBelow(pitch, step / stepsPerBar)?.let { lower ->
                                note(tonal, at(step.toDouble()), samples(steps * 0.95), lower, 0.1f, s.lead,
                                    vibrato = s.vibrato)
                            }
                        }
                    }
                    step += steps
                }
            }
        }

        /** The chord tone a third to a sixth under [pitch]: a harmony that always fits the bar. */
        fun harmonyBelow(pitch: Int, bar: Int): Int? {
            val pcs = chord(bar).map { it.mod(12) }
            return (pitch - 3 downTo pitch - 9).firstOrNull { it.mod(12) in pcs }
        }

        fun lead(step: Int, steps: Double, pitch: Int, velocity: Float) {
            note(tonal, at(step.toDouble()), samples(steps), pitch, 0.19f * velocity, s.lead, vibrato = s.vibrato)
        }

        fun reflect(i: Int): Int = when {
            i < 0 -> min(-i, pool.lastIndex)
            i > pool.lastIndex -> max(pool.lastIndex * 2 - i, 0)
            else -> i
        }

        fun nearestChordTone(from: Int, bar: Int): Int {
            val pcs = chord(bar).map { it.mod(12) }
            for (d in 0..pool.size) {
                for (i in intArrayOf(from - d, from + d)) {
                    if (i in pool.indices && pool[i].mod(12) in pcs) return i
                }
            }
            return from.coerceIn(pool.indices)
        }

        // --- Sound ---

        fun note(
            buf: FloatArray, start: Int, length: Int, midi: Int, gain: Float, wave: Wave,
            attack: Float = -1f, release: Float = -1f, vibrato: Float = 0f, brightOverride: Float = -1f,
        ) {
            val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val bright = if (brightOverride >= 0f) brightOverride else s.bright
            val a = if (attack >= 0f) attack else when (wave) {
                Wave.FLUTE -> 0.06f; Wave.ORGAN -> 0.02f; Wave.CLARINET -> 0.03f; Wave.SYNTH -> 0.025f
                Wave.STRINGS -> 0.25f
                Wave.SINE, Wave.SAW -> 0.01f; else -> 0.004f
            }
            val d = 0.18f
            val sustain = when (wave) {
                Wave.ORGAN, Wave.FLUTE, Wave.STRINGS -> 0.85f; Wave.CLARINET, Wave.SYNTH -> 0.8f
                Wave.PLUCK, Wave.BELL -> 1f; else -> 0.6f
            }
            val r = if (release >= 0f) release else when (wave) {
                Wave.BELL -> 0.6f; Wave.PLUCK -> 0.08f; Wave.SINE -> 0.25f; Wave.STRINGS -> 0.5f; Wave.SYNTH -> 0.18f
                else -> 0.12f
            }
            val releaseSamples = max(1, (r * RATE).toInt())
            val total = length + releaseSamples
            fun envAt(t: Float): Float = when {
                t < a -> t / a
                t < a + d -> 1f - (1f - sustain) * (t - a) / d
                else -> sustain
            }
            val offLevel = envAt(length / RATE.toFloat())
            val lpK = when (wave) {
                Wave.CLARINET -> 0.04f + 0.3f * bright
                Wave.STRINGS -> 0.05f + 0.25f * bright
                Wave.SYNTH -> 0.05f + 0.45f * bright
                else -> 0.08f + 0.8f * bright
            }.coerceIn(0.02f, 1f)
            val ring = if (wave == Wave.PLUCK) {
                FloatArray(max(2, (RATE / freq).roundToInt())) { rnd.nextFloat() * 2f - 1f }
            } else null
            val blend = 0.5f + 0.4f * bright
            val damp = (0.994f + 0.005f * bright).coerceAtMost(0.9995f)
            var ringIdx = 0
            var phase = 0.0
            var modPhase = 0.0
            var phase2 = 0.0
            var lp = 0f
            val twoPi = (2 * PI).toFloat()
            for (i in 0 until total) {
                val t = i / RATE.toFloat()
                var env = if (i < length) envAt(t) else offLevel * (1f - (i - length).toFloat() / releaseSamples)
                if (wave == Wave.BELL) env *= exp(-t * 2.4f)
                val f = if (vibrato > 0f && t > 0.15f) freq * (1.0 + vibrato * sin(2 * PI * 5.5 * t)) else freq
                phase += f / RATE
                if (phase >= 1.0) phase -= 1.0
                val p = phase.toFloat()
                var x = when (wave) {
                    Wave.SINE -> sin(twoPi * p)
                    Wave.TRIANGLE -> 1f - 4f * abs(p - 0.5f)
                    Wave.SQUARE, Wave.CLARINET -> if (p < 0.5f) 0.6f else -0.6f
                    Wave.SAW -> (2f * p - 1f) * 0.7f
                    // Two slightly detuned saws: a soft ensemble that swells in and sustains.
                    // A warm lead: square and saw, a touch apart, so it sings rather than beeps.
                    Wave.STRINGS, Wave.SYNTH -> {
                        phase2 += f * (if (wave == Wave.STRINGS) 1.006 else 1.003) / RATE
                        if (phase2 >= 1.0) phase2 -= 1.0
                        val q = phase2.toFloat()
                        if (wave == Wave.STRINGS) ((2f * p - 1f) + (2f * q - 1f)) * 0.4f
                        else ((if (p < 0.5f) 0.5f else -0.5f) + (2f * q - 1f) * 0.45f)
                    }
                    Wave.ORGAN -> (sin(twoPi * p) + 0.5f * sin(2 * twoPi * p) + 0.3f * sin(3 * twoPi * p)) * 0.55f
                    Wave.FLUTE -> sin(twoPi * p) + 0.12f * sin(2 * twoPi * p) + 0.03f * (rnd.nextFloat() - 0.5f)
                    Wave.BELL -> {
                        modPhase += f * 3.5 / RATE
                        if (modPhase >= 1.0) modPhase -= 1.0
                        val index = 2.6f * exp(-t * 5f)
                        sin(twoPi * p + index * sin(twoPi * modPhase.toFloat()))
                    }
                    Wave.PLUCK -> {
                        val ks = ring!!
                        val next = (ringIdx + 1) % ks.size
                        val out = ks[ringIdx]
                        ks[ringIdx] = damp * (blend * ks[ringIdx] + (1f - blend) * ks[next])
                        ringIdx = next
                        out * 0.8f
                    }
                }
                if (wave == Wave.SQUARE || wave == Wave.SAW || wave == Wave.CLARINET ||
                    wave == Wave.STRINGS || wave == Wave.SYNTH) {
                    lp += lpK * (x - lp)
                    x = lp
                }
                val at = start + i
                buf[if (at < buf.size) at else at % buf.size] += x * env * gain
            }
        }

        fun hit(start: Int, drum: Drum, accent: Boolean) {
            val seconds = when (drum) {
                Drum.KICK -> 0.3f; Drum.SNARE, Drum.CLAP -> 0.2f; Drum.HAT -> 0.05f; Drum.SHAKER -> 0.08f
                Drum.SLEIGH -> 0.14f; Drum.WOOD -> 0.08f; Drum.TABLA -> 0.35f; Drum.TAMB -> 0.16f
                Drum.RIM -> 0.05f; Drum.GONG -> 4f
            }
            val base = when (drum) {
                Drum.KICK -> 0.5f; Drum.SNARE -> 0.28f; Drum.CLAP -> 0.3f; Drum.HAT -> 0.12f; Drum.SHAKER -> 0.1f
                Drum.SLEIGH -> 0.14f; Drum.WOOD -> 0.22f; Drum.TABLA -> 0.35f; Drum.TAMB -> 0.14f
                Drum.RIM -> 0.18f; Drum.GONG -> 0.25f
            }
            val gain = base * if (accent || drum == Drum.TABLA) 1f else 0.55f
            val n = (seconds * RATE).toInt()
            val twoPi = 2 * PI
            var phase = 0.0
            var lp = 0f
            val jingles = DoubleArray(3) { 2500.0 + rnd.nextDouble() * 2500.0 }
            for (i in 0 until n) {
                val t = i / RATE.toFloat()
                val noise = rnd.nextFloat() * 2f - 1f
                lp += 0.35f * (noise - lp)
                val hiss = noise - lp
                val x: Float = when (drum) {
                    Drum.KICK -> {
                        phase += (45.0 + 75.0 * exp(-t * 30.0)) / RATE
                        (sin(twoPi * phase) * exp(-t * 9.0)).toFloat()
                    }
                    Drum.SNARE -> hiss * exp(-t * 18f) * 0.7f + (sin(twoPi * 185 * t) * exp(-t * 25.0)).toFloat() * 0.4f
                    Drum.CLAP -> {
                        val bursts = exp(-abs(t - 0f) * 220f) + exp(-abs(t - 0.011f) * 220f) + exp(-abs(t - 0.022f) * 220f)
                        hiss * (bursts * 0.6f + exp(-t * 14f) * 0.45f)
                    }
                    Drum.HAT -> hiss * exp(-t * 90f)
                    Drum.SHAKER -> hiss * min(1f, t / 0.01f) * exp(-t * 45f)
                    Drum.SLEIGH, Drum.TAMB -> {
                        var ring = 0.0
                        for (j in jingles) ring += sin(twoPi * j * t)
                        hiss * exp(-t * (if (drum == Drum.SLEIGH) 30f else 22f)) * 0.6f +
                            (ring * exp(-t * 24.0)).toFloat() * 0.12f
                    }
                    Drum.WOOD -> (sin(twoPi * 820 * t) * exp(-t * 55.0) + 0.4 * sin(twoPi * 1400 * t) * exp(-t * 70.0)).toFloat()
                    Drum.TABLA -> if (accent) {
                        phase += (190.0 + 70.0 * exp(-t * 12.0)) / RATE
                        (sin(twoPi * phase) * exp(-t * 7.0)).toFloat()
                    } else {
                        (sin(twoPi * 620 * t) * exp(-t * 28.0) + 0.3 * sin(twoPi * 1240 * t) * exp(-t * 40.0)).toFloat()
                    }
                    Drum.RIM -> (sin(twoPi * 1700 * t) * exp(-t * 90.0)).toFloat() + noise * exp(-t * 120f) * 0.3f
                    Drum.GONG -> {
                        var g = 0.0
                        for ((k, ratio) in GONG_PARTIALS.withIndex()) {
                            g += sin(twoPi * 98.0 * ratio * t) * exp(-t * (0.7 + k * 0.4)) / (k + 1)
                        }
                        (g * min(1.0, t / 0.02)).toFloat()
                    }
                }
                val at = start + i
                drums[if (at < length) at else at % length] += x * gain
            }
        }
    }

    private val PITCH_CLASS = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)

    /** "C#5" to a MIDI note; null for a rest ("r"). */
    private fun parsePitch(name: String): Int? {
        val pc = PITCH_CLASS[name.firstOrNull() ?: return null] ?: return null
        var i = 1
        var accidental = 0
        while (i < name.length && (name[i] == '#' || name[i] == 'b')) {
            accidental += if (name[i] == '#') 1 else -1
            i++
        }
        val octave = name.substring(i).toIntOrNull() ?: return null
        return (octave + 1) * 12 + pc + accidental
    }

    /** "F#m7" to its notes, the root in the octave from [root] up. */
    private fun parseChord(name: String, root: Int): IntArray {
        var pc = PITCH_CLASS[name[0]] ?: 0
        var i = 1
        if (i < name.length && (name[i] == '#' || name[i] == 'b')) {
            pc += if (name[i] == '#') 1 else -1
            i++
        }
        val quality = name.substring(i)
        val base = root + (pc - root).mod(12)
        val minor = (quality.startsWith("m") && !quality.startsWith("maj")) || quality.startsWith("dim")
        val third = if (minor) 3 else 4
        val fifth = if (quality.startsWith("dim")) 6 else 7
        return if (quality.endsWith("7")) {
            intArrayOf(base, base + third, base + fifth, base + if (quality.startsWith("maj")) 11 else 10)
        } else {
            intArrayOf(base, base + third, base + fifth)
        }
    }

    /** A feedback echo that wraps round the loop, as it will when the loop repeats. */
    private fun echo(buf: FloatArray, delay: Int, feedback: Float) {
        if (feedback <= 0f || delay <= 0 || delay >= buf.size) return
        val wet = buf.copyOf()
        repeat(3) {
            for (i in buf.indices) {
                val j = i - delay
                wet[i] = buf[i] + feedback * wet[if (j >= 0) j else j + buf.size]
            }
        }
        for (i in buf.indices) buf[i] = buf[i] + (wet[i] - buf[i]) * 0.6f
    }

    private val MOVES = intArrayOf(-1, -1, 1, 1, -2, 2, 0, -1, 1, -3, 3, 2, -2)
    private val GONG_PARTIALS = doubleArrayOf(1.0, 2.1, 2.9, 4.3)
}
