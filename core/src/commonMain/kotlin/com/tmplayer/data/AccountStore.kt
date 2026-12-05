package com.tmplayer.data

import com.tmplayer.platform.Logger
import com.tmplayer.platform.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private const val TAG = "Accounts"

class AccountStore(val file: File) {
    private val backup: File get() = File(file.path + ".bak")

    fun read(): AccountList? = sequenceOf(file, backup).firstNotNullOfOrNull { candidate ->
        runCatching {
            candidate.takeIf { it.isFile && it.length() in 1..MAX_BYTES }?.readText()?.let(AccountCodec::decode)
        }.getOrNull()
    }

    fun write(list: AccountList): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(AccountCodec.encode(list))
        if (file.isFile) {
            backup.delete()
            if (!file.renameTo(backup)) file.delete()
        }
        temp.renameTo(file) || run {
            file.delete()
            temp.renameTo(file)
        }
    }.getOrElse { error ->
        Logger.w(TAG, "the account list could not be written", error)
        false
    }

    private companion object {
        const val MAX_BYTES = 256L * 1024
    }
}

sealed interface ProfileState {
    data object Ready : ProfileState
    data class Recoverable(val reason: Reason) : ProfileState

    enum class Reason {
        FolderMissing,
        NotAFolder,
        ReadOnly,
    }
}

object AccountDirs {
    fun beside(dir: File, folder: String): File = File(dir.path.trimEnd('/', '\\') + "-" + folder)

    fun pathsFor(base: Paths, profile: Profile?): Paths {
        val folder = profile?.folder ?: return base
        val raw = (base as? ProfilePaths)?.base ?: base
        return ProfilePaths(raw, folder)
    }

    fun stateOf(paths: Paths, profile: Profile): ProfileState = runCatching {
        val db = paths.databaseDir
        when {
            db.exists() && !db.isDirectory -> ProfileState.Recoverable(ProfileState.Reason.NotAFolder)
            !db.exists() && profile.signedIn -> ProfileState.Recoverable(ProfileState.Reason.FolderMissing)
            db.exists() && !db.canWrite() -> ProfileState.Recoverable(ProfileState.Reason.ReadOnly)
            else -> ProfileState.Ready
        }
    }.getOrDefault(ProfileState.Recoverable(ProfileState.Reason.FolderMissing))

    fun make(paths: Paths): Boolean = runCatching {
        listOf(paths.databaseDir, paths.filesDir).all { dir ->
            if (dir.exists() && !dir.isDirectory) dir.delete()
            dir.isDirectory || dir.mkdirs()
        }.also { made ->
            if (made) DatabaseMarker.ensure(paths.databaseDir)
        }
    }.getOrDefault(false)

    fun wipe(paths: Paths) {
        runCatching { deleteTree(paths.databaseDir) }
        runCatching { deleteTree(paths.filesDir) }
        runCatching { paths.downloadsDir.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete() }
    }

    fun bytesUnder(dir: File, limit: Int = 200_000): Long {
        var total = 0L
        var seen = 0
        val stack = ArrayDeque<File>().apply { add(dir) }
        while (stack.isNotEmpty() && seen < limit) {
            val next = stack.removeLast()
            val children = runCatching { next.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                seen++
                if (runCatching { child.isDirectory }.getOrDefault(false)) stack.add(child) else total += runCatching { child.length() }.getOrDefault(0L)
            }
        }
        return total
    }

    private fun deleteTree(root: File) {
        if (!root.exists()) return
        val order = ArrayList<File>()
        val stack = ArrayDeque<File>().apply { add(root) }
        while (stack.isNotEmpty()) {
            val next = stack.removeLast()
            order += next
            if (next.isDirectory) next.listFiles()?.let { stack.addAll(it) }
        }
        for (file in order.asReversed()) file.delete()
    }
}

class ProfilePaths(val base: Paths, val folder: String) : Paths {
    override val databaseDir: File get() = AccountDirs.beside(base.databaseDir, folder)
    override val filesDir: File get() = AccountDirs.beside(base.filesDir, folder)
    override val downloadsDir: File get() = AccountDirs.beside(base.downloadsDir, folder)
    override fun disk(): DiskInfo = base.disk()
    override fun downloadsDisk(): DiskInfo = base.downloadsDisk()
}

