package com.xraytv.android.core

import android.net.Uri
import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xraytv.android.model.ServerProfile
import java.net.URLDecoder

object LinkParser {

    fun parseBulk(text: String, subId: String? = null): List<ServerProfile> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        // 1. Check if it's a raw Xray JSON object or array
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val jsonProfiles = parseJsonConfigs(trimmed, subId)
            if (jsonProfiles.isNotEmpty()) return jsonProfiles
        }

        // 2. Try base64 decoding if there are no obvious URI schemes
        val decoded = if (!containsScheme(trimmed)) {
            decodeBase64Safe(trimmed) ?: trimmed
        } else {
            trimmed
        }

        // 3. Maybe base64 decoded into JSON?
        val decodedTrimmed = decoded.trim()
        if (decodedTrimmed.startsWith("{") || decodedTrimmed.startsWith("[")) {
            val jsonProfiles = parseJsonConfigs(decodedTrimmed, subId)
            if (jsonProfiles.isNotEmpty()) return jsonProfiles
        }

        // 4. Parse line by line
        return decodedTrimmed.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { parseSingleUri(it, subId) }
    }

    private fun containsScheme(s: String): Boolean {
        val lower = s.lowercase()
        return lower.contains("vless://") ||
            lower.contains("vmess://") ||
            lower.contains("trojan://") ||
            lower.contains("ss://") ||
            lower.contains("socks://") ||
            lower.contains("wireguard://") ||
            lower.contains("hysteria2://") ||
            lower.contains("hy2://")
    }

    private fun parseJsonConfigs(jsonText: String, subId: String?): List<ServerProfile> {
        return runCatching {
            val elem = JsonParser.parseString(jsonText)
            when {
                elem.isJsonObject -> {
                    val obj = elem.asJsonObject
                    if (obj.has("outbounds")) {
                        val remarks = obj.get("remarks")?.asString?.takeIf { it.isNotBlank() } ?: "Custom Xray JSON"
                        val firstOut = obj.getAsJsonArray("outbounds")?.firstOrNull()?.asJsonObject
                        val proto = firstOut?.get("protocol")?.asString ?: "custom"
                        val addr = extractAddressFromOutbound(firstOut)
                        listOf(
                            ServerProfile(
                                name = remarks,
                                subId = subId,
                                protocol = "custom",
                                address = addr.ifBlank { proto },
                                port = 0,
                                rawJson = jsonText,
                                transport = proto,
                                security = "json"
                            )
                        )
                    } else emptyList()
                }
                elem.isJsonArray -> {
                    elem.asJsonArray.mapIndexedNotNull { idx, item ->
                        if (item.isJsonObject && item.asJsonObject.has("outbounds")) {
                            val obj = item.asJsonObject
                            val remarks = obj.get("remarks")?.asString?.takeIf { it.isNotBlank() }
                                ?: "Xray JSON #${idx + 1}"
                            val firstOut = obj.getAsJsonArray("outbounds")?.firstOrNull()?.asJsonObject
                            val addr = extractAddressFromOutbound(firstOut)
                            ServerProfile(
                                name = remarks,
                                subId = subId,
                                protocol = "custom",
                                address = addr,
                                port = 0,
                                rawJson = obj.toString(),
                                transport = firstOut?.get("protocol")?.asString ?: "json",
                                security = "json"
                            )
                        } else null
                    }
                }
                else -> emptyList()
            }
        }.getOrElse { emptyList() }
    }

    private fun extractAddressFromOutbound(out: JsonObject?): String {
        if (out == null) return ""
        val settings = out.getAsJsonObject("settings") ?: return ""
        settings.getAsJsonArray("vnext")?.firstOrNull()?.asJsonObject?.get("address")?.asString?.let { return it }
        settings.getAsJsonArray("servers")?.firstOrNull()?.asJsonObject?.get("address")?.asString?.let { return it }
        settings.get("address")?.asString?.let { return it }
        return ""
    }

    fun parseSingleUri(uriStr: String, subId: String? = null): ServerProfile? {
        val clean = uriStr.trim()
        return when {
            clean.startsWith("vless://", true) -> parseVless(clean, subId)
            clean.startsWith("vmess://", true) -> parseVmess(clean, subId)
            clean.startsWith("trojan://", true) -> parseTrojan(clean, subId)
            clean.startsWith("ss://", true) -> parseShadowsocks(clean, subId)
            clean.startsWith("socks://", true) -> parseSocks(clean, subId)
            clean.startsWith("wireguard://", true) -> parseWireguard(clean, subId)
            clean.startsWith("hysteria2://", true) || clean.startsWith("hy2://", true) -> parseHysteria2(clean, subId)
            else -> null
        }
    }

    private fun parseVless(raw: String, subId: String?): ServerProfile? = runCatching {
        val uri = Uri.parse(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val name = decodeFragment(uri.encodedFragment).ifBlank { "$host:$port" }
        val transport = uri.getQueryParameter("type") ?: "tcp"
        val security = uri.getQueryParameter("security") ?: "none"
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "vless",
            address = host,
            port = port,
            rawUri = raw,
            transport = transport,
            security = security
        )
    }.getOrNull()

    private fun parseTrojan(raw: String, subId: String?): ServerProfile? = runCatching {
        val uri = Uri.parse(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val name = decodeFragment(uri.encodedFragment).ifBlank { "$host:$port" }
        val transport = uri.getQueryParameter("type") ?: "tcp"
        val security = uri.getQueryParameter("security") ?: "tls"
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "trojan",
            address = host,
            port = port,
            rawUri = raw,
            transport = transport,
            security = security
        )
    }.getOrNull()

    private fun parseVmess(raw: String, subId: String?): ServerProfile? = runCatching {
        val payload = raw.substringAfter("://").trim()
        val decoded = decodeBase64Safe(payload) ?: return null
        val obj = JsonParser.parseString(decoded).asJsonObject
        val host = obj.get("add")?.asString ?: return null
        val port = obj.get("port")?.asString?.toIntOrNull() ?: 443
        val name = obj.get("ps")?.asString?.takeIf { it.isNotBlank() } ?: "$host:$port"
        val net = obj.get("net")?.asString ?: "tcp"
        val tls = obj.get("tls")?.asString ?: "none"
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "vmess",
            address = host,
            port = port,
            rawUri = raw,
            transport = net,
            security = if (tls.isBlank()) "none" else tls
        )
    }.getOrNull()

    private fun parseShadowsocks(raw: String, subId: String?): ServerProfile? = runCatching {
        val withoutScheme = raw.substringAfter("://")
        val fragment = if (withoutScheme.contains("#")) withoutScheme.substringAfter("#") else ""
        val mainPart = withoutScheme.substringBefore("#").substringBefore("?")
        val hostPort: String
        if (mainPart.contains("@")) {
            hostPort = mainPart.substringAfter("@")
        } else {
            val dec = decodeBase64Safe(mainPart) ?: return null
            hostPort = dec.substringAfter("@")
        }
        val (host, port) = splitHostPort(hostPort) ?: return null
        val name = decodeFragment(fragment).ifBlank { "$host:$port" }
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "shadowsocks",
            address = host,
            port = port,
            rawUri = raw,
            transport = "tcp",
            security = "none"
        )
    }.getOrNull()

    private fun parseSocks(raw: String, subId: String?): ServerProfile? = runCatching {
        val uri = Uri.parse(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 1080
        val name = decodeFragment(uri.encodedFragment).ifBlank { "$host:$port" }
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "socks",
            address = host,
            port = port,
            rawUri = raw,
            transport = "tcp",
            security = "none"
        )
    }.getOrNull()

    private fun parseWireguard(raw: String, subId: String?): ServerProfile? = runCatching {
        val uri = Uri.parse(raw)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 51820
        val name = decodeFragment(uri.encodedFragment).ifBlank { "$host:$port" }
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "wireguard",
            address = host,
            port = port,
            rawUri = raw,
            transport = "udp",
            security = "wg"
        )
    }.getOrNull()

    private fun parseHysteria2(raw: String, subId: String?): ServerProfile? = runCatching {
        val normalized = if (raw.startsWith("hy2://", true)) "hysteria2://" + raw.substring(6) else raw
        val uri = Uri.parse(normalized)
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val name = decodeFragment(uri.encodedFragment).ifBlank { "$host:$port" }
        ServerProfile(
            name = name,
            subId = subId,
            protocol = "hysteria2",
            address = host,
            port = port,
            rawUri = normalized,
            transport = "hysteria",
            security = "tls"
        )
    }.getOrNull()

    fun splitHostPort(hp: String): Pair<String, Int>? {
        val clean = hp.trim().trimEnd('/')
        return if (clean.startsWith("[")) {
            val endBracket = clean.indexOf(']')
            if (endBracket < 0) return null
            val host = clean.substring(1, endBracket)
            val port = clean.substring(endBracket + 1).removePrefix(":").toIntOrNull() ?: return null
            host to port
        } else {
            val lastColon = clean.lastIndexOf(':')
            if (lastColon < 0) return null
            val host = clean.substring(0, lastColon)
            val port = clean.substring(lastColon + 1).toIntOrNull() ?: return null
            host to port
        }
    }

    fun decodeFragment(encoded: String?): String {
        if (encoded.isNullOrBlank()) return ""
        return runCatching { URLDecoder.decode(encoded, "UTF-8").trim() }.getOrDefault(encoded.trim())
    }

    fun decodeBase64Safe(input: String): String? {
        val cleaned = input.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        return runCatching {
            val bytes = try {
                Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP)
            } catch (_: Exception) {
                Base64.decode(padded, Base64.DEFAULT)
            }
            val text = String(bytes, Charsets.UTF_8)
            // Verify it looks like readable UTF-8 text
            if (text.any { it == '\uFFFD' }) null else text
        }.getOrNull()
    }
}
