package com.xraytv.android.core

import android.net.Uri
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xraytv.android.model.AppSettings
import com.xraytv.android.model.RoutingPreset
import com.xraytv.android.model.RoutingRule
import com.xraytv.android.model.ServerProfile

/**
 * Generates Xray-core v26.x compliant JSON configurations (flat outbound settings,
 * native TUN inbound, per-nameserver DNS tags, FakeDNS, Mux, TLS fragmentation, and full routing).
 */
object XrayConfigBuilder {
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun buildVpnConfig(
        profile: ServerProfile,
        settings: AppSettings,
        customRules: List<RoutingRule>
    ): String {
        if (profile.protocol == "custom" && !profile.rawJson.isNullOrBlank()) {
            return patchCustomJsonForVpn(profile.rawJson, settings, customRules)
        }

        val root = JsonObject()

        // 1. Log
        root.add("log", JsonObject().apply {
            addProperty("loglevel", settings.logLevel.ifBlank { "warning" })
        })

        // 2. Stats & Policy
        root.add("stats", JsonObject())
        root.add("policy", JsonObject().apply {
            add("levels", JsonObject().apply {
                add("8", JsonObject().apply {
                    addProperty("handshake", 4)
                    addProperty("connIdle", 300)
                    addProperty("uplinkOnly", 1)
                    addProperty("downlinkOnly", 1)
                })
            })
            add("system", JsonObject().apply {
                addProperty("statsOutboundUplink", true)
                addProperty("statsOutboundDownlink", true)
            })
        })

        // 3. Optional FakeDNS
        if (settings.enableFakeDns) {
            root.add("fakedns", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("ipPool", "198.18.0.0/15")
                    addProperty("poolSize", 65535)
                })
                if (settings.enableIpv6) {
                    add(JsonObject().apply {
                        addProperty("ipPool", "fc00::/18")
                        addProperty("poolSize", 65535)
                    })
                }
            })
        }

        // 4. Inbounds (Native TUN + local/LAN SOCKS5)
        val inbounds = JsonArray()
        inbounds.add(createTunInbound(settings))
        inbounds.add(createSocksInbound(settings))
        root.add("inbounds", inbounds)

        // 5. Outbounds (Xray-core v26 flat settings!)
        val outbounds = JsonArray()
        val proxyOutbound = buildOutbound(profile, settings)
            ?: error("Не удалось собрать конфиг для протокола ${profile.protocol}")
        outbounds.add(proxyOutbound)

        // Direct
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            add("streamSettings", JsonObject().apply {
                add("sockopt", JsonObject().apply {
                    addProperty("domainStrategy", "UseIP")
                    add("happyEyeballs", JsonObject().apply {
                        addProperty("tryDelayMs", 250)
                        addProperty("interleave", 2)
                    })
                })
            })
        })

        // Block (modern Xray v26 freedom firewall block — zero deprecation warnings)
        outbounds.add(JsonObject().apply {
            addProperty("tag", "block")
            addProperty("protocol", "freedom")
            add("settings", JsonObject().apply {
                add("firewall", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("action", "block")
                        add("reply", JsonObject().apply { addProperty("type", "http") })
                    })
                })
            })
        })

        // DNS outbound
        outbounds.add(JsonObject().apply {
            addProperty("tag", "dns-out")
            addProperty("protocol", "dns")
        })

        // Optional TLS Fragment outbound
        if (settings.enableFragment) {
            outbounds.add(JsonObject().apply {
                addProperty("tag", "fragment")
                addProperty("protocol", "freedom")
                add("settings", JsonObject().apply {
                    add("fragment", JsonObject().apply {
                        addProperty("packets", settings.fragmentPackets.ifBlank { "tlshello" })
                        addProperty("length", settings.fragmentLength.ifBlank { "10-20" })
                        addProperty("interval", settings.fragmentInterval.ifBlank { "10-20" })
                    })
                })
                add("streamSettings", JsonObject().apply {
                    add("sockopt", JsonObject().apply {
                        addProperty("tcpNoDelay", true)
                    })
                })
            })
        }
        root.add("outbounds", outbounds)

        // 6. DNS
        root.add("dns", buildDns(profile, settings, customRules))

        // 7. Routing
        root.add("routing", buildRouting(settings, customRules))

        return gson.toJson(root)
    }

    /**
     * Minimal config specifically for libv2ray.MeasureOutboundDelay() (Proxy GET).
     */
    fun buildDelayTestConfig(profile: ServerProfile, allowInsecure: Boolean = false): String {
        if (profile.protocol == "custom" && !profile.rawJson.isNullOrBlank()) {
            val obj = JsonParser.parseString(profile.rawJson).asJsonObject
            obj.remove("inbounds")
            obj.remove("dns")
            obj.remove("fakedns")
            obj.remove("stats")
            obj.remove("policy")
            obj.add("log", JsonObject().apply { addProperty("loglevel", "none") })
            return gson.toJson(obj)
        }
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "none") })
        val outbounds = JsonArray()
        val probeSettings = AppSettings(enableFragment = false, enableMux = false, allowInsecureTls = allowInsecure)
        val proxyOut = buildOutbound(profile, probeSettings)
            ?: error("Unsupported profile ${profile.protocol}")
        outbounds.add(proxyOut)
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
        })
        root.add("outbounds", outbounds)
        return gson.toJson(root)
    }

    /**
     * Ephemeral SOCKS5-only Xray config for Proxy HEAD delay tests.
     */
    fun buildProxyHeadTestConfig(
        profile: ServerProfile,
        socksPort: Int,
        allowInsecure: Boolean = false
    ): String {
        val socksInbound = JsonObject().apply {
            addProperty("tag", "probe-socks")
            addProperty("listen", "127.0.0.1")
            addProperty("port", socksPort)
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", false)
            })
        }
        if (profile.protocol == "custom" && !profile.rawJson.isNullOrBlank()) {
            val obj = JsonParser.parseString(profile.rawJson).asJsonObject
            obj.add("inbounds", JsonArray().apply { add(socksInbound) })
            obj.remove("dns")
            obj.remove("fakedns")
            obj.remove("stats")
            obj.remove("policy")
            obj.add("log", JsonObject().apply { addProperty("loglevel", "none") })
            return gson.toJson(obj)
        }
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "none") })
        root.add("inbounds", JsonArray().apply { add(socksInbound) })
        val outbounds = JsonArray()
        val probeSettings = AppSettings(enableFragment = false, enableMux = false, allowInsecureTls = allowInsecure)
        val proxyOut = buildOutbound(profile, probeSettings)
            ?: error("Unsupported profile ${profile.protocol}")
        outbounds.add(proxyOut)
        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
        })
        root.add("outbounds", outbounds)
        return gson.toJson(root)
    }

    private fun patchCustomJsonForVpn(
        rawJson: String,
        settings: AppSettings,
        customRules: List<RoutingRule>
    ): String {
        val obj = JsonParser.parseString(rawJson).asJsonObject
        if (!obj.has("stats")) obj.add("stats", JsonObject())
        if (!obj.has("policy")) {
            obj.add("policy", JsonObject().apply {
                add("system", JsonObject().apply {
                    addProperty("statsOutboundUplink", true)
                    addProperty("statsOutboundDownlink", true)
                })
            })
        }
        val inbounds = obj.getAsJsonArray("inbounds") ?: JsonArray().also { obj.add("inbounds", it) }
        val hasTun = inbounds.any {
            it.isJsonObject && it.asJsonObject.get("protocol")?.asString == "tun"
        }
        if (!hasTun) inbounds.add(createTunInbound(settings))
        val hasSocks = inbounds.any {
            it.isJsonObject && it.asJsonObject.get("protocol")?.asString == "socks"
        }
        if (!hasSocks) inbounds.add(createSocksInbound(settings))

        val outbounds = obj.getAsJsonArray("outbounds") ?: JsonArray().also { obj.add("outbounds", it) }
        val hasDnsOut = outbounds.any {
            it.isJsonObject && it.asJsonObject.get("tag")?.asString == "dns-out"
        }
        if (!hasDnsOut) {
            outbounds.add(JsonObject().apply {
                addProperty("tag", "dns-out")
                addProperty("protocol", "dns")
            })
        }
        val routing = obj.getAsJsonObject("routing") ?: JsonObject().also { obj.add("routing", it) }
        val rules = routing.getAsJsonArray("rules") ?: JsonArray().also { routing.add("rules", it) }
        val newRules = JsonArray()
        newRules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun") })
            addProperty("port", "53")
            addProperty("outboundTag", "dns-out")
        })
        for (r in customRules.filter { it.enabled }) {
            buildRoutingRuleJsons(r).forEach { newRules.add(it) }
        }
        for (existing in rules) newRules.add(existing)
        routing.add("rules", newRules)
        return gson.toJson(obj)
    }

    private fun createTunInbound(settings: AppSettings): JsonObject = JsonObject().apply {
        addProperty("tag", "tun")
        addProperty("protocol", "tun")
        add("settings", JsonObject().apply {
            addProperty("name", "xray0")
            addProperty("MTU", settings.mtu.coerceIn(1280, 9000))
            addProperty("userLevel", 8)
        })
        add("sniffing", JsonObject().apply {
            addProperty("enabled", settings.enableSniffing || settings.enableFakeDns)
            add("destOverride", JsonArray().apply {
                add("http")
                add("tls")
                add("quic")
                if (settings.enableFakeDns) add("fakedns")
            })
        })
    }

    private fun createSocksInbound(settings: AppSettings): JsonObject = JsonObject().apply {
        addProperty("tag", "socks")
        addProperty("listen", if (settings.allowLanSocks) "0.0.0.0" else "127.0.0.1")
        addProperty("port", settings.socksPort)
        addProperty("protocol", "socks")
        add("settings", JsonObject().apply {
            addProperty("auth", "noauth")
            addProperty("udp", true)
            addProperty("userLevel", 8)
        })
        add("sniffing", JsonObject().apply {
            addProperty("enabled", settings.enableSniffing)
            add("destOverride", JsonArray().apply {
                add("http")
                add("tls")
                add("quic")
            })
        })
    }

    private fun buildDns(
        profile: ServerProfile,
        settings: AppSettings,
        customRules: List<RoutingRule>
    ): JsonObject {
        val dns = JsonObject()
        val servers = JsonArray()
        val domesticDns = settings.domesticDns.ifBlank { "77.88.8.8" }
        val remoteDns = settings.remoteDns.ifBlank { "1.1.1.1" }

        // Optional FakeDNS first for instant domain sniffing on TV
        if (settings.enableFakeDns) {
            servers.add("fakedns")
        }

        // 1. Direct DNS for proxy server hostname, LAN private, & direct rules
        val directDomains = linkedSetOf<String>()
        if (profile.address.isNotBlank() && !isIpAddress(profile.address)) {
            directDomains.add("full:${profile.address}")
        }
        if (settings.bypassLan) {
            directDomains.add("geosite:private")
        }
        if (settings.routingPreset == RoutingPreset.RU_BYPASS || settings.routingPreset == RoutingPreset.BLOCKED_ONLY) {
            directDomains.add("geosite:private")
            directDomains.add("geosite:category-ru")
        }
        val proxyDomains = linkedSetOf<String>()
        customRules.filter { it.enabled }.forEach { r ->
            when (r.outboundTag.lowercase()) {
                "direct" -> r.domains.forEach { d ->
                    val t = d.trim()
                    if (t.isNotEmpty()) directDomains.add(t)
                }
                "proxy" -> r.domains.forEach { d ->
                    val t = d.trim()
                    if (t.isNotEmpty()) proxyDomains.add(t)
                }
            }
        }

        // Explicit custom proxy-rule domains resolve via remote DNS first (overrides broad direct rules)
        if (proxyDomains.isNotEmpty()) {
            servers.add(buildDnsServerObj(remoteDns, "dns-remote", proxyDomains, skipFallback = true))
        }

        // Primary default DNS routed through VPN proxy (no leak to domestic DNS!)
        servers.add(buildDnsServerObj(remoteDns, "dns-remote", emptySet(), skipFallback = false))

        // Domestic DNS ONLY for matched direct domains & proxy hostname (skipFallback = true prevents leaks!)
        if (directDomains.isNotEmpty()) {
            servers.add(buildDnsServerObj(domesticDns, "dns-domestic", directDomains, skipFallback = true))
        }

        dns.add("servers", servers)
        dns.addProperty("queryStrategy", if (settings.enableIpv6) "UseIP" else "UseIPv4")
        return dns
    }

    private fun buildDnsServerObj(
        address: String,
        tag: String,
        domains: Set<String>,
        skipFallback: Boolean
    ): JsonObject = JsonObject().apply {
        addProperty("address", address)
        if (!address.contains("://")) {
            addProperty("port", 53)
        }
        addProperty("tag", tag)
        if (domains.isNotEmpty()) {
            add("domains", JsonArray().apply { domains.forEach { add(it) } })
        }
        if (skipFallback) {
            addProperty("skipFallback", true)
        }
    }

    private fun buildRouting(settings: AppSettings, customRules: List<RoutingRule>): JsonObject {
        val routing = JsonObject()
        routing.addProperty("domainStrategy", settings.domainStrategy.ifBlank { "IPIfNonMatch" })
        val rules = JsonArray()

        // 1. Hijack TUN port 53 to Xray DNS module
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun") })
            addProperty("port", "53")
            addProperty("outboundTag", "dns-out")
        })

        // 1b. Reject DoT probes on virtual TUN DNS (10.10.0.2:853) so Android Private DNS
        // immediately falls back to plain TUN port 53 -> Xray dns-out (split-DNS & FakeDNS)
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("tun") })
            add("ip", JsonArray().apply {
                add("10.10.0.2")
                if (settings.enableIpv6) add("fd00:10::2")
            })
            addProperty("port", "853")
            addProperty("outboundTag", "block")
        })

        // 2. DNS module queries routing
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("dns-domestic") })
            addProperty("outboundTag", "direct")
        })
        rules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("dns-remote") })
            addProperty("outboundTag", "proxy")
        })

        // 3. Bypass LAN private IPs
        if (settings.bypassLan) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply { add("geoip:private") })
                addProperty("outboundTag", "direct")
            })
        }

        // 4. User custom rules
        for (rule in customRules.filter { it.enabled }) {
            buildRoutingRuleJsons(rule).forEach { rules.add(it) }
        }

        // 5. Optional AdBlock
        if (settings.blockAds) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("domain", JsonArray().apply { add("geosite:category-ads-all") })
                addProperty("outboundTag", "block")
            })
        }

        // 6. Preset rules
        when (settings.routingPreset) {
            RoutingPreset.RU_BYPASS -> {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply {
                        add("geosite:private")
                        add("geosite:category-ru")
                    })
                    addProperty("outboundTag", "direct")
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply {
                        add("geoip:private")
                        add("geoip:ru")
                    })
                    addProperty("outboundTag", "direct")
                })
            }

            RoutingPreset.BLOCKED_ONLY -> {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply {
                        add("geosite:youtube")
                        add("geosite:google")
                        add("geosite:twitch")
                        add("geosite:netflix")
                        add("geosite:spotify")
                        add("geosite:discord")
                        add("geosite:twitter")
                        add("geosite:instagram")
                        add("geosite:facebook")
                        add("geosite:openai")
                        add("geosite:telegram")
                    })
                    addProperty("outboundTag", "proxy")
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply { add("geoip:telegram") })
                    addProperty("outboundTag", "proxy")
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "tcp,udp")
                    addProperty("outboundTag", "direct")
                })
            }

            RoutingPreset.GLOBAL, RoutingPreset.CUSTOM_ONLY -> Unit
        }

        routing.add("rules", rules)
        return routing
    }

    /**
     * Converts a RoutingRule to 1 or 2 Xray field rules.
     * In Xray-core, putting both "domain" and "ip" in one field rule means logical AND;
     * splitting them into two rules gives the expected OR semantics (e.g. geosite:telegram OR geoip:telegram).
     */
    private fun buildRoutingRuleJsons(rule: RoutingRule): List<JsonObject> {
        val cleanDomains = rule.domains.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanIps = rule.ips.map { it.trim() }.filter { it.isNotEmpty() }
        val cleanPorts = rule.ports.trim()
        val cleanNet = rule.network.trim()
        if (cleanDomains.isEmpty() && cleanIps.isEmpty() && cleanPorts.isEmpty() && cleanNet.isEmpty()) {
            return emptyList()
        }
        val tag = rule.outboundTag.ifBlank { "direct" }
        val out = mutableListOf<JsonObject>()
        if (cleanDomains.isNotEmpty() && cleanIps.isNotEmpty()) {
            out.add(JsonObject().apply {
                addProperty("type", "field")
                add("domain", JsonArray().apply { cleanDomains.forEach { add(it) } })
                if (cleanPorts.isNotEmpty()) addProperty("port", cleanPorts)
                if (cleanNet.isNotEmpty()) addProperty("network", cleanNet)
                addProperty("outboundTag", tag)
            })
            out.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply { cleanIps.forEach { add(it) } })
                if (cleanPorts.isNotEmpty()) addProperty("port", cleanPorts)
                if (cleanNet.isNotEmpty()) addProperty("network", cleanNet)
                addProperty("outboundTag", tag)
            })
        } else {
            out.add(JsonObject().apply {
                addProperty("type", "field")
                if (cleanDomains.isNotEmpty()) {
                    add("domain", JsonArray().apply { cleanDomains.forEach { add(it) } })
                }
                if (cleanIps.isNotEmpty()) {
                    add("ip", JsonArray().apply { cleanIps.forEach { add(it) } })
                }
                if (cleanPorts.isNotEmpty()) addProperty("port", cleanPorts)
                if (cleanNet.isNotEmpty()) addProperty("network", cleanNet)
                addProperty("outboundTag", tag)
            })
        }
        return out
    }

    private fun buildOutbound(profile: ServerProfile, settings: AppSettings): JsonObject? {
        val outbound = when (profile.protocol.lowercase()) {
            "vless" -> buildVlessOutbound(profile.rawUri, settings)
            "vmess" -> buildVmessOutbound(profile.rawUri, settings)
            "trojan" -> buildTrojanOutbound(profile.rawUri, settings)
            "shadowsocks" -> buildShadowsocksOutbound(profile.rawUri)
            "socks" -> buildSocksOutbound(profile.rawUri)
            "wireguard" -> buildWireguardOutbound(profile.rawUri)
            "hysteria2" -> buildHysteria2Outbound(profile.rawUri, settings)
            else -> null
        } ?: return null

        outbound.addProperty("tag", "proxy")
        if (settings.enableFragment && profile.protocol != "wireguard" && profile.protocol != "hysteria2") {
            val stream = outbound.getAsJsonObject("streamSettings") ?: JsonObject().also {
                outbound.add("streamSettings", it)
            }
            val sockopt = stream.getAsJsonObject("sockopt") ?: JsonObject().also {
                stream.add("sockopt", it)
            }
            sockopt.addProperty("dialerProxy", "fragment")
        }
        return outbound
    }

    /**
     * Xray-core v26 flat VLESS outbound schema (no legacy "vnext").
     */
    private fun buildVlessOutbound(raw: String, appSettings: AppSettings): JsonObject? = runCatching {
        val uri = Uri.parse(raw)
        val uuid = uri.userInfo ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val encryption = uri.getQueryParameter("encryption")?.ifBlank { "none" } ?: "none"
        val flow = uri.getQueryParameter("flow").orEmpty()
        val networkRaw = (uri.getQueryParameter("type") ?: "tcp").lowercase()

        JsonObject().apply {
            addProperty("protocol", "vless")
            add("settings", JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("id", uuid)
                addProperty("encryption", encryption)
                if (flow.isNotBlank()) addProperty("flow", flow)
                addProperty("level", 8)
                // Mux is incompatible with XTLS-Vision flow or xhttp
                if (appSettings.enableMux && flow.isBlank() && networkRaw != "xhttp" && networkRaw != "splithttp") {
                    add("multiplex", JsonObject().apply {
                        addProperty("enabled", true)
                        addProperty("concurrency", appSettings.muxConcurrency.coerceIn(1, 32))
                    })
                }
            })
            add("streamSettings", buildStreamSettingsFromQuery(uri, host, defaultSecurity = "none", globalAllowInsecure = appSettings.allowInsecureTls))
        }
    }.getOrNull()

    /**
     * Xray-core v26 flat Trojan outbound schema (no legacy "servers").
     */
    private fun buildTrojanOutbound(raw: String, appSettings: AppSettings): JsonObject? = runCatching {
        val uri = Uri.parse(raw)
        val password = uri.userInfo ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443

        JsonObject().apply {
            addProperty("protocol", "trojan")
            add("settings", JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("password", password)
                addProperty("level", 8)
            })
            add("streamSettings", buildStreamSettingsFromQuery(uri, host, defaultSecurity = "tls", globalAllowInsecure = appSettings.allowInsecureTls))
        }
    }.getOrNull()

    /**
     * Xray-core v26 flat VMess outbound schema (no legacy "vnext").
     */
    private fun buildVmessOutbound(raw: String, appSettings: AppSettings): JsonObject? = runCatching {
        val payload = raw.substringAfter("://").trim()
        val decoded = LinkParser.decodeBase64Safe(payload) ?: return null
        val j = JsonParser.parseString(decoded).asJsonObject
        val host = j.get("add")?.asString ?: return null
        val port = j.get("port")?.asString?.toIntOrNull() ?: 443
        val id = j.get("id")?.asString ?: return null
        val scy = j.get("scy")?.asString?.ifBlank { "auto" } ?: "auto"
        val netRaw = j.get("net")?.asString?.ifBlank { "tcp" } ?: "tcp"
        val net = if (netRaw.equals("splithttp", true)) "xhttp" else netRaw.lowercase()
        val type = j.get("type")?.asString.orEmpty()
        val reqHost = j.get("host")?.asString.orEmpty()
        val path = j.get("path")?.asString.orEmpty()
        val tls = j.get("tls")?.asString.orEmpty()
        val sni = j.get("sni")?.asString?.ifBlank { reqHost.ifBlank { host } } ?: host
        val fp = j.get("fp")?.asString.orEmpty()
        val alpn = j.get("alpn")?.asString.orEmpty()
        val insecure = appSettings.allowInsecureTls || j.get("allowInsecure")?.asString == "1"

        val stream = JsonObject().apply {
            addProperty("network", net)
            addProperty("security", if (tls.equals("tls", true)) "tls" else "none")
            if (tls.equals("tls", true)) {
                add("tlsSettings", JsonObject().apply {
                    addProperty("serverName", sni)
                    addProperty("allowInsecure", insecure)
                    if (fp.isNotBlank()) addProperty("fingerprint", fp)
                    if (alpn.isNotBlank()) {
                        add("alpn", JsonArray().apply { alpn.split(",").forEach { add(it.trim()) } })
                    }
                })
            }
            when (net) {
                "ws" -> add("wsSettings", JsonObject().apply {
                    addProperty("path", path.ifBlank { "/" })
                    if (reqHost.isNotBlank()) {
                        addProperty("host", reqHost)
                    }
                })
                "grpc" -> add("grpcSettings", JsonObject().apply {
                    addProperty("serviceName", path)
                    addProperty("multiMode", type == "multi")
                })
                "httpupgrade" -> add("httpupgradeSettings", JsonObject().apply {
                    addProperty("path", path.ifBlank { "/" })
                    if (reqHost.isNotBlank()) addProperty("host", reqHost)
                })
                "xhttp" -> add("xhttpSettings", JsonObject().apply {
                    addProperty("path", path.ifBlank { "/" })
                    if (reqHost.isNotBlank()) addProperty("host", reqHost)
                })
                "tcp", "raw" -> if (type == "http") {
                    add("tcpSettings", JsonObject().apply {
                        add("header", JsonObject().apply {
                            addProperty("type", "http")
                            add("request", JsonObject().apply {
                                add("path", JsonArray().apply { add(path.ifBlank { "/" }) })
                                if (reqHost.isNotBlank()) {
                                    add("headers", JsonObject().apply {
                                        add("Host", JsonArray().apply { add(reqHost) })
                                    })
                                }
                            })
                        })
                    })
                }
            }
        }

        JsonObject().apply {
            addProperty("protocol", "vmess")
            add("settings", JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("id", id)
                addProperty("security", scy)
                addProperty("level", 8)
                if (appSettings.enableMux && net != "xhttp") {
                    add("multiplex", JsonObject().apply {
                        addProperty("enabled", true)
                        addProperty("concurrency", appSettings.muxConcurrency.coerceIn(1, 32))
                    })
                }
            })
            add("streamSettings", stream)
        }
    }.getOrNull()

    /**
     * Xray-core v26 flat Shadowsocks outbound schema (no legacy "servers").
     */
    private fun buildShadowsocksOutbound(raw: String): JsonObject? = runCatching {
        val withoutScheme = raw.substringAfter("://").substringBefore("#").substringBefore("?")
        val method: String
        val password: String
        val host: String
        val port: Int
        if (withoutScheme.contains("@")) {
            val userPart = withoutScheme.substringBefore("@")
            val decodedUser = if (userPart.contains(":")) userPart else (LinkParser.decodeBase64Safe(userPart) ?: userPart)
            method = decodedUser.substringBefore(":")
            password = decodedUser.substringAfter(":")
            val hp = LinkParser.splitHostPort(withoutScheme.substringAfter("@")) ?: return null
            host = hp.first
            port = hp.second
        } else {
            val decoded = LinkParser.decodeBase64Safe(withoutScheme) ?: return null
            val userPart = decoded.substringBefore("@")
            method = userPart.substringBefore(":")
            password = userPart.substringAfter(":")
            val hp = LinkParser.splitHostPort(decoded.substringAfter("@")) ?: return null
            host = hp.first
            port = hp.second
        }
        JsonObject().apply {
            addProperty("protocol", "shadowsocks")
            add("settings", JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("method", method)
                addProperty("password", password)
                addProperty("level", 8)
            })
        }
    }.getOrNull()

    /**
     * Xray-core v26 flat SOCKS outbound schema (no legacy "servers").
     */
    private fun buildSocksOutbound(raw: String): JsonObject? = runCatching {
        val uri = Uri.parse(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 1080
        val userInfo = uri.userInfo
        JsonObject().apply {
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("address", host)
                addProperty("port", port)
                addProperty("level", 8)
                if (!userInfo.isNullOrBlank()) {
                    val parts = userInfo.split(":", limit = 2)
                    addProperty("user", parts[0])
                    addProperty("pass", parts.getOrElse(1) { "" })
                }
            })
        }
    }.getOrNull()

    private fun buildWireguardOutbound(raw: String): JsonObject? = runCatching {
        val uri = Uri.parse(raw)
        val secretKey = uri.userInfo ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 51820
        val publicKey = uri.getQueryParameter("publickey") ?: uri.getQueryParameter("peerPublicKey") ?: return null
        val addressParam = uri.getQueryParameter("address") ?: "172.16.0.2/32"
        val mtu = uri.getQueryParameter("mtu")?.toIntOrNull() ?: 1420
        val reservedStr = uri.getQueryParameter("reserved").orEmpty()

        JsonObject().apply {
            addProperty("protocol", "wireguard")
            add("settings", JsonObject().apply {
                addProperty("secretKey", secretKey)
                add("address", JsonArray().apply {
                    addressParam.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
                })
                addProperty("mtu", mtu)
                if (reservedStr.isNotBlank()) {
                    add("reserved", JsonArray().apply {
                        reservedStr.split(",").mapNotNull { it.trim().toIntOrNull() }.forEach { add(it) }
                    })
                }
                add("peers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("publicKey", publicKey)
                        addProperty("endpoint", "$host:$port")
                    })
                })
            })
        }
    }.getOrNull()

    private fun buildHysteria2Outbound(raw: String, appSettings: AppSettings): JsonObject? = runCatching {
        val uri = Uri.parse(raw)
        val auth = uri.userInfo.orEmpty()
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val sni = uri.getQueryParameter("sni")?.ifBlank { host } ?: host
        val insecure = appSettings.allowInsecureTls ||
            uri.getQueryParameter("insecure") == "1" ||
            uri.getQueryParameter("allowInsecure") == "1"
        val obfs = uri.getQueryParameter("obfs").orEmpty()
        val obfsPassword = uri.getQueryParameter("obfs-password").orEmpty()

        JsonObject().apply {
            addProperty("protocol", "hysteria")
            add("settings", JsonObject().apply {
                addProperty("version", 2)
                addProperty("address", host)
                addProperty("port", port)
            })
            add("streamSettings", JsonObject().apply {
                addProperty("network", "hysteria")
                addProperty("security", "tls")
                add("hysteriaSettings", JsonObject().apply {
                    addProperty("version", 2)
                    addProperty("auth", auth)
                    if (obfs.equals("salamander", true) && obfsPassword.isNotBlank()) {
                        add("udpmasks", JsonArray().apply {
                            add(JsonObject().apply {
                                addProperty("type", "salamander")
                                add("settings", JsonObject().apply {
                                    addProperty("password", obfsPassword)
                                })
                            })
                        })
                    }
                })
                add("tlsSettings", JsonObject().apply {
                    addProperty("serverName", sni)
                    addProperty("allowInsecure", insecure)
                })
            })
        }
    }.getOrNull()

    private fun buildStreamSettingsFromQuery(
        uri: Uri,
        defaultHost: String,
        defaultSecurity: String = "none",
        globalAllowInsecure: Boolean = false
    ): JsonObject {
        val networkRaw = (uri.getQueryParameter("type")?.ifBlank { "tcp" } ?: "tcp").lowercase()
        val network = when (networkRaw) {
            "splithttp" -> "xhttp"
            "raw" -> "tcp"
            else -> networkRaw
        }
        val security = (uri.getQueryParameter("security")?.ifBlank { defaultSecurity } ?: defaultSecurity).lowercase()
        // For Reality, an explicit empty sni= parameter can be intentional (IP-SNI);
        // for standard TLS, always fall back to defaultHost if blank.
        val rawSniParam = uri.getQueryParameter("sni")
        val rawPeerParam = uri.getQueryParameter("peer")
        val sni = when {
            security == "reality" -> rawSniParam ?: rawPeerParam ?: defaultHost
            else -> rawSniParam?.ifBlank { null } ?: rawPeerParam?.ifBlank { null } ?: defaultHost
        }
        val fp = uri.getQueryParameter("fp").orEmpty()
        val alpn = uri.getQueryParameter("alpn").orEmpty()
        val allowInsecure = globalAllowInsecure ||
            uri.getQueryParameter("allowInsecure") == "1" ||
            uri.getQueryParameter("allowInsecure").equals("true", true) ||
            uri.getQueryParameter("insecure") == "1"

        return JsonObject().apply {
            addProperty("network", network)
            addProperty("security", security)

            when (security) {
                "tls" -> add("tlsSettings", JsonObject().apply {
                    addProperty("serverName", sni)
                    addProperty("allowInsecure", allowInsecure)
                    if (fp.isNotBlank()) addProperty("fingerprint", fp)
                    if (alpn.isNotBlank()) {
                        add("alpn", JsonArray().apply { alpn.split(",").filter { it.isNotBlank() }.forEach { add(it.trim()) } })
                    }
                })
                "reality" -> add("realitySettings", JsonObject().apply {
                    addProperty("serverName", sni)
                    addProperty("fingerprint", fp.ifBlank { "chrome" })
                    uri.getQueryParameter("pbk")?.let { addProperty("publicKey", it) }
                    addProperty("shortId", uri.getQueryParameter("sid").orEmpty())
                    addProperty("spiderX", uri.getQueryParameter("spx").orEmpty())
                    uri.getQueryParameter("pqv")?.takeIf { it.isNotBlank() }?.let {
                        addProperty("mldsa65Verify", it)
                    }
                })
            }

            val hostParam = uri.getQueryParameter("host").orEmpty()
            val pathParam = uri.getQueryParameter("path").orEmpty()
            when (network) {
                "ws" -> add("wsSettings", JsonObject().apply {
                    addProperty("path", pathParam.ifBlank { "/" })
                    if (hostParam.isNotBlank()) {
                        addProperty("host", hostParam)
                        add("headers", JsonObject().apply { addProperty("Host", hostParam) })
                    }
                })
                "grpc" -> add("grpcSettings", JsonObject().apply {
                    addProperty("serviceName", uri.getQueryParameter("serviceName")?.ifBlank { null } ?: pathParam)
                    addProperty("multiMode", uri.getQueryParameter("mode") == "multi")
                    val auth = uri.getQueryParameter("authority").orEmpty()
                    if (auth.isNotBlank()) addProperty("authority", auth)
                })
                "httpupgrade" -> add("httpupgradeSettings", JsonObject().apply {
                    addProperty("path", pathParam.ifBlank { "/" })
                    if (hostParam.isNotBlank()) addProperty("host", hostParam)
                })
                "xhttp" -> add("xhttpSettings", JsonObject().apply {
                    addProperty("path", pathParam.ifBlank { "/" })
                    if (hostParam.isNotBlank()) addProperty("host", hostParam)
                    uri.getQueryParameter("mode")?.takeIf { it.isNotBlank() }?.let { addProperty("mode", it) }
                    uri.getQueryParameter("extra")?.takeIf { it.isNotBlank() }?.let { extraStr ->
                        runCatching { add("extra", JsonParser.parseString(extraStr)) }
                    }
                })
                "kcp" -> add("kcpSettings", JsonObject().apply {
                    val seed = uri.getQueryParameter("seed").orEmpty()
                    if (seed.isNotBlank()) addProperty("seed", seed)
                    val headerType = uri.getQueryParameter("headerType").orEmpty()
                    if (headerType.isNotBlank()) {
                        add("header", JsonObject().apply { addProperty("type", headerType) })
                    }
                })
                "tcp" -> {
                    val headerType = uri.getQueryParameter("headerType").orEmpty()
                    if (headerType == "http") {
                        add("tcpSettings", JsonObject().apply {
                            add("header", JsonObject().apply {
                                addProperty("type", "http")
                                add("request", JsonObject().apply {
                                    add("path", JsonArray().apply { add(pathParam.ifBlank { "/" }) })
                                    if (hostParam.isNotBlank()) {
                                        add("headers", JsonObject().apply {
                                            add("Host", JsonArray().apply { add(hostParam) })
                                        })
                                    }
                                })
                            })
                        })
                    }
                }
            }
        }
    }

    private fun isIpAddress(host: String): Boolean {
        if (host.contains(":")) return true
        val parts = host.split(".")
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }
}
