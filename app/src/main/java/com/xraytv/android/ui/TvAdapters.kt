package com.xraytv.android.ui

import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.xraytv.android.R
import com.xraytv.android.model.RoutingRule
import com.xraytv.android.model.ServerProfile
import com.xraytv.android.model.Subscription
import com.xraytv.android.util.Formatters
import com.xraytv.android.util.InstalledAppItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ServerAdapter(
    private val onClick: (ServerProfile) -> Unit,
    private val onLongClick: (ServerProfile) -> Unit
) : RecyclerView.Adapter<ServerAdapter.VH>() {

    private var items: List<ServerProfile> = emptyList()
    private var selectedId: String? = null

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

    fun submit(list: List<ServerProfile>, selectedServerId: String?) {
        if (list == items && selectedServerId == selectedId) return
        val oldList = items
        val oldSel = selectedId
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = list.size
            override fun areItemsTheSame(o: Int, n: Int): Boolean = oldList[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int): Boolean {
                val a = oldList[o]
                val b = list[n]
                return a == b && (a.id == oldSel) == (b.id == selectedServerId)
            }
        })
        items = list
        selectedId = selectedServerId
        diff.dispatchUpdatesTo(this)
    }

    fun getItemAt(position: Int): ServerProfile? = items.getOrNull(position)

    fun indexOfServer(serverId: String?): Int =
        if (serverId == null) -1 else items.indexOfFirst { it.id == serverId }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_server, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val isSel = item.id == selectedId
        holder.itemView.isSelected = isSel
        holder.itemView.tag = item
        holder.tvBadge.text = item.badge
        val prefix = buildString {
            if (item.pinned) append("★ ")
            if (isSel) append("● ")
        }
        holder.tvName.text = prefix + item.name
        holder.tvAddr.text = if (item.port > 0) "${item.address}:${item.port}" else item.address

        val ctx = holder.itemView.context
        when {
            item.pingMs > 0 -> {
                holder.tvPing.text = "${item.pingMs} мс"
                val color = when {
                    item.pingMs < 180 -> R.color.accent_green
                    item.pingMs < 400 -> R.color.accent_amber
                    else -> R.color.accent_red
                }
                holder.tvPing.setTextColor(ContextCompat.getColor(ctx, color))
            }
            item.pingMs == -1L -> {
                holder.tvPing.text = "таймаут"
                holder.tvPing.setTextColor(ContextCompat.getColor(ctx, R.color.accent_red))
            }
            else -> {
                holder.tvPing.text = "—"
                holder.tvPing.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
        }

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvBadge: TextView = v.findViewById(R.id.tvBadge)
        val tvName: TextView = v.findViewById(R.id.tvName)
        val tvAddr: TextView = v.findViewById(R.id.tvAddr)
        val tvPing: TextView = v.findViewById(R.id.tvPing)
    }
}

