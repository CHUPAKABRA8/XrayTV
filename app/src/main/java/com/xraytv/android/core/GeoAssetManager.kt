package com.xraytv.android.core

import android.content.Context
import com.xraytv.android.data.AppStore
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class GeoAssetInfo(
    val geoipExists: Boolean,
    val geoipSizeKb: Long,
    val geoipModified: Long,
    val geositeExists: Boolean,
    val geositeSizeKb: Long,
    val geositeModified: Long
)

object GeoAssetManager {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getAssetsDir(context: Context): File =
        File(context.filesDir, "xray_assets").apply { if (!exists()) mkdirs() }

    fun ensureAssetsExtracted(context: Context) {
        val dir = getAssetsDir(context)
        listOf("geoip.dat", "geosite.dat").forEach { name ->
            val target = File(dir, name)
            if (!target.exists() || target.length() < 10_000L) {
                runCatching {
                    context.assets.open(name).use { input ->
                        val tmp = File(dir, "$name.tmp")
                        tmp.outputStream().use { out -> input.copyTo(out) }
                        tmp.renameTo(target)
                    }
                    AppStore.appendLog(context, "GEO", "Extracted bundled $name (${target.length() / 1024} KB)")
                }.onFailure {
                    AppStore.appendLog(context, "GEO", "Failed to extract $name: ${it.message}")
                }
            }
        }
    }

    fun getInfo(context: Context): GeoAssetInfo {
        val dir = getAssetsDir(context)
        val geoip = File(dir, "geoip.dat")
        val geosite = File(dir, "geosite.dat")
        return GeoAssetInfo(
            geoipExists = geoip.exists(),
            geoipSizeKb = if (geoip.exists()) geoip.length() / 1024 else 0L,
            geoipModified = if (geoip.exists()) geoip.lastModified() else 0L,
            geositeExists = geosite.exists(),
            geositeSizeKb = if (geosite.exists()) geosite.length() / 1024 else 0L,
            geositeModified = if (geosite.exists()) geosite.lastModified() else 0L
        )
    }

    fun updateGeoAssets(context: Context, geoipUrl: String, geositeUrl: String): Result<String> {
        return runCatching {
            val dir = getAssetsDir(context)
            downloadFile(geoipUrl, File(dir, "geoip.dat"))
            downloadFile(geositeUrl, File(dir, "geosite.dat"))
            val info = getInfo(context)
            val msg = "Обновлено: geoip.dat (${info.geoipSizeKb} KB), geosite.dat (${info.geositeSizeKb} KB)"
            AppStore.appendLog(context, "GEO", msg)
            msg
        }.onFailure {
            AppStore.appendLog(context, "GEO", "Update failed: ${it.message}")
        }
    }

    private fun downloadFile(url: String, dest: File) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "XrayTV/1.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} for $url")
            val body = resp.body ?: error("Empty response for $url")
            val tmp = File(dest.parentFile, "${dest.name}.dl")
            body.byteStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            if (tmp.length() < 10_000L) {
                tmp.delete()
                error("Downloaded file too small: ${dest.name}")
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
    }
}
