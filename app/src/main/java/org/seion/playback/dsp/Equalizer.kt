package org.seion.playback.dsp

import org.seion.playback.dsp.core.Biquad
import org.seion.playback.dsp.core.FastMath

/**
 * The ten-band graphic equalizer: the band centres, the gain range and the built-in preset curves.
 *
 * All bands are RBJ "Audio EQ Cookbook" peaking biquads (the graphic-equalizer convention; the end bands are peaks
 * like the rest, not shelves). Q is √2, the octave-band convention for centres one octave apart. The curves below are
 * Seion's own voicing: gentle, named-intent shapes of at most ±4 dB, every value on the 0.5 dB grid.
 */
object EqBands {
    /** ISO octave centres, 31 Hz to 16 kHz. */
    val HZ = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

    const val COUNT = 10
    const val GAIN_MIN_DB = -10f
    const val GAIN_MAX_DB = 10f
    const val GAIN_STEP_DB = 0.5f

    /** Q = √2 ≈ 1.41: neighbouring bands meet at about their −3 dB points. */
    val Q = Math.sqrt(2.0)

    fun onGrid(gainDb: Float): Boolean = gainDb.toDouble() == Math.rint(gainDb / GAIN_STEP_DB.toDouble()) * GAIN_STEP_DB &&
        gainDb >= GAIN_MIN_DB &&
        gainDb <= GAIN_MAX_DB
}

/** A flat curve when called without values, else a copy (enum constructors cannot touch the companion). */
private fun floats(vararg g: Float): FloatArray? = if (g.isEmpty()) FloatArray(EqBands.COUNT) else g.copyOf()

/**
 * The preset list of the Equalizer section, in picker order. [OFF] is the flat curve (no adjustment); the two
 * custom slots start flat and are edited in place on the Sound screen (their gains live in the settings, not here —
 * the arrays of the custom entries are placeholders).
 */
enum class EqPreset(val builtinGains: FloatArray?) {
    OFF(floats()),

    /** Airy: a gentle lift of the two top octaves for more air and attack; the bass stays put. */
    AIRY(floats(0f, 0f, 0f, 0f, 0f, 0.5f, 1f, 2f, 3f, 4f)),

    /** Lively: a broad presence hump centred on 2 kHz; the mids and highs step forward. */
    LIVELY(floats(0f, 0f, 0f, 0.5f, 1.5f, 2.5f, 3f, 2.5f, 2f, 1.5f)),

    /** Warm: a touch of warmth below 250 Hz while the top two octaves are eased down. */
    WARM(floats(0.5f, 1f, 1f, 0.5f, 0f, -0.5f, -1f, -2f, -3f, -3.5f)),

    /** Soft: a downward tilt from the bass to the treble; the whole sound sits further back. */
    SOFT(floats(0.5f, 0.5f, 0.5f, 0f, -0.5f, -1f, -1.5f, -2f, -2.5f, -2.5f)),

    /** Voice: the lows eased off and a lift through 1–4 kHz, where the words are. */
    VOICE(floats(-1f, -1f, -0.5f, 0f, 1f, 2f, 2.5f, 1.5f, 0.5f, 0f)),

    /** Custom 1: edited in place on the Sound screen; flat until shaped. */
    CUSTOM1(null),

    /** Custom 2: edited in place on the Sound screen; flat until shaped. */
    CUSTOM2(null);

    val custom: Boolean get() = builtinGains == null

