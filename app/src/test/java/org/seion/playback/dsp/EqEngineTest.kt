package org.seion.playback.dsp

import java.lang.management.ManagementFactory
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.seion.playback.dsp.testutil.FakeInnerSink
import org.seion.playback.dsp.testutil.Meters
import org.seion.playback.dsp.testutil.Pcm
import org.seion.playback.dsp.testutil.Signals

/**
 * The equalizer in the engine and the sink: off or flat keeps the bit-exact delayed copy; a boost is backed off by the
 * automatic headroom and held under the ceiling by the shared limiter; a preset switch ramps the tone with no step; no
 * allocation on the audio thread, preset switches included.
 */
class EqEngineTest {
    private val fs = 48_000

    private fun assertBits(expected: FloatArray, actual: FloatArray, what: String) {
        assertEquals("$what length", expected.size, actual.size)
        for (i in expected.indices) {
            if (expected[i].toRawBits() != actual[i].toRawBits()) {
                throw AssertionError("$what sample $i: expected ${expected[i]} got ${actual[i]}")
            }
        }
    }

    private fun engine(limiter: GainComputer = TruePeakLimiter()) = DspEngine(cx = CrystalX(), rp = RenovaPure(), limiter = limiter).apply {
        configure(fs, 2)
    }

    private fun run(e: DspEngine, x: FloatArray, ch: Int, block: Int = 256): FloatArray {
        val out = x.copyOf()
        val buf = FloatArray(block * ch)
        var f = 0
        while (f < x.size / ch) {
            val n = minOf(block, x.size / ch - f)
            System.arraycopy(out, f * ch, buf, 0, n * ch)
            e.process(buf, n)
            System.arraycopy(buf, 0, out, f * ch, n * ch)
            f += n
        }
        return out
    }

    private fun delayed(x: FloatArray, l: Int, ch: Int) = FloatArray(x.size) { i -> if (i < l * ch) 0f else x[i - l * ch] }

    private fun presetParams(p: EqPreset): DspParams = DspParams(eq = EqParams(p.builtinGains!!))

    // The switch off, or on with a flat curve: the engine stays on its idle copy path, bit for bit.
    @Test fun `off or flat keeps the idle copy bit for bit`() {
        val x = Signals.interleave(Signals.white(fs, 1, 0.4), Signals.white(fs, 2, 0.4))
        val l = DspEngine.latencyFor(fs)
        val off = engine().apply { setParams(DspParams(eq = null)) }
        assertBits(delayed(x, l, 2), run(off, x, 2), "off")
        assertTrue(off.isIdle)
        val flat = engine().apply { setParams(DspParams(eq = EqParams.FLAT)) }
        assertBits(delayed(x, l, 2), run(flat, x, 2), "flat with the switch on")
        assertTrue(flat.isIdle)
    }

    // The same flat-curve check through the sink (the control snapshot the service would publish).
    @Test fun `a flat curve through the sink stays bit-exact`() {
        val ch = 2
        val music = Pcm.sine(9_000, ch, fs, 440.0)
        val fake = FakeInnerSink()
        val sink = SeionAudioSink(fake.sink, control = DspControl(DspParams(eq = EqParams.FLAT)))
        sink.configure(Pcm.config(Pcm.format(androidx.media3.common.C.ENCODING_PCM_FLOAT, fs, ch)))
        Pcm.feed(sink, Pcm.float32(music), 4 * ch, fs, Random(1))
        Pcm.endOfStream(sink)
        val l = DspEngine.latencyFor(fs)
        assertBits(FloatArray(music.size + l * ch) { if (it < l * ch) 0f else music[it - l * ch] }, fake.floats(), "sink flat")
    }

    // Switching the equalizer off mid-stream: after the 30 ms ramp and the latency, bit-exact again.
    @Test fun `switching the equalizer off returns to the bit-exact idle path`() {
        val e = engine().apply { setParams(presetParams(EqPreset.AIRY)) }
        val x = Signals.interleave(Signals.white(fs, 5, 0.4), Signals.white(fs, 6, 0.4))
        run(e, x, 2)
        assertTrue(e.eqEngaged)
        e.setParams(DspParams(eq = null))
        val y = run(e, x, 2)
        assertTrue(e.isIdle)
        val l = DspEngine.latencyFor(fs)
        val settle = (Math.rint(DspEngine.RAMP_S * fs).toInt() + l + 256) * 2
        val expected = delayed(x, l, 2)
        for (i in settle until y.size) {
            if (expected[i].toRawBits() != y[i].toRawBits()) throw AssertionError("sample $i: ${expected[i]} vs ${y[i]}")
        }
    }

    // The automatic headroom: a single boosted centre comes out at unity (boost − headroom), a cut is left alone.
    @Test fun `a boosted centre is backed off by the headroom and a cut is not`() {
        fun gainDb(out: FloatArray, hz: Double): Double {
            val left = Signals.channel(out, 2, 0)
            return Signals.db(Signals.toneAmp(left, fs, hz, left.size / 2))
        }
        val amp = 0.2
        val boost = FloatArray(EqBands.COUNT).also { it[5] = 6f } // 1 kHz +6 dB
        val e = engine().apply { setParams(DspParams(eq = EqParams(boost))) }
        val out = run(e, Signals.stereo(Signals.sine(fs, fs, 1000.0, amp)), 2)
        assertEquals("boosted centre net gain", Signals.db(amp), gainDb(out, 1000.0), 0.1)
        val cut = FloatArray(EqBands.COUNT).also { it[3] = -6f } // 250 Hz −6 dB
        val e2 = engine().apply { setParams(DspParams(eq = EqParams(cut))) }
        val out2 = run(e2, Signals.stereo(Signals.sine(fs, fs, 250.0, amp)), 2)
        assertEquals("cut stays a cut", Signals.db(amp) - 6.0, gainDb(out2, 250.0), 0.1)
    }

