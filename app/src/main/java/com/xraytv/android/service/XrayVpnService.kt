package com.xraytv.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import com.xraytv.android.R
import com.xraytv.android.core.GeoAssetManager
import com.xraytv.android.core.XrayConfigBuilder
import com.xraytv.android.data.AppStore
import com.xraytv.android.model.AppSettings
import com.xraytv.android.model.PerAppMode
import com.xraytv.android.model.VpnStatusSnapshot
import com.xraytv.android.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import libv2ray.ProcessFinder
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

class XrayVpnService : VpnService() {

    companion object {
        const val TAG = "XrayVpnService"
        const val CHANNEL_ID = "xraytv_vpn_channel"
        const val NOTIF_ID = 1001

        const val ACTION_START = "com.xraytv.android.VPN_START"
        const val ACTION_STOP = "com.xraytv.android.VPN_STOP"
        const val ACTION_RELOAD = "com.xraytv.android.VPN_RELOAD"
        const val ACTION_STATUS_CHANGED = "com.xraytv.android.VPN_STATUS_CHANGED"

        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_CONNECTING = "connecting"
        const val EXTRA_SERVER_ID = "serverId"
        const val EXTRA_SERVER_NAME = "serverName"
        const val EXTRA_RX_BPS = "rxBps"
        const val EXTRA_TX_BPS = "txBps"
        const val EXTRA_TOTAL_RX = "totalRx"
        const val EXTRA_TOTAL_TX = "totalTx"
        const val EXTRA_SINCE = "since"
        const val EXTRA_ERROR = "error"

        private val BYPASS_LAN_ROUTES = listOf(
            "0.0.0.0" to 5,
            "8.0.0.0" to 7,
            "11.0.0.0" to 8,
            "12.0.0.0" to 6,
            "16.0.0.0" to 4,
            "32.0.0.0" to 3,
            "64.0.0.0" to 2,
            "128.0.0.0" to 3,
            "160.0.0.0" to 5,
            "168.0.0.0" to 6,
            "172.0.0.0" to 12,
            "172.32.0.0" to 11,
            "172.64.0.0" to 10,
            "172.128.0.0" to 9,
            "173.0.0.0" to 8,
            "174.0.0.0" to 7,
            "176.0.0.0" to 4,
            "192.0.0.0" to 9,
            "192.128.0.0" to 11,
            "192.160.0.0" to 13,
            "192.169.0.0" to 16,
            "192.170.0.0" to 15,
            "192.172.0.0" to 14,
            "192.176.0.0" to 12,
            "192.192.0.0" to 10,
            "193.0.0.0" to 8,
            "194.0.0.0" to 7,
            "196.0.0.0" to 6,
            "200.0.0.0" to 5,
            "208.0.0.0" to 4
        )

        fun start(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun reload(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).setAction(ACTION_RELOAD)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tunnelMutex = Mutex()
    private val commandGen = AtomicLong(0L)
    private var coreController: CoreController? = null
    private var vpnInterface: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var screenWakeReceiver: BroadcastReceiver? = null
    private var currentServerId: String? = null
    private var currentServerName: String = ""
    private var connectedSince: Long = 0L
    private var totalRx: Long = 0L
    private var totalTx: Long = 0L
    private var lastErrorMessage: String? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        GeoAssetManager.ensureAssetsExtracted(this)
        val assetsPath = GeoAssetManager.getAssetsDir(this).absolutePath
        runCatching {
            Libv2ray.initCoreEnv(assetsPath, "")
        }.onFailure {
            Log.e(TAG, "initCoreEnv failed", it)
            AppStore.appendLog(this, "VPN", "initCoreEnv failed: ${it.message}")
        }
        coreController = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long {
                AppStore.appendLog(this@XrayVpnService, "CORE", "Xray core started")
                return 0
            }

            override fun shutdown(): Long {
                AppStore.appendLog(this@XrayVpnService, "CORE", "Xray core stopped")
                return 0
            }

            override fun onEmitStatus(code: Long, msg: String?): Long {
                if (!msg.isNullOrBlank()) {
                    AppStore.appendLog(this@XrayVpnService, "CORE", msg)
                }
                return 0
            }
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cm = getSystemService(ConnectivityManager::class.java)
            coreController?.registerProcessFinder(object : ProcessFinder {
                override fun findProcessByConnection(
                    network: String?,
                    srcIP: String?,
                    srcPort: Long,
                    destIP: String?,
                    destPort: Long
                ): Long {
                    return runCatching {
                        val proto = if (network.equals("udp", true)) OsConstants.IPPROTO_UDP else OsConstants.IPPROTO_TCP
                        cm.getConnectionOwnerUid(
                            proto,
                            InetSocketAddress(srcIP, srcPort.toInt()),
                            InetSocketAddress(destIP, destPort.toInt())
                        ).toLong()
                    }.getOrDefault(-1L)
                }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground("Подготовка туннеля...")
        val gen = commandGen.incrementAndGet()
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    tunnelMutex.withLock {
                        if (gen != commandGen.get()) return@withLock
                        lastErrorMessage = null
                        stopTunnel(null)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                scope.launch {
                    tunnelMutex.withLock {
                        if (gen != commandGen.get()) return@withLock
                        lastErrorMessage = null
                        stopTunnel(null)
                        if (gen != commandGen.get()) return@withLock
                        startTunnel()
                    }
                }
                return START_STICKY
            }
            else -> {
                scope.launch {
                    tunnelMutex.withLock {
                        if (gen != commandGen.get()) return@withLock
                        lastErrorMessage = null
                        if (coreController?.isRunning == true) {
                            stopTunnel(null)
                        }
                        if (gen != commandGen.get()) return@withLock
                        startTunnel()
                    }
                }
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        AppStore.appendLog(this, "VPN", "VPN-разрешение отозвано системой")
        val gen = commandGen.incrementAndGet()
        scope.launch {
            tunnelMutex.withLock {
                if (gen != commandGen.get()) return@withLock
                stopTunnel("VPN отключён системой")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterScreenWakeReceiver()
        unregisterNetworkMonitor()
        statsJob?.cancel()
        runCatching { coreController?.stopLoop() }
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        // Preserve lastErrorMessage so the UI can show why startup failed!
        saveAndBroadcastStatus(
            VpnStatusSnapshot(
                connected = false,
                connecting = false,
                serverId = currentServerId,
                serverName = currentServerName,
                lastError = lastErrorMessage
            )
        )
        scope.cancel()
        super.onDestroy()
    }

    private fun startTunnel() {
        val settings = AppStore.loadSettings(this)
        val servers = AppStore.loadServers(this)
        val profile = servers.firstOrNull { it.id == settings.selectedServerId } ?: servers.firstOrNull()
        if (profile == null) {
            val err = "Нет серверов. Добавьте подписку в разделе «Подписки»."
            failAndStop(err)
            return
        }

        currentServerId = profile.id
        currentServerName = profile.name
        lastErrorMessage = null
        saveAndBroadcastStatus(
            VpnStatusSnapshot(
                connected = false,
                connecting = true,
                serverId = profile.id,
                serverName = profile.name
            )
        )

        val customRules = AppStore.loadRoutingRules(this)
        val configJson = runCatching {
            XrayConfigBuilder.buildVpnConfig(profile, settings, customRules)
        }.getOrElse { e ->
            failAndStop("Ошибка конфига: ${e.message}")
            return
        }

        val pfd = establishVpnInterface(settings, profile.name)
        if (pfd == null) {
            failAndStop("Не удалось создать TUN-интерфейс (проверьте разрешение VPN)")
            return
        }
        vpnInterface = pfd

        try {
            coreController?.startLoop(configJson, pfd.fd)
            connectedSince = System.currentTimeMillis()
            totalRx = 0L
            totalTx = 0L
            registerNetworkMonitor()
            registerScreenWakeReceiver()
            AppStore.appendLog(this, "VPN", "Подключено: ${profile.name} (${profile.badge})")
            ensureForeground("Подключено: ${profile.name}")
            saveAndBroadcastStatus(
                VpnStatusSnapshot(
                    connected = true,
                    connecting = false,
                    serverId = profile.id,
                    serverName = profile.name,
                    connectedSince = connectedSince
                )
            )
            startStatsLoop()
        } catch (e: Exception) {
            val err = "Ошибка Xray: ${e.message}"
            Log.e(TAG, err, e)
            failAndStop(err)
        }
    }

    private fun failAndStop(err: String) {
        lastErrorMessage = err
        AppStore.appendLog(this, "VPN", err)
        stopTunnel(err)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTunnel(errorMsg: String? = null) {
        unregisterScreenWakeReceiver()
        unregisterNetworkMonitor()
        statsJob?.cancel()
        statsJob = null
        runCatching {
            if (coreController?.isRunning == true) {
                coreController?.stopLoop()
            }
        }.onFailure { Log.e(TAG, "stopLoop error", it) }
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        saveAndBroadcastStatus(
            VpnStatusSnapshot(
                connected = false,
                connecting = false,
                serverId = currentServerId,
                serverName = currentServerName,
                lastError = errorMsg
            )
        )
    }

    private fun registerNetworkMonitor() {
        unregisterNetworkMonitor()
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { setUnderlyingNetworks(arrayOf(network)) }
            }

            override fun onLost(network: Network) {
                runCatching { setUnderlyingNetworks(null) }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    private fun registerScreenWakeReceiver() {
        unregisterScreenWakeReceiver()
        val settings = AppStore.loadSettings(this)
        if (!settings.wakeRecovery) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_SCREEN_ON) return
                scope.launch {
                    delay(2200L)
                    if (coreController?.isRunning != true) return@launch
                    val delayMs = runCatching {
                        coreController?.measureDelay("https://www.gstatic.com/generate_204") ?: -1L
                    }.getOrDefault(-1L)
                    if (delayMs <= 0L) {
                        val gen = commandGen.incrementAndGet()
                        tunnelMutex.withLock {
                            if (gen != commandGen.get() || coreController?.isRunning != true) return@withLock
                            AppStore.appendLog(this@XrayVpnService, "VPN", "Пробуждение ТВ: туннель устарел, переподключение...")
                            stopTunnel(null)
                            startTunnel()
                        }
                    }
                }
            }
        }
        screenWakeReceiver = rx
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(rx, filter)
        }
    }

    private fun unregisterScreenWakeReceiver() {
        val rx = screenWakeReceiver ?: return
        screenWakeReceiver = null
        runCatching { unregisterReceiver(rx) }
    }

    private fun establishVpnInterface(settings: AppSettings, sessionName: String): ParcelFileDescriptor? {
        return runCatching {
            val builder = Builder()
                .setSession("XrayTV - $sessionName")
                .setMtu(settings.mtu.coerceIn(1280, 9000))
                .addAddress("10.10.0.1", 30)

            if (settings.bypassLan) {
                BYPASS_LAN_ROUTES.forEach { (addr, prefix) ->
                    builder.addRoute(addr, prefix)
                }
            } else {
                builder.addRoute("0.0.0.0", 0)
            }

            if (settings.enableIpv6) {
                builder.addAddress("fd00:10::1", 126)
                if (settings.bypassLan) {
                    builder.addRoute("2000::", 3)
                    if (settings.enableFakeDns) {
                        builder.addRoute("fc00::", 18)
                    }
                } else {
                    builder.addRoute("::", 0)
                }
            }

            // Use virtual TUN DNS inside 10.10.0.0/30 so 100% of Android DNS queries enter tun0:53
            // -> Xray dns-out (prevents Android Private DNS :853 bypass & LAN router DNS leaks).
            builder.addDnsServer("10.10.0.2")
            if (settings.enableIpv6) {
                builder.addDnsServer("fd00:10::2")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }
            if (settings.killSwitch) {
                builder.setBlocking(true)
            }

            applyPerAppRules(builder, settings)
            builder.establish()
        }.onFailure {
            Log.e(TAG, "establishVpnInterface failed", it)
        }.getOrNull()
    }

    private fun applyPerAppRules(builder: Builder, settings: AppSettings) {
        val selfPkg = packageName
        when (settings.perAppMode) {
            PerAppMode.ALL -> {
                runCatching { builder.addDisallowedApplication(selfPkg) }
            }
            PerAppMode.BYPASS -> {
                val excluded = settings.perAppPackages.toMutableSet().apply { add(selfPkg) }
                excluded.forEach { pkg ->
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                    }
                }
            }
            PerAppMode.PROXY_ONLY -> {
                val allowed = settings.perAppPackages.filter { it != selfPkg }
                if (allowed.isEmpty()) {
                    runCatching { builder.addDisallowedApplication(selfPkg) }
                } else {
                    allowed.forEach { pkg ->
                        try {
                            builder.addAllowedApplication(pkg)
                        } catch (_: PackageManager.NameNotFoundException) {
                        }
                    }
                }
            }
        }
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive && coreController?.isRunning == true) {
                delay(1000L)
                val raw = runCatching { coreController?.queryAllOutboundTrafficStats() }.getOrDefault("") ?: ""
                var rx = 0L
                var tx = 0L
                if (raw.isNotBlank()) {
                    raw.split(';').forEach { entry ->
                        val parts = entry.split(',')
                        if (parts.size == 3) {
                            val dir = parts[1]
                            val value = parts[2].toLongOrNull() ?: 0L
                            if (dir == "downlink") rx += value
                            else if (dir == "uplink") tx += value
                        }
                    }
                }
                totalRx += rx
                totalTx += tx
                saveAndBroadcastStatus(
                    VpnStatusSnapshot(
                        connected = true,
                        connecting = false,
                        serverId = currentServerId,
                        serverName = currentServerName,
                        rxSpeedBps = rx,
                        txSpeedBps = tx,
                        totalRxBytes = totalRx,
                        totalTxBytes = totalTx,
                        connectedSince = connectedSince
                    )
                )
            }
        }
    }

    private fun saveAndBroadcastStatus(status: VpnStatusSnapshot) {
        AppStore.saveVpnStatus(this, status)
        sendBroadcast(
            Intent(ACTION_STATUS_CHANGED)
                .setPackage(packageName)
                .putExtra(EXTRA_CONNECTED, status.connected)
                .putExtra(EXTRA_CONNECTING, status.connecting)
                .putExtra(EXTRA_SERVER_ID, status.serverId)
                .putExtra(EXTRA_SERVER_NAME, status.serverName)
                .putExtra(EXTRA_RX_BPS, status.rxSpeedBps)
                .putExtra(EXTRA_TX_BPS, status.txSpeedBps)
                .putExtra(EXTRA_TOTAL_RX, status.totalRxBytes)
                .putExtra(EXTRA_TOTAL_TX, status.totalTxBytes)
                .putExtra(EXTRA_SINCE, status.connectedSince)
                .putExtra(EXTRA_ERROR, status.lastError)
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "XrayTV VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Статус фонового подключения XrayTV"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun ensureForeground(text: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("XrayTV")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }
}
