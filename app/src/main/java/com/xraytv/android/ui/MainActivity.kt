package com.xraytv.android.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xraytv.android.R
import com.xraytv.android.core.GeoAssetManager
import com.xraytv.android.core.SubscriptionManager
import com.xraytv.android.data.AppStore
import com.xraytv.android.model.PerAppMode
import com.xraytv.android.model.PingMode
import com.xraytv.android.model.RoutingPreset
import com.xraytv.android.model.ServerProfile
import com.xraytv.android.service.XrayVpnService
import com.xraytv.android.util.Formatters
import com.xraytv.android.util.InstalledAppItem
import com.xraytv.android.util.QrGenerator
import com.xraytv.android.web.LanWebServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

class MainActivity : AppCompatActivity() {

    private enum class SettingsTab { SUBS, ROUTING, APPS, NETWORK, LOGS }

    private var inSettings: Boolean = false
    private var currentSettingsTab: SettingsTab = SettingsTab.SUBS
    private var webServer: LanWebServer? = null
    private var installedAppsCache: List<InstalledAppItem> = emptyList()
    private var includeSystemApps: Boolean = false
    private var appSearchQuery: String = ""
    private var pendingVpnStartAction: String? = null
    private var pingJob: Job? = null
    private val activePingSessionId = AtomicLong(0L)
    private var livePingOverrides: MutableMap<String, Long> = mutableMapOf()
    private var lastExitIpSummary: String? = null
    private var serverSearchQuery: String = ""
    private var logFilter: String = "all"
    private var lastVpnStructuralKey: String = ""
    private var lastAutoSubCheckMs: Long = 0L

    private lateinit var viewHome: View
    private lateinit var viewSettings: View
    private lateinit var settingsRail: ViewGroup
    private lateinit var settingsContent: ViewGroup
    private lateinit var settingsTabButtons: Map<SettingsTab, TextView>
    private lateinit var settingsPanels: Map<SettingsTab, View>

