package org.seion.regressions

import android.graphics.Bitmap
import androidx.media3.common.MediaMetadata
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.seion.art.ArtRef
import org.seion.art.ArtUris
import org.seion.art.SeionBitmapLoader
import org.seion.playback.BrowseArtProvider
import org.seion.playback.MediaItems

/** The media panel artwork must come from Seion's resolver (front cover, per track), never the stream's first picture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PanelArtworkTest {
    @Test fun `panel artwork uses the resolver even when the stream carries artwork data`() {
        val front = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val loader = SeionBitmapLoader(loadArt = { _: ArtRef, _: Int -> front })
        val meta =
            MediaMetadata
                .Builder()
                .setArtworkData(byteArrayOf(1, 2, 3, 4), MediaMetadata.PICTURE_TYPE_BACK_COVER)
                .setArtworkUri(ArtUris.toUri(ArtRef("/m/a/01.mp3", "/m/a", "Artist", "Album")))
                .build()
        val bmp = loader.loadBitmapFromMetadata(meta)!!.get(5, TimeUnit.SECONDS)
        assertSame(front, bmp)
    }

    @Test fun `a track without art gets the no-cover tile, not null`() {
        val tile = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val loader = SeionBitmapLoader(loadArt = { _: ArtRef, _: Int -> null }, noCover = { tile })
        val uri = ArtUris.toUri(ArtRef("/m/a/02.mp3", "/m/a", null, null))
        assertSame(tile, loader.loadBitmap(uri).get(5, TimeUnit.SECONDS))
    }

    @Test fun `a session item's artwork URI is a cover any browser can read`() {
        val t = org.seion.library.TrackEntity(
            id = 9,
            path = "/m/a/05.mp3",
            folder = "/m/a",
            fileName = "05.mp3",
            title = "Five",
            artist = "Artist",
            albumArtist = null,
            album = "Album",
            albumKey = "album",
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 1_000,
            lastModified = 0,
            sizeBytes = 0,
            dateAdded = 0,
            hasEmbeddedArt = false
        )
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/t/9", MediaItems.fromTrack(t).mediaMetadata.artworkUri.toString())
        // A file the library doesn't know and a restored playlist entry: the fixed no-cover tile.
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/0",
            MediaItems.fromFile(java.io.File("/m/a/06.mp3")).mediaMetadata.artworkUri.toString()
        )
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/0",
            MediaItems.fromSnapshot("/m/a/07.flac", "Seven", "Artist", "Album", null, 1_000).mediaMetadata.artworkUri.toString()
        )
        // Seion's own surfaces still resolve the cover: the reference rebuilds from the item itself.
        assertEquals(
            ArtRef("/m/a/05.mp3", "/m/a", "Artist", "Album"),
            MediaItems.artRef(MediaItems.fromTrack(t))
        )
        assertEquals(ArtRef("/m/a/06.mp3", "/m/a", null, null), MediaItems.artRef(MediaItems.fromFile(java.io.File("/m/a/06.mp3"))))
        assertNull(MediaItems.artRef(null))
        assertNull("a browse id is not a path", MediaItems.artRef(MediaItems.fromTrack(t).buildUpon().setMediaId("album/9|9").build()))
    }

    @Test fun `a content browse-art cover loads through the resolver, the fixed tile draws itself`() {
        val front = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val tile = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        var asked: ArtRef? = null
        val loader = SeionBitmapLoader(
            loadArt = { ref, _ ->
                asked = ref
                front
            },
            trackRef = { uri ->
                BrowseArtProvider.trackId(uri)?.let { ArtRef("/m/a/${it + 100}.mp3", "/m/a", "Artist", "Album") }
            },
            noCover = { tile }
        )
        assertSame(front, loader.loadBitmap(BrowseArtProvider.uri(9)).get(5, TimeUnit.SECONDS))
        assertEquals(ArtRef("/m/a/109.mp3", "/m/a", "Artist", "Album"), asked)
        // The version fragment a re-versioned artwork URI carries is ignored by the provider and the loader alike.
        assertSame(front, loader.loadBitmap(BrowseArtProvider.uri(9).buildUpon().fragment("v=2").build()).get(5, TimeUnit.SECONDS))
        assertSame("the fixed no-cover path draws the tile", tile, loader.loadBitmap(BrowseArtProvider.noCover()).get(5, TimeUnit.SECONDS))
        assertSame(
            front,
            loader
                .loadBitmapFromMetadata(MediaMetadata.Builder().setArtworkUri(BrowseArtProvider.uri(3)).build())!!
                .get(5, TimeUnit.SECONDS)
        )
        assertNull(loader.loadBitmapFromMetadata(MediaMetadata.Builder().setArtworkUri(null).build()))
    }

    @Test fun onlineHitRefreshesSessionArtwork() {
        val ref = ArtRef("/m/a/03.mp3", "/m/a", "Artist", "Album")
        val item = org.seion.playback.MediaItems.fromFile(java.io.File("/m/a/03.mp3"))
        val refreshed = org.seion.playback.ArtworkRefresh.refreshed(item, ref.cacheKey, 2)!!
        assertEquals("v=2", refreshed.mediaMetadata.artworkUri!!.fragment)
        assertEquals(ref.cacheKey, MediaItems.artRef(refreshed)!!.cacheKey)
        assertEquals(item.mediaId, refreshed.mediaId)
        assertEquals(item.localConfiguration!!.uri, refreshed.localConfiguration!!.uri)
        assertNull(org.seion.playback.ArtworkRefresh.refreshed(item, "/m/other.mp3", 2))
    }

    @Test fun `a chosen cover reloads the panel artwork of that album's queue items only`() {
        val item = org.seion.playback.MediaItems.fromSnapshot("/m/a/04.flac", "Four", "Artist", "Album", null, 1_000)
        val key = org.seion.art.CoverOverrides.key("/m/a", "Album")
        val refreshed = org.seion.playback.ArtworkRefresh.refreshedForChosen(item, setOf(key), 3)!!
        assertEquals("v=3", refreshed.mediaMetadata.artworkUri!!.fragment)
        assertEquals(item.localConfiguration!!.uri, refreshed.localConfiguration!!.uri)
        assertNull(
            org.seion.playback.ArtworkRefresh.refreshedForChosen(item, setOf(org.seion.art.CoverOverrides.key("/m/b", "Album")), 3)
        )
    }

    @Test fun `an identified queue item gets its new names and cover query, playback untouched`() {
        val path = "/m/Fleetwood Mac/Rumours/07 Dreams.wav"
        val item = org.seion.playback.MediaItems.fromFile(java.io.File(path))
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/n/0", item.mediaMetadata.artworkUri.toString())
        val row =
            org.seion.library.TrackEntity(
                id = 12,
                path = path, folder = "/m/Fleetwood Mac/Rumours", fileName = "07 Dreams.wav", title = "Dreams", artist = "Fleetwood Mac",
                albumArtist = null, album = "Rumours", albumKey = "rumours", genre = null, year = null, trackNumber = null,
                discNumber = null, durationMs = 256_540, lastModified = 1, sizeBytes = 1, dateAdded = 1, hasEmbeddedArt = false
            )
        val updated = org.seion.playback.ArtworkRefresh.identified(item, row)!!
        assertEquals("Dreams", updated.mediaMetadata.title.toString())
        assertEquals("Fleetwood Mac", updated.mediaMetadata.artist.toString())
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/t/12", updated.mediaMetadata.artworkUri.toString())
        assertEquals(ArtRef(path, "/m/Fleetwood Mac/Rumours", "Fleetwood Mac", "Rumours"), MediaItems.artRef(updated))
        assertEquals(item.mediaId, updated.mediaId)
        assertEquals(item.localConfiguration, updated.localConfiguration)
        assertNull(org.seion.playback.ArtworkRefresh.identified(item, row.copy(path = "/m/other.wav")))
    }
}
