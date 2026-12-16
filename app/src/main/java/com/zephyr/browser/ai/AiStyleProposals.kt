package com.zephyr.browser.ai

import android.content.Context
import com.zephyr.browser.Prefs
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.ui.HomeBackground
import org.json.JSONObject

/**
 * v1.9.23 (user: «подключи ИИ-агента, чтобы по моему запросу собирал тему под
 * мой вкус — скажу „в стиле Kiwi“, он соберёт, она будет в темах, и в диалоге
 * придёт карточка: применить или отмена»; «и фон тоже»).
 *
 * What the assistant designs is a PROPOSAL: an app theme (four colours, saved
 * to the theme gallery straight away), a home-screen background (a colour or
 * a two-colour gradient), or both. Nothing changes on screen until the user
 * taps «Применить» on the card under the answer.
 *
 * The card is tied to the answer by a marker, [[zephyr-style:<id>]], that the
 * chat appends to the assistant's text when the turn ends ([attachMarkers]) —
 * the model does not have to repeat anything. The marker survives in the saved
 * chat, so the card (and whether it was applied) is still there next time.
 */
object AiStyleProposals {

    const val PENDING = 0
    const val APPLIED = 1
    const val DISMISSED = 2

    data class Proposal(
        val id: Long,
        val name: String,
        /** The theme saved to the gallery, or null for a background-only proposal. */
        val themeId: Long,
        /** Home background: 0 = none in this proposal; [homeTo] 0 = plain colour. */
        val homeFrom: Int,
        val homeTo: Int,
        val homeDir: Int,
        val state: Int,
    ) {
        val hasTheme get() = themeId != 0L
        val hasHome get() = homeFrom != 0

        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("theme", themeId)
            .put("hf", homeFrom).put("ht", homeTo).put("hd", homeDir).put("st", state)

        companion object {
            fun fromJson(o: JSONObject) = Proposal(
                o.getLong("id"), o.optString("name"), o.optLong("theme"),
                o.optInt("hf"), o.optInt("ht"), o.optInt("hd"), o.optInt("st"))
        }
    }

    val MARKER = Regex("""\[\[zephyr-style:(\d+)]]""")
    fun marker(id: Long) = "[[zephyr-style:$id]]"

    private const val PREFS = "zephyr_ai_styles"
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Proposals made during the answer being generated; the chat drains them. */
    private val turn = ArrayList<Long>()

    // ------------------------------------------------------------ creation

    /**
     * Saves a proposal. A theme is added to the gallery at once (not activated),
     * so it is also there under Settings → Appearance → Themes.
     */
    fun create(
        ctx: Context, name: String,
        theme: ThemePalette.CustomTheme?,
        homeFrom: Int, homeTo: Int, homeDir: Int,
    ): Proposal {
        val id = System.currentTimeMillis()
        if (theme != null) ThemePalette.save(ctx, theme.copy(id = id))
        val p = Proposal(id, name, if (theme != null) id else 0L, homeFrom, homeTo, homeDir.coerceIn(0, 3), PENDING)
        put(ctx, p)
        synchronized(turn) { turn += id }
        return p
    }

    fun get(ctx: Context, id: Long): Proposal? = try {
        sp(ctx).getString(id.toString(), null)?.let { Proposal.fromJson(JSONObject(it)) }
    } catch (_: Exception) { null }

    private fun put(ctx: Context, p: Proposal) {
        sp(ctx).edit().putString(p.id.toString(), p.toJson().toString()).apply()
    }

    // ------------------------------------------------------------ the chat

    /** Forget proposals of an answer that never finished (called as a request starts). */
    fun beginTurn() = synchronized(turn) { turn.clear() }

    /** [text] plus a marker for every proposal of this turn it does not carry yet. */
    fun attachMarkers(text: String): String {
        val ids = synchronized(turn) { ArrayList(turn).also { turn.clear() } }
        val missing = ids.filter { !text.contains(marker(it)) }
        if (missing.isEmpty()) return text
        return text.trimEnd() + "\n\n" + missing.joinToString("\n") { marker(it) }
    }

    /** The prose without markers (display, copy, share, notifications). */
    fun strip(text: String): String = MARKER.replace(text, "").trimEnd()

    fun idsIn(text: String): List<Long> =
        MARKER.findAll(text).mapNotNull { it.groupValues[1].toLongOrNull() }.distinct().toList()

    // ------------------------------------------------------------ the card

    /**
     * Applies [p]: activates its theme and/or sets the home background.
     * @return true when the app theme changed (the caller re-themes the window)
     */
    fun apply(ctx: Context, p: Proposal): Boolean {
        var themeChanged = false
        if (p.hasTheme && ThemePalette.all(ctx).any { it.id == p.themeId }) {
            // the theme's own accent, not an accent override picked earlier
            Prefs.setCustomAccent(0)
            ThemePalette.activate(ctx, p.themeId)
            themeChanged = true
        }
        if (p.hasHome) {
            if (p.homeTo != 0) HomeBackground.setGradient(p.homeFrom, p.homeTo)
            else HomeBackground.setPlain(p.homeFrom)
            Prefs.setHomeBgAngle(p.homeDir)
        }
        put(ctx, p.copy(state = APPLIED))
        return themeChanged
    }

    /** «Отмена»: the card closes; a theme that was never applied leaves the gallery. */
    fun dismiss(ctx: Context, p: Proposal) {
        if (p.hasTheme && ThemePalette.activeId(ctx) != p.themeId) ThemePalette.delete(ctx, p.themeId)
        put(ctx, p.copy(state = DISMISSED))
    }

    /** The theme of [p] as saved (null when it was deleted from the gallery since). */
    fun theme(ctx: Context, p: Proposal): ThemePalette.CustomTheme? =
        if (p.hasTheme) ThemePalette.all(ctx).firstOrNull { it.id == p.themeId } else null
}
