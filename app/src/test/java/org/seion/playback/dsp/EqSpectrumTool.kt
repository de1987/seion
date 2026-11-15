package org.seion.playback.dsp

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.seion.playback.dsp.testutil.Signals
import org.seion.playback.dsp.testutil.WavIo

/**
 * An offline spectrum-verification renderer for the equalizer, skipped unless `-Pseion.eq.render=<dir>`. It renders
 * pink noise through the production engine (the same `DspEngine` the sink runs, limiter included, the other effects
 * off) for the flat reference, each band boosted +6 dB on its own, and every preset, and writes one WAV per render
 * plus `applied.json` (the exact curve each render had, headroom included). The Python side of the check FFTs the
 * renders and compares the measured gain against the applied curve.
 */
class EqSpectrumTool {
    @Test fun render() {
        val out = System.getProperty("seion.eq.render")
        assumeTrue(out != null)
        val dir = File(out!!).apply { mkdirs() }
        val fs = 48_000
        val ch = 2
        val mono = Signals.pink(fs * 8, 11, 0.1)
        val stereo = Signals.stereo(mono)
        val flat = FloatArray(EqBands.COUNT)
        val renders = LinkedHashMap<String, FloatArray>()
        renders["off"] = flat
        for (b in 0 until EqBands.COUNT) {
            renders["band$b"] = flat.copyOf().also { it[b] = 6f }
        }
        for (p in listOf(EqPreset.AIRY, EqPreset.LIVELY, EqPreset.WARM, EqPreset.SOFT, EqPreset.VOICE)) {
            renders[p.name.lowercase()] = p.builtinGains!!.copyOf()
        }
        val applied = StringBuilder("{\"fs\": $fs, \"channels\": $ch, \"renders\": {\n")
        var first = true
        for ((id, gains) in renders) {
            val e = DspEngine(cx = CrystalX(), rp = RenovaPure(), limiter = TruePeakLimiter()).apply { configure(fs, ch) }
            e.setParams(DspParams(eq = EqParams(gains)))
            val l = e.latency
            val y = FloatArray(stereo.size + l * ch)
            System.arraycopy(stereo, 0, y, 0, stereo.size)
            var f = 0
            val buf = FloatArray(4096)
            while (f < y.size / ch) {
                val n = minOf(2048, y.size / ch - f)
                System.arraycopy(y, f * ch, buf, 0, n * ch)
                e.process(buf, n)
                System.arraycopy(buf, 0, y, f * ch, n * ch)
                f += n
            }
            WavIo.write16(File(dir, "$id.wav"), fs, ch, y.copyOfRange(l * ch, y.size))
            if (!first) applied.append(",\n")
            first = false
            applied.append("    \"$id\": [${gains.joinToString(",")}]")
        }
        applied.append("\n}}\n")
        File(dir, "applied.json").writeText(applied.toString())
        println("eq spectrum tool: ${renders.size} renders -> $dir")
    }
}
