package com.v21.dema

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.v21.dema.ui.DemaWheel
import com.v21.dema.ui.SpeedOscilloscope
import com.v21.dema.ui.TacticalActionButton
import com.v21.dema.ui.TacticalBackground
import com.v21.dema.ui.TacticalCard
import com.v21.dema.ui.TrenchTapeBanner
import com.v21.dema.ui.V21BgCard
import com.v21.dema.ui.V21BootSplash
import com.v21.dema.ui.V21DemaRed
import com.v21.dema.ui.V21TextDim
import com.v21.dema.ui.V21TextMain
import com.v21.dema.ui.V21TrenchYellow
import com.v21.dema.vpn.AppBypassManager
import com.v21.dema.vpn.InstalledAppItem
import com.v21.dema.vpn.SubscriptionManager
import com.v21.dema.vpn.V21State
import com.v21.dema.vpn.V21Storage
import com.v21.dema.vpn.V21TileService
import com.v21.dema.vpn.V21UiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import libv2ray.Libv2ray
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var pendingStartUri: String? = null
    private var importJob: Job? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingStartUri?.let { _ ->
                V21TileService.startServiceViaIntent(this)
            }
        } else {
            V21State.update { it.copy(statusNote = "Разрешение VPN отклонено системой") }
        }
        pendingStartUri = null
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val scanned = result.contents?.trim()
        if (!scanned.isNullOrEmpty()) {
            handleSaveSubscriptionOrKey(scanned)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crashPrefs = getSharedPreferences("v21_crash", MODE_PRIVATE)
        val lastCrash = crashPrefs.getString("last_crash", null)
        if (!lastCrash.isNullOrBlank()) {
            V21State.appendLog("=== ПРОШЛЫЙ КРАШ ===\n$lastCrash")
            crashPrefs.edit().remove("last_crash").apply()
        }

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val trace = android.util.Log.getStackTraceString(throwable)
            crashPrefs.edit().putString("last_crash", trace).commit()
            defaultHandler?.uncaughtException(thread, throwable)
        }

        requestNotificationPermissionIfNeeded()
        initSavedStateAndAutoSync()

        setContent {
            val uiState by V21State.state.collectAsState()
            V21AppRoot(
                state = uiState,
                onToggleVpn = { handleToggleVpn() },
                onSelectTower = { idx -> handleSelectTower(idx) },
                onAutoEscape = { handleAutoEscape() },
                onSyncSub = { handleManualSync() },
                onScanQr = { launchQrScanner() },
                onSaveInput = { input -> handleSaveSubscriptionOrKey(input) },
                onClearCurrentTower = { handleClearCurrentTower() },
                onToggleQuic = { enabled ->
                    V21Storage.setBlockQuic(this, enabled)
                    V21State.update { it.copy(blockQuic = enabled, statusNote = "Применится при переподключении") }
                },
                onToggleEdgeMux = { enabled ->
                    V21Storage.setEdgeMux(this, enabled)
                    V21State.update { it.copy(edgeMux = enabled, statusNote = "Применится при переподключении") }
                },
                onToggleAdShield = { enabled ->
                    V21Storage.setAdShield(this, enabled)
                    V21State.update { it.copy(adShield = enabled, statusNote = "AD-SHIELD: переподключи VPN") }
                },
                getBypassPackages = { V21Storage.getBypassPackages(this) },
                onSaveBypassPackages = { updated -> V21Storage.setBypassPackages(this, updated) },
                onResetBypassDefault = {
                    V21Storage.setBypassPackages(this, V21Storage.DEFAULT_RU_BYPASS)
                    V21Storage.DEFAULT_RU_BYPASS
                },
                loadApps = { bypassSet -> AppBypassManager.loadInstalledApps(this, bypassSet) }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        V21State.update { it.copy(isAppForeground = true) }
    }

    override fun onStop() {
        super.onStop()
        V21State.update { it.copy(isAppForeground = false) }
    }

    private fun launchQrScanner() {
        val options = ScanOptions().apply {
            setPrompt("Наведи камеру на QR подписки Marzban или VLESS")
            setBeepEnabled(false)
            setOrientationLocked(true)
        }
        qrScanLauncher.launch(options)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun initSavedStateAndAutoSync() {
        val savedTowers = V21Storage.loadTowers(this)
        val (savedUsed, savedTotal, savedExpiry) = V21Storage.getSubscriptionInfo(this)
        val activeTower = V21Storage.getActiveTower(this)
        val masterSub = V21Storage.getMasterSubUrl(this)
        val blockQuic = V21Storage.isBlockQuic(this)
        val adShield = V21Storage.isAdShield(this)
        val coreVer = try { Libv2ray.checkVersionX() } catch (_: Exception) { "Xray" }

        V21State.update {
            it.copy(
                towers = savedTowers,
                activeTower = activeTower,
                masterSubUrl = masterSub,
                subUsedBytes = savedUsed,
                subTotalBytes = savedTotal,
                subExpireTimestamp = savedExpiry,
                blockQuic = blockQuic,
                edgeMux = V21Storage.isEdgeMux(this),
                adShield = adShield,
                coreVersion = coreVer
            )
        }

        lifecycleScope.launch {
            if (masterSub.isNotEmpty()) {
                val res = SubscriptionManager.fetchAndDistribute(masterSub)
                if (res.error == null) {
                    val storedTowers = V21Storage.saveTowers(this@MainActivity, res.towers, preserveCleared = true)
                    V21Storage.saveSubscriptionInfo(this@MainActivity, res)
                    V21State.update {
                        it.copy(
                            towers = storedTowers,
                            subUsedBytes = res.usedBytes,
                            subTotalBytes = res.totalBytes,
                            subExpireTimestamp = res.expireTimestamp
                        )
                    }
                    V21State.appendLog("Подписка синхронизирована автоматически")
                }
            }
            measureActivePing()
        }
    }

    private fun handleToggleVpn() {
        val current = V21State.state.value
        if (current.isConnected || current.isConnecting) {
            V21TileService.stopServiceViaIntent(this)
            return
        }

        val node = current.activeNode
        if (node == null) {
            V21State.update { it.copy(statusNote = "Сектор #0${current.activeTower + 1} пуст. Добавь подписку в SETUP.") }
            return
        }

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingStartUri = node.rawUri
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            V21TileService.startServiceViaIntent(this)
        }
    }

    private fun handleSelectTower(idx: Int) {
        V21Storage.setActiveTower(this, idx)
        val cachedPing = V21State.state.value.towerPings.getOrNull(idx) ?: -1
        V21State.update { it.copy(activeTower = idx, pingMs = cachedPing, statusNote = "") }

        val cur = V21State.state.value
        val newNode = cur.towers.getOrNull(idx)
        if (cur.isConnected && newNode != null) {
            V21TileService.startServiceViaIntent(this)
        } else {
            lifecycleScope.launch { measureActivePing() }
        }
    }

    /** Параллельно пингует все башни и переключается на самую быструю */
    private fun handleAutoEscape() {
        val cur = V21State.state.value
        if (cur.towers.all { it == null }) {
            V21State.update { it.copy(statusNote = "Нет загруженных серверов") }
            return
        }
        lifecycleScope.launch {
            V21State.update { it.copy(statusNote = "AUTO-ESCAPE: сканирую 9 башен...") }
            val pings = SubscriptionManager.pingAllTowers(cur.towers, timeoutMs = 1500)
            V21State.update { it.copy(towerPings = pings) }

            val bestIdx = pings.withIndex()
                .filter { it.value > 0 && cur.towers.getOrNull(it.index) != null }
                .minByOrNull { it.value }
                ?.index

            if (bestIdx == null) {
                V21State.update { it.copy(statusNote = "Ни одна башня не ответила на пинг") }
                V21State.appendLog("AUTO-ESCAPE: все сектора недоступны")
                return@launch
            }

            val bestPing = pings[bestIdx]
            val bestNode = cur.towers[bestIdx]!!
            V21Storage.setActiveTower(this@MainActivity, bestIdx)
            V21State.update {
                it.copy(
                    activeTower = bestIdx,
                    pingMs = bestPing,
                    statusNote = "AUTO-ESCAPE → #0${bestIdx + 1} (${bestPing} ms)"
                )
            }
            V21State.appendLog("AUTO-ESCAPE выбрал Сектор #0${bestIdx + 1}: ${bestNode.displayTitle} ($bestPing ms)")

            if (V21State.state.value.isConnected) {
                V21TileService.startServiceViaIntent(this@MainActivity)
            }
        }
    }

    private fun handleManualSync() {
        lifecycleScope.launch {
            val masterSub = V21Storage.getMasterSubUrl(this@MainActivity)
            if (masterSub.isNotEmpty()) {
                V21State.update { it.copy(statusNote = "Обновление подписки...") }
                val res = SubscriptionManager.fetchAndDistribute(masterSub)
                if (res.error == null) {
                    val storedTowers = V21Storage.saveTowers(this@MainActivity, res.towers, preserveCleared = true)
                    V21Storage.saveSubscriptionInfo(this@MainActivity, res)
                    V21State.update {
                        it.copy(
                            towers = storedTowers,
                            subUsedBytes = res.usedBytes,
                            subTotalBytes = res.totalBytes,
                            subExpireTimestamp = res.expireTimestamp,
                            statusNote = "Подписка обновлена"
                        )
                    }
                } else {
                    V21State.update { it.copy(statusNote = res.error) }
                }
            }
            val pings = SubscriptionManager.pingAllTowers(V21State.state.value.towers)
            val activeIdx = V21State.state.value.activeTower
            V21State.update { it.copy(towerPings = pings, pingMs = pings.getOrNull(activeIdx) ?: -1) }
        }
    }

    private fun handleSaveSubscriptionOrKey(rawInput: String) {
        val trimmed = SubscriptionManager.normalizeImport(rawInput)
        importJob?.cancel()
        importJob = lifecycleScope.launch {
            V21State.update { it.copy(statusNote = "Разбор протоколов...") }
            val isHttpSub = trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)
            val hasMultiVless = trimmed.startsWith("vless://", true) && trimmed.indexOf("vless://", 8) != -1

            if (isHttpSub || hasMultiVless || trimmed.lines().count { it.isNotBlank() } > 1) {
                val res = SubscriptionManager.fetchAndDistribute(trimmed)
                if (res.error != null) {
                    V21State.update { it.copy(statusNote = res.error) }
                    return@launch
                }
                if (isHttpSub) {
                    V21Storage.setMasterSubUrl(this@MainActivity, trimmed)
                    V21Storage.saveSubscriptionInfo(this@MainActivity, res)
                }
                V21Storage.saveTowers(this@MainActivity, res.towers)
                V21Storage.setActiveTower(this@MainActivity, 0)
                V21State.update {
                    it.copy(
                        towers = res.towers,
                        activeTower = 0,
                        masterSubUrl = if (isHttpSub) trimmed else it.masterSubUrl,
                        subUsedBytes = res.usedBytes,
                        subTotalBytes = res.totalBytes,
                        subExpireTimestamp = res.expireTimestamp,
                        statusNote = "Протоколы распределены по башням"
                    )
                }
                val pings = SubscriptionManager.pingAllTowers(res.towers)
                V21State.update { it.copy(towerPings = pings, pingMs = pings.getOrNull(0) ?: -1) }
            } else {
                val node = SubscriptionManager.parseNodeUri(trimmed)
                if (node == null) {
                    V21State.update { it.copy(statusNote = "Не удалось разобрать ссылку на сервер или подписку") }
                    return@launch
                }
                val activeIdx = V21State.state.value.activeTower
                V21Storage.saveSingleTower(this@MainActivity, activeIdx, node)
                val updated = V21Storage.loadTowers(this@MainActivity)
                V21State.update {
                    it.copy(towers = updated, statusNote = "Сохранено в Сектор #0${activeIdx + 1}")
                }
                measureActivePing()
            }
        }
    }

    private fun handleClearCurrentTower() {
        importJob?.cancel()
        val current = V21State.state.value
        val activeIdx = current.activeTower
        if (current.isConnected || current.isConnecting) {
            V21TileService.stopServiceViaIntent(this)
        }
        V21Storage.saveSingleTower(this, activeIdx, null)
        val updated = V21Storage.loadTowers(this)
        V21State.update {
            it.copy(
                towers = updated,
                towerPings = it.towerPings.mapIndexed { i, ping -> if (i == activeIdx) -1 else ping },
                pingMs = -1,
                statusNote = "Сектор #0${activeIdx + 1} очищен"
            )
        }
    }

    private suspend fun measureActivePing() {
        val cur = V21State.state.value
        val node = cur.activeNode
        if (node == null) {
            V21State.update { it.copy(pingMs = -1) }
            return
        }
        val ping = SubscriptionManager.measureEndpointLatency(node)
        val updatedPings = cur.towerPings.toMutableList()
        if (cur.activeTower in updatedPings.indices) {
            updatedPings[cur.activeTower] = ping
        }
        V21State.update { it.copy(pingMs = ping, towerPings = updatedPings) }
    }
}

