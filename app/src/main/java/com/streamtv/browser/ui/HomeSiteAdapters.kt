package com.streamtv.browser.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamtv.browser.R
import com.streamtv.browser.model.Bookmark

/**
 * Horizontal 16:9 "Top picks" card row adapter (Google TV style).
 */
class HeroCardAdapter(
    private var items: List<Bookmark>,
    private val onClick: (Bookmark) -> Unit,
    private val onFocusChanged: (Bookmark) -> Unit,
    private val onLongClick: (Bookmark) -> Unit
) : RecyclerView.Adapter<HeroCardAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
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
        holder.tvUrl.text = item.url.removePrefix("https://").removePrefix("http://")
        try {
            holder.accentBar.setBackgroundColor(Color.parseColor(item.accentHex))
        } catch (_: Exception) {
            holder.accentBar.setBackgroundColor(Color.parseColor("#00D4FF"))
        }
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.07f else 1f).scaleY(if (hasFocus) 1.07f else 1f)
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
 * Horizontal circular icon row ("Your sites & bookmarks") matching Google TV's bottom app row.
 */
class CircleSiteAdapter(
    private var items: List<Bookmark>,
    private val onClick: (Bookmark) -> Unit,
    private val onLongClick: (Bookmark) -> Unit
) : RecyclerView.Adapter<CircleSiteAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvBadge: TextView = view.findViewById(R.id.tvCircleBadge)
        val tvSiteName: TextView = view.findViewById(R.id.tvSiteName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_circle_site, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvSiteName.text = item.title
        holder.tvBadge.text = item.title.take(2).uppercase()

        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            try {
                setColor(Color.parseColor(item.accentHex))
            } catch (_: Exception) {
                setColor(Color.parseColor("#00D4FF"))
            }
            setStroke(3, Color.parseColor("#66FFFFFF"))
        }
        holder.tvBadge.background = circle

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.animate().scaleX(if (hasFocus) 1.12f else 1f).scaleY(if (hasFocus) 1.12f else 1f)
                .setDuration(130).start()
        }
    }

    override fun getItemCount(): Int = items.size

    fun update(newItems: List<Bookmark>) {
        items = newItems
        notifyDataSetChanged()
    }
}
