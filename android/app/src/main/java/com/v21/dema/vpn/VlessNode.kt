package com.v21.dema.vpn

data class VlessNode(
    val rawUri: String,
    val name: String,
    val uuid: String,
    val host: String,
    val port: Int,
    val scheme: String = "vless", // vless, trojan, ss, vmess, hy2
    val type: String = "tcp",
    val security: String = "reality",
    val sni: String = "",
    val fp: String = "chrome",
    val pbk: String = "",
    val sid: String = "",
    val flow: String = "",
    val path: String = "/",
    val serviceName: String = "",
    val hostHeader: String = "",
    val alpn: String = "",
    val allowInsecure: Boolean = false
) {
    val protocolLabel: String
        get() = when (scheme.lowercase()) {
            "trojan" -> "TROJAN"
            "ss" -> if (security.startsWith("2022-")) "SS-2022" else "SS"
            "vmess" -> "VMESS"
            "hy2" -> "HYSTERIA2"
            else -> when (type.lowercase()) {
                "xhttp", "splithttp" -> "XHTTP"
                "ws" -> "WS"
                "grpc" -> "GRPC"
                else -> "TCP"
            }
        }

    val displayTitle: String
        get() = "$name [$protocolLabel]"
}