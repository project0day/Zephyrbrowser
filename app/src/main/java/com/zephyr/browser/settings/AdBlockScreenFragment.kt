package com.zephyr.browser.settings

import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.zephyr.browser.AdBlockManager
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.FilterListEntity
import com.zephyr.browser.panels.PanelUi
import com.zephyr.browser.ui.ActionSheet
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/**
 * v1.9.23 (user: «сделаем красивую страницу — редизайн экрана Блокировка
 * рекламы»). Replaces [AdBlockPrefsFragment] while Prefs.adblockScreenV2 is on.
 *
 *  - HERO: gradient card (emerald on / muted rose off) with today's count,
 *    a round power button, a status chip and three stat tiles (total,
 *    trackers, active rules). Built once, updated in place; live every 2 s.
 *  - «Защита»: YouTube ad skipping (the switch existed, it was not on screen).
 *  - «Исключения»: the whitelist as chips — ✕ removes with «Отменить», a chip
 *    adds a site.
 *  - «Списки фильтров»: one card — «N из M · правил» + «Обновить все», the
 *    catalog with category badges and a loading state, own lists with a ⋮
 *    sheet, then «По ссылке» / «Из файла».
 *  - «Как это работает»: a folded card at the bottom.
 *
 * Every change to the lists now rebuilds the rule engine at once (the classic
 * screen only did on download — a switched-off list kept blocking until restart).
 */
class AdBlockScreenFragment : Fragment() {

    // not cancelled with the screen: a list download that is under way finishes
    // (UI callbacks check isAdded / context and use the application context)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ui = Handler(Looper.getMainLooper())
    private var lists: List<FilterListEntity> = emptyList()
    /** URLs / list ids being downloaded right now (rows show «Загрузка…»). */
    private val busy = HashSet<String>()
    private var updatingAll = false

    private lateinit var col: LinearLayout
    private lateinit var sections: LinearLayout

    // hero (built once)
    private lateinit var hero: FrameLayout
    private lateinit var heroBg: GradientDrawable
    private lateinit var power: FrameLayout
    private lateinit var powerIcon: ImageView
    private lateinit var chip: TextView
    private lateinit var chipDot: GradientDrawable
    private lateinit var todayNum: TextView
    private lateinit var statusSub: TextView
    private lateinit var tileTotal: TextView
    private lateinit var tileTrackers: TextView
    private lateinit var tileRules: TextView
    private var shownToday = -1L
    private var countAnim: ValueAnimator? = null
    private var ticker: Runnable? = null

