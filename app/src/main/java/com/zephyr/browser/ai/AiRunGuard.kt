package com.zephyr.browser.ai

/**
 * What one assistant run (one answer, with all its tool calls) has been exposed to.
 *
 * Text from web pages and files can carry instructions aimed at the model
 * (prompt injection). That alone is harmless, and so is reading the user's
 * own data. Together they are not: injected text can tell the model to put
 * the data into a URL and open it. So once a run has read both, every tool
 * that sends a request out of the browser asks the user first, whatever the
 * trust switch says.
 */
class AiRunGuard(pageInContext: Boolean) {

    @Volatile private var untrusted = pageInContext
    @Volatile private var privateData = false

    /** Records that [tool] ran and returned its result to the model. */
    fun saw(tool: String) {
        if (tool in UNTRUSTED) untrusted = true
        if (tool in PRIVATE) privateData = true
    }

    /** Whether [tool] needs the user's consent before it runs. */
    fun needsConsent(tool: String): Boolean = tool in OUTBOUND && untrusted && privateData

    companion object {
        /** Results that contain text someone other than the user wrote. */
        private val UNTRUSTED = setOf(
            "page_text", "page_extract", "page_forms", "page_screenshot",
            "web_search", "open_page", "read_file", "office_read",
            "pdf_read", "pdf_view", "pdf_form_scan",
            "search_history", "search_bookmarks", "list_tabs", "list_downloads",
            "find_file", "find_everything",
        )

        /** Results that contain the user's own data. */
        private val PRIVATE = setOf(
            "read_file", "office_read", "pdf_read", "pdf_view", "pdf_fields", "pdf_form_scan",
            "search_history", "search_bookmarks", "list_tabs", "list_downloads",
            "find_file", "find_everything", "list_memory", "page_forms",
            "list_ai_models", "business_profile", "list_templates",
        )

        /** Tools whose arguments leave the device as a request to a server. */
        private val OUTBOUND = setOf("open_tab", "browser_search", "open_page", "web_search")
    }
}
