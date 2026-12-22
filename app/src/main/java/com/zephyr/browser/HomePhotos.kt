package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File

/**
 * The photos the home screen shows in turn. They are copies in app storage,
 * sized for the screen: they need no lasting access to the gallery and stay
 * when the originals are deleted.
 *
 * The slideshow is on while the wallpaper is one of these files, so any other
 * background the user picks ends it without a second setting to keep in step.
 */
object HomePhotos {

    const val MAX = 100

    /** How often the photo changes, index = [Prefs.homePhotoEvery]. */
    const val EVERY_MINUTE = 0
    const val EVERY_OPENING = 1
    const val EVERY_HOUR = 2
    const val EVERY_DAY = 3

    const val MINUTE = 60_000L
    private const val LONG_SIDE = 2400

    private fun dir(ctx: Context) = File(ctx.filesDir, "home_photos")

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()

    fun isOn(ctx: Context): Boolean =
        Prefs.wallpaperUri.isNotEmpty() && File(Prefs.wallpaperUri).parentFile == dir(ctx)

    fun turnOn(ctx: Context) { list(ctx).firstOrNull()?.let(::show) }

    private fun show(f: File) {
        Prefs.setWallpaper(f.absolutePath)
        Prefs.setHomePhotoAt(System.currentTimeMillis())
    }

    /** Moves on to the next photo when its time has come; true when it did. */
    fun advance(ctx: Context, opening: Boolean): Boolean {
        if (!isOn(ctx)) return false
        val age = System.currentTimeMillis() - Prefs.homePhotoAt
        val due = age < 0 || when (Prefs.homePhotoEvery) {
            EVERY_MINUTE -> age >= MINUTE
            EVERY_HOUR -> age >= 60 * MINUTE
            EVERY_DAY -> age >= 24 * 60 * MINUTE
            else -> opening
        }
        if (!due) return false
        val all = list(ctx)
        if (all.size < 2) return false
        val at = all.indexOfFirst { it.absolutePath == Prefs.wallpaperUri }
        show(all[(at + 1) % all.size])
        return true
    }

    /** Copies [uris] in, off the main thread; returns how many were added. */
    fun add(ctx: Context, uris: List<Uri>): Int {
        dir(ctx).mkdirs()
        val room = MAX - list(ctx).size
        val stamp = System.currentTimeMillis()
        return uris.take(room.coerceAtLeast(0)).withIndex().count { (i, uri) ->
            save(ctx, uri, File(dir(ctx), "%d_%02d.jpg".format(java.util.Locale.ROOT, stamp, i)))
        }
    }

    fun remove(ctx: Context, f: File) {
        val shown = f.absolutePath == Prefs.wallpaperUri
        f.delete()
        if (shown) list(ctx).firstOrNull()?.let(::show) ?: Prefs.setWallpaper("")
    }

    private fun save(ctx: Context, uri: Uri, to: File): Boolean = try {
        val cr = ctx.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= LONG_SIDE) sample *= 2
        val raw = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        if (raw == null) false else {
            val scale = minOf(1f, LONG_SIDE.toFloat() / maxOf(raw.width, raw.height))
            val m = Matrix().apply { postScale(scale, scale); postRotate(rotation(ctx, uri)) }
            val shot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            val tmp = File(to.path + ".tmp")
            tmp.outputStream().use { shot.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            tmp.renameTo(to)
        }
    } catch (_: Exception) { false } catch (_: OutOfMemoryError) { false }

    private fun rotation(ctx: Context, uri: Uri): Float = try {
        ctx.contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
    } catch (_: Exception) { 0f }
}
