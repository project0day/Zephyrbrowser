package com.zephyr.browser.ui

import com.zephyr.browser.FaviconLoader
import com.zephyr.browser.MainActivity
import com.zephyr.browser.R
import com.zephyr.browser.Urls
import com.zephyr.browser.WebImages

/**
 * The long-press sheet for a page link, image or image-link, built on
 * [ActionSheet]. Every row ends in [MainActivity.contextAction] with an action
 * id and the address it applies to, so the behavior stays in one place.
 *
 * @param imageUrl the image's address, null for a plain link
 * @param linkUrl  the link's address, null for a plain image
 * @param linkText the anchor's text (from requestFocusNodeHref), may be null
 */
object WebContextMenu {

    fun show(activity: MainActivity, imageUrl: String?, linkUrl: String?, linkText: String?,
             referer: String?, userAgent: String?) {
        if (imageUrl == null && linkUrl == null) return
        val s = ActionSheet(activity)
        fun act(id: String, url: String) = activity.contextMenu.contextAction(id, url, null)
        fun str(id: Int) = activity.getString(id)
        val text = linkText?.trim()?.takeIf { it.isNotEmpty() && it != linkUrl }

        // ---- header ----
        if (linkUrl != null) {
            val title = text ?: Urls.domainOf(linkUrl).ifEmpty { linkUrl }
            // a plain link shows its site's favicon; an image-link its image (below)
            if (imageUrl == null) s.header(title, linkUrl, roundPreview = true) { iv ->
                iv.setImageBitmap(FaviconLoader.cached(linkUrl) ?: FaviconLoader.letterAvatar(linkUrl, text))
            } else s.header(title, linkUrl, previewIcon = R.drawable.ic_image)
        } else {
            val name = Urls.guessName(imageUrl!!).takeIf { it.isNotBlank() && !imageUrl.startsWith("data:", true) }
            s.header(name ?: str(R.string.ctx_image_title),
                if (imageUrl.startsWith("data:", true)) null else Urls.domainOf(imageUrl),
                previewIcon = R.drawable.ic_image)
        }
        if (imageUrl != null) {
            WebImages.thumbnail(activity, imageUrl, referer, userAgent, MenuSheets.dp(activity, 104)) { bmp ->
                if (bmp != null && s.isShowing) s.updatePreview { it.setImageBitmap(bmp) }
            }
        }

        // ---- quick tiles: what a long-press is usually for ----
        if (linkUrl != null) {
            s.quick(R.drawable.im_newtab, str(R.string.ctx_q_new_tab)) { act("open_new", linkUrl) }
            s.quick(R.drawable.ic_open_bg, str(R.string.ctx_q_background)) { act("open_bg", linkUrl) }
            s.quick(R.drawable.im_private, str(R.string.ctx_q_private)) { act("open_private", linkUrl) }
            s.quick(R.drawable.im_copylink, str(R.string.ctx_q_copy)) { act("copy", linkUrl) }
            s.quick(R.drawable.im_share, str(R.string.ctx_q_share)) { act("share", linkUrl) }
        } else {
            s.quick(R.drawable.im_downloads, str(R.string.ctx_q_save)) { act("download", imageUrl!!) }
            s.quick(R.drawable.ic_copy, str(R.string.ctx_q_copy)) { act("copy_image", imageUrl!!) }
            s.quick(R.drawable.im_share, str(R.string.ctx_q_share)) { act("share_image", imageUrl!!) }
            s.quick(R.drawable.im_imagesearch, str(R.string.ctx_q_lens)) { act("search_image", imageUrl!!) }
        }

        // ---- link rows ----
        if (linkUrl != null) {
            s.group(if (imageUrl != null) str(R.string.ctx_g_link) else null)
            s.item(R.drawable.ic_open_new, str(R.string.ctx_open)) { act("open", linkUrl) }
            if (text != null) s.item(R.drawable.ic_text_file, str(R.string.ctx_copy_link_text), text) { act("copy_text", text) }
            s.item(R.drawable.ic_download, str(R.string.ctx_download_link)) { act("download", linkUrl) }
            s.item(R.drawable.im_external, str(R.string.ctx_open_external)) { act("open_external", linkUrl) }
            s.item(R.drawable.ic_calendar, str(R.string.ctx_remind)) { act("remind", linkUrl) }
        }

        // ---- image rows ----
        if (imageUrl != null) {
            s.group(if (linkUrl != null) str(R.string.ctx_g_image) else null)
            if (linkUrl != null) {
                s.item(R.drawable.ic_download, str(R.string.ctx_save_image)) { act("download", imageUrl) }
                s.item(R.drawable.ic_copy, str(R.string.ctx_copy_image)) { act("copy_image", imageUrl) }
                s.item(R.drawable.ic_share, str(R.string.ctx_share_image)) { act("share_image", imageUrl) }
                s.item(R.drawable.im_imagesearch, str(R.string.ctx_search_image)) { act("search_image", imageUrl) }
            }
            s.item(R.drawable.ic_image, str(R.string.ctx_open_image)) { act("open", imageUrl) }
            s.item(R.drawable.ic_tabs, str(R.string.ctx_open_image_tab)) { act("open_new", imageUrl) }
            if (!imageUrl.startsWith("data:", true))
                s.item(R.drawable.im_copylink, str(R.string.ctx_copy_image_url)) { act("copy", imageUrl) }
        }
        s.show()
    }
}
