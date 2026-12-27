package com.streamtv.browser.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamtv.browser.R
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.InstalledApp

/**
 * Horizontal "Top picks" card row adapter styled by the active UiTheme.
 */
class HeroCardAdapter(
    private var items: List<Bookmark>,
    private val themeManager: ThemeManager,
    private val onClick: (Bookmark) -> Unit,
    private val onFocusChanged: (Bookmark) -> Unit,
    private val onLongClick: (Bookmark) -> Unit
) : RecyclerView.Adapter<HeroCardAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivSiteLogo: ImageView = view.findViewById(R.id.ivSiteLogo)
        val accentBar: View = view.findViewById(R.id.accentBar)
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvUrl: TextView = view.findViewById(R.id.tvUrl)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_hero_card, parent, false)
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

        holder.tvUrl.text = item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        holder.tvUrl.setTextColor(Color.parseColor(theme.textSecondaryHex))
        holder.tvUrl.typeface = typeface

        holder.accentBar.setBackgroundColor(Color.parseColor(theme.accentHex))
        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.04f else 1f).scaleY(if (hasFocus) 1.04f else 1f)
                .setDuration(130).start()
            if (hasFocus) onFocusChanged(item)
        }
    }

    override fun getItemCount(): Int = items.size

    fun update(newItems: List<Bookmark>) {
        items = newItems
        notifyDataSetChanged()
    }
}

/**
 * Horizontal "Your apps" row for sites installed via "Install as app".
 */
class InstalledAppAdapter(
    private var items: List<InstalledApp>,
    private val themeManager: ThemeManager,
    private val onClick: (InstalledApp) -> Unit,
    private val onLongClick: (InstalledApp) -> Unit
) : RecyclerView.Adapter<InstalledAppAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivSiteLogo: ImageView = view.findViewById(R.id.ivSiteLogo)
        val tvSiteName: TextView = view.findViewById(R.id.tvSiteName)
        val tvSiteDomain: TextView = view.findViewById(R.id.tvSiteDomain)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_circle_site, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val theme = themeManager.currentTheme
        val density = holder.itemView.resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)

        holder.itemView.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        holder.tvSiteName.text = item.title
        holder.tvSiteName.setTextColor(Color.parseColor(theme.textPrimaryHex))
        holder.tvSiteName.typeface = typeface

        holder.tvSiteDomain.text = "App • " + item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        holder.tvSiteDomain.setTextColor(Color.parseColor(theme.textSecondaryHex))
        holder.tvSiteDomain.typeface = typeface

        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url, item.iconUrl)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.04f else 1f).scaleY(if (hasFocus) 1.04f else 1f)
                .setDuration(130).start()
        }
    }

    override fun getItemCount(): Int = items.size

    fun update(newItems: List<InstalledApp>) {
        items = newItems
        notifyDataSetChanged()
    }
}

/**
 * Horizontal site cards ("Your sites & bookmarks") styled by the active UiTheme, plus "+ Add site".
 */
class CircleSiteAdapter(
    private var items: List<Bookmark>,
    private val themeManager: ThemeManager,
    private val onClick: (Bookmark) -> Unit,
    private val onLongClick: (Bookmark) -> Unit,
    private val onAddClick: (() -> Unit)? = null
) : RecyclerView.Adapter<CircleSiteAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val root: LinearLayout = view as LinearLayout
        val ivSiteLogo: ImageView = view.findViewById(R.id.ivSiteLogo)
        val tvSiteName: TextView = view.findViewById(R.id.tvSiteName)
        val tvSiteDomain: TextView = view.findViewById(R.id.tvSiteDomain)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_circle_site, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val theme = themeManager.currentTheme
        val density = holder.itemView.resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)

        if (onAddClick != null && position == items.size) {
            holder.root.gravity = Gravity.CENTER
            holder.root.background = createAddCardDrawable(theme, density)
            holder.ivSiteLogo.visibility = View.GONE
            holder.tvSiteDomain.visibility = View.GONE
            holder.tvSiteName.gravity = Gravity.CENTER
            holder.tvSiteName.text = "+ Add site"
            holder.tvSiteName.setTextColor(textPrimary)
            holder.tvSiteName.typeface = typeface
            holder.itemView.setOnClickListener { onAddClick.invoke() }
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.04f else 1f).scaleY(if (hasFocus) 1.04f else 1f)
                    .setDuration(130).start()
            }
            return
        }

        val item = items[position]
        holder.root.gravity = Gravity.TOP
        holder.root.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        holder.ivSiteLogo.visibility = View.VISIBLE
        holder.tvSiteDomain.visibility = View.VISIBLE
        holder.tvSiteName.gravity = Gravity.START
        holder.tvSiteName.text = item.title
        holder.tvSiteName.setTextColor(textPrimary)
        holder.tvSiteName.typeface = typeface

        holder.tvSiteDomain.text = item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        holder.tvSiteDomain.setTextColor(textSecondary)
        holder.tvSiteDomain.typeface = typeface

        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.04f else 1f).scaleY(if (hasFocus) 1.04f else 1f)
                .setDuration(130).start()
        }
    }

    private fun createAddCardDrawable(theme: ThemeManager.UiTheme, density: Float): StateListDrawable {
        val radiusPx = theme.cornerDp * density
        val dashPx = 6f * density
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(theme.surfaceHex))
            setStroke((2.5f * density).toInt(), Color.parseColor(theme.accentHex))
        }
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.TRANSPARENT)
            setStroke((1.5f * density).toInt(), Color.parseColor(theme.textSecondaryHex), dashPx, dashPx)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    override fun getItemCount(): Int = items.size + if (onAddClick != null) 1 else 0

    fun update(newItems: List<Bookmark>) {
        items = newItems
        notifyDataSetChanged()
    }
}

/**
 * Horizontal "Your apps" row for sites installed via "Install as app".
 */
class InstalledAppAdapter(
    private var items: List<InstalledApp>,
    private val themeManager: ThemeManager,
    private val onClick: (InstalledApp) -> Unit,
    private val onLongClick: (InstalledApp) -> Unit
) : RecyclerView.Adapter<InstalledAppAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val ivSiteLogo: ImageView = view.findViewById(R.id.ivSiteLogo)
        val tvSiteName: TextView = view.findViewById(R.id.tvSiteName)
        val tvSiteDomain: TextView = view.findViewById(R.id.tvSiteDomain)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_circle_site, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val theme = themeManager.currentTheme
        val density = holder.itemView.resources.displayMetrics.density
        val typeface = themeManager.typefaceFor(theme)

        holder.itemView.background = themeManager.createInteractiveSurfaceDrawable(theme, density)
        holder.tvSiteName.text = item.title
        holder.tvSiteName.setTextColor(Color.parseColor(theme.textPrimaryHex))
        holder.tvSiteName.typeface = typeface

        holder.tvSiteDomain.text = "App • " + item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        holder.tvSiteDomain.setTextColor(Color.parseColor(theme.textSecondaryHex))
        holder.tvSiteDomain.typeface = typeface

        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url, item.iconUrl)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.04f else 1f).scaleY(if (hasFocus) 1.04f else 1f)
                .setDuration(130).start()
        }
    }

    override fun getItemCount(): Int = items.size

    fun update(newItems: List<InstalledApp>) {
        items = newItems
        notifyDataSetChanged()
    }
}
