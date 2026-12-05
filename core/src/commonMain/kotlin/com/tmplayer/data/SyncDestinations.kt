package com.tmplayer.data

import com.tmplayer.i18n.L
import com.tmplayer.platform.Logger
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.ChatListArchive
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.ChatMemberStatus
import dev.g000sha256.tdl.dto.ChatMemberStatusAdministrator
import dev.g000sha256.tdl.dto.ChatMemberStatusCreator
import dev.g000sha256.tdl.dto.ChatMemberStatusMember
import dev.g000sha256.tdl.dto.ChatMemberStatusRestricted
import dev.g000sha256.tdl.dto.ChatTypeSupergroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SyncChannelChoice(val chatId: Long, val title: String, val account: Long)

sealed class SyncChannelBlock(val code: String) {
    data object CountUnknown : SyncChannelBlock("unknown")
    data class MoreMembers(val count: Int) : SyncChannelBlock("members")
    data object Gone : SyncChannelBlock("gone")
    data object NotAChannel : SyncChannelBlock("group")
    data object Public : SyncChannelBlock("public")
    data object LinkedGroup : SyncChannelBlock("linked")
    data object NotOwner : SyncChannelBlock("notowner")
    data object OwnerLeft : SyncChannelBlock("left")
    data class PostingBlocked(val at: Long = 0L) : SyncChannelBlock("posting")

    fun encode(): String = when (this) {
        is MoreMembers -> "$code:$count"
        is PostingBlocked -> "$code:$at"
        else -> code
    }

    fun words(): String = when (this) {
        CountUnknown -> L.syncchannelBlockCountUnknown
        is MoreMembers -> L.syncchannelBlockMembers(count)
        Gone -> L.syncchannelBlockGone
        NotAChannel -> L.syncchannelBlockGroup
        Public -> L.syncchannelBlockPublic
        LinkedGroup -> L.syncchannelBlockLinked
        NotOwner -> L.syncchannelBlockNotOwner
        OwnerLeft -> L.syncchannelBlockLeft
        is PostingBlocked -> L.syncchannelBlockPosting
    }

    companion object {
        fun decode(text: String?): SyncChannelBlock? {
            if (text.isNullOrBlank()) return null
            val name = text.substringBefore(':')
            val arg = text.substringAfter(':', "")
            return when (name) {
                "unknown" -> CountUnknown
                "members" -> MoreMembers(arg.toIntOrNull()?.coerceIn(2, MAX_COUNT) ?: return null)
                "gone" -> Gone
                "group" -> NotAChannel
                "public" -> Public
                "linked" -> LinkedGroup
                "notowner" -> NotOwner
                "left" -> OwnerLeft
                "posting" -> PostingBlocked(arg.toLongOrNull()?.coerceAtLeast(0L) ?: 0L)
                else -> null
            }
        }

        private const val MAX_COUNT = 100_000_000
    }
}

data class ChannelFacts(
    val chatId: Long,
    val title: String,
    val isChannel: Boolean,
    val hasPublicName: Boolean,
    val hasLinkedChat: Boolean = false,
    val isForum: Boolean = false,
    val role: Role,
    val restricted: Boolean,
    val memberCount: Int,
) {
    enum class Role { Owner, OwnerLeft, Admin, Member, Outside }
}

sealed interface ProbeAnswer {
    data class Facts(val facts: ChannelFacts) : ProbeAnswer
    data object Gone : ProbeAnswer
    data class Unreachable(val reason: String) : ProbeAnswer
}

fun interface ChannelProbe {
    suspend fun facts(chatId: Long): ProbeAnswer
}

data class FullInfoFacts(val memberCount: Int, val linkedChatId: Long)

object ChannelFactsAssembler {
    fun assemble(
        chatId: Long,
        title: String,
        isChannel: Boolean,
        isForum: Boolean,
        hasPublicName: Boolean,
        role: ChannelFacts.Role,
        restricted: Boolean,
        groupMemberCount: Int,
        groupHasLinkedChat: Boolean,
        full: FullInfoFacts?,
        failure: String,
    ): ProbeAnswer {
        if (full == null) return ProbeAnswer.Unreachable(failure)
        return ProbeAnswer.Facts(
            ChannelFacts(
                chatId = chatId,
                title = title,
                isChannel = isChannel,
                hasPublicName = hasPublicName,
                hasLinkedChat = groupHasLinkedChat || full.linkedChatId != 0L,
                isForum = isForum,
                role = role,
                restricted = restricted,
                memberCount = maxOf(groupMemberCount, full.memberCount).coerceAtLeast(0),
            ),
        )
    }
}

