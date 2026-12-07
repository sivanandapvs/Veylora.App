package com.tmplayer.data

import com.tmplayer.i18n.L

/** Classifies why TDLib refused or failed to start into actionable localized text. */
object StartFailures {

    enum class Kind { Blocked, SystemTooOld, FolderUnusable, Other }

    private val BLOCKED = Regex(
        """application control|smart app control|0x800711c7|blocked by group policy|software restriction polic""",
        RegexOption.IGNORE_CASE,
    )
    private val TOO_OLD = Regex("""version\s+\W?(GLIBC|GLIBCXX|CXXABI)_[0-9.]+\W?\s+not found""", RegexOption.IGNORE_CASE)
    private val FOLDER = Regex("""can't (init|create|open)( files| database)? director""", RegexOption.IGNORE_CASE)
    private val QUOTED = Regex("\"([^\"\\n]{1,$MAX_PATH})\"")

    fun kind(message: String?): Kind {
        val text = message.orEmpty().take(MAX_SCAN)
        return when {
            text.isBlank() -> Kind.Other
            BLOCKED.containsMatchIn(text) -> Kind.Blocked
            TOO_OLD.containsMatchIn(text) -> Kind.SystemTooOld
            FOLDER.containsMatchIn(text) -> Kind.FolderUnusable
            else -> Kind.Other
        }
    }

    fun folder(message: String?): String? =
        QUOTED.find(message.orEmpty().take(MAX_SCAN))?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun describe(error: Throwable?): String {
        val messages = causes(error).mapNotNull { it.message?.takeIf(String::isNotBlank) }
        val known = messages.firstNotNullOfOrNull { message -> sentence(kind(message), message) }
        if (known != null) return known
        val first = messages.firstOrNull() ?: error?.let { it::class.simpleName }.orEmpty()
        return L.errorsStartFailed(first.take(MAX_SHOWN))
    }

    fun describeRejected(message: String?): String =
        sentence(kind(message), message.orEmpty()) ?: L.errorsStartRejected(message.orEmpty().take(MAX_SHOWN))

    private fun sentence(kind: Kind, message: String): String? = when (kind) {
        Kind.Blocked -> L.errorsStartBlocked
        Kind.SystemTooOld -> L.errorsStartSystemTooOld
        Kind.FolderUnusable -> folder(message)?.let { L.errorsStartFolder(it) } ?: L.errorsStartFolderUnnamed
        Kind.Other -> null
    }

    private fun causes(error: Throwable?): List<Throwable> {
        val seen = mutableListOf<Throwable>()
        var at = error
        while (at != null && seen.size < MAX_CAUSES && seen.none { it === at }) {
            seen += at
            at = at.cause
        }
        return seen
    }

    private const val MAX_CAUSES = 8
    private const val MAX_SCAN = 4_000
    private const val MAX_PATH = 1_024
    private const val MAX_SHOWN = 600
}
