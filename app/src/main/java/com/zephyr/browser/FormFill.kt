package com.zephyr.browser

import android.content.Context
import android.os.Build
import android.os.Message
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.db.PasswordEntity
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** Logins, identity and cards: what is offered to a page's forms and what is saved from them. */
internal class FormFill(private val activity: MainActivity) {

    /** A form event from the tab's own top-level page (see [FormChannel]). */
    fun onFormEvent(tab: TabManager.Tab, e: FormChannel.Event) {
        if (tab.incognito || Prefs.alwaysIncognito) return
        when (e) {
            is FormChannel.Event.Login -> {
                if (e.pass.isEmpty() || !Prefs.savePasswords) return
                val origin = Urls.originOf(tab.pageUrlSnapshot)
                if (origin.isNotEmpty()) offerSavePassword(origin, e.user, e.pass)
            }
            FormChannel.Event.LoginFocus -> offerLoginAutofill()
            FormChannel.Event.PaymentForm -> maybeOfferPaymentFill()
            is FormChannel.Event.Card ->
                if (e.number.isNotEmpty()) offerSaveCard(e.number, e.holder, e.month, e.year, e.cvc)
            FormChannel.Event.IdentityForm -> if (Prefs.autofillEnabled) offerIdentityAutofill()
        }
    }

    var pendingAutofillTab: TabManager.Tab? = null
    var pendingAutofillCreds: Pair<String, String>? = null

