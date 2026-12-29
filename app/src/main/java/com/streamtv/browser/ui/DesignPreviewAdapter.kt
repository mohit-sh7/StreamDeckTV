package com.streamtv.browser.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamtv.browser.R

/**
 * Renders each of the 13 browser designs as an interactive miniature TV screen preview
 * showing its actual background, layout structure, typography, and accent style.
 */
class DesignPreviewAdapter(
    private val themeManager: ThemeManager,
    private val onSelect: (ThemeManager.UiTheme) -> Unit
) : RecyclerView.Adapter<DesignPreviewAdapter.VH>() {

    private val items = ThemeManager.UiTheme.values().toList()

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val previewScreen: FrameLayout = view.findViewById(R.id.previewScreen)
        val previewBrand: TextView = view.findViewById(R.id.previewBrand)
        val previewPill1: View = view.findViewById(R.id.previewPill1)
        val previewPill2: View = view.findViewById(R.id.previewPill2)
        val previewSidebar: LinearLayout = view.findViewById(R.id.previewSidebar)
        val previewSide1: View = view.findViewById(R.id.previewSide1)
        val previewSide2: View = view.findViewById(R.id.previewSide2)
        val previewSide3: View = view.findViewById(R.id.previewSide3)
        val previewHeadline: TextView = view.findViewById(R.id.previewHeadline)
        val previewSearchBar: LinearLayout = view.findViewById(R.id.previewSearchBar)
        val previewSearchText: TextView = view.findViewById(R.id.previewSearchText)
        val previewAccentDot: View = view.findViewById(R.id.previewAccentDot)
        val previewBottomRow: LinearLayout = view.findViewById(R.id.previewBottomRow)
        val previewTile1: View = view.findViewById(R.id.previewTile1)
        val previewTile2: View = view.findViewById(R.id.previewTile2)
        val previewTile3: View = view.findViewById(R.id.previewTile3)
        val previewTile4: View = view.findViewById(R.id.previewTile4)
        val tvDesignName: TextView = view.findViewById(R.id.tvDesignName)
        val tvDesignActive: TextView = view.findViewById(R.id.tvDesignActive)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_design_preview, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val density = holder.itemView.resources.displayMetrics.density
        val activeTheme = themeManager.currentTheme
        val isSelected = item == activeTheme
        val typeface = themeManager.typefaceFor(item)
        val textPrimary = Color.parseColor(item.textPrimaryHex)
        val textSecondary = Color.parseColor(item.textSecondaryHex)
        val accentColor = Color.parseColor(item.accentHex)

        holder.itemView.background = themeManager.createInteractiveSurfaceDrawable(activeTheme, density, isActive = false)
        holder.previewScreen.background = themeManager.createBackgroundDrawable(item, density * 0.55f)

        holder.previewBrand.setTextColor(accentColor)
        holder.previewBrand.typeface = typeface

        val miniScale = density * 0.45f
        val pillBg = themeManager.createSurfaceDrawable(item, miniScale)
        holder.previewPill1.background = pillBg
        holder.previewPill2.background = themeManager.createSurfaceDrawable(item, miniScale)

        val isSidebar = item == ThemeManager.UiTheme.ONE_HAND_SOFT ||
            item == ThemeManager.UiTheme.TERMINAL ||
            item == ThemeManager.UiTheme.SWISS ||
            item == ThemeManager.UiTheme.DOT_STYLE

        holder.previewSidebar.visibility = if (isSidebar) View.VISIBLE else View.GONE
        holder.previewBottomRow.visibility = if (isSidebar && item != ThemeManager.UiTheme.DOT_STYLE) View.GONE else View.VISIBLE

        if (isSidebar) {
            listOf(holder.previewSide1, holder.previewSide2, holder.previewSide3).forEach {
                it.background = themeManager.createSurfaceDrawable(item, miniScale)
            }
        }

        holder.previewHeadline.text = if (item == ThemeManager.UiTheme.DOT_STYLE) {
            "WHAT DO YOU WANT TO WATCH?"
        } else {
            "What do you want to watch?"
        }
        holder.previewHeadline.setTextColor(textPrimary)
        holder.previewHeadline.typeface = typeface
        holder.previewHeadline.gravity = if (isSidebar || item == ThemeManager.UiTheme.CINEMA_ROWS || item == ThemeManager.UiTheme.CONSOLE) {
            Gravity.START
        } else {
            Gravity.CENTER
        }

        if (item == ThemeManager.UiTheme.DOT_STYLE) {
            holder.previewSearchBar.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(Color.WHITE)
                setStroke((1.5f * density).toInt(), accentColor)
            }
            holder.previewSearchText.setTextColor(Color.BLACK)
        } else {
            holder.previewSearchBar.background = themeManager.createSurfaceDrawable(item, miniScale, focused = true)
            holder.previewSearchText.setTextColor(textSecondary)
        }
        holder.previewSearchText.typeface = typeface

        holder.previewAccentDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }

        listOf(holder.previewTile1, holder.previewTile2, holder.previewTile3, holder.previewTile4).forEach {
            it.background = themeManager.createSurfaceDrawable(item, miniScale)
        }

        holder.tvDesignName.text = "${position + 1}. ${item.label}"
        holder.tvDesignName.setTextColor(Color.parseColor(activeTheme.textPrimaryHex))
        holder.tvDesignActive.visibility = if (isSelected) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener { onSelect(item) }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            v.translationZ = if (hasFocus) 8f else 0f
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
}
