package org.seion.ui

import android.app.Application
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.seion.ui.components.NoCoverArt
import org.seion.ui.components.NoCoverColors

/**
 * The ambient session square (the no-cover redesign's gradient-only variant A): the ink tile, no mark, and the accent's
 * soft wash — full strength from the left edge to 93/512 of the width, an ease-out `(1 - t)^1.5` fall to pure ink at
 * 294/512. A car blurs the session artwork into its now-playing background: the wash must be the only energy, and it
 * must survive that blur as a calm band instead of the glyph tile's concentrated spots.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoCoverArtAmbientTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `the wash is the variant A band, the rest is pure ink`() {
        val bmp = NoCoverArt.paintAmbient(512)
        assertEquals(512, bmp.width)
        assertEquals(512, bmp.height)
        // Full strength across the plateau (x < 93), any row.
        for (x in intArrayOf(0, 30, 92)) near(bmp.getPixel(x, 10), wash())
        // The ease-out falls monotonically towards pure ink at 294.
        val r = { x: Int -> bmp.getPixel(x, 10) shr 16 and 0xFF }
        assertTrue(r(150) in 1 until r(100))
        assertTrue(r(250) in 1 until r(150))
        assertEquals(NoCoverColors.Tile.toArgb(), bmp.getPixel(294, 10))
        assertEquals(NoCoverColors.Tile.toArgb(), bmp.getPixel(511, 10))
        // No mark: the glyph tile's note would sit at the centre; here it stays ink (the wash's tail is < 4/255 there).
        assertTrue(between(bmp.getPixel(256, 256), NoCoverColors.Tile.toArgb(), wash()))
    }

    @Test fun `the spec scales with the size and stays cacheable`() {
        val small = NoCoverArt.paintAmbient(256)
        assertEquals(256, small.width)
        // The plateau (46/256) and the end (147/256) keep their fractions of the width.
        near(small.getPixel(20, 5), wash())
        assertEquals(NoCoverColors.Tile.toArgb(), small.getPixel(150, 5))
        // The producer renders once per process and hands out the same bitmap, like the glyph tile's.
        val first = NoCoverArt.ambient(context, 512)
        val second = NoCoverArt.ambient(context, 512)
        assertEquals(512, first.width)
        assertSame(first, second)
        near(first.getPixel(30, 30), wash())
    }

    /** The wash's full-strength blend: [NoCoverColors.Accent] at alpha 0.16 (the painter's 40/255) over the tile. */
    private fun wash(): Int {
        val alpha = (0.16f * 255f).toInt() / 255f
        fun mix(shift: Int): Int {
            val accent = NoCoverColors.Accent.toArgb() shr shift and 0xFF
            val tile = NoCoverColors.Tile.toArgb() shr shift and 0xFF
            return (accent * alpha + tile * (1f - alpha)).roundToInt().coerceIn(0, 255)
        }
        return Color.argb(255, mix(16), mix(8), mix(0))
    }

    /** [actual] lands within 2 values of [expected]'s channels (the blitter rounds premultiplied per pixel). */
    private fun near(actual: Int, expected: Int) {
        for (shift in intArrayOf(16, 8, 0)) {
            val a = actual shr shift and 0xFF
            val e = expected shr shift and 0xFF
            assertTrue("$actual vs $expected at channel $shift", abs(a - e) <= 2)
        }
    }

    /** [actual] sits between [low] and [high] per channel (the wash's tail fades from the wash towards the ink). */
    private fun between(actual: Int, high: Int, low: Int): Boolean {
        for (shift in intArrayOf(16, 8, 0)) {
            val a = actual shr shift and 0xFF
            val hi = high shr shift and 0xFF
            val lo = low shr shift and 0xFF
            if (a !in lo..hi && a !in hi..lo) return false
        }
        return true
    }
}
