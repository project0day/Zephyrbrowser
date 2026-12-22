package com.zephyr.browser

import androidx.core.text.HtmlCompat
import com.zephyr.browser.db.AppDb

/** Page titles that arrive as HTML source ("AL&#39;in"), as in bookmark files. */
object HtmlText {

    private val ENTITY = Regex("&(#\\d+|#[xX][0-9a-fA-F]+|[a-zA-Z]+\\d*);")

    fun decode(s: String): String =
        if (!ENTITY.containsMatchIn(s)) s
        else HtmlCompat.fromHtml(s.replace("<", "&lt;"), HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()

    /** Puts right the bookmarks imported before titles were decoded. */
    suspend fun repairBookmarks(db: AppDb) {
        for (b in db.bookmarkDao().withEntities()) {
            val title = decode(b.title)
            if (title.isNotEmpty() && title != b.title) db.bookmarkDao().rename(b.id, title)
        }
    }
}
