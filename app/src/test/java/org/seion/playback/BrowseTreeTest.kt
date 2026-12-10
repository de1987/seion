package org.seion.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.seion.library.NameCount
import org.seion.library.TrackEntity
import org.seion.playlists.PlaylistEntryEntity
import org.seion.playlists.PlaylistItem
import org.seion.playlists.PlaylistSummary

/** The browse tree (Android Auto, AVRCP browsing, external search): ids, paging, playlists, search, the play queue. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BrowseTreeTest {
    private val music = "/storage/emulated/0/Music"

    private fun track(
        id: Long,
        title: String,
        album: String? = "Glass Harbour",
        artist: String? = "Aurora Vale",
        folder: String = "$music/Aurora Vale/Glass Harbour"
    ) = TrackEntity(
        id = id,
        path = "$folder/$id $title.flac",
        folder = folder,
        fileName = "$id $title.flac",
        title = title,
        artist = artist,
        albumArtist = null,
        album = album,
        albumKey = album?.lowercase() ?: "folder:$folder",
        genre = null,
        year = null,
        trackNumber = id.toInt(),
        discNumber = 1,
        durationMs = 200_000,
        lastModified = 0,
        sizeBytes = 0,
        dateAdded = 0,
        hasEmbeddedArt = false
    )

    private val harbour = (1L..5L).map { track(it, "Song $it") }
    private val untagged = listOf(track(20, "Field", album = null, artist = null, folder = "$music/Recordings"))
    private val songs = (100L until 100L + 700).map { track(it, "Title %03d".format(it - 100), album = "Big", folder = "$music/Big") }

    private fun entry(id: Long, position: Int, t: TrackEntity?, path: String = t?.path ?: "$music/gone/$id.mp3") = PlaylistEntryEntity(
        id = id,
        playlistId = 7,
        position = position,
        path = path,
        title = t?.title ?: "Gone $id",
        artist = "A",
        album = null,
        albumArtist = null,
        durationMs = 1_000
    )

    /** Playlist 7: an unavailable song first, then two library songs, then a file the index doesn't know (on disk). */
    private val playlist7 = listOf(
        PlaylistItem(entry(70, 0, null), null, available = false),
        PlaylistItem(entry(71, 1, harbour[2]), harbour[2], available = true),
        PlaylistItem(entry(72, 2, harbour[0]), harbour[0], available = true),
        PlaylistItem(entry(73, 3, null, "$music/new/unindexed.mp3"), null, available = true)
    )

    private var queue = BrowseQueue.EMPTY

    private val source =
        object : BrowseSource {
            var lastPage: Pair<Int, Int>? = null

            override suspend fun albums() =
                listOf(BrowseAlbum(1, "Glass Harbour", "Aurora Vale", 5), BrowseAlbum(20, "Recordings", null, 1))

            override suspend fun albumTracks(anyTrackId: Long) = when (anyTrackId) {
                in 1L..5L -> harbour
                20L -> untagged
                else -> null
            }

            override suspend fun artists() = listOf(NameCount("Aurora Vale", 5, 1), NameCount(null, 1, 1), NameCount("AC/DC | Live", 0, 0))

            override suspend fun artistTracks(name: String?) = when (name) {
                "Aurora Vale" -> harbour
                null -> untagged
                else -> emptyList()
            }

            override suspend fun genres() = listOf(
                NameCount("Ambient", 5, 1),
                NameCount("Big Band", 700, 1),
                NameCount(null, 1, 1),
                NameCount("R&B / Soul | Live", 0, 0)
            )

            override suspend fun genreTracks(name: String?) = when (name) {
                "Ambient" -> harbour
                "Big Band" -> songs
                null -> untagged
                else -> emptyList()
            }

            override suspend fun playlists() = listOf(PlaylistSummary(7, "Road trip", 0, 0, 4, 4_000))

            override suspend fun playlistItems(id: Long) = if (id == 7L) playlist7 else null

            override suspend fun songCount() = songs.size

            override suspend fun songs(offset: Int, limit: Int): List<TrackEntity> {
                lastPage = offset to limit
                return songs.drop(offset).take(limit)
            }

            override suspend fun allSongs() = songs

            override suspend fun search(query: String) = (harbour + songs).filter { it.title.contains(query, ignoreCase = true) }.take(200)

            override suspend fun queue() = queue

            override suspend fun trackIds(paths: List<String>) = (harbour + songs).filter {
                it.path in paths
            }.associate { it.path to it.id }
        }

    private val strings =
        object : BrowseStrings {
            override fun title(node: BrowseIds.Node) = node.toString()

            override fun unknownArtist() = "Unknown artist"

            override fun unknownGenre() = "Unknown genre"

            override fun songs(count: Int) = "$count songs"
        }

    private val tree =
        BrowseTree(
            source,
            strings,
            { id ->
                Uri.parse("content://org.seion.browseart/t/$id")
            },
            Uri.parse("content://org.seion.browseart/n/0"),
            Uri.parse("content://org.seion.browseart/n/ambient")
        )

    private fun children(id: String, page: Int = 0, size: Int = 1_000) = runBlocking { tree.children(id, page, size) }

    private fun ids(items: List<MediaItem>?) = items.orEmpty().map { it.mediaId }

    /**
     * Nothing a browser sees names a file: no media id, artwork URI or extra holds a path. A content item's artwork URI
     * always resolves (a track's cover or the fixed no-cover tile — a browser replaces null with its own colourful
     * placeholder); only the root's tabs carry no artwork at all (the car draws its own tab chrome).
     */
    private fun assertNoPaths(items: List<MediaItem>) = items.forEach { item ->
        assertFalse(item.mediaId, item.mediaId.contains(music))
        assertFalse(item.mediaId, item.mediaId.startsWith("/"))
        val art = item.mediaMetadata.artworkUri?.toString().orEmpty()
        assertFalse(art, art.contains("storage") || art.contains("seion-art"))
        assertTrue(
            art,
            art.isEmpty() ||
                art.startsWith("content://org.seion.browseart/t/") ||
                art.startsWith("content://org.seion.browseart/n/")
        )
        item.mediaMetadata.extras?.let { extras ->
            assertEquals(
                "extras carry only content-style hints",
                setOf(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE),
                extras.keySet().toSet()
            )
            extras.keySet().forEach { key -> assertTrue("content-style values are integers", extras[key] is Int) }
            assertFalse(extras.toString(), extras.toString().contains(music))
        }
        assertNull(item.localConfiguration)
    }

    @Test fun `ids round-trip, names are encoded, and a path is never a browse id`() {
        val nodes = listOf(
            BrowseIds.Node.Root,
            BrowseIds.Node.Recent,
            BrowseIds.Node.Albums,
            BrowseIds.Node.Songs,
            BrowseIds.Node.Album(42),
            BrowseIds.Node.Artist("AC/DC | Live + 1 ~ ação"),
            BrowseIds.Node.Artist("~"),
            BrowseIds.Node.Artist(null),
            BrowseIds.Node.Genres,
            BrowseIds.Node.Genre("R&B / Soul | Live + 1 ~ ação"),
            BrowseIds.Node.Genre("~"),
            BrowseIds.Node.Genre(null),
            BrowseIds.Node.Playlist(7),
            BrowseIds.Node.Search("so what / 100%")
        )
        for (n in nodes) {
            val id = BrowseIds.node(n)
            assertEquals(id, n, BrowseIds.parseNode(id))
            assertFalse(id, id.contains('|'))
            assertTrue(BrowseIds.isBrowseId(id))
        }
        val song = BrowseIds.song(BrowseIds.Node.Artist("A|B/C"), "12")
        assertEquals(BrowseIds.Song(BrowseIds.Node.Artist("A|B/C"), "12"), BrowseIds.parseSong(song))
        assertNull("a node is not a song", BrowseIds.parseSong(BrowseIds.node(BrowseIds.Node.Album(3))))
        assertNull("lists of lists hold no songs", BrowseIds.parseSong("albums|3"))
        assertNull(BrowseIds.parseSong("nonsense|3"))
        assertNull(BrowseIds.parseSong("songs|"))
        assertFalse("a queue item's id is its path", BrowseIds.isBrowseId("$music/a.mp3"))
        assertFalse(BrowseIds.isBrowseId(""))
    }

    @Test fun `the root lists the queue, albums, artists, playlists, songs and genres, and a car with 4 tabs drops the queue`() {
        assertEquals(listOf("recent", "albums", "artists", "playlists", "songs", "genres"), ids(tree.root()))
        assertEquals(
            "a car with 5 tabs drops genres and keeps the other five",
            listOf("recent", "albums", "artists", "playlists", "songs"),
            ids(tree.root(childrenLimit = 5))
        )
        assertEquals(listOf("albums", "artists", "playlists", "songs"), ids(tree.root(childrenLimit = 4)))
        assertEquals(listOf("albums", "artists", "playlists"), ids(tree.root(childrenLimit = 3)))
        assertEquals(ids(tree.root(4)), ids(runBlocking { tree.children("root", 0, 10, childrenLimit = 4) }))
        assertTrue(tree.root().all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
    }

    @Test fun `albums and playlists tabs ask the car for grids, the other nodes keep lists`() {
        val root = tree.root()
        val extras = root.associateBy({ it.mediaId }, { it.mediaMetadata.extras })
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            extras["albums"]?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
        )
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            extras["playlists"]?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
        )
        assertNull("artists have no artwork: plain list", extras["artists"])
        assertNull(extras["songs"])
        assertNull(extras["recent"])
        assertNull("genres have no artwork: plain list", extras["genres"])
        assertNull("the root item itself carries no hint", tree.rootItem().mediaMetadata.extras)
        // Sections and search results carry no extras (the default list).
        val sections = children("songs", page = 0, size = Int.MAX_VALUE)!!
        assertTrue(sections.all { it.mediaMetadata.extras == null })
        val found = runBlocking { tree.search("song") }
        assertTrue(found.all { it.mediaMetadata.extras == null })
        assertNoPaths(root + sections)
    }

    @Test fun `songs are paged in the database, and a page past the end or an absurd page is empty`() {
        val page2 = children("songs", page = 2, size = 50)!!
        assertEquals(100 to 50, source.lastPage)
        assertEquals(50, page2.size)
        assertEquals("songs|200", page2.first().mediaId)
        assertEquals("Title 100", page2.first().mediaMetadata.title)
        assertEquals(50, children("songs", page = 13, size = 50)!!.size)
        assertEquals(0, children("songs", page = 14, size = 50)!!.size)
        assertEquals(0, children("songs", page = 1, size = Int.MAX_VALUE / 2 - 1)!!.size)
        assertEquals(0, children("songs", page = 0, size = 0)!!.size)
        assertTrue(page2.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertNoPaths(page2)
    }

    @Test fun `albums are named by a track id, never by their key, which can hold a folder path`() {
        val albums = children("albums")!!
        assertEquals(listOf("album/1", "album/20"), ids(albums))
        assertEquals("Unknown artist", albums[1].mediaMetadata.subtitle)
        assertNoPaths(albums)
        val tracks = children("album/20")!!
        assertEquals(listOf("album/20|20"), ids(tracks))
        assertEquals("content://org.seion.browseart/t/20", tracks.single().mediaMetadata.artworkUri.toString())
        assertNoPaths(tracks)
        assertEquals("any track names the album", listOf("album/3|1", "album/3|2"), ids(children("album/3", page = 0, size = 2)))
        assertNull("a gone album", children("album/999"))
        assertNull("not a node", children("$music/Aurora Vale"))
    }

    @Test fun `artists, the unknown artist and names with separators`() {
        val artists = children("artists")!!
        assertEquals(listOf("Aurora Vale", "Unknown artist", "AC/DC | Live"), artists.map { it.mediaMetadata.title.toString() })
        assertEquals("artist/~", artists[1].mediaId)
        assertEquals(ids(untagged.map { MediaItem.Builder().setMediaId("artist/~|${it.id}").build() }), ids(children("artist/~")))
        assertEquals(BrowseIds.Node.Artist("AC/DC | Live"), BrowseIds.parseNode(artists[2].mediaId))
        assertEquals(5, children(artists[0].mediaId)!!.size)
        // Artists have no artwork in the library: every row carries the fixed no-cover tile, so a car shows it
        // instead of its own colourful placeholder (null art).
        assertTrue(artists.all { it.mediaMetadata.artworkUri.toString() == "content://org.seion.browseart/n/0" })
    }

    @Test fun `genres list like artists, with the unknown genre and names with separators, and no extras`() {
        val genres = children("genres")!!
        assertEquals(
            listOf("Ambient", "Big Band", "Unknown genre", "R&B / Soul | Live"),
            genres.map { it.mediaMetadata.title.toString() }
        )
        assertEquals(listOf("5 songs", "700 songs", "1 songs", "0 songs"), genres.map { it.mediaMetadata.subtitle.toString() })
        assertEquals("genre/~", genres[2].mediaId)
        assertEquals(BrowseIds.Node.Genre(null), BrowseIds.parseNode("genre/~"))
        assertEquals(BrowseIds.Node.Genre("R&B / Soul | Live"), BrowseIds.parseNode(genres[3].mediaId))
        assertFalse("an encoded name holds no slash after the prefix", genres[3].mediaId.removePrefix("genre/").contains('/'))
        assertTrue(genres.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertTrue("list style: no content-style hint", genres.all { it.mediaMetadata.extras == null })
        assertTrue(genres.all { it.mediaMetadata.artworkUri.toString() == "content://org.seion.browseart/n/0" })
        assertNoPaths(genres)
        assertNull("the genres tab is a list of lists, not songs", BrowseIds.parseSong("genres|3"))
        assertNull("a list of lists plays nothing", runBlocking { tree.play("genres") })
        assertEquals("Unknown genre", runBlocking { tree.item("genre/~") }!!.mediaMetadata.title)
        assertEquals("genres", runBlocking { tree.item("genres") }!!.mediaId)
        assertNull("a genre the library doesn't have", runBlocking { tree.item("genre/Polka") })
    }

    @Test fun `a genre lists its songs and plays the genre from the tapped one`() {
        val songs = children("genre/Ambient")!!
        assertEquals(harbour.map { "genre/Ambient|${it.id}" }, ids(songs))
        assertTrue(songs.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals("content://org.seion.browseart/t/1", songs[0].mediaMetadata.artworkUri.toString())
        assertNoPaths(songs)
        assertEquals(listOf("genre/~|20"), ids(children("genre/~")))
        assertEquals(BrowseIds.Song(BrowseIds.Node.Genre("Ambient"), "3"), BrowseIds.parseSong(songs[2].mediaId))
        assertEquals(BrowseIds.Song(BrowseIds.Node.Genre(null), "20"), BrowseIds.parseSong("genre/~|20"))
        val odd = BrowseIds.song(BrowseIds.Node.Genre("A|B/C"), "12")
        assertEquals(BrowseIds.Song(BrowseIds.Node.Genre("A|B/C"), "12"), BrowseIds.parseSong(odd))
        assertEquals("Song 3", runBlocking { tree.item(songs[2].mediaId) }!!.mediaMetadata.title)

        val play = runBlocking { tree.play(songs[2].mediaId) }!!
        assertEquals(harbour.map { it.path }, play.items.map { it.mediaId })
        assertEquals(2, play.start)
        assertFalse(play.sameQueue)
        assertEquals("a genre played as a whole starts at its first song", 0, runBlocking { tree.play("genre/Ambient") }!!.start)
        assertEquals(untagged.single().path, runBlocking { tree.single("genre/~|20") }!!.mediaId)
        assertNull("a song that is not in the genre", runBlocking { tree.play("genre/Ambient|20") })
        assertTrue(children("genre/Polka")!!.isEmpty())
    }

    @Test fun `a long genre comes in sections like any long list`() {
        val sections = children("genre/Big%20Band", page = 0, size = Int.MAX_VALUE)!!
        assertEquals(listOf("genre/Big%20Band@0", "genre/Big%20Band@1", "genre/Big%20Band@2"), ids(sections))
        assertTrue(sections.all { it.mediaMetadata.extras == null })
        val last = children("genre/Big%20Band@2", page = 0, size = Int.MAX_VALUE)!!
        assertEquals(100, last.size)
        assertEquals("genre/Big%20Band|700", last.first().mediaId)
        assertNoPaths(sections + last)
        val play = runBlocking { tree.play(last[5].mediaId) }!!
        assertEquals(700, play.items.size)
        assertEquals(605, play.start)
    }

    @Test fun `a playlist lists its available songs, by entry id, and plays them from the tapped one`() {
        val node = children("playlists")!!.single()
        assertEquals("playlist/7", node.mediaId)
        assertEquals("4 songs", node.mediaMetadata.subtitle)
        assertEquals("content://org.seion.browseart/t/3", node.mediaMetadata.artworkUri.toString())
        val songs = children("playlist/7")!!
        assertEquals(listOf("playlist/7|71", "playlist/7|72", "playlist/7|73"), ids(songs))
        assertEquals(
            "an unindexed file carries the fixed no-cover tile",
            "content://org.seion.browseart/n/0",
            songs[2].mediaMetadata.artworkUri.toString()
        )
        assertNoPaths(songs + node)

        val play = runBlocking { tree.play("playlist/7|72") }!!
        assertEquals(listOf(harbour[2].path, harbour[0].path, "$music/new/unindexed.mp3"), play.items.map { it.mediaId })
        assertEquals(1, play.start)
        assertFalse(play.sameQueue)
        assertNotNull("queue items are playable files", play.items[0].localConfiguration)
        assertNull("an unavailable entry plays nothing", runBlocking { tree.play("playlist/7|70") })
        assertEquals(0, runBlocking { tree.play("playlist/7") }!!.start)
        assertNull(children("playlist/8"))
    }

    @Test fun `a song plays its list from that song, like a tap in the app`() {
        val album = runBlocking { tree.play("album/1|4") }!!
        assertEquals(harbour.map { it.path }, album.items.map { it.mediaId })
        assertEquals(3, album.start)
        val all = runBlocking { tree.play("songs|150") }!!
        assertEquals(700, all.items.size)
        assertEquals(50, all.start)
        assertEquals(harbour[0].path, runBlocking { tree.single("artist/Aurora%20Vale|1") }!!.mediaId)
        assertNull("a node is not one song", runBlocking { tree.single("album/1") })
        assertNull("a song that is gone", runBlocking { tree.play("album/1|99") })
    }

    @Test fun `search finds songs, plays the results from the tapped one, and a voice request plays its results`() {
        val found = runBlocking { tree.search("song") }
        assertEquals(5, found.size)
        assertEquals("search/song|1", found.first().mediaId)
        assertNoPaths(found)
        val tap = runBlocking { tree.play(found[2].mediaId) }!!
        assertEquals(5, tap.items.size)
        assertEquals(2, tap.start)
        assertEquals(listOf("search/song|1", "search/song|2"), ids(children(BrowseIds.node(BrowseIds.Node.Search("song")), 0, 2)))
        val voice = runBlocking { tree.play("", searchQuery = "title 01") }!!
        assertEquals(10, voice.items.size)
        assertNull("nothing found plays nothing", runBlocking { tree.play("", searchQuery = "zzz") })
        assertTrue(runBlocking { tree.search("  ") }.isEmpty())
    }

    @Test fun `the play queue node lists the queue from the current song in play order and resumes in place`() {
        assertTrue("no queue, no items", children("recent")!!.isEmpty())
        assertNull(runBlocking { tree.play("", searchQuery = "") })
        val items = harbour.map(MediaItems::fromTrack)
        // Shuffled: play order 3, 0, 4, 1, 2 with item 4 playing.
        queue = BrowseQueue(items, listOf(3, 0, 4, 1, 2), current = 4, positionMs = 61_000)
        val recent = children("recent")!!
        assertEquals(listOf("Song 5", "Song 2", "Song 3"), recent.map { it.mediaMetadata.title.toString() })
        // Library tracks carry their cover; a queue item the index doesn't know carries the fixed tile — never null.
        assertEquals("content://org.seion.browseart/t/5", recent[0].mediaMetadata.artworkUri.toString())
        assertNoPaths(recent)
        assertEquals(
            "the session's own items are car-readable too (a track without art of its own the ambient square)",
            "content://" + BrowseArtProvider.AUTHORITY + "/n/ambient",
            items[3].mediaMetadata.artworkUri.toString()
        )

        // A queue item whose file the index doesn't know (a gone path) gets the session's ambient square where null
        // used to be — the play queue mirrors the session, while every other browse row keeps the glyph tile.
        val gone = MediaItems.fromFile(java.io.File("$music/gone/never-indexed.mp3"))
        queue = BrowseQueue(listOf(gone), listOf(0), current = 0, positionMs = 0)
        assertEquals(
            "content://org.seion.browseart/n/ambient",
            children("recent")!!.single().mediaMetadata.artworkUri.toString()
        )

        queue = BrowseQueue(items, listOf(3, 0, 4, 1, 2), current = 4, positionMs = 61_000)
        val atCurrent = runBlocking { tree.play(recent[0].mediaId) }!!
        assertTrue(atCurrent.sameQueue)
        assertEquals(4, atCurrent.start)
        assertEquals(61_000, atCurrent.positionMs)
        val later = runBlocking { tree.play(recent[2].mediaId) }!!
        assertEquals(2, later.start)
        assertEquals(0, later.positionMs)
        assertEquals("an empty voice request resumes the queue", 4, runBlocking { tree.play("", searchQuery = " ") }!!.start)

        // The queue changed since the browser listed it: the same file is found again, a gone file plays nothing.
        queue = BrowseQueue(listOf(items[2], items[0], items[1]), listOf(0, 1, 2), current = 0, positionMs = 0)
        assertEquals(0, runBlocking { tree.play(recent[2].mediaId) }!!.start)
        assertNull(runBlocking { tree.play(recent[0].mediaId) })
    }

    @Test fun `items are found by id`() {
        assertEquals("Glass Harbour", runBlocking { tree.item("album/1") }!!.mediaMetadata.title)
        assertEquals("Song 2", runBlocking { tree.item("album/1|2") }!!.mediaMetadata.title)
        assertEquals("Road trip", runBlocking { tree.item("playlist/7") }!!.mediaMetadata.title)
        assertEquals("playlist/7|73", runBlocking { tree.item("playlist/7|73") }!!.mediaId)
        assertNull(runBlocking { tree.item("playlist/7|70") })
        assertEquals("songs", runBlocking { tree.item("songs") }!!.mediaId)
        assertNull(runBlocking { tree.item("$music/x.mp3") })
    }

    @Test fun `a browser that asks for everything gets a long list in sections, and every song stays reachable`() {
        // The platform MediaBrowser protocol without paging asks for page 0 of Int.MAX_VALUE; Media3 cuts that answer
        // at 256 KB (about 530 songs), so a long list comes as sections of GROUP_SIZE.
        val sections = children("songs", page = 0, size = Int.MAX_VALUE)!!
        assertEquals(listOf("songs@0", "songs@1", "songs@2"), ids(sections))
        assertEquals("Title 000 – Title 299", sections[0].mediaMetadata.title)
        assertEquals("100 songs", sections[2].mediaMetadata.subtitle)
        assertTrue(sections.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertEquals(0, children("songs", page = 1, size = Int.MAX_VALUE)!!.size)

        val last = children("songs@2", page = 0, size = Int.MAX_VALUE)!!
        assertEquals(100, last.size)
        assertEquals("songs|700", last.first().mediaId)
        assertEquals(
            "sections are nodes without a library row: the fixed no-cover tile",
            "content://org.seion.browseart/n/0",
            sections[0].mediaMetadata.artworkUri.toString()
        )
        assertNoPaths(last + sections)
        assertEquals(listOf("songs|702", "songs|703"), ids(children("songs@2", page = 1, size = 2)))
        assertNull("past the last section", children("songs@3", 0, 10))
        assertNull("the root has no sections", children("root@0", 0, 10))
        assertEquals("Title 300 – Title 599", runBlocking { tree.item("songs@1") }!!.mediaMetadata.title)
        // A song in a section plays the whole list from that song.
        val play = runBlocking { tree.play(last[5].mediaId) }!!
        assertEquals(700, play.items.size)
        assertEquals(605, play.start)
        // Short lists stay flat.
        assertEquals(listOf("album/1|1"), ids(children("album/1", 0, Int.MAX_VALUE)).take(1))
        assertEquals(BrowseIds.splitGroup("artist/A%40B"), "artist/A%40B" to null)
        assertEquals("songs" to 12, BrowseIds.splitGroup(BrowseIds.group("songs", 12)))
        assertEquals("a song id is never a section", "songs|5@1" to null, BrowseIds.splitGroup("songs|5@1"))
    }
}
