package com.streamtv.browser.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.streamtv.browser.browser.AdBlockRules
import com.streamtv.browser.browser.AdBlocker
import java.util.Date

/**
 * 4-tab D-pad TV Shields dialog (max width 680dp):
 *   Shields | Lists | Privacy | More options
 */
class TvShieldsDialog(
    private val context: Context,
    private val adBlocker: AdBlocker,
    private val themeManager: ThemeManager,
    private val currentPageUrl: String,
    private val onReloadCurrentPage: () -> Unit,
    private val onReloadWithoutBlockingOnce: () -> Unit,
    private val onStartElementPicker: () -> Unit,
    private val onBadgeChanged: () -> Unit
) {
    private var activeTab = 0

    fun show() {
        val theme = themeManager.currentTheme
        val density = context.resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val typeface = themeManager.typefaceFor(theme)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = themeManager.createBackgroundDrawable(theme, density)
            val pad = (20 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * density).toInt() }
        }

        val contentScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * density).toInt()
            )
        }
        val contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentScroll.addView(contentBox)

        val tabLabels = listOf("Shields", "Lists", "Privacy", "More options")
        val tabButtons = mutableListOf<TextView>()

        lateinit var renderContent: () -> Unit

        fun updateTabHighlight() {
            tabButtons.forEachIndexed { idx, btn ->
                val selected = idx == activeTab
                btn.background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = selected)
                btn.setTextColor(if (selected) themeManager.activeTextColor(theme) else textPrimary)
            }
        }

        fun makeActionRow(label: String, subtitle: String? = null, active: Boolean = false, onClick: () -> Unit): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isClickable = true
                background = themeManager.createInteractiveSurfaceDrawable(theme, density, isActive = active)
                val pH = (16 * density).toInt()
                val pV = (12 * density).toInt()
                setPadding(pH, pV, pH, pV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                addView(TextView(context).apply {
                    text = label
                    textSize = 14f
                    setTextColor(if (active) themeManager.activeTextColor(theme) else textPrimary)
                    this.typeface = typeface
                })
                if (!subtitle.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = subtitle
                        textSize = 12f
                        setTextColor(if (active) themeManager.activeTextColor(theme) else textSecondary)
                        this.typeface = typeface
                    })
                }
                setOnClickListener { onClick() }
            }
        }

        fun makeSectionHeader(title: String): TextView {
            return TextView(context).apply {
                text = title
                textSize = 12f
                setTextColor(accent)
                this.typeface = typeface
                setPadding(0, (8 * density).toInt(), 0, (6 * density).toInt())
            }
        }

        renderContent = {
            contentBox.removeAllViews()
            updateTabHighlight()
            val host = AdBlockRules.extractHost(currentPageUrl)?.removePrefix("www.") ?: ""
            val dialogTheme = themeManager.dialogThemeRes(theme)

            when (activeTab) {
                0 -> { // Shields
                    contentBox.addView(makeActionRow(
                        label = "TV Shields: ${if (adBlocker.isEnabled) "ON" else "OFF"}",
                        subtitle = "Total blocked: ${adBlocker.blockedCount.get()} requests",
                        active = adBlocker.isEnabled
                    ) {
                        adBlocker.isEnabled = !adBlocker.isEnabled
                        onBadgeChanged()
                        renderContent()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Reset blocked counter",
                        subtitle = "Current count: ${adBlocker.blockedCount.get()}"
                    ) {
                        adBlocker.resetCount()
                        onBadgeChanged()
                        renderContent()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Mode: ${if (adBlocker.isAggressiveMode) "Aggressive" else "Standard"}",
                        subtitle = if (adBlocker.isAggressiveMode) "Blocks first-party ads too" else "Skips generic hiding on search engines"
                    ) {
                        adBlocker.isAggressiveMode = !adBlocker.isAggressiveMode
                        renderContent()
                    })
                    if (host.isNotEmpty()) {
                        val siteOff = adBlocker.isSiteDisabled(host)
                        contentBox.addView(makeActionRow(
                            label = "Shields on $host: ${if (siteOff) "OFF" else "ON"}",
                            subtitle = "Per-site toggle",
                            active = !siteOff
                        ) {
                            adBlocker.setSiteDisabled(host, !siteOff)
                            onReloadCurrentPage()
                            renderContent()
                        })
                        contentBox.addView(makeActionRow(
                            label = "Page broken? Reload without blocking",
                            subtitle = "Applies to this visit only"
                        ) {
                            onReloadWithoutBlockingOnce()
                            Toast.makeText(context, "Reloading $host without blocking (this visit)", Toast.LENGTH_SHORT).show()
                        })
                    }
                    contentBox.addView(makeSectionHeader("Element Picker"))
                    contentBox.addView(makeActionRow(
                        label = "Hide an element (manual selector)",
                        subtitle = if (host.isNotEmpty()) "Adds $host##selector" else "Open a page first"
                    ) {
                        if (host.isEmpty()) {
                            Toast.makeText(context, "Open a webpage first", Toast.LENGTH_SHORT).show()
                            return@makeActionRow
                        }
                        val input = EditText(context).apply { hint = ".banner, #promo" }
                        AlertDialog.Builder(context, dialogTheme)
                            .setTitle("Hide element on $host")
                            .setMessage("Enter a CSS selector to hide as $host##selector")
                            .setView(input)
                            .setPositiveButton("Save") { _, _ ->
                                val sel = input.text.toString().trim()
                                if (adBlocker.addUserCosmeticRule(host, sel)) {
                                    Toast.makeText(context, "Saved $host##$sel", Toast.LENGTH_SHORT).show()
                                    onReloadCurrentPage()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Interactive element picker",
                        subtitle = "Highlight & click an element on the page"
                    ) {
                        onStartElementPicker()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Undo last hidden element",
                        subtitle = "Removes the most recent host##selector rule"
                    ) {
                        val removed = adBlocker.undoLastUserCosmeticRule(host.ifEmpty { null })
                        Toast.makeText(
                            context,
                            if (removed != null) "Removed $removed" else "No custom element rules to undo",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (removed != null) onReloadCurrentPage()
                    })

                    contentBox.addView(makeSectionHeader("Blocked Requests (This Page)"))
                    val log = adBlocker.getBlockedLog(currentPageUrl)
                    if (log.isEmpty()) {
                        contentBox.addView(TextView(context).apply {
                            text = "No blocked requests recorded for this page yet."
                            textSize = 12f
                            setTextColor(textSecondary)
                            this.typeface = typeface
                        })
                    } else {
                        log.takeLast(12).reversed().forEach { entry ->
                            contentBox.addView(TextView(context).apply {
                                text = "• ${entry.url}\n  [${entry.rule}]"
                                textSize = 11f
                                setTextColor(textSecondary)
                                setPadding(0, 2, 0, 6)
                            })
                        }
                    }
                }
                1 -> { // Lists
                    val lm = adBlocker.listsManager
                    val updatedText = if (lm.lastUpdatedMillis > 0L) {
                        DateFormat.format("yyyy-MM-dd HH:mm", Date(lm.lastUpdatedMillis)).toString()
                    } else {
                        "Not updated yet"
                    }
                    contentBox.addView(makeActionRow(
                        label = "Update now",
                        subtitle = "Last updated: $updatedText"
                    ) {
                        Toast.makeText(context, "Updating filter lists…", Toast.LENGTH_SHORT).show()
                        lm.updateAllEnabledAsync { ok, errs ->
                            adBlocker.rebuildEngineAsync()
                            (context as? android.app.Activity)?.runOnUiThread {
                                Toast.makeText(context, "Updated $ok list(s), $errs failed", Toast.LENGTH_SHORT).show()
                                renderContent()
                            }
                        }
                    })

                    contentBox.addView(makeSectionHeader("Filter Lists"))
                    lm.getStatuses().forEach { st ->
                        val errPart = st.lastError?.let { " · ⚠ $it" } ?: ""
                        contentBox.addView(makeActionRow(
                            label = "${if (st.enabled) "ON" else "OFF"} · ${st.spec.name}",
                            subtitle = "${st.spec.category} · ${st.ruleCount} rules · ${st.spec.license}$errPart",
                            active = st.enabled
                        ) {
                            lm.setListEnabled(st.spec.id, !st.enabled)
                            adBlocker.rebuildEngineAsync()
                            renderContent()
                        })
                    }

                    contentBox.addView(makeSectionHeader("Custom Rules & Lists"))
                    contentBox.addView(makeActionRow(
                        label = "+ Add filter list by HTTPS URL",
                        subtitle = "Validated & rolled back on error"
                    ) {
                        val box = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(36, 16, 36, 8)
                        }
                        val etName = EditText(context).apply { hint = "List name" }
                        val etUrl = EditText(context).apply { hint = "https://example.com/list.txt" }
                        box.addView(etName)
                        box.addView(etUrl)
                        AlertDialog.Builder(context, dialogTheme)
                            .setTitle("Add HTTPS Filter List")
                            .setView(box)
                            .setPositiveButton("Add") { _, _ ->
                                val ok = lm.addCustomListUrl(etName.text.toString(), etUrl.text.toString())
                                Toast.makeText(
                                    context,
                                    if (ok) "Added list" else "Enter a valid unique https:// URL",
                                    Toast.LENGTH_SHORT
                                ).show()
                                renderContent()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    })
                    contentBox.addView(makeActionRow(
                        label = "+ Paste EasyList / Custom Rules",
                        subtitle = "Preserves optioned & @@ exception rules"
                    ) {
                        val input = EditText(context).apply {
                            hint = "||ads.example.com^\$third-party\n@@||safe.example.com^"
                            minLines = 3
                        }
                        AlertDialog.Builder(context, dialogTheme)
                            .setTitle("Import EasyList Rules")
                            .setView(input)
                            .setPositiveButton("Import") { _, _ ->
                                val count = adBlocker.importEasyListRules(input.text.toString())
                                Toast.makeText(context, "Imported $count rules", Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Manage custom blocked domains (${adBlocker.getCustomDomains().size})",
                        subtitle = "Tap to view or add/remove domains"
                    ) {
                        val domains = adBlocker.getCustomDomains()
                        val input = EditText(context).apply { hint = "Add domain (e.g. tracker.com)" }
                        AlertDialog.Builder(context, dialogTheme)
                            .setTitle("Custom Blocked Domains")
                            .setMessage(if (domains.isEmpty()) "None added." else domains.joinToString("\n"))
                            .setView(input)
                            .setPositiveButton("Add") { _, _ ->
                                adBlocker.addCustomDomain(input.text.toString())
                                renderContent()
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    })
                }
                2 -> { // Privacy
                    contentBox.addView(makeActionRow(
                        label = "Strip tracking params: ${if (adBlocker.stripTrackingParamsEnabled) "ON" else "OFF"}",
                        subtitle = "Removes fbclid, gclid, msclkid, and utm_*",
                        active = adBlocker.stripTrackingParamsEnabled
                    ) {
                        adBlocker.stripTrackingParamsEnabled = !adBlocker.stripTrackingParamsEnabled
                        renderContent()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Skip bounce-tracking redirects: ${if (adBlocker.bounceRedirectSkipEnabled) "ON" else "OFF"}",
                        subtitle = "Unwraps known redirect trackers before loading",
                        active = adBlocker.bounceRedirectSkipEnabled
                    ) {
                        adBlocker.bounceRedirectSkipEnabled = !adBlocker.bounceRedirectSkipEnabled
                        renderContent()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Block unwanted pop-ups & redirects: ${if (adBlocker.blockPopupsEnabled) "ON" else "OFF"}",
                        subtitle = "Keeps OAuth, sign-in, and checkout pop-ups working",
                        active = adBlocker.blockPopupsEnabled
                    ) {
                        adBlocker.blockPopupsEnabled = !adBlocker.blockPopupsEnabled
                        renderContent()
                    })
                    contentBox.addView(makeActionRow(
                        label = "Aggressive mode (1st-party ads): ${if (adBlocker.isAggressiveMode) "ON" else "OFF"}",
                        subtitle = "Stronger blocking; may occasionally break sites",
                        active = adBlocker.isAggressiveMode
                    ) {
                        adBlocker.isAggressiveMode = !adBlocker.isAggressiveMode
                        renderContent()
                    })
                    contentBox.addView(makeSectionHeader("Experimental"))
                    contentBox.addView(makeActionRow(
                        label = "Fingerprint protection: ${if (adBlocker.fingerprintExperimentEnabled) "ON" else "OFF"}",
                        subtitle = "Off by default experiment; normalizes CPU/memory hints",
                        active = adBlocker.fingerprintExperimentEnabled
                    ) {
                        adBlocker.fingerprintExperimentEnabled = !adBlocker.fingerprintExperimentEnabled
                        renderContent()
                    })
                }
                3 -> { // More options (Hotstar)
                    contentBox.addView(makeSectionHeader("Hotstar Options"))
                    contentBox.addView(makeActionRow(
                        label = "Block Hotstar ads: ${if (adBlocker.isHotstarAdBlockEnabled) "ON" else "OFF"}",
                        subtitle = if (adBlocker.isHotstarAdBlockEnabled) {
                            "Enabled (may trigger account locks)"
                        } else {
                            "OFF — blocks, hides & injects nothing on *.hotstar.com"
                        },
                        active = adBlocker.isHotstarAdBlockEnabled
                    ) {
                        if (adBlocker.isHotstarAdBlockEnabled) {
                            adBlocker.isHotstarAdBlockEnabled = false
                            Toast.makeText(context, "Hotstar ad blocking turned OFF", Toast.LENGTH_SHORT).show()
                            renderContent()
                        } else {
                            val warnDialog = AlertDialog.Builder(context, dialogTheme)
                                .setTitle("Turn on Hotstar ad blocking?")
                                .setMessage(AdBlocker.HOTSTAR_WARNING_MESSAGE)
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Turn on anyway") { _, _ ->
                                    adBlocker.isHotstarAdBlockEnabled = true
                                    onReloadCurrentPage()
                                    renderContent()
                                }
                                .create()
                            warnDialog.setOnShowListener {
                                warnDialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                            }
                            warnDialog.show()
                        }
                    })
                    contentBox.addView(makeActionRow(
                        label = "Mute live ads: ${if (adBlocker.isHotstarMuteLiveAdsEnabled) "ON" else "OFF"}",
                        subtitle = "Detects ad impression and mutes temporarily. Blocks nothing.",
                        active = adBlocker.isHotstarMuteLiveAdsEnabled
                    ) {
                        adBlocker.isHotstarMuteLiveAdsEnabled = !adBlocker.isHotstarMuteLiveAdsEnabled
                        renderContent()
                    })
                }
            }
        }

        tabLabels.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                this.typeface = typeface
                setPadding((14 * density).toInt(), (9 * density).toInt(), (14 * density).toInt(), (9 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (idx < tabLabels.lastIndex) (6 * density).toInt() else 0
                }
                setOnClickListener {
                    activeTab = idx
                    renderContent()
                }
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && activeTab != idx) {
                        activeTab = idx
                        renderContent()
                    }
                }
            }
            tabButtons.add(btn)
            tabRow.addView(btn)
        }

        root.addView(tabRow)
        root.addView(contentScroll)
        renderContent()

        val dialog = AlertDialog.Builder(context, themeManager.dialogThemeRes(theme))
            .setView(root)
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnShowListener {
            val maxW = (680 * density).toInt()
            dialog.window?.setLayout(
                minOf(maxW, (context.resources.displayMetrics.widthPixels * 0.92f).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            tabButtons.firstOrNull()?.requestFocus()
        }
        dialog.show()
    }
}
