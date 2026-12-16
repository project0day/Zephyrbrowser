package com.zephyr.browser

import android.content.Context
import java.io.File

/**
 * v1.9.22: remembers that the last run ended in a crash, so the next start
 * can offer the tabs back even when «restore tabs» is off.
 *
 * The crash handler in [App] calls [markCrashed]. MainActivity calls
 * [consume] once at start-up. The session file itself is kept up to date by
 * MainActivity (on pause and shortly after each page load).
 */
object CrashRecovery {
    private const val FLAG = "crash_pending.flag"

    fun markCrashed(ctx: Context) {
        try { File(ctx.filesDir, FLAG).writeText(System.currentTimeMillis().toString()) } catch (_: Throwable) {}
    }

    /** @return true once after a crash; the mark is removed. */
    fun consume(ctx: Context): Boolean {
        val f = File(ctx.filesDir, FLAG)
        if (!f.exists()) return false
        f.delete()
        return true
    }
}