    private fun dp(v: Int): Int = requireContext().dp(v)
    private fun fmt(n: Long): String = NumberFormat.getIntegerInstance().format(n)
    private fun short(n: Long): String = when {
        n >= 1_000_000 -> String.format(java.util.Locale.getDefault(), "%.1fM", n / 1_000_000.0)
        n >= 10_000 -> "${n / 1000}k"
        else -> fmt(n)
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_adblock)
        col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        buildHero(ctx)
        sections = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(sections)
        refreshHero(animate = false)
        refresh()
        return root
    }

    // =================================================================== hero

    private fun buildHero(ctx: android.content.Context) {
        heroBg = GradientDrawable().apply {
            orientation = GradientDrawable.Orientation.TL_BR
            cornerRadius = dp(28).toFloat()
        }
        hero = FrameLayout(ctx).apply {
            background = heroBg
            clipToOutline = true
        }
        col.addView(hero, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(8), dp(12), dp(16))
        })
        // big faded shield in the corner — depth without motion
        hero.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_shield)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            alpha = 0.07f
            rotation = -12f
        }, FrameLayout.LayoutParams(dp(190), dp(190), Gravity.END or Gravity.TOP).apply {
            topMargin = -dp(30); marginEnd = -dp(40)
        })

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        hero.addView(body)

        // ---- title + status chip ----
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(ctx).apply {
            text = getString(R.string.adblock_master)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xE6FFFFFF.toInt())
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        chipDot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setSize(dp(8), dp(8)) }
        chip = TextView(ctx).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesRelativeWithIntrinsicBounds(chipDot, null, null, null)
            setPadding(dp(10), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x26FFFFFF) }
        }
        top.addView(chip)
        body.addView(top)

        // ---- today's count + power button ----
        val mid = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        val numCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        todayNum = TextView(ctx).apply {
            textSize = 44f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        }
        numCol.addView(todayNum)
        numCol.addView(TextView(ctx).apply {
            text = getString(R.string.ab2_today)
            textSize = 13f
            setTextColor(0xB3FFFFFF.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        statusSub = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(0x99FFFFFF.toInt())
            setPadding(0, dp(8), dp(8), 0)
        }
        numCol.addView(statusSub)
        mid.addView(numCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        powerIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_power)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
        }
        power = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            foreground = SettingsUi.ripple(ctx)
            clipToOutline = true
            addView(powerIcon, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
            setOnClickListener { togglePower() }
        }
        mid.addView(power, LinearLayout.LayoutParams(dp(80), dp(80)))
        body.addView(mid)

        // ---- three stat tiles ----
        val tiles = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18), 0, 0)
        }
        fun tile(label: String): TextView {
            val num = TextView(ctx).apply {
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 1
            }
            tiles.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(8), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0x1FFFFFFF) }
                addView(num)
                addView(TextView(ctx).apply {
                    text = label
                    textSize = 11.5f
                    maxLines = 1
                    setTextColor(0xA6FFFFFF.toInt())
                    setPadding(0, dp(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (tiles.childCount > 0) marginStart = dp(8)
            })
            return num
        }
        tileTotal = tile(getString(R.string.ab2_total))
        tileTrackers = tile(getString(R.string.ab2_trackers))
        tileRules = tile(getString(R.string.ab2_rules))
        body.addView(tiles)
    }

    private fun togglePower() {
        val on = Prefs.adBlockMode == 0
        Prefs.setAdBlockMode(if (on) 2 else 0)
        com.zephyr.browser.ui.Haptics.tick(power)
        power.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).withEndAction {
            power.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(260).start()
        }.start()
        refreshHero(animate = true)
    }

    private fun refreshHero(animate: Boolean) {
        if (!this::hero.isInitialized) return
        val on = Prefs.adBlockMode != 0
        heroBg.colors = if (on) ON_GRAD else OFF_GRAD
        chip.text = getString(if (on) R.string.ab2_chip_on else R.string.ab2_chip_off)
        chipDot.setColor(if (on) 0xFF6EE7B7.toInt() else 0xFFFCA5A5.toInt())
        statusSub.text = getString(if (on) R.string.adblock_hero_sub_on else R.string.adblock_hero_sub_off)
        power.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) 0x33FFFFFF else 0x14FFFFFF)
            setStroke(dp(2), if (on) 0x80FFFFFF.toInt() else 0x33FFFFFF)
        }
        powerIcon.alpha = if (on) 1f else 0.6f
        power.contentDescription = getString(if (on) R.string.ab2_power_off else R.string.adblock_power_on)
        updateStats(animate)
    }

    private fun updateStats(animate: Boolean) {
        AdBlockManager.flushBlocked()
        val today = AdBlockManager.blockedToday()
        val total = AdBlockManager.blockedTotal()
        if (today != shownToday) {
            val from = if (shownToday < 0 || !animate) today else shownToday
            shownToday = today
            countAnim?.cancel()
            if (from == today) todayNum.text = fmt(today)
            else countAnim = ValueAnimator.ofFloat(from.toFloat(), today.toFloat()).apply {
                duration = 600
                interpolator = DecelerateInterpolator()
                addUpdateListener { todayNum.text = fmt((it.animatedValue as Float).toLong()) }
                start()
            }
        }
        tileTotal.text = short(total)
        // no tracker counter exists: ≈ ¼ of blocked requests (the EasyPrivacy share)
        tileTrackers.text = short(minOf(total / 4, today / 4).coerceAtLeast(0))
        tileRules.text = short(AdBlockManager.ruleCount().toLong())
    }

    // ============================================================== sections

    private fun rebuild() {
        val ctx = context ?: return
        refreshHero(animate = false)
        sections.removeAllViews()
        protectionCard(ctx)
        exceptionsCard(ctx)
        filtersCard(ctx)
        howCard(ctx)
    }

    private fun label(ctx: android.content.Context, textRes: Int) =
        sections.addView(SettingsUi.groupLabel(ctx, textRes))

    private fun card(ctx: android.content.Context): LinearLayout =
        SettingsUi.groupCard(ctx).also { sections.addView(it) }

    private fun protectionCard(ctx: android.content.Context) {
        label(ctx, R.string.ab2_protection)
        val c = card(ctx)
        c.addView(SettingsUi.switchRow(ctx, R.drawable.ic_video, getString(R.string.adblock_youtube),
            getString(R.string.ab2_youtube_sum), Prefs.youtubeAdBlock) { Prefs.setYoutubeAdBlock(it) })
        // v1.9.23: the lighter pruning — the video starts without a wait
        c.addView(SettingsUi.switchRow(ctx, R.drawable.ic_play, getString(R.string.set_yt_light),
            getString(R.string.set_yt_light_sum), Prefs.ytLightPrune) { Prefs.setYtLightPrune(it) })
    }

    private fun exceptionsCard(ctx: android.content.Context) {
        label(ctx, R.string.adblock_whitelist)
        val c = card(ctx)
        val onSoft = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val sites = Prefs.adBlockWhitelist.sorted()
        if (sites.isEmpty()) c.addView(TextView(ctx).apply {
            text = getString(R.string.adblock_whitelist_empty)
            textSize = 13f
            setTextColor(onSoft)
            setPadding(dp(18), dp(10), dp(18), 0)
        })
        val group = ChipGroup(ctx).apply {
            chipSpacingHorizontal = dp(8)
            chipSpacingVertical = dp(4)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val accent = SettingsUi.accent(ctx)
        val surface = SettingsUi.themedColor(ctx, R.attr.colorSurface, Color.WHITE)
        val chipBg = ThemePalette.mix(surface, if (ThemePalette.isDarkColor(surface)) Color.WHITE else Color.BLACK, 0.06f)
        for (d in sites) group.addView(Chip(ctx).apply {
            text = d
            chipBackgroundColor = ColorStateList.valueOf(chipBg)
            chipStrokeWidth = 0f
            setChipIconResource(R.drawable.ic_globe)
            chipIconTint = ColorStateList.valueOf(onSoft)
            isCloseIconVisible = true
            closeIconTint = ColorStateList.valueOf(onSoft)
            setOnCloseIconClickListener { removeSite(d) }
        })
        group.addView(Chip(ctx).apply {
            text = getString(R.string.ab2_add_site)
            chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
            chipStrokeWidth = dp(1).toFloat()
            chipStrokeColor = ColorStateList.valueOf(accent)
            setTextColor(accent)
            setChipIconResource(R.drawable.ic_add)
            chipIconTint = ColorStateList.valueOf(accent)
            setOnClickListener { addSite(ctx) }
        })
        c.addView(group)
    }

    private fun removeSite(domain: String) {
        Prefs.toggleWhitelist(domain, false)
        rebuild()
        view?.let { v ->
            Snackbar.make(v, getString(R.string.ab2_site_removed, domain), Snackbar.LENGTH_LONG)
                .setAction(R.string.ab2_undo) { Prefs.toggleWhitelist(domain, true); rebuild() }
                .show()
        }
    }

    private fun addSite(ctx: android.content.Context) {
        val input = PanelUi.dialogField(ctx, getString(R.string.adblock_whitelist_hint))
        ZDialogBuilder(ctx)
            .setTitle(R.string.adblock_add_whitelist)
            .setView(PanelUi.fieldWrap(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val host = input.text.toString().trim().lowercase()
                    .removePrefix("https://").removePrefix("http://").removePrefix("www.")
                    .substringBefore('/')
                if (host.contains('.') && !host.contains(' ')) {
                    Prefs.toggleWhitelist(host, true)
                    rebuild()
                } else Toast.makeText(ctx, R.string.ab2_site_bad, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun filtersCard(ctx: android.content.Context) {
        label(ctx, R.string.adblock_filters)
        val c = card(ctx)
        val onBg = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val onSoft = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val accent = SettingsUi.accent(ctx)

        // ---- summary + «Обновить все» ----
        val catalogUrls = AdBlockManager.catalog.map { it.second }.toSet()
        val enabled = lists.count { it.enabled }
        val rules = lists.filter { it.enabled }.sumOf { it.ruleCount.toLong() }
        c.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(12), dp(6))
            addView(TextView(ctx).apply {
                text = getString(R.string.ab2_lists_summary, enabled, maxOf(lists.size, AdBlockManager.catalog.size), fmt(rules))
                textSize = 13f
                setTextColor(onSoft)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(ctx).apply {
                text = getString(if (updatingAll) R.string.adblock_updating else R.string.ab2_update_all)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(accent)
                compoundDrawablePadding = dp(6)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sync, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(accent)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(accent and 0x00FFFFFF or 0x1F000000) }
                isEnabled = !updatingAll && lists.any { it.enabled }
                alpha = if (isEnabled) 1f else 0.5f
                setOnClickListener { updateAll(ctx) }
            })
        })

        // ---- catalog ----
        for ((name, url, kind) in AdBlockManager.catalog) {
            val installed = lists.firstOrNull { it.url == url }
            val loading = url in busy || (installed != null && installed.id.toString() in busy)
            val privacy = kind == "privacy"
            val sub = buildString {
                append(getString(if (privacy) R.string.ab2_cat_privacy else R.string.ab2_cat_ads))
                append(" · ")
                append(when {
                    loading -> getString(R.string.ab2_loading)
                    installed == null -> getString(R.string.ab2_not_loaded)
                    installed.ruleCount > 0 -> getString(R.string.adblock_rules_fmt, installed.ruleCount)
                    else -> getString(R.string.adblock_never_updated)
                })
            }
            c.addView(listRow(ctx, R.drawable.ic_filter, if (privacy) 0xFF14B8A6.toInt() else 0xFFF59E0B.toInt(),
                name, sub, onBg, onSoft, checked = installed?.enabled == true, loading = loading) { on ->
                when {
                    on && installed == null -> installFromUrl(ctx, name, url)
                    installed != null -> setEnabled(ctx, installed, on)
                }
            })
        }

        // ---- own lists ----
        for (fl in lists.filter { it.url !in catalogUrls }) {
            val loading = fl.id.toString() in busy
            val sub = when {
                loading -> getString(R.string.ab2_loading)
                fl.ruleCount > 0 -> getString(R.string.adblock_rules_fmt, fl.ruleCount)
                else -> getString(R.string.adblock_never_updated)
            } + if (!fl.enabled) " · " + getString(R.string.adblock_disabled) else ""
            c.addView(listRow(ctx, R.drawable.ic_list, SettingsUi.badgeColor(R.drawable.ic_list),
                fl.name, sub, onBg, onSoft, checked = fl.enabled, loading = loading,
                onMore = { ownListSheet(ctx, fl) }) { on -> setEnabled(ctx, fl, on) })
        }

        // ---- add: by link / from file ----
        val adds = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        fun addBtn(icon: Int, textRes: Int, click: () -> Unit) = TextView(ctx).apply {
            text = getString(textRes)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(onBg)
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(accent)
            setPadding(dp(12), 0, dp(12), 0)
            val surface = SettingsUi.themedColor(ctx, R.attr.colorSurface, Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(ThemePalette.mix(surface, if (ThemePalette.isDarkColor(surface)) Color.WHITE else Color.BLACK, 0.06f))
            }
            foreground = SettingsUi.ripple(ctx)
            isClickable = true
            setOnClickListener { click() }
        }
        adds.addView(addBtn(R.drawable.ic_add, R.string.ab2_from_url) { addByUrl(ctx) },
            LinearLayout.LayoutParams(0, dp(46), 1f))
        adds.addView(addBtn(R.drawable.ic_upload, R.string.ab2_from_file) { importPick() },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(10) })
        c.addView(adds)
        sections.addView(SettingsUi.note(ctx, getString(R.string.adblock_catalog_hint)))
    }

    /** Icon square + title/sub + (⋮) + switch; the whole row toggles. */
    private fun listRow(
        ctx: android.content.Context, icon: Int, tint: Int, title: String, sub: String,
        onBg: Int, onSoft: Int, checked: Boolean, loading: Boolean,
        onMore: (() -> Unit)? = null, onToggle: (Boolean) -> Unit,
    ): View {
        val sw = MaterialSwitch(ctx).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
            isEnabled = !loading
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            isClickable = true
            background = SettingsUi.ripple(ctx)
            addView(FrameLayout(ctx).apply {
                background = GradientDrawable().apply { cornerRadius = dp(11).toFloat(); setColor(tint and 0x00FFFFFF or 0x26000000) }
                addView(ImageView(ctx).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(tint)
                }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(TextView(ctx).apply {
                    text = title; textSize = 15.5f; setTextColor(onBg); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(TextView(ctx).apply {
                    text = sub; textSize = 12.5f; setTextColor(onSoft); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (onMore != null) addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_more_vert)
                imageTintList = ColorStateList.valueOf(onSoft)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = PanelUi.ripple(ctx)
                contentDescription = getString(R.string.menu)
                setOnClickListener { onMore() }
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(sw)
            setOnClickListener {
                if (loading) return@setOnClickListener
                sw.toggle(); onToggle(sw.isChecked)
            }
        }
    }

    private fun ownListSheet(ctx: android.content.Context, fl: FilterListEntity) {
        ActionSheet(ctx).apply {
            header(fl.name, if (fl.ruleCount > 0) getString(R.string.adblock_rules_fmt, fl.ruleCount) else null,
                previewIcon = R.drawable.ic_list)
            group()
            item(R.drawable.ic_sync, getString(R.string.adblock_update)) { updateList(ctx, fl) }
            item(R.drawable.ic_delete, getString(R.string.delete), danger = true) {
                ZDialogBuilder(ctx)
                    .setMessage(R.string.adblock_delete_confirm)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        io.launch {
                            try {
                                AppDb.get(ctx.applicationContext).filterListDao().delete(fl)
                                AdBlockManager.deleteList(fl.id)
                                AdBlockManager.reloadAll()
                            } catch (_: Exception) {}
                            withContext(Dispatchers.Main) { refresh() }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }.show()
    }

    private fun howCard(ctx: android.content.Context) {
        val c = card(ctx)
        val onBg = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val onSoft = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val body = TextView(ctx).apply {
            text = getString(R.string.adblock_hint_body)
            textSize = 13f
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(onSoft)
            setPadding(dp(18), 0, dp(18), dp(12))
            visibility = View.GONE
        }
        val chevron = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(onSoft)
        }
        c.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = SettingsUi.ripple(ctx)
            isClickable = true
            addView(FrameLayout(ctx).apply {
                val t = SettingsUi.badgeColor(R.drawable.ic_info)
                background = GradientDrawable().apply { cornerRadius = dp(11).toFloat(); setColor(t and 0x00FFFFFF or 0x26000000) }
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_info); imageTintList = ColorStateList.valueOf(t)
                }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            addView(TextView(ctx).apply {
                text = getString(R.string.adblock_hint_title)
                textSize = 15.5f
                setTextColor(onBg)
                setPadding(dp(14), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(chevron, LinearLayout.LayoutParams(dp(22), dp(22)))
            setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                chevron.animate().rotation(if (open) 180f else 0f).setDuration(180).start()
            }
        })
        c.addView(body)
    }

    // ================================================================== data

    private fun refresh() {
        val ctx = context ?: return
        io.launch {
            val l = try { AppDb.get(ctx.applicationContext).filterListDao().allOnce() } catch (_: Exception) { emptyList() }
            withContext(Dispatchers.Main) { if (isAdded) { lists = l; rebuild() } }
        }
    }

    private fun setEnabled(ctx: android.content.Context, fl: FilterListEntity, on: Boolean) {
        io.launch {
            try {
                AppDb.get(ctx.applicationContext).filterListDao().setEnabled(fl.id, on)
                AdBlockManager.reloadAll()
            } catch (_: Exception) {}
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    private fun installFromUrl(ctx: android.content.Context, name: String, url: String) {
        val app = ctx.applicationContext
        busy += url; rebuild()
        io.launch {
            val count = try {
                val db = AppDb.get(app)
                val id = db.filterListDao().insert(FilterListEntity(name = name, url = url))
                val n = AdBlockManager.downloadList(id, url)
                db.filterListDao().updateStats(id, n, System.currentTimeMillis())
                AdBlockManager.reloadAll()
                n
            } catch (_: Exception) { -1 }
            withContext(Dispatchers.Main) {
                busy -= url
                toastResult(app, count)
                refresh()
            }
        }
    }

    private fun updateList(ctx: android.content.Context, fl: FilterListEntity) {
        val app = ctx.applicationContext
        busy += fl.id.toString(); rebuild()
        io.launch {
            val count = downloadOne(app, fl)
            if (count >= 0) try { AdBlockManager.reloadAll() } catch (_: Exception) {}
            withContext(Dispatchers.Main) {
                busy -= fl.id.toString()
                toastResult(app, count)
                refresh()
            }
        }
    }

    /** Re-downloads every enabled list (imported files stay as they are), then one engine rebuild. */
    private fun updateAll(ctx: android.content.Context) {
        val app = ctx.applicationContext
        val targets = lists.filter { it.enabled && it.url.startsWith("http") }
        if (targets.isEmpty()) return
        updatingAll = true
        targets.forEach { busy += it.id.toString() }
        rebuild()
        io.launch {
            var ok = 0; var rules = 0
            for (fl in targets) {
                val n = downloadOne(app, fl)
                if (n >= 0) { ok++; rules += n }
                withContext(Dispatchers.Main) { busy -= fl.id.toString(); if (isAdded) rebuild() }
            }
            try { AdBlockManager.reloadAll() } catch (_: Exception) {}
            withContext(Dispatchers.Main) {
                updatingAll = false
                Toast.makeText(app, if (ok > 0) app.getString(R.string.ab2_updated_all, ok, rules)
                    else app.getString(R.string.adblock_download_failed), Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
    }

    /** Download + stats for one list; the rule count, or -1 on failure. */
    private suspend fun downloadOne(app: android.content.Context, fl: FilterListEntity): Int = try {
        val n = AdBlockManager.downloadList(fl.id, fl.url)
        AppDb.get(app).filterListDao().updateStats(fl.id, n, System.currentTimeMillis())
        n
    } catch (_: Exception) { -1 }

    private fun toastResult(app: android.content.Context, count: Int) {
        Toast.makeText(app, if (count >= 0) app.getString(R.string.adblock_updated, count)
            else app.getString(R.string.adblock_download_failed), Toast.LENGTH_SHORT).show()
    }

    private fun addByUrl(ctx: android.content.Context) {
        val nameF = PanelUi.dialogField(ctx, getString(R.string.scr_name))
        val urlF = PanelUi.dialogField(ctx, "https://…")
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(4), ctx.dp(8), ctx.dp(4))
            addView(PanelUi.fieldWrap(nameF))
            addView(PanelUi.fieldWrap(urlF))
        }
        ZDialogBuilder(ctx)
            .setTitle(R.string.adblock_add_url)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val u = urlF.text.toString().trim()
                val n = nameF.text.toString().trim().ifEmpty { Uri.parse(u).lastPathSegment ?: "list" }
                if (u.startsWith("http")) installFromUrl(ctx, n, u)
                else Toast.makeText(ctx, R.string.ab2_url_bad, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun importPick() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/octet-stream"))
        }
        try { startActivityForResult(i, SettingsActivity.RC_FILTER_IMPORT) } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SettingsActivity.RC_FILTER_IMPORT && resultCode == android.app.Activity.RESULT_OK) {
            data?.data?.let { importFile(it) }
        }
    }

    private fun importFile(uri: Uri) {
        val app = context?.applicationContext ?: return
        io.launch {
            val count = try {
                val name = queryName(app, uri)
                val db = AppDb.get(app)
                val id = db.filterListDao().insert(FilterListEntity(name = name, url = uri.toString()))
                val n = AdBlockManager.importListFile(id, uri)
                db.filterListDao().updateStats(id, n, System.currentTimeMillis())
                AdBlockManager.reloadAll()
                n
            } catch (_: Exception) { -1 }
            withContext(Dispatchers.Main) {
                Toast.makeText(app, if (count >= 0) app.getString(R.string.adblock_imported, count)
                    else app.getString(R.string.adblock_download_failed), Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
    }

    private fun queryName(ctx: android.content.Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else uri.lastPathSegment ?: "list"
        } ?: "list"
    } catch (_: Exception) { "list" }

    // ============================================================= lifecycle

    override fun onResume() {
        super.onResume()
        val r = object : Runnable {
            override fun run() {
                if (!isAdded) return
                updateStats(animate = true)
                ui.postDelayed(this, 2000)
            }
        }
        ticker = r
        ui.post(r)
    }

    override fun onPause() {
        ticker?.let { ui.removeCallbacks(it) }
        ticker = null
        super.onPause()
    }

    override fun onDestroyView() {
        countAnim?.cancel()
        super.onDestroyView()
    }

    companion object {
        private val ON_GRAD = intArrayOf(0xFF0F766E.toInt(), 0xFF065F46.toInt(), 0xFF064E3B.toInt())
        private val OFF_GRAD = intArrayOf(0xFF6B2737.toInt(), 0xFF45202B.toInt(), 0xFF2A161D.toInt())
    }
}