class AccountBook(
    private val store: AccountStore,
    now: Long = System.currentTimeMillis(),
    private val onChange: (AccountList) -> Unit = {},
    private val purge: suspend (folder: String) -> Unit = {},
) {
    private val lock = Any()
    private val _list: MutableStateFlow<AccountList>

    init {
        val read = store.read()
        val start = read ?: AccountRules.adopted(now)
        val recovered = AccountRules.recovered(start)
        if (read == null) {
            if (store.file.exists()) Logger.w(TAG, "the account list could not be read; starting with the login on this device's own folders")
        }
        if (read == null || recovered != read) store.write(recovered)
        if (recovered != read && read != null) Logger.i(TAG, "a switch or an add was cut short; reopening ${recovered.activeId}")
        _list = MutableStateFlow(recovered)
        onChange(recovered)
    }

    val list: StateFlow<AccountList> = _list.asStateFlow()
    val active: Profile get() = list.value.active ?: Profile(AccountRules.ADOPTED_ID, null)
    val photoDir: File get() = File(store.file.parentFile ?: File("."), "photos")

    fun update(transform: (AccountList) -> AccountList): AccountList = synchronized(lock) {
        val before = _list.value
        val after = transform(before)
        if (after == before) return before
        store.write(after)
        _list.value = after
        onChange(after)
        after
    }

    suspend fun purgeKeys(folder: String) {
        try {
            purge(folder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "a profile's keys could not be cleared", e)
        }
    }

    suspend fun sweep(base: Paths) {
        val list = _list.value
        val inUse = setOfNotNull(list.active?.folder ?: "", list.switchingTo?.let { id -> list.byId(id)?.folder ?: "" })
        val done = list.trash.filter { it !in inUse }
        if (done.isEmpty()) return
        for (folder in done) {
            val profile = Profile(id = "trash", folder = folder.ifEmpty { null })
            AccountDirs.wipe(AccountDirs.pathsFor(base, profile))
            try {
                purge(folder)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "a removed profile's keys could not be cleared", e)
            }
            runCatching { File(photoDir, "${folder.ifEmpty { AccountRules.ADOPTED_ID }}.jpg").delete() }
            Logger.i(TAG, "deleted the folders and keys of a removed profile")
        }
        update { it.copy(trash = it.trash - done.toSet()) }
    }
}

object Accounts {
    const val FILE_NAME = "accounts.json"

    private val folder = MutableStateFlow<String?>(null)
    val activeFolder: StateFlow<String?> = folder.asStateFlow()

    @Volatile
    private var current = AccountStamp(0L, null)
    val stamp: AccountStamp get() = current

    private val listeners = ArrayList<() -> Unit>()
    private val purgers = ArrayList<suspend (String) -> Unit>()

    @Volatile
    private var scope: CoroutineScope = newScope(current)
    val profileScope: CoroutineScope get() = scope

    @Volatile
    var book: AccountBook? = null
        private set

    fun open(dir: File): AccountBook = book ?: synchronized(this) {
        book ?: AccountBook(AccountStore(File(dir, FILE_NAME)), onChange = ::publish, purge = ::purge).also { book = it }
    }

    val active: Profile get() = book?.active ?: Profile(AccountRules.ADOPTED_ID, null)

    fun scopedFile(file: File, stamp: AccountStamp = current): File = scopedFile(file, stamp.folder)

    fun scopedFile(file: File, folder: String?): File {
        val name = folder ?: return file
        val stem = file.name.substringBeforeLast('.', file.name)
        val ext = file.name.substringAfterLast('.', "").let { if (it.isEmpty() || it == file.name) "" else ".$it" }
        return File(file.parentFile, "$stem-$name$ext")
    }

    fun onSwitch(block: () -> Unit) {
        synchronized(listeners) { listeners += block }
    }

    fun onPurge(block: suspend (folder: String) -> Unit) {
        synchronized(purgers) { purgers += block }
    }

    @Volatile
    private var registered = CompletableDeferred<Unit>()

    fun storesRegistered() {
        registered.complete(Unit)
    }

    suspend fun sweepOnceRegistered(book: AccountBook, paths: Paths, waitMs: Long = REGISTER_WAIT_MS) {
        withTimeoutOrNull(waitMs) { registered.await() }
        book.sweep(paths)
    }

    const val REGISTER_WAIT_MS = 10_000L

    internal suspend fun purge(folder: String) {
        for (each in synchronized(purgers) { purgers.toList() }) each(folder)
    }

    private fun newScope(stamp: AccountStamp) = CoroutineScope(SupervisorJob() + Dispatchers.Default + AccountOwner(stamp))

    private fun publish(list: AccountList) {
        val next = list.active?.folder
        val before: CoroutineScope = synchronized(this) {
            if (current.folder == next && folder.value == next) return
            val was = scope
            current = AccountStamp(current.generation + 1, next)
            scope = newScope(current)
            was
        }
        folder.value = next
        before.cancel()
        val each = synchronized(listeners) { listeners.toList() }
        for (listener in each) runCatching(listener)
    }

    internal fun resetForTest(book: AccountBook? = null) {
        synchronized(this) {
            this.book = book
            registered = CompletableDeferred()
        }
        publish(book?.list?.value ?: AccountRules.adopted(0L))
    }
}

val AccountStamp.isCurrent: Boolean get() = Accounts.stamp == this

class AccountOwner(val stamp: AccountStamp) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AccountOwner>
    override fun toString(): String = "AccountOwner(${stamp.generation})"
}
