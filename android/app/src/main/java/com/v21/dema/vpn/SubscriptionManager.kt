package com.v21.dema.vpn

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class SubscriptionResult(
    val towers: List<VlessNode?>,
    val usedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireTimestamp: Long = -1L,
    val error: String? = null
)

object SubscriptionManager {

    private val client = OkHttpClient.Builder()
        .callTimeout(9, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchAndDistribute(rawInput: String): SubscriptionResult = withContext(Dispatchers.IO) {
        val trimmed = normalizeImport(rawInput)
        if (trimmed.isEmpty()) {
            return@withContext SubscriptionResult(List(9) { null }, error = "Пустая ссылка")
        }

        if (isSupportedNodeUri(trimmed) && !trimmed.contains("\n")) {
            val single = parseNodeUri(trimmed)
                ?: return@withContext SubscriptionResult(List(9) { null }, error = "Не удалось разобрать ссылку")
            val list = MutableList<VlessNode?>(9) { null }
            list[0] = single
            return@withContext SubscriptionResult(list)
        }

        var usedBytes = 0L
        var totalBytes = 0L
        var expireTs = -1L

        val payloadText = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            val original = trimmed.toHttpUrlOrNull()
                ?: return@withContext SubscriptionResult(List(9) { null }, error = "Неверный адрес подписки")
            var lastError = "Нет связи с подпиской"
            var payload: String? = null
            for (address in listOf(original)) {
                try {
                    val request = Request.Builder().url(address)
                        .header("User-Agent", "V21-Android/1.0 (Xray)").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            lastError = "Сервер подписки вернул HTTP ${response.code}"
                        } else {
                            val body = response.body?.string().orEmpty()
                            if (decodeSubscriptionBody(body).lineSequence().none { parseNodeUri(it) != null }) {
                                lastError = "Сервер подписки не вернул поддерживаемые профили"
                            } else {
                                val info = parseUserInfoHeader(response.header("Subscription-Userinfo").orEmpty())
                                usedBytes = (info["upload"] ?: 0L) + (info["download"] ?: 0L)
                                totalBytes = info["total"] ?: 0L
                                expireTs = info["expire"] ?: -1L
                                payload = body
                            }
                        }
                    }
                } catch (_: java.io.InterruptedIOException) {
                    lastError = "Истекло время ожидания подписки"
                } catch (_: java.io.IOException) {
                    lastError = "Не удалось связаться с сервером подписки"
                }
                if (payload != null) break
            }
            payload ?: return@withContext SubscriptionResult(List(9) { null }, error = lastError)
        } else {
            trimmed
        }

        val decoded = decodeSubscriptionBody(payloadText)
        val nodes = decoded.lines()
            .map { normalizeImport(it) }
            .filter { isSupportedNodeUri(it) }
            .mapNotNull { parseNodeUri(it) }

        if (nodes.isEmpty()) {
            return@withContext SubscriptionResult(
                List(9) { null },
                error = "В подписке не найдено поддерживаемых узлов"
            )
        }

        val towers = distributeAcrossTowers(nodes)
        SubscriptionResult(
            towers = towers,
            usedBytes = usedBytes,
            totalBytes = totalBytes,
            expireTimestamp = expireTs
        )
    }

    fun normalizeImport(input: String): String = input
        .trim { it.isWhitespace() || it == '\uFEFF' || it == '\u200B' || it == '\u2060' }
        .removeSurrounding("\"")
        .removeSurrounding("'")
        .trim { it.isWhitespace() || it == '\uFEFF' || it == '\u200B' || it == '\u2060' }

    private fun isSupportedNodeUri(line: String): Boolean {
        return line.startsWith("vless://", true) ||
                line.startsWith("trojan://", true) ||
                line.startsWith("ss://", true) ||
                line.startsWith("vmess://", true) ||
                line.startsWith("hy2://", true) ||
                line.startsWith("hysteria2://", true)
    }

    private fun distributeAcrossTowers(nodes: List<VlessNode>): List<VlessNode?> {
        val result = MutableList<VlessNode?>(9) { null }
        val used = BooleanArray(nodes.size)

        // Сектор #01: приоритет VLESS TCP Reality
        val tcpIdx = nodes.indexOfFirst {
            it.scheme == "vless" && (it.type.equals("tcp", true) || it.type.isEmpty())
        }
        if (tcpIdx != -1) {
            result[0] = nodes[tcpIdx]
            used[tcpIdx] = true
        }

        // Сектор #02: приоритет XHTTP / SplitHTTP
        val xhttpIdx = nodes.indexOfFirst {
            !used[nodes.indexOf(it)] &&
                    (it.type.equals("xhttp", true) || it.type.equals("splithttp", true))
        }
        if (xhttpIdx != -1) {
            result[1] = nodes[xhttpIdx]
            used[xhttpIdx] = true
        }

        // Остальные башни заполняем по порядку (Trojan, SS-2022, Hy2, VMess и т.д.)
        var nextSlot = 0
        for (i in nodes.indices) {
            if (used[i]) continue
            while (nextSlot < 9 && result[nextSlot] != null) {
                nextSlot++
            }
            if (nextSlot >= 9) break
            result[nextSlot] = nodes[i]
            used[i] = true
        }
        return result
    }

    fun parseNodeUri(raw: String): VlessNode? {
        val trimmed = normalizeImport(raw)
        return when {
            trimmed.startsWith("vless://", true) -> parseVlessUri(trimmed)
            trimmed.startsWith("trojan://", true) -> parseTrojanUri(trimmed)
            trimmed.startsWith("ss://", true) -> parseShadowsocksUri(trimmed)
            trimmed.startsWith("vmess://", true) -> parseVmessUri(trimmed)
            trimmed.startsWith("hy2://", true) || trimmed.startsWith("hysteria2://", true) ->
                parseHysteria2Uri(trimmed)
            else -> null
        }
    }

    fun parseVlessUri(raw: String): VlessNode? {
        return try {
            val trimmed = normalizeImport(raw)
            if (!trimmed.startsWith("vless://", ignoreCase = true)) return null
            val uri = Uri.parse(trimmed)
            val uuid = uri.userInfo?.trim().orEmpty()
            val host = uri.host?.trim().orEmpty()
            val port = if (uri.port > 0) uri.port else 443
            if (uuid.isEmpty() || host.isEmpty() || port !in 1..65535) return null

            val fragment = uri.fragment?.let {
                try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
            }.orEmpty().ifBlank { "$host:$port" }

            VlessNode(
                rawUri = trimmed,
                name = fragment,
                uuid = uuid,
                host = host,
                port = port,
                scheme = "vless",
                type = uri.getQueryParameter("type")?.lowercase().orEmpty().ifEmpty { "tcp" },
                security = uri.getQueryParameter("security")?.lowercase().orEmpty().ifEmpty { "none" },
                sni = uri.getQueryParameter("sni").orEmpty(),
                fp = uri.getQueryParameter("fp").orEmpty().ifEmpty { "chrome" },
                pbk = uri.getQueryParameter("pbk").orEmpty(),
                sid = uri.getQueryParameter("sid").orEmpty(),
                flow = uri.getQueryParameter("flow").orEmpty(),
                path = uri.getQueryParameter("path").orEmpty().ifEmpty { "/" },
                serviceName = uri.getQueryParameter("serviceName").orEmpty(),
                hostHeader = uri.getQueryParameter("host").orEmpty(),
                alpn = uri.getQueryParameter("alpn").orEmpty(),
                allowInsecure = uri.getQueryParameter("allowInsecure") == "1"
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTrojanUri(raw: String): VlessNode? {
        return try {
            val uri = Uri.parse(raw)
            val password = uri.userInfo?.trim().orEmpty()
            val host = uri.host?.trim().orEmpty()
            val port = if (uri.port > 0) uri.port else 443
            if (password.isEmpty() || host.isEmpty()) return null

            val name = uri.fragment?.let {
                try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
            }.orEmpty().ifBlank { "$host:$port" }

            VlessNode(
                rawUri = raw,
                name = name,
                uuid = password,
                host = host,
                port = port,
                scheme = "trojan",
                type = uri.getQueryParameter("type")?.lowercase().orEmpty().ifEmpty { "tcp" },
                security = uri.getQueryParameter("security")?.lowercase().orEmpty().ifEmpty { "tls" },
                sni = uri.getQueryParameter("sni").orEmpty().ifEmpty { host },
                fp = uri.getQueryParameter("fp").orEmpty().ifEmpty { "chrome" },
                pbk = uri.getQueryParameter("pbk").orEmpty(),
                sid = uri.getQueryParameter("sid").orEmpty(),
                path = uri.getQueryParameter("path").orEmpty().ifEmpty { "/" },
                serviceName = uri.getQueryParameter("serviceName").orEmpty(),
                hostHeader = uri.getQueryParameter("host").orEmpty(),
                alpn = uri.getQueryParameter("alpn").orEmpty(),
                allowInsecure = uri.getQueryParameter("allowInsecure") == "1" || uri.getQueryParameter("insecure") == "1"
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseShadowsocksUri(raw: String): VlessNode? {
        return try {
            val withoutScheme = raw.substringAfter("://")
            val hashIdx = withoutScheme.indexOf('#')
            val mainPart = if (hashIdx != -1) withoutScheme.substring(0, hashIdx) else withoutScheme
            val name = if (hashIdx != -1) {
                try { URLDecoder.decode(withoutScheme.substring(hashIdx + 1), "UTF-8") } catch (_: Exception) { "Shadowsocks" }
            } else ""

            val queryIdx = mainPart.indexOf('?')
            val authAndAddr = if (queryIdx != -1) mainPart.substring(0, queryIdx) else mainPart

            val atIdx = authAndAddr.lastIndexOf('@')
            val method: String
            val password: String
            val hostPort: String

            if (atIdx != -1) {
                val userInfoRaw = authAndAddr.substring(0, atIdx)
                hostPort = authAndAddr.substring(atIdx + 1)
                val decodedUser = if (userInfoRaw.contains(':')) {
                    userInfoRaw
                } else {
                    tryDecodeBase64(userInfoRaw)
                }
                val colon = decodedUser.indexOf(':')
                if (colon == -1) return null
                method = decodedUser.substring(0, colon)
                password = decodedUser.substring(colon + 1)
            } else {
                // Полностью закодированный в Base64 формат ss://base64(method:password@host:port)
                val fullDecoded = tryDecodeBase64(authAndAddr)
                val fullAt = fullDecoded.lastIndexOf('@')
                if (fullAt == -1) return null
                val userPart = fullDecoded.substring(0, fullAt)
                hostPort = fullDecoded.substring(fullAt + 1)
                val colon = userPart.indexOf(':')
                if (colon == -1) return null
                method = userPart.substring(0, colon)
                password = userPart.substring(colon + 1)
            }

            val host = hostPort.substringBeforeLast(':').trim('[', ']')
            val port = hostPort.substringAfterLast(':').toIntOrNull() ?: return null
            if (host.isEmpty() || method.isEmpty()) return null

            VlessNode(
                rawUri = raw,
                name = name.ifBlank { "$host:$port" },
                uuid = password,
                host = host,
                port = port,
                scheme = "ss",
                type = "tcp",
                security = method
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVmessUri(raw: String): VlessNode? {
        return try {
            val b64 = raw.substringAfter("://").trim()
            val jsonStr = tryDecodeBase64(b64)
            val json = JSONObject(jsonStr)
            val host = json.optString("add")
            val port = json.optString("port").toIntOrNull() ?: json.optInt("port", 443)
            val uuid = json.optString("id")
            if (host.isEmpty() || uuid.isEmpty()) return null

            val ps = json.optString("ps").ifBlank { "$host:$port" }
            val net = json.optString("net", "tcp").lowercase()
            val tls = json.optString("tls", "none").lowercase()
            val sni = json.optString("sni").ifEmpty { json.optString("host") }
            val path = json.optString("path", "/")
            val hostHdr = json.optString("host")

            VlessNode(
                rawUri = raw,
                name = ps,
                uuid = uuid,
                host = host,
                port = port,
                scheme = "vmess",
                type = net,
                security = if (tls == "tls") "tls" else "none",
                sni = sni,
                path = path.ifEmpty { "/" },
                hostHeader = hostHdr
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseHysteria2Uri(raw: String): VlessNode? {
        return try {
            val normalized = raw.replaceFirst("hysteria2://", "hy2://", ignoreCase = true)
            val uri = Uri.parse(normalized)
            val auth = uri.userInfo.orEmpty()
            val host = uri.host?.trim().orEmpty()
            val port = if (uri.port > 0) uri.port else 443
            if (auth.isEmpty() || host.isEmpty() || port !in 1..65535) return null

            val name = uri.fragment?.let {
                try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
            }.orEmpty().ifBlank { "$host:$port" }

            VlessNode(
                rawUri = raw,
                name = name,
                uuid = auth,
                host = host,
                port = port,
                scheme = "hy2",
                type = "udp",
                security = "tls",
                sni = uri.getQueryParameter("sni").orEmpty().ifEmpty { host },
                pbk = uri.getQueryParameter("obfs-password").orEmpty(),
                sid = uri.getQueryParameter("obfs").orEmpty(),
                allowInsecure = uri.getQueryParameter("insecure") == "1"
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun tcpPing(host: String, port: Int, timeoutMs: Int = 1500): Int = withContext(Dispatchers.IO) {
        try {
            val start = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            -1
        }
    }

    suspend fun measureEndpointLatency(node: VlessNode, timeoutMs: Int = 1500): Int =
        if (node.scheme.equals("hy2", ignoreCase = true)) -1 else tcpPing(node.host, node.port, timeoutMs)

    suspend fun pingAllTowers(towers: List<VlessNode?>, timeoutMs: Int = 1500): List<Int> = coroutineScope {
        towers.map { node ->
            async(Dispatchers.IO) {
                if (node == null) -1 else measureEndpointLatency(node, timeoutMs)
            }
        }.awaitAll()
    }

    private fun decodeSubscriptionBody(body: String): String {
        val clean = normalizeImport(body)
        if (clean.lineSequence().any { isSupportedNodeUri(normalizeImport(it)) }) return clean
        return tryDecodeBase64(clean).ifEmpty { clean }
    }

    private fun tryDecodeBase64(input: String): String {
        return try {
            val normalized = input.filterNot { it.isWhitespace() }.replace('-', '+').replace('_', '/')
            val padded = when (normalized.length % 4) {
                2 -> "$normalized=="
                3 -> "$normalized="
                else -> normalized
            }
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseUserInfoHeader(header: String): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        for (part in header.split(';')) {
            val kv = part.trim().split('=')
            if (kv.size == 2) {
                kv[1].trim().toLongOrNull()?.let { result[kv[0].trim().lowercase()] = it }
            }
        }
        return result
    }
}