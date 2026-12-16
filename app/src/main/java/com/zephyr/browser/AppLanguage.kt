package com.zephyr.browser

import android.content.res.Resources
import android.os.LocaleList
import java.util.Locale

/**
 * v1.9.23 (user: «язык приложения английский, а в карточках "2 мин. назад",
 * "Поиск в Google"»): the language picked in Settings was given to the app's
 * resources only — the process locale stayed the phone's, so everything that
 * reads [Locale.getDefault] (relative times, dates, the Accept-Language the
 * WebView and our own requests send) kept speaking the phone's language.
 *
 * [apply] makes the process locale the app's language; it runs before any
 * WebView exists (Application.attachBaseContext) and again when the user picks
 * another language. Code that needs "the app's language" just reads
 * [Locale.getDefault] / [acceptLanguage].
 */
object AppLanguage {

    /** [tag]: "system" or a BCP-47 tag from the language picker. */
    fun apply(tag: String) {
        val list = if (tag == "system") Resources.getSystem().configuration.locales
                   else LocaleList.forLanguageTags(tag)
        if (list.isEmpty) return
        Locale.setDefault(list[0])
        LocaleList.setDefault(list)
    }

    /** The Accept-Language value for our own HTTP requests: the app's language first. */
    fun acceptLanguage(): String {
        val lang = Locale.getDefault().language.ifEmpty { "en" }
        return if (lang == "en") "en-US,en;q=0.9" else "$lang,en-US;q=0.8,en;q=0.6"
    }
}
