package com.zephyr.browser.settings

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import com.zephyr.browser.R
import com.zephyr.browser.SiteDefaults
import com.zephyr.browser.SiteExceptions
import com.zephyr.browser.SitePermissionStore
import com.zephyr.browser.SiteSetting
import com.zephyr.browser.SiteState
import com.zephyr.browser.Urls
import com.zephyr.browser.panels.PanelUi
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Labels of [SiteState] values, in the words of each setting. */
object SiteStateText {

    fun of(ctx: Context, s: SiteSetting, state: Int): String = ctx.getString(
        when {
            state == SiteState.ASK -> R.string.st_ask
            s == SiteSetting.SOUND && state == SiteState.BLOCK -> R.string.st_muted
            s == SiteSetting.DESKTOP -> if (state == SiteState.ALLOW) R.string.st_on else R.string.st_off
            state == SiteState.ALLOW -> R.string.st_allow
            else -> R.string.st_block
        })

    /** The values a site exception may take: a site is either allowed or not. */
    val SITE_CHOICES = listOf(SiteState.ALLOW, SiteState.BLOCK)
}

/** Base for the three site-settings screens: a column rebuilt from data loaded off the main thread. */
abstract class SiteScreen : Fragment() {

    protected val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    protected lateinit var col: LinearLayout

    abstract val titleRes: Int
    protected open val titleText: String? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val root = titleText?.let { act.buildScreen(it) } ?: act.buildScreen(titleRes)
        col = SettingsUi.screen(requireContext())
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        reload()
        return root
    }

    override fun onDestroyView() {
        ui.coroutineContext[kotlinx.coroutines.Job]?.cancelChildren()
        super.onDestroyView()
    }

    /** Back on top after a screen opened from this one: show what changed there. */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && view != null) reload()
    }

    /** Loads with [load] on IO, then rebuilds the column with [build]. */
    protected fun <T> refresh(load: suspend (Context) -> T, build: (Context, T) -> Unit) {
        val ctx = context?.applicationContext ?: return
        ui.launch {
            val data = withContext(Dispatchers.IO) { load(ctx) }
            val c = context ?: return@launch
            col.removeAllViews()
            build(c, data)
            SettingsUi.autoGroup(col)
        }
    }

    abstract fun reload()

    protected fun open(f: Fragment) { (activity as? SettingsActivity)?.push(f) }

    /** Runs a change on IO, then shows the new state. */
    protected fun change(block: suspend (Context) -> Unit) {
        val ctx = context?.applicationContext ?: return
        ui.launch {
            withContext(Dispatchers.IO) { block(ctx) }
            reload()
        }
    }
}

/** Settings → Site settings: every setting with its default, and every site that has its own. */
class SiteSettingsFragment : SiteScreen() {

    override val titleRes = R.string.set_site

    override fun reload() = refresh({ SiteExceptions.sites(it) }) { ctx, sites ->
        col.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_website, getString(R.string.ss_all_sites),
            resources.getQuantityString(R.plurals.ss_sites_count, sites.size, sites.size)) {
            open(AllSitesFragment())
        })
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.ss_group_permissions)))
        for (s in SiteSetting.PERMISSIONS) col.addView(categoryRow(ctx, s))
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.ss_group_content)))
        for (s in SiteSetting.CONTENT) col.addView(categoryRow(ctx, s))
        col.addView(SettingsUi.note(ctx, R.string.ss_unsupported))
    }

    private fun categoryRow(ctx: Context, s: SiteSetting): View =
        SettingsUi.clickRowSummary(ctx, s.icon, getString(s.title), SiteStateText.of(ctx, s, SiteDefaults.get(s))) {
            open(SiteCategoryFragment.of(s))
        }
}

/** One setting: the default for all sites, then the sites that differ. */
class SiteCategoryFragment : SiteScreen() {

    private val setting: SiteSetting
        get() = SiteSetting.valueOf(requireArguments().getString(ARG)!!)

    override val titleRes = R.string.set_site
    override val titleText: String? get() = getString(setting.title)

