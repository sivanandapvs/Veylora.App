package com.tmplayer.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.longPreferencesKey

internal object SyncRemovals {

    fun watched(prefs: MutablePreferences, key: String, at: Long = System.currentTimeMillis()) {
        prefs[longPreferencesKey(SyncDocuments.WATCHED_REMOVAL_PREFIX + key)] = at
    }

    fun later(prefs: MutablePreferences, id: String, at: Long = System.currentTimeMillis()) {
        prefs[longPreferencesKey(SyncDocuments.LATER_REMOVAL_PREFIX + id)] = at
    }

    fun forgetWatched(prefs: MutablePreferences, key: String) {
        prefs.remove(longPreferencesKey(SyncDocuments.WATCHED_REMOVAL_PREFIX + key))
    }

    fun forgetLater(prefs: MutablePreferences, id: String) {
        prefs.remove(longPreferencesKey(SyncDocuments.LATER_REMOVAL_PREFIX + id))
    }

    fun prune(prefs: MutablePreferences, now: Long = System.currentTimeMillis()) {
        val oldest = now - SyncDocuments.REMOVAL_DAYS * 24 * 60 * 60 * 1000L
        val all = prefs.asMap().mapNotNull { (key, value) ->
            val name = key.name
            if (!name.startsWith(SyncDocuments.WATCHED_REMOVAL_PREFIX) && !name.startsWith(SyncDocuments.LATER_REMOVAL_PREFIX)) {
                return@mapNotNull null
            }
            name to ((value as? Long) ?: Long.MIN_VALUE)
        }
        val doomed = all.filter { it.second < oldest } +
            all.filter { it.second >= oldest }.sortedByDescending { it.second }.drop(SyncDocuments.MAX_REMOVALS)
        for ((name, _) in doomed) prefs.remove(longPreferencesKey(name))
    }
}