    companion object {
        fun byName(name: String?): EqPreset = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * One equalizer curve as the DSP control snapshot takes it: [EqBands.COUNT] band gains in dB. Value semantics
 * (content equality), so the settings pipeline can deduplicate snapshots; immutable in practice, treated as read-only
 * after construction.
 */
class EqParams(val gains: FloatArray) {
    init {
        require(gains.size == EqBands.COUNT) { "expected ${EqBands.COUNT} band gains, got ${gains.size}" }
    }

    override fun equals(other: Any?): Boolean = other is EqParams && gains.contentEquals(other.gains)

    override fun hashCode(): Int = gains.contentHashCode()

    override fun toString(): String = gains.joinToString(",")

    companion object {
        val FLAT = EqParams(FloatArray(EqBands.COUNT))
    }
}

/**
 * The equalizer stage: one peaking biquad per band per channel (double coefficients, double per-channel state, the
 * `core/` primitives), placed after RenovaPure's output and before CrystalX+.
 *
 * Coefficients are recomputed at the control rate (32 samples) from gains interpolated toward the target over 30 ms —
 * the cheap option for preset switches: recomputing from interpolated *gains* is always stable (a crossfade between
 * two coefficient sets is not), and it costs ten `FastMath.exp2` per control block, never on the per-sample path.
 * Band changes are click-free because the filter morphs continuously through stable designs; the peak gain at a
 * centre is exactly the design gain at every rate (an RBJ peaking property), and only the width warps: the 16 kHz
 * band's −3 dB span is 14.7–17.1 kHz at 44.1 kHz and 14.5–17.4 kHz at 48 kHz instead of the ideal octave (the
 * bilinear squeeze towards Nyquist; the Python reference numbers are frozen in frozen-eq.json).
 *
 * Headroom: while any band is boosted, the stage's input is pre-gained by −(largest boost) so a shaped curve does not
 * drive the shared limiter all the time; at a boosted centre the net gain is then exactly 0 dB. Adjacent boosts sum:
 * two neighbouring bands at +10 dB reach +12.1 dB between their centres (measured, and 15.1 dB with every band at
 * +10), so a boosted curve can still cross the ceiling — the engine keeps the shared limiter in whenever a band is
 * positive and holds the band ramp until it is fully in ([limiterReady]), like a ReplayGain rise.
 *
 * A band at exactly 0 dB is an identity filter to the bit (its numerator equals its denominator), and the whole stage
 * is skipped while flat (the engine's idle copy path, bit-exact).
 */
class Equalizer {
    private val bands = Array(EqBands.COUNT) { Biquad() }

    /** cos(w0) and −2·cos(w0) per band, and alpha = sin(w0)/(2Q); configure-time only (StrictMath). */
    private val m2cw = DoubleArray(EqBands.COUNT)
    private val alpha = DoubleArray(EqBands.COUNT)

    // Control-rate state: ramp start/target gains (dB), progress, the headroom gain.
    private val fromDb = DoubleArray(EqBands.COUNT)
    private val toDb = DoubleArray(EqBands.COUNT)
    private val curDb = DoubleArray(EqBands.COUNT)
    private var progress = 1.0
    private var rampStep = 0.0
    private var hgFrom = 1.0
    private var hgTo = 1.0
    private var hgCur = 1.0
    private var anyTarget = false
    private var anyTargetBoost = false

    /** The engine sets this before [process]: false while a boosting curve must wait for the limiter. */
    var limiterReady = true

    /** Test hook: the automatic headroom (off in the design tests, which measure the band gains alone). */
    internal var headroomEnabled = true

    private var ch = 2
    private var ctrlPos = 0

    /** The stage must run (some band is moving or set, or the headroom is active). */
    var engaged = false
        private set

    /** Any current or target band gain is positive: the shared limiter must be in. */
    var boosts = false
        private set

    /** The largest current band gain in dB (negative when the curve only cuts). */
    var maxBandDb = 0.0
        private set

    fun configure(fs: Int, ch: Int) {
        this.ch = ch
        for (b in 0 until EqBands.COUNT) {
            val w0 = 2 * Math.PI * EqBands.HZ[b] / fs
            m2cw[b] = -2 * StrictMath.cos(w0)
            alpha[b] = StrictMath.sin(w0) / (2 * EqBands.Q)
        }
        rampStep = CONTROL / (DspEngine.RAMP_S * fs)
        reset()
    }

    /** Seek: filter histories zeroed (the engine's fade-in covers the restart); gains and ramps are kept. */
    fun flush() {
        for (b in bands) b.reset()
        ctrlPos = 0
    }

    /** Everything, including the curve. */
    fun reset() {
        fromDb.fill(0.0)
        toDb.fill(0.0)
        curDb.fill(0.0)
        progress = 1.0
        hgFrom = 1.0
        hgTo = 1.0
        hgCur = 1.0
        anyTarget = false
        anyTargetBoost = false
        engaged = false
        boosts = false
        maxBandDb = 0.0
        ctrlPos = 0
        for (b in bands) b.reset()
    }

    /**
     * The curve the stage heads for (null = off, flat). Called from the engine's setParams on the audio thread: no
     * allocation, no JDK pow/exp — [FastMath] only, and only when the target actually changed.
     */
    fun setTarget(gains: FloatArray?) {
        var changed = false
        if (gains == null) {
            for (b in 0 until EqBands.COUNT) {
                if (toDb[b] != 0.0) changed = true
                toDb[b] = 0.0
            }
        } else {
            for (b in 0 until EqBands.COUNT) {
                val v = gains[b].toDouble()
                if (v != toDb[b]) changed = true
                toDb[b] = v
            }
        }
        if (changed) retarget()
    }

    /** Captures the current interpolated curve as the ramp start and recomputes the headroom target. */
    private fun retarget() {
        var max = 0.0
        anyTarget = false
        anyTargetBoost = false
        for (b in 0 until EqBands.COUNT) {
            fromDb[b] = curDb[b]
            val t = toDb[b]
            if (t != 0.0) anyTarget = true
            if (t > max) max = t
            if (t > 0.0) anyTargetBoost = true
        }
        hgFrom = hgCur
        hgTo = if (headroomEnabled && max > 0.0) FastMath.fromDb20(-max) else 1.0
        progress = 0.0
        boosts = anyTargetBoost || maxOfCur() > 0.0
        engaged = anyTarget || hgTo != 1.0 || maxOfCur() != 0.0 || hgCur != 1.0
    }

    private fun maxOfCur(): Double {
        var m = 0.0
        for (b in 0 until EqBands.COUNT) if (curDb[b] > m) m = curDb[b]
        return m
    }

    /** Processes [frames] interleaved frames of [y1] in place. */
    fun process(y1: FloatArray, frames: Int) {
        val c = ch
        var i = 0
        for (f in 0 until frames) {
            for (k in 0 until c) {
                var v = y1[i + k] * hgCur
                for (b in 0 until EqBands.COUNT) v = bands[b].process(v, k)
                y1[i + k] = v.toFloat()
            }
            i += c
            if (++ctrlPos == CONTROL) {
                ctrlPos = 0
                controlUpdate()
            }
        }
        for (b in bands) b.flushDenormals()
    }

    /**
     * Control rate (32 samples, a grid that runs continuously across calls): the gains and the headroom move toward
     * their targets and the coefficients follow. A boosting curve waits while the limiter is not fully in.
     */
    private fun controlUpdate() {
        if (progress >= 1.0 || !limiterReady) return
        progress = minOf(1.0, progress + rampStep)
        val p = progress
        var anyCur = false
        var maxCur = 0.0
        for (b in 0 until EqBands.COUNT) {
            // At p = 1 the gains snap to their exact targets (a 0 dB band must be an identity filter to the bit).
            val db = if (p >= 1.0) toDb[b] else fromDb[b] + (toDb[b] - fromDb[b]) * p
            curDb[b] = db
            if (db != 0.0) anyCur = true
            if (db > maxCur) maxCur = db
            // A = 10^(db/40) = 2^(db·log2(10)/40), via FastMath (never on the per-sample path); exactly 1 at 0 dB.
            val a = if (db == 0.0) 1.0 else FastMath.exp2(db * A_EXP)
            val aa = alpha[b] * a
            val ad = alpha[b] / a
            val a0 = 1.0 + ad
            bands[b].set((1.0 + aa) / a0, m2cw[b] / a0, (1.0 - aa) / a0, m2cw[b] / a0, (1.0 - ad) / a0)
        }
        hgCur = hgFrom + (hgTo - hgFrom) * p
        maxBandDb = maxCur
        engaged = anyCur || anyTarget || hgCur != 1.0 || hgTo != 1.0
        boosts = anyTargetBoost || maxCur > 0.0
    }

    /** Test view: the settled biquad coefficients of [band] as (b0, b1, b2, a1, a2). */
    internal fun coefficients(band: Int): DoubleArray =
        doubleArrayOf(bands[band].b0, bands[band].b1, bands[band].b2, bands[band].a1, bands[band].a2)

    companion object {
        const val CONTROL = 32

        /** log2(10)/40: dB → the RBJ amplitude parameter A = 10^(db/40). */
        private const val A_EXP = 0.08304820237218405
    }
}