sealed interface SyncJudgement {
    data class Use(val facts: ChannelFacts) : SyncJudgement
    data class Blocked(val block: SyncChannelBlock) : SyncJudgement
    data class Retry(val reason: String) : SyncJudgement
}

object SyncChannelCheck {
    fun judge(answer: ProbeAnswer): SyncJudgement = when (answer) {
        ProbeAnswer.Gone -> SyncJudgement.Blocked(SyncChannelBlock.Gone)
        is ProbeAnswer.Unreachable -> SyncJudgement.Retry(answer.reason)
        is ProbeAnswer.Facts -> {
            val f = answer.facts
            val block: SyncChannelBlock? = when {
                !f.isChannel || f.isForum -> SyncChannelBlock.NotAChannel
                f.role == ChannelFacts.Role.Outside -> SyncChannelBlock.Gone
                f.role == ChannelFacts.Role.OwnerLeft -> SyncChannelBlock.OwnerLeft
                f.role != ChannelFacts.Role.Owner -> SyncChannelBlock.NotOwner
                f.hasPublicName -> SyncChannelBlock.Public
                f.hasLinkedChat -> SyncChannelBlock.LinkedGroup
                f.restricted -> SyncChannelBlock.PostingBlocked()
                f.memberCount <= 0 -> SyncChannelBlock.CountUnknown
                f.memberCount >= 2 -> SyncChannelBlock.MoreMembers(f.memberCount)
                else -> null
            }
            if (block == null) SyncJudgement.Use(f) else SyncJudgement.Blocked(block)
        }
    }

    fun refusedPosting(message: String?): Boolean {
        val raw = message?.trim().orEmpty()
        return POSTING_REFUSED.any { raw.contains(it, ignoreCase = true) }
    }

    private val POSTING_REFUSED = listOf(
        "CHAT_WRITE_FORBIDDEN",
        "CHAT_ADMIN_REQUIRED",
        "USER_BANNED_IN_CHANNEL",
        "CHAT_RESTRICTED",
        "CHANNEL_PRIVATE",
        "USER_RESTRICTED",
        "CHAT_SEND_PLAIN_FORBIDDEN",
        "CHAT_SEND_DOCS_FORBIDDEN",
        "Have no rights to send",
        "not enough rights",
    )
}

sealed interface SyncPlace {
    val chatId: Long
    data class SavedMessages(override val chatId: Long, val why: SyncChannelBlock? = null) : SyncPlace
    data class Channel(override val chatId: Long, val title: String) : SyncPlace
    data class Unreachable(val reason: String) : SyncPlace {
        override val chatId: Long get() = 0L
    }
}

data class ChannelOption(val chatId: Long, val title: String)

sealed interface ChooseResult {
    data class Picked(val title: String, val created: Boolean) : ChooseResult
    data class Refused(val block: SyncChannelBlock) : ChooseResult
    data class CreatedUnverified(val title: String) : ChooseResult
    data class Failed(val reason: String) : ChooseResult
}

object SyncDestinations {

    private val createLock = Mutex()
    const val POSTING_RETRY_MS = 60 * 60 * 1000L
    const val CHANNEL_NAME = "Veylora sync"
    const val LEGACY_CHANNEL_NAME = "TMPlayer sync"

    suspend fun resolve(
        settings: SettingsStore,
        myId: Long,
        savedChat: Long,
        probe: ChannelProbe,
        now: Long = System.currentTimeMillis(),
    ): SyncPlace {
        val choice = settings.syncChannelNow() ?: return SyncPlace.SavedMessages(savedChat)
        if (choice.account != myId) {
            settings.setSyncChannel(null)
            return SyncPlace.SavedMessages(savedChat)
        }
        val stored = settings.syncChannelBlock.first()
        return when (val judged = SyncChannelCheck.judge(probe.facts(choice.chatId))) {
            is SyncJudgement.Use -> {
                if (stored is SyncChannelBlock.PostingBlocked && stored.at > 0 && now - stored.at in 0 until POSTING_RETRY_MS) {
                    return SyncPlace.SavedMessages(savedChat, stored)
                }
                if (stored != null) settings.setSyncChannelBlock(null)
                if (judged.facts.title.isNotBlank() && judged.facts.title != choice.title) {
                    settings.setSyncChannel(choice.copy(title = judged.facts.title))
                }
                SyncPlace.Channel(choice.chatId, judged.facts.title.ifBlank { choice.title })
            }
            is SyncJudgement.Blocked -> {
                if (stored != judged.block) settings.setSyncChannelBlock(judged.block)
                SyncPlace.SavedMessages(savedChat, judged.block)
            }
            is SyncJudgement.Retry -> SyncPlace.Unreachable(judged.reason)
        }
    }

