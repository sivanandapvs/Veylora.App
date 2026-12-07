package com.tmplayer.ui.browse

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.tmplayer.data.ArchiveFile
import com.tmplayer.i18n.L
import com.tmplayer.i18n.Translator
import com.tmplayer.ui.components.TvChoiceRow
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.theme.Tone

/*
 * A chat's compressed files at the foot of its listing: what TMPlayer met among the chat's
 * documents and cannot play, each with why, so a chat of ZIPs is not a chat that looks empty.
 */

/** The heading over the archives: how many, and, in a chat with no videos at all, that too. */
@Composable
private fun ArchivesHeading(count: Int, noVideos: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = if (noVideos) 8.dp else 24.dp, bottom = 4.dp)) {
        if (noVideos) {
            Text(L.browseNoPlayableVideos, style = MaterialTheme.typography.titleMedium, color = Tone.text)
        }
        Text("ZIP archives ($count)", style = MaterialTheme.typography.bodyMedium, color = Tone.muted)
    }
}

/**
 * One archive: its name, its kind and size, and the reason it is not played. A press says the
 * reason again as a message, so a press on a television is answered, never a dead key.
 */
@Composable
private fun ArchiveRow(file: ArchiveFile, onOpen: (ArchiveFile) -> Unit, modifier: Modifier = Modifier, partCount: Int = 1) {
    val size = file.sizeBytes.takeIf { it > 0 }?.let { Translator.messages.formatter.bytes(it) }
    val openLabel = if (partCount > 1) "$partCount parts · Open video inside ZIP" else "Open video inside ZIP"
    TvChoiceRow(
        title = file.fileName.ifBlank { file.kind.label },
        detail = if (com.tmplayer.data.SplitZip.canOpen(file)) openLabel else file.reason,
        trailing = listOfNotNull(file.kind.label, size).joinToString(" · "),
        icon = TmIcons.Archive,
        modifier = modifier,
        onClick = { onOpen(file) },
    )
}

/** One row per archive, led by its first known volume for a stable playback identity. */
private data class DisplayArchive(val file: ArchiveFile, val partCount: Int)

private fun displayArchives(archives: List<ArchiveFile>): List<DisplayArchive> =
    archives.groupBy(com.tmplayer.data.SplitZip::groupKey)
        .values.map { group ->
            val first = group.minBy(com.tmplayer.data.SplitZip::orderNumber)
            // Each Telegram document is one volume. Show the combined size for a split set,
            // rather than the size of only its first .zip.001 volume.
            val totalBytes = group.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            DisplayArchive(first.copy(sizeBytes = totalBytes), group.size)
        }

/** The archives as full width grid lines; [first] goes on the first when there is nothing above. */
internal fun LazyGridScope.archiveItems(
    archives: List<ArchiveFile>,
    noVideos: Boolean,
    first: FocusRequester?,
    onOpen: (ArchiveFile) -> Unit,
) {
    if (archives.isEmpty()) return
    val shown = displayArchives(archives)
    item(key = "archives-heading", span = { GridItemSpan(maxLineSpan) }) { ArchivesHeading(shown.size, noVideos) }
    shown.forEachIndexed { index, archive ->
        item(key = "archive-${archive.file.messageId}", span = { GridItemSpan(maxLineSpan) }) {
            ArchiveRow(archive.file, onOpen, if (index == 0 && first != null) Modifier.focusRequester(first) else Modifier, archive.partCount)
        }
    }
}

/** The same in a list of rows. */
internal fun LazyListScope.archiveItems(
    archives: List<ArchiveFile>,
    noVideos: Boolean,
    first: FocusRequester?,
    onOpen: (ArchiveFile) -> Unit,
) {
    if (archives.isEmpty()) return
    val shown = displayArchives(archives)
    item(key = "archives-heading") { ArchivesHeading(shown.size, noVideos) }
    shown.forEachIndexed { index, archive ->
        item(key = "archive-${archive.file.messageId}") {
            ArchiveRow(archive.file, onOpen, if (index == 0 && first != null) Modifier.focusRequester(first) else Modifier, archive.partCount)
        }
    }
}
