package com.streamtv.browser.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.streamtv.browser.browser.AdBlockRules
import com.streamtv.browser.browser.AdBlocker
import java.util.Date

/**
 * 2-column TV Shields dialog matching the StreamDeckTV redesign:
 *   Left rail: TV SHIELDS header, 4 tabs (Shields | Lists | Privacy | More options), Close button.
 *   Right pane: Bold section heading, subtitle, sleek surface rows with toggle switches / action pills.
 */
class TvShieldsDialog(
    private val context: Context,
    private val adBlocker: AdBlocker,
    private val themeManager: ThemeManager,
    private val currentPageUrl: String,
    private val onReloadCurrentPage: () -> Unit,
    private val onReloadWithoutBlockingOnce: () -> Unit,
    private val onStartElementPicker: () -> Unit,
    private val onBadgeChanged: () -> Unit,
    private val onAttachFocusRing: ((android.view.Window) -> Unit)? = null
) {
    private var activeTab = 0

    fun show() {
        val theme = themeManager.currentTheme
        val density = context.resources.displayMetrics.density
        val textPrimary = Color.parseColor(theme.textPrimaryHex)
        val textSecondary = Color.parseColor(theme.textSecondaryHex)
        val accent = Color.parseColor(theme.accentHex)
        val onAccent = themeManager.activeTextColor(theme)
        val surfaceColor = Color.parseColor(theme.surfaceHex)
        val borderColor = Color.parseColor(theme.borderHex)
        val typeface = themeManager.typefaceFor(theme)
        val railColor = theme.railHex?.let { Color.parseColor(it) } ?: surfaceColor

        fun dp(v: Int): Int = (v * density).toInt()

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = themeManager.createBackgroundDrawable(theme, density)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Left navigation rail
        val rail = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(railColor)
            setPadding(dp(14), dp(20), dp(14), dp(16))
            layoutParams = LinearLayout.LayoutParams(dp(170), dp(420))
        }
        rail.addView(TextView(context).apply {
            text = "TV SHIELDS"
            textSize = 12f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(dp(8), 0, dp(8), dp(14))
        })

        val tabLabels = listOf("Shields", "Lists", "Privacy", "More options")
        val tabButtons = mutableListOf<TextView>()

        val tabSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        }

        val closeBtn = TextView(context).apply {
            text = "Close"
            textSize = 13f
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setTextColor(textPrimary)
            this.typeface = typeface
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = themeManager.surface(theme, density, active = false, shadow = false)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Right content pane
        val rightPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(16))
            layoutParams = LinearLayout.LayoutParams(0, dp(420), 1f)
        }

        val headingTv = TextView(context).apply {
            textSize = 20f
            setTextColor(textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        }
        val subheadingTv = TextView(context).apply {
            textSize = 12f
            setTextColor(textSecondary)
            this.typeface = typeface
            setPadding(0, dp(2), 0, dp(12))
        }
        val contentScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            clipChildren = false
            clipToPadding = false
        }
        val contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        contentScroll.addView(contentBox)
        rightPane.addView(headingTv)
        rightPane.addView(subheadingTv)
        rightPane.addView(contentScroll)

        lateinit var dialog: AlertDialog
        lateinit var renderContent: (restoreFocusKey: String?) -> Unit

        fun updateTabHighlight() {
            tabButtons.forEachIndexed { idx, btn ->
                val selected = idx == activeTab
                val hasFocus = btn.isFocused
                btn.background = if (selected) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(accent)
                        if (hasFocus) setStroke(dp(2), textPrimary)
                    }
                } else if (hasFocus) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(surfaceColor)
                        setStroke(dp(2), accent)
                    }
                } else {
                    null
                }
                btn.setTextColor(if (selected) onAccent else textSecondary)
                btn.setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        fun makeToggleSwitch(on: Boolean): FrameLayout {
            return FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(24))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * density
                    setColor(if (on) accent else Color.argb(60, 255, 255, 255))
                    if (!on) setStroke(dp(1), borderColor)
                }
                val thumb = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (on) onAccent else textPrimary)
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        dp(18),
                        dp(18),
                        Gravity.CENTER_VERTICAL or (if (on) Gravity.END else Gravity.START)
                    ).apply {
                        marginStart = dp(3)
                        marginEnd = dp(3)
                    }
                }
                addView(thumb)
            }
        }

        fun makeSettingRow(
            focusKey: String,
            title: String,
            subtitle: String,
            toggleOn: Boolean? = null,
            actionLabel: String? = null,
            onClick: () -> Unit
        ): LinearLayout {
            fun rowBg(focused: Boolean) = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(surfaceColor)
                setStroke(dp(if (focused) 2 else 1), if (focused) accent else borderColor)
            }
            return LinearLayout(context).apply {
                tag = focusKey
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                background = rowBg(false)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnFocusChangeListener { v, hasFocus ->
                    v.background = rowBg(hasFocus)
                }

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(12)
                    }
                }
                textCol.addView(TextView(context).apply {
                    text = title
                    textSize = 13.5f
                    setTextColor(textPrimary)
                    setTypeface(typeface, Typeface.BOLD)
                })
                textCol.addView(TextView(context).apply {
                    text = subtitle
                    textSize = 11.5f
                    setTextColor(textSecondary)
                    this.typeface = typeface
                })
                addView(textCol)

                if (toggleOn != null) {
                    addView(makeToggleSwitch(toggleOn))
                } else if (!actionLabel.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = actionLabel
                        textSize = 12f
                        setTextColor(accent)
                        setTypeface(typeface, Typeface.BOLD)
                    })
                }
                setOnClickListener { onClick() }
            }
        }

        renderContent = { restoreFocusKey ->
            contentBox.removeAllViews()
            updateTabHighlight()
            val host = AdBlockRules.extractHost(currentPageUrl)?.removePrefix("www.") ?: ""
            val dialogTheme = themeManager.dialogThemeRes(theme)

            when (activeTab) {
                0 -> { // Shields
                    headingTv.text = if (adBlocker.isEnabled) "Protection is on" else "Protection is off"
                    subheadingTv.text = "${adBlocker.blockedCount.get()} requests blocked in total"

                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_master",
                        title = "TV Shields",
                        subtitle = "Block ads and trackers on all sites",
                        toggleOn = adBlocker.isEnabled
                    ) {
                        adBlocker.isEnabled = !adBlocker.isEnabled
                        onBadgeChanged()
                        renderContent("sh_master")
                    })
                    if (host.isNotEmpty()) {
                        val siteOff = adBlocker.isSiteDisabled(host)
                        contentBox.addView(makeSettingRow(
                            focusKey = "sh_site",
                            title = "This site: $host",
                            subtitle = "Turn off only for this website",
                            toggleOn = !siteOff
                        ) {
                            adBlocker.setSiteDisabled(host, !siteOff)
                            onReloadCurrentPage()
                            renderContent("sh_site")
                        })
                    }
                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_strength",
                        title = "Blocking strength: ${if (adBlocker.isAggressiveMode) "Aggressive" else "Standard"}",
                        subtitle = if (adBlocker.isAggressiveMode) "Also blocks ads from the site itself" else "Skips generic hiding on search engines",
                        actionLabel = "Change"
                    ) {
                        adBlocker.isAggressiveMode = !adBlocker.isAggressiveMode
                        renderContent("sh_strength")
                    })
                    if (host.isNotEmpty()) {
                        contentBox.addView(makeSettingRow(
                            focusKey = "sh_bypass",
                            title = "Page not working?",
                            subtitle = "Reload without blocking for this visit only",
                            actionLabel = "Reload"
                        ) {
                            onReloadWithoutBlockingOnce()
                            Toast.makeText(context, "Reloading $host without blocking", Toast.LENGTH_SHORT).show()
                        })
                    }
                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_reset",
                        title = "Reset counter",
                        subtitle = "Currently ${adBlocker.blockedCount.get()}",
                        actionLabel = "Reset"
                    ) {
                        adBlocker.resetCount()
                        onBadgeChanged()
                        renderContent("sh_reset")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_pick_manual",
                        title = "Hide an element",
                        subtitle = if (host.isNotEmpty()) "Add a $host##selector rule" else "Open a page first",
                        actionLabel = "Pick"
                    ) {
                        if (host.isEmpty()) {
                            Toast.makeText(context, "Open a webpage first", Toast.LENGTH_SHORT).show()
                            return@makeSettingRow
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
                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_pick_live",
                        title = "Interactive element picker",
                        subtitle = "Highlight & tap an element on the page",
                        actionLabel = "Start"
                    ) {
                        dialog.dismiss()
                        onStartElementPicker()
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "sh_undo",
                        title = "Undo last hidden element",
                        subtitle = "Removes your most recent host##selector rule",
                        actionLabel = "Undo"
                    ) {
                        val removed = adBlocker.undoLastUserCosmeticRule(host.ifEmpty { null })
                        Toast.makeText(
                            context,
                            if (removed != null) "Removed $removed" else "No custom element rules to undo",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (removed != null) onReloadCurrentPage()
                    })

                    val log = adBlocker.getBlockedLog(currentPageUrl)
                    contentBox.addView(TextView(context).apply {
                        text = if (log.isEmpty()) {
                            "Blocked on this page: none yet."
                        } else {
                            "Blocked on this page:\n" + log.takeLast(8).reversed()
                                .joinToString("\n") { "• ${it.url} [${it.rule}]" }
                        }
                        textSize = 11f
                        setTextColor(textSecondary)
                        setPadding(dp(4), dp(8), dp(4), dp(4))
                    })
                }
                1 -> { // Lists
                    val lm = adBlocker.listsManager
                    val updatedText = if (lm.lastUpdatedMillis > 0L) {
                        DateFormat.format("d MMM yyyy, HH:mm", Date(lm.lastUpdatedMillis)).toString()
                    } else {
                        "Not updated yet"
                    }
                    headingTv.text = "Filter lists"
                    subheadingTv.text = "Last updated: $updatedText"

                    contentBox.addView(makeSettingRow(
                        focusKey = "li_update",
                        title = "Update lists now",
                        subtitle = "Get the newest blocking rules over HTTPS",
                        actionLabel = "Update"
                    ) {
                        Toast.makeText(context, "Updating filter lists…", Toast.LENGTH_SHORT).show()
                        lm.updateAllEnabledAsync { ok, errs ->
                            adBlocker.rebuildEngineAsync()
                            (context as? Activity)?.runOnUiThread {
                                Toast.makeText(context, "Updated $ok list(s), $errs failed", Toast.LENGTH_SHORT).show()
                                renderContent("li_update")
                            }
                        }
                    })

                    lm.getStatuses().forEach { st ->
                        val errPart = st.lastError?.let { " · ⚠ $it" } ?: ""
                        val key = "li_${st.spec.id}"
                        contentBox.addView(makeSettingRow(
                            focusKey = key,
                            title = st.spec.name,
                            subtitle = "${st.spec.category} · ${st.ruleCount} rules · ${st.spec.license}$errPart",
                            toggleOn = st.enabled
                        ) {
                            lm.setListEnabled(st.spec.id, !st.enabled)
                            adBlocker.rebuildEngineAsync()
                            renderContent(key)
                        })
                    }

                    contentBox.addView(makeSettingRow(
                        focusKey = "li_add_url",
                        title = "Add filter list by HTTPS URL",
                        subtitle = "Validated & rolled back on error",
                        actionLabel = "+ Add"
                    ) {
                        val box = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(18), dp(8), dp(18), dp(4))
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
                                renderContent("li_add_url")
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "li_import",
                        title = "Paste EasyList / custom rules",
                        subtitle = "Preserves optioned & @@ exception rules",
                        actionLabel = "Import"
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
                    contentBox.addView(makeSettingRow(
                        focusKey = "li_domains",
                        title = "Custom blocked domains",
                        subtitle = "${adBlocker.getCustomDomains().size} domain(s) blocked manually",
                        actionLabel = "Manage"
                    ) {
                        val domains = adBlocker.getCustomDomains()
                        val input = EditText(context).apply { hint = "Add domain (e.g. tracker.com)" }
                        AlertDialog.Builder(context, dialogTheme)
                            .setTitle("Custom Blocked Domains")
                            .setMessage(if (domains.isEmpty()) "None added." else domains.joinToString("\n"))
                            .setView(input)
                            .setPositiveButton("Add") { _, _ ->
                                adBlocker.addCustomDomain(input.text.toString())
                                renderContent("li_domains")
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    })
                }
                2 -> { // Privacy
                    headingTv.text = "Privacy"
                    subheadingTv.text = "Control tracking protection and pop-ups"

                    contentBox.addView(makeSettingRow(
                        focusKey = "pr_params",
                        title = "Strip tracking params",
                        subtitle = "Removes fbclid, gclid, msclkid, and utm_*",
                        toggleOn = adBlocker.stripTrackingParamsEnabled
                    ) {
                        adBlocker.stripTrackingParamsEnabled = !adBlocker.stripTrackingParamsEnabled
                        renderContent("pr_params")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "pr_bounce",
                        title = "Skip bounce-tracking redirects",
                        subtitle = "Unwraps known redirect trackers before loading",
                        toggleOn = adBlocker.bounceRedirectSkipEnabled
                    ) {
                        adBlocker.bounceRedirectSkipEnabled = !adBlocker.bounceRedirectSkipEnabled
                        renderContent("pr_bounce")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "pr_popups",
                        title = "Block unwanted pop-ups & redirects",
                        subtitle = "Keeps OAuth, sign-in, and checkout pop-ups working",
                        toggleOn = adBlocker.blockPopupsEnabled
                    ) {
                        adBlocker.blockPopupsEnabled = !adBlocker.blockPopupsEnabled
                        renderContent("pr_popups")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "pr_aggr",
                        title = "Aggressive mode (1st-party ads)",
                        subtitle = "Stronger blocking; may occasionally break sites",
                        toggleOn = adBlocker.isAggressiveMode
                    ) {
                        adBlocker.isAggressiveMode = !adBlocker.isAggressiveMode
                        renderContent("pr_aggr")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "pr_fp",
                        title = "Fingerprint protection (experimental)",
                        subtitle = "Off by default; normalizes CPU/memory hints",
                        toggleOn = adBlocker.fingerprintExperimentEnabled
                    ) {
                        adBlocker.fingerprintExperimentEnabled = !adBlocker.fingerprintExperimentEnabled
                        renderContent("pr_fp")
                    })
                }
                3 -> { // More options (Hotstar)
                    headingTv.text = "Hotstar options"
                    subheadingTv.text = "These apply only to Hotstar"

                    contentBox.addView(makeSettingRow(
                        focusKey = "hs_mute",
                        title = "Mute live ads",
                        subtitle = "Lowers the interruption. Blocks nothing.",
                        toggleOn = adBlocker.isHotstarMuteLiveAdsEnabled
                    ) {
                        adBlocker.isHotstarMuteLiveAdsEnabled = !adBlocker.isHotstarMuteLiveAdsEnabled
                        renderContent("hs_mute")
                    })
                    contentBox.addView(makeSettingRow(
                        focusKey = "hs_block",
                        title = "Block Hotstar ads",
                        subtitle = "Removes ad requests where possible",
                        toggleOn = adBlocker.isHotstarAdBlockEnabled
                    ) {
                        if (adBlocker.isHotstarAdBlockEnabled) {
                            adBlocker.isHotstarAdBlockEnabled = false
                            Toast.makeText(context, "Hotstar ad blocking turned OFF", Toast.LENGTH_SHORT).show()
                            renderContent("hs_block")
                        } else {
                            val warnDialog = AlertDialog.Builder(context, dialogTheme)
                                .setTitle("Turn on Hotstar ad blocking?")
                                .setMessage(AdBlocker.HOTSTAR_WARNING_MESSAGE)
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Turn on anyway") { _, _ ->
                                    adBlocker.isHotstarAdBlockEnabled = true
                                    onReloadCurrentPage()
                                    renderContent("hs_block")
                                }
                                .create()
                            warnDialog.setOnShowListener {
                                warnDialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                            }
                            warnDialog.show()
                        }
                    })

                    // Amber account risk notice box matching design
                    contentBox.addView(TextView(context).apply {
                        text = "Account risk: blocking Hotstar ads may get your account locked. Keep it off unless you accept that risk."
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#FFD27D"))
                        this.typeface = typeface
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 10f * density
                            setColor(Color.argb(40, 217, 119, 6))
                            setStroke(dp(1), Color.parseColor("#B45309"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(4) }
                    })
                }
            }
            if (restoreFocusKey != null) {
                contentBox.post {
                    contentBox.findViewWithTag<View>(restoreFocusKey)?.requestFocus()
                }
            }
        }

        tabLabels.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                textSize = 13.5f
                isFocusable = true
                isClickable = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    activeTab = idx
                    renderContent(null)
                }
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && activeTab != idx) {
                        activeTab = idx
                        renderContent(null)
                    } else {
                        updateTabHighlight()
                    }
                }
            }
            tabButtons.add(btn)
            rail.addView(btn)
        }
        rail.addView(tabSpacer)
        rail.addView(closeBtn)

        outer.addView(rail)
        outer.addView(rightPane)
        renderContent(null)

        dialog = AlertDialog.Builder(context, themeManager.dialogThemeRes(theme))
            .setView(outer)
            .create()
        closeBtn.setOnClickListener { dialog.dismiss() }
        dialog.setOnShowListener {
            val maxW = dp(680)
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setLayout(
                minOf(maxW, (context.resources.displayMetrics.widthPixels * 0.92f).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.let { onAttachFocusRing?.invoke(it) }
            tabButtons.firstOrNull()?.requestFocus()
        }
        dialog.show()
    }
}