class SubscriptionAdapter(
    private val onClick: (Subscription) -> Unit,
    private val onLongClick: (Subscription) -> Unit
) : RecyclerView.Adapter<SubscriptionAdapter.VH>() {

    private var items: List<Subscription> = emptyList()
    private var serverCounts: Map<String, Int> = emptyMap()

    fun submit(list: List<Subscription>, counts: Map<String, Int>) {
        if (list == items && counts == serverCounts) return
        items = list
        serverCounts = counts
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_sub, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val sub = items[position]
        val cnt = serverCounts[sub.id] ?: 0
        holder.tvName.text = "${sub.name} ($cnt серв.)"
        val used = if (sub.uploadBytes >= 0 && sub.downloadBytes >= 0) sub.uploadBytes + sub.downloadBytes else -1L
        val quota = if (sub.totalBytes > 0) "${Formatters.formatBytes(used)} / ${Formatters.formatBytes(sub.totalBytes)}" else ""
        val exp = Formatters.formatExpiryWithDays(sub.expireTimestamp)
        val upd = "обн. ${Formatters.formatDateTimeMillis(sub.lastUpdated)}"
        val autoTag = if (!sub.autoUpdate) "автообн. выкл" else ""
        holder.tvMeta.text = listOf(quota, exp, upd, autoTag).filter { it.isNotBlank() }.joinToString(" · ")
        holder.itemView.setOnClickListener { onClick(sub) }
        holder.itemView.setOnLongClickListener {
            onLongClick(sub)
            true
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvName: TextView = v.findViewById(R.id.tvSubName)
        val tvMeta: TextView = v.findViewById(R.id.tvSubMeta)
    }
}

class RoutingRuleAdapter(
    private val onToggle: (RoutingRule) -> Unit
) : RecyclerView.Adapter<RoutingRuleAdapter.VH>() {

    private var items: List<RoutingRule> = emptyList()

    fun submit(list: List<RoutingRule>) {
        if (list == items) return
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = list.size
            override fun areItemsTheSame(o: Int, n: Int): Boolean = oldList[o].id == list[n].id
            override fun areContentsTheSame(o: Int, n: Int): Boolean = oldList[o] == list[n]
        })
        items = list
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_rule, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val rule = items[position]
        val ctx = holder.itemView.context
        holder.itemView.alpha = if (rule.enabled) 1f else 0.5f
        holder.tvTag.text = rule.outboundTag.uppercase()
        val tagColor = when (rule.outboundTag.lowercase()) {
            "direct" -> R.color.accent_green
            "block" -> R.color.accent_red
            else -> R.color.accent_blue
        }
        holder.tvTag.setTextColor(ContextCompat.getColor(ctx, tagColor))
        holder.tvName.text = rule.name
        val allPatterns = rule.domains + rule.ips
        val preview = allPatterns.take(4).joinToString(", ")
        val summary = when {
            allPatterns.size > 4 -> "(${allPatterns.size}) $preview, ..."
            allPatterns.isNotEmpty() -> preview
            else -> "порты: ${rule.ports.ifBlank { "все" }}"
        }
        holder.tvPattern.text = summary
        holder.tvState.text = if (rule.enabled) "ВКЛ" else "ВЫКЛ"
        holder.tvState.setTextColor(
            ContextCompat.getColor(ctx, if (rule.enabled) R.color.accent_green else R.color.text_secondary)
        )
        holder.itemView.setOnClickListener { onToggle(rule) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvTag: TextView = v.findViewById(R.id.tvRuleTag)
        val tvName: TextView = v.findViewById(R.id.tvRuleName)
        val tvPattern: TextView = v.findViewById(R.id.tvRulePattern)
        val tvState: TextView = v.findViewById(R.id.tvRuleState)
    }
}

class AppSplitAdapter(
    private val scope: CoroutineScope,
    private val onToggle: (InstalledAppItem) -> Unit
) : RecyclerView.Adapter<AppSplitAdapter.VH>() {

    private var items: List<InstalledAppItem> = emptyList()
    private var checkedPkgs: Set<String> = emptySet()
    private val iconCache = LruCache<String, Drawable>(64)

    fun submit(list: List<InstalledAppItem>, selected: Set<String>) {
        if (list == items && selected == checkedPkgs) return
        val oldList = items
        val oldSel = checkedPkgs
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = list.size
            override fun areItemsTheSame(o: Int, n: Int): Boolean = oldList[o].packageName == list[n].packageName
            override fun areContentsTheSame(o: Int, n: Int): Boolean {
                val a = oldList[o]
                val b = list[n]
                return a == b && oldSel.contains(a.packageName) == selected.contains(b.packageName)
            }
        })
        items = list
        checkedPkgs = selected
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val checked = checkedPkgs.contains(item.packageName)
        holder.itemView.isSelected = checked
        holder.tvName.text = item.label
        holder.tvPkg.text = item.packageName
        holder.tvCheck.text = if (checked) "[✓]" else "[ ]"
        holder.tvCheck.setTextColor(
            ContextCompat.getColor(
                holder.itemView.context,
                if (checked) R.color.accent_green else R.color.text_secondary
            )
        )
        holder.ivIcon.tag = item.packageName

        val cached = iconCache.get(item.packageName)
        if (cached != null) {
            holder.ivIcon.setImageDrawable(cached)
        } else {
            holder.ivIcon.setImageDrawable(null)
            val pm = holder.itemView.context.packageManager
            val pkg = item.packageName
            scope.launch(Dispatchers.IO) {
                val drawable = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                if (drawable != null) {
                    iconCache.put(pkg, drawable)
                    withContext(Dispatchers.Main) {
                        if (holder.ivIcon.tag == pkg) {
                            holder.ivIcon.setImageDrawable(drawable)
                        }
                    }
                }
            }
        }
        holder.itemView.setOnClickListener { onToggle(item) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ivIcon: ImageView = v.findViewById(R.id.ivAppIcon)
        val tvName: TextView = v.findViewById(R.id.tvAppName)
        val tvPkg: TextView = v.findViewById(R.id.tvAppPkg)
        val tvCheck: TextView = v.findViewById(R.id.tvAppCheck)
    }
}
