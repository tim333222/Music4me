package app.mymusic.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.mymusic.AppContainer
import app.mymusic.data.db.TrackEntity

object MediaItems {
    const val EXTRA_DURATION_MS = "mymusic.durationMs"

    fun fromTrack(t: TrackEntity): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(t.title)
            .setArtist(t.artistCredit)
            .setAlbumTitle(t.albumTitle)
            .setAlbumArtist(t.albumArtistCredit)
            .setTrackNumber(t.trackNumber)
            .setDiscNumber(t.discNumber)
            .setReleaseYear(t.year)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(Bundle().apply { t.durationSec?.let { putLong(EXTRA_DURATION_MS, it * 1000L) } })
        t.coverArt?.let { meta.setArtworkUri(AppContainer.coverContentUri(it)) }
        return MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(AppContainer.trackUri(t.id))
            .setMediaMetadata(meta.build())
            .build()
    }

    /** Items arriving from a controller lose their URI on the way; it is rebuilt from the media ID. */
    fun withPlaybackUri(item: MediaItem): MediaItem =
        if (item.localConfiguration != null) item else item.buildUpon().setUri(AppContainer.trackUri(item.mediaId)).build()
}