    // The most boosted preset on a full-scale master, low and high: the shared limiter holds the −1 dBTP ceiling.
    @Test fun `the most boosted preset holds the ceiling on a full-scale master`() {
        for (hz in doubleArrayOf(997.0, 8000.0)) {
            val e = engine().apply { setParams(presetParams(EqPreset.AIRY)) }
            val out = run(e, Signals.stereo(Signals.sine(fs * 2, fs, hz, 1.0)), 2)
            val tp = Meters.truePeakDb(out, 2, fs, out.size / 2, out.size / 2) // the steady second half
            assertTrue("true peak $tp dBTP at $hz Hz", tp <= -0.9)
        }
    }

    // A preset switch on a sine: the tone moves from one curve to the other with a monotonic envelope and no step.
    @Test fun `a preset switch ramps without a click`() {
        val ch = 1
        val e = DspEngine(limiter = TruePeakLimiter()).apply {
            configure(fs, ch)
            setParams(presetParams(EqPreset.LIVELY))
        }
        val amp = 0.1
        val x = Signals.sine(fs * 2, fs, 997.0, amp)
        val half = x.size / 2
        val out = x.copyOf()
        val buf = FloatArray(256)
        var f = 0
        while (f < half) {
            val n = minOf(256, half - f)
            System.arraycopy(out, f, buf, 0, n)
            e.process(buf, n)
            System.arraycopy(buf, 0, out, f, n)
            f += n
        }
        e.setParams(presetParams(EqPreset.WARM)) // the switch, mid-stream
        while (f < x.size) {
            val n = minOf(256, x.size - f)
            System.arraycopy(out, f, buf, 0, n)
            e.process(buf, n)
            System.arraycopy(buf, 0, out, f, n)
            f += n
        }
        val l = DspEngine.latencyFor(fs)
        // Amplitude per 512-sample window around the switch: monotone in the dominant direction (small ripple is the
        // tone measurement's windowing noise), and no step larger than the 30 ms ramp allows.
        val win = 512
        val amps = ArrayList<Double>()
        for (start in (half - l - 4 * win) until (half - l + 6 * win) step win / 2) {
            if (start < 0 || start + win > out.size) continue
            amps += Signals.toneAmp(out, fs, 997.0, start, win)
        }
        assertTrue("windows ${amps.size}", amps.size >= 8)
        val steps = (1 until amps.size).map { Signals.db(amps[it] / amps[it - 1]) }
        steps.forEachIndexed { i, s -> assertTrue("step $s dB at window $i", Math.abs(s) <= 1.2) }
        val dominant = Math.signum(steps.maxByOrNull { Math.abs(it) }!!)
        val significant = steps.filter { Math.abs(it) > 0.15 }
        assertTrue("no significant steps", significant.isNotEmpty())
        significant.forEachIndexed { i, s ->
            assertTrue("against the ramp at window $i: $s dB", Math.signum(s) == dominant)
        }
        assertTrue("the tone did move", Signals.db(amps.last() / amps.first()) < -0.5)
    }

    // With the equalizer on and preset switches every 500 blocks: 0 bytes across 10^4 blocks (setParams per block,
    // as the sink calls it), alone and with both other effects on.
    @Test fun `the equalizer allocates nothing on the audio thread`() {
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        for (effects in listOf(false, true)) {
            val rp = RenovaPure().apply { forceFc = 16_000.0 }
            val e = DspEngine(cx = CrystalX(), rp = rp, limiter = TruePeakLimiter()).apply { configure(fs, 2) }
            val p1 = DspParams(crystalX = effects, renovaPure = effects, eq = EqParams(EqPreset.AIRY.builtinGains!!))
            val p2 = DspParams(crystalX = effects, renovaPure = effects, eq = EqParams(EqPreset.VOICE.builtinGains!!))
            e.setParams(p1)
            val x = Signals.interleave(Signals.mix(fs, fs, 1), Signals.mix(fs, fs, 2))
            val buf = FloatArray(512)
            fun blocks(count: Int) {
                var f = 0
                repeat(count) { k ->
                    e.setParams(if ((k / 500) % 2 == 0) p1 else p2)
                    System.arraycopy(x, (f % (fs - 256)) * 2, buf, 0, 512)
                    e.process(buf, 256)
                    f += 256
                }
            }
            blocks(30_000) // warm-up: past the JIT's recompilations of the switching paths
            val id = Thread.currentThread().id
            val before = bean.getThreadAllocatedBytes(id)
            blocks(10_000)
            // Read before building the message: a string template's first run bootstraps its concatenation (it allocates).
            val allocated = bean.getThreadAllocatedBytes(id) - before
            assertEquals("bytes allocated (effects $effects)", 0L, allocated)
        }
    }

    // The engine's latency is the equalizer's too: biquads add no delay (the sink's constant-L contract).
    @Test fun `the equalizer adds no latency`() {
        for (rate in intArrayOf(44_100, 48_000, 96_000, 192_000)) {
            val e = engine()
            e.configure(rate, 2)
            assertEquals(DspEngine.latencyFor(rate), e.latency)
        }
    }
}
