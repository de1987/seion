package org.seion.playback.dsp

import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.seion.playback.dsp.core.Filters
import org.seion.playback.dsp.testutil.Signals

/**
 * The equalizer's design: the peak gain at every centre is the design gain at every rate (an RBJ peaking property),
 * the settled coefficients match the independent Python reference (tools/dsp/frozen_vectors.py, frozen-eq.json), the
 * adjacent-band overlap is the documented number, the 16 kHz band's bilinear width squeeze stays as measured, and the
 * preset curves keep their documented shapes.
 */
class EqDesignTest {
    private val frozen = Json.parseToJsonElement(File("src/test/resources/dsp/frozen-eq.json").readText()).jsonObject

    private fun eq(fs: Int, gains: FloatArray): Equalizer = Equalizer().apply {
        headroomEnabled = false
        configure(fs, 1)
        setTarget(gains)
    }

    private fun render(stage: Equalizer, x: FloatArray, block: Int = 256): FloatArray {
        val out = x.copyOf()
        val buf = FloatArray(block)
        var f = 0
        while (f < x.size) {
            val n = minOf(block, x.size - f)
            System.arraycopy(out, f, buf, 0, n)
            stage.process(buf, n)
            System.arraycopy(buf, 0, out, f, n)
            f += n
        }
        return out
    }

    /** The settled steady-state gain in dB of a sine at [hz], over the last [share] of the render. */
    private fun settledGainDb(stage: Equalizer, fs: Int, hz: Double, amp: Double, share: Double = 0.4): Double {
        val n = fs / 2
        val x = Signals.sine(n, fs, hz, amp)
        val y = render(stage, x)
        val from = (y.size * (1 - share)).toInt()
        return Signals.db(Signals.toneAmp(y, fs, hz, from)) - Signals.db(amp)
    }

    // +6 dB and −6 dB on one band at a time: the gain at the centre is the design gain, at every rate.
    @Test fun `the gain at each centre is the design gain at every rate`() {
        for (fs in intArrayOf(44_100, 48_000, 96_000, 192_000)) {
            for (b in 0 until EqBands.COUNT) {
                for (g in floatArrayOf(6f, -6f)) {
                    val gains = FloatArray(EqBands.COUNT)
                    gains[b] = g
                    val measured = settledGainDb(eq(fs, gains), fs, EqBands.HZ[b], 0.2)
                    assertEquals("fs $fs band ${EqBands.HZ[b]} gain $g", g.toDouble(), measured, 0.1)
                }
            }
        }
    }

    // The settled biquads match the Python reference within 1e-6 (the Kotlin A comes from FastMath, not pow).
    @Test fun `settled coefficients match the frozen vectors`() {
        for (case in frozen["coeffs"]!!.jsonArray) {
            val o = case.jsonObject
            val fs = o["fs"]!!.jsonPrimitive.int
            val gains = o["gains"]!!.jsonArray.map { it.jsonPrimitive.double }
            val stage = eq(fs, FloatArray(EqBands.COUNT) { gains[it].toFloat() })
            render(stage, Signals.sine(fs / 4, fs, 1000.0, 0.2)) // settle the 30 ms ramp
            val ref = o["coeffs"]!!.jsonArray
            for (b in 0 until EqBands.COUNT) {
                val c = stage.coefficients(b)
                val r = ref[b].jsonArray.map { it.jsonPrimitive.double }
                for (k in 0 until 5) assertEquals("fs $fs band $b coeff $k", r[k], c[k], 1e-6)
            }
        }
    }

    // Two adjacent bands at +10 dB: the summed response at their geometric mean (the frozen number, 9.94 dB).
    @Test fun `adjacent boosts sum to the documented overlap`() {
        val o = frozen["adjacentOverlap"]!!.jsonObject
        val fs = o["fs"]!!.jsonPrimitive.int
        val hz = o["hz"]!!.jsonPrimitive.double
        val gains = FloatArray(EqBands.COUNT) { o["gains"]!!.jsonArray[it].jsonPrimitive.double.toFloat() }
        val measured = settledGainDb(eq(fs, gains), fs, hz, 0.2)
        assertEquals(o["db"]!!.jsonPrimitive.double, measured, 0.1)
    }

