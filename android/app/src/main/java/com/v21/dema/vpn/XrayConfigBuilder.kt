package com.v21.dema.vpn

import org.json.JSONArray
import org.json.JSONObject

object XrayConfigBuilder {
    const val TUN_MTU = 1280
    const val TUN_DNS = "10.0.85.1"

    fun buildConfig(
        node: VlessNode,
        blockQuic: Boolean = true,
        blockAds: Boolean = false,
        hasGeoAssets: Boolean = true,
        socksPort: Int = 10808,
        edgeMux: Boolean = false
    ): String {
        val root = JSONObject()

        root.put("log", JSONObject().apply {
            put("loglevel", "warning")
        })

        root.put("stats", JSONObject())
        root.put("policy", JSONObject().apply {
            put("system", JSONObject().apply {
                put("statsOutboundUplink", true)
                put("statsOutboundDownlink", true)
            })
        })

        root.put("dns", JSONObject().apply {
            put("servers", JSONArray(listOf("https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query")))
            put("queryStrategy", "UseIPv4")
        })

        root.put("inbounds", JSONArray().apply {
            put(JSONObject().apply {
                put("tag", "tun-in")
                put("protocol", "tun")
                put("settings", JSONObject().apply {
                    put("name", "xray0")
                    put("mtu", TUN_MTU)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray(listOf("http", "tls", "quic")))
                    put("routeOnly", true)
                })
            })
            put(JSONObject().apply {
                put("tag", "socks-in")
                put("port", socksPort)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray(listOf("http", "tls", "quic")))
                    put("routeOnly", true)
                })
            })
        })

        root.put("outbounds", JSONArray().apply {
            put(buildProxyOutbound(node).apply {
                if (edgeMux && node.name.equals("V21-EDGE", ignoreCase = true) &&
                    node.scheme.equals("vless", ignoreCase = true) &&
                    node.type.equals("ws", ignoreCase = true) &&
                    node.security.equals("tls", ignoreCase = true)
                ) {
                    put("mux", JSONObject().apply {
                        put("enabled", true)
                        put("concurrency", 4)
                        put("xudpConcurrency", -1)
                        put("xudpProxyUDP443", "skip")
                    })
                }
            })
            put(JSONObject().apply {
                put("tag", "dns-out")
                put("protocol", "dns")
            })
            put(JSONObject().apply {
                put("tag", "direct")
                put("protocol", "freedom")
                put("settings", JSONObject().apply {
                    put("domainStrategy", "UseIPv4")
                })
            })
            put(JSONObject().apply {
                put("tag", "block")
                put("protocol", "blackhole")
            })
        })

        val rules = JSONArray()
        rules.put(JSONObject().apply {
            put("type", "field")
            put("inboundTag", JSONArray(listOf("tun-in")))
            put("ip", JSONArray(listOf(TUN_DNS)))
            put("port", 53)
            put("outboundTag", "dns-out")
        })

        if (blockQuic) {
            rules.put(JSONObject().apply {
                put("type", "field")
                put("network", "udp")
                put("port", 443)
                put("outboundTag", "block")
            })
        }

        if (blockAds && hasGeoAssets) {
            rules.put(JSONObject().apply {
                put("type", "field")
                put("domain", JSONArray(listOf("geosite:category-ads-all")))
                put("outboundTag", "block")
            })
        }

        if (hasGeoAssets) {
            rules.put(JSONObject().apply {
                put("type", "field")
                put("domain", JSONArray(listOf("geosite:category-ru", "regexp:.*\\.ru$", "regexp:.*\\.rf$")))
                put("outboundTag", "direct")
            })
            rules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray(listOf("geoip:private", "geoip:ru")))
                put("outboundTag", "direct")
            })
        } else {
            rules.put(JSONObject().apply {
                put("type", "field")
                put("domain", JSONArray(listOf("regexp:.*\\.ru$", "regexp:.*\\.rf$")))
                put("outboundTag", "direct")
            })
        }

        rules.put(JSONObject().apply {
            put("type", "field")
            put("network", "tcp,udp")
            put("outboundTag", "proxy")
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", rules)
        })

        return root.toString(2)
    }

    private fun buildProxyOutbound(node: VlessNode): JSONObject {
        return when (node.scheme.lowercase()) {
            "trojan" -> buildTrojanOutbound(node)
            "ss" -> buildShadowsocksOutbound(node)
            "vmess" -> buildVmessOutbound(node)
            "hy2" -> buildHysteria2Outbound(node)
            else -> buildVlessOutbound(node)
        }
    }

    private fun buildVlessOutbound(node: VlessNode): JSONObject {
        val userObj = JSONObject().apply {
            put("id", node.uuid)
            put("encryption", "none")
            val effectiveFlow = when {
                node.flow.isNotEmpty() -> node.flow
                node.security == "reality" && node.type == "tcp" -> "xtls-rprx-vision"
                else -> ""
            }
            if (effectiveFlow.isNotEmpty()) {
                put("flow", effectiveFlow)
            }
        }

        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vless")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().apply {
                    put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("users", JSONArray().apply { put(userObj) })
                    })
                })
            })
            put("streamSettings", buildStreamSettings(node))
        }
    }

    private fun buildTrojanOutbound(node: VlessNode): JSONObject {
        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "trojan")
            put("settings", JSONObject().apply {
                put("servers", JSONArray().apply {
                    put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("password", node.uuid)
                    })
                })
            })
            put("streamSettings", buildStreamSettings(node))
        }
    }

    private fun buildShadowsocksOutbound(node: VlessNode): JSONObject {
        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "shadowsocks")
            put("settings", JSONObject().apply {
                put("servers", JSONArray().apply {
                    put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("method", node.security.ifEmpty { "2022-blake3-aes-128-gcm" })
                        put("password", node.uuid)
                    })
                })
            })
        }
    }

    private fun buildVmessOutbound(node: VlessNode): JSONObject {
        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vmess")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().apply {
                    put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("users", JSONArray().apply {
                            put(JSONObject().apply {
                                put("id", node.uuid)
                                put("security", "auto")
                            })
                        })
                    })
                })
            })
            put("streamSettings", buildStreamSettings(node))
        }
    }

    private fun buildHysteria2Outbound(node: VlessNode): JSONObject {
        val stream = JSONObject().apply {
            put("network", "hysteria")
            put("security", "tls")
            put("tlsSettings", JSONObject().apply {
                put("serverName", node.sni.ifEmpty { node.host })
                put("alpn", JSONArray(listOf("h3")))
                put("allowInsecure", node.allowInsecure)
            })
            put("hysteriaSettings", JSONObject().apply {
                put("version", 2)
                put("auth", node.uuid)
            })
            if (node.sid.equals("salamander", ignoreCase = true) && node.pbk.isNotEmpty()) {
                put("finalmask", JSONObject().apply {
                    put("udp", JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "salamander")
                            put("settings", JSONObject().apply {
                                put("password", node.pbk)
                            })
                        })
                    })
                })
            }
        }

        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "hysteria")
            put("settings", JSONObject().apply {
                put("version", 2)
                put("address", node.host)
                put("port", node.port)
            })
            put("streamSettings", stream)
        }
    }

    private fun buildStreamSettings(node: VlessNode): JSONObject {
        val stream = JSONObject()
        val networkType = when (node.type.lowercase()) {
            "xhttp", "splithttp" -> "xhttp"
            "ws" -> "ws"
            "grpc" -> "grpc"
            else -> "tcp"
        }
        stream.put("network", networkType)

        when (networkType) {
            "xhttp" -> {
                stream.put("xhttpSettings", JSONObject().apply {
                    put("path", node.path.ifEmpty { "/" })
                    if (node.hostHeader.isNotEmpty()) put("host", node.hostHeader)
                    put("mode", "auto")
                })
            }
            "ws" -> {
                stream.put("wsSettings", JSONObject().apply {
                    put("path", node.path.ifEmpty { "/" })
                    if (node.hostHeader.isNotEmpty()) {
                        put("headers", JSONObject().apply { put("Host", node.hostHeader) })
                    }
                })
            }
            "grpc" -> {
                stream.put("grpcSettings", JSONObject().apply {
                    put("serviceName", node.serviceName.ifEmpty { node.path.trimStart('/') })
                })
            }
        }

        when (node.security.lowercase()) {
            "reality" -> {
                stream.put("security", "reality")
                stream.put("realitySettings", JSONObject().apply {
                    put("show", false)
                    put("fingerprint", node.fp.ifEmpty { "chrome" })
                    put("serverName", node.sni.ifEmpty { node.host })
                    put("publicKey", node.pbk)
                    put("shortId", node.sid)
                    put("spiderX", "/")
                })
            }
            "tls" -> {
                stream.put("security", "tls")
                stream.put("tlsSettings", JSONObject().apply {
                    put("serverName", node.sni.ifEmpty { node.host })
                    put("fingerprint", node.fp.ifEmpty { "chrome" })
                    put("allowInsecure", node.allowInsecure)
                    if (node.alpn.isNotEmpty()) {
                        put("alpn", JSONArray(node.alpn.split(',').map { it.trim() }))
                    }
                })
            }
            else -> stream.put("security", "none")
        }

        return stream
    }
}