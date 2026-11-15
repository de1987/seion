package org.seion.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.seion.R
import org.seion.playback.dsp.EqBands
import org.seion.playback.dsp.EqPreset
import org.seion.settings.SeionSettings
import org.seion.ui.theme.LocalAccent
import org.seion.ui.theme.Roboto
import org.seion.ui.theme.SeionColors
import org.seion.ui.theme.SeionType

/** The slider height of one band: ±10 dB travel over this many dp. */
internal val EQ_SLIDER_HEIGHT = 168.dp

/** One decimal, "+3.5" / "−2.0" (a true minus sign, like the pre-amp's readout). */
internal fun signedDb1(db: Float): String = when {
    db > 0f -> "+%.1f".format(java.util.Locale.ROOT, db)
    db < 0f -> "\u2212%.1f".format(java.util.Locale.ROOT, -db)
    else -> "0.0"
}

/**
 * The Equalizer section's band panel: the readout of the focused band, the ten vertical sliders with their frequency
 * labels over a dotted 0 dB line, and the editing hint. The sliders shape the selected custom slot in place; a
 * built-in preset shows its curve read-only. Seion's own drawing throughout: a slim capsule track, a flat thumb bar,
 * the accent colour of the current cover for the filled part.
 */
@Composable
internal fun EqPanel(preset: EqPreset, settings: SeionSettings, onCustomBand: (FloatArray) -> Unit, modifier: Modifier = Modifier) {
    val editable = preset.custom
    var edit by remember(preset) { mutableStateOf<FloatArray?>(null) }
    val stored = if (preset == EqPreset.CUSTOM2) settings.eqCustomCurve(EqPreset.CUSTOM2) else settings.eqCustomCurve(EqPreset.CUSTOM1)

    // The local edit stays shown until the settings round-trip delivers the same curve (no snap-back flicker).
    androidx.compose.runtime.LaunchedEffect(stored) {
        if (edit != null && stored.contentEquals(edit)) edit = null
    }
    val shown = edit ?: (preset.builtinGains ?: stored)
    var focused by remember(preset) { mutableIntStateOf(shown.indices.maxByOrNull { kotlin.math.abs(shown[it]) } ?: 0) }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(SeionColors.Panel)
            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
    ) {
        val freq = stringResource(bandLabelRes(focused))
        val value = stringResource(R.string.eq_db_value, signedDb1(shown[focused]))
        Text(
            stringResource(R.string.eq_band_readout, freq, value),
            style = SeionType.RowTitle.copy(fontSize = 13.sp),
            modifier = Modifier
                .padding(bottom = 10.dp)
                .testTag("eq_readout")
        )
        // The sliders and the dotted 0 dB reference line behind them, in one layer.
        Box(
            Modifier
                .fillMaxWidth()
                .height(EQ_SLIDER_HEIGHT)
        ) {
            val line = SeionColors.Faint
            Canvas(Modifier.matchParentSize()) {
                val y = size.height / 2
                drawLine(
                    line,
                    Offset(4f, y),
                    Offset(size.width - 4f, y),
                    strokeWidth = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 7f)),
                    cap = StrokeCap.Round
                )
            }
            Row(Modifier.fillMaxWidth()) {
                for (band in 0 until EqBands.COUNT) {
                    EqBandSlider(
                        valueDb = shown[band],
                        enabled = editable,
                        band = band,
                        onChange = { db ->
                            focused = band
                            val next = (edit ?: shown.copyOf()).also { it[band] = db }
                            edit = next
                        },
                        onCommit = {
                            edit?.let { curve -> onCustomBand(curve) }
                            edit = null
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            for (band in 0 until EqBands.COUNT) {
                Text(
                    stringResource(bandLabelRes(band)),
                    color = if (editable) SeionColors.Secondary else SeionColors.Faint,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontFamily = Roboto,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(
            stringResource(if (editable) R.string.eq_band_hint_custom else R.string.eq_band_hint_fixed),
            style = SeionType.RowSub.copy(fontSize = 12.sp, lineHeight = 16.sp),
            modifier = Modifier.padding(top = 10.dp)
        )
    }
}

/**
 * One vertical slider: a slim capsule track, filled from the dotted 0 dB line to the thumb, a flat thumb bar. Drags
 * move in 0.5 dB steps; TalkBack reads the band, its value, and the range, with custom actions for the steps.
 */
@Composable
private fun EqBandSlider(
    valueDb: Float,
    enabled: Boolean,
    band: Int,
    onChange: (Float) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccent.current
    var heightPx by remember { mutableIntStateOf(0) }
    fun quantise(db: Float): Float = (db / EqBands.GAIN_STEP_DB).roundToInt() * EqBands.GAIN_STEP_DB
    val a11yBand = stringResource(R.string.eq_band_a11y, stringResource(bandHzRes(band)))
    val a11yValue = stringResource(R.string.eq_db_value, signedDb1(valueDb))
    val a11yUp = stringResource(R.string.eq_band_increase)
    val a11yDown = stringResource(R.string.eq_band_decrease)
    Box(
        modifier
            .height(EQ_SLIDER_HEIGHT)
            .padding(horizontal = 3.dp)
            .alpha(if (enabled) 1f else 0.65f)
            .onSizeChanged { heightPx = it.height }
            .draggable(
                state = rememberDraggableState { delta ->
                    if (heightPx > 0 && enabled) {
                        val db = quantise(valueDb - delta / heightPx * (EqBands.GAIN_MAX_DB - EqBands.GAIN_MIN_DB))
                        if (db != valueDb) onChange(db.coerceIn(EqBands.GAIN_MIN_DB, EqBands.GAIN_MAX_DB))
                    }
                },
                orientation = Orientation.Vertical,
                enabled = enabled,
                onDragStarted = { },
                onDragStopped = { if (enabled) onCommit() }
            )
            .semantics(mergeDescendants = true) {
                contentDescription = a11yBand
                stateDescription = a11yValue
                progressBarRangeInfo = ProgressBarRangeInfo(
                    (valueDb - EqBands.GAIN_MIN_DB) / (EqBands.GAIN_MAX_DB - EqBands.GAIN_MIN_DB),
                    0f..1f,
                    39
                )
                customActions = listOf(
                    CustomAccessibilityAction(a11yUp) {
                        if (enabled) {
                            onChange(quantise(valueDb + EqBands.GAIN_STEP_DB).coerceAtMost(EqBands.GAIN_MAX_DB))
                            onCommit()
                        }
                        true
                    },
                    CustomAccessibilityAction(a11yDown) {
                        if (enabled) {
                            onChange(quantise(valueDb - EqBands.GAIN_STEP_DB).coerceAtLeast(EqBands.GAIN_MIN_DB))
                            onCommit()
                        }
                        true
                    }
                )
            }
            .testTag("eq_band_$band")
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val track = w * 0.34f
            val x = (w - track) / 2
            val thumbH = 5.dp.toPx()
            val thumbW = w * 0.86f
            fun yOf(db: Float): Float {
                val f = (db - EqBands.GAIN_MIN_DB) / (EqBands.GAIN_MAX_DB - EqBands.GAIN_MIN_DB)
                return (1 - f) * size.height
            }
            val zeroY = yOf(0f)
            val thumbY = yOf(valueDb)
            // track
            drawRoundRect(
                SeionColors.Faint.copy(alpha = 0.35f),
                topLeft = Offset(x, 0f),
                size = Size(track, size.height),
                cornerRadius = CornerRadius(track / 2)
            )
            // fill from the 0 dB line to the thumb
            val top = minOf(zeroY, thumbY)
            val fillH = maxOf(1f, kotlin.math.abs(thumbY - zeroY))
            drawRoundRect(
                if (enabled) accent else SeionColors.Secondary,
                topLeft = Offset(x, top),
                size = Size(track, fillH),
                cornerRadius = CornerRadius(track / 2)
            )
            // thumb bar
            drawRoundRect(
                if (enabled) SeionColors.Ink else SeionColors.Secondary,
                topLeft = Offset((w - thumbW) / 2, thumbY - thumbH / 2),
                size = Size(thumbW, thumbH),
                cornerRadius = CornerRadius(thumbH / 2)
            )
        }
    }
}

/** The short slider label of [band] ("31" … "16 k"). */
internal fun bandLabelRes(band: Int): Int = when (band) {
    0 -> R.string.eq_band_label_0
    1 -> R.string.eq_band_label_1
    2 -> R.string.eq_band_label_2
    3 -> R.string.eq_band_label_3
    4 -> R.string.eq_band_label_4
    5 -> R.string.eq_band_label_5
    6 -> R.string.eq_band_label_6
    7 -> R.string.eq_band_label_7
    8 -> R.string.eq_band_label_8
    else -> R.string.eq_band_label_9
}

/** The full frequency for accessibility ("31 Hz" … "16 kHz"). */
internal fun bandHzRes(band: Int): Int = when (band) {
    0 -> R.string.eq_band_hz_0
    1 -> R.string.eq_band_hz_1
    2 -> R.string.eq_band_hz_2
    3 -> R.string.eq_band_hz_3
    4 -> R.string.eq_band_hz_4
    5 -> R.string.eq_band_hz_5
    6 -> R.string.eq_band_hz_6
    7 -> R.string.eq_band_hz_7
    8 -> R.string.eq_band_hz_8
    else -> R.string.eq_band_hz_9
}

/** The preset's picker label. */
internal fun presetLabelRes(preset: EqPreset): Int = when (preset) {
    EqPreset.OFF -> R.string.eq_preset_off
    EqPreset.AIRY -> R.string.eq_preset_airy
    EqPreset.LIVELY -> R.string.eq_preset_lively
    EqPreset.WARM -> R.string.eq_preset_warm
    EqPreset.SOFT -> R.string.eq_preset_soft
    EqPreset.VOICE -> R.string.eq_preset_voice
    EqPreset.CUSTOM1 -> R.string.eq_preset_custom1
    EqPreset.CUSTOM2 -> R.string.eq_preset_custom2
}

/** The preset's second line in the picker. */
internal fun presetSummaryRes(preset: EqPreset): Int = when (preset) {
    EqPreset.OFF -> R.string.eq_preset_off_summary
    EqPreset.AIRY -> R.string.eq_preset_airy_summary
    EqPreset.LIVELY -> R.string.eq_preset_lively_summary
    EqPreset.WARM -> R.string.eq_preset_warm_summary
    EqPreset.SOFT -> R.string.eq_preset_soft_summary
    EqPreset.VOICE -> R.string.eq_preset_voice_summary
    EqPreset.CUSTOM1 -> R.string.eq_preset_custom_summary
    EqPreset.CUSTOM2 -> R.string.eq_preset_custom_summary
}