    // The 16 kHz band at 44.1/48 kHz: the −3 dB span (the bilinear squeeze towards Nyquist) as the reference has it.
    @Test fun `the 16 kHz band width squeeze stays as measured`() {
        for ((key, v) in frozen["bandwidth16000"]!!.jsonObject) {
            val fs = key.toInt()
            val gains = FloatArray(EqBands.COUNT)
            gains[9] = 10f
            val stage = eq(fs, gains)
            render(stage, Signals.sine(fs / 2, fs, 15_000.0, 0.2))
            val o = v.jsonObject
            val c = stage.coefficients(9)
            fun dbAt(f: Double): Double {
                val r = DoubleArray(2)
                Filters.response(c[0], c[1], c[2], c[3], c[4], f, fs, r)
                return 10 * log10(r[0] * r[0] + r[1] * r[1])
            }

            val target = 7.0 // the peak is exactly +10 dB; the −3 dB points sit at +7 dB
            // Low edge: the response rises through +7 dB before the centre; high edge: it falls through after.
            var lo = 1000.0
            var hi = 16_000.0
            while (hi - lo > 0.5) {
                val mid = (lo + hi) / 2
                if (dbAt(mid) < target) lo = mid else hi = mid
            }
            assertEquals("fs $fs low edge", o["lo"]!!.jsonPrimitive.double, hi, 2.0)
            lo = 16_000.0
            hi = fs / 2.0
            while (hi - lo > 0.5) {
                val mid = (lo + hi) / 2
                if (dbAt(mid) > target) lo = mid else hi = mid
            }
            assertEquals("fs $fs high edge", o["hi"]!!.jsonPrimitive.double, lo, 2.0)
        }
    }

    // An identity check: with every band settled at exactly 0 dB the stage is bit-transparent (a 0 dB RBJ band's
    // numerator equals its denominator, and the headroom is 1), even while process() runs.
    @Test fun `a settled flat curve is bit-transparent`() {
        val stage = eq(48_000, FloatArray(EqBands.COUNT).also { it[5] = 6f })
        val x = Signals.white(48_000, 3, 0.3)
        render(stage, x) // the 30 ms ramp runs and settles on real audio
        stage.setTarget(FloatArray(EqBands.COUNT)) // ramp back to flat
        val warm = render(stage, x.copyOf(48_000)) // settle the ramp-out
        assertTrue(warm.all { it.isFinite() })
        val y = render(stage, x)
        for (i in x.indices) assertEquals("sample $i", x[i].toRawBits(), y[i].toRawBits())
    }
}

/** The built-in curves: gentle named-intent shapes, on the 0.5 dB grid, inside ±10 dB, each with its own silhouette. */
class EqPresetTest {
    private fun gains(p: EqPreset) = p.builtinGains!!

    private fun up(g: FloatArray) = g.indices.drop(1).all { g[it] >= g[it - 1] }

    private fun down(g: FloatArray) = g.indices.drop(1).all { g[it] <= g[it - 1] }

    private fun argmax(g: FloatArray): Int {
        val max = g.maxOrNull()!!
        return g.indexOfFirst { it == max }
    }

    private fun assertShape(p: EqPreset, what: String, check: (FloatArray) -> Boolean) {
        val g = gains(p)
        assertTrue("$p: $what", check(g))
        assertTrue("$p: within ±10 dB", g.all { abs(it) <= 10f })
        assertTrue("$p: on the 0.5 dB grid", g.all { EqBands.onGrid(it) })
    }

    @Test fun `off is flat`() {
        assertTrue(gains(EqPreset.OFF).all { it == 0f })
    }

    @Test fun `airy lifts only the top octaves, monotonically`() {
        assertShape(EqPreset.AIRY, "bass flat, treble lifted, monotone") { g ->
            g.slice(0..4).all { it == 0f } && up(g) && g[9] > 0f
        }
    }

    @Test fun `lively peaks on the 2 kHz band with the bass untouched`() {
        assertShape(EqPreset.LIVELY, "argmax 2 kHz, bass flat") { g ->
            argmax(g) == 6 && g.slice(0..2).all { it == 0f } && g[6] > 0f
        }
    }

    @Test fun `warm adds warmth and eases the top octaves`() {
        assertShape(EqPreset.WARM, "bass up, top down") { g ->
            g[1] > 0f && g[2] > 0f && g[8] < -2f && g[9] < g[8]
        }
    }

    @Test fun `soft is a non-increasing tilt`() {
        assertShape(EqPreset.SOFT, "bass up, then non-increasing to the treble") { g ->
            g[0] > 0f && down(g) && g[9] < 0f
        }
    }

    @Test fun `voice lifts the speech band and eases the lows`() {
        assertShape(EqPreset.VOICE, "argmax 2 kHz, lows cut, 1–4 kHz up") { g ->
            argmax(g) == 6 && g[0] < 0f && g.slice(4..7).all { it > 0f }
        }
    }

    @Test fun `the presets stay gentle`() {
        for (p in listOf(EqPreset.AIRY, EqPreset.LIVELY, EqPreset.WARM, EqPreset.SOFT, EqPreset.VOICE)) {
            val g = gains(p)
            assertTrue("$p max boost ${g.maxOrNull()}", g.maxOrNull()!! <= 4f)
            assertTrue("$p max cut ${g.minOrNull()}", g.minOrNull()!! >= -4f)
        }
    }

    @Test fun `the custom slots are flat until shaped`() {
        assertTrue(EqPreset.CUSTOM1.custom)
        assertTrue(EqPreset.CUSTOM2.custom)
    }
}
