package com.zephyr.browser.ai

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import kotlin.math.max
import kotlin.math.min

/**
 * v1.9.23 (user: «сделать дозатор появления ответа не резко а потихоньку»).
 *
 * The network hands a streamed answer over in uneven chunks — nothing for a
 * second, then three lines at once. Painting each chunk as it lands makes the
 * text jump. This sits between the stream and the TextView: [update] only
 * moves the target, and a frame callback reveals the text towards it at a
 * steady pace, with the newest few characters fading in.
 *
 * The pace adapts: a calm [BASE_CPS] while the model trickles, but never
 * more than [CATCH_UP_S] behind it, so a long burst drains quickly instead
 * of the reveal lagging seconds behind a finished answer.
 *
 * [sink] receives what is to be shown; the owner decides how it is shown.
 */
class AiTypewriter(
    private val color: Int,
    private val sink: (CharSequence, String) -> Unit
) : Choreographer.FrameCallback {

    private var target = ""
    private var shown = 0
    private var carry = 0f
    private var lastNs = 0L
    private var running = false
    private var whenCaughtUp: (() -> Unit)? = null

    /** Characters still waiting to be revealed. */
    val pending: Boolean get() = shown < target.length || running

    fun update(text: String) {
        // the stream only grows; anything else (a rewrite) restarts from the common prefix
        if (!text.startsWith(target.substring(0, min(shown, target.length)))) {
            shown = commonPrefix(target, text)
        }
        target = text
        if (shown > target.length) shown = target.length
        if (shown < target.length) start() else emit()
    }

    /** Show [text] at once — no animation, e.g. when a window re-attaches. */
    fun snap(text: String) {
        cancel()
        target = text; shown = text.length; carry = 0f
        emit()
    }

    /** Run [then] once everything has been revealed (at once if it already is). */
    fun finish(then: () -> Unit) {
        if (shown >= target.length && !running) { then(); return }
        whenCaughtUp = then
        start()
    }

    /** Drop the animation without calling anything back. */
    fun cancel() {
        if (running) Choreographer.getInstance().removeFrameCallback(this)
        running = false
        whenCaughtUp = null
    }

    private fun start() {
        if (running) return
        running = true
        lastNs = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val dt = if (lastNs == 0L) 1f / 60f
                 else ((frameTimeNanos - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = frameTimeNanos
        val backlog = target.length - shown
        val cps = max(BASE_CPS, backlog / CATCH_UP_S)
        carry += cps * dt
        val step = carry.toInt()
        carry -= step
        if (step > 0) {
            shown = min(target.length, shown + step)
            // never split a surrogate pair (emoji)
            if (shown in 1 until target.length && Character.isHighSurrogate(target[shown - 1])) shown++
        }
        emit()
        if (shown < target.length) {
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            running = false
            carry = 0f
            emit()  // final paint without the fading tail
            whenCaughtUp?.let { whenCaughtUp = null; it() }
        }
    }

    private fun emit() {
        val plain = target.substring(0, shown)
        if (!running || plain.isEmpty()) { sink(plain, plain); return }
        val span = SpannableString(plain)
        val tail = min(FADE_CHARS, plain.length)
        val base = Color.alpha(color)
        for (i in 0 until tail) {
            // the last character is the faintest
            val k = (i + 1).toFloat() / (tail + 1)
            val a = (base * k).toInt()
            val pos = plain.length - 1 - i
            span.setSpan(
                ForegroundColorSpan((color and 0x00FFFFFF) or (a shl 24)),
                pos, pos + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        sink(span, plain)
    }

    private fun commonPrefix(a: String, b: String): Int {
        val n = min(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    private companion object {
        const val BASE_CPS = 55f      // calm typing pace, characters per second
        const val CATCH_UP_S = 0.6f   // never further behind the stream than this
        const val FADE_CHARS = 10
    }
}
