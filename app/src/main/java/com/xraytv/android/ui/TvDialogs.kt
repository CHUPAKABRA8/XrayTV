package com.xraytv.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.xraytv.android.R
import com.xraytv.android.core.RoutingMatcher
import com.xraytv.android.core.XrayConfigBuilder
import com.xraytv.android.model.AppSettings
import com.xraytv.android.model.RoutingRule
import com.xraytv.android.model.ServerProfile
import com.xraytv.android.model.Subscription
import com.xraytv.android.util.QrGenerator
import java.util.UUID

object TvDialogs {

    private fun readClipboard(context: Context): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
    }

    private fun styledEditText(
        context: Context,
        hint: String,
        initial: String = "",
        multiline: Boolean = false
    ): EditText {
        return EditText(context).apply {
            this.hint = hint
            setText(initial)
            setTextColor(Color.parseColor("#F3F5F8"))
            setHintTextColor(Color.parseColor("#6B7588"))
            setBackgroundColor(Color.parseColor("#141821"))
            setPadding(24, 18, 24, 18)
            textSize = 14f
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                maxLines = 6
            } else {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                isSingleLine = true
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }
    }

    private fun label(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor("#94A3B8"))
        textSize = 12f
        setPadding(4, 6, 4, 6)
    }

    fun showAddSubscriptionDialog(
        context: Context,
        existing: Subscription? = null,
        onSave: (url: String, name: String) -> Unit
    ) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }
        val etUrl = styledEditText(context, "https://example.com/sub/...", existing?.url.orEmpty())
        val etName = styledEditText(context, "Название (необязательно)", existing?.name.orEmpty())
        container.addView(label(context, "URL подписки (HWID передаётся автоматически):"))
        container.addView(etUrl)
        container.addView(label(context, "Название:"))
        container.addView(etName)

        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(if (existing == null) "Добавить подписку" else "Изменить подписку")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val url = etUrl.text.toString().trim()
                if (url.isNotEmpty()) onSave(url, etName.text.toString().trim())
                else Toast.makeText(context, "Введите URL подписки", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Из буфера") { _, _ ->
                val clip = readClipboard(context)
                if (clip.isNotEmpty()) {
                    onSave(clip, etName.text.toString().trim())
                } else {
                    Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showImportRawDialog(context: Context, onImport: (text: String) -> Unit) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }
        val et = styledEditText(
            context,
            "vless://... / vmess://... / trojan://... / ss://... / Xray JSON",
            multiline = true
        )
        container.addView(label(context, "Вставьте ссылку, base64 или сырой Xray JSON:"))
        container.addView(et)

        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Ручной импорт ссылки / JSON")
            .setView(container)
            .setPositiveButton("Импортировать") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) onImport(t)
                else Toast.makeText(context, "Поле пустое", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Из буфера") { _, _ ->
                val clip = readClipboard(context)
                if (clip.isNotEmpty()) onImport(clip)
                else Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showServerActionsDialog(
        context: Context,
        server: ServerProfile,
        pingModeLabel: String,
        onConnect: () -> Unit,
        onTogglePin: () -> Unit,
        onTestSingle: () -> Unit,
        onShareQr: () -> Unit,
        onInspect: () -> Unit,
        onDelete: () -> Unit
    ) {
        val items = arrayOf(
            "Подключиться к серверу",
            if (server.pinned) "Открепить из избранного" else "Закрепить вверху списка (★)",
            "Проверить сервер ($pingModeLabel)",
            "Поделиться сервером (QR-код)",
            "Параметры и Xray JSON",
            "Удалить сервер"
        )
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(server.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onConnect()
                    1 -> onTogglePin()
                    2 -> onTestSingle()
                    3 -> onShareQr()
                    4 -> onInspect()
                    5 -> onDelete()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    fun showServerQrDialog(context: Context, server: ServerProfile) {
        val payload = server.rawUri.ifBlank { server.rawJson.orEmpty() }
        if (payload.isBlank() || payload.length > 2200) {
            Toast.makeText(context, "Конфиг слишком большой для QR-кода", Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = QrGenerator.generate(payload, 440) ?: run {
            Toast.makeText(context, "Не удалось создать QR-код", Toast.LENGTH_SHORT).show()
            return
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(36, 28, 36, 20)
        }
        val iv = ImageView(context).apply {
            setImageBitmap(bmp)
            setBackgroundColor(Color.WHITE)
            setPadding(16, 16, 16, 16)
            layoutParams = LinearLayout.LayoutParams(420, 420)
        }
        val tv = TextView(context).apply {
            text = "${server.badge} · ${server.address}:${server.port}\nОтсканируйте телефоном для импорта сервера"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 18, 0, 0)
        }
        container.addView(iv)
        container.addView(tv)
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(server.name)
            .setView(container)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    fun showDomainTestDialog(context: Context, settings: AppSettings, rules: List<RoutingRule>) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }
        val et = styledEditText(context, "example.com, 192.168.1.1...")
        val tvRes = TextView(context).apply {
            text = "Введите домен или IPv4 и нажмите «Проверить»"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(4, 12, 4, 8)
        }
        container.addView(label(context, "Домен или IP для проверки маршрута:"))
        container.addView(et)
        container.addView(tvRes)

        val dlg = AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Тест правил маршрутизации")
            .setView(container)
            .setPositiveButton("Проверить", null)
            .setNegativeButton("Закрыть", null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val res = RoutingMatcher.testTarget(et.text.toString(), settings, rules)
            val color = when (res.outboundTag.lowercase()) {
                "direct" -> "#10B981"
                "block" -> "#EF4444"
                else -> "#38BDF8"
            }
            tvRes.setTextColor(Color.parseColor(color))
            tvRes.text = "[${res.outboundTag.uppercase()}] ${res.input}\n${res.matchedBy}"
        }
    }

    fun showGeoSourceDialog(
        context: Context,
        currentGeoIp: String,
        currentGeoSite: String,
        onSelect: (geoipUrl: String, geositeUrl: String) -> Unit
    ) {
        val items = arrayOf(
            "Обновить по текущим URL",
            "Компактные (v2fly geosite 2.4 МБ + Loyalsoldier geoip) — рекомендуется",
            "Loyalsoldier Full (geosite 12 МБ + geoip 16 МБ)",
            "runetfreedom (RU-база с ru-blocked, крупная ~100 МБ)",
            "Указать URL вручную..."
        )
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Источник Geo-баз (geoip.dat / geosite.dat)")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onSelect(currentGeoIp, currentGeoSite)
                    1 -> onSelect(
                        "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                        "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat"
                    )
                    2 -> onSelect(
                        "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                        "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"
                    )
                    3 -> onSelect(
                        "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geoip.dat",
                        "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geosite.dat"
                    )
                    4 -> {
                        val container = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(36, 20, 36, 10)
                        }
                        val etIp = styledEditText(context, "URL geoip.dat", currentGeoIp)
                        val etSite = styledEditText(context, "URL geosite.dat", currentGeoSite)
                        container.addView(label(context, "URL geoip.dat:"))
                        container.addView(etIp)
                        container.addView(label(context, "URL geosite.dat:"))
                        container.addView(etSite)
                        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                            .setTitle("Свои URL Geo-баз")
                            .setView(container)
                            .setPositiveButton("Скачать") { _, _ ->
                                val u1 = etIp.text.toString().trim()
                                val u2 = etSite.text.toString().trim()
                                if (u1.startsWith("http://", true) || u1.startsWith("https://", true)) {
                                    if (u2.startsWith("http://", true) || u2.startsWith("https://", true)) {
                                        onSelect(u1, u2)
                                    } else {
                                        Toast.makeText(context, "Некорректный URL geosite.dat", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "Некорректный URL geoip.dat", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("Отмена", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showServerDetailsDialog(
        context: Context,
        server: ServerProfile,
        settings: AppSettings,
        rules: List<RoutingRule>
    ) {
        val previewJson = runCatching {
            XrayConfigBuilder.buildVpnConfig(server, settings, rules)
        }.getOrElse { "Ошибка генерации JSON: ${it.message}" }

        val info = buildString {
            appendLine("Имя: ${server.name}")
            appendLine("Протокол: ${server.badge}")
            appendLine("Адрес: ${server.address}:${server.port}")
            appendLine("Транспорт: ${server.transport}  |  Безопасность: ${server.security}")
            appendLine("Пинг: ${if (server.pingMs > 0) "${server.pingMs} мс" else if (server.pingMs == -1L) "таймаут" else "не проверен"}")
            appendLine()
            appendLine("--- Xray-core v26 JSON ---")
            append(previewJson)
        }

        val tv = TextView(context).apply {
            text = info
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(32, 24, 32, 24)
        }
        val scroll = ScrollView(context).apply { addView(tv) }

        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Конфигурация сервера")
            .setView(scroll)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    fun showSubscriptionActionsDialog(
        context: Context,
        sub: Subscription,
        onUpdate: () -> Unit,
        onEdit: () -> Unit,
        onToggleAutoUpdate: () -> Unit,
        onDelete: () -> Unit
    ) {
        val items = arrayOf(
            "Обновить подписку",
            "Изменить URL / название",
            "Автообновление: ${if (sub.autoUpdate) "ВКЛ" else "ВЫКЛ"} (переключить)",
            "Удалить подписку и её серверы"
        )
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(sub.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onUpdate()
                    1 -> onEdit()
                    2 -> onToggleAutoUpdate()
                    3 -> onDelete()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showSubUpdateIntervalDialog(
        context: Context,
        currentHours: Int,
        onSelect: (hours: Int) -> Unit
    ) {
        val presets = listOf(
            "Выключено" to 0,
            "По заголовку подписки (profile-update-interval)" to -1,
            "Каждый час (1 ч)" to 1,
            "Каждые 6 часов" to 6,
            "Каждые 12 часов" to 12,
            "Каждые 24 часа" to 24,
            "Раз в 3 дня (72 ч)" to 72,
            "Раз в 7 дней (168 ч)" to 168
        )
        val labels = presets.map { (title, h) ->
            if (h == currentHours) "● $title" else title
        }.toMutableList().apply { add("Указать часы вручную...") }.toTypedArray()

        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Таймер автообновления подписок")
            .setItems(labels) { _, which ->
                if (which < presets.size) {
                    onSelect(presets[which].second)
                } else {
                    val container = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(36, 24, 36, 12)
                    }
                    val et = styledEditText(context, "Интервал в часах (например: 48)", if (currentHours > 0) currentHours.toString() else "24")
                    et.inputType = InputType.TYPE_CLASS_NUMBER
                    container.addView(label(context, "Интервал в часах (0 — отключить):"))
                    container.addView(et)
                    AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                        .setTitle("Свой интервал (часы)")
                        .setView(container)
                        .setPositiveButton("Сохранить") { _, _ ->
                            val parsed = et.text.toString().trim().toIntOrNull()
                            if (parsed != null && parsed >= 0) {
                                onSelect(parsed.coerceAtMost(720))
                            } else {
                                Toast.makeText(context, "Введите целое число часов", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showEditRuleDialog(
        context: Context,
        existing: RoutingRule? = null,
        onSave: (RoutingRule) -> Unit
    ) {
        val outbounds = arrayOf("direct", "proxy", "block")
        var selectedOutbound = existing?.outboundTag ?: "direct"
        val networks = arrayOf("", "tcp", "udp", "tcp,udp")
        var selectedNetwork = existing?.network.orEmpty()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 10)
        }
        val etName = styledEditText(context, "Название правила", existing?.name.orEmpty())
        val tvOut = TextView(context).apply {
            text = "Действие (OK — сменить): ${selectedOutbound.uppercase()}"
            setBackgroundResource(R.drawable.tv_btn_bg)
            setTextColor(ContextCompat.getColorStateList(context, R.color.tv_btn_text))
            setPadding(24, 18, 24, 18)
            isFocusable = true
            isClickable = true
            setOnClickListener {
                val next = outbounds[(outbounds.indexOf(selectedOutbound) + 1) % outbounds.size]
                selectedOutbound = next
                text = "Действие (OK — сменить): ${selectedOutbound.uppercase()}"
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14 }
        }
        val etDomains = styledEditText(
            context,
            "domain:example.com, geosite:category-ru, regexp:^.*\\.ru$",
            existing?.domains?.joinToString("\n").orEmpty(),
            multiline = true
        )
        val etIps = styledEditText(
            context,
            "geoip:ru, geoip:private, 192.168.1.0/24",
            existing?.ips?.joinToString("\n").orEmpty(),
            multiline = false
        )
        val etPorts = styledEditText(context, "Порты (напр. 80,443 или пусто)", existing?.ports.orEmpty())
        val tvNet = TextView(context).apply {
            fun labelNet(n: String) = if (n.isBlank()) "Любая (TCP + UDP)" else n.uppercase()
            text = "Сеть (OK — сменить): ${labelNet(selectedNetwork)}"
            setBackgroundResource(R.drawable.tv_btn_bg)
            setTextColor(ContextCompat.getColorStateList(context, R.color.tv_btn_text))
            setPadding(24, 16, 24, 16)
            isFocusable = true
            isClickable = true
            setOnClickListener {
                val idx = networks.indexOf(selectedNetwork).coerceAtLeast(0)
                selectedNetwork = networks[(idx + 1) % networks.size]
                text = "Сеть (OK — сменить): ${labelNet(selectedNetwork)}"
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
        }

        container.addView(label(context, "Название:"))
        container.addView(etName)
        container.addView(tvOut)
        container.addView(label(context, "Домены (domain:, full:, keyword:, regexp:, geosite:):"))
        container.addView(etDomains)
        container.addView(label(context, "IP / CIDR / GeoIP:"))
        container.addView(etIps)
        container.addView(label(context, "Порты:"))
        container.addView(etPorts)
        container.addView(tvNet)

        val scroll = ScrollView(context).apply { addView(container) }
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(if (existing == null) "Новое правило Xray" else "Редактировать правило")
            .setView(scroll)
            .setPositiveButton("Сохранить") { _, _ ->
                val domains = RoutingMatcher.splitPatternList(etDomains.text.toString())
                val ips = RoutingMatcher.splitPatternList(etIps.text.toString())
                val ports = etPorts.text.toString().trim()
                if (domains.isEmpty() && ips.isEmpty() && ports.isEmpty()) {
                    Toast.makeText(context, "Укажите хотя бы домены, IP или порты", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val rule = RoutingRule(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = etName.text.toString().trim().ifBlank { "Правило $selectedOutbound" },
                    enabled = existing?.enabled ?: true,
                    outboundTag = selectedOutbound,
                    domains = domains,
                    ips = ips,
                    ports = ports,
                    network = selectedNetwork
                )
                onSave(rule)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showRuleActionsDialog(
        context: Context,
        rule: RoutingRule,
        onToggle: () -> Unit,
        onEdit: () -> Unit,
        onMoveUp: () -> Unit,
        onMoveDown: () -> Unit,
        onDelete: () -> Unit
    ) {
        val items = arrayOf(
            if (rule.enabled) "Выключить правило" else "Включить правило",
            "Редактировать",
            "Поднять выше (выше приоритет)",
            "Опустить ниже",
            "Удалить правило"
        )
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(rule.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onToggle()
                    1 -> onEdit()
                    2 -> onMoveUp()
                    3 -> onMoveDown()
                    4 -> onDelete()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    fun showQuickRulePresetsDialog(context: Context, onAdd: (RoutingRule) -> Unit) {
        val presets = listOf(
            RoutingRule(
                name = "RU домены (.ru / .рф / category-ru)",
                outboundTag = "direct",
                domains = listOf("geosite:category-ru", "regexp:.*\\.ru$", "regexp:.*\\.xn--p1ai$")
            ),
            RoutingRule(
                name = "Kodik CDN",
                outboundTag = "direct",
                domains = listOf(
                    "domain:kodik-storage.com",
                    "domain:zerocdn.com",
                    "domain:aniqit.com",
                    "domain:kodik.info",
                    "domain:kodik.biz",
                    "domain:kodik.cc",
                    "domain:kodikapi.com",
                    "domain:kodik.top",
                    "domain:kodikplayer.com",
                    "domain:anivod.com",
                    "regexp:.*kodik.*",
                    "domain:solodcdn.com"
                )
            ),
            RoutingRule(
                name = "YouTube",
                outboundTag = "proxy",
                domains = listOf("geosite:youtube", "domain:googlevideo.com", "domain:ytimg.com")
            ),
            RoutingRule(
                name = "Twitch",
                outboundTag = "proxy",
                domains = listOf("geosite:twitch", "domain:ttvnw.net", "domain:jtvnw.net")
            ),
            RoutingRule(
                name = "Discord",
                outboundTag = "proxy",
                domains = listOf("geosite:discord", "domain:discord.gg", "domain:discordapp.net")
            ),
            RoutingRule(
                name = "Telegram",
                outboundTag = "proxy",
                domains = listOf("geosite:telegram"),
                ips = listOf("geoip:telegram")
            ),
            RoutingRule(
                name = "OpenAI / AI-сервисы",
                outboundTag = "proxy",
                domains = listOf("geosite:openai", "domain:anthropic.com", "domain:claude.ai", "domain:gemini.google.com")
            ),
            RoutingRule(
                name = "Рекламные домены (geosite:category-ads-all)",
                outboundTag = "block",
                domains = listOf("geosite:category-ads-all")
            )
        )
        val labels = presets.map { "${it.name} [${it.outboundTag.uppercase()}]" }.toTypedArray()
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Добавить шаблон правила")
            .setItems(labels) { _, which ->
                onAdd(presets[which].copy(id = UUID.randomUUID().toString()))
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    fun showTextSettingDialog(
        context: Context,
        title: String,
        hint: String,
        currentValue: String,
        presets: List<Pair<String, String>> = emptyList(),
        onSave: (String) -> Unit
    ) {
        if (presets.isNotEmpty()) {
            val labels = presets.map { it.first }.toMutableList().apply { add("Ввести вручную...") }.toTypedArray()
            AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                .setTitle(title)
                .setItems(labels) { _, which ->
                    if (which < presets.size) {
                        onSave(presets[which].second)
                    } else {
                        showPlainTextInput(context, title, hint, currentValue, onSave)
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
        } else {
            showPlainTextInput(context, title, hint, currentValue, onSave)
        }
    }

    private fun showPlainTextInput(
        context: Context,
        title: String,
        hint: String,
        currentValue: String,
        onSave: (String) -> Unit
    ) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }
        val et = styledEditText(context, hint, currentValue)
        container.addView(et)
        AlertDialog.Builder(context, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                onSave(et.text.toString().trim())
            }
            .setNeutralButton("Из буфера") { _, _ ->
                val clip = readClipboard(context)
                if (clip.isNotEmpty()) onSave(clip)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
