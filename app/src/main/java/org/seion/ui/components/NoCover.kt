package org.seion.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import kotlin.math.pow
import org.seion.R

/**
 * The "no cover" placeholder: the launcher icon in miniature. The tile is the icon's ink [Tile]; in the centre a
 * smooth eighth note (`ic_no_cover_glyph`, design/no-cover/) painted with the icon's amber-to-coral gradient,
 * top-left to bottom-right across the mark (the gradient lives in the drawable: it is drawn untinted). No border, no
 * noise; the corner is the cover's own.
 */
object NoCoverColors {
    /** The tile: the launcher tile's ink (`seion_icon_tile`, also the splash icon background). */
    val Tile = Color(0xFF16171A)

    /** The mark's gradient stop 0 (top-left), the launcher disc's amber (7.21:1 or more on [Tile] with [Coral]). */
    val Amber = Color(0xFFFFC453)

    /** The mark's gradient stop 1 (bottom-right), the launcher disc's coral. */
    val Coral = Color(0xFFFF7F5C)

    /** The gradient's midpoint, the "swatch" the two colours below are derived from. */
    val Mid = Color(0xFFFFA258)

    /**
     * Shuffle/repeat accent when the current track has no art: [Mid] through `AmbientRepository.accentFrom`, as a warm
     * orange cover would get (NoCoverTest pins it to the rule). The mark's colours, not the ink: the UI stays warm.
     */
    val Accent = Color(0xFFEBA670)

    /** Classic background gradient start and the browse screens' faint top tint: [Mid] through `ClassicGradient.baseColour`. */
    val ClassicBase = Color(0xFFC25600)
}

/** The tile at a fixed [size]. */
@Composable
fun NoCoverTile(size: Dp, modifier: Modifier = Modifier, corner: Dp = 0.dp) = NoCoverTile(modifier.size(size), corner)

/** The tile filling [modifier]'s bounds; the glyph is drawn at the full tile size (its own viewport centres it). */
@Composable
fun NoCoverTile(modifier: Modifier = Modifier, corner: Dp = 0.dp) {
    val description = stringResource(R.string.no_cover)
    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(NoCoverColors.Tile)
    ) {
        Image(
            painterResource(R.drawable.ic_no_cover_glyph),
            contentDescription = description,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * The tile as a bitmap, rendered once per process (at the first size asked for) and kept in memory: the ink tile with
 * the gradient note, as [NoCoverTile] draws it, for the media-session artwork. "Seion Infinite" without a cover is
 * `ui/ambient/NoCoverGlow` (the ink with a soft top glow), not this bitmap.
 */
object NoCoverArt {
    @Volatile private var cached: Bitmap? = null

    @Volatile private var ambientCached: Bitmap? = null

    /** The tile with its mark: the media-session artwork (panel, lock screen, Bluetooth) of a track without art. */
    fun bitmap(context: Context, px: Int = 512): Bitmap = cached ?: synchronized(this) {
        cached ?: render(context, px).also { cached = it }
    }

    /**
     * The ambient variant ([paintAmbient]) at [px], cached like [bitmap]: the media-session square of a track without
     * art on surfaces a car blurs (the now-playing background is the blurred artwork itself, and the mark's two
     * dense noteheads survive the blur as bright spots).
     */
    fun ambient(context: Context, px: Int = 512): Bitmap = ambientCached ?: synchronized(this) {
        ambientCached ?: paintAmbient(px).also { ambientCached = it }
    }

    /**
     * The ambient session square's painter, reusable at any size: the ink tile, no mark, and a soft horizontal wash of
     * [NoCoverColors.Accent] that fades out from the left edge — the no-cover redesign's gradient-only variant
     * (variant A): the wash at alpha [WASH_ALPHA] at full strength to [WASH_PLATEAU] of the width, then an ease-out
     * `(1 - t)^1.5` fall to pure ink at [WASH_END], so a car's blur of this bitmap renders a calm left band, not spots.
     */
    fun paintAmbient(px: Int): Bitmap {
        val bmp = createBitmap(px, px).apply { eraseColor(NoCoverColors.Tile.toArgb()) }
        val canvas = Canvas(bmp)
        val paint = Paint().apply { color = NoCoverColors.Accent.toArgb() }
        val plateau = px * WASH_PLATEAU
        val end = px * WASH_END
        for (x in 0 until px) {
            val t = ((x - plateau) / (end - plateau)).coerceIn(0f, 1f)
            val alpha = (WASH_ALPHA * 255f * (1f - t).pow(1.5f)).toInt().coerceIn(0, 255)
            if (alpha == 0) continue
            paint.alpha = alpha
            canvas.drawRect(x.toFloat(), 0f, (x + 1).toFloat(), px.toFloat(), paint)
        }
        return bmp
    }

    private fun render(context: Context, px: Int): Bitmap {
        val bmp = createBitmap(px, px).apply { eraseColor(NoCoverColors.Tile.toArgb()) }
        val canvas = Canvas(bmp)
        ContextCompat.getDrawable(context, R.drawable.ic_no_cover_glyph)?.mutate()?.apply {
            setBounds(0, 0, px, px)
            draw(canvas)
        }
        return bmp
    }

    /**
     * The wash's shape, as fractions of the design tile (512 px): alpha 0.16 of [NoCoverColors.Accent] over the ink,
     * held from the left edge to 93/512 (which a car's centre-crop puts at its screen edge), fading to 0 by 294/512.
     */
    private const val WASH_ALPHA = 0.16f
    private const val WASH_PLATEAU = 93f / 512f
    private const val WASH_END = 294f / 512f
}
