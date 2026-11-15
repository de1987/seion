package org.seion.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File
import org.seion.art.ArtRef
import org.seion.art.ArtUris
import org.seion.library.AudioFiles
import org.seion.library.TrackEntity

/** Track/file -> Media3 MediaItem. The media id is the absolute file path. */
object MediaItems {
    const val EXTRA_FOLDER = "seion.folder"

    fun fromTrack(t: TrackEntity): MediaItem = build(
        path = t.path,
        title = t.title,
        artist = t.artist,
        album = t.albumTitle,
        artRef = ArtRef(t.path, t.folder, t.albumArtist ?: t.artist, t.album),
        durationMs = t.durationMs,
        trackId = t.id,
        hasEmbeddedArt = t.hasEmbeddedArt
    )

    /** A file the library does not know (yet): the file name is the title. */
    fun fromFile(f: File): MediaItem = build(
        path = f.absolutePath,
        title = AudioFiles.titleFromFileName(f.name),
        artist = null,
        album = null,
        artRef = ArtRef(f.absolutePath, f.parent, null, null),
        durationMs = 0,
        trackId = null
    )

    /** A playlist entry whose file the library doesn't know (yet): the names saved with the entry. */
    fun fromSnapshot(path: String, title: String, artist: String?, album: String?, albumArtist: String?, durationMs: Long): MediaItem =
        build(
            path = path,
            title = title,
            artist = artist,
            album = album,
            artRef = ArtRef(path, File(path).parent, albumArtist ?: artist, album),
            durationMs = durationMs,
            trackId = null
        )

    private fun build(
        path: String,
        title: String,
        artist: String?,
        album: String?,
        artRef: ArtRef,
        durationMs: Long,
        trackId: Long?,
        hasEmbeddedArt: Boolean = false
    ): MediaItem {
        val meta =
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setAlbumArtist(artRef.artist)
                // A track whose own art the car-readable cover URI resolves keeps it; anything without art of its
                // own carries the ambient square, so the car's blurred now-playing background stays a calm band
                // (the browse rows keep the glyph tile through BrowseTree instead).
                .setArtworkUri(
                    if (trackId != null && hasEmbeddedArt) BrowseArtProvider.uri(trackId) else BrowseArtProvider.noCoverAmbient()
                )
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .apply { if (durationMs > 0) setDurationMs(durationMs) }
                .setExtras(Bundle().apply { putString(EXTRA_FOLDER, artRef.folder) })
                .build()
        return MediaItem
            .Builder()
            .setMediaId(path)
            .setUri(Uri.fromFile(File(path)))
            .setMediaMetadata(meta)
            .build()
    }

    /**
     * The cover reference Seion's own surfaces (panel, ambient, queue rows) resolve: the `seion-art:` URI when the
     * metadata still carries one, else the names rebuilt from the item — a session item's artwork URI is a `content://`
     * cover any browser can read (cars load artwork URIs themselves and cannot read `seion-art:`), so the reference
     * travels as the item itself: the media id is the path, the folder and the cover's names in the metadata.
     */
    fun artRef(item: MediaItem?): ArtRef? {
        if (item == null) return null
        ArtUris.fromUri(item.mediaMetadata.artworkUri)?.let { return it }
        val path = item.mediaId
        if (!path.startsWith("/")) return null
        return ArtRef(
            path,
            item.mediaMetadata.extras?.getString(EXTRA_FOLDER),
            item.mediaMetadata.albumArtist?.toString(),
            item.mediaMetadata.albumTitle?.toString()
        )
    }

    /** Session side: a MediaItem that arrives without its local URI gets it back from the media id (a path). */
    fun withUri(item: MediaItem): MediaItem = if (item.localConfiguration != null || item.mediaId.isEmpty()) {
        item
    } else {
        item.buildUpon().setUri(Uri.fromFile(File(item.mediaId))).build()
    }
}
