package com.tmplayer.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.tmplayer.platform.Logger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class AccountScopedDataStore(
    private val delegate: DataStore<Preferences>,
    private val folder: StateFlow<String?> = Accounts.activeFolder,
    private val isAccount: (String) -> Boolean = AccountKeys::isAccount,
    private val stamp: () -> AccountStamp = { Accounts.stamp },
) : DataStore<Preferences> {

    override val data: Flow<Preferences> = combine(delegate.data, folder) { prefs, f -> AccountViews.view(prefs, f, isAccount) }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val owner = currentCoroutineContext()[AccountOwner]?.stamp
        val address = currentCoroutineContext()[AccountAddress]
        val f = if (address != null) address.folder else owner?.folder ?: folder.value
        val stored = delegate.updateData { stored ->
            if (address == null && owner != null && owner != stamp()) {
                Logger.i(TAG, "a write for a profile no longer open was dropped")
                stored
            } else {
                AccountViews.merge(stored, transform(AccountViews.view(stored, f, isAccount)), f, isAccount)
            }
        }
        return AccountViews.view(stored, f, isAccount)
    }

    suspend fun everyProfileNow(): Map<String?, Preferences> {
        val raw = delegate.data.first()
        val folders = listOf<String?>(null) + raw.asMap().keys
            .mapNotNull { key -> key.name.takeIf { it.startsWith(AccountKeys.MARK) }?.drop(1)?.substringBefore(':') }
            .distinct()
        return folders.associateWith { AccountViews.view(raw, it, isAccount) }
    }

    suspend fun purge(folder: String) {
        delegate.updateData { stored -> AccountViews.without(stored, folder, isAccount) }
    }

    companion object {
        val ALL_ACCOUNT: (String) -> Boolean = { true }

        fun opened(delegate: DataStore<Preferences>, isAccount: (String) -> Boolean = AccountKeys::isAccount): DataStore<Preferences> =
            AccountScopedDataStore(delegate, isAccount = isAccount).also { store -> Accounts.onPurge(store::purge) }

        private const val TAG = "AccountScopedDataStore"
    }
}

internal object AccountViews {

    private fun marked(prefs: Preferences): Boolean = prefs.asMap().keys.any { it.name.startsWith(AccountKeys.MARK) }

    fun view(prefs: Preferences, folder: String?, isAccount: (String) -> Boolean): Preferences {
        if (folder == null && !marked(prefs)) return prefs
        val mark = folder?.let(AccountKeys::markOf)
        val out = mutablePreferencesOf()
        for ((key, value) in prefs.asMap()) {
            val name = key.name
            if (name.startsWith(AccountKeys.MARK)) {
                if (mark != null && name.startsWith(mark)) {
                    val plain = name.removePrefix(mark)
                    if (isAccount(plain)) out.putTyped(plain, value)
                }
            } else if (!isAccount(name) || folder == null) {
                out.putTyped(name, value)
            }
        }
        return out
    }

    fun merge(stored: Preferences, updated: Preferences, folder: String?, isAccount: (String) -> Boolean): Preferences {
        val out = stored.toMutablePreferences()
        val mark = folder?.let(AccountKeys::markOf)
        val doomed = out.asMap().keys.filter { key ->
            val name = key.name
            when {
                mark == null -> !name.startsWith(AccountKeys.MARK)
                name.startsWith(mark) -> isAccount(name.removePrefix(mark))
                else -> !name.startsWith(AccountKeys.MARK) && !isAccount(name)
            }
        }
        for (key in doomed) out.remove(key)
        for ((key, value) in updated.asMap()) {
            val name = key.name
            if (name.startsWith(AccountKeys.MARK)) continue
            val target = if (mark != null && isAccount(name)) mark + name else name
            out.putTyped(target, value)
        }
        return out
    }

    fun without(stored: Preferences, folder: String, isAccount: (String) -> Boolean): Preferences {
        val mark = folder.takeIf { it.isNotEmpty() }?.let(AccountKeys::markOf)
        val out = stored.toMutablePreferences()
        val doomed = out.asMap().keys.filter { key ->
            val name = key.name
            if (mark == null) !name.startsWith(AccountKeys.MARK) && isAccount(name) else name.startsWith(mark)
        }
        if (doomed.isEmpty()) return stored
        for (key in doomed) out.remove(key)
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun MutablePreferences.putTyped(name: String, value: Any) {
        when (value) {
            is Boolean -> this[booleanPreferencesKey(name)] = value
            is Int -> this[intPreferencesKey(name)] = value
            is Long -> this[longPreferencesKey(name)] = value
            is Float -> this[floatPreferencesKey(name)] = value
            is Double -> this[doublePreferencesKey(name)] = value
            is String -> this[stringPreferencesKey(name)] = value
            is Set<*> -> this[stringSetPreferencesKey(name)] = value.mapTo(HashSet()) { it.toString() }
            is ByteArray -> this[byteArrayPreferencesKey(name)] = value
        }
    }
}

class AccountAddress(val folder: String?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AccountAddress>
}
