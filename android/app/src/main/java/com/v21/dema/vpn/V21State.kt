package com.v21.dema.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class V21UiState(
    val isConnected: Boolean = false,
    val tunnelVerified: Boolean? = null,
    val isConnecting: Boolean = false,
    val activeTower: Int = 0,
    val towers: List<VlessNode?> = List(9) { null },
    val towerPings: List<Int> = List(9) { -1 },
    val masterSubUrl: String = "",
    val pingMs: Int = -1,
    val downBps: Long = 0L,
    val upBps: Long = 0L,
    val downHistory: List<Long> = List(30) { 0L },
    val upHistory: List<Long> = List(30) { 0L },
    val connectedSinceMs: Long = 0L,
    val exitIp: String = "",
    val exitCountry: String = "",
    val sessionBytes: Long = 0L,
    val subUsedBytes: Long = 0L,
    val subTotalBytes: Long = 0L,
    val subExpireTimestamp: Long = -1L,
    val blockQuic: Boolean = true,
    val edgeMux: Boolean = false,
    val adShield: Boolean = false,
    val statusNote: String = "",
    val coreVersion: String = "",
    val isAppForeground: Boolean = true,
    val logs: List<String> = emptyList()
) {
    val activeNode: VlessNode?
        get() = towers.getOrNull(activeTower)
}

object V21State {
    private val _state = MutableStateFlow(V21UiState())
    val state: StateFlow<V21UiState> = _state.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun update(transform: (V21UiState) -> V21UiState) {
        _state.update(transform)
    }

    fun appendLog(message: String) {
        val line = "[${timeFormat.format(Date())}] $message"
        _state.update { cur ->
            cur.copy(logs = (cur.logs + line).takeLast(200))
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }
}