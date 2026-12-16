package com.zephyr.browser.files

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.ui.Haptics
import com.zephyr.browser.ui.MenuSheets
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.9.23 (user: «режим выделения в Файлах — Копировать, Сжать в ZIP, В корзину»).
 *
 * Long-press on a storage or media row starts a selection; the list then
 * toggles rows on tap and a floating bar acts on all of them at once. This file
 * holds the parts that do not need the activity: what a picked row is, the
 * selection itself, the file operations and the bars' views.
 * Behind [com.zephyr.browser.Prefs.filesMultiSelect].
 */

/** A row the selection acts on: a file on disk, or a MediaStore item read through its uri. */
sealed class Picked {
    abstract val key: String
    abstract val name: String

    class Disk(val file: File) : Picked() {
        override val key get() = "f:" + file.absolutePath
        override val name: String get() = file.name
    }

    class Media(val uri: Uri, override val name: String, val size: Long, val path: String) : Picked() {
        override val key get() = "m:$uri"
        /** The real file when it is reachable (all-files access), else null → read the uri. */
        fun fileOrNull(): File? = path.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.canRead() }
    }
}

/** The current selection (insertion order kept) and the copy clipboard. */
class FileSelection {
    private val picked = LinkedHashMap<String, Picked>()

    /** Copied rows waiting for «Вставить сюда»; null when nothing is copied. */
    var clip: List<Picked>? = null

    val active: Boolean get() = picked.isNotEmpty()
    val count: Int get() = picked.size
    val items: List<Picked> get() = picked.values.toList()

    operator fun contains(key: String): Boolean = key in picked

    fun toggle(p: Picked) {
        if (picked.remove(p.key) == null) picked[p.key] = p
    }

    fun selectAll(all: List<Picked>) {
        for (p in all) picked[p.key] = p
    }

    fun clear() = picked.clear()
}

/** Copy and zip for picked rows; the activity's trash and restore share the copy helpers. */
object FileOps {

    fun copyFile(src: File, dst: File): Boolean = try {
        dst.parentFile?.mkdirs()
        src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it, 64 * 1024) } }
        true
    } catch (_: Exception) { false }

    fun copyDir(src: File, dst: File): Boolean {
        if (!dst.exists() && !dst.mkdirs()) return false
        val kids = try { src.listFiles() } catch (_: Exception) { null } ?: return false
        var ok = true
        for (k in kids) {
            val t = File(dst, k.name)
            if (k.isDirectory) { if (!copyDir(k, t)) ok = false }
            else if (!copyFile(k, t)) ok = false
        }
        return ok
    }

    /** [dest], or «name (1).ext», «name (2).ext»… when it is taken. */
    fun uniqueTarget(dest: File): File {
        if (!dest.exists()) return dest
        val parent = dest.parentFile ?: return dest
        val name = dest.name
        val dot = name.lastIndexOf('.')
        for (i in 1 until 200) {
            val cand = if (dot > 0) File(parent, name.substring(0, dot) + " ($i)" + name.substring(dot))
                else File(parent, "$name ($i)")
            if (!cand.exists()) return cand
        }
        return File(parent, System.currentTimeMillis().toString() + "_" + name)
    }

    /** A folder cannot be copied into itself or anything below it. */
    private fun isInside(dir: File, src: File): Boolean {
        val d = dir.absolutePath + "/"
        val s = src.absolutePath + "/"
        return d.startsWith(s)
    }

    /** Copies every row into [dir]; returns (copied, failed). Runs on IO. */
    fun copyInto(ctx: Context, rows: List<Picked>, dir: File): Pair<Int, Int> {
        var ok = 0
        var bad = 0
        for (p in rows) {
            val done = when (p) {
                is Picked.Disk -> {
                    val src = p.file
                    if (!src.exists() || (src.isDirectory && isInside(dir, src))) false
                    else {
                        val dst = uniqueTarget(File(dir, src.name))
                        if (src.isDirectory) copyDir(src, dst) else copyFile(src, dst)
                    }
                }
                is Picked.Media -> {
                    val dst = uniqueTarget(File(dir, p.name))
                    p.fileOrNull()?.let { copyFile(it, dst) } ?: try {
                        ctx.contentResolver.openInputStream(p.uri)?.use { input ->
                            dst.outputStream().use { input.copyTo(it, 64 * 1024) }
                        } != null
                    } catch (_: Exception) { dst.delete(); false }
                }
            }
            if (done) ok++ else bad++
        }
        return ok to bad
    }

    /**
     * Packs every row into the zip [dest] (folders with their whole tree).
     * Entry names are kept unique, so two «IMG_1.jpg» from different folders
     * both survive. A failed archive is removed. Runs on IO.
     */
    fun zip(ctx: Context, rows: List<Picked>, dest: File): Boolean {
        val used = HashSet<String>()
        fun unique(name: String): String {
            if (used.add(name)) return name
            val dot = name.lastIndexOf('.')
            for (i in 1 until 1000) {
                val cand = if (dot > 0) name.substring(0, dot) + " ($i)" + name.substring(dot) else "$name ($i)"
                if (used.add(cand)) return cand
            }
            return System.nanoTime().toString() + "_" + name
        }
        return try {
            ZipOutputStream(dest.outputStream().buffered()).use { zip ->
                fun putFile(f: File, entry: String) {
                    zip.putNextEntry(ZipEntry(entry).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(zip, 64 * 1024) }
                    zip.closeEntry()
                }
                fun putDir(d: File, prefix: String) {
                    val kids = try { d.listFiles() } catch (_: Exception) { null }
                    if (kids.isNullOrEmpty()) {
                        zip.putNextEntry(ZipEntry("$prefix/")); zip.closeEntry(); return
                    }
                    for (k in kids) {
                        if (k.absolutePath == dest.absolutePath) continue   // never zip the archive into itself
                        if (k.isDirectory) putDir(k, prefix + "/" + k.name) else putFile(k, prefix + "/" + k.name)
                    }
                }
                for (p in rows) when (p) {
                    is Picked.Disk ->
                        if (p.file.isDirectory) putDir(p.file, unique(p.file.name)) else putFile(p.file, unique(p.file.name))
                    is Picked.Media -> {
                        val f = p.fileOrNull()
                        if (f != null) putFile(f, unique(p.name))
                        else ctx.contentResolver.openInputStream(p.uri)?.use { input ->
                            zip.putNextEntry(ZipEntry(unique(p.name)))
                            input.copyTo(zip, 64 * 1024)
                            zip.closeEntry()
                        }
                    }
                }
            }
            true
        } catch (_: Throwable) {
            dest.delete()
            false
        }
    }
}

