package com.streamtv.browser.ui

import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamtv.browser.R
import com.streamtv.browser.model.BrowserTab
import com.streamtv.browser.model.HistoryEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TabsAdapter(
    private val tabs: List<BrowserTab>,
    private val activeIndex: Int,
    private val themeManager: ThemeManager,
    private val onSelect: (Int) -> Unit,
    private val onClose: (Int) -> Unit
) : RecyclerView.Adapter<TabsAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivLogo: ImageView = view.findViewById(R.id.ivItemLogo)
        val tvTitle: TextView = view.findViewById(R.id.tvItemTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvItemSubtitle)
        val tvBadge: TextView = view.findViewById(R.id.tvItemBadge)
        val btnClose: TextView = view.findViewById(R.id.btnItemAction)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tabs_history, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val tab = tabs[position]
        val theme = themeManager.currentTheme
        val density = holder.itemView.resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)
        val isActive = position == activeIndex

        holder.itemView.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = false)
        holder.tvTitle.text = tab.title.ifBlank { if (tab.isHome) "Home" else "New Tab" }
        holder.tvTitle.setTextColor(Color.parseColor(theme.textPrimaryHex))
        holder.tvTitle.typeface = typeface

        val host = if (tab.isHome) "StreamDeckTV Home" else {
            try {
                Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.url
            } catch (_: Exception) {
                tab.url
            }
        }
        holder.tvSubtitle.text = host
        holder.tvSubtitle.setTextColor(Color.parseColor(theme.textSecondaryHex))
        holder.tvSubtitle.typeface = typeface

        if (tab.isHome) {
            holder.ivLogo.setImageResource(R.drawable.ic_streamdeck_logo)
        } else {
            SiteLogoHelper.bindLogo(holder.ivLogo, tab.url)
        }

        holder.tvBadge.visibility = if (isActive) View.VISIBLE else View.GONE
        holder.btnClose.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
        holder.btnClose.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        holder.btnClose.setTextColor(Color.parseColor(theme.textPrimaryHex))
        holder.btnClose.setOnClickListener { onClose(position) }

        holder.itemView.setOnClickListener { onSelect(position) }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.translationZ = if (hasFocus) 6f else 0f
            if (themeManager.isReducedMotion()) {
                v.scaleX = if (hasFocus) 1.03f else 1f
                v.scaleY = if (hasFocus) 1.03f else 1f
            } else {
                v.animate().scaleX(if (hasFocus) 1.03f else 1f).scaleY(if (hasFocus) 1.03f else 1f)
                    .setDuration(120).start()
            }
        }
    }

    override fun getItemCount(): Int = tabs.size
}

class HistoryAdapter(
    private var items: List<HistoryEntry>,
    private val themeManager: ThemeManager,
    private val onClick: (HistoryEntry) -> Unit,
    private val onLongClick: (HistoryEntry) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivLogo: ImageView = view.findViewById(R.id.ivItemLogo)
        val tvTitle: TextView = view.findViewById(R.id.tvItemTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvItemSubtitle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tabs_history, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val theme = themeManager.currentTheme
        val density = holder.itemView.resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)

        holder.itemView.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        holder.tvTitle.text = item.title
        holder.tvTitle.setTextColor(Color.parseColor(theme.textPrimaryHex))
        holder.tvTitle.typeface = typeface

        val host = try {
            Uri.parse(item.url).host?.removePrefix("www.") ?: item.url
        } catch (_: Exception) {
            item.url
        }
        holder.tvSubtitle.text = "$host  •  ${formatTimeAgo(item.timestamp)}"
        holder.tvSubtitle.setTextColor(Color.parseColor(theme.textSecondaryHex))
        holder.tvSubtitle.typeface = typeface

        SiteLogoHelper.bindLogo(holder.ivLogo, item.url)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.translationZ = if (hasFocus) 6f else 0f
            if (themeManager.isReducedMotion()) {
                v.scaleX = if (hasFocus) 1.03f else 1f
                v.scaleY = if (hasFocus) 1.03f else 1f
            } else {
                v.animate().scaleX(if (hasFocus) 1.03f else 1f).scaleY(if (hasFocus) 1.03f else 1f)
                    .setDuration(120).start()
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun update(newItems: List<HistoryEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    private fun formatTimeAgo(ts: Long): String {
        val diff = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
        val mins = diff / 60_000L
        val hours = diff / 3_600_000L
        val days = diff / 86_400_000L
        return when {
            mins < 1 -> "Just now"
            mins < 60 -> "${mins}m ago"
            hours < 24 -> "${hours}h ago"
            days == 1L -> "Yesterday"
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(ts))
        }
    }
}
