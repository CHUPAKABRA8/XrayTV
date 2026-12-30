package com.xraytv.android.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.xraytv.android.model.AppSettings
import com.xraytv.android.model.RoutingRule
import com.xraytv.android.model.ServerProfile
import com.xraytv.android.model.Subscription
import com.xraytv.android.model.VpnStatusSnapshot
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Atomic file-based JSON store safe across the UI process and the :vpn process.
 */
object AppStore {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()

    private fun storeDir(context: Context): File =
        File(context.filesDir, "store").apply { if (!exists()) mkdirs() }

    private fun writeAtomic(file: File, content: String) {
        synchronized(lock) {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun readTextOrNull(file: File): String? {
        synchronized(lock) {
            if (!file.exists()) return null
            return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        }
    }

    // ---- Settings ----
    fun loadSettings(context: Context): AppSettings {
        val raw = readTextOrNull(File(storeDir(context), "settings.json")) ?: return AppSettings()
        return runCatching { gson.fromJson(raw, AppSettings::class.java) ?: AppSettings() }
            .getOrElse { AppSettings() }
    }

    fun saveSettings(context: Context, settings: AppSettings) {
        writeAtomic(File(storeDir(context), "settings.json"), gson.toJson(settings))
    }

    fun updateSettings(context: Context, transform: (AppSettings) -> AppSettings): AppSettings {
        val updated = transform(loadSettings(context))
        saveSettings(context, updated)
        return updated
    }

    // ---- Servers ----
    fun loadServers(context: Context): List<ServerProfile> {
        val raw = readTextOrNull(File(storeDir(context), "servers.json")) ?: return emptyList()
        val type = object : TypeToken<List<ServerProfile>>() {}.type
        return runCatching { gson.fromJson<List<ServerProfile>>(raw, type) ?: emptyList() }
            .getOrElse { emptyList() }
    }

    fun saveServers(context: Context, servers: List<ServerProfile>) {
        writeAtomic(File(storeDir(context), "servers.json"), gson.toJson(servers))
    }

    // ---- Subscriptions ----
    fun loadSubscriptions(context: Context): List<Subscription> {
        val raw = readTextOrNull(File(storeDir(context), "subscriptions.json")) ?: return emptyList()
        val type = object : TypeToken<List<Subscription>>() {}.type
        return runCatching { gson.fromJson<List<Subscription>>(raw, type) ?: emptyList() }
            .getOrElse { emptyList() }
    }

    fun saveSubscriptions(context: Context, subs: List<Subscription>) {
        writeAtomic(File(storeDir(context), "subscriptions.json"), gson.toJson(subs))
    }

    // ---- Custom Routing Rules ----
    fun loadRoutingRules(context: Context): List<RoutingRule> {
        val file = File(storeDir(context), "routing_rules.json")
        val raw = readTextOrNull(file)
        if (raw == null) {
            val defaults = defaultSampleRules()
            saveRoutingRules(context, defaults)
            return defaults
        }
        val type = object : TypeToken<List<RoutingRule>>() {}.type
        return runCatching { gson.fromJson<List<RoutingRule>>(raw, type) ?: emptyList() }
            .getOrElse { emptyList() }
    }

    fun saveRoutingRules(context: Context, rules: List<RoutingRule>) {
        writeAtomic(File(storeDir(context), "routing_rules.json"), gson.toJson(rules))
    }

    private fun defaultSampleRules(): List<RoutingRule> = listOf(
        RoutingRule(
            id = "sample-youtube-proxy",
            name = "YouTube / GoogleVideo -> VPN",
            enabled = true,
            outboundTag = "proxy",
            domains = listOf("geosite:youtube", "domain:googlevideo.com", "domain:ytimg.com")
        ),
        RoutingRule(
            id = "sample-ru-direct",
            name = "Локальные RU-кинотеатры -> Напрямую",
            enabled = true,
            outboundTag = "direct",
            domains = listOf("domain:kinopoisk.ru", "domain:ivi.ru", "domain:okko.tv", "domain:wink.ru", "regexp:^.*\\.ru$")
        )
    )

    // ---- Runtime VPN Status ----
    fun loadVpnStatus(context: Context): VpnStatusSnapshot {
        val raw = readTextOrNull(File(storeDir(context), "vpn_status.json")) ?: return VpnStatusSnapshot()
        return runCatching { gson.fromJson(raw, VpnStatusSnapshot::class.java) ?: VpnStatusSnapshot() }
            .getOrElse { VpnStatusSnapshot() }
    }

    fun getVpnStatusAgeMs(context: Context): Long {
        val f = File(storeDir(context), "vpn_status.json")
        if (!f.exists()) return Long.MAX_VALUE
        return (System.currentTimeMillis() - f.lastModified()).coerceAtLeast(0L)
    }

    fun saveVpnStatus(context: Context, status: VpnStatusSnapshot) {
        writeAtomic(File(storeDir(context), "vpn_status.json"), gson.toJson(status))
    }

    // ---- Lightweight ring log ----
    fun appendLog(context: Context, tag: String, message: String) {
        synchronized(lock) {
            val file = File(storeDir(context), "xraytv.log")
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            val line = "[$ts][$tag] $message\n"
            runCatching {
                if (file.exists() && file.length() > 120_000) {
                    val tail = file.readLines().takeLast(200).joinToString("\n") + "\n"
                    file.writeText(tail + line)
                } else {
                    file.appendText(line)
                }
            }
        }
    }

    fun readLogs(context: Context, maxLines: Int = 150): String {
        val file = File(storeDir(context), "xraytv.log")
        if (!file.exists()) return "Логов пока нет."
        return runCatching {
            file.readLines().takeLast(maxLines).joinToString("\n")
        }.getOrDefault("Ошибка чтения логов.")
    }

    /**
     * Reads live own-UID Android logcat lines from Xray-core (GoLog) + XrayVpnService
     * so users can inspect actual [tun -> proxy] / [tun -> direct] / [tun -> block] routing decisions.
     * filter: "all" | "routes" | "errors"
     */
    fun readLiveLogs(context: Context, filter: String = "all", maxLines: Int = 160): String {
        val appLines = runCatching {
            val f = File(storeDir(context), "xraytv.log")
            if (f.exists()) f.readLines().takeLast(80) else emptyList()
        }.getOrDefault(emptyList())

        val xrayLines = runCatching {
            val proc = Runtime.getRuntime().exec(
                arrayOf("logcat", "-d", "-v", "time", "-t", "160", "GoLog:I", "XrayVpnService:I", "*:S")
            )
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            text.lines()
                .filter { it.isNotBlank() && !it.startsWith("---------") }
                .map { line ->
                    // Compact timestamp + message: "12-30 14:40:13.293 ... GoLog : msg" -> "[14:40:13] msg"
                    val timePart = line.substringAfter(" ").take(8)
                    val msgPart = line.substringAfter(": ", line)
                    "[$timePart][XRAY] $msgPart"
                }
        }.getOrDefault(emptyList())

        val combined = when (filter) {
            "routes" -> xrayLines.filter {
                it.contains("[tun") || it.contains("accepted") || it.contains("proxy]") ||
                    it.contains("direct]") || it.contains("block]")
            }
            "errors" -> (appLines + xrayLines).filter {
                val l = it.lowercase()
                l.contains("ошибк") || l.contains("error") || l.contains("fail") ||
                    l.contains("warn") || l.contains("timeout") || l.contains("rejected")
            }
            else -> appLines.takeLast(50) + (if (xrayLines.isNotEmpty()) listOf("--- Live Xray-core (GoLog) ---") + xrayLines.takeLast(110) else emptyList())
        }

        val finalLines = combined.takeLast(maxLines)
        return if (finalLines.isEmpty()) "Записей по фильтру «$filter» пока нет." else finalLines.joinToString("\n")
    }

    fun clearLogs(context: Context) {
        synchronized(lock) {
            File(storeDir(context), "xraytv.log").delete()
            runCatching { Runtime.getRuntime().exec(arrayOf("logcat", "-c")).waitFor() }
        }
    }
}
