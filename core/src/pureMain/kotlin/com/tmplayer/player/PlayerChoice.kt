package com.tmplayer.player

/**
 * Which player opens a video, from Settings, Playback, Default player: Veylora's own
 * ([TmPlayer], the default), a question each time ([Ask]), or one installed app ([App]).
 *
 * Stored as text: `tmplayer`, `ask` or `app:<package>/<class>`. The text comes from a settings
 * file or a backup written by another build or another phone, so [parse] trusts none of it: a
 * blank, unknown, truncated or absurdly long value is [TmPlayer], never an exception, and a
 * package that is not installed here is dealt with when it is used ([ExternalPlay.plan]), not
 * when it is read.
 */
sealed interface PlayerChoice {

    /** Veylora's built-in player (keeps `tmplayer` wire token for backup compatibility). */
    data object TmPlayer : PlayerChoice

    /** The chooser, every time. */
    data object Ask : PlayerChoice

    /** One app, by the component its `ACTION_VIEW` filter lives in: an explicit intent, never an implicit one. */
    data class App(val packageName: String, val className: String) : PlayerChoice

    /** As stored. */
    fun encode(): String = when (this) {
        TmPlayer -> TMPLAYER
        Ask -> ASK
        is App -> "$APP_PREFIX$packageName/$className"
    }

    companion object {
        const val TMPLAYER = "tmplayer"
        const val ASK = "ask"
        const val APP_PREFIX = "app:"
        private const val MAX_NAME = 255

        private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val classPattern = Regex("[A-Za-z_][A-Za-z0-9_$]*(\\.[A-Za-z_][A-Za-z0-9_$]*)*")

        /** A Java package name, or false: what an explicit intent may be aimed at. */
        fun isPackage(name: String): Boolean = name.length <= MAX_NAME && packagePattern.matches(name)

        /** A fully qualified class name. */
        fun isClass(name: String): Boolean = name.length <= MAX_NAME && classPattern.matches(name)

        /** The stored choice; anything unknown, blank, malformed or missing means [TmPlayer]. */
        fun parse(stored: String?): PlayerChoice {
            val text = stored?.trim() ?: return TmPlayer
            if (text.length > 2 * MAX_NAME + APP_PREFIX.length + 1) return TmPlayer
            return when {
                text.equals(TMPLAYER, ignoreCase = true) -> TmPlayer
                text.equals(ASK, ignoreCase = true) -> Ask
                text.startsWith(APP_PREFIX) -> appOrNull(text.removePrefix(APP_PREFIX)) ?: TmPlayer
                else -> TmPlayer
            }
        }

        private fun appOrNull(body: String): App? {
            val slash = body.indexOf('/')
            if (slash <= 0 || slash == body.lastIndex) return null
            val pkg = body.substring(0, slash)
            val cls = body.substring(slash + 1)
            if (!isPackage(pkg) || !isClass(cls)) return null
            return App(pkg, cls)
        }
    }
}

/**
 * An installed app that takes `ACTION_VIEW` for any video type, as `queryIntentActivities` found it.
 *
 * [acceptsFile] is a `content://` handoff (a finished download through the file provider),
 * [acceptsStream] an `http://` address (a video that is still coming down, through
 * `LoopbackStream`). Most players take both.
 */
data class ExternalApp(
    val packageName: String,
    val className: String,
    val label: String,
    val acceptsFile: Boolean = true,
    val acceptsStream: Boolean = true,
) {
    val choice: PlayerChoice.App get() = PlayerChoice.App(packageName, className)
}

/** The list the chooser and Settings show, and the rules for what a press on a video does. */
object ExternalPlay {

    /** VLC and MX Player lead the list, in this order. */
    val FIRST = listOf("org.videolan.vlc", "com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro")

    /** A name for a package that is no longer installed: well-known ones, else the package name. */
    fun nameOf(packageName: String): String = when (packageName) {
        "org.videolan.vlc" -> "VLC"
        "com.mxtech.videoplayer.ad" -> "MX Player"
        "com.mxtech.videoplayer.pro" -> "MX Player Pro"
        "is.xyz.mpv" -> "mpv"
        "com.brouken.player" -> "Just Player"
        "org.xbmc.kodi" -> "Kodi"
        else -> packageName
    }

    /** An external app that closes sooner than this after it opened, without playing, did not work. */
    const val EARLY_CLOSE_MS = 2_000L

    /** Bounds the list to a manageable size. */
    const val MAX_APPS = 40

    /**
     * [found] ready to show: this app left out ([ownPackage] and its debug/beta variants), one line
     * per package, [FIRST] first and the rest by name, at most [MAX_APPS].
     */
    fun order(found: List<ExternalApp>, ownPackage: String): List<ExternalApp> {
        val own = ownPackage.takeIf { it.isNotBlank() }
        val clean = found
            .filter { it.packageName.isNotBlank() && it.className.isNotBlank() }
            .filterNot { own != null && (it.packageName == own || it.packageName.startsWith("$own.")) }
            .map { if (it.label.isBlank()) it.copy(label = it.packageName) else it }
        val merged = LinkedHashMap<String, ExternalApp>()
        for (app in clean) {
            val have = merged[app.packageName]
            merged[app.packageName] = if (have == null) app else have.copy(
                acceptsFile = have.acceptsFile || app.acceptsFile,
                acceptsStream = have.acceptsStream || app.acceptsStream,
            )
        }
        return merged.values
            .sortedWith(
                compareBy<ExternalApp> { FIRST.indexOf(it.packageName).let { i -> if (i < 0) FIRST.size else i } }
                    .thenBy { it.label.lowercase() }
                    .thenBy { it.packageName },
            )
            .take(MAX_APPS)
    }