    /**
     * An identity form (>= 2 visible name/email/phone/address fields, no
     * password) was detected → offer to fill it with a saved autofill PROFILE.
     * This is what finally makes the "Autofill" panel data actually DO
     * something — profiles were stored but never injected.
     */
    private var identityOfferShownFor: String? = null
    private fun offerIdentityAutofill() {
        val tab = activity.tabs.current ?: return
        val pageUrl = tab.pageUrlSnapshot
        if (activity.isFinishing) return
        // one offer per page (like the login/payment offers)
        if (identityOfferShownFor == pageUrl) return
        identityOfferShownFor = pageUrl
        activity.ioScope.launch {
            val profiles = try {
                activity.db.autofillDao().all().first()
            } catch (_: Exception) { emptyList() }
            if (profiles.isEmpty()) return@launch
            activity.main.post {
                if (activity.tabs.current?.id != tab.id || activity.isFinishing) return@post
                val names = profiles.map { it.label }.toTypedArray()
                ZDialogBuilder(activity)
                    // Message + list share one slot; the explanation would
                    // have hidden the profiles it is explaining.
                    .setCustomTitle(com.zephyr.browser.settings.SettingsUi.dialogTitle(
                        activity,
                        activity.getString(R.string.autofill_profile_title),
                        activity.getString(R.string.autofill_profile_msg)))
                    .setItems(names) { _, which ->
                        val p = profiles[which]
                        try {
                            val fields = JSONObject(p.fields)
                            tab.webView?.evaluateJavascript(Scripts.profileFillScript(fields), null)
                            Toast.makeText(activity, R.string.autofill_filled, Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {
                            Toast.makeText(activity, R.string.autofill_fill_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    /** Saved credentials exist for the focused login form → offer a one-tap fill. */
    /**
     * SECURITY (audit A-001, fixed 1.8.1): the page must never choose WHOSE
     * password is offered.
     *
     * This took a `domain` straight from JavaScript — `Zephyr.onLoginFocus(host)`
     * — and looked a credential up with it whenever the real origin had none.
     * The query behind it is `origin LIKE '%domain%'`, wildcarded on both
     * sides, so the page did not even have to know what to ask for: calling
     * `Zephyr.onLoginFocus("a")` matched almost every saved entry and
     * `.firstOrNull()` handed one over.
     *
     * The rest wrote itself. A dialog appeared naming a site of the attacker's
     * choosing, and "Fill" typed a password saved for a bank into a form on
     * whatever page was open. The device-lock gate did not help: the user
     * unlocks because the dialog looks legitimate.
     *
     * The parameter is gone. A credential is now found only by the origin of
     * the page actually loaded in the tab, which the page cannot influence.
     */
    private fun offerLoginAutofill() {
        if (!Prefs.autofillEnabled || pendingAutofillTab != null) return
        val tab = activity.tabs.current ?: return
        val origin = Urls.originOf(tab.pageUrlSnapshot)
        if (origin.isEmpty()) return
        val realDomain = Urls.domainOf(origin)
        activity.ioScope.launch {
            val saved = try {
                activity.db.passwordDao().byOrigin(origin)
                // a credential saved on a sibling host of the SAME registrable
                // domain still counts — but the domain comes from the loaded
                // page, never from the page's script, and must match exactly
                    ?: activity.db.passwordDao().byDomain(realDomain)
                        .firstOrNull { Urls.domainOf(it.origin) == realDomain }
            } catch (_: Exception) { null } ?: return@launch
            val pass = try { VaultCrypto.decrypt(saved.passwordEnc) ?: "" } catch (_: Exception) { "" }
            if (pass.isEmpty()) return@launch
            val creds = saved.username to pass
            activity.main.post {
                if (activity.tabs.current?.id != tab.id || activity.isFinishing) return@post
                // Kiwi-style: tap login field → fingerprint prompt → login+password filled.
                // One prompt per page (a dismissed prompt is not repeated on every field tap).
                val key = "${tab.id}|${tab.pageUrlSnapshot}"
                if (autofillPromptKey == key) return@post
                if (showBiometricAutofill(tab, saved.username, realDomain, creds)) {
                    autofillPromptKey = key
                    return@post
                }
                ZDialogBuilder(activity)
                    .setTitle(R.string.autofill_offer_title)
                    .setMessage(activity.getString(R.string.autofill_offer_msg, saved.username, realDomain))
                    .setPositiveButton(R.string.autofill_fill) { _, _ ->
                        requestAutofillFill(tab, creds)
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    var autofillPromptKey: String? = null

    /** Shows the system fingerprint/face prompt; on success the saved login is typed into the page.
     *  Returns false when biometrics are not usable (caller falls back to the old dialog). */
    private fun showBiometricAutofill(tab: TabManager.Tab, user: String, domain: String,
                                      creds: Pair<String, String>): Boolean {
        val auth = if (android.os.Build.VERSION.SDK_INT >= 30)
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        else androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
        val ok = try {
            androidx.biometric.BiometricManager.from(activity).canAuthenticate(auth) ==
                androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
        } catch (_: Exception) { false }
        if (!ok) return false
        return try {
            val prompt = androidx.biometric.BiometricPrompt(activity,
                androidx.core.content.ContextCompat.getMainExecutor(activity),
                object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                        if (activity.tabs.current?.id == tab.id) {
                            tab.webView?.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
                        }
                    }
                })
            val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                .setTitle(activity.getString(R.string.autofill_offer_title))
                .setSubtitle(activity.getString(R.string.autofill_bio_subtitle, user, domain))
                .setAllowedAuthenticators(auth)
                .apply { if (android.os.Build.VERSION.SDK_INT < 30) setNegativeButtonText(activity.getString(R.string.not_now)) }
                .build()
            prompt.authenticate(info)
            true
        } catch (_: Exception) { false }
    }

    /** Gate the fill behind the device lock when one is set (biometric/PIN/pattern). */
    private fun requestAutofillFill(tab: TabManager.Tab, creds: Pair<String, String>) {
        val wv = tab.webView ?: return
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (km != null && km.isKeyguardSecure) {
            val i = try { km.createConfirmDeviceCredentialIntent(null, null) } catch (_: Exception) { null }
            if (i != null) {
                pendingAutofillTab = tab
                pendingAutofillCreds = creds
                try { activity.startActivityForResult(i, MainActivity.AUTH_RC); return } catch (_: Exception) {}
            }
        }
        // no device lock (or dialog unavailable) → fill directly
        wv.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
    }

    fun performPendingAutofill() {
        val tab = pendingAutofillTab
        val creds = pendingAutofillCreds
        pendingAutofillTab = null
        pendingAutofillCreds = null
        if (tab == null || creds == null) return
        tab.webView?.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
    }

    private fun offerSavePassword(origin: String, user: String, pass: String) {
        activity.ioScope.launch {
            val existing = try { activity.db.passwordDao().byOrigin(origin) } catch (_: Exception) { null }
            if (existing != null && existing.username == user) {
                // Same account, compare the PLAIN passwords — ciphertexts carry a
                // random IV, so the old ciphertext check rewrote the row on every
                // login and never asked. A changed password is now offered as
                // "Update password?"; a mistyped one is no longer stored silently.
                val stored = try { VaultCrypto.decrypt(existing.passwordEnc) } catch (_: Exception) { null }
                if (stored == pass) return@launch
                when (Prefs.passwordSiteMode(origin)) {
                    "never" -> return@launch
                    "always" -> { updateSavedPassword(existing, pass); return@launch }
                }
                activity.main.post {
                    if (activity.isFinishing) return@post
                    showSavePasswordSheet(origin, user, pass, update = true,
                        onSave = { activity.ioScope.launch { updateSavedPassword(existing, pass) } },
                        onSkip = { })
                }
                return@launch
            }
            // Per-site save modes — "never" stays silent, "always" saves silently
            when (Prefs.passwordSiteMode(origin)) {
                "never" -> return@launch
                "always" -> {
                    try {
                        activity.db.passwordDao().insert(
                            PasswordEntity(origin = origin, username = user, passwordEnc = VaultCrypto.encrypt(pass))
                        )
                    } catch (_: Exception) {
                        // NEVER silent — surface crypto/DB failures to the user
                        activity.main.post { if (!activity.isFinishing) Toast.makeText(activity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
                    }
                    return@launch
                }
            }
            activity.main.post {
                if (activity.isFinishing) return@post
                // Modern bottom sheet
                showSavePasswordSheet(origin, user, pass,
                    onSave = { remember ->
                        activity.ioScope.launch {
                            try {
                                activity.db.passwordDao().insert(
                                    PasswordEntity(origin = origin, username = user, passwordEnc = VaultCrypto.encrypt(pass))
                                )
                            } catch (_: Exception) {
                                // NEVER silent — this catch{} is why the user's "Yes" (GitHub
                                // login) saved nothing in v1.3–v1.6.
                                activity.main.post { if (!activity.isFinishing) Toast.makeText(activity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
                            }
                        }
                        if (remember) Prefs.setPasswordSiteMode(origin, "always")
                    },
                    onSkip = { remember ->
                        if (remember) Prefs.setPasswordSiteMode(origin, "never")
                    })
            }
        }
    }

    /** Re-encrypts [pass] into the saved row in place (no duplicate rows). */
    private suspend fun updateSavedPassword(existing: PasswordEntity, pass: String) {
        try {
            activity.db.passwordDao().update(existing.copy(passwordEnc = VaultCrypto.encrypt(pass)))
        } catch (_: Exception) {
            // NEVER silent — surface crypto/DB failures to the user
            activity.main.post { if (!activity.isFinishing) Toast.makeText(activity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
        }
    }

    /**
     * "Save password?" bottom sheet — gradient key badge, site favicon + domain,
     * an account card (login + masked password with a reveal eye), a «remember for
     * this site» switch and two full-width pill buttons.
     */
    private fun showSavePasswordSheet(
        origin: String, user: String, pass: String,
        update: Boolean = false,
        onSave: (Boolean) -> Unit, onSkip: (Boolean) -> Unit
    ) {
        val ctx = activity
        fun attr(a: Int, fb: Int): Int = try {
            val ta = activity.theme.obtainStyledAttributes(intArrayOf(a)); val c = ta.getColor(0, fb); ta.recycle(); c
        } catch (_: Exception) { fb }
        val surface = attr(com.google.android.material.R.attr.colorSurface, 0xFFFFFFFF.toInt())
        val onSurface = attr(com.google.android.material.R.attr.colorOnSurface, 0xFF1B1B1F.toInt())
        val sub = attr(com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF5F6368.toInt())
        val accent = attr(androidx.appcompat.R.attr.colorPrimary, 0xFF6A4DFF.toInt())
        val teal = 0xFF14B8A6.toInt()
        val dark = androidx.core.graphics.ColorUtils.calculateLuminance(surface) < 0.4
        val tonal = if (dark) androidx.core.graphics.ColorUtils.blendARGB(surface, 0xFFFFFFFF.toInt(), 0.07f)
            else androidx.core.graphics.ColorUtils.blendARGB(surface, 0xFF000000.toInt(), 0.04f)
        val domain = Urls.domainOf(origin)

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(ctx)
        var decided = false
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(10), activity.dp(20), activity.dp(20))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(surface)
                cornerRadii = floatArrayOf(activity.dp(28).toFloat(), activity.dp(28).toFloat(), activity.dp(28).toFloat(), activity.dp(28).toFloat(), 0f, 0f, 0f, 0f)
            }
        }
        // drag handle
        root.addView(View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = activity.dp(3).toFloat(); setColor((sub and 0x00FFFFFF) or 0x55000000)
            }
            layoutParams = LinearLayout.LayoutParams(activity.dp(36), activity.dp(4)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL; bottomMargin = activity.dp(16)
            }
        })
        // header: key badge + title + site
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        head.addView(android.widget.FrameLayout(ctx).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(accent, teal)
            ).apply { cornerRadius = activity.dp(16).toFloat() }
            layoutParams = LinearLayout.LayoutParams(activity.dp(50), activity.dp(50))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_key)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                layoutParams = android.widget.FrameLayout.LayoutParams(activity.dp(24), activity.dp(24), android.view.Gravity.CENTER)
            })
        })
        val headCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = activity.dp(14) }
        }
        headCol.addView(TextView(ctx).apply {
            text = activity.getString(if (update) R.string.pw_update_title else R.string.save_password_title)
            textSize = 19f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        headCol.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, activity.dp(4), 0, 0)
            addView(ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply { marginEnd = activity.dp(6) }
                try { setImageBitmap(FaviconLoader.load(ctx, origin, domain)) } catch (_: Exception) {}
            })
            addView(TextView(ctx).apply {
                text = domain; textSize = 13.5f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(sub)
            })
        })
        head.addView(headCol)
        root.addView(head)

        // account card
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(14), activity.dp(6), activity.dp(8), activity.dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = activity.dp(18).toFloat(); setColor(tonal)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(18) }
        }
        fun line(icon: Int, value: String, mono: Boolean): Pair<LinearLayout, TextView> {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = activity.dp(44)
            }
            row.addView(ImageView(ctx).apply {
                setImageResource(icon)
                imageTintList = android.content.res.ColorStateList.valueOf(sub)
                layoutParams = LinearLayout.LayoutParams(activity.dp(19), activity.dp(19)).apply { marginEnd = activity.dp(12) }
            })
            val tv = TextView(ctx).apply {
                text = value; textSize = 15f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(onSurface)
                if (mono) letterSpacing = 0.12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)
            return row to tv
        }
        val masked = "•".repeat(pass.length.coerceIn(8, 14))
        val (userRow, _) = line(R.drawable.ic_user, user.ifEmpty { activity.getString(R.string.pw_no_user) }, false)
        card.addView(userRow)
        val (pwRow, pwText) = line(R.drawable.ic_lock, masked, true)
        var shown = false
        pwRow.addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_visibility)
            background = null
            imageTintList = android.content.res.ColorStateList.valueOf(sub)
            setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(activity.dp(40), activity.dp(40))
            contentDescription = activity.getString(R.string.pw_show)
            setOnClickListener {
                shown = !shown
                pwText.text = if (shown) pass else masked
                pwText.letterSpacing = if (shown) 0f else 0.12f
                setImageResource(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
            }
        })
        card.addView(pwRow)
        root.addView(card)

        // remember switch
        val remember = com.google.android.material.materialswitch.MaterialSwitch(ctx).apply {
            text = activity.getString(R.string.save_remember_site)
            textSize = 14f
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = activity.dp(10); marginStart = activity.dp(4)
            }
        }
        // an update concerns an account already saved here — no per-site mode to pick
        if (!update) root.addView(remember)

        // buttons
        val btns = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(14) }
        }
        fun pill(textRes: Int, filled: Boolean, click: () -> Unit) = TextView(ctx).apply {
            text = activity.getString(textRes)
            textSize = 15.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(if (filled) 0xFFFFFFFF.toInt() else onSurface)
            background = if (filled) android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, teal)
            ).apply { cornerRadius = activity.dp(18).toFloat() }
            else android.graphics.drawable.GradientDrawable().apply { cornerRadius = activity.dp(18).toFloat(); setColor(tonal) }
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
                android.graphics.drawable.GradientDrawable().apply { cornerRadius = activity.dp(18).toFloat(); setColor(0xFF000000.toInt()) })
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, activity.dp(52), 1f).apply {
                if (filled) marginStart = activity.dp(10)
            }
            setOnClickListener { click() }
        }
        btns.addView(pill(R.string.not_now, false) {
            decided = true; onSkip(remember.isChecked); sheet.dismiss()
        })
        btns.addView(pill(if (update) R.string.pw_update else R.string.save, true) {
            decided = true; onSave(remember.isChecked); sheet.dismiss()
        })
        root.addView(btns)

        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        sheet.setOnDismissListener { if (!decided) { /* swiped away = "not now", nothing remembered */ } }
        sheet.show()
    }


    // Payment quick fill ----------------

    /** A payment form was detected on the current page → offer saved cards / PayPal. */
    private fun maybeOfferPaymentFill() {
        if (!Prefs.payAutofill) return
        val wv = activity.tabs.current?.webView ?: return
        activity.ioScope.launch {
            val methods = try { activity.db.paymentDao().allOnce() } catch (_: Exception) { emptyList() }
            activity.main.post {
                if (methods.isEmpty()) {
                    // No saved payment methods → stay SILENT. The old pay_none_saved toast
                    // fired on false-positive detections (github.com login page showed TWO
                    // absurd "no saved cards" popups) — with no cards saved there is
                    // simply nothing to offer; the Payments panel is reachable from the menu.
                    return@post
                }
                val names = methods.map {
                    if (it.kind == "paypal") it.label
                    else "${it.label}${if (it.expMonth > 0) " · %02d/%02d".format(it.expMonth, it.expYear % 100) else ""}"
                }.toTypedArray()
                ZDialogBuilder(activity)
                    .setTitle(R.string.pay_quick_fill)
                    .setItems(names) { d, which ->
                        d.dismiss()
                        fillPayment(wv, methods[which])
                    }
                    .setNeutralButton(R.string.pay_manage, { d, _ ->
                        d.dismiss()
                        activity.openPanel("payments")
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /**
     * A Luhn-valid card number was submitted/filled on the page (CARD_SAVE watcher) → offer
     * to store it in the encrypted payments vault. Dedup by last-4 digits so the dialog
     * never spams; every failure TOASTS (no silent catch — that is how v1.3–v1.6 lost
     * password/card data). Save is always offered regardless of Prefs.payAutofill (that
     * toggle only gates FILLING); the user decides per-card via the dialog.
     */
    private fun offerSaveCard(number: String, holder: String, expMonth: String, expYear: String, cvc: String) {
        val digits = number.filter { it.isDigit() }
        if (digits.length !in 13..19) return
        val last4 = digits.takeLast(4)
        val month = expMonth.filter { it.isDigit() }.toIntOrNull() ?: 0
        val yearRaw = expYear.filter { it.isDigit() }.toIntOrNull() ?: 0
        val year = when {
            yearRaw in 1..99 -> 2000 + yearRaw   // 2-digit year → 20xx
            yearRaw > 99 -> yearRaw              // already 4-digit
            else -> 0
        }
        val cvv = cvc.trim()
        activity.ioScope.launch {
            val existing = try { activity.db.paymentDao().allOnce() } catch (_: Exception) { emptyList() }
            // dedup: same last-4 already saved → skip silently (no dialog spam)
            val dup = existing.any { card ->
                card.kind == "card" && (try { VaultCrypto.decrypt(card.numberEnc) ?: "" } catch (_: Exception) { "" })
                    .filter { it.isDigit() }.takeLast(4) == last4
            }
            if (dup) return@launch
            activity.main.post {
                if (activity.isFinishing) return@post
                val msg = activity.getString(R.string.card_save_msg, last4)
                    .let { m -> if (holder.isNotBlank()) "$m\n$holder" else m }
                ZDialogBuilder(activity)
                    .setTitle(R.string.card_save_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.save) { _, _ ->
                        activity.ioScope.launch {
                            try {
                                activity.db.paymentDao().insert(
                                    com.zephyr.browser.db.PaymentEntity(
                                        kind = "card",
                                        label = "•••• $last4",
                                        numberEnc = VaultCrypto.encrypt(digits),
                                        holder = holder.trim(),
                                        expMonth = month,
                                        expYear = year,
                                        cvvEnc = if (cvv.isNotEmpty()) VaultCrypto.encrypt(cvv) else "",
                                        billingZip = ""
                                    )
                                )
                                activity.main.post {
                                    if (!activity.isFinishing) Toast.makeText(activity, R.string.card_saved, Toast.LENGTH_SHORT).show()
                                }
                            } catch (_: Exception) {
                                // NEVER silent — encryption failure must be visible
                                activity.main.post {
                                    if (!activity.isFinishing) Toast.makeText(activity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    /** Fill the detected card form with the chosen payment method (PAN/CVV decrypted in-memory only). */
    private fun fillPayment(wv: WebView, p: com.zephyr.browser.db.PaymentEntity) {
        activity.ioScope.launch {
            val number = try { VaultCrypto.decrypt(p.numberEnc) ?: "" } catch (_: Exception) { "" }
            val cvv = try { VaultCrypto.decrypt(p.cvvEnc) ?: "" } catch (_: Exception) { "" }
            val js = Scripts.fillPaymentScript(
                number, p.holder,
                if (p.expMonth > 0) "%02d".format(p.expMonth) else "",
                if (p.expYear > 0) "%02d".format(p.expYear % 100) else "",
                cvv, p.billingZip, p.kind == "paypal"
            )
            activity.main.post { wv.evaluateJavascript(js, null) }
        }
    }
}
