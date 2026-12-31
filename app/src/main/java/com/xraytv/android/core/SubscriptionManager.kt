package com.xraytv.android.core

import android.content.Context
import android.util.Base64
import com.google.gson.JsonParser
import com.xraytv.android.data.AppStore
import com.xraytv.android.model.ExitIpInfo
import com.xraytv.android.model.PingMode
import com.xraytv.android.model.ServerProfile
import com.xraytv.android.model.Subscription
import com.xraytv.android.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class SubImportResult(
    val subscription: Subscription,
    val serverCount: Int
)

object SubscriptionManager {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val pingSessionGen = AtomicLong(0L)
    private val activePingCancelFlag = AtomicBoolean(false)
    private val activeProbeAborters = ConcurrentHashMap.newKeySet<() -> Unit>()

    /**
     * Immediately aborts any running ping scan: flips cancellation flag,
     * closes in-flight TCP sockets, cancels OkHttp HEAD calls, and stops ephemeral HEAD Xray loops.
     */
    fun cancelActivePingScan() {
        activePingCancelFlag.set(true)
        pingSessionGen.incrementAndGet()
        val snapshot = activeProbeAborters.toList()
        activeProbeAborters.clear()
        snapshot.forEach { abort -> runCatching { abort() } }
    }

    suspend fun addOrUpdateSubscription(
        context: Context,
        url: String,
        customName: String? = null,
        existingSubId: String? = null
    ): Result<SubImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = url.trim()
            require(cleanUrl.startsWith("http://", true) || cleanUrl.startsWith("https://", true)) {
                "URL подписки должен начинаться с http:// или https://"
            }

            val settings = AppStore.loadSettings(context)
            val osVer = Formatters.getDeviceOsVersion()
            val model = Formatters.getDeviceModel()
            val hwid = Formatters.getDeviceHwid(context, settings.customHwid)

