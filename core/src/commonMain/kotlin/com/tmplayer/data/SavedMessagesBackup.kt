package com.tmplayer.data

import com.tmplayer.i18n.L
import com.tmplayer.platform.Logger
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputDocument
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageDocument
import dev.g000sha256.tdl.dto.MessageSendOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

sealed interface BackupSend {
    data object Sent : BackupSend
    data class Failed(val reason: String) : BackupSend
}

fun interface BackupSender {
    suspend fun send(text: String, fileName: String): BackupSend
}

object SavedMessagesBackup : BackupSender {

    const val TAG = "#VeyloraBackup"
    const val LEGACY_TAG = "#TMPlayerBackup"

    override suspend fun send(text: String, fileName: String): BackupSend = send(text, fileName, null)

    suspend fun send(text: String, fileName: String, settings: SettingsStore?): BackupSend {
        val owner = kotlinx.coroutines.currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        val session = Td.sessionFor(owner) ?: return BackupSend.Failed(L.signoutBackupOffline)
        var folder: File? = null
        return try {
            val td = session.client
            val myId = Td.myId().takeIf { it != 0L } ?: return BackupSend.Failed(L.signoutBackupOffline)
            val saved = td.createPrivateChat(myId, false).valueOrNull?.id ?: myId
            val chat = SyncDestinations.chatForBackup(settings, myId, saved, TdChannelProbe(td))
            val dir = ResumeSync.uploadDir() ?: return BackupSend.Failed(L.signoutBackupNoFolder)
            ResumeSync.sweep(dir)
            if (!ResumeSync.hasRoomFor(dir, text.toByteArray().size.toLong())) return BackupSend.Failed(L.syncchannelNoSpace)
            folder = File(dir, "$FOLDER_PREFIX${System.currentTimeMillis()}").apply { mkdirs() }
            val local = File(folder, fileName)
            local.writeText(text)
            val caption = FormattedText("$TAG\n${L.signoutBackupCaption}", emptyArray())
            val content = InputMessageDocument(InputDocument(InputFileLocal(local.absolutePath), null, true), caption)
            val options = MessageSendOptions(null, true, false, false, false, 0L, false, null, 0L, 0, false)
            val target = if (chat == saved || settings == null) chat else SyncDestinations.backupChatBeforeWrite(settings, TdChannelProbe(td), chat, saved)
            postWithFallback(target, saved, settings) { to -> post(td, to, options, content) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("SavedMessagesBackup", "Sending the backup failed", e)
            BackupSend.Failed(Failures.humanise(e))
        } finally {
            folder?.deleteRecursively()
        }
    }

    private suspend fun post(td: TdlClient, chat: Long, options: MessageSendOptions, content: InputMessageDocument): PostOutcome =
        coroutineScope {
            val results = java.util.concurrent.ConcurrentHashMap<Long, PostOutcome>()
            val ok = launch(start = CoroutineStart.UNDISPATCHED) {
                td.messageSendSucceededUpdates.collect { results[it.oldMessageId] = PostOutcome(BackupSend.Sent) }
            }
            val failed = launch(start = CoroutineStart.UNDISPATCHED) {
                td.messageSendFailedUpdates.collect {
                    results[it.oldMessageId] = PostOutcome(BackupSend.Failed(Failures.humanise(it.error.message)), it.error.message)
                }
            }
            try {
                val sent = waitingOutFlood(3, 60, { r: TdlResult<*> -> (r as? TdlResult.Failure)?.let { Failures.floodWaitSeconds(it.message) } }) {
                    OwnedSessions.ensure()
                    td.sendMessage(chat, null, null, options, null, content)
                }
                if (sent !is TdlResult.Success) return@coroutineScope PostOutcome(BackupSend.Failed(Failures.humanise(sent.errorMessage ?: "send")), sent.errorMessage)
                val id = sent.result.id
                if (sent.result.sendingState == null) return@coroutineScope PostOutcome(BackupSend.Sent)
                repeat(CONFIRM_TRIES) {
                    results[id]?.let { return@coroutineScope it }
                    delay(CONFIRM_STEP_MS)
                }
                results[id] ?: PostOutcome(BackupSend.Failed(L.signoutBackupSlow))
            } finally {
                ok.cancel()
                failed.cancel()
            }
        }

    internal class PostOutcome(val result: BackupSend, val raw: String? = null)

    internal suspend fun postWithFallback(
        chat: Long,
        saved: Long,
        settings: SettingsStore?,
        post: suspend (Long) -> PostOutcome,
    ): BackupSend {
        val first = post(chat)
        if (chat == saved || first.result is BackupSend.Sent || !SyncChannelCheck.refusedPosting(first.raw)) return first.result
        if (settings != null) SyncDestinations.notePostingRefused(settings)
        return post(saved).result
    }

    fun forgetFiles() {
        val dir = ResumeSync.uploadDir() ?: return
        dir.listFiles()?.filter { it.name.startsWith(FOLDER_PREFIX) }?.forEach { it.deleteRecursively() }
    }

    private const val FOLDER_PREFIX = "backup-"
    private const val CONFIRM_TRIES = 15
    private const val CONFIRM_STEP_MS = 2_000L
}

object SignOutBackup {
    const val TIMEOUT_MS = 40_000L

    @Volatile
    var sender: BackupSender = SavedMessagesBackup

    suspend fun save(
        export: suspend () -> String,
        fileName: String,
        sender: BackupSender = this.sender,
        timeoutMs: Long = TIMEOUT_MS,
        settings: SettingsStore? = null,
    ): BackupSend {
        val text = try {
            export()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return BackupSend.Failed(L.backupFailed)
        }
        return try {
            withTimeoutOrNull(timeoutMs) {
                if (sender === SavedMessagesBackup) SavedMessagesBackup.send(text, fileName, settings) else sender.send(text, fileName)
            } ?: BackupSend.Failed(L.signoutBackupSlow)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BackupSend.Failed(Failures.humanise(e))
        }
    }
}