    suspend fun chatForBackup(settings: SettingsStore?, myId: Long, savedChat: Long, probe: ChannelProbe): Long {
        if (settings == null) return savedChat
        return when (val place = resolve(settings, myId, savedChat, probe)) {
            is SyncPlace.Channel -> place.chatId
            is SyncPlace.SavedMessages -> place.chatId
            is SyncPlace.Unreachable -> savedChat
        }
    }

    suspend fun backupChatBeforeWrite(settings: SettingsStore, probe: ChannelProbe, chat: Long, savedChat: Long): Long =
        if (chat == savedChat || verifyBeforeWrite(settings, probe, chat) == null) chat else savedChat

    suspend fun verifyBeforeWrite(settings: SettingsStore, probe: ChannelProbe, chatId: Long): String? =
        when (val judged = SyncChannelCheck.judge(probe.facts(chatId))) {
            is SyncJudgement.Use -> null
            is SyncJudgement.Blocked -> {
                settings.setSyncChannelBlock(judged.block)
                judged.block.words()
            }
            is SyncJudgement.Retry -> judged.reason
        }

    suspend fun notePostingRefused(settings: SettingsStore, now: Long = System.currentTimeMillis()) {
        settings.setSyncChannelBlock(SyncChannelBlock.PostingBlocked(now))
    }

    internal suspend fun applyChoice(settings: SettingsStore, choice: SyncChannelChoice?): String? {
        val old = settings.syncChannelNow()
        if (old?.chatId == choice?.chatId) return null
        val hadFile = settings.resumeSyncFileNow() != 0L
        val oldName = old?.title?.ifBlank { null } ?: if (old != null) L.syncchannelThisChannel else L.syncchannelSavedMessages
        val newName = choice?.title?.ifBlank { null } ?: if (choice != null) L.syncchannelThisChannel else L.syncchannelSavedMessages
        settings.setSyncChannel(choice)
        settings.setResumeSyncFile(0L)
        settings.setSyncFileChat(0L)
        if (hadFile) settings.setSyncOldCopy(oldName) else if (settings.syncOldCopy.first() == newName) settings.setSyncOldCopy("")
        return if (hadFile) oldName else null
    }

    suspend fun candidates(td: TdlClient): List<ChannelOption> {
        val found = LinkedHashMap<Long, ChannelOption>()
        for (list in listOf(ChatListMain(), ChatListArchive())) {
            val ids = td.getChats(list, SCAN_LIMIT).valueOrNull?.chatIds ?: continue
            for (id in ids) {
                if (found.size >= MAX_OPTIONS) break
                val chat = td.getChat(id).valueOrNull ?: continue
                val type = chat.type as? ChatTypeSupergroup ?: continue
                if (!type.isChannel) continue
                val group = td.getSupergroup(type.supergroupId).valueOrNull ?: continue
                val status = group.status
                if (status !is ChatMemberStatusCreator || !status.isMember) continue
                if (group.usernames?.activeUsernames?.isNotEmpty() == true || !group.usernames?.editableUsername.isNullOrBlank()) continue
                if (group.hasLinkedChat || group.isForum || group.isBroadcastGroup) continue
                found[chat.id] = ChannelOption(chat.id, chat.title)
            }
        }
        return found.values.toList()
    }

    suspend fun choose(
        settings: SettingsStore,
        probe: ChannelProbe,
        myId: Long,
        chatId: Long,
        created: Boolean = false,
    ): ChooseResult = when (val judged = SyncChannelCheck.judge(probe.facts(chatId))) {
        is SyncJudgement.Use -> {
            val choice = SyncChannelChoice(chatId, judged.facts.title, myId)
            ResumeSync.changeDestination(settings, choice)
            ChooseResult.Picked(judged.facts.title, created)
        }
        is SyncJudgement.Blocked -> ChooseResult.Refused(judged.block)
        is SyncJudgement.Retry -> ChooseResult.Failed(judged.reason)
    }