            val reqBuilder = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "v2RayTun/5.27.84 (Android $osVer; $model)")

            if (settings.sendHwid) {
                reqBuilder
                    .header("x-hwid", hwid)
                    .header("x-device-os", "Android")
                    .header("x-ver-os", osVer)
                    .header("x-device-model", model)
            }

            val bodyText: String
            var upload = -1L
            var download = -1L
            var total = -1L
            var expire = -1L
            var headerTitle: String? = null
            var updateInterval = 24
            var webPageUrl = ""

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val hwidMaxReached = resp.header("x-hwid-max-devices-reached")
                if (hwidMaxReached != null && hwidMaxReached.equals("true", true)) {
                    error("Достигнут лимит устройств по HWID ($hwid)")
                }
                if (!resp.isSuccessful) {
                    val hwidHint = if (resp.code == 403 || resp.code == 400) " (HWID: $hwid)" else ""
                    error("Сервер вернул HTTP ${resp.code}$hwidHint")
                }
                bodyText = resp.body?.string().orEmpty()

                resp.header("subscription-userinfo")?.let { info ->
                    info.split(";").forEach { part ->
                        val kv = part.trim().split("=", limit = 2)
                        if (kv.size == 2) {
                            val v = kv[1].trim().toLongOrNull() ?: -1L
                            when (kv[0].trim().lowercase()) {
                                "upload" -> upload = v
                                "download" -> download = v
                                "total" -> total = v
                                "expire" -> expire = v
                            }
                        }
                    }
                }

                resp.header("profile-title")?.let { rawTitle ->
                    headerTitle = if (rawTitle.startsWith("base64:", true)) {
                        runCatching {
                            String(Base64.decode(rawTitle.substringAfter(":"), Base64.DEFAULT), Charsets.UTF_8)
                        }.getOrNull()
                    } else {
                        runCatching { URLDecoder.decode(rawTitle, "UTF-8") }.getOrDefault(rawTitle)
                    }
                }

                resp.header("profile-update-interval")?.toIntOrNull()?.let {
                    if (it > 0) updateInterval = it
                }
                resp.header("profile-web-page-url")?.let { webPageUrl = it.trim() }
            }

            val existingSubs = AppStore.loadSubscriptions(context).toMutableList()
            val prevSub = existingSubs.firstOrNull {
                (existingSubId != null && it.id == existingSubId) || it.url.equals(cleanUrl, true)
            }
            val subId = prevSub?.id ?: Subscription().id
            val parsedServers = LinkParser.parseBulk(bodyText, subId)
            if (parsedServers.isEmpty()) {
                error("В ответе не найдено валидных серверов (VLESS/VMess/Trojan/SS/WG/JSON)")
            }

            val finalName = customName?.takeIf { it.isNotBlank() }
                ?: headerTitle?.takeIf { it.isNotBlank() }
                ?: prevSub?.name
                ?: runCatching { android.net.Uri.parse(cleanUrl).host }.getOrNull()
                ?: "Подписка"

            val updatedSub = (prevSub ?: Subscription(id = subId)).copy(
                name = finalName,
                url = cleanUrl,
                lastUpdated = System.currentTimeMillis(),
                uploadBytes = upload,
                downloadBytes = download,
                totalBytes = total,
                expireTimestamp = expire,
                updateIntervalHours = updateInterval,
                webPageUrl = webPageUrl.ifBlank { prevSub?.webPageUrl.orEmpty() }
            )

            existingSubs.removeAll { it.id == subId }
            existingSubs.add(0, updatedSub)
            AppStore.saveSubscriptions(context, existingSubs)

            val allServers = AppStore.loadServers(context).toMutableList()
            val prevByKey = allServers
                .filter { it.subId == subId }
                .associateBy { "${it.name}|${it.address}:${it.port}" }
            val restoredServers = parsedServers.map { s ->
                val prev = prevByKey["${s.name}|${s.address}:${s.port}"]
                if (prev != null) {
                    s.copy(id = prev.id, pinned = prev.pinned, pingMs = prev.pingMs)
                } else {
                    s
                }
            }
            allServers.removeAll { it.subId == subId }
            allServers.addAll(0, restoredServers)
            AppStore.saveServers(context, allServers)

            if (settings.selectedServerId == null || allServers.none { it.id == settings.selectedServerId }) {
                AppStore.saveSettings(context, settings.copy(selectedServerId = restoredServers.first().id))
            }

            AppStore.appendLog(
                context,
                "SUB",
                "Подписка '${updatedSub.name}': ${parsedServers.size} серв. (HWID=${if (settings.sendHwid) hwid.take(12) + "..." else "выкл"})"
            )
            SubImportResult(updatedSub, parsedServers.size)
        }.onFailure {
            AppStore.appendLog(context, "SUB", "Ошибка подписки: ${it.message}")
        }
    }

    suspend fun autoUpdateDueSubscriptions(context: Context): Int = withContext(Dispatchers.IO) {
        val settings = AppStore.loadSettings(context)
        val globalInterval = settings.effectiveSubUpdateIntervalHours()
        if (globalInterval == 0) return@withContext 0
        val subs = AppStore.loadSubscriptions(context).filter { it.autoUpdate }
        val now = System.currentTimeMillis()
        var updatedCount = 0
        for (sub in subs) {
            val hours = if (globalInterval < 0) sub.updateIntervalHours.coerceAtLeast(1) else globalInterval
            val intervalMs = hours.toLong() * 3600_000L
            if (now - sub.lastUpdated >= intervalMs) {
                val res = addOrUpdateSubscription(context, sub.url, sub.name, sub.id)
                if (res.isSuccess) updatedCount++
            }
        }
        updatedCount
    }

    fun toggleSubscriptionAutoUpdate(context: Context, subId: String): Boolean {
        var newState = true
        val subs = AppStore.loadSubscriptions(context).map {
            if (it.id == subId) {
                newState = !it.autoUpdate
                it.copy(autoUpdate = newState)
            } else it
        }
        AppStore.saveSubscriptions(context, subs)
        return newState
    }

    fun importRawLinksOrJson(context: Context, text: String): Result<Int> {
        return runCatching {
            val parsed = LinkParser.parseBulk(text, subId = null)
            if (parsed.isEmpty()) error("Не найдено валидных ссылок или Xray JSON")
            val all = AppStore.loadServers(context).toMutableList()
            all.addAll(0, parsed)
            AppStore.saveServers(context, all)
            val settings = AppStore.loadSettings(context)
            if (settings.selectedServerId == null) {
                AppStore.saveSettings(context, settings.copy(selectedServerId = parsed.first().id))
            }
            AppStore.appendLog(context, "IMP", "Импортировано серверов: ${parsed.size}")
            parsed.size
        }
    }

    fun deleteSubscription(context: Context, subId: String) {
        val subs = AppStore.loadSubscriptions(context).filterNot { it.id == subId }
        AppStore.saveSubscriptions(context, subs)
        val servers = AppStore.loadServers(context).filterNot { it.subId == subId }
        AppStore.saveServers(context, servers)
        val settings = AppStore.loadSettings(context)
        if (servers.none { it.id == settings.selectedServerId }) {
            AppStore.saveSettings(context, settings.copy(selectedServerId = servers.firstOrNull()?.id))
        }
        if (settings.activeSubFilterId == subId) {
            AppStore.updateSettings(context) { it.copy(activeSubFilterId = null) }
        }
    }

    fun deleteServer(context: Context, serverId: String) {
        val servers = AppStore.loadServers(context).filterNot { it.id == serverId }
        AppStore.saveServers(context, servers)
        val settings = AppStore.loadSettings(context)
        if (settings.selectedServerId == serverId) {
            AppStore.saveSettings(context, settings.copy(selectedServerId = servers.firstOrNull()?.id))
        }
    }

    /**
     * Tests servers using Proxy GET, Proxy HEAD, or TCP with live streaming progress
     * and immediate, clean cancellation via cancelActivePingScan().
     */
    suspend fun pingAllServers(
        context: Context,
        modeOverride: PingMode? = null,
        subFilterId: String? = null,
        onProgress: ((done: Int, total: Int, serverId: String, pingMs: Long) -> Unit)? = null
    ): List<ServerProfile> = withContext(Dispatchers.IO) {
        cancelActivePingScan()
        val mySession = pingSessionGen.incrementAndGet()
        activePingCancelFlag.set(false)

        val settings = AppStore.loadSettings(context)
        val mode = modeOverride ?: settings.pingMode
        val testUrl = settings.pingTestUrl.ifBlank { "https://www.gstatic.com/generate_204" }

        if (mode != PingMode.TCP) {
            GeoAssetManager.ensureAssetsExtracted(context)
            runCatching { Libv2ray.initCoreEnv(GeoAssetManager.getAssetsDir(context).absolutePath, "") }
        }

        val all = AppStore.loadServers(context)
        val targets = if (subFilterId == null) all else all.filter { it.subId == subFilterId }
        val total = targets.size
        if (total == 0) return@withContext all

        val concurrency = when (mode) {
            PingMode.TCP -> 10
            PingMode.PROXY_GET -> 4
            PingMode.PROXY_HEAD -> 3
        }
        val semaphore = Semaphore(concurrency)
        val results = ConcurrentHashMap<String, Long>()
        val doneCounter = AtomicInteger(0)
        val loggedFirstErr = AtomicInteger(0)

        fun isStopped(): Boolean = activePingCancelFlag.get() || pingSessionGen.get() != mySession

        try {
            coroutineScope {
                targets.map { server ->
                    async {
                        if (isStopped() || !isActive) return@async
                        semaphore.withPermit {
                            if (isStopped() || !isActive) return@withPermit
                            val (ms, err) = measureSingleServerDetailed(server, mode, testUrl, settings.allowInsecureTls)
                            if (isStopped() || !isActive) return@withPermit
                            if (ms < 0 && !err.isNullOrBlank() && loggedFirstErr.incrementAndGet() <= 2) {
                                AppStore.appendLog(context, "PING", "${mode.shortLabel} (${server.name}): $err")
                            }
                            results[server.id] = ms
                            val done = doneCounter.incrementAndGet()
                            if (!isStopped() && isActive) {
                                onProgress?.invoke(done, total, server.id, ms)
                            }
                        }
                    }
                }.awaitAll()
            }
        } finally {
            // Persist completed partial results cleanly even when cancelled, unless superseded by a newer scan
            withContext(NonCancellable) {
                if (results.isNotEmpty() && pingSessionGen.get() <= mySession + 1L) {
                    val latest = AppStore.loadServers(context)
                    val merged = latest.map { s ->
                        val ms = results[s.id]
                        if (ms != null) s.copy(pingMs = ms) else s
                    }
                    AppStore.saveServers(context, merged)
                    val alive = results.values.count { it > 0 }
                    val suffix = if (activePingCancelFlag.get()) " (остановлено)" else ""
                    AppStore.appendLog(context, "PING", "${mode.shortLabel}: живых $alive из ${results.size}$suffix")
                }
            }
        }
        AppStore.loadServers(context)
    }

    suspend fun pingSingleServer(context: Context, server: ServerProfile, modeOverride: PingMode? = null): Pair<Long, String?> =
        withContext(Dispatchers.IO) {
            val settings = AppStore.loadSettings(context)
            val mode = modeOverride ?: settings.pingMode
            val testUrl = settings.pingTestUrl.ifBlank { "https://www.gstatic.com/generate_204" }
            if (mode != PingMode.TCP) {
                GeoAssetManager.ensureAssetsExtracted(context)
                runCatching { Libv2ray.initCoreEnv(GeoAssetManager.getAssetsDir(context).absolutePath, "") }
            }
            val res = measureSingleServerDetailed(server, mode, testUrl, settings.allowInsecureTls)
            val updated = AppStore.loadServers(context).map {
                if (it.id == server.id) it.copy(pingMs = res.first) else it
            }
            AppStore.saveServers(context, updated)
            res
        }

    /**
     * Checks live exit IP, country & real latency through the active VPN local SOCKS5 inbound.
     */
    suspend fun checkLiveTunnelIp(context: Context): Result<ExitIpInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = AppStore.loadSettings(context)
            val vpn = AppStore.loadVpnStatus(context)
            require(vpn.connected) { "VPN не подключён" }
            val proxyClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", settings.socksPort)))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            val endpoints = listOf(
                "https://ipwho.is/",
                "https://api.ip.sb/geoip"
            )
            var lastErr: Throwable? = null
            for (url in endpoints) {
                val attempt = runCatching {
                    val start = System.nanoTime()
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "XrayTV/1.3")
                        .build()
                    proxyClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val delayMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                        val body = resp.body?.string().orEmpty()
                        val obj = JsonParser.parseString(body).asJsonObject
                        if (obj.has("success") && !obj.get("success").asBoolean) {
                            error(obj.get("message")?.asString ?: "GeoIP API rejected")
                        }
                        val ip = obj.get("ip")?.asString.orEmpty()
                        require(ip.isNotBlank()) { "Пустой IP в ответе" }
                        val country = obj.get("country")?.asString.orEmpty()
                        val city = obj.get("city")?.asString.orEmpty()
                        val isp = obj.getAsJsonObject("connection")?.get("isp")?.asString
                            ?: obj.get("isp")?.asString
                            ?: obj.get("organization")?.asString.orEmpty()
                        ExitIpInfo(ip = ip, country = country, city = city, isp = isp, delayMs = delayMs)
                    }
                }
                if (attempt.isSuccess) return@runCatching attempt.getOrThrow()
                lastErr = attempt.exceptionOrNull()
            }
            throw (lastErr ?: IllegalStateException("Не удалось проверить IP"))
        }
    }

    private suspend fun measureSingleServerDetailed(
        server: ServerProfile,
        mode: PingMode,
        testUrl: String,
        allowInsecure: Boolean
    ): Pair<Long, String?> {
        return when (mode) {
            PingMode.TCP -> measureTcpPing(server)
            PingMode.PROXY_GET -> measureProxyGet(server, testUrl, allowInsecure)
            PingMode.PROXY_HEAD -> measureProxyHead(server, testUrl, allowInsecure)
        }
    }

    private fun measureTcpPing(server: ServerProfile): Pair<Long, String?> {
        if (server.address.isBlank() || server.port <= 0) return -1L to "Нет адреса/порта"
        val sock = Socket()
        val aborter: () -> Unit = { runCatching { sock.close() } }
        activeProbeAborters.add(aborter)
        return try {
            val start = System.nanoTime()
            sock.use {
                it.connect(InetSocketAddress(server.address, server.port), 3500)
            }
            ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L) to null
        } catch (e: Exception) {
            -1L to (e.message ?: "TCP timeout")
        } finally {
            activeProbeAborters.remove(aborter)
        }
    }

    private fun measureProxyGet(server: ServerProfile, testUrl: String, allowInsecure: Boolean): Pair<Long, String?> {
        return try {
            val cfg = XrayConfigBuilder.buildDelayTestConfig(server, allowInsecure)
            val delayMs = Libv2ray.measureOutboundDelay(cfg, testUrl)
            if (delayMs > 0) delayMs to null else (-1L to "timeout")
        } catch (e: Exception) {
            -1L to (e.message ?: "Xray GET error")
        }
    }

    private suspend fun measureProxyHead(server: ServerProfile, testUrl: String, allowInsecure: Boolean): Pair<Long, String?> {
        val port = findFreePort() ?: return -1L to "Нет свободного порта"
        val cfg = runCatching { XrayConfigBuilder.buildProxyHeadTestConfig(server, port, allowInsecure) }
            .getOrElse { return -1L to "Ошибка конфига: ${it.message}" }
        val controller = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0
            override fun shutdown(): Long = 0
            override fun onEmitStatus(code: Long, msg: String?): Long = 0
        })
        val probeClient = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        val req = Request.Builder()
            .url(testUrl)
            .head()
            .header("Connection", "close")
            .build()
        val call = probeClient.newCall(req)
        val aborter: () -> Unit = {
            runCatching { call.cancel() }
            runCatching { controller.stopLoop() }
        }
        activeProbeAborters.add(aborter)
        return try {
            controller.startLoop(cfg, 0)
            delay(60L)
            val start = System.nanoTime()
            call.execute().use { resp ->
                if (resp.code in 200..399) {
                    ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L) to null
                } else {
                    -1L to "HTTP ${resp.code}"
                }
            }
        } catch (e: Exception) {
            -1L to (e.message ?: "Proxy HEAD error")
        } finally {
            activeProbeAborters.remove(aborter)
            runCatching { controller.stopLoop() }
        }
    }

    private fun findFreePort(): Int? = runCatching {
        ServerSocket(0).use { it.localPort }
    }.getOrNull()
}
