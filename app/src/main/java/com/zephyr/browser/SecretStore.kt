package com.zephyr.browser

/**
 * Credentials kept in the settings file (AI API keys, the agent pairing code,
 * the speech-to-text key) are stored sealed by [VaultCrypto] (Android
 * Keystore), never as plain text a file copy would give away.
 *
 * A value written before sealing existed reads as it is and is sealed again
 * on the next start (see Prefs.sealLegacySecrets).
 */
object SecretStore {

    private const val PREFIX = "zs1:"

    /** Opened values: the settings file streams the same sealed values back after every change. */
    private val opened = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun seal(plain: String): String = if (plain.isEmpty()) "" else PREFIX + VaultCrypto.encrypt(plain)

    /** The plain value of [stored]; empty when it cannot be opened (the Keystore key is gone). */
    fun open(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!isSealed(stored)) return stored
        opened[stored]?.let { return it }
        val plain = VaultCrypto.decrypt(stored.removePrefix(PREFIX)) ?: return ""
        if (opened.size > 16) opened.clear()
        opened[stored] = plain
        return plain
    }

    fun isSealed(stored: String?): Boolean = stored?.startsWith(PREFIX) == true
}
