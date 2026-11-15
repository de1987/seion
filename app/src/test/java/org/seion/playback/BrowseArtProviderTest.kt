package org.seion.playback

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import java.io.FileNotFoundException
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.seion.ui.components.NoCoverArt
import org.seion.ui.components.NoCoverColors

/**
 * The covers of the browse tree, served to cars and other browsers. A track's cover loads over the library; the fixed
 * no-cover paths serve the tile itself (`n/0`, the glyph tile the browse tree shows) and its ambient variant
 * (`n/ambient`, the square session items without a cover carry), so an item always resolves a cover instead of leaving
 * the browser its colourful placeholder. Read-only, like every path of this authority.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowseArtProviderTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val provider = Robolectric.setupContentProvider(BrowseArtProvider::class.java)

    private fun uri(first: String, second: String) =
        Uri.Builder().scheme("content").authority(BrowseArtProvider.AUTHORITY).appendPath(first).appendPath(second).build()

    /**
     * The provider writes its pipe from another thread ([ContentProvider.openPipeHelper]); reading before the writer's
     * first bytes land reports an immediate end of stream, so wait for the writer before each read.
     */
    private fun read(first: String, second: String): android.graphics.Bitmap = read(uri(first, second))

    private fun read(uri: Uri): android.graphics.Bitmap {
        repeat(8) {
            provider.openFile(uri, "r").use { pfd ->
                Thread.sleep(150)
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
                if (bytes.isNotEmpty()) {
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: throw AssertionError("a non-empty cover stream must decode")
                }
            }
        }
        throw AssertionError("the cover stream stayed empty")
    }

    @Test fun `the fixed no-cover path serves the ink tile at 512 px`() {
        val bmp = read("n", "0")
        assertEquals(512, bmp.width)
        assertEquals(512, bmp.height)
        assertEquals(512, NoCoverArt.bitmap(context, 512).width)
        // The tile's ink corner to corner; JPEG shifts a few values per channel.
        near(bmp.getPixel(4, 4), NoCoverColors.Tile.toArgb())
        near(bmp.getPixel(507, 4), NoCoverColors.Tile.toArgb())
        near(bmp.getPixel(4, 507), NoCoverColors.Tile.toArgb())
        // Any n/… path serves the same bitmap.
        val again = read("n", "123")
        assertEquals(512, again.width)
        near(again.getPixel(4, 4), NoCoverColors.Tile.toArgb())
    }

    @Test fun `the ambient path serves the ambient square and the glyph tile stays put`() {
        val ambient = read("n", "ambient")
        assertEquals(512, ambient.width)
        assertEquals(512, ambient.height)
        // The wash at its full strength from the left edge, pure ink past the wash's end: the redesign's variant A
        // (alpha 0.16 of the accent over the ink, plateau to 93/512, ease-out to 294/512). The right corners stay ink.
        near(ambient.getPixel(4, 4), washPeak())
        near(ambient.getPixel(4, 507), washPeak())
        near(ambient.getPixel(507, 4), NoCoverColors.Tile.toArgb())
        near(ambient.getPixel(507, 507), NoCoverColors.Tile.toArgb())
        near(ambient.getPixel(30, 30), washPeak())
        near(ambient.getPixel(350, 30), NoCoverColors.Tile.toArgb())
        // The glyph tile at the same pixel is plain ink: the variant is what differs, not a re-render of the tile.
        val glyph = read("n", "0")
        near(glyph.getPixel(30, 30), NoCoverColors.Tile.toArgb())
        // Any n/ambient… path serves the same bitmap (a real third segment: appendPath encodes a literal '/').
        val again = read(BrowseArtProvider.noCoverAmbient().buildUpon().appendPath("2").build())
        near(again.getPixel(30, 30), washPeak())
    }

    @Test fun `the fixed paths are not tracks and the authority stays strict`() {
        assertEquals(BrowseArtProvider.AUTHORITY, BrowseArtProvider.noCover().authority)
        assertNull("the tile is not a track", BrowseArtProvider.trackId(BrowseArtProvider.noCover()))
        assertTrue(BrowseArtProvider.isNoCover(BrowseArtProvider.noCover()))
        assertTrue(BrowseArtProvider.isNoCover(BrowseArtProvider.noCoverAmbient()))
        assertTrue(BrowseArtProvider.isNoCover(BrowseArtProvider.noCover().buildUpon().appendPath("extra").build()))
        assertFalse(BrowseArtProvider.isNoCover(BrowseArtProvider.uri(1)))
        assertTrue(BrowseArtProvider.isAmbient(BrowseArtProvider.noCoverAmbient()))
        assertTrue(BrowseArtProvider.isAmbient(BrowseArtProvider.noCoverAmbient().buildUpon().appendPath("2").build()))
        assertFalse("only the ambient path", BrowseArtProvider.isAmbient(BrowseArtProvider.noCover()))
        assertFalse("not a prefix of the segment", BrowseArtProvider.isAmbient(uri("n", "ambiently")))
        assertFalse(BrowseArtProvider.isAmbient(BrowseArtProvider.uri(1)))
        assertTrue(BrowseArtProvider.isBrowseArt(BrowseArtProvider.uri(1)))
        assertTrue(BrowseArtProvider.isBrowseArt(BrowseArtProvider.noCover()))
        assertTrue(BrowseArtProvider.isBrowseArt(BrowseArtProvider.noCoverAmbient()))
        assertFalse(BrowseArtProvider.isBrowseArt(null))
        assertFalse(BrowseArtProvider.isBrowseArt(Uri.parse("content://other.authority/n/0")))
        assertFalse(BrowseArtProvider.isBrowseArt(Uri.parse("seion-art://cover?path=/m/a/01.mp3")))
        assertEquals("image/jpeg", provider.getType(BrowseArtProvider.noCover()))
        assertEquals("image/jpeg", provider.getType(BrowseArtProvider.noCoverAmbient()))
        assertEquals("image/jpeg", provider.getType(BrowseArtProvider.uri(1)))
        assertNull(provider.getType(Uri.parse("content://" + BrowseArtProvider.AUTHORITY + "/junk/1")))
    }

    @Test fun `read only, and unknown paths do not exist`() {
        assertThrows(SecurityException::class.java) { provider.openFile(BrowseArtProvider.noCover(), "w") }
        assertThrows(SecurityException::class.java) { provider.openFile(BrowseArtProvider.noCoverAmbient(), "w") }
        assertThrows(SecurityException::class.java) { provider.openFile(BrowseArtProvider.uri(1), "w") }
        assertThrows(FileNotFoundException::class.java) { read("junk", "1") }
        assertThrows(FileNotFoundException::class.java) {
            provider.openFile(Uri.parse("content://" + BrowseArtProvider.AUTHORITY + "/junk"), "r")
        }
    }

    /** JPEG is lossy: the ink corner must land within a few values of [expected]'s channels. */
    private fun near(actual: Int, expected: Int) {
        for (shift in intArrayOf(16, 8, 0)) {
            val a = actual shr shift and 0xFF
            val e = expected shr shift and 0xFF
            assertTrue("channel $shift: $actual vs $expected", Math.abs(a - e) <= 8)
        }
    }

    /**
     * The wash's peak colour, straight from the variant-A spec: [NoCoverColors.Accent] at alpha 0.16 (the painter's
     * 40/255) over [NoCoverColors.Tile].
     */
    private fun washPeak(): Int {
        val alpha = (0.16f * 255f).toInt() / 255f
        fun mix(shift: Int): Int {
            val accent = NoCoverColors.Accent.toArgb() shr shift and 0xFF
            val tile = NoCoverColors.Tile.toArgb() shr shift and 0xFF
            return (accent * alpha + tile * (1f - alpha)).roundToInt().coerceIn(0, 255)
        }
        return (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
