package com.tmplayer.player

import com.tmplayer.data.MediaIdentity
import com.tmplayer.data.MediaItem
import com.tmplayer.data.TrackChoice
import com.tmplayer.torbox.TorBoxSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MultiPartPlaybackTest {

    @Test
    fun `PlayerActivity intent preserves TorBox identity when stepping to next part`() {
        val context = RuntimeEnvironment.getApplication()
        val part2 = MediaItem(
            chatId = 0L,
            messageId = 0L,
            fileId = 0,
            title = "Extended Film Part 2",
            sizeBytes = 2_000_000L,
            durationSec = 2400,
            mimeType = "video/x-matroska",
            thumbnailFileId = 0,
            miniThumbnail = null,
            date = 10,
            fileName = "Extended.Film.Part.2.mkv",
            identity = MediaIdentity.TorBox(TorBoxSource.Torrents, transferId = 99L, fileId = 55L),
            torBoxTransferName = "Extended Film",
        )
        val intent = PlayerActivity.intent(context, part2, "TorBox")
        assertEquals(99L, intent.getLongExtra("torbox_torrent_id", -1L))
        assertEquals(55L, intent.getLongExtra("torbox_file_id", -1L))
        assertEquals("Torrents", intent.getStringExtra("torbox_source"))
        assertEquals("Extended Film", intent.getStringExtra("torbox_transfer_name"))
    }

    @Test
    fun `carried audio and subtitle choices transfer once to next part under matching series key`() {
        val choice = TrackChoice(audioLanguage = "ja", textLanguage = "en", subtitlesOn = true)
        PlayerActivity.carryTrackChoiceToNext("Night Train", choice)
        assertNull(PlayerActivity.takeCarriedTrackChoice("Other Film"))
        assertEquals(choice, PlayerActivity.takeCarriedTrackChoice("Night Train"))
        assertNull(PlayerActivity.takeCarriedTrackChoice("Night Train"))
    }
}
