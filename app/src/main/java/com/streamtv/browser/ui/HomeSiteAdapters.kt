package com.streamtv.browser.ui

import android.graphics.Color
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

/**
 * Horizontal "Top picks" glass card row adapter with real site logos.
 */
class HeroCardAdapter(
    private var items: List<Bookmark>,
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
        holder.tvTitle.text = item.title
        holder.tvUrl.text = item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url)
        try {
            holder.accentBar.setBackgroundColor(Color.parseColor(item.accentHex))
        } catch (_: Exception) {
            holder.accentBar.setBackgroundColor(Color.parseColor("#FF2D2D"))
        }
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.06f else 1f).scaleY(if (hasFocus) 1.06f else 1f)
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
 * Horizontal glass site cards ("Your sites & bookmarks") with real logos + "+ Add site" card.
 */
class CircleSiteAdapter(
    private var items: List<Bookmark>,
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
        if (onAddClick != null && position == items.size) {
            holder.root.gravity = Gravity.CENTER
            holder.root.setBackgroundResource(R.drawable.dashed_add_card_bg)
            holder.ivSiteLogo.visibility = View.GONE
            holder.tvSiteDomain.visibility = View.GONE
            holder.tvSiteName.gravity = Gravity.CENTER
            holder.tvSiteName.text = "+ Add site"
            holder.itemView.setOnClickListener { onAddClick.invoke() }
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.06f else 1f).scaleY(if (hasFocus) 1.06f else 1f)
                    .setDuration(130).start()
            }
            return
        }

        val item = items[position]
        holder.root.gravity = Gravity.TOP
        holder.root.setBackgroundResource(R.drawable.tv_card_bg)
        holder.ivSiteLogo.visibility = View.VISIBLE
        holder.tvSiteDomain.visibility = View.VISIBLE
        holder.tvSiteName.gravity = Gravity.START
        holder.tvSiteName.text = item.title
        holder.tvSiteDomain.text = item.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        SiteLogoHelper.bindLogo(holder.ivSiteLogo, item.url)

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.06f else 1f).scaleY(if (hasFocus) 1.06f else 1f)
                .setDuration(130).start()
        }
    }

    override fun getItemCount(): Int = items.size + if (onAddClick != null) 1 else 0

    fun update(newItems: List<Bookmark>) {
        items = newItems
        notifyDataSetChanged()
    }
}
