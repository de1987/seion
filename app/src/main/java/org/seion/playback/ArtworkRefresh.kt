package org.seion.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import org.seion.art.ArtUris
import org.seion.art.CoverOverrides
import org.seion.library.TrackEntity

/**
 * Re-versions a queue item's artwork URI when its cover arrives online, so the session reloads it. An item on the
 * fixed ambient path ([BrowseArtProvider.isAmbient]) has no cover of its own to re-version: it upgrades to its
 * track's cover URI ([BrowseArtProvider.uri], resolved by [trackUri]) so the cover a lookup just found reaches the
 * session too — or, when [trackUri] resolves nothing (the file has no library row), it is left alone.
 */
object ArtworkRefresh {
    /** The same item with `#v=<version>` on its artwork URI when it is the track [hitKey] names, else null. */
    suspend fun refreshed(item: MediaItem, hitKey: String, version: Int, trackUri: suspend (MediaItem) -> Uri? = { null }): MediaItem? {
        val uri = item.mediaMetadata.artworkUri ?: return null
        if (MediaItems.artRef(item)?.cacheKey != hitKey) return null
        val next = reversioned(uri, item, version, trackUri) ?: return null
        val meta = item.mediaMetadata.buildUpon().setArtworkUri(next).build()
        return item.buildUpon().setMediaMetadata(meta).build()
    }

    /** The same item re-versioned when its cover's [CoverOverrides.key] is in [keys] (a chosen cover set or removed). */
    suspend fun refreshedForChosen(
        item: MediaItem,
        keys: Set<String>,
        version: Int,
        trackUri: suspend (MediaItem) -> Uri? = { null }
    ): MediaItem? {
        val uri = item.mediaMetadata.artworkUri ?: return null
        val key = MediaItems.artRef(item)?.let(CoverOverrides::keyOf) ?: return null
        if (key !in keys) return null
        val next = reversioned(uri, item, version, trackUri) ?: return null
        val meta = item.mediaMetadata.buildUpon().setArtworkUri(next).build()
        return item.buildUpon().setMediaMetadata(meta).build()
    }

    /**
     * The same item with [t]'s metadata (title, artist, album and the cover names in the artwork URI) when it plays
     * that file, else null: an identified track shows its new names, and its cover is looked up under them. The
     * playable part (URI, configuration) is kept, so a metadata-only replace never interrupts playback.
     */
    fun identified(item: MediaItem, t: TrackEntity): MediaItem? {
        if (item.mediaId != t.path) return null
        return item.buildUpon().setMediaMetadata(MediaItems.fromTrack(t).mediaMetadata).build()
    }

    /** The cover URI [version] applies to: [uri] itself, or the item's track's when [uri] is the fixed ambient path. */
    private suspend fun reversioned(uri: Uri, item: MediaItem, version: Int, trackUri: suspend (MediaItem) -> Uri?): Uri? =
        if (BrowseArtProvider.isAmbient(uri)) {
            trackUri(item)?.let {
                ArtUris.withVersion(it, version)
            }
        } else {
            ArtUris.withVersion(uri, version)
        }
}
