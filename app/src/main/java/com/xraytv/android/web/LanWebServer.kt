package com.xraytv.android.web

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xraytv.android.core.GeoAssetManager
import com.xraytv.android.core.RoutingMatcher
import com.xraytv.android.core.SubscriptionManager
import com.xraytv.android.data.AppStore
import com.xraytv.android.model.PerAppMode
import com.xraytv.android.model.PingMode
import com.xraytv.android.model.RoutingPreset
import com.xraytv.android.model.RoutingRule
import com.xraytv.android.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/**
 * Lightweight zero-dependency LAN HTTP server for managing XrayTV from a phone browser via QR code.
 */
class LanWebServer(
    private val context: Context,
    private val port: Int,
    private val onVpnCommand: (String) -> Unit,
    private val onDataChanged: () -> Unit
) {
    companion object {
        private const val TAG = "LanWebServer"
    }

    private val gson = Gson()
    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(): Boolean {
        if (isRunning) return true
        return runCatching {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = ss
            val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = newScope
            isRunning = true
            AppStore.appendLog(context, "WEB", "Веб-интерфейс запущен на порту $port")
            acceptJob = newScope.launch {
                while (isActive && isRunning) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch { handleClient(client) }
                }
            }
            true
        }.onFailure {
            Log.e(TAG, "Failed to start web server on $port", it)
            AppStore.appendLog(context, "WEB", "Ошибка запуска веб-сервера: ${it.message}")
        }.getOrDefault(false)
    }

    fun stop() {
        isRunning = false
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val headerBytes = readUntilHeadersEnd(input) ?: return
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(" ") ?: return
            if (requestLine.size < 2) return
            val method = requestLine[0].uppercase()
            val fullPath = requestLine[1]
            val path = fullPath.substringBefore("?")
            val queryStr = if (fullPath.contains("?")) fullPath.substringAfter("?") else ""

            var contentLength = 0
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val k = lines[i].substring(0, idx).trim().lowercase()
                    val v = lines[i].substring(idx + 1).trim()
                    if (k == "content-length") {
                        contentLength = v.toIntOrNull() ?: 0
                    }
                }
            }

            val body = if (contentLength > 0 && contentLength <= 2_000_000) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else ""

            val (statusCode, contentType, respBody) = route(method, path, queryStr, body)
            val respBytes = respBody.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 $statusCode\r\n")
                append("Content-Type: $contentType; charset=utf-8\r\n")
                if (path == "/api/backup/export" && statusCode.startsWith("200")) {
                    append("Content-Disposition: attachment; filename=\"xraytv-backup.json\"\r\n")
                }
                append("Content-Length: ${respBytes.size}\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Headers: Content-Type\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(Charsets.UTF_8))
            out.write(respBytes)
            out.flush()
        }
    }

    private fun readUntilHeadersEnd(input: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream()
        var state = 0
        var count = 0
        while (count < 32768) {
            val b = input.read()
            if (b == -1) break
            baos.write(b)
            count++
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) return baos.toByteArray()
        }
        return null
    }

    private suspend fun route(method: String, path: String, queryStr: String, body: String): Triple<String, String, String> {
        if (method == "OPTIONS") return Triple("204 No Content", "text/plain", "")
        return try {
            when {
                method == "GET" && (path == "/" || path == "/index.html") ->
                    Triple("200 OK", "text/html", WebUiHtml.HTML)

                method == "GET" && path == "/api/state" ->
                    Triple("200 OK", "application/json", buildStateJson())

                method == "GET" && path == "/api/apps" -> {
                    val includeSys = queryStr.split("&").any { it == "system=1" || it == "system=true" }
                    val apps = Formatters.getInstalledApps(context, includeSys)
                    Triple("200 OK", "application/json", gson.toJson(apps))
                }

                method == "GET" && path == "/api/logs" -> {
                    val filter = queryStr.split("&")
                        .firstOrNull { it.startsWith("filter=") }
                        ?.substringAfter("=")
                        ?.ifBlank { "all" } ?: "all"
                    val obj = JsonObject().apply { addProperty("logs", AppStore.readLiveLogs(context, filter, 180)) }
                    Triple("200 OK", "application/json", obj.toString())
                }

                method == "POST" && path == "/api/server/pin" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val updated = AppStore.loadServers(context).map {
                        if (it.id == id) it.copy(pinned = !it.pinned) else it
                    }
                    AppStore.saveServers(context, updated)
                    onDataChanged()
                    okJson("Закрепление обновлено")
                }

                method == "POST" && path == "/api/routing/test" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val target = j.get("target")?.asString.orEmpty()
                    val res = com.xraytv.android.core.RoutingMatcher.testTarget(
                        target,
                        AppStore.loadSettings(context),
                        AppStore.loadRoutingRules(context)
                    )
                    val o = JsonObject().apply {
                        addProperty("ok", true)
                        addProperty("message", "[${res.outboundTag.uppercase()}] ${res.input}: ${res.matchedBy}")
                        add("result", gson.toJsonTree(res))
                    }
                    Triple("200 OK", "application/json", o.toString())
                }

                method == "GET" && path == "/api/backup/export" -> {
                    val backup = JsonObject().apply {
                        add("settings", gson.toJsonTree(AppStore.loadSettings(context)))
                        add("subscriptions", gson.toJsonTree(AppStore.loadSubscriptions(context)))
                        add("servers", gson.toJsonTree(AppStore.loadServers(context)))
                        add("rules", gson.toJsonTree(AppStore.loadRoutingRules(context)))
                    }
                    Triple("200 OK", "application/json", backup.toString())
                }

                method == "POST" && path == "/api/backup/import" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    j.get("settings")?.let {
                        val s = gson.fromJson(it, com.xraytv.android.model.AppSettings::class.java)
                        if (s != null) AppStore.saveSettings(context, s)
                    }
                    j.get("subscriptions")?.let {
                        val t = object : com.google.gson.reflect.TypeToken<List<com.xraytv.android.model.Subscription>>() {}.type
                        val list: List<com.xraytv.android.model.Subscription> = gson.fromJson(it, t)
                        AppStore.saveSubscriptions(context, list)
                    }
                    j.get("servers")?.let {
                        val t = object : com.google.gson.reflect.TypeToken<List<com.xraytv.android.model.ServerProfile>>() {}.type
                        val list: List<com.xraytv.android.model.ServerProfile> = gson.fromJson(it, t)
                        AppStore.saveServers(context, list)
                    }
                    j.get("rules")?.let {
                        val t = object : com.google.gson.reflect.TypeToken<List<RoutingRule>>() {}.type
                        val list: List<RoutingRule> = gson.fromJson(it, t)
                        AppStore.saveRoutingRules(context, list)
                    }
                    onDataChanged()
                    okJson("Резервная копия восстановлена")
                }

                method == "POST" && path == "/api/vpn/exitip" -> {
                    val res = SubscriptionManager.checkLiveTunnelIp(context)
                    res.fold(
                        onSuccess = { info ->
                            val o = JsonObject().apply {
                                addProperty("ok", true)
                                addProperty("message", "${info.ip} (${info.country}, ${info.city}) · ${info.delayMs} мс")
                                add("info", gson.toJsonTree(info))
                            }
                            Triple("200 OK", "application/json", o.toString())
                        },
                        onFailure = { errJson(it.message ?: "Ошибка проверки IP") }
                    )
                }

                method == "POST" && path == "/api/logs/clear" -> {
                    AppStore.clearLogs(context)
                    okJson("Логи очищены")
                }

                method == "POST" && path == "/api/subscription/add" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val url = j.get("url")?.asString.orEmpty()
                    val name = j.get("name")?.asString
                    val res = SubscriptionManager.addOrUpdateSubscription(context, url, name)
                    res.fold(
                        onSuccess = {
                            onDataChanged()
                            okJson("Подписка '${it.subscription.name}' добавлена (${it.serverCount} серв.)")
                        },
                        onFailure = { errJson(it.message ?: "Ошибка импорта") }
                    )
                }

                method == "POST" && path == "/api/subscription/update" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val sub = AppStore.loadSubscriptions(context).firstOrNull { it.id == id }
                        ?: return errJson("Подписка не найдена")
                    val res = SubscriptionManager.addOrUpdateSubscription(context, sub.url, sub.name, sub.id)
                    res.fold(
                        onSuccess = {
                            onDataChanged()
                            okJson("Обновлено: ${it.serverCount} серверов")
                        },
                        onFailure = { errJson(it.message ?: "Ошибка обновления") }
                    )
                }

                method == "POST" && path == "/api/subscription/toggleAutoUpdate" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val on = SubscriptionManager.toggleSubscriptionAutoUpdate(context, id)
                    onDataChanged()
                    okJson("Автообновление: ${if (on) "ВКЛ" else "ВЫКЛ"}")
                }

                method == "POST" && path == "/api/subscription/delete" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    SubscriptionManager.deleteSubscription(context, id)
                    onDataChanged()
                    okJson("Подписка удалена")
                }

                method == "POST" && path == "/api/import/raw" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val text = j.get("text")?.asString.orEmpty()
                    val res = SubscriptionManager.importRawLinksOrJson(context, text)
                    res.fold(
                        onSuccess = { count ->
                            onDataChanged()
                            okJson("Импортировано серверов: $count")
                        },
                        onFailure = { errJson(it.message ?: "Ошибка импорта") }
                    )
                }

                method == "POST" && path == "/api/server/select" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val reconnect = j.get("reconnect")?.asBoolean ?: true
                    AppStore.updateSettings(context) { it.copy(selectedServerId = id) }
                    onDataChanged()
                    if (reconnect && AppStore.loadVpnStatus(context).connected) {
                        onVpnCommand("reload")
                    }
                    okJson("Сервер выбран")
                }

                method == "POST" && path == "/api/server/delete" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    SubscriptionManager.deleteServer(context, id)
                    onDataChanged()
                    okJson("Сервер удалён")
                }

                method == "POST" && path == "/api/server/ping" -> {
                    val reqMode = runCatching {
                        if (body.isNotBlank()) {
                            JsonParser.parseString(body).asJsonObject.get("mode")?.asString
                                ?.let { PingMode.valueOf(it) }
                        } else null
                    }.getOrNull()
                    if (reqMode != null) {
                        AppStore.updateSettings(context) { it.copy(pingMode = reqMode) }
                    }
                    val mode = reqMode ?: AppStore.loadSettings(context).pingMode
                    val updated = SubscriptionManager.pingAllServers(context, modeOverride = mode)
                    onDataChanged()
                    val alive = updated.count { it.pingMs > 0 }
                    okJson("${mode.shortLabel}: живых $alive из ${updated.size}")
                }

                method == "POST" && path == "/api/vpn/control" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val action = j.get("action")?.asString ?: "toggle"
                    onVpnCommand(action)
                    okJson("Команда VPN '$action' отправлена")
                }

                method == "POST" && path == "/api/routing/preset" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val presetName = j.get("preset")?.asString
                    val domainStrategy = j.get("domainStrategy")?.asString
                    val bypassLan = j.get("bypassLan")?.asBoolean
                    AppStore.updateSettings(context) { s ->
                        val parsedPreset = presetName?.let {
                            runCatching { RoutingPreset.valueOf(it).normalized() }.getOrNull()
                        }
                        s.copy(
                            routingPreset = parsedPreset ?: s.effectiveRoutingMode(),
                            domainStrategy = domainStrategy ?: s.domainStrategy,
                            bypassLan = bypassLan ?: s.bypassLan
                        )
                    }
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Настройки маршрутизации сохранены")
                }

                method == "POST" && path == "/api/routing/rule/save" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
                    val rule = RoutingRule(
                        id = id,
                        name = j.get("name")?.asString?.ifBlank { "Правило" } ?: "Правило",
                        enabled = j.get("enabled")?.asBoolean ?: true,
                        outboundTag = j.get("outboundTag")?.asString ?: "direct",
                        domains = parseStringList(j.get("domains")),
                        ips = parseStringList(j.get("ips")),
                        ports = j.get("ports")?.asString.orEmpty().trim(),
                        network = j.get("network")?.asString.orEmpty().trim()
                    )
                    val list = AppStore.loadRoutingRules(context).toMutableList()
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx >= 0) list[idx] = rule else list.add(0, rule)
                    AppStore.saveRoutingRules(context, list)
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Правило '${rule.name}' сохранено")
                }

                method == "POST" && path == "/api/routing/rule/delete" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val list = AppStore.loadRoutingRules(context).filterNot { it.id == id }
                    AppStore.saveRoutingRules(context, list)
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Правило удалено")
                }

                method == "POST" && path == "/api/routing/rule/toggle" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val list = AppStore.loadRoutingRules(context).map {
                        if (it.id == id) it.copy(enabled = !it.enabled) else it
                    }
                    AppStore.saveRoutingRules(context, list)
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Статус правила обновлён")
                }

                method == "POST" && path == "/api/routing/rule/move" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val id = j.get("id")?.asString.orEmpty()
                    val delta = j.get("delta")?.asInt ?: 0
                    val list = AppStore.loadRoutingRules(context).toMutableList()
                    val idx = list.indexOfFirst { it.id == id }
                    val target = idx + delta
                    if (idx >= 0 && target in list.indices) {
                        val item = list.removeAt(idx)
                        list.add(target, item)
                        AppStore.saveRoutingRules(context, list)
                        onDataChanged()
                        if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    }
                    okJson("Приоритет обновлён")
                }

                method == "POST" && path == "/api/apps/save" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val mode = j.get("mode")?.asString?.let { runCatching { PerAppMode.valueOf(it) }.getOrNull() }
                    val pkgs = parseStringList(j.get("packages")).toSet()
                    AppStore.updateSettings(context) { s ->
                        s.copy(
                            perAppMode = mode ?: s.perAppMode,
                            perAppPackages = pkgs
                        )
                    }
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Настройки приложений сохранены")
                }

                method == "POST" && path == "/api/settings/save" -> {
                    val j = JsonParser.parseString(body).asJsonObject
                    val parsedPingMode = j.get("pingMode")?.asString?.let {
                        runCatching { PingMode.valueOf(it) }.getOrNull()
                    }
                    val parsedInterval = j.get("subUpdateIntervalHours")?.asInt
                    AppStore.updateSettings(context) { s ->
                        val nextInterval = parsedInterval ?: s.subUpdateIntervalHours
                        val nextAutoUpdate = when {
                            parsedInterval != null -> parsedInterval != 0
                            j.has("autoUpdateSubsOnStart") -> j.get("autoUpdateSubsOnStart").asBoolean
                            else -> s.autoUpdateSubsOnStart
                        }
                        s.copy(
                            remoteDns = j.get("remoteDns")?.asString?.trim() ?: s.remoteDns,
                            domesticDns = j.get("domesticDns")?.asString?.trim() ?: s.domesticDns,
                            bypassLan = j.get("bypassLan")?.asBoolean ?: s.bypassLan,
                            enableSniffing = j.get("enableSniffing")?.asBoolean ?: s.enableSniffing,
                            enableFakeDns = j.get("enableFakeDns")?.asBoolean ?: s.enableFakeDns,
                            enableMux = j.get("enableMux")?.asBoolean ?: s.enableMux,
                            allowInsecureTls = j.get("allowInsecureTls")?.asBoolean ?: s.allowInsecureTls,
                            killSwitch = j.get("killSwitch")?.asBoolean ?: s.killSwitch,
                            enableIpv6 = j.get("enableIpv6")?.asBoolean ?: s.enableIpv6,
                            mtu = j.get("mtu")?.asInt?.coerceIn(1280, 9000) ?: s.mtu,
                            enableFragment = j.get("enableFragment")?.asBoolean ?: s.enableFragment,
                            fragmentPackets = j.get("fragmentPackets")?.asString?.trim() ?: s.fragmentPackets,
                            fragmentLength = j.get("fragmentLength")?.asString?.trim() ?: s.fragmentLength,
                            fragmentInterval = j.get("fragmentInterval")?.asString?.trim() ?: s.fragmentInterval,
                            autoConnectOnBoot = j.get("autoConnectOnBoot")?.asBoolean ?: s.autoConnectOnBoot,
                            wakeRecovery = j.get("wakeRecovery")?.asBoolean ?: s.wakeRecovery,
                            logLevel = j.get("logLevel")?.asString?.trim()?.takeIf { it.isNotBlank() } ?: s.logLevel,
                            autoUpdateSubsOnStart = nextAutoUpdate,
                            subUpdateIntervalHours = nextInterval,
                            allowLanSocks = j.get("allowLanSocks")?.asBoolean ?: s.allowLanSocks,
                            pingMode = parsedPingMode ?: s.pingMode,
                            pingTestUrl = j.get("pingTestUrl")?.asString?.trim()?.takeIf { it.isNotBlank() } ?: s.pingTestUrl,
                            sendHwid = j.get("sendHwid")?.asBoolean ?: s.sendHwid,
                            customHwid = j.get("customHwid")?.asString?.trim() ?: s.customHwid,
                            geoipUrl = j.get("geoipUrl")?.asString?.trim()?.takeIf { it.isNotBlank() } ?: s.geoipUrl,
                            geositeUrl = j.get("geositeUrl")?.asString?.trim()?.takeIf { it.isNotBlank() } ?: s.geositeUrl
                        )
                    }
                    onDataChanged()
                    if (AppStore.loadVpnStatus(context).connected) onVpnCommand("reload")
                    okJson("Настройки сохранены")
                }

                method == "POST" && path == "/api/geo/update" -> {
                    val s = AppStore.loadSettings(context)
                    val res = GeoAssetManager.updateGeoAssets(context, s.geoipUrl, s.geositeUrl)
                    res.fold(
                        onSuccess = {
                            onDataChanged()
                            okJson(it)
                        },
                        onFailure = { errJson(it.message ?: "Ошибка обновления Geo-баз") }
                    )
                }

                else -> Triple("404 Not Found", "application/json", """{"ok":false,"message":"Not found"}""")
            }
        } catch (e: Exception) {
            Log.e(TAG, "API error on $path", e)
            errJson(e.message ?: "Internal server error")
        }
    }

    private fun buildStateJson(): String {
        val root = JsonObject()
        val settings = AppStore.loadSettings(context)
        root.add("vpn", gson.toJsonTree(AppStore.loadVpnStatus(context)))
        root.add("settings", gson.toJsonTree(settings))
        root.add("subscriptions", gson.toJsonTree(AppStore.loadSubscriptions(context)))
        root.add("servers", gson.toJsonTree(AppStore.loadServers(context)))
        root.add("rules", gson.toJsonTree(AppStore.loadRoutingRules(context)))
        root.add("geo", gson.toJsonTree(GeoAssetManager.getInfo(context)))
        root.addProperty("deviceHwid", Formatters.getDeviceHwid(context, settings.customHwid))
        root.addProperty("coreVersion", "Xray-core v26.12.22 (Lib v40)")
        root.addProperty("lanIp", Formatters.getLocalLanIp())
        return root.toString()
    }

    private fun parseStringList(elem: com.google.gson.JsonElement?): List<String> {
        if (elem == null || elem.isJsonNull) return emptyList()
        return when {
            elem.isJsonArray -> elem.asJsonArray.mapNotNull {
                runCatching { it.asString.trim() }.getOrNull()?.takeIf { s -> s.isNotEmpty() }
            }
            elem.isJsonPrimitive -> RoutingMatcher.splitPatternList(elem.asString)
            else -> emptyList()
        }
    }

    private fun okJson(msg: String): Triple<String, String, String> {
        val o = JsonObject().apply {
            addProperty("ok", true)
            addProperty("message", msg)
        }
        return Triple("200 OK", "application/json", o.toString())
    }

    private fun errJson(msg: String): Triple<String, String, String> {
        val o = JsonObject().apply {
            addProperty("ok", false)
            addProperty("message", msg)
        }
        return Triple("400 Bad Request", "application/json", o.toString())
    }
}