    fun displayNames(apps: List<ExternalApp>): List<String> {
        val count = apps.groupingBy { it.label.lowercase() }.eachCount()
        return apps.map { if ((count[it.label.lowercase()] ?: 0) > 1) "${it.label} (${it.packageName})" else it.label }
    }

    /** Why a press went to Veylora's own player. */
    enum class BuiltInWhy {
        Chosen,
        KidsLock,
        Casting,
        NoApps,
        CannotHand,
    }

    sealed interface Plan {
        data class BuiltIn(val why: BuiltInWhy) : Plan
        data class Ask(val apps: List<ExternalApp>, val gone: PlayerChoice.App? = null) : Plan
        data class Launch(val app: ExternalApp) : Plan
    }

    fun plan(
        choice: PlayerChoice,
        installed: List<ExternalApp>,
        kidsLocked: Boolean,
        casting: Boolean,
        forceAsk: Boolean = false,
        needsStream: Boolean = false,
        cannotHand: Boolean = false,
    ): Plan {
        if (kidsLocked) return Plan.BuiltIn(BuiltInWhy.KidsLock)
        if (casting) return Plan.BuiltIn(BuiltInWhy.Casting)
        if (choice == PlayerChoice.TmPlayer && !forceAsk) return Plan.BuiltIn(BuiltInWhy.Chosen)
        if (cannotHand) return Plan.BuiltIn(BuiltInWhy.CannotHand)
        val usable = if (needsStream) installed.filter { it.acceptsStream } else installed
        if (usable.isEmpty()) return Plan.BuiltIn(BuiltInWhy.NoApps)
        if (choice is PlayerChoice.App && !forceAsk) {
            val app = usable.firstOrNull { it.packageName == choice.packageName && it.className == choice.className }
                ?: usable.firstOrNull { it.packageName == choice.packageName }
            return if (app != null) Plan.Launch(app) else Plan.Ask(usable, gone = choice)
        }
        return Plan.Ask(usable)
    }

    fun closedTooFast(afterMs: Long, reportedPositionMs: Long?): Boolean =
        afterMs in 0 until EARLY_CLOSE_MS && (reportedPositionMs ?: 0L) <= 0L

    fun streamShouldClose(returned: Boolean, running: Boolean, holdsWindow: Boolean): Boolean =
        running && returned && !holdsWindow

    fun positionFrom(candidates: List<Long?>, durationMs: Long): Long? {
        val limit = if (durationMs > 0) durationMs else MAX_UNKNOWN_MS
        return candidates.firstOrNull { it != null && it in 1..limit }
    }

    private const val MAX_UNKNOWN_MS = 2L * 24 * 60 * 60 * 1000

    /** A stream to another app keeps what it reads on the disk, up to this cap per window. */
    const val STREAM_ROOM_CAP = 2L * 1024 * 1024 * 1024

    fun streamNeeds(remainingBytes: Long): Long = remainingBytes.coerceIn(0L, STREAM_ROOM_CAP)

    fun hasRoomToStream(remainingBytes: Long, freeBytes: Long): Boolean = freeBytes >= streamNeeds(remainingBytes)
}

sealed interface ExternalExtra {
    val key: String

    data class Text(override val key: String, val value: String) : ExternalExtra
    data class Whole(override val key: String, val value: Int) : ExternalExtra
    data class Long64(override val key: String, val value: Long) : ExternalExtra
    data class Flag(override val key: String, val value: Boolean) : ExternalExtra
}

object ExternalExtras {

    fun forApp(
        packageName: String,
        title: String,
        positionMs: Long,
        subtitleUri: String?,
    ): List<ExternalExtra> {
        val position = positionMs.coerceIn(0L, MAX_POSITION_MS)
        val cleanTitle = title.take(MAX_TITLE)
        val subtitle = subtitleUri?.takeIf { it.isNotBlank() && it.length <= MAX_URI }
        return buildList {
            if (cleanTitle.isNotBlank()) add(ExternalExtra.Text("title", cleanTitle))
            when {
                packageName == "org.videolan.vlc" -> {
                    if (position > 0) add(ExternalExtra.Long64("position", position))
                    if (subtitle != null) add(ExternalExtra.Text("subtitles_location", subtitle))
                }
                packageName.startsWith("com.mxtech.videoplayer") -> {
                    if (position > 0) add(ExternalExtra.Whole("position", position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
                    add(ExternalExtra.Flag("return_result", true))
                }
                packageName == "is.xyz.mpv" || packageName == "com.brouken.player" ->
                    if (position > 0) add(ExternalExtra.Whole("position", position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
                else -> Unit
            }
        }
    }

    fun takesSubtitleArray(packageName: String): Boolean = packageName.startsWith("com.mxtech.videoplayer")

    private const val MAX_TITLE = 200
    private const val MAX_URI = 2048
    private const val MAX_POSITION_MS = 48L * 60 * 60 * 1000
}

enum class TunneledMode(val key: String) {
    Auto("auto"),
    On("on"),
    Off("off"),
    ;

    companion object {
        fun from(stored: String?): TunneledMode {
            val clean = stored?.trim()?.lowercase() ?: return Auto
            return entries.firstOrNull { it.key == clean } ?: Auto
        }
    }
}
