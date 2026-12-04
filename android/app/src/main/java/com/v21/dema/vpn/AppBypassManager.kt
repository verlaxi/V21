package com.v21.dema.vpn

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledAppItem(
    val packageName: String,
    val appName: String,
    val icon: ImageBitmap? = null,
    val isRuDefault: Boolean = false
)

object AppBypassManager {

    suspend fun loadInstalledApps(
        context: Context,
        bypassSet: Set<String>
    ): List<InstalledAppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)

        apps.asSequence()
            .filter { it.packageName != selfPkg }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { info ->
                val label = try {
                    pm.getApplicationLabel(info).toString()
                } catch (_: Exception) {
                    info.packageName
                }
                val iconBitmap = try {
                    pm.getApplicationIcon(info).toBitmap(width = 84, height = 84).asImageBitmap()
                } catch (_: Exception) {
                    null
                }
                InstalledAppItem(
                    packageName = info.packageName,
                    appName = label,
                    icon = iconBitmap,
                    isRuDefault = info.packageName in V21Storage.DEFAULT_RU_BYPASS
                )
            }
            .sortedWith(
                compareByDescending<InstalledAppItem> { it.packageName in bypassSet }
                    .thenBy { it.appName.lowercase() }
            )
            .toList()
    }
}