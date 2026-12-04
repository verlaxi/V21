package com.v21.dema.vpn

import android.content.Context
import android.content.SharedPreferences

object V21Storage {
    private const val PREFS_NAME = "v21_dema_prefs"
    private const val KEY_MASTER_SUB = "master_sub_url"
    private const val KEY_ACTIVE_TOWER = "active_tower"
    private const val KEY_BLOCK_QUIC = "block_quic"
    private const val KEY_EDGE_MUX = "edge_mux"
    private const val KEY_BYPASS_PACKAGES = "bypass_packages"
    private const val KEY_LAST_SYNC = "last_sync_ms"
    private const val KEY_TOWER_PREFIX = "tower_uri_"
    private const val KEY_CLEARED_TOWERS = "cleared_towers"
    private const val KEY_AD_SHIELD = "ad_shield"

    // Базовый список российских приложений, которые сразу идут в обход VPN
    val DEFAULT_RU_BYPASS = setOf(
        // Банки и финансы
        "ru.sberbankmobile",
        "ru.sberbankmobile_alpha",
        "com.idamob.tinkoff.android",
        "ru.alfabank.mobile.android",
        "ru.vtb24.mobilebanking.android",
        "ru.gazprombank.android.mobilebank.app",
        "ru.raiffeisennews",
        "ru.sovcomcard.halva.v1",
        "ru.pochtabank.dbo",
        "ru.ozon.fintech.finance",
        "com.yandex.bank",
        "ru.mts.money",
        "ru.psbank.android",
        "ru.openbank.mobile",
        "ru.bspb",
        "ru.nspk.mirpay",
        "ru.nspk.sbpay",
        // Госсервисы
        "ru.rostel",
        "ru.gosuslugi.auto",
        "ru.gosuslugi.pos",
        "ru.mos.app",
        "ru.nalog.lkfl",
        "ru.fns.billchecker",
        // Маркетплейсы и магазины
        "ru.ozon.app.android",
        "com.wildberries.ru",
        "ru.beru.android",
        "com.avito.android",
        "ru.megamarket.marketplace",
        "ru.lamoda.lite",
        "ru.dns_shop.android",
        "ru.magnit.app",
        "ru.pyaterochka.app.browser",
        "ru.x5.perekrestok",
        "ru.sportmaster.app",
        // Яндекс, карты, такси, доставка
        "ru.yandex.searchplugin",
        "ru.yandex.yandexmaps",
        "ru.yandex.taxi",
        "ru.yandex.yandexnavi",
        "ru.foodfox.client",
        "ru.dublgis.dgismobile",
        "ru.sdek.app",
        "ru.russianpost.app",
        // Связь и операторы
        "ru.mts.mymts",
        "ru.megafon.mlk",
        "ru.beeline.services",
        "ru.tele2.mytele2",
        "ru.yota.android",
        // Соцсети, медиа, сервисы РФ
        "com.vkontakte.android",
        "com.vk.im",
        "ru.vk.store",
        "ru.ok.android",
        "ru.mail.mailapp",
        "ru.mail.cloud",
        "ru.kinopoisk",
        "ru.rutube.app",
        "com.vk.vkvideo"
    )

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getMasterSubUrl(context: Context): String {
        return prefs(context).getString(KEY_MASTER_SUB, "").orEmpty()
    }

    fun setMasterSubUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_MASTER_SUB, url.trim()).apply()
    }

    fun saveSubscriptionInfo(context: Context, result: SubscriptionResult) {
        prefs(context).edit()
            .putLong("sub_used_bytes", result.usedBytes)
            .putLong("sub_total_bytes", result.totalBytes)
            .putLong("sub_expire_timestamp", result.expireTimestamp)
            .apply()
    }

    fun getSubscriptionInfo(context: Context): Triple<Long, Long, Long> {
        val p = prefs(context)
        return Triple(p.getLong("sub_used_bytes", 0), p.getLong("sub_total_bytes", 0),
            p.getLong("sub_expire_timestamp", -1))
    }

    fun getActiveTower(context: Context): Int {
        return prefs(context).getInt(KEY_ACTIVE_TOWER, 0).coerceIn(0, 8)
    }

    fun setActiveTower(context: Context, index: Int) {
        prefs(context).edit().putInt(KEY_ACTIVE_TOWER, index.coerceIn(0, 8)).apply()
    }

    fun isBlockQuic(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_BLOCK_QUIC, true)
    }

    fun isEdgeMux(context: Context): Boolean = prefs(context).getBoolean(KEY_EDGE_MUX, false)

    fun setEdgeMux(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EDGE_MUX, enabled).apply()
    }

    fun setBlockQuic(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCK_QUIC, enabled).apply()
    }

    fun getLastSyncTime(context: Context): Long {
        return prefs(context).getLong(KEY_LAST_SYNC, 0L)
    }

    fun saveTowers(
        context: Context,
        towers: List<VlessNode?>,
        preserveCleared: Boolean = false
    ): List<VlessNode?> {
        val p = prefs(context)
        val cleared = if (preserveCleared) p.getStringSet(KEY_CLEARED_TOWERS, emptySet()).orEmpty() else emptySet()
        val stored = List(9) { i -> if (i.toString() in cleared) null else towers.getOrNull(i) }
        val editor = p.edit()
        if (!preserveCleared) editor.remove(KEY_CLEARED_TOWERS)
        for (i in stored.indices) {
            editor.putString("$KEY_TOWER_PREFIX$i", stored[i]?.rawUri.orEmpty())
        }
        editor.putLong(KEY_LAST_SYNC, System.currentTimeMillis())
        editor.apply()
        return stored
    }

    fun saveSingleTower(context: Context, index: Int, node: VlessNode?) {
        val idx = index.coerceIn(0, 8)
        val p = prefs(context)
        val cleared = p.getStringSet(KEY_CLEARED_TOWERS, emptySet()).orEmpty()
        val editor = p.edit()
        editor.putStringSet(KEY_CLEARED_TOWERS, if (node == null) cleared + idx.toString() else cleared - idx.toString())
        if (node != null) {
            // Убираем дубликат с других башен, если ключ уже стоял там
            for (i in 0 until 9) {
                if (i != idx) {
                    val existing = prefs(context).getString("$KEY_TOWER_PREFIX$i", "").orEmpty()
                    if (existing == node.rawUri) {
                        editor.putString("$KEY_TOWER_PREFIX$i", "")
                    }
                }
            }
        }
        editor.putString("$KEY_TOWER_PREFIX$idx", node?.rawUri.orEmpty())
        editor.apply()
    }

    fun loadTowers(context: Context): List<VlessNode?> {
        val p = prefs(context)
        return List(9) { i ->
            val raw = p.getString("$KEY_TOWER_PREFIX$i", "").orEmpty()
            SubscriptionManager.parseNodeUri(raw)
        }
    }

    fun getBypassPackages(context: Context): Set<String> {
        val p = prefs(context)
        if (!p.contains(KEY_BYPASS_PACKAGES)) {
            p.edit().putStringSet(KEY_BYPASS_PACKAGES, DEFAULT_RU_BYPASS).apply()
            return DEFAULT_RU_BYPASS
        }
        return p.getStringSet(KEY_BYPASS_PACKAGES, DEFAULT_RU_BYPASS).orEmpty()
    }

    fun setBypassPackages(context: Context, packages: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BYPASS_PACKAGES, packages).apply()
    }
    fun isAdShield(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_AD_SHIELD, false)
    }

    fun setAdShield(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AD_SHIELD, enabled).apply()
    }
}