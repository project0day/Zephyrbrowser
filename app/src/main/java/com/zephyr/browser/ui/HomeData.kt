package com.zephyr.browser.ui

import android.content.Context
import com.zephyr.browser.Prefs
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.BookmarkEntity
import com.zephyr.browser.db.HistoryEntity
import com.zephyr.browser.db.QuickSiteEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * What the home page shows from the database. It is loaded at app start and
 * refreshed by every home reload, so the home draws its sites and feeds at once
 * instead of waiting for Room on a cold start.
 */
internal object HomeData {

    data class Snapshot(
        val quick: List<QuickSiteEntity>,
        val recents: List<HistoryEntity>,
        val bookmarks: List<BookmarkEntity>,
    )

    private const val RECENT_WINDOW_MS = 7L * 24 * 3600 * 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The last snapshot read, or null before the first read finished. */
    @Volatile
    var latest: Snapshot? = null
        private set

    /** Starts the first read in the background; called from Application.onCreate. */
    fun warmUp(context: Context) {
        val app = context.applicationContext
        scope.launch { load(app) }
    }

    /** Reads a fresh snapshot (on the caller's IO context) and keeps it as [latest]. */
    suspend fun load(context: Context): Snapshot {
        val db = AppDb.get(context.applicationContext)
        val quick = try { db.quickSiteDao().allOnce() } catch (_: Exception) { emptyList() }
        val since = System.currentTimeMillis() - RECENT_WINDOW_MS
        val recents = try { db.historyDao().recentSince(since, Prefs.homeFeedCount) } catch (_: Exception) { emptyList() }
        // the private home shows the same bookmarks: they are the user's picks, not history
        val bookmarks = try {
            db.bookmarkDao().regular(if (Prefs.homeFeedMode == 1) Int.MAX_VALUE else Prefs.homeFeedCount)
        } catch (_: Exception) { emptyList() }
        return Snapshot(quick, recents, bookmarks).also { latest = it }
    }
}
