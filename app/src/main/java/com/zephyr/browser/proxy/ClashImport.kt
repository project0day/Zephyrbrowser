package com.zephyr.browser.proxy

/**
 * v1.9.27 (user: «генерирую конфиг AmneziaWG, копирую, сохраняю .conf — "некорректный
 * конфиг"»): many generators (WARP, Telegram channels) hand out configs for
 * Clash / Mihomo — a YAML file with `proxies:`, `proxy-groups:` and `rules:`. Its
 * `type: wireguard` proxies hold exactly what a WireGuard / AmneziaWG `.conf` holds,
 * so each one becomes a profile of its own here.
 *
 * Mapping (Mihomo's field names → the `.conf` keys the engine reads):
 *  private-key → PrivateKey · ip / ipv6 → Address · dns → DNS · mtu → MTU ·
 *  amnezia-wg-option.{jc,jmin,jmax,s1-s4,h1-h4,i1-i5} → the same AmneziaWG keys ·
 *  public-key → PublicKey · pre-shared-key → PresharedKey · server + port → Endpoint ·
 *  allowed-ips → AllowedIPs · persistent-keepalive → PersistentKeepalive.
 * A proxy that lists its peer under `peers:` is read from the first peer.
 * Groups and rules are a Clash client's own business and are not imported.
 */
object ClashImport {

    private val AWG_KEYS = linkedMapOf(
        "jc" to "Jc", "jmin" to "Jmin", "jmax" to "Jmax",
        "s1" to "S1", "s2" to "S2", "s3" to "S3", "s4" to "S4",
        "h1" to "H1", "h2" to "H2", "h3" to "H3", "h4" to "H4",
        "i1" to "I1", "i2" to "I2", "i3" to "I3", "i4" to "I4", "i5" to "I5",
    )

    /** A Clash/Mihomo document (cheap check before parsing). */
    fun looksLikeClash(text: String): Boolean =
        text.contains("proxies:") && Regex("type:\\s*['\"]?wireguard").containsMatchIn(text)

    /** (profile name, `.conf` text) for every WireGuard proxy of [text]. */
    fun toConfs(text: String): List<Pair<String, String>> {
        val root = try {
            org.yaml.snakeyaml.Yaml(org.yaml.snakeyaml.LoaderOptions().apply {
                // generators put hundreds of bytes of junk in i1… — and nothing more
                codePointLimit = 4 * 1024 * 1024
            }).load<Any?>(text)
        } catch (_: Throwable) { null } as? Map<*, *> ?: return emptyList()
        val proxies = root["proxies"] as? List<*> ?: return emptyList()
        return proxies.mapIndexedNotNull { i, p ->
            val m = p as? Map<*, *> ?: return@mapIndexedNotNull null
            if (str(m["type"])?.lowercase() != "wireguard") return@mapIndexedNotNull null
            val conf = confOf(m) ?: return@mapIndexedNotNull null
            (str(m["name"])?.takeIf { it.isNotBlank() } ?: "WireGuard ${i + 1}") to conf
        }
    }

    private fun confOf(m: Map<*, *>): String? {
        val peer = (m["peers"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: m
        val privateKey = str(m["private-key"]) ?: return null
        val publicKey = str(peer["public-key"]) ?: return null
        val server = str(peer["server"]) ?: str(m["server"]) ?: return null
        val port = str(peer["port"]) ?: str(m["port"]) ?: return null

        val addresses = buildList {
            str(m["ip"])?.let { add(if ('/' in it) it else "$it/32") }
            str(m["ipv6"])?.let { add(if ('/' in it) it else "$it/128") }
        }
        val allowed = list(peer["allowed-ips"] ?: m["allowed-ips"]).toMutableList()
        if (allowed.isEmpty()) { allowed += "0.0.0.0/0"; allowed += "::/0" }
        // an IPv6 address with no IPv6 route lets IPv6 traffic go AROUND the tunnel
        // (mobile networks route IPv6 natively) — the whole family goes in
        if (m["ipv6"] != null && allowed.none { it.contains(':') }) allowed += "::/0"

        val endpointHost = if (server.contains(':') && !server.startsWith("[")) "[$server]" else server
        val sb = StringBuilder()
        sb.append("[Interface]\n")
        sb.append("PrivateKey = ").append(privateKey).append('\n')
        if (addresses.isNotEmpty()) sb.append("Address = ").append(addresses.joinToString(", ")).append('\n')
        list(m["dns"]).takeIf { it.isNotEmpty() }?.let { sb.append("DNS = ").append(it.joinToString(", ")).append('\n') }
        str(m["mtu"])?.let { sb.append("MTU = ").append(it).append('\n') }
        (m["amnezia-wg-option"] as? Map<*, *>)?.let { awg ->
            for ((k, confKey) in AWG_KEYS) str(awg[k])?.let { sb.append(confKey).append(" = ").append(it).append('\n') }
        }
        sb.append("\n[Peer]\n")
        sb.append("PublicKey = ").append(publicKey).append('\n')
        str(peer["pre-shared-key"] ?: m["pre-shared-key"])?.let { sb.append("PresharedKey = ").append(it).append('\n') }
        sb.append("AllowedIPs = ").append(allowed.joinToString(", ")).append('\n')
        sb.append("Endpoint = ").append(endpointHost).append(':').append(port).append('\n')
        str(peer["persistent-keepalive"] ?: m["persistent-keepalive"])?.let {
            sb.append("PersistentKeepalive = ").append(it).append('\n')
        }
        return sb.toString()
    }

    private fun str(v: Any?): String? = v?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun list(v: Any?): List<String> = when (v) {
        is List<*> -> v.mapNotNull { str(it) }
        null -> emptyList()
        else -> str(v)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    }
}