    suspend fun create(settings: SettingsStore, td: TdlClient, myId: Long, name: String, description: String): ChooseResult =
        createLock.withLock {
            try {
                val probe = TdChannelProbe(td)
                val matchNames = setOf(name, CHANNEL_NAME, LEGACY_CHANNEL_NAME)
                for (option in candidates(td).filter { it.title in matchNames }) {
                    val taken = choose(settings, probe, myId, option.chatId)
                    if (taken is ChooseResult.Picked) return@withLock taken
                }
                val made = waitingOutFlood(
                    3, 60,
                    { r: TdlResult<*> -> (r as? TdlResult.Failure)?.let { Failures.floodWaitSeconds(it.message) } },
                ) {
                    OwnedSessions.ensure()
                    td.createNewSupergroupChat(name, false, true, description, null, 0, false)
                }
                if (made !is TdlResult.Success) return@withLock ChooseResult.Failed(createFailure(made.errorMessage))
                val chat = made.result
                var picked = choose(settings, probe, myId, chat.id, created = true)
                if (picked is ChooseResult.Refused && picked.block == SyncChannelBlock.CountUnknown) {
                    delay(RECHECK_MS)
                    picked = choose(settings, probe, myId, chat.id, created = true)
                }
                if (picked is ChooseResult.Refused) ChooseResult.CreatedUnverified(chat.title) else picked
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Creating the sync channel failed", e)
                ChooseResult.Failed(Failures.humanise(e))
            }
        }

    fun createFailure(message: String?): String {
        val raw = message.orEmpty()
        return if (raw.contains("CHANNELS_TOO_MUCH") || raw.contains("CHANNELS_ADMIN")) L.syncchannelTooMany else Failures.humanise(message)
    }

    private const val SCAN_LIMIT = 200
    private const val MAX_OPTIONS = 30
    private const val RECHECK_MS = 1_500L
    private const val TAG = "SyncDestinations"
}

class TdChannelProbe(private val td: TdlClient) : ChannelProbe {

    override suspend fun facts(chatId: Long): ProbeAnswer {
        try {
            var chat = td.getChat(chatId)
            if (chat is TdlResult.Failure && chat.message.contains("not found", ignoreCase = true)) {
                td.getChats(ChatListMain(), LOAD_LIMIT)
                td.getChats(ChatListArchive(), LOAD_LIMIT)
                chat = td.getChat(chatId)
                if (chat is TdlResult.Failure && chat.message.contains("not found", ignoreCase = true)) return ProbeAnswer.Gone
            }
            val loaded = (chat as? TdlResult.Success)?.result
                ?: return ProbeAnswer.Unreachable(Failures.humanise((chat as TdlResult.Failure).message))
            val type = loaded.type as? ChatTypeSupergroup
                ?: return ProbeAnswer.Facts(
                    ChannelFacts(chatId, loaded.title, false, false, role = ChannelFacts.Role.Outside, restricted = false, memberCount = 0),
                )
            val group = td.getSupergroup(type.supergroupId)
            val supergroup = (group as? TdlResult.Success)?.result
                ?: return ProbeAnswer.Unreachable(Failures.humanise((group as TdlResult.Failure).message))
            val fullResult = td.getSupergroupFullInfo(type.supergroupId)
            val full = (fullResult as? TdlResult.Success)?.result?.let { FullInfoFacts(it.memberCount, it.linkedChatId) }
            val names = supergroup.usernames
            return ChannelFactsAssembler.assemble(
                chatId = chatId,
                title = loaded.title,
                isChannel = type.isChannel,
                isForum = supergroup.isForum || supergroup.isBroadcastGroup,
                hasPublicName = names?.activeUsernames?.isNotEmpty() == true || !names?.editableUsername.isNullOrBlank(),
                role = roleOf(supergroup.status),
                restricted = supergroup.restrictionInfo != null,
                groupMemberCount = supergroup.memberCount,
                groupHasLinkedChat = supergroup.hasLinkedChat,
                full = full,
                failure = Failures.humanise((fullResult as? TdlResult.Failure)?.message),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ProbeAnswer.Unreachable(Failures.humanise(e))
        }
    }

    private fun roleOf(status: ChatMemberStatus?): ChannelFacts.Role = when (status) {
        is ChatMemberStatusCreator -> if (status.isMember) ChannelFacts.Role.Owner else ChannelFacts.Role.OwnerLeft
        is ChatMemberStatusAdministrator -> ChannelFacts.Role.Admin
        is ChatMemberStatusMember -> ChannelFacts.Role.Member
        is ChatMemberStatusRestricted -> if (status.isMember) ChannelFacts.Role.Member else ChannelFacts.Role.Outside
        else -> ChannelFacts.Role.Outside
    }

    private companion object {
        const val LOAD_LIMIT = 100
    }
}