    override fun reload() = refresh({ SiteExceptions.of(it, setting) }) { ctx, sites ->
        val s = setting
        col.addView(SettingsUi.note(ctx, getString(s.about)))
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.ss_default_title)))
        val options = s.defaults
        col.addView(SettingsUi.choiceRow(ctx, s.icon, getString(s.title),
            options.map { SiteStateText.of(ctx, s, it) }.toTypedArray(),
            options.indexOf(SiteDefaults.get(s)).coerceAtLeast(0)) { i ->
            SiteDefaults.set(s, options[i])
        })
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.ss_exceptions)))
        if (sites.isEmpty()) col.addView(SettingsUi.note(ctx, R.string.ss_no_exceptions))
        for ((url, state) in sites) {
            col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_website, Urls.domainOf(url), SiteStateText.of(ctx, s, state)) {
                pickForSite(ctx, s, url)
            })
        }
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_add, getString(R.string.ss_add_site)) { addSite(ctx, s) })
    }

    private fun pickForSite(ctx: Context, s: SiteSetting, url: String) {
        val choices = SiteStateText.SITE_CHOICES
        val labels = (choices.map { SiteStateText.of(ctx, s, it) } + getString(R.string.ss_remove)).toTypedArray()
        ZDialogBuilder(ctx)
            .setTitle(Urls.domainOf(url))
            .setItems(labels) { _, which ->
                change { SiteExceptions.update(it, url, s, choices.getOrNull(which)) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addSite(ctx: Context, s: SiteSetting) {
        val input = PanelUi.dialogField(ctx, getString(R.string.site_domain_hint))
        ZDialogBuilder(ctx)
            .setTitle(R.string.ss_add_site)
            .setView(PanelUi.fieldWrap(input))
            .setPositiveButton(R.string.ok) { _, _ ->
                val host = input.text.toString().trim().removePrefix("https://").removePrefix("http://").trim('/')
                if (host.contains('.') && !host.contains(' ')) pickForSite(ctx, s, "https://$host")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private const val ARG = "setting"
        fun of(s: SiteSetting) = SiteCategoryFragment().apply { arguments = Bundle().apply { putString(ARG, s.name) } }
    }
}

/** Every site with its own settings. */
class AllSitesFragment : SiteScreen() {

    override val titleRes = R.string.ss_all_sites

    override fun reload() = refresh({ SiteExceptions.sites(it) }) { ctx, sites ->
        if (sites.isEmpty()) col.addView(SettingsUi.note(ctx, R.string.ss_no_exceptions))
        for ((domain, changed) in sites) {
            col.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_website, domain,
                changed.joinToString(", ") { getString(it.title) }) {
                open(SiteDetailFragment.of("https://$domain"))
            })
        }
        if (sites.isNotEmpty()) col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_delete, getString(R.string.ss_reset_all)) {
            ZDialogBuilder(ctx)
                .setTitle(R.string.ss_reset_all)
                .setMessage(R.string.ss_reset_all_msg)
                .setPositiveButton(R.string.sp_reset) { _, _ ->
                    change { c -> sites.keys.forEach { SiteExceptions.reset(c, "https://$it") } }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        })
    }
}

/** One site: each setting with the site's value or the default. */
class SiteDetailFragment : SiteScreen() {

    private val url: String get() = requireArguments().getString(ARG)!!

    override val titleRes = R.string.set_site
    override val titleText: String? get() = Urls.domainOf(url)

    override fun reload() = refresh({ ctx ->
        val perms = SitePermissionStore.all(ctx).firstOrNull { Urls.domainOf(it.origin) == Urls.domainOf(url) }
        perms to SiteExceptions.content(ctx, Urls.domainOf(url))
    }) { ctx, (perms, content) ->
        for ((header, list) in listOf(R.string.ss_group_permissions to SiteSetting.PERMISSIONS,
                R.string.ss_group_content to SiteSetting.CONTENT)) {
            col.addView(SettingsUi.sectionHeader(ctx, getString(header)))
            for (s in list) {
                val own = s.exception(perms, content)
                val value = own?.let { SiteStateText.of(ctx, s, it) }
                    ?: getString(R.string.st_default, SiteStateText.of(ctx, s, SiteDefaults.get(s)))
                col.addView(SettingsUi.clickRow(ctx, s.icon, getString(s.title), value) {
                    val choices = SiteStateText.SITE_CHOICES
                    val labels = (listOf(getString(R.string.st_default, SiteStateText.of(ctx, s, SiteDefaults.get(s)))) +
                        choices.map { SiteStateText.of(ctx, s, it) }).toTypedArray()
                    ZDialogBuilder(ctx)
                        .setTitle(getString(s.title))
                        .setItems(labels) { _, which ->
                            val target = perms?.origin ?: url
                            change { SiteExceptions.update(it, target, s, if (which == 0) null else choices[which - 1]) }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                })
            }
        }
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_delete, getString(R.string.ss_reset_site)) {
            change { SiteExceptions.reset(it, url) }
        })
    }

    companion object {
        private const val ARG = "url"
        fun of(url: String) = SiteDetailFragment().apply { arguments = Bundle().apply { putString(ARG, url) } }
    }
}
