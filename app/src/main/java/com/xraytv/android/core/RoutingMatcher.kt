package com.xraytv.android.core

import com.xraytv.android.model.AppSettings
import com.xraytv.android.model.RoutingPreset
import com.xraytv.android.model.RoutingRule
import java.net.InetAddress

data class RoutingTestResult(
    val input: String,
    val outboundTag: String,
    val matchedBy: String
)

/**
 * Evaluates a domain or IP against XrayTV's active routing rules & preset in exact priority order.
 */
object RoutingMatcher {

    /**
     * Splits newline/comma-separated routing patterns without breaking regexp quantifiers like {2,4}.
     */
    fun splitPatternList(raw: String): List<String> {
        val result = mutableListOf<String>()
        for (line in raw.lines()) {
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty()) continue
            if (trimmedLine.startsWith("regexp:", ignoreCase = true)) {
                result.add(trimmedLine)
                continue
            }
            val cur = StringBuilder()
            var braceDepth = 0
            for (ch in trimmedLine) {
                when (ch) {
                    '{' -> {
                        braceDepth++
                        cur.append(ch)
                    }
                    '}' -> {
                        if (braceDepth > 0) braceDepth--
                        cur.append(ch)
                    }
                    ',' -> if (braceDepth == 0) {
                        val token = cur.toString().trim()
                        if (token.isNotEmpty()) result.add(token)
                        cur.setLength(0)
                    } else {
                        cur.append(ch)
                    }
                    else -> cur.append(ch)
                }
            }
            val last = cur.toString().trim()
            if (last.isNotEmpty()) result.add(last)
        }
        return result
    }

    fun testTarget(rawInput: String, settings: AppSettings, rules: List<RoutingRule>): RoutingTestResult {
        val stripped = rawInput.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("/")
        val target = (if (stripped.count { it == ':' } == 1) stripped.substringBefore(":") else stripped)
            .trim('[', ']')
            .lowercase()

        if (target.isEmpty()) {
            return RoutingTestResult("", "proxy", "Пустой запрос")
        }

        val isIp = isIpv4(target)

        // 1. LAN private IP check
        if (settings.bypassLan && isIp && isPrivateIpv4(target)) {
            return RoutingTestResult(target, "direct", "Обход LAN (geoip:private)")
        }
        if (settings.bypassLan && (target == "localhost" || target.endsWith(".local") || target.endsWith(".lan"))) {
            return RoutingTestResult(target, "direct", "Обход LAN (geosite:private)")
        }

        // 2. Custom user rules in strict top-down priority
        for (rule in rules.filter { it.enabled }) {
            if (!isIp) {
                for (expr in rule.domains) {
                    if (matchesDomainExpr(target, expr)) {
                        return RoutingTestResult(target, rule.outboundTag, "Правило «${rule.name}» ($expr)")
                    }
                }
            } else {
                for (expr in rule.ips) {
                    if (matchesIpExpr(target, expr)) {
                        return RoutingTestResult(target, rule.outboundTag, "Правило «${rule.name}» ($expr)")
                    }
                }
            }
        }

        // 3. AdBlock check
        if (settings.blockAds && !isIp) {
            val adHints = listOf("doubleclick.net", "googlesyndication.com", "adservice.google", "mc.yandex.ru", "an.yandex.ru")
            if (adHints.any { target == it || target.endsWith(".$it") }) {
                return RoutingTestResult(target, "block", "Антиреклама (geosite:category-ads-all)")
            }
        }

        // 4. Active preset
        return when (settings.routingPreset) {
            RoutingPreset.RU_BYPASS -> {
                if (!isIp && (target.endsWith(".ru") || target.endsWith(".su") || target.endsWith(".xn--p1ai") ||
                        listOf("vk.com", "vkvideo.ru", "yandex.com", "ozon.ru", "wildberries.ru", "kinopoisk.ru").any { target == it || target.endsWith(".$it") })) {
                    RoutingTestResult(target, "direct", "Пресет «RU + LAN напрямую» (geosite:category-ru)")
                } else {
                    RoutingTestResult(target, "proxy", "Пресет «RU + LAN напрямую» (по умолчанию -> VPN; для IP также проверяется geoip:ru в Xray)")
                }
            }
            RoutingPreset.BLOCKED_ONLY -> {
                val proxied = listOf(
                    "youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "google.com",
                    "twitch.tv", "ttvnw.net", "netflix.com", "spotify.com", "discord.com",
                    "discord.gg", "x.com", "twitter.com", "instagram.com", "facebook.com",
                    "openai.com", "chatgpt.com", "telegram.org", "t.me"
                )
                if (!isIp && proxied.any { target == it || target.endsWith(".$it") }) {
                    RoutingTestResult(target, "proxy", "Пресет «Только заблокированные» (geosite)")
                } else {
                    RoutingTestResult(target, "direct", "Пресет «Только заблокированные» (остальное напрямую)")
                }
            }
            RoutingPreset.GLOBAL ->
                RoutingTestResult(target, "proxy", "Пресет «Весь трафик через VPN»")
            RoutingPreset.CUSTOM_ONLY ->
                RoutingTestResult(target, "proxy", "Нет совпадения в своих правилах -> по умолчанию proxy")
        }
    }

    private fun matchesDomainExpr(domain: String, rawExpr: String): Boolean {
        val expr = rawExpr.trim()
        if (expr.isEmpty()) return false
        return when {
            expr.startsWith("full:", true) -> domain == expr.substring(5).lowercase()
            expr.startsWith("domain:", true) -> {
                val d = expr.substring(7).lowercase()
                domain == d || domain.endsWith(".$d")
            }
            expr.startsWith("keyword:", true) -> domain.contains(expr.substring(8).lowercase())
            expr.startsWith("regexp:", true) -> runCatching {
                Regex(expr.substring(7), RegexOption.IGNORE_CASE).containsMatchIn(domain)
            }.getOrDefault(false)
            expr.startsWith("geosite:", true) -> {
                val tag = expr.substring(8).lowercase()
                when (tag) {
                    "youtube" -> domain.endsWith("youtube.com") || domain.endsWith("youtu.be") || domain.endsWith("googlevideo.com") || domain.endsWith("ytimg.com")
                    "twitch" -> domain.endsWith("twitch.tv") || domain.endsWith("ttvnw.net") || domain.endsWith("jtvnw.net")
                    "discord" -> domain.endsWith("discord.com") || domain.endsWith("discord.gg") || domain.endsWith("discordapp.net")
                    "telegram" -> domain.endsWith("telegram.org") || domain.endsWith("t.me") || domain.endsWith("tdesktop.com")
                    "google" -> domain.endsWith("google.com") || domain.endsWith("googleapis.com") || domain.endsWith("gstatic.com")
                    "category-ru" -> domain.endsWith(".ru") || domain.endsWith(".su") || domain.endsWith(".xn--p1ai") ||
                        listOf(
                            "vk.com", "yandex.com", "yandex.net", "yastatic.net", "userapi.com",
                            "vkuservideo.net", "ozon.com", "okko.tv", "avito.st", "sberbank.com", "2gis.com"
                        ).any { domain == it || domain.endsWith(".$it") }
                    "openai" -> domain.endsWith("openai.com") || domain.endsWith("chatgpt.com")
                    "netflix" -> domain.endsWith("netflix.com") || domain.endsWith("nflxvideo.net")
                    "spotify" -> domain.endsWith("spotify.com") || domain.endsWith("scdn.co")
                    "private" -> domain == "localhost" || domain.endsWith(".local")
                    else -> false
                }
            }
            else -> domain.contains(expr.lowercase())
        }
    }

    private fun matchesIpExpr(ip: String, rawExpr: String): Boolean {
        val expr = rawExpr.trim().lowercase()
        if (expr.isEmpty()) return false
        if (expr == "geoip:private") return isPrivateIpv4(ip)
        if (expr.startsWith("geoip:")) return false // resolved by binary geoip.dat inside Xray
        if (expr == ip) return true
        if (expr.contains("/")) return ipv4InCidr(ip, expr)
        return false
    }

    private fun isIpv4(s: String): Boolean {
        val parts = s.split(".")
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    private fun isPrivateIpv4(ip: String): Boolean {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 ||
            p[0] == 127 ||
            (p[0] == 192 && p[1] == 168) ||
            (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 169 && p[1] == 254)
    }

    private fun ipv4InCidr(ip: String, cidr: String): Boolean = runCatching {
        val parts = cidr.split("/", limit = 2)
        val prefix = parts[1].toInt()
        if (prefix !in 0..32) return false
        val ipInt = ipv4ToInt(ip)
        val netInt = ipv4ToInt(parts[0])
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        (ipInt and mask) == (netInt and mask)
    }.getOrDefault(false)

    private fun ipv4ToInt(ip: String): Int {
        val b = InetAddress.getByName(ip).address
        return ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)
    }
}