@Composable
private fun V21AppRoot(
    state: V21UiState,
    onToggleVpn: () -> Unit,
    onSelectTower: (Int) -> Unit,
    onAutoEscape: () -> Unit,
    onSyncSub: () -> Unit,
    onScanQr: () -> Unit,
    onSaveInput: (String) -> Unit,
    onClearCurrentTower: () -> Unit,
    onToggleQuic: (Boolean) -> Unit,
    onToggleEdgeMux: (Boolean) -> Unit,
    onToggleAdShield: (Boolean) -> Unit,
    getBypassPackages: () -> Set<String>,
    onSaveBypassPackages: (Set<String>) -> Unit,
    onResetBypassDefault: () -> Set<String>,
    loadApps: suspend (Set<String>) -> List<InstalledAppItem>
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val accent by animateColorAsState(
        targetValue = if (state.isConnected) V21TrenchYellow else V21DemaRed,
        animationSpec = tween(durationMillis = 550),
        label = "themeAccent"
    )

    var sessionElapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state.isConnected, state.connectedSinceMs) {
        if (!state.isConnected || state.connectedSinceMs <= 0L) {
            sessionElapsedSec = 0L
        } else {
            while (true) {
                sessionElapsedSec = ((System.currentTimeMillis() - state.connectedSinceMs) / 1000L).coerceAtLeast(0L)
                delay(1000)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        TacticalBackground(accent = accent, isConnected = state.isConnected)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        text = "V21 // DEMA CONTROL",
                        color = V21TextMain,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 1.6.sp
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.isConnected) {
                        Text(
                            text = formatDurationUi(sessionElapsedSec),
                            color = V21TextMain,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accent.copy(alpha = 0.16f))
                            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = when {
                                state.isConnecting -> "SYNC"
                                state.isConnected -> "TRENCH"
                                else -> "DEMA"
                            },
                            color = accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.sp
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTab) {
                    0 -> MainControlTab(
                        state = state,
                        accent = accent,
                        elapsedSec = sessionElapsedSec,
                        onToggleVpn = onToggleVpn,
                        onSelectTower = onSelectTower,
                        onAutoEscape = onAutoEscape,
                        onSyncSub = onSyncSub,
                        onOpenSetup = { selectedTab = 3 }
                    )
                    1 -> BypassAppsTab(
                        accent = accent,
                        isConnected = state.isConnected,
                        getBypassPackages = getBypassPackages,
                        onSaveBypassPackages = onSaveBypassPackages,
                        onResetBypassDefault = onResetBypassDefault,
                        loadApps = loadApps
                    )
                    2 -> LogsTab(
                        state = state,
                        accent = accent,
                        onClear = { V21State.clearLogs() }
                    )
                    3 -> SetupTab(
                        state = state,
                        accent = accent,
                        onScanQr = onScanQr,
                        onSaveInput = onSaveInput,
                        onClearCurrentTower = onClearCurrentTower,
                        onToggleQuic = onToggleQuic,
                        onToggleEdgeMux = onToggleEdgeMux,
                        onToggleAdShield = onToggleAdShield
                    )
                }
            }

            FloatingBottomDock(
                selectedTab = selectedTab,
                accent = accent,
                onSelectTab = { selectedTab = it }
            )
            var showSplash by remember { mutableStateOf(true) }
            if (showSplash) {
                V21BootSplash(
                    accent = accent,
                    onFinished = { showSplash = false }
                )
            }
        }
    }
}

