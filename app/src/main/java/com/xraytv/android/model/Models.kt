package com.xraytv.android.model

import java.util.UUID

enum class RoutingPreset(val titleRu: String, val descRu: String) {
    GLOBAL(
        "По умолчанию: VPN",
        "Весь трафик идёт через VPN, кроме ваших правил Direct / Block"
    ),
    DIRECT_DEFAULT(
        "По умолчанию: Напрямую",
        "Весь трафик идёт напрямую, через VPN только ваши правила Proxy"
    ),
    // Legacy values kept strictly for safe Gson deserialization of older settings.json
    RU_BYPASS("По умолчанию: VPN", ""),
    BLOCKED_ONLY("По умолчанию: Напрямую", ""),
    CUSTOM_ONLY("По умолчанию: VPN", "");

    fun normalized(): RoutingPreset = when (this) {
        DIRECT_DEFAULT, BLOCKED_ONLY -> DIRECT_DEFAULT
        GLOBAL, RU_BYPASS, CUSTOM_ONLY -> GLOBAL
    }
}

enum class PerAppMode(val titleRu: String) {
    ALL("Все приложения через VPN"),
    BYPASS("Исключить выбранные (напрямую)"),
    PROXY_ONLY("Только выбранные через VPN")
}

enum class PingMode(val shortLabel: String, val titleRu: String) {
    PROXY_GET("Proxy GET", "Via Proxy (GET)"),
    PROXY_HEAD("Proxy HEAD", "Via Proxy (HEAD)"),
    TCP("TCP", "TCP (прямой)")
}

data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Server",
    val subId: String? = null,
    val protocol: String = "vless", // vless, vmess, trojan, shadowsocks, socks, wireguard, hysteria2, custom
    val address: String = "",
    val port: Int = 443,
    val rawUri: String = "",
    val rawJson: String? = null,
    val pingMs: Long = -2L, // -2 = untested, -1 = timeout/fail, >=0 = ms
    val transport: String = "tcp",
    val security: String = "none",
    val pinned: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
) {
    val badge: String
        get() = when {
            protocol == "custom" -> "JSON"
            security.equals("reality", true) -> "${protocol.uppercase()} REALITY"
            transport.equals("xhttp", true) || transport.equals("splithttp", true) -> "${protocol.uppercase()} XHTTP"
            transport.equals("grpc", true) -> "${protocol.uppercase()} gRPC"
            transport.equals("ws", true) -> "${protocol.uppercase()} WS"
            else -> protocol.uppercase()
        }
}

data class Subscription(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Подписка",
    val url: String = "",
    val lastUpdated: Long = 0L,
    val uploadBytes: Long = -1L,
    val downloadBytes: Long = -1L,
    val totalBytes: Long = -1L,
    val expireTimestamp: Long = -1L, // unix seconds
    val updateIntervalHours: Int = 24,
    val autoUpdate: Boolean = true,
    val webPageUrl: String = ""
)

data class RoutingRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Новое правило",
    val enabled: Boolean = true,
    val outboundTag: String = "direct", // "proxy", "direct", "block"
    val domains: List<String> = emptyList(), // domain:, full:, keyword:, regexp:, geosite:
    val ips: List<String> = emptyList(), // geoip:, CIDR, IP
    val ports: String = "", // e.g. "80,443" or "1000-2000"
    val network: String = "" // "", "tcp", "udp", "tcp,udp"
)

data class AppSettings(
    val selectedServerId: String? = null,
    val activeSubFilterId: String? = null, // null = All
    val hideDeadServers: Boolean = false,
    val routingPreset: RoutingPreset = RoutingPreset.GLOBAL,
    val domainStrategy: String = "IPIfNonMatch", // AsIs, IPIfNonMatch, IPOnDemand
    val blockAds: Boolean = false, // legacy field kept for JSON compatibility
    val perAppMode: PerAppMode = PerAppMode.ALL,
    val perAppPackages: Set<String> = emptySet(),
    val bypassLan: Boolean = true,
    val remoteDns: String = "1.1.1.1",
    val domesticDns: String = "77.88.8.8",
    val enableSniffing: Boolean = true,
    val enableFakeDns: Boolean = false,
    val enableMux: Boolean = false,
    val muxConcurrency: Int = 8,
    val allowInsecureTls: Boolean = false,
    val killSwitch: Boolean = false,
    val enableFragment: Boolean = false,
    val fragmentPackets: String = "tlshello",
    val fragmentLength: String = "10-20",
    val fragmentInterval: String = "10-20",
    val autoConnectOnBoot: Boolean = false,
    val wakeRecovery: Boolean = true,
    val autoUpdateSubsOnStart: Boolean = true,
    // null = migrate from autoUpdateSubsOnStart; 0 = off; -1 = server header interval; >0 = hours
    val subUpdateIntervalHours: Int? = null,
    val allowLanSocks: Boolean = false,
    val socksPort: Int = 10808,
    val webUiPort: Int = 8899,
    val mtu: Int = 1500,
    val enableIpv6: Boolean = false,
    val logLevel: String = "warning",
    val pingMode: PingMode = PingMode.PROXY_GET,
    val pingTestUrl: String = "https://www.gstatic.com/generate_204",
    val sendHwid: Boolean = true,
    val customHwid: String = "",
    val geoipUrl: String = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
    val geositeUrl: String = "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat"
) {
    fun effectiveRoutingMode(): RoutingPreset =
        (routingPreset ?: RoutingPreset.GLOBAL).normalized()

    fun effectiveSubUpdateIntervalHours(): Int =
        subUpdateIntervalHours ?: if (autoUpdateSubsOnStart) 24 else 0
}

data class VpnStatusSnapshot(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val serverId: String? = null,
    val serverName: String = "",
    val rxSpeedBps: Long = 0L,
    val txSpeedBps: Long = 0L,
    val totalRxBytes: Long = 0L,
    val totalTxBytes: Long = 0L,
    val connectedSince: Long = 0L,
    val lastError: String? = null
)

data class ExitIpInfo(
    val ip: String = "",
    val country: String = "",
    val city: String = "",
    val isp: String = "",
    val delayMs: Long = -1L
)
