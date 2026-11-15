package org.seion.regressions

import android.graphics.Bitmap
import androidx.media3.common.MediaMetadata
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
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
            hasEmbeddedArt = true
        )
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/t/9", MediaItems.fromTrack(t).mediaMetadata.artworkUri.toString())
        // A track without art of its own: the ambient square, so the car's blurred now-playing background stays a calm
        // band (the browse rows keep the glyph tile through BrowseTree).
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/ambient",
            MediaItems.fromTrack(t.copy(hasEmbeddedArt = false)).mediaMetadata.artworkUri.toString()
        )
        // A file the library doesn't know and a restored playlist entry: the ambient square too.
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/ambient",
            MediaItems.fromFile(java.io.File("/m/a/06.mp3")).mediaMetadata.artworkUri.toString()
        )
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/ambient",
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

    @Test fun `a content browse-art cover loads through the resolver, the fixed paths draw their squares`() {
        val front = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val tile = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val ambient = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        var asked: ArtRef? = null
        val loader = SeionBitmapLoader(
            loadArt = { ref, _ ->
                asked = ref
                front
            },
            trackRef = { uri ->
                BrowseArtProvider.trackId(uri)?.let { ArtRef("/m/a/${it + 100}.mp3", "/m/a", "Artist", "Album") }
            },
            noCover = { uri -> if (BrowseArtProvider.isAmbient(uri)) ambient else tile }
        )
        assertSame(front, loader.loadBitmap(BrowseArtProvider.uri(9)).get(5, TimeUnit.SECONDS))
        assertEquals(ArtRef("/m/a/109.mp3", "/m/a", "Artist", "Album"), asked)
        // The version fragment a re-versioned artwork URI carries is ignored by the provider and the loader alike.
        assertSame(front, loader.loadBitmap(BrowseArtProvider.uri(9).buildUpon().fragment("v=2").build()).get(5, TimeUnit.SECONDS))
        assertSame("the fixed no-cover path draws the tile", tile, loader.loadBitmap(BrowseArtProvider.noCover()).get(5, TimeUnit.SECONDS))
        assertSame(
            "the fixed ambient path draws the ambient square (the lock screen shows what the car blurs)",
            ambient,
            loader.loadBitmap(BrowseArtProvider.noCoverAmbient()).get(5, TimeUnit.SECONDS)
        )
        assertSame(
            ambient,
            loader.loadBitmap(BrowseArtProvider.noCoverAmbient().buildUpon().fragment("v=2").build()).get(5, TimeUnit.SECONDS)
        )
        assertSame(
            front,
            loader
                .loadBitmapFromMetadata(MediaMetadata.Builder().setArtworkUri(BrowseArtProvider.uri(3)).build())!!
                .get(5, TimeUnit.SECONDS)
        )
        assertNull(loader.loadBitmapFromMetadata(MediaMetadata.Builder().setArtworkUri(null).build()))
    }

    @Test fun onlineHitRefreshesSessionArtwork() = runBlocking {
        val ref = ArtRef("/m/a/03.mp3", "/m/a", "Artist", "Album")
        val item = org.seion.playback.MediaItems.fromFile(java.io.File("/m/a/03.mp3"))
        // The ambient square is not a cover: without a track to point at, a hit leaves the item alone.
        assertNull(org.seion.playback.ArtworkRefresh.refreshed(item, ref.cacheKey, 2))
        // With the item's track (a library row): the item upgrades to the track's cover URI, re-versioned, so the
        // session reloads it and the found cover reaches the car, the lock screen and Bluetooth.
        val upgraded =
            org.seion.playback.ArtworkRefresh
                .refreshed(item, ref.cacheKey, 2) { queued ->
                    queued.mediaId.takeIf { p -> p == "/m/a/03.mp3" }?.let { BrowseArtProvider.uri(7) }
                }!!
        assertEquals("v=2", upgraded.mediaMetadata.artworkUri!!.fragment)
        assertEquals(
            BrowseArtProvider.uri(7),
            upgraded.mediaMetadata.artworkUri!!.buildUpon().fragment(null).build()
        )
        assertEquals(ref.cacheKey, MediaItems.artRef(upgraded)!!.cacheKey)
        assertEquals(item.mediaId, upgraded.mediaId)
        assertEquals(item.localConfiguration!!.uri, upgraded.localConfiguration!!.uri)
        // A track URI re-versions in place, as before.
        val trackItem = org.seion.playback.MediaItems.fromTrack(
            org.seion.library.TrackEntity(
                id = 4, path = "/m/a/08.mp3", folder = "/m/a", fileName = "08.mp3", title = "Eight", artist = "Artist",
                albumArtist = null, album = "Album", albumKey = "album", genre = null, year = null, trackNumber = null,
                discNumber = null, durationMs = 1_000, lastModified = 0, sizeBytes = 0, dateAdded = 0, hasEmbeddedArt = true
            )
        )
        val reversioned = org.seion.playback.ArtworkRefresh.refreshed(trackItem, ref.copy(trackPath = "/m/a/08.mp3").cacheKey, 3)
        assertEquals("v=3", reversioned!!.mediaMetadata.artworkUri!!.fragment)
        assertNull(org.seion.playback.ArtworkRefresh.refreshed(trackItem, "/m/other.mp3", 2))
    }

    @Test fun `a chosen cover reloads the panel artwork of that album's queue items only`() = runBlocking {
        val item = org.seion.playback.MediaItems.fromSnapshot("/m/a/04.flac", "Four", "Artist", "Album", null, 1_000)
        val key = org.seion.art.CoverOverrides.key("/m/a", "Album")
        // The ambient square is not a cover: without a track to point at, a chosen cover leaves the item alone.
        assertNull(org.seion.playback.ArtworkRefresh.refreshedForChosen(item, setOf(key), 3))
        // With the item's track: the item upgrades to the track's cover URI, re-versioned.
        val upgraded =
            org.seion.playback.ArtworkRefresh
                .refreshedForChosen(item, setOf(key), 3) { queued ->
                    queued.mediaId.takeIf { p -> p == "/m/a/04.flac" }?.let { BrowseArtProvider.uri(5) }
                }!!
        assertEquals("v=3", upgraded.mediaMetadata.artworkUri!!.fragment)
        assertEquals(
            BrowseArtProvider.uri(5),
            upgraded.mediaMetadata.artworkUri!!.buildUpon().fragment(null).build()
        )
        assertEquals(item.localConfiguration!!.uri, upgraded.localConfiguration!!.uri)
        assertNull(
            org.seion.playback.ArtworkRefresh
                .refreshedForChosen(item, setOf(org.seion.art.CoverOverrides.key("/m/b", "Album")), 3) { BrowseArtProvider.uri(5) }
        )
    }

    @Test fun `an identified queue item gets its new names and cover query, playback untouched`() {
        val path = "/m/Fleetwood Mac/Rumours/07 Dreams.wav"
        val item = org.seion.playback.MediaItems.fromFile(java.io.File(path))
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/n/ambient", item.mediaMetadata.artworkUri.toString())
        val row =
            org.seion.library.TrackEntity(
                id = 12,
                path = path, folder = "/m/Fleetwood Mac/Rumours", fileName = "07 Dreams.wav", title = "Dreams", artist = "Fleetwood Mac",
                albumArtist = null, album = "Rumours", albumKey = "rumours", genre = null, year = null, trackNumber = null,
                discNumber = null, durationMs = 256_540, lastModified = 1, sizeBytes = 1, dateAdded = 1, hasEmbeddedArt = true
            )
        val updated = org.seion.playback.ArtworkRefresh.identified(item, row)!!
        assertEquals("Dreams", updated.mediaMetadata.title.toString())
        assertEquals("Fleetwood Mac", updated.mediaMetadata.artist.toString())
        assertEquals("content://" + BrowseArtProvider.AUTHORITY + "/t/12", updated.mediaMetadata.artworkUri.toString())
        assertEquals(ArtRef(path, "/m/Fleetwood Mac/Rumours", "Fleetwood Mac", "Rumours"), MediaItems.artRef(updated))
        assertEquals(item.mediaId, updated.mediaId)
        assertEquals(item.localConfiguration, updated.localConfiguration)
        // An identified file without art of its own keeps the ambient square (its cover, if any, is found online).
        assertEquals(
            "content://" + BrowseArtProvider.AUTHORITY + "/n/ambient",
            org.seion.playback.ArtworkRefresh.identified(item, row.copy(hasEmbeddedArt = false))!!.mediaMetadata.artworkUri.toString()
        )
        assertNull(org.seion.playback.ArtworkRefresh.identified(item, row.copy(path = "/m/other.wav")))
    }
}