@Composable
private fun FloatingBottomDock(
    selectedTab: Int,
    accent: Color,
    onSelectTab: (Int) -> Unit
) {
    val items = listOf(
        Triple("MAIN", Icons.Rounded.Adjust, 0),
        Triple("BYPASS", Icons.Rounded.Shield, 1),
        Triple("LOGS", Icons.Rounded.Terminal, 2),
        Triple("SETUP", Icons.Rounded.Tune, 3)
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xEE0B0C12))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            items.forEach { (label, icon, idx) ->
                DockItem(
                    label = label,
                    icon = icon,
                    selected = selectedTab == idx,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectTab(idx) }
                )
            }
        }
    }
}

@Composable
private fun DockItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) accent else V21TextDim,
            modifier = Modifier.size(19.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            color = if (selected) accent else V21TextDim,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.8.sp
        )
    }
}

@Composable
private fun MainControlTab(
    state: V21UiState,
    accent: Color,
    elapsedSec: Long,
    onToggleVpn: () -> Unit,
    onSelectTower: (Int) -> Unit,
    onAutoEscape: () -> Unit,
    onSyncSub: () -> Unit,
    onOpenSetup: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val expireSuffix = when {
            state.subExpireTimestamp > 0L -> {
                val daysLeft = ((state.subExpireTimestamp * 1000L - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0L)
                " • $daysLeft ДН."
            }
            state.subExpireTimestamp == 0L && state.masterSubUrl.isNotEmpty() -> " • ∞"
            else -> ""
        }

        TrenchTapeBanner(
            text = when {
                state.isConnecting || state.isConnected && state.tunnelVerified == null -> "ПРОВЕРЯЕМ VPN..."
                state.isConnected && state.tunnelVerified == false -> "ТУННЕЛЬ ПОДНЯТ • НЕТ ОТВЕТА"
                state.isConnected -> "EAST IS UP // ТУННЕЛЬ АКТИВЕН$expireSuffix"
                else -> "DEMA STANDBY // ГОТОВ К ЗАПУСКУ$expireSuffix"
            },
            accent = accent,
            isConnected = state.isConnected
        )

        DemaWheel(
            towers = state.towers,
            towerPings = state.towerPings,
            activeTower = state.activeTower,
            accentColor = accent,
            isConnected = state.isConnected,
            isConnecting = state.isConnecting,
            size = 294.dp,
            onSelectTower = onSelectTower,
            onToggleVpn = onToggleVpn
        )

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    state.isConnecting -> "ПОДКЛЮЧЕНИЕ..."
                    state.isConnected -> "ЗАЩИЩЕНО • TRENCH"
                    else -> "НАЖМИ В ЦЕНТР ДЛЯ СТАРТА"
                },
                color = if (state.isConnected) accent else V21TextMain,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.6.sp
            )
            if (state.statusNote.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = state.statusNote,
                    color = Color(0xFFFFB74D),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        val node = state.activeNode
        val pingColor = when {
            state.pingMs in 1..120 -> Color(0xFF4ADE80)
            state.pingMs in 121..260 -> Color(0xFFFACC15)
            state.pingMs > 260 -> Color(0xFFF87171)
            else -> V21TextDim
        }

        TacticalCard(
            accent = accent,
            highlightBorder = state.isConnected,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "СЕКТОР #0${state.activeTower + 1} // ${node?.protocolLabel ?: "EMPTY"}",
                            color = V21TextDim,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.sp
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = node?.name ?: "НЕТ СЕРВЕРА — ОТКРОЙ SETUP",
                            color = V21TextMain,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(pingColor.copy(alpha = 0.14f))
                            .border(1.dp, pingColor.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (state.pingMs > 0) "${state.pingMs} ms" else "— ms",
                            color = pingColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            tint = if (state.exitIp.isNotEmpty()) accent else V21TextDim,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                state.exitCountry.isNotEmpty() -> state.exitCountry
                                state.isConnected -> "Определение узла выхода..."
                                node != null -> "VLESS // ${node.protocolLabel} REALITY"
                                else -> "Ожидание конфигурации"
                            },
                            color = if (state.exitIp.isNotEmpty()) V21TextMain else V21TextDim,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (state.adShield) {
                        Text(
                            text = "AD-SHIELD",
                            color = Color(0xFF4ADE80),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TacticalCard(
                accent = accent,
                modifier = Modifier
                    .weight(1.38f)
                    .height(116.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "↓ ${formatSpeedUi(state.downBps)}",
                            color = accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "↑ ${formatSpeedUi(state.upBps)}",
                            color = V21TextDim,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    SpeedOscilloscope(
                        downHistory = state.downHistory,
                        upHistory = state.upHistory,
                        accent = accent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    )
                }
            }

            TacticalCard(
                accent = accent,
                modifier = Modifier
                    .weight(1f)
                    .height(116.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "СЕССИЯ",
                            color = V21TextDim,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = formatBytesUi(state.sessionBytes),
                            color = V21TextMain,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    if (state.subTotalBytes > 0L) {
                        val ratio = (state.subUsedBytes.toFloat() / state.subTotalBytes.toFloat()).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "ЛИМИТ ${(ratio * 100).toInt()}%",
                                color = V21TextDim,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            LinearProgressIndicator(
                                progress = { ratio },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = accent,
                                trackColor = Color.White.copy(alpha = 0.12f)
                            )
                        }
                    } else {
                        Column {
                            Text(
                                text = "ВРЕМЯ",
                                color = V21TextDim,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = formatDurationUi(elapsedSec),
                                color = accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TacticalActionButton(
                label = "AUTO-ESCAPE",
                icon = Icons.Rounded.Bolt,
                accent = accent,
                emphasized = true,
                modifier = Modifier.weight(1.3f),
                onClick = onAutoEscape
            )
            TacticalActionButton(
                label = "SYNC",
                icon = Icons.Rounded.Sync,
                accent = accent,
                modifier = Modifier.weight(0.85f),
                onClick = onSyncSub
            )
            TacticalActionButton(
                label = "КЛЮЧ",
                accent = accent,
                modifier = Modifier.weight(0.75f),
                onClick = onOpenSetup
            )
        }

        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun BypassAppsTab(
    accent: Color,
    isConnected: Boolean,
    getBypassPackages: () -> Set<String>,
    onSaveBypassPackages: (Set<String>) -> Unit,
    onResetBypassDefault: () -> Set<String>,
    loadApps: suspend (Set<String>) -> List<InstalledAppItem>
) {
    val scope = rememberCoroutineScope()
    var bypassSet by remember { mutableStateOf(getBypassPackages()) }
    var allApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        allApps = loadApps(bypassSet)
        isLoading = false
    }

    val filtered = remember(allApps, searchQuery, filterMode, bypassSet) {
        allApps.filter { app ->
            val matchFilter = when (filterMode) {
                1 -> app.packageName in bypassSet
                2 -> app.isRuDefault
                else -> true
            }
            val matchSearch = searchQuery.isBlank() ||
                    app.appName.contains(searchQuery, ignoreCase = true) ||
                    app.packageName.contains(searchQuery, ignoreCase = true)
            matchFilter && matchSearch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ОБХОД VPN (НАПРЯМУЮ)",
                    color = V21TextMain,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (isConnected) {
                        "Переподключи VPN для применения"
                    } else {
                        "Исключено приложений: ${bypassSet.size}"
                    },
                    color = if (isConnected) Color(0xFFFFB74D) else V21TextDim,
                    fontSize = 11.sp
                )
            }
            OutlinedButton(
                onClick = {
                    val reset = onResetBypassDefault()
                    bypassSet = reset
                    scope.launch { allApps = loadApps(reset) }
                },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("СБРОС РФ", color = accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = V21TextDim, modifier = Modifier.size(18.dp)) },
            placeholder = { Text("Поиск: Сбер, Ozon, Госуслуги...", color = V21TextDim, fontSize = 12.sp) },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accent,
                unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                focusedTextColor = V21TextMain,
                unfocusedTextColor = V21TextMain,
                focusedContainerColor = V21BgCard,
                unfocusedContainerColor = V21BgCard
            )
        )

        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val chips = listOf("ВСЕ", "В ОБХОДЕ", "РФ-БАЗА")
            chips.forEachIndexed { idx, title ->
                val active = filterMode == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) accent.copy(alpha = 0.18f) else V21BgCard)
                        .border(
                            1.dp,
                            if (active) accent else Color.White.copy(alpha = 0.10f),
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { filterMode = idx }
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = title,
                        color = if (active) accent else V21TextDim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = accent)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    val bypassed = app.packageName in bypassSet
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(V21BgCard)
                            .border(
                                1.dp,
                                if (bypassed) accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.06f),
                                RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                val next = if (bypassed) bypassSet - app.packageName else bypassSet + app.packageName
                                bypassSet = next
                                onSaveBypassPackages(next)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (app.icon != null) {
                            Image(
                                bitmap = app.icon,
                                contentDescription = app.appName,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(accent.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = app.appName.take(1).uppercase(),
                                    color = accent,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Spacer(Modifier.width(10.dp))

                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = app.appName,
                                color = V21TextMain,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = app.packageName,
                                color = V21TextDim,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Switch(
                            checked = bypassed,
                            onCheckedChange = { checked ->
                                val next = if (checked) bypassSet + app.packageName else bypassSet - app.packageName
                                bypassSet = next
                                onSaveBypassPackages(next)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = accent
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsTab(
    state: V21UiState,
    accent: Color,
    onClear: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copiedNote by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ТЕРМИНАЛ XRAY",
                color = V21TextMain,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
            if (copiedNote.isNotEmpty()) {
                Text(text = copiedNote, color = accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val node = state.activeNode
                    val report = buildString {
                        appendLine("=== V21 DIAGNOSTIC REPORT ===")
                        appendLine("Core: ${state.coreVersion}")
                        appendLine("State: ${if (state.isConnected) "CONNECTED" else "DISCONNECTED"}")
                        appendLine("Protocol: ${node?.protocolLabel ?: "NONE"} | Ping: ${state.pingMs} ms")
                        appendLine("QUIC Block: ${state.blockQuic} | AD-SHIELD: ${state.adShield}")
                        appendLine("Exit: ${state.exitCountry.ifEmpty { "N/A" }}")
                        appendLine("--- Last 20 logs ---")
                        state.logs.takeLast(20).forEach { appendLine(it) }
                    }
                    clipboard.setText(AnnotatedString(report))
                    copiedNote = "РЕПОРТ СКОПИРОВАН"
                },
                modifier = Modifier.weight(1.2f),
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("РЕПОРТ", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }

            OutlinedButton(
                onClick = {
                    clipboard.setText(AnnotatedString(state.logs.joinToString("\n")))
                    copiedNote = "СКОПИРОВАНО"
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = V21TextMain, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("КОПИЯ", color = V21TextMain, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }

            OutlinedButton(
                onClick = {
                    onClear()
                    copiedNote = ""
                },
                modifier = Modifier.weight(0.9f),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(3.dp))
                Text("СБРОС", color = accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(Modifier.height(10.dp))

        TacticalCard(accent = accent, modifier = Modifier.fillMaxSize()) {
            if (state.logs.isEmpty()) {
                Text(
                    text = "[V21] Журнал пуст. Нажми центр Колеса Демы (IGNITION) для запуска туннеля.",
                    color = V21TextDim,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(state.logs) { line ->
                        val color = when {
                            line.contains("ОШИБКА", ignoreCase = true) -> Color(0xFFF87171)
                            line.contains("Выход в сеть") || line.contains("туннель поднят") -> Color(0xFF4ADE80)
                            line.contains("AUTO-ESCAPE") -> V21TrenchYellow
                            else -> Color(0xFFD6D8E4)
                        }
                        Text(
                            text = line,
                            color = color,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupTab(
    state: V21UiState,
    accent: Color,
    onScanQr: () -> Unit,
    onSaveInput: (String) -> Unit,
    onClearCurrentTower: () -> Unit,
    onToggleQuic: (Boolean) -> Unit,
    onToggleEdgeMux: (Boolean) -> Unit,
    onToggleAdShield: (Boolean) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var inputText by remember(state.masterSubUrl, state.activeTower, state.activeNode?.rawUri) {
        mutableStateOf(state.activeNode?.let { state.masterSubUrl.ifEmpty { it.rawUri } }.orEmpty())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TacticalCard(accent = accent, modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "ПОДПИСКА MARZBAN / КЛЮЧ VLESS",
                    color = V21TextMain,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "Вставь https:// подписку (автораскладка TCP/XHTTP и автообновление) или одиночный vless:// для Сектора #0${state.activeTower + 1}:",
                    color = V21TextDim,
                    fontSize = 11.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                            if (clip.isNotEmpty()) {
                                inputText = clip
                                onSaveInput(clip)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = V21TextMain, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("ИЗ БУФЕРА", color = V21TextMain, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }

                    OutlinedButton(
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, tint = accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("QR-СКАНЕР", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("https://... или vless://...", color = V21TextDim, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                        focusedTextColor = V21TextMain,
                        unfocusedTextColor = V21TextMain
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            inputText = ""
                            onClearCurrentTower()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("ОЧИСТИТЬ", color = V21TextDim, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    }
                    Button(
                        onClick = { onSaveInput(inputText) },
                        modifier = Modifier.weight(1.2f),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("СОХРАНИТЬ", fontWeight = FontWeight.Black, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        SetupToggleCard(
            title = "YouTube Shorts Boost (UDP 443)",
            subtitle = "Блокирует QUIC — видео и Shorts стартуют быстрее по TCP HTTP/2",
            checked = state.blockQuic,
            accent = accent,
            onCheckedChange = onToggleQuic
        )

        SetupToggleCard(
            title = "Ускорение EDGE (Mux)",
            subtitle = "Объединяет TCP-запросы V21-EDGE. Вступает в силу при переподключении.",
            checked = state.edgeMux,
            accent = accent,
            onCheckedChange = onToggleEdgeMux
        )

        SetupToggleCard(
            title = "AD-SHIELD (Блокировка рекламы)",
            subtitle = "Режет рекламные домены и трекеры прямо внутри Xray (geosite)",
            checked = state.adShield,
            accent = accent,
            onCheckedChange = onToggleAdShield
        )

        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun SetupToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    TacticalCard(accent = accent, highlightBorder = checked, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(text = title, color = V21TextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(text = subtitle, color = V21TextDim, fontSize = 11.sp)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black,
                    checkedTrackColor = accent
                )
            )
        }
    }
}

private fun formatBytesUi(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024.0 && i < units.lastIndex) {
        v /= 1024.0
        i++
    }
    return String.format(Locale.US, "%.2f %s", v, units[i])
}

private fun formatSpeedUi(bps: Long): String {
    return when {
        bps >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", bps / 1_048_576.0)
        bps >= 1_024L -> "${bps / 1_024L} KB/s"
        else -> "0 KB/s"
    }
}

private fun formatDurationUi(totalSec: Long): String {
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}