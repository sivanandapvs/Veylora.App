package com.tmplayer.torbox

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks whether a TorBox account is currently connected on this device without holding or syncing
 * API keys, tokens, or signed URLs.
 */
object TorBoxConnection {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    val isConnected: Boolean get() = _connected.value

    fun setConnected(value: Boolean) {
        _connected.value = value
    }
}
