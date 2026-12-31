package com.xraytv.android.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

object Formatters {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "—"
        val kb = 1024.0
        val mb = kb * 1024
        val gb = mb * 1024
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f ГБ", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f МБ", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f КБ", bytes / kb)
            else -> "$bytes Б"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 КБ/с"
        val kb = 1024.0
        val mb = kb * 1024
        return when {
            bytesPerSec >= mb -> String.format(Locale.US, "%.2f МБ/с", bytesPerSec / mb)
            bytesPerSec >= kb -> String.format(Locale.US, "%.0f КБ/с", bytesPerSec / kb)
            else -> "$bytesPerSec Б/с"
        }
    }

    fun formatDateSeconds(unixSec: Long): String {
        if (unixSec <= 0) return "Без срока"
        return SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(unixSec * 1000L))
    }

    fun formatExpiryWithDays(unixSec: Long): String {
        if (unixSec <= 0) return ""
        val dateStr = formatDateSeconds(unixSec)
        val diffDays = ((unixSec * 1000L - System.currentTimeMillis()) / 86_400_000L)
        return when {
            diffDays < 0 -> "истекла ($dateStr)"
            diffDays == 0L -> "истекает сегодня ($dateStr)"
            else -> "до $dateStr ($diffDays дн.)"
        }
    }

    fun formatDateTimeMillis(millis: Long): String {
        if (millis <= 0) return "—"
        return SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(millis))
    }

    fun formatDuration(millis: Long): String {
        if (millis <= 0) return "00:00:00"
        val totalSec = millis / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    @SuppressLint("HardwareIds")
    fun getDeviceHwid(context: Context, customHwid: String = ""): String {
        val custom = customHwid.trim()
        if (custom.isNotEmpty()) return custom.take(36)
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().ifBlank { "${Build.BOARD}-${Build.MODEL}" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("xraytv-hwid:$androidId".toByteArray(Charsets.UTF_8))
        val hex = hash.joinToString("") { "%02x".format(it) }
        // Standard 36-char UUID format expected by Remnawave / v2RayTun / Happ panels
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    fun getDeviceOsVersion(): String = Build.VERSION.RELEASE ?: "14"

    fun getDeviceModel(): String = Build.MODEL ?: "AndroidTV"

    fun getLocalLanIp(): String {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // Prefer wlan/eth interfaces and skip tun/xray/loopback
            val candidates = mutableListOf<Pair<Int, String>>()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("xray") || name.startsWith("dummy")) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("10.10.0.")) continue
                        val priority = when {
                            name.startsWith("eth") -> 1
                            name.startsWith("wlan") -> 2
                            ip.startsWith("192.168.") -> 3
                            else -> 4
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }

    fun getInstalledApps(context: Context, includeSystem: Boolean = false): List<InstalledAppItem> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        return pm.getInstalledApplications(0)
            .filter { app ->
                if (app.packageName == selfPkg) return@filter false
                if (includeSystem) return@filter true
                val isUserApp = (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                if (isUserApp) return@filter true
                // For preinstalled/updated system apps, show only launchable apps (hide WebView, Remote Service, etc.)
                pm.getLeanbackLaunchIntentForPackage(app.packageName) != null ||
                    pm.getLaunchIntentForPackage(app.packageName) != null
            }
            .map { app ->
                InstalledAppItem(
                    packageName = app.packageName,
                    label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(app.packageName),
                    isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