    private lateinit var serverAdapter: ServerAdapter
    private lateinit var subAdapter: SubscriptionAdapter
    private lateinit var ruleAdapter: RoutingRuleAdapter
    private lateinit var appAdapter: AppSplitAdapter

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val action = pendingVpnStartAction ?: "start"
            pendingVpnStartAction = null
            executeVpnCommand(action)
        } else {
            toast("Разрешение VPN не выдано")
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val vpn = if (intent != null && intent.hasExtra(XrayVpnService.EXTRA_CONNECTED)) {
                com.xraytv.android.model.VpnStatusSnapshot(
                    connected = intent.getBooleanExtra(XrayVpnService.EXTRA_CONNECTED, false),
                    connecting = intent.getBooleanExtra(XrayVpnService.EXTRA_CONNECTING, false),
                    serverId = intent.getStringExtra(XrayVpnService.EXTRA_SERVER_ID),
                    serverName = intent.getStringExtra(XrayVpnService.EXTRA_SERVER_NAME).orEmpty(),
                    rxSpeedBps = intent.getLongExtra(XrayVpnService.EXTRA_RX_BPS, 0L),
                    txSpeedBps = intent.getLongExtra(XrayVpnService.EXTRA_TX_BPS, 0L),
                    totalRxBytes = intent.getLongExtra(XrayVpnService.EXTRA_TOTAL_RX, 0L),
                    totalTxBytes = intent.getLongExtra(XrayVpnService.EXTRA_TOTAL_TX, 0L),
                    connectedSince = intent.getLongExtra(XrayVpnService.EXTRA_SINCE, 0L),
                    lastError = intent.getStringExtra(XrayVpnService.EXTRA_ERROR)
                )
            } else {
                AppStore.loadVpnStatus(this@MainActivity)
            }
            val structuralKey = "${vpn.connected}|${vpn.connecting}|${vpn.serverId}|${vpn.lastError}"
            if (structuralKey != lastVpnStructuralKey) {
                lastVpnStructuralKey = structuralKey
                refreshUi(vpnOverride = vpn)
            } else {
                refreshVpnLiveHudOnly(vpn)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewHome = findViewById(R.id.viewHome)
        viewSettings = findViewById(R.id.viewSettings)
        settingsRail = findViewById(R.id.settingsRail)
        settingsContent = findViewById(R.id.settingsContent)

        initSettingsNav()
        initAdapters()
        bindActions()

        // Web server is strictly OFF by default!
        reconcileStaleVpnState()
        showHome()
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(XrayVpnService.ACTION_STATUS_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(statusReceiver, filter)
        }
        reconcileStaleVpnState()
        refreshUi()

        // Background auto-update due subscriptions (throttled to every 15 min)
        val now = System.currentTimeMillis()
        if (now - lastAutoSubCheckMs >= 15 * 60_000L) {
            lastAutoSubCheckMs = now
            lifecycleScope.launch {
                val cnt = SubscriptionManager.autoUpdateDueSubscriptions(this@MainActivity)
                if (cnt > 0) {
                    refreshUi()
                    toast("Автообновлено подписок: $cnt")
                }
            }
        }
    }

    /**
     * If :vpn was killed by reboot, app update, or LMKD without onDestroy(),
     * reset stale connected=true state so the Power button never gets out of sync.
     * Avoid wiping a fresh connecting=true transition right after VpnService.prepare().
     */
    @Suppress("DEPRECATION")
    private fun reconcileStaleVpnState() {
        val status = AppStore.loadVpnStatus(this)
        if (!status.connected && !status.connecting) return
        if (status.connecting && AppStore.getVpnStatusAgeMs(this) < 15_000L) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val hasActiveVpn = cm.allNetworks.any { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        if (!hasActiveVpn) {
            AppStore.saveVpnStatus(this, com.xraytv.android.model.VpnStatusSnapshot(connected = false))
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(statusReceiver) }
        // Automatically stop on-demand LAN web server when leaving app
        stopLanWebServer(silent = true)
    }

    override fun onDestroy() {
        stopActivePingScan(silent = true)
        stopLanWebServer(silent = true)
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (inSettings && event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused != null && isDescendantOf(focused, settingsContent)) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val next = FocusFinder.getInstance().findNextFocus(settingsContent, focused, View.FOCUS_DOWN)
                        if (next == null) return true // stay at bottom of settings panel, never jump sideways into rail!
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        val next = FocusFinder.getInstance().findNextFocus(viewSettings as ViewGroup, focused, View.FOCUS_UP)
                        if (next != null && isDescendantOf(next, settingsRail)) return true // never escape upward into rail!
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        val next = FocusFinder.getInstance().findNextFocus(settingsContent, focused, View.FOCUS_LEFT)
                        if (next == null) {
                            // Returning to left rail from any scrolled row must land on the active tab, never switch tabs!
                            settingsTabButtons[currentSettingsTab]?.requestFocus()
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var cur: android.view.ViewParent? = view.parent
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!inSettings) {
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                findViewById<View>(R.id.btnPower).performClick()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO) {
                val server = currentFocus?.tag as? ServerProfile
                if (server != null) {
                    openServerActions(server)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (inSettings) {
            val focused = currentFocus
            val isInRail = focused != null &&
                (settingsTabButtons.values.any { it == focused } || focused.id == R.id.btnSettingsBack)
            if (!isInRail) {
                settingsTabButtons[currentSettingsTab]?.requestFocus()
            } else {
                showHome()
            }
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun initSettingsNav() {
        settingsTabButtons = mapOf(
            SettingsTab.SUBS to findViewById(R.id.tabSetSubs),
            SettingsTab.ROUTING to findViewById(R.id.tabSetRouting),
            SettingsTab.APPS to findViewById(R.id.tabSetApps),
            SettingsTab.NETWORK to findViewById(R.id.tabSetNetwork),
            SettingsTab.LOGS to findViewById(R.id.tabSetLogs)
        )
        settingsPanels = mapOf(
            SettingsTab.SUBS to findViewById(R.id.setPanelSubs),
            SettingsTab.ROUTING to findViewById(R.id.setPanelRouting),
            SettingsTab.APPS to findViewById(R.id.setPanelApps),
            SettingsTab.NETWORK to findViewById(R.id.setPanelNetwork),
            SettingsTab.LOGS to findViewById(R.id.setPanelLogs)
        )
        settingsTabButtons.forEach { (tab, btn) ->
            btn.setOnClickListener { switchSettingsTab(tab) }
            btn.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && currentSettingsTab != tab) {
                    switchSettingsTab(tab)
                }
            }
        }
    }

    private fun initAdapters() {
        serverAdapter = ServerAdapter(
            onClick = { server ->
                val settings = AppStore.loadSettings(this)
                val alreadySelected = settings.selectedServerId == server.id
                AppStore.updateSettings(this) { it.copy(selectedServerId = server.id) }
                lastExitIpSummary = null
                refreshUi()
                val vpn = AppStore.loadVpnStatus(this)
                when {
                    vpn.connected -> {
                        requestVpnAction("reload")
                        toast("Переключение: ${server.name}")
                    }
                    alreadySelected -> {
                        requestVpnAction("start")
                    }
                    else -> {
                        toast("Выбран: ${server.name}")
                    }
                }
            },
            onLongClick = { server -> openServerActions(server) }
        )
        findViewById<RecyclerView>(R.id.rvServers).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = serverAdapter
        }

        subAdapter = SubscriptionAdapter(
            onClick = { sub ->
                TvDialogs.showSubscriptionActionsDialog(
                    context = this,
                    sub = sub,
                    onUpdate = {
                        toast("Обновление «${sub.name}»...")
                        lifecycleScope.launch {
                            val res = SubscriptionManager.addOrUpdateSubscription(this@MainActivity, sub.url, sub.name, sub.id)
                            res.fold(
                                onSuccess = { toast("Обновлено: ${it.serverCount} серв.") },
                                onFailure = { toast("Ошибка: ${it.message}") }
                            )
                            refreshUi()
                        }
                    },
                    onEdit = {
                        TvDialogs.showAddSubscriptionDialog(this, sub) { newUrl, newName ->
                            toast("Сохранение и обновление...")
                            lifecycleScope.launch {
                                val res = SubscriptionManager.addOrUpdateSubscription(
                                    this@MainActivity,
                                    newUrl,
                                    newName.ifBlank { null },
                                    sub.id
                                )
                                res.fold(
                                    onSuccess = { toast("Обновлено: ${it.serverCount} серв.") },
                                    onFailure = { toast("Ошибка: ${it.message}") }
                                )
                                refreshUi()
                            }
                        }
                    },
                    onToggleAutoUpdate = {
                        val enabled = SubscriptionManager.toggleSubscriptionAutoUpdate(this, sub.id)
                        refreshUi()
                        toast("Автообновление «${sub.name}»: ${if (enabled) "ВКЛ" else "ВЫКЛ"}")
                    },
                    onDelete = {
                        SubscriptionManager.deleteSubscription(this, sub.id)
                        refreshUi()
                        toast("Подписка «${sub.name}» удалена")
                    }
                )
            },
            onLongClick = { sub ->
                SubscriptionManager.deleteSubscription(this, sub.id)
                refreshUi()
                toast("Подписка «${sub.name}» удалена")
            }
        )
        findViewById<RecyclerView>(R.id.rvSubs).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = subAdapter
        }

        ruleAdapter = RoutingRuleAdapter { rule ->
            TvDialogs.showRuleActionsDialog(
                context = this,
                rule = rule,
                onToggle = {
                    val list = AppStore.loadRoutingRules(this).map {
                        if (it.id == rule.id) it.copy(enabled = !it.enabled) else it
                    }
                    AppStore.saveRoutingRules(this, list)
                    refreshUi()
                    reloadIfConnected()
                },
                onEdit = {
                    TvDialogs.showEditRuleDialog(this, rule) { updatedRule ->
                        val list = AppStore.loadRoutingRules(this).map {
                            if (it.id == updatedRule.id) updatedRule else it
                        }
                        AppStore.saveRoutingRules(this, list)
                        refreshUi()
                        reloadIfConnected()
                    }
                },
                onMoveUp = { moveRule(rule.id, -1) },
                onMoveDown = { moveRule(rule.id, +1) },
                onDelete = {
                    val list = AppStore.loadRoutingRules(this).filterNot { it.id == rule.id }
                    AppStore.saveRoutingRules(this, list)
                    refreshUi()
                    reloadIfConnected()
                }
            )
        }
        findViewById<RecyclerView>(R.id.rvRules).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = ruleAdapter
        }

        appAdapter = AppSplitAdapter(lifecycleScope) { app ->
            AppStore.updateSettings(this) { s ->
                val set = s.perAppPackages.toMutableSet()
                if (!set.add(app.packageName)) set.remove(app.packageName)
                s.copy(perAppPackages = set)
            }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<RecyclerView>(R.id.rvApps).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = appAdapter
        }
    }

    private fun bindActions() {
        // HOME
        findViewById<View>(R.id.btnPower).setOnClickListener {
            val vpn = AppStore.loadVpnStatus(this)
            if (vpn.connected || vpn.connecting) {
                lastExitIpSummary = null
                requestVpnAction("stop")
            } else {
                requestVpnAction("start")
            }
        }
        findViewById<View>(R.id.btnPingMode).setOnClickListener { cyclePingMode() }
        findViewById<View>(R.id.btnPingRun).setOnClickListener { togglePingAll() }
        findViewById<View>(R.id.btnOpenSubs).setOnClickListener { showSettings(SettingsTab.SUBS) }
        findViewById<View>(R.id.btnOpenSettings).setOnClickListener { showSettings(SettingsTab.ROUTING) }
        findViewById<View>(R.id.btnHomeUpdateSubs).setOnClickListener { updateAllSubscriptions() }
        findViewById<View>(R.id.btnSortPing).setOnClickListener { sortServersByPing() }
        findViewById<View>(R.id.btnCheckExitIp).setOnClickListener { runExitIpCheck() }
        findViewById<View>(R.id.btnSearchServers).setOnClickListener {
            if (serverSearchQuery.isNotEmpty()) {
                serverSearchQuery = ""
                refreshUi()
                toast("Фильтр поиска сброшен")
            } else {
                TvDialogs.showTextSettingDialog(
                    context = this,
                    title = "Поиск серверов",
                    hint = "Имя, адрес или протокол (VLESS, WS, Reality...)",
                    currentValue = serverSearchQuery
                ) { q ->
                    serverSearchQuery = q.trim()
                    refreshUi()
                }
            }
        }
        findViewById<View>(R.id.btnSubFilter).setOnClickListener { cycleSubscriptionFilter() }
        findViewById<View>(R.id.btnHideDead).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(hideDeadServers = !it.hideDeadServers) }
            refreshUi()
        }

        // SETTINGS header & on-demand Web UI
        findViewById<View>(R.id.btnSettingsBack).setOnClickListener { showHome() }
        findViewById<View>(R.id.btnToggleWebServer).setOnClickListener {
            if (webServer?.isRunning == true) stopLanWebServer()
            else startLanWebServer()
        }

        // Manual input on TV for Subscriptions & Raw Links/JSON
        findViewById<View>(R.id.btnManualAddSub).setOnClickListener {
            TvDialogs.showAddSubscriptionDialog(this) { url, name ->
                toast("Загрузка подписки...")
                lifecycleScope.launch {
                    val res = SubscriptionManager.addOrUpdateSubscription(
                        this@MainActivity,
                        url,
                        name.ifBlank { null }
                    )
                    res.fold(
                        onSuccess = { toast("Добавлено: ${it.subscription.name} (${it.serverCount} серв.)") },
                        onFailure = { toast("Ошибка: ${it.message}") }
                    )
                    refreshUi()
                }
            }
        }
        findViewById<View>(R.id.btnManualImportRaw).setOnClickListener {
            TvDialogs.showImportRawDialog(this) { text ->
                val res = SubscriptionManager.importRawLinksOrJson(this, text)
                res.fold(
                    onSuccess = { toast("Импортировано серверов: $it") },
                    onFailure = { toast("Ошибка: ${it.message}") }
                )
                refreshUi()
            }
        }
        findViewById<View>(R.id.btnRefreshAllSubs).setOnClickListener { updateAllSubscriptions() }
        findViewById<View>(R.id.btnSubsAutoUpdate).setOnClickListener { openSubUpdateIntervalPicker() }

        // Routing (clean default route + Bypass LAN + custom rules)
        findViewById<View>(R.id.btnRouteDefaultVpn).setOnClickListener { setRoutingPreset(RoutingPreset.GLOBAL) }
        findViewById<View>(R.id.btnRouteDefaultDirect).setOnClickListener { setRoutingPreset(RoutingPreset.DIRECT_DEFAULT) }
        findViewById<View>(R.id.btnRoutingBypassLan).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(bypassLan = !it.bypassLan) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnAddRuleManual).setOnClickListener {
            TvDialogs.showEditRuleDialog(this) { newRule ->
                val list = AppStore.loadRoutingRules(this).toMutableList()
                list.add(0, newRule)
                AppStore.saveRoutingRules(this, list)
                refreshUi()
                reloadIfConnected()
                toast("Правило добавлено")
            }
        }
        findViewById<View>(R.id.btnAddRulePreset).setOnClickListener {
            TvDialogs.showQuickRulePresetsDialog(this) { rule ->
                val list = AppStore.loadRoutingRules(this).toMutableList()
                list.add(0, rule)
                AppStore.saveRoutingRules(this, list)
                refreshUi()
                reloadIfConnected()
                toast("Добавлено: ${rule.name}")
            }
        }
        findViewById<View>(R.id.btnTestDomain).setOnClickListener {
            TvDialogs.showDomainTestDialog(this, AppStore.loadSettings(this), AppStore.loadRoutingRules(this))
        }
        findViewById<View>(R.id.btnDomainStrategy).setOnClickListener {
            val cycle = listOf("IPIfNonMatch", "AsIs", "IPOnDemand")
            AppStore.updateSettings(this) { s ->
                val next = cycle[(cycle.indexOf(s.domainStrategy) + 1) % cycle.size]
                s.copy(domainStrategy = next)
            }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnUpdateGeo).setOnClickListener {
            val s = AppStore.loadSettings(this)
            TvDialogs.showGeoSourceDialog(this, s.geoipUrl, s.geositeUrl) { newIpUrl, newSiteUrl ->
                AppStore.updateSettings(this) { it.copy(geoipUrl = newIpUrl, geositeUrl = newSiteUrl) }
                toast("Загрузка geoip.dat и geosite.dat...")
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = GeoAssetManager.updateGeoAssets(this@MainActivity, newIpUrl, newSiteUrl)
                    withContext(Dispatchers.Main) {
                        res.fold(
                            onSuccess = { toast(it) },
                            onFailure = { toast("Ошибка Geo: ${it.message}") }
                        )
                        refreshUi()
                    }
                }
            }
        }

        // Apps split-tunneling (universal tools)
        findViewById<View>(R.id.btnAppsAll).setOnClickListener { setPerAppMode(PerAppMode.ALL) }
        findViewById<View>(R.id.btnAppsBypass).setOnClickListener { setPerAppMode(PerAppMode.BYPASS) }
        findViewById<View>(R.id.btnAppsOnly).setOnClickListener { setPerAppMode(PerAppMode.PROXY_ONLY) }
        findViewById<View>(R.id.btnAppsSearch).setOnClickListener {
            if (appSearchQuery.isNotEmpty()) {
                appSearchQuery = ""
                refreshUi()
                toast("Поиск сброшен")
            } else {
                TvDialogs.showTextSettingDialog(
                    context = this,
                    title = "Поиск приложения",
                    hint = "Название или имя пакета...",
                    currentValue = appSearchQuery
                ) { q ->
                    appSearchQuery = q.trim()
                    refreshUi()
                }
            }
        }
        findViewById<View>(R.id.btnAppsClear).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(perAppPackages = emptySet()) }
            refreshUi()
            reloadIfConnected()
            toast("Выбор приложений очищен")
        }
        findViewById<View>(R.id.btnAppsShowSystem).setOnClickListener {
            includeSystemApps = !includeSystemApps
            loadInstalledAppsAsync()
        }

        // Network & Xray settings (full TV control + manual inputs!)
        findViewById<View>(R.id.btnSetPingMode).setOnClickListener { cyclePingMode() }
        findViewById<View>(R.id.btnSetPingUrl).setOnClickListener {
            val cur = AppStore.loadSettings(this).pingTestUrl
            TvDialogs.showTextSettingDialog(
                context = this,
                title = "URL проверки задержки",
                hint = "https://www.gstatic.com/generate_204",
                currentValue = cur,
                presets = listOf(
                    "Google 204 (gstatic.com)" to "https://www.gstatic.com/generate_204",
                    "Cloudflare 204 (cp.cloudflare.com)" to "https://cp.cloudflare.com/generate_204",
                    "Google.com 204" to "https://www.google.com/generate_204"
                )
            ) { v ->
                if (v.startsWith("http://", true) || v.startsWith("https://", true)) {
                    AppStore.updateSettings(this) { it.copy(pingTestUrl = v) }
                    refreshUi()
                } else {
                    toast("URL должен начинаться с http:// или https://")
                }
            }
        }
        findViewById<View>(R.id.btnSetHwid).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(sendHwid = !it.sendHwid) }
            refreshUi()
        }
        findViewById<View>(R.id.btnSetCustomHwid).setOnClickListener {
            val s = AppStore.loadSettings(this)
            val autoHwid = Formatters.getDeviceHwid(this, "")
            TvDialogs.showTextSettingDialog(
                context = this,
                title = "HWID устройства",
                hint = "Оставьте пустым для авто ($autoHwid)",
                currentValue = s.customHwid,
                presets = listOf(
                    "Автоматический ($autoHwid)" to ""
                )
            ) { v ->
                AppStore.updateSettings(this) { it.copy(customHwid = v.take(36)) }
                refreshUi()
            }
        }
        findViewById<View>(R.id.btnSetRemoteDns).setOnClickListener {
            val cur = AppStore.loadSettings(this).remoteDns
            TvDialogs.showTextSettingDialog(
                context = this,
                title = "Удалённый DNS (через VPN)",
                hint = "1.1.1.1",
                currentValue = cur,
                presets = listOf(
                    "Cloudflare (1.1.1.1)" to "1.1.1.1",
                    "Google (8.8.8.8)" to "8.8.8.8",
                    "Quad9 (9.9.9.9)" to "9.9.9.9",
                    "AdGuard (94.140.14.14)" to "94.140.14.14"
                )
            ) { v ->
                if (v.isNotBlank()) {
                    AppStore.updateSettings(this) { it.copy(remoteDns = v) }
                    refreshUi()
                    reloadIfConnected()
                }
            }
        }
        findViewById<View>(R.id.btnSetDomesticDns).setOnClickListener {
            val cur = AppStore.loadSettings(this).domesticDns
            TvDialogs.showTextSettingDialog(
                context = this,
                title = "Прямой DNS (для Direct-правил)",
                hint = "77.88.8.8",
                currentValue = cur,
                presets = listOf(
                    "Яндекс DNS (77.88.8.8)" to "77.88.8.8",
                    "Cloudflare (1.1.1.1)" to "1.1.1.1",
                    "Google (8.8.8.8)" to "8.8.8.8",
                    "Quad9 (9.9.9.9)" to "9.9.9.9",
                    "AdGuard (94.140.14.14)" to "94.140.14.14"
                )
            ) { v ->
                if (v.isNotBlank()) {
                    AppStore.updateSettings(this) { it.copy(domesticDns = v) }
                    refreshUi()
                    reloadIfConnected()
                }
            }
        }
        findViewById<View>(R.id.btnSetFakeDns).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(enableFakeDns = !it.enableFakeDns) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetMux).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(enableMux = !it.enableMux) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetKillSwitch).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(killSwitch = !it.killSwitch) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetFragment).setOnClickListener {
            val presets = listOf(
                "Выключена" to "off",
                "Мягкая (tlshello, 10-20, 10-20)" to "tlshello|10-20|10-20",
                "Агрессивная (1-3, 5-10, 10-20)" to "1-3|5-10|10-20",
                "Длинная (tlshello, 50-100, 10-20)" to "tlshello|50-100|10-20"
            )
            TvDialogs.showTextSettingDialog(
                context = this,
                title = "TLS-фрагментация (обход DPI)",
                hint = "packets|length|interval",
                currentValue = AppStore.loadSettings(this).let { "${it.fragmentPackets}|${it.fragmentLength}|${it.fragmentInterval}" },
                presets = presets
            ) { v ->
                if (v == "off" || v.isBlank()) {
                    AppStore.updateSettings(this) { it.copy(enableFragment = false) }
                } else {
                    val parts = v.split("|")
                    AppStore.updateSettings(this) {
                        it.copy(
                            enableFragment = true,
                            fragmentPackets = parts.getOrElse(0) { "tlshello" },
                            fragmentLength = parts.getOrElse(1) { "10-20" },
                            fragmentInterval = parts.getOrElse(2) { "10-20" }
                        )
                    }
                }
                refreshUi()
                reloadIfConnected()
            }
        }
        findViewById<View>(R.id.btnSetMtu).setOnClickListener {
            val cycle = listOf(1500, 1420, 1280, 9000)
            AppStore.updateSettings(this) { s ->
                val next = cycle[(cycle.indexOf(s.mtu) + 1) % cycle.size]
                s.copy(mtu = next)
            }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetIpv6).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(enableIpv6 = !it.enableIpv6) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetInsecure).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(allowInsecureTls = !it.allowInsecureTls) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetSniffing).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(enableSniffing = !it.enableSniffing) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetAutoBoot).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(autoConnectOnBoot = !it.autoConnectOnBoot) }
            refreshUi()
        }
        findViewById<View>(R.id.btnSetWakeRecovery).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(wakeRecovery = !it.wakeRecovery) }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetLogLevel).setOnClickListener {
            val levels = listOf("warning", "info", "error", "none")
            AppStore.updateSettings(this) { s ->
                val next = levels[(levels.indexOf(s.logLevel) + 1) % levels.size]
                s.copy(logLevel = next)
            }
            refreshUi()
            reloadIfConnected()
        }
        findViewById<View>(R.id.btnSetSubUpdateInterval).setOnClickListener { openSubUpdateIntervalPicker() }
        findViewById<View>(R.id.btnSetLanSocks).setOnClickListener {
            AppStore.updateSettings(this) { it.copy(allowLanSocks = !it.allowLanSocks) }
            refreshUi()
            reloadIfConnected()
        }

        // Logs
        findViewById<View>(R.id.btnLogFilterAll).setOnClickListener { setLogFilter("all") }
        findViewById<View>(R.id.btnLogFilterRoutes).setOnClickListener { setLogFilter("routes") }
        findViewById<View>(R.id.btnLogFilterErrors).setOnClickListener { setLogFilter("errors") }
        findViewById<View>(R.id.btnLogsExitIp).setOnClickListener { runExitIpCheck() }
        findViewById<View>(R.id.btnRefreshLogs).setOnClickListener { loadLogsAsync() }
        findViewById<View>(R.id.btnClearLogs).setOnClickListener {
            AppStore.clearLogs(this)
            findViewById<TextView>(R.id.tvLogs).text = "Логи очищены."
        }
    }

    private fun openServerActions(server: ServerProfile) {
        val mode = AppStore.loadSettings(this).pingMode
        TvDialogs.showServerActionsDialog(
            context = this,
            server = server,
            pingModeLabel = mode.shortLabel,
            onConnect = {
                AppStore.updateSettings(this) { it.copy(selectedServerId = server.id) }
                lastExitIpSummary = null
                refreshUi()
                requestVpnAction(if (AppStore.loadVpnStatus(this).connected) "reload" else "start")
            },
            onTogglePin = {
                val updated = AppStore.loadServers(this).map {
                    if (it.id == server.id) it.copy(pinned = !it.pinned) else it
                }
                AppStore.saveServers(this, updated)
                refreshUi()
                toast(if (!server.pinned) "Закреплён: ${server.name}" else "Откреплён: ${server.name}")
            },
            onTestSingle = {
                toast("Проверка ${server.name} (${mode.shortLabel})...")
                lifecycleScope.launch {
                    val (ms, err) = SubscriptionManager.pingSingleServer(this@MainActivity, server, mode)
                    refreshUi()
                    if (ms > 0) toast("${server.name}: $ms мс (${mode.shortLabel})")
                    else toast("${server.name}: недоступен (${err ?: "timeout"})")
                }
            },
            onShareQr = { TvDialogs.showServerQrDialog(this, server) },
            onInspect = {
                TvDialogs.showServerDetailsDialog(
                    this,
                    server,
                    AppStore.loadSettings(this),
                    AppStore.loadRoutingRules(this)
                )
            },
            onDelete = {
                SubscriptionManager.deleteServer(this, server.id)
                refreshUi()
                toast("Удалён: ${server.name}")
            }
        )
    }

    private fun setLogFilter(filter: String) {
        logFilter = filter
        updateLogFilterButtons()
        loadLogsAsync()
    }

    private fun updateLogFilterButtons() {
        findViewById<View>(R.id.btnLogFilterAll).isSelected = logFilter == "all"
        findViewById<View>(R.id.btnLogFilterRoutes).isSelected = logFilter == "routes"
        findViewById<View>(R.id.btnLogFilterErrors).isSelected = logFilter == "errors"
    }

    private fun loadLogsAsync() {
        updateLogFilterButtons()
        lifecycleScope.launch(Dispatchers.IO) {
            val text = AppStore.readLiveLogs(this@MainActivity, logFilter, 160)
            withContext(Dispatchers.Main) {
                val tv = findViewById<TextView>(R.id.tvLogs)
                tv.text = text
                val scroll = findViewById<android.widget.ScrollView>(R.id.scrollLogs)
                // Use scrollTo instead of fullScroll so scrolling never steals D-pad focus from the rail/tabs
                scroll.post { scroll.scrollTo(0, tv.bottom) }
            }
        }
    }

    private fun showHome() {
        inSettings = false
        stopLanWebServer(silent = true)
        viewSettings.visibility = View.GONE
        viewHome.visibility = View.VISIBLE
        findViewById<View>(R.id.btnPower).requestFocus()
        refreshUi()
    }

    private fun showSettings(tab: SettingsTab) {
        inSettings = true
        viewHome.visibility = View.GONE
        viewSettings.visibility = View.VISIBLE
        switchSettingsTab(tab)
        settingsTabButtons[tab]?.requestFocus()
    }

    private fun switchSettingsTab(tab: SettingsTab) {
        currentSettingsTab = tab
        settingsTabButtons.forEach { (t, btn) -> btn.isSelected = (t == tab) }
        settingsPanels.forEach { (t, view) -> view.visibility = if (t == tab) View.VISIBLE else View.GONE }

        if (tab == SettingsTab.APPS && installedAppsCache.isEmpty()) {
            loadInstalledAppsAsync()
        } else if (tab == SettingsTab.LOGS) {
            loadLogsAsync()
        }
        refreshUi()
    }

    private fun loadInstalledAppsAsync() {
        lifecycleScope.launch(Dispatchers.IO) {
            installedAppsCache = Formatters.getInstalledApps(this@MainActivity, includeSystemApps)
            withContext(Dispatchers.Main) { refreshUi() }
        }
    }

    private fun startLanWebServer() {
        val port = AppStore.loadSettings(this).webUiPort
        webServer?.stop()
        val server = LanWebServer(
            context = applicationContext,
            port = port,
            onVpnCommand = { action -> runOnUiThread { requestVpnAction(action) } },
            onDataChanged = { runOnUiThread { refreshUi() } }
        )
        if (server.start()) {
            webServer = server
            val ip = Formatters.getLocalLanIp()
            val url = "http://$ip:$port"
            findViewById<TextView>(R.id.tvQrUrl).text = url
            lifecycleScope.launch(Dispatchers.Default) {
                val bmp = QrGenerator.generate(url, 380)
                if (bmp != null) {
                    withContext(Dispatchers.Main) {
                        findViewById<ImageView>(R.id.ivQrCode).setImageBitmap(bmp)
                    }
                }
            }
            toast("Веб-панель запущена: $url")
        } else {
            toast("Не удалось запустить веб-панель на порту $port")
        }
        refreshUi()
    }

    private fun stopLanWebServer(silent: Boolean = false) {
        val wasRunning = webServer?.isRunning == true
        webServer?.stop()
        webServer = null
        if (wasRunning && !silent) {
            AppStore.appendLog(this, "WEB", "Веб-интерфейс остановлен")
            toast("Веб-панель остановлена")
        }
        if (::viewSettings.isInitialized) refreshUi()
    }

    private fun moveRule(ruleId: String, delta: Int) {
        val list = AppStore.loadRoutingRules(this).toMutableList()
        val idx = list.indexOfFirst { it.id == ruleId }
        val target = idx + delta
        if (idx >= 0 && target in list.indices) {
            val item = list.removeAt(idx)
            list.add(target, item)
            AppStore.saveRoutingRules(this, list)
            refreshUi()
            reloadIfConnected()
        }
    }

    private fun cycleSubscriptionFilter() {
        val subs = AppStore.loadSubscriptions(this)
        val ids = listOf<String?>(null) + subs.map { it.id }
        AppStore.updateSettings(this) { s ->
            val nextIdx = (ids.indexOf(s.activeSubFilterId) + 1) % ids.size
            s.copy(activeSubFilterId = ids[nextIdx])
        }
        refreshUi()
    }

    private fun cyclePingMode() {
        stopActivePingScan(silent = true)
        val modes = PingMode.entries
        val updated = AppStore.updateSettings(this) { s ->
            val next = modes[(modes.indexOf(s.pingMode) + 1) % modes.size]
            s.copy(pingMode = next)
        }
        refreshUi()
        toast("Проверка: ${updated.pingMode.titleRu}")
    }

    private fun stopActivePingScan(silent: Boolean = false) {
        val wasRunning = pingJob != null
        activePingSessionId.incrementAndGet()
        if (livePingOverrides.isNotEmpty()) {
            val snapshot = livePingOverrides.toMap()
            val merged = AppStore.loadServers(this).map { s ->
                val ms = snapshot[s.id]
                if (ms != null) s.copy(pingMs = ms) else s
            }
            AppStore.saveServers(this, merged)
        }
        SubscriptionManager.cancelActivePingScan()
        pingJob?.cancel()
        pingJob = null
        livePingOverrides.clear()
        if (::viewHome.isInitialized) {
            findViewById<TextView>(R.id.btnPingRun).text = "Проверить"
        }
        if (wasRunning && !silent) {
            toast("Проверка остановлена")
            refreshUi()
        }
    }

    private fun togglePingAll() {
        if (pingJob != null) {
            stopActivePingScan(silent = false)
            return
        }
        val settings = AppStore.loadSettings(this)
        val subFilter = settings.activeSubFilterId
        val targets = AppStore.loadServers(this).filter { subFilter == null || it.subId == subFilter }
        if (targets.isEmpty()) {
            toast("Нет серверов для проверки")
            return
        }
        val mode = settings.pingMode
        val mySession = activePingSessionId.incrementAndGet()
        livePingOverrides.clear()
        findViewById<TextView>(R.id.btnPingRun).text = "Стоп (0/${targets.size})"
        toast("Запуск проверки (${mode.shortLabel})...")

        var lastUiTick = 0L
        pingJob = lifecycleScope.launch {
            try {
                val updated = SubscriptionManager.pingAllServers(
                    context = this@MainActivity,
                    modeOverride = mode,
                    subFilterId = subFilter
                ) { done, total, serverId, pingMs ->
                    if (activePingSessionId.get() != mySession) return@pingAllServers
                    livePingOverrides[serverId] = pingMs
                    val now = System.currentTimeMillis()
                    if (now - lastUiTick >= 220L || done == total) {
                        lastUiTick = now
                        runOnUiThread {
                            if (activePingSessionId.get() != mySession) return@runOnUiThread
                            findViewById<TextView>(R.id.btnPingRun).text = "Стоп ($done/$total)"
                            refreshServerListOnly()
                        }
                    }
                }
                if (activePingSessionId.get() == mySession) {
                    val alive = updated.filter { subFilter == null || it.subId == subFilter }.count { it.pingMs > 0 }
                    toast("${mode.shortLabel}: доступно $alive из ${targets.size}")
                }
            } finally {
                if (activePingSessionId.get() == mySession) {
                    pingJob = null
                    livePingOverrides.clear()
                    findViewById<TextView>(R.id.btnPingRun).text = "Проверить"
                    refreshUi()
                }
            }
        }
    }

    private fun openSubUpdateIntervalPicker() {
        val curHours = AppStore.loadSettings(this).effectiveSubUpdateIntervalHours()
        TvDialogs.showSubUpdateIntervalDialog(this, curHours) { hours ->
            AppStore.updateSettings(this) {
                it.copy(
                    subUpdateIntervalHours = hours,
                    autoUpdateSubsOnStart = hours != 0
                )
            }
            refreshUi()
            toast("Автообновление: ${formatSubUpdateInterval(hours)}")
        }
    }

    private fun runExitIpCheck() {
        toast("Проверка выходного IP через туннель...")
        lifecycleScope.launch {
            val res = SubscriptionManager.checkLiveTunnelIp(this@MainActivity)
            res.fold(
                onSuccess = { info ->
                    val loc = listOf(info.country, info.city).filter { it.isNotBlank() }.joinToString(", ")
                    lastExitIpSummary = "${info.ip} ($loc) · ${info.delayMs} мс"
                    AppStore.appendLog(this@MainActivity, "IP", "Выходной IP: $lastExitIpSummary")
                    toast("IP: $lastExitIpSummary")
                },
                onFailure = {
                    lastExitIpSummary = null
                    AppStore.appendLog(this@MainActivity, "IP", "Ошибка проверки IP: ${it.message}")
                    toast("Ошибка проверки IP: ${it.message}")
                }
            )
            refreshUi()
            if (inSettings && currentSettingsTab == SettingsTab.LOGS) loadLogsAsync()
        }
    }

    private fun sortServersByPing() {
        val sorted = AppStore.loadServers(this).sortedWith(
            compareBy<ServerProfile> {
                if (it.pingMs > 0) 0 else 1
            }.thenBy {
                if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
            }
        )
        AppStore.saveServers(this, sorted)
        refreshUi()
        toast("Отсортировано по задержке")
    }

    private fun requestVpnAction(action: String) {
        if (action == "stop") {
            executeVpnCommand("stop")
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingVpnStartAction = action
            vpnConsentLauncher.launch(prepareIntent)
        } else {
            executeVpnCommand(action)
        }
    }

    private fun executeVpnCommand(action: String) {
        when (action) {
            "stop" -> XrayVpnService.stop(this)
            "reload" -> XrayVpnService.reload(this)
            "toggle" -> {
                if (AppStore.loadVpnStatus(this).connected) XrayVpnService.stop(this)
                else XrayVpnService.start(this)
            }
            else -> XrayVpnService.start(this)
        }
    }

    private fun reloadIfConnected() {
        if (AppStore.loadVpnStatus(this).connected) {
            requestVpnAction("reload")
        }
    }

    private fun setRoutingPreset(preset: RoutingPreset) {
        AppStore.updateSettings(this) { it.copy(routingPreset = preset) }
        refreshUi()
        reloadIfConnected()
        toast("Режим: ${preset.titleRu}")
    }

    private fun setPerAppMode(mode: PerAppMode) {
        AppStore.updateSettings(this) { it.copy(perAppMode = mode) }
        refreshUi()
        reloadIfConnected()
    }

    private fun updateAllSubscriptions() {
        stopActivePingScan(silent = true)
        val subs = AppStore.loadSubscriptions(this)
        if (subs.isEmpty()) {
            toast("Подписок нет — откройте «Подписки»")
            return
        }
        toast("Обновление подписок (${subs.size})...")
        lifecycleScope.launch {
            var total = 0
            var lastErr: String? = null
            for (sub in subs) {
                val res = SubscriptionManager.addOrUpdateSubscription(this@MainActivity, sub.url, sub.name, sub.id)
                res.fold(
                    onSuccess = { total += it.serverCount },
                    onFailure = { lastErr = it.message }
                )
            }
            refreshUi()
            if (lastErr != null && total == 0) toast("Ошибка: $lastErr")
            else toast("Обновлено (серверов: $total)")
        }
    }

    private fun getDisplayedServers(all: List<ServerProfile>): List<ServerProfile> {
        val settings = AppStore.loadSettings(this)
        val q = serverSearchQuery.lowercase()
        return all.asSequence()
            .map { s -> livePingOverrides[s.id]?.let { s.copy(pingMs = it) } ?: s }
            .filter { settings.activeSubFilterId == null || it.subId == settings.activeSubFilterId }
            .filter { !settings.hideDeadServers || it.pingMs > 0 }
            .filter {
                q.isEmpty() ||
                    it.name.lowercase().contains(q) ||
                    it.address.lowercase().contains(q) ||
                    it.badge.lowercase().contains(q)
            }
            .sortedByDescending { it.pinned }
            .toList()
    }

    private fun refreshServerListOnly() {
        val settings = AppStore.loadSettings(this)
        val shown = getDisplayedServers(AppStore.loadServers(this))
        findViewById<TextView>(R.id.tvServersTitle).text = "Серверы (${shown.size})"
        serverAdapter.submit(shown, settings.selectedServerId)
    }

    /**
     * Ultra-lightweight 1s HUD update: updates only speed & uptime TextViews with zero disk I/O
     * and zero RecyclerView rebinds, keeping UI CPU near 0% and preserving D-pad focus.
     */
    private fun refreshVpnLiveHudOnly(vpn: com.xraytv.android.model.VpnStatusSnapshot) {
        if (inSettings) return
        findViewById<TextView>(R.id.tvLiveStats).text =
            "↓ ${Formatters.formatSpeed(vpn.rxSpeedBps)}   ↑ ${Formatters.formatSpeed(vpn.txSpeedBps)}"
        findViewById<TextView>(R.id.tvSessionMeta).text = if (vpn.connected && vpn.connectedSince > 0) {
            val dur = Formatters.formatDuration(System.currentTimeMillis() - vpn.connectedSince)
            "$dur  ·  ↓ ${Formatters.formatBytes(vpn.totalRxBytes)}  ↑ ${Formatters.formatBytes(vpn.totalTxBytes)}"
        } else ""
    }

    private fun refreshUi(vpnOverride: com.xraytv.android.model.VpnStatusSnapshot? = null) {
        val vpn = vpnOverride ?: AppStore.loadVpnStatus(this)
        lastVpnStructuralKey = "${vpn.connected}|${vpn.connecting}|${vpn.serverId}|${vpn.lastError}"
        val settings = AppStore.loadSettings(this)
        val allServers = AppStore.loadServers(this)
        val subs = AppStore.loadSubscriptions(this)
        val rules = AppStore.loadRoutingRules(this)
        val activeServer = allServers.firstOrNull { it.id == settings.selectedServerId } ?: allServers.firstOrNull()
        val hwid = Formatters.getDeviceHwid(this, settings.customHwid)
        val webOn = webServer?.isRunning == true

        // Top bar
        val routingMode = settings.effectiveRoutingMode()
        findViewById<TextView>(R.id.tvTopPreset).text =
            routingMode.titleRu + if (settings.bypassLan) " · LAN напрямую" else ""
        findViewById<TextView>(R.id.btnPingMode).text = "Метод: ${settings.pingMode.shortLabel}"

        // Power button
        val powerBtn = findViewById<View>(R.id.btnPower)
        val powerIcon = findViewById<ImageView>(R.id.ivPowerIcon)
        val stateTv = findViewById<TextView>(R.id.tvConnectState)

        when {
            vpn.connected -> {
                powerBtn.setBackgroundResource(R.drawable.bg_power_on)
                powerIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_green))
                stateTv.text = "Подключено"
                stateTv.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            }
            vpn.connecting -> {
                powerBtn.setBackgroundResource(R.drawable.bg_power_connecting)
                powerIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_amber))
                stateTv.text = "Подключение..."
                stateTv.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            }
            else -> {
                powerBtn.setBackgroundResource(R.drawable.bg_power_off)
                powerIcon.setColorFilter(ContextCompat.getColor(this, R.color.text_primary))
                stateTv.text = "Отключено"
                stateTv.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }

        findViewById<TextView>(R.id.tvSelectedServer).text = activeServer?.let {
            it.name + if (it.pingMs > 0) "  (${it.pingMs} мс)" else ""
        } ?: "Сервер не выбран"

        findViewById<TextView>(R.id.tvLiveStats).text =
            "↓ ${Formatters.formatSpeed(vpn.rxSpeedBps)}   ↑ ${Formatters.formatSpeed(vpn.txSpeedBps)}"

        findViewById<TextView>(R.id.tvSessionMeta).text = if (vpn.connected && vpn.connectedSince > 0) {
            val dur = Formatters.formatDuration(System.currentTimeMillis() - vpn.connectedSince)
            "$dur  ·  ↓ ${Formatters.formatBytes(vpn.totalRxBytes)}  ↑ ${Formatters.formatBytes(vpn.totalTxBytes)}"
        } else ""

        val activeSub = activeServer?.subId?.let { sid -> subs.firstOrNull { it.id == sid } } ?: subs.firstOrNull()
        findViewById<TextView>(R.id.tvSubQuotaHome).text = if (activeSub != null) {
            val parts = mutableListOf<String>()
            if (activeSub.totalBytes > 0) {
                val used = activeSub.uploadBytes.coerceAtLeast(0) + activeSub.downloadBytes.coerceAtLeast(0)
                parts.add("${Formatters.formatBytes(used)} / ${Formatters.formatBytes(activeSub.totalBytes)}")
            }
            if (activeSub.expireTimestamp > 0) {
                parts.add(Formatters.formatExpiryWithDays(activeSub.expireTimestamp))
            }
            parts.joinToString(" · ")
        } else ""

        findViewById<View>(R.id.btnCheckExitIp).visibility = if (vpn.connected) View.VISIBLE else View.GONE
        val exitIpTv = findViewById<TextView>(R.id.tvExitIpInfo)
        if (vpn.connected && !lastExitIpSummary.isNullOrBlank()) {
            exitIpTv.text = lastExitIpSummary
            exitIpTv.visibility = View.VISIBLE
        } else {
            exitIpTv.visibility = View.GONE
        }

        val errView = findViewById<TextView>(R.id.tvHomeError)
        if (!vpn.lastError.isNullOrBlank() && !vpn.connected) {
            errView.text = vpn.lastError
            errView.visibility = View.VISIBLE
        } else {
            errView.visibility = View.GONE
        }

        // Home server list & filter chips
        findViewById<TextView>(R.id.btnSearchServers).text =
            if (serverSearchQuery.isNotEmpty()) "Поиск: $serverSearchQuery ×" else "Поиск"
        val filterBtn = findViewById<TextView>(R.id.btnSubFilter)
        val hasMultipleSources = subs.size > 1 || (subs.isNotEmpty() && allServers.any { it.subId == null })
        if (hasMultipleSources) {
            filterBtn.visibility = View.VISIBLE
            val activeFilterName = subs.firstOrNull { it.id == settings.activeSubFilterId }?.name ?: "Все"
            filterBtn.text = activeFilterName
        } else {
            filterBtn.visibility = View.GONE
            if (settings.activeSubFilterId != null) {
                AppStore.updateSettings(this) { it.copy(activeSubFilterId = null) }
            }
        }
        findViewById<TextView>(R.id.btnHideDead).text =
            if (settings.hideDeadServers) "Живые: ВКЛ" else "Живые"

        val shownServers = getDisplayedServers(allServers)
        findViewById<TextView>(R.id.tvServersTitle).text = "Серверы (${shownServers.size})"
        findViewById<View>(R.id.tvServersEmpty).visibility = if (shownServers.isEmpty()) View.VISIBLE else View.GONE
        serverAdapter.submit(shownServers, settings.selectedServerId)

        // On-demand Web Panel state
        val lanIp = Formatters.getLocalLanIp()
        val webUrl = "http://$lanIp:${settings.webUiPort}"
        findViewById<TextView>(R.id.tvSettingsWebBadge).text =
            if (webOn) "Веб-панель: $webUrl" else "Веб-панель: остановлена"
        findViewById<TextView>(R.id.tvWebStateLabel).apply {
            text = if (webOn) "Активна" else "Остановлена"
            setTextColor(ContextCompat.getColor(this@MainActivity, if (webOn) R.color.accent_green else R.color.text_secondary))
        }
        findViewById<TextView>(R.id.btnToggleWebServer).text =
            if (webOn) "Остановить веб-панель" else "Запустить веб-панель"
        findViewById<View>(R.id.ivQrCode).visibility = if (webOn) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tvQrUrl).visibility = if (webOn) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tvWebIdleHint).visibility = if (webOn) View.GONE else View.VISIBLE

        findViewById<TextView>(R.id.tvHwidPreview).text =
            if (settings.sendHwid) "HWID: ${hwid.take(18)}..." else "HWID: отключён"
        val subHours = settings.effectiveSubUpdateIntervalHours()
        findViewById<TextView>(R.id.btnSubsAutoUpdate).text =
            "Автообновление: ${formatSubUpdateShort(subHours)}"
        val counts = allServers.groupBy { it.subId ?: "" }.mapValues { it.value.size }
        findViewById<View>(R.id.tvSubsEmpty).visibility = if (subs.isEmpty()) View.VISIBLE else View.GONE
        subAdapter.submit(subs, counts)

        // Routing
        findViewById<View>(R.id.btnRouteDefaultVpn).isSelected = routingMode == RoutingPreset.GLOBAL
        findViewById<View>(R.id.btnRouteDefaultDirect).isSelected = routingMode == RoutingPreset.DIRECT_DEFAULT
        findViewById<TextView>(R.id.btnRoutingBypassLan).text =
            "Обход LAN: ${if (settings.bypassLan) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnDomainStrategy).text = "Стратегия: ${settings.domainStrategy}"
        val geo = GeoAssetManager.getInfo(this)
        findViewById<TextView>(R.id.tvGeoStatus).text =
            "Geo: geoip ${geo.geoipSizeKb} КБ · geosite ${geo.geositeSizeKb} КБ | Правил: ${rules.size} (приоритет сверху вниз; OK — меню)"
        ruleAdapter.submit(rules)

        // Apps
        findViewById<View>(R.id.btnAppsAll).isSelected = settings.perAppMode == PerAppMode.ALL
        findViewById<View>(R.id.btnAppsBypass).isSelected = settings.perAppMode == PerAppMode.BYPASS
        findViewById<View>(R.id.btnAppsOnly).isSelected = settings.perAppMode == PerAppMode.PROXY_ONLY
        findViewById<TextView>(R.id.btnAppsSearch).text =
            if (appSearchQuery.isNotEmpty()) "Поиск: $appSearchQuery ×" else "Поиск приложения"
        findViewById<TextView>(R.id.btnAppsClear).text =
            if (settings.perAppPackages.isNotEmpty()) "Сбросить (${settings.perAppPackages.size})" else "Сбросить выбор"
        findViewById<TextView>(R.id.btnAppsShowSystem).text =
            "Системные: ${if (includeSystemApps) "ВКЛ" else "ВЫКЛ"}"
        val aq = appSearchQuery.lowercase()
        val shownApps = if (aq.isEmpty()) installedAppsCache else installedAppsCache.filter {
            it.label.lowercase().contains(aq) || it.packageName.lowercase().contains(aq)
        }
        appAdapter.submit(shownApps, settings.perAppPackages)

        // Network & Xray settings
        findViewById<TextView>(R.id.btnSetPingMode).text =
            "Метод проверки серверов: ${settings.pingMode.titleRu}"
        findViewById<TextView>(R.id.btnSetPingUrl).text =
            "URL проверки задержки: ${settings.pingTestUrl}"
        findViewById<TextView>(R.id.btnSetHwid).text =
            "Передача HWID при загрузке подписки: ${if (settings.sendHwid) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetCustomHwid).apply {
            text = "HWID: $hwid${if (settings.customHwid.isNotBlank()) " (ручной)" else " (авто)"}"
            alpha = if (settings.sendHwid) 1f else 0.45f
        }
        findViewById<TextView>(R.id.btnSetRemoteDns).text =
            "Удалённый DNS (VPN): ${settings.remoteDns}"
        findViewById<TextView>(R.id.btnSetDomesticDns).text =
            "Прямой DNS (Direct): ${settings.domesticDns}"
        findViewById<TextView>(R.id.btnSetFakeDns).text =
            "FakeDNS (ускорение маршрутизации): ${if (settings.enableFakeDns) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetMux).text =
            "Mux (мультиплексирование): ${if (settings.enableMux) "ВКЛ (${settings.muxConcurrency})" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetKillSwitch).text =
            "Kill Switch (блокировка без туннеля): ${if (settings.killSwitch) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetFragment).text =
            "TLS-фрагментация (DPI): ${if (settings.enableFragment) "ВКЛ (${settings.fragmentPackets}, ${settings.fragmentLength})" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetMtu).text =
            "MTU туннеля: ${settings.mtu}"
        findViewById<TextView>(R.id.btnSetIpv6).text =
            "IPv6 в туннеле: ${if (settings.enableIpv6) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetInsecure).text =
            "Allow Insecure TLS: ${if (settings.allowInsecureTls) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetSniffing).text =
            "Sniffing доменов (http / tls / quic): ${if (settings.enableSniffing) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetAutoBoot).text =
            "Автоподключение при запуске ТВ: ${if (settings.autoConnectOnBoot) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetWakeRecovery).text =
            "Автовосстановление туннеля после сна ТВ: ${if (settings.wakeRecovery) "ВКЛ" else "ВЫКЛ"}"
        findViewById<TextView>(R.id.btnSetLogLevel).text =
            "Уровень логов Xray-core: ${settings.logLevel}"
        findViewById<TextView>(R.id.btnSetSubUpdateInterval).text =
            "Автообновление подписок: ${formatSubUpdateInterval(settings.effectiveSubUpdateIntervalHours())}"
        findViewById<TextView>(R.id.btnSetLanSocks).text =
            "Доступ к SOCKS5 в локальной сети (${settings.socksPort}): ${if (settings.allowLanSocks) "ВКЛ" else "ВЫКЛ"}"
    }

    private fun formatSubUpdateInterval(hours: Int): String = when (hours) {
        0 -> "Выкл"
        -1 -> "по заголовку подписки"
        1 -> "каждый час"
        72 -> "раз в 3 дня"
        168 -> "раз в 7 дней"
        else -> "каждые $hours ч"
    }

    private fun formatSubUpdateShort(hours: Int): String = when (hours) {
        0 -> "Выкл"
        -1 -> "сервер"
        72 -> "3 дн."
        168 -> "7 дн."
        else -> "$hours ч"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
