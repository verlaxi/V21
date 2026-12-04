package com.v21.dema.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.v21.dema.MainActivity
import com.v21.dema.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Locale

class V21VpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var exitIpJob: Job? = null
    private var pingJob: Job? = null
    private var coreController: CoreController? = null
    private var isCoreRunning: Boolean = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_STOP -> {
                    serviceScope.launch {
                        try {
                            stopVpnTunnel(resetState = true)
                        } catch (t: Throwable) {
                            V21State.appendLog("ОШИБКА ОСТАНОВКИ: ${t.localizedMessage ?: t.javaClass.simpleName}")
                        }
                    }
                    return START_NOT_STICKY
                }
                ACTION_START, null -> {
                    val currentState = V21State.state.value
                    val activeIndex = currentState.activeTower.coerceIn(0, (currentState.towers.size - 1).coerceAtLeast(0))
                    val node = currentState.activeNode ?: currentState.towers.getOrNull(activeIndex)

                    if (node == null) {
                        V21State.appendLog("ОШИБКА: нет активного узла в секторе #0${activeIndex + 1}")
                        V21State.update {
                            it.copy(
                                isConnecting = false,
                                isConnected = false,
                                statusNote = "НЕТ УЗЛА"
                            )
                        }
                        stopSelf()
                        return START_NOT_STICKY
                    }

                    val cleanTitle = cleanServerLabel(node.name, activeIndex)
                    val nowMs = System.currentTimeMillis()
                    V21State.update {
                        it.copy(
                            isConnecting = true,
                            isConnected = false,
                            statusNote = "ПОДКЛЮЧЕНИЕ",
                            connectedSinceMs = nowMs,
                            downBps = 0L,
                            upBps = 0L,
                            sessionBytes = 0L
                        )
                    }

                    try {
                        startForegroundWithNotification("Подключение • $cleanTitle", node.protocolLabel, nowMs)
                    } catch (fgsEx: Throwable) {
                        V21State.appendLog("ОШИБКА FOREGROUND: ${fgsEx.localizedMessage ?: fgsEx.javaClass.simpleName}")
                        V21State.update {
                            it.copy(
                                isConnecting = false,
                                isConnected = false,
                                statusNote = "Ошибка уведомления"
                            )
                        }
                        stopSelf()
                        return START_NOT_STICKY
                    }

                    serviceScope.launch {
                        try {
                            startVpnTunnel(node, cleanTitle, activeIndex, nowMs)
                        } catch (tunnelEx: Throwable) {
                            V21State.appendLog("ОШИБКА ТУННЕЛЯ: ${tunnelEx.localizedMessage ?: tunnelEx.javaClass.simpleName}")
                            V21State.update {
                                it.copy(
                                    isConnecting = false,
                                    isConnected = false,
                                    statusNote = "Ошибка туннеля"
                                )
                            }
                            stopSelf()
                        }
                    }
                    return START_STICKY
                }
            }
        } catch (globalEx: Throwable) {
            V21State.appendLog("КРИТИЧЕСКАЯ ОШИБКА СЕРВИСА: ${globalEx.localizedMessage ?: globalEx.javaClass.simpleName}")
            globalEx.printStackTrace()
            V21State.update {
                it.copy(
                    isConnecting = false,
                    isConnected = false,
                    statusNote = "Ошибка сервиса"
                )
            }
            try { stopSelf() } catch (_: Exception) {}
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        V21State.appendLog("Система отозвала разрешение VPN")
        serviceScope.launch {
            stopVpnTunnel(resetState = true)
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnelComponentsOnly()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startVpnTunnel(
        node: VlessNode,
        cleanTitle: String,
        activeIndex: Int,
        connectedSinceMs: Long
    ) {
        try {
            stopTunnelComponentsOnly()

            val snap = V21State.state.value
            val builder = Builder()
                .setSession("V21")
                .setMtu(XrayConfigBuilder.TUN_MTU)
                .addAddress("10.0.85.2", 24)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(XrayConfigBuilder.TUN_DNS)

            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: PackageManager.NameNotFoundException) {
            }

            val bypassedPackages = V21Storage.getBypassPackages(this)
            for (pkg in bypassedPackages) {
                if (pkg.isNotBlank() && pkg != packageName) {
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                    }
                }
            }

            val pfd = builder.establish()
                ?: throw IllegalStateException("Не удалось поднять интерфейс TUN (prepare не подтверждён)")
            tunInterface = pfd

            val configJson = buildXrayConfigJson(
                node = node,
                blockQuic = snap.blockQuic,
                adShield = snap.adShield,
                edgeMux = V21Storage.isEdgeMux(this)
            )

            val fd = pfd.fd
            if (fd < 0) {
                throw IllegalStateException("Некорректный файловый дескриптор TUN: $fd")
            }

            V21State.appendLog("Инициализация ядра Xray-core v26.11.9 [${node.protocolLabel}]")
            startXrayCore(configJson, fd)
            isCoreRunning = true

            V21State.update {
                it.copy(
                    isConnecting = false,
                    isConnected = true,
                    statusNote = "Проверяем трафик через VPN…",
                    connectedSinceMs = connectedSinceMs,
                    pingMs = -1,
                    tunnelVerified = null,
                    exitIp = "",
                    exitCountry = ""
                )
            }
            V21State.appendLog("Xray-core: туннель поднят (${node.protocolLabel}, AD-SHIELD=${if (snap.adShield) "ON" else "OFF"})")

            updateNotification("Проверяем трафик • $cleanTitle", node.protocolLabel, connectedSinceMs)
            V21TileService.requestTileUpdate(this)

            startStatsPolling(cleanTitle, node.protocolLabel, connectedSinceMs)
            probeExitIpViaTunnel()
            startPingPolling(activeIndex)
        } catch (e: Throwable) {
            val msg = e.localizedMessage ?: e.javaClass.simpleName
            V21State.appendLog("ОШИБКА ЗАПУСКА: $msg")
            stopVpnTunnel(resetState = true)
        }
    }

    private fun buildXrayConfigJson(node: VlessNode, blockQuic: Boolean, adShield: Boolean, edgeMux: Boolean): String {
        val hasGeo = File(filesDir, "geosite.dat").exists() && File(filesDir, "geoip.dat").exists()
        return XrayConfigBuilder.buildConfig(
            node = node,
            blockQuic = blockQuic,
            blockAds = adShield,
            hasGeoAssets = hasGeo,
            socksPort = 10808,
            edgeMux = edgeMux
        )
    }

    private fun startXrayCore(configJson: String, tunFd: Int) {
        Libv2ray.initCoreEnv(filesDir.absolutePath, "")
        val callback = object : CoreCallbackHandler {
            override fun onEmitStatus(p0: Long, p1: String?): Long {
                if (!p1.isNullOrBlank()) {
                    V21State.appendLog("Xray: $p1")
                }
                return 0L
            }

            override fun shutdown(): Long = 0L

            override fun startup(): Long = 0L
        }
        val controller = Libv2ray.newCoreController(callback)
        controller.startLoop(configJson, tunFd)
        coreController = controller
    }

    private fun stopXrayCore() {
        try {
            coreController?.stopLoop()
        } catch (_: Throwable) {
        } finally {
            coreController = null
            isCoreRunning = false
        }
    }

    private fun stopTunnelComponentsOnly() {
        statsJob?.cancel()
        statsJob = null
        exitIpJob?.cancel()
        exitIpJob = null
        pingJob?.cancel()
        pingJob = null

        stopXrayCore()

        try {
            tunInterface?.close()
        } catch (_: Throwable) {
        } finally {
            tunInterface = null
        }
    }

    fun stopVpnTunnel(resetState: Boolean = true) {
        stopTunnelComponentsOnly()
        if (resetState) {
            V21State.update {
                it.copy(
                    isConnecting = false,
                    isConnected = false,
                    statusNote = "ОТКЛЮЧЕНО",
                    tunnelVerified = null,
                    exitIp = "",
                    exitCountry = "",
                    downBps = 0L,
                    upBps = 0L
                )
            }
            V21State.appendLog("Xray-core: остановлен")
        }
        V21TileService.requestTileUpdate(this)
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun startStatsPolling(cleanTitle: String, protocolLabel: String, connectedSinceMs: Long) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            val uid = Process.myUid()
            var prevRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            var prevTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
            var tickCount = 0
            var lastNotifText = ""

            while (isActive && isCoreRunning) {
                delay(1500L)
                val currRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
                val currTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
                val deltaRx = (currRx - prevRx).coerceAtLeast(0L)
                val deltaTx = (currTx - prevTx).coerceAtLeast(0L)
                prevRx = currRx
                prevTx = currTx

                val safeDown = (deltaRx * 1000L) / 1500L
                val safeUp = (deltaTx * 1000L) / 1500L
                val deltaTotal = deltaRx + deltaTx

                V21State.update { cur ->
                    val nextDownHist = (cur.downHistory.drop(1) + safeDown).takeLast(30)
                    val nextUpHist = (cur.upHistory.drop(1) + safeUp).takeLast(30)
                    cur.copy(
                        downBps = safeDown,
                        upBps = safeUp,
                        downHistory = nextDownHist,
                        upHistory = nextUpHist,
                        sessionBytes = cur.sessionBytes + deltaTotal
                    )
                }

                tickCount++
                if (tickCount % 3 == 0) {
                    val notifText = "$cleanTitle • ↓ ${formatSpeed(safeDown)}  ↑ ${formatSpeed(safeUp)}"
                    if (notifText != lastNotifText) {
                        lastNotifText = notifText
                        updateNotification(notifText, protocolLabel, connectedSinceMs)
                    }
                }
            }
        }
    }

    private fun probeExitIpViaTunnel() {
        exitIpJob?.cancel()
        exitIpJob = serviceScope.launch {
            delay(900L)
            try {
                val info = withContext(Dispatchers.IO) {
                    val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 10808))
                    val conn = (URL("https://ipwho.is/").openConnection(proxy) as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                    }
                    conn.inputStream.bufferedReader().use { it.readText() }
                }
                val ip = Regex("\"ip\"\\s*:\\s*\"([^\"]+)\"").find(info)?.groupValues?.get(1).orEmpty()
                val cc = Regex("\"country_code\"\\s*:\\s*\"([^\"]+)\"").find(info)?.groupValues?.get(1).orEmpty()
                val city = Regex("\"city\"\\s*:\\s*\"([^\"]+)\"").find(info)?.groupValues?.get(1).orEmpty()
                val countryLabel = listOf(cc, city).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { "TUNNEL ACTIVE" }

                V21State.update {
                    it.copy(
                        exitIp = ip,
                        exitCountry = countryLabel
                    )
                }
                V21State.appendLog("Выход в сеть: $countryLabel")
            } catch (_: Throwable) {
            }
        }
    }

    private fun startPingPolling(activeIndex: Int) {
        pingJob?.cancel()
        pingJob = serviceScope.launch {
            delay(500L)
            while (isActive && isCoreRunning) {
                val rtt = measureTunnelLatency()
                if (!isActive || !isCoreRunning) break
                val verified = rtt > 0
                if (V21State.state.value.tunnelVerified != verified) {
                    V21State.appendLog(if (verified) "HTTPS через VPN работает" else "Нет ответа на HTTPS через VPN")
                }
                V21State.update { cur ->
                    val pings = cur.towerPings.toMutableList()
                    if (activeIndex in pings.indices) pings[activeIndex] = rtt
                    cur.copy(
                        pingMs = rtt,
                        towerPings = pings,
                        tunnelVerified = verified,
                        statusNote = if (verified) "ПОДКЛЮЧЕНО" else "Туннель поднят, трафик не подтверждён"
                    )
                }
                delay(if (verified) 30_000L else 8_000L)
            }
        }
    }

    private fun measureTunnelLatency(): Int {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 10808))
        for (endpoint in listOf("https://www.gstatic.com/generate_204", "https://api.ipify.org/")) {
            val start = SystemClock.elapsedRealtime()
            val connection = URL(endpoint).openConnection(proxy) as HttpURLConnection
            try {
                connection.connectTimeout = 3_000
                connection.readTimeout = 3_000
                connection.instanceFollowRedirects = false
                val code = connection.responseCode
                if (code == 204 || code == 200 && connection.inputStream.use { it.read() >= 0 }) {
                    return (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
                }
            } catch (_: java.io.IOException) {
            } finally {
                connection.disconnect()
            }
        }
        return -1
    }

    private fun cleanServerLabel(rawName: String, sectorIndex: Int = 0): String {
        val stripped = rawName
            .substringBefore("&")
            .substringBefore("?")
            .substringBefore("[")
            .substringBefore("=")
            .trim()
        val shortName = if (stripped.length > 20) stripped.take(19) + "…" else stripped
        return shortName.ifBlank { "SECTOR #0${sectorIndex + 1}" }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "V21 VPN Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Статус активного защищённого туннеля V21"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun startForegroundWithNotification(contentText: String, protocolLabel: String, whenMs: Long) {
        val notification = buildNotification(contentText, protocolLabel, whenMs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String, protocolLabel: String, whenMs: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(contentText, protocolLabel, whenMs))
    }

    private fun buildNotification(
        contentText: String,
        protocolLabel: String,
        whenMs: Long
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, V21VpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("V21 • $protocolLabel")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_v21_mono)
            .setColor(0xFFFCE300.toInt())
            .setWhen(whenMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Отключить", stopIntent).build())
            .build()
    }

    private fun formatSpeed(bps: Long): String {
        return when {
            bps >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", bps / 1_048_576.0)
            bps >= 1_024L -> "${bps / 1_024L} KB/s"
            else -> "0 KB/s"
        }
    }

    companion object {
        const val ACTION_START = "com.v21.dema.vpn.ACTION_START"
        const val ACTION_STOP = "com.v21.dema.vpn.ACTION_STOP"
        const val CHANNEL_ID = "v21_vpn_channel_v3"
        const val NOTIFICATION_ID = 2101
    }
}