/**
 * The selection look of a row, drawn over it as a foreground: an accent outline
 * and tint when picked, and a check circle in the top-end corner (empty while
 * the row is only selectable).
 */
class SelectionMark(
    private val accent: Int,
    private val onAccent: Int,
    private val density: Float,
    private val picked: Boolean,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    override fun draw(c: Canvas) {
        val b = bounds
        val r = 18 * density
        if (picked) {
            rect.set(b.left + density, b.top + density, b.right - density, b.bottom - density)
            fill.color = (accent and 0x00FFFFFF) or 0x24000000
            c.drawRoundRect(rect, r, r, fill)
            stroke.color = accent
            stroke.strokeWidth = 2 * density
            c.drawRoundRect(rect, r, r, stroke)
        }
        val rad = 11 * density
        val cx = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) b.left + 18 * density else b.right - 18 * density
        val cy = b.top + 18 * density
        if (picked) {
            fill.color = accent
            c.drawCircle(cx, cy, rad, fill)
            check.color = onAccent
            check.strokeWidth = 2.2f * density
            path.reset()
            path.moveTo(cx - 4.6f * density, cy + 0.2f * density)
            path.lineTo(cx - 1.2f * density, cy + 3.6f * density)
            path.lineTo(cx + 5f * density, cy - 3.4f * density)
            c.drawPath(path, check)
        } else {
            fill.color = 0x66000000
            c.drawCircle(cx, cy, rad, fill)
            stroke.color = 0xF2FFFFFF.toInt()
            stroke.strokeWidth = 1.8f * density
            c.drawCircle(cx, cy, rad - density, stroke)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The selection's views: a header that replaces the screen title («3 выбрано»,
 * «Все»), a floating action bar (copy / zip / share / trash) and a floating
 * paste bar while something is copied. They only show state and report taps;
 * the activity does the work.
 */
class FileSelectionBars(private val ctx: Context, private val host: Host) {

    interface Host {
        fun onSelectionClose()
        fun onSelectAll()
        fun onCopy()
        fun onZip()
        fun onShare()
        fun onTrash()
        fun onPaste()
        fun onClipCancel()
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    private fun color(attr: Int, fallback: Int) = ThemePalette.color(ctx, attr, fallback)
    private val onSurface get() = color(R.attr.colorOnSurface, 0xFF1A1C1E.toInt())
    private val accent get() = color(R.attr.colorPrimary, 0xFF3B82F6.toInt())
    private val danger = 0xFFE5484D.toInt()

    private lateinit var countText: TextView
    private lateinit var clipText: TextView
    private lateinit var pasteBtn: TextView

    /** Replaces the title row while a selection is active. */
    val header: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(8), dp(12), dp(4))
        visibility = View.GONE
        addView(iconButton(R.drawable.ic_close, ctx.getString(R.string.cancel)) { host.onSelectionClose() })
        countText = TextView(ctx).apply {
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(2) }
        }
        addView(countText)
        addView(TextView(ctx).apply {
            text = ctx.getString(R.string.fsel_all)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = MenuSheets.roundedRipple(ctx, 18)
            setOnClickListener { Haptics.tick(it); host.onSelectAll() }
        })
    }

    /** Floating bar with the actions; lives over the list's bottom edge. */
    val actions: View = floatingPill().apply {
        addView(action(R.drawable.ic_copy, R.string.fsel_copy, onSurface) { host.onCopy() })
        addView(action(R.drawable.ic_archive, R.string.fsel_zip, onSurface) { host.onZip() })
        addView(action(R.drawable.ic_share, R.string.fsel_share, onSurface) { host.onShare() })
        addView(action(R.drawable.ic_delete, R.string.fsel_trash, danger) { host.onTrash() })
    }

    /** Floating bar shown while copied rows wait to be pasted. */
    val paste: View = floatingPill().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(8), dp(6), dp(8))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_copy)
            imageTintList = ColorStateList.valueOf(accent)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        })
        clipText = TextView(ctx).apply {
            textSize = 14f
            setTextColor(onSurface)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
        }
        addView(clipText)
        pasteBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.fsel_paste)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ThemePalette.onColor(accent))
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(accent) }
            setOnClickListener { Haptics.tick(it); host.onPaste() }
        }
        addView(pasteBtn)
        addView(iconButton(R.drawable.ic_close, ctx.getString(R.string.cancel)) { host.onClipCancel() })
    }

    /** Shows what [sel] holds: the header and actions while selecting, the paste bar while copied rows wait. */
    fun render(sel: FileSelection) {
        val selecting = sel.active
        header.visibility = if (selecting) View.VISIBLE else View.GONE
        countText.text = ctx.getString(R.string.fsel_count, sel.count)
        show(actions, selecting)
        val clip = sel.clip
        clipText.text = ctx.getString(R.string.fsel_clip, clip?.size ?: 0)
        show(paste, !selecting && clip != null)
    }

    private fun show(v: View, on: Boolean) {
        if (on == (v.visibility == View.VISIBLE)) return
        v.animate().cancel()
        if (on) {
            v.visibility = View.VISIBLE
            v.alpha = 0f
            v.translationY = dp(24).toFloat()
            v.animate().alpha(1f).translationY(0f).setDuration(180).start()
        } else {
            v.animate().alpha(0f).translationY(dp(24).toFloat()).setDuration(140)
                .withEndAction { v.visibility = View.GONE }.start()
        }
    }

    private fun floatingPill() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.GONE
        setPadding(dp(6), dp(6), dp(6), dp(6))
        elevation = dp(10).toFloat()
        background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(color(R.attr.colorSurfaceContainerHigh, 0xFFF1F3F6.toInt()))
        }
        isClickable = true   // taps on the bar never fall through to the list
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply {
            leftMargin = dp(14); rightMargin = dp(14); bottomMargin = dp(16)
        }
    }

    private fun action(icon: Int, label: Int, tint: Int, click: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(8), dp(4), dp(6))
        background = MenuSheets.roundedRipple(ctx, 20)
        contentDescription = ctx.getString(label)
        setOnClickListener { Haptics.tick(it); click() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addView(ImageView(ctx).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        })
        addView(TextView(ctx).apply {
            text = ctx.getString(label)
            textSize = 11.5f
            maxLines = 1
            setTextColor(tint)
            setPadding(0, dp(4), 0, 0)
        })
    }

    private fun iconButton(icon: Int, desc: String, click: () -> Unit) = ImageView(ctx).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(onSurface)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = MenuSheets.ripple(ctx)
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        setOnClickListener { click() }
    }
}
