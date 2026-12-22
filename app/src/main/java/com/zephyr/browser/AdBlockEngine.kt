package com.zephyr.browser

/**
 * EasyList / AdGuard / hosts-compatible ad block engine.
 *
 * Matching (Adblock Plus semantics):
 *  - `^` is a separator: one char that is not alnum and not one of `-._%~`,
 *    or the end of the URL;
 *  - `||host` anchors to the request host or a subdomain; `|…|` anchor start/end;
 *    `*` is a wildcard;
 *  - options: third-party (3p / 1p), domain=, important. Type options
 *    (script, image, …) cannot be checked in a WebView interceptor, so such
 *    rules apply to any subresource. Options that cannot be honoured ($csp,
 *    $removeparam, $redirect-rule, $document, $popup, …) skip the rule
 *    rather than let it misfire;
 *  - network rules are indexed by their longest literal token, and a request
 *    URL is split into the same tokens once, so a lookup costs a few hash hits
 *    even with 100k rules;
 *  - element hiding: `##` / `#@#`, generic and per domain;
 *  - scriptlets (`#%#//scriptlet(…)`, `##+js(…)`) for named sites, run by
 *    [Scriptlets.RUNTIME]. CSS injection (`#$#`), HTML filters (`$$`, `##^`)
 *    and procedural selectors are skipped.
 *
 * Rules are parsed by a [Builder] off to the side; [install] swaps the finished,
 * read-only [Snapshot] in at once. Readers (Chromium's network threads) take
 * no locks, and the old rules keep working until the new ones are complete.
 */
class AdBlockEngine {

    class NetRule(
        val segs: List<Seg>,               // literal segments separated by '*' / '^'
        val anchoredStartDomain: Boolean,  // ||host
        val anchoredStart: Boolean,        // |…
        val anchoredEnd: Boolean,          // …|
        val trailingCaret: Boolean,        // …^ (separator or end)
        val thirdParty: Boolean?,          // null = any
        val important: Boolean,
        val domainAllow: Set<String>?,
        val domainDeny: Set<String>?,
    ) {
        class Seg(val text: String, val sepBefore: Char?) // null | '*' | '^'
    }

    internal class ElemRule(val domainAllow: List<String>, val domainDeny: List<String>, val selector: String)

    internal class ScriptletRule(val domainDeny: List<String>, val call: Scriptlets.Call)

    /** Everything one set of filter lists produced. Never changed after [Builder.build]. */
    class Snapshot internal constructor(
        internal val blockIndex: Map<String, List<NetRule>>,
        internal val allowIndex: Map<String, List<NetRule>>,
        private val genericHide: List<ElemRule>,
        private val domainHide: List<ElemRule>,
        private val unhide: List<Pair<List<String>, String>>,
        /** By the domain the rule names: looked up for the page host and each parent domain. */
        private val scriptlets: Map<String, List<ScriptletRule>>,
        private val scriptletExceptions: List<Pair<List<String>, String>>,
        val ruleCount: Int,
    ) {
        private val scriptletCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 48
        }

        /** The scriptlet calls for [pageHost] as JSON (`[["name","arg"],…]`), exceptions applied. */
        fun scriptletsJson(pageHost: String): String {
            synchronized(scriptletCache) { scriptletCache[pageHost]?.let { return it } }
            val off = scriptletExceptions.asSequence()
                .filter { (domains, _) -> domains.isEmpty() || domains.any { hostMatchesDomain(pageHost, it) } }
                .map { it.second }.toHashSet()
            val calls = LinkedHashMap<String, Scriptlets.Call>()
            var d = pageHost
            while (d.isNotEmpty()) {
                scriptlets[d]?.forEach { r ->
                    if (r.call.key !in off && r.domainDeny.none { hostMatchesDomain(pageHost, it) }) calls[r.call.key] = r.call
                }
                d = d.substringAfter('.', "")
            }
            val json = if (calls.isEmpty()) "[]" else Scriptlets.toJson(calls.values.toList())
            synchronized(scriptletCache) { scriptletCache[pageHost] = json }
            return json
        }

        /** Element-hiding CSS per page host; the same host asks again on every load. */
        private val cssCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 48
        }

        fun elementHideCss(pageHost: String): String {
            synchronized(cssCache) { cssCache[pageHost]?.let { return it } }
            val css = buildCss(pageHost)
            synchronized(cssCache) { cssCache[pageHost] = css }
            return css
        }

        private fun buildCss(pageHost: String): String {
            val excluded = unhide.asSequence()
                .filter { (domains, _) -> domains.isEmpty() || domains.any { hostMatchesDomain(pageHost, it) } }
                .map { it.second }.toHashSet()
            val sb = StringBuilder(CSS_MARK)
            fun add(r: ElemRule) {
                if (r.selector in excluded) return
                if (r.domainDeny.isNotEmpty() && r.domainDeny.any { hostMatchesDomain(pageHost, it) }) return
                // one rule per selector: a selector this engine cannot parse is
                // dropped alone instead of voiding a whole selector list
                sb.append(r.selector).append(HIDE_DECL)
            }
            for (r in genericHide) add(r)
            for (r in domainHide) if (r.domainAllow.any { hostMatchesDomain(pageHost, it) }) add(r)
            return if (sb.length == CSS_MARK.length) "" else sb.toString()
        }

        internal companion object {
            val EMPTY = Snapshot(emptyMap(), emptyMap(), emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(), 0)
        }
    }

    @Volatile private var snapshot: Snapshot = Snapshot.EMPTY

    fun install(b: Builder) { snapshot = b.build() }

    fun size(): Int = snapshot.ruleCount

    /** Pure data, no locks: safe from Chromium threads. */
    fun shouldBlock(requestUrl: String, pageUrl: String): Boolean {
        val s = snapshot
        val requestHost = hostOf(requestUrl)
        if (requestHost.isEmpty()) return false
        val pageHost = hostOf(pageUrl)
        val urlLower = requestUrl.lowercase()
        val tokens = tokensOf(urlLower, requestHost)
        // $important blocks beat any exception
        if (matchesAny(s.blockIndex, tokens, urlLower, requestHost, pageHost, importantOnly = true)) return true
        if (matchesAny(s.allowIndex, tokens, urlLower, requestHost, pageHost)) return false
        return matchesAny(s.blockIndex, tokens, urlLower, requestHost, pageHost)
    }

    /** CSS hiding ad elements on [pageHost], exceptions applied; "" when there is none. */
    fun elementHideCss(pageHost: String): String = snapshot.elementHideCss(pageHost)

    fun scriptletsJson(pageHost: String): String = snapshot.scriptletsJson(pageHost)

    // ---------------- building ----------------

    /** Collects rules from filter lists; [build] makes the [Snapshot]. Not thread-safe: one builder per job. */
    class Builder {
        private val blockIndex = HashMap<String, MutableList<NetRule>>()
        private val allowIndex = HashMap<String, MutableList<NetRule>>()
        private val genericHide = ArrayList<ElemRule>()
        private val domainHide = ArrayList<ElemRule>()
        private val unhide = ArrayList<Pair<List<String>, String>>()
        private val scriptlets = HashMap<String, MutableList<ScriptletRule>>()
        private val scriptletExceptions = ArrayList<Pair<List<String>, String>>()
        private var ruleCount = 0

        fun addList(text: String) {
            for (line in text.lineSequence()) addLine(line)
        }

        fun build(): Snapshot = Snapshot(blockIndex, allowIndex, genericHide, domainHide, unhide,
            scriptlets, scriptletExceptions, ruleCount)

        /** Parses one filter-list line. Returns true if a rule was added. */
        fun addLine(line: String): Boolean {
            val l = line.trim()
            if (l.isEmpty() || l.startsWith("!") || l.startsWith("[")) return false
            // AdGuard scriptlets (exception marker first: it is the longer one)
            for ((marker, exception) in ADG_SCRIPTLET_MARKERS) {
                val idx = l.indexOf(marker)
                if (idx < 0) continue
                val body = l.substring(idx + marker.length).substringBeforeLast(')', "")
                return addScriptlet(l.substring(0, idx), Scriptlets.parseAdGuard(body), exception)
            }
            if (UNSUPPORTED_MARKERS.any { l.contains(it) }) return false

            // hosts-file line: "0.0.0.0 domain" / "127.0.0.1 domain"
            if (HOSTS_LINE.matches(l)) {
                val host = l.split(WHITESPACE).getOrNull(1) ?: return false
                if (host.contains('.') && host.all { it.isLetterOrDigit() || it == '.' || it == '-' })
                    return addLine("||$host^")
                return false
            }

            // element hiding (order matters: #@# before ##)
            for (marker in ELEM_MARKERS) {
                val idx = l.indexOf(marker)
                if (idx < 0) continue
                if (marker == "#?#") return false   // extended CSS: not supported
                return addElement(marker, l.substring(0, idx), l.substring(idx + marker.length).trim())
            }
            return addNetwork(l)
        }

        private fun domainsOf(part: String): Pair<List<String>, List<String>> {
            val allow = ArrayList<String>()
            val deny = ArrayList<String>()
            for (d in part.split(',')) {
                val dd = d.trim().lowercase()
                if (dd.isEmpty()) continue
                if (dd.startsWith("~")) deny.add(dd.removePrefix("~")) else allow.add(dd)
            }
            return allow to deny
        }

        private fun addScriptlet(domainsPart: String, call: Scriptlets.Call?, exception: Boolean): Boolean {
            call ?: return false
            val (allow, deny) = domainsOf(domainsPart)
            if (exception) { scriptletExceptions.add(allow to call.key); return true }
            // generic scriptlets would run on every page of every site
            if (allow.isEmpty()) return false
            val rule = ScriptletRule(deny, call)
            for (d in allow) if (!d.endsWith(".*")) scriptlets.getOrPut(d) { ArrayList(2) }.add(rule)
            ruleCount++
            return true
        }

        private fun addElement(marker: String, domainsPart: String, selector: String): Boolean {
            if (selector.isEmpty() || selector.length > 400) return false
            if (selector.startsWith("+js(")) {
                return addScriptlet(domainsPart, Scriptlets.parseUbo(selector.substring(4).substringBeforeLast(')', "")),
                    exception = marker == "#@#")
            }
            if (selector.startsWith("^")) return false                                 // HTML filter
            if (selector.contains('{') || selector.contains('}')) return false        // could inject CSS
            if (PROCS.any { selector.contains(it) }) return false                      // procedural: cannot emulate
            val (allow, deny) = domainsOf(domainsPart)
            when {
                marker == "#@#" -> unhide.add(allow to selector)
                allow.isEmpty() -> {
                    // native :has() is fine on one site, but too costly to match on every page
                    if (selector.contains(":has(")) return false
                    genericHide.add(ElemRule(allow, deny, selector))
                }
                else -> domainHide.add(ElemRule(allow, deny, selector))
            }
            ruleCount++
            return true
        }

        private fun addNetwork(line: String): Boolean {
            var body = line
            val isAllow = body.startsWith("@@")
            if (isAllow) body = body.substring(2)

            var thirdParty: Boolean? = null
            var important = false
            var domainAllow: MutableSet<String>? = null
            var domainDeny: MutableSet<String>? = null
            val dollar = body.lastIndexOf('$')
            if (dollar > 0) {
                val opts = body.substring(dollar + 1)
                body = body.substring(0, dollar)
                for (o in opts.split(',')) {
                    val opt = o.trim().lowercase()
                    when {
                        opt == "third-party" || opt == "3p" -> thirdParty = true
                        opt == "~third-party" || opt == "1p" -> thirdParty = false
                        opt == "important" -> important = true
                        opt.startsWith("domain=") -> {
                            for (d in opt.substring(7).split('|')) {
                                val dd = d.trim()
                                if (dd.startsWith("~")) (domainDeny ?: mutableSetOf<String>().also { domainDeny = it }).add(dd.removePrefix("~"))
                                else if (dd.isNotEmpty()) (domainAllow ?: mutableSetOf<String>().also { domainAllow = it }).add(dd)
                            }
                        }
                        // options that cannot be honoured: skip the rule rather than misfire
                        opt in SKIP_OPTS || SKIP_OPT_PREFIXES.any { opt.startsWith(it) } -> return false
                        opt.startsWith("~") -> return false   // inverted type: would over-block
                        // type hints (script, image, …): applied to any subresource
                    }
                }
            }
            if (body.isEmpty()) return false

            var pattern = body.trim().lowercase()
            var anchoredStartDomain = false
            var anchoredStart = false
            var anchoredEnd = false
            var trailingCaret = false
            if (pattern.startsWith("||")) { anchoredStartDomain = true; pattern = pattern.substring(2) }
            else if (pattern.startsWith("|")) { anchoredStart = true; pattern = pattern.substring(1) }
            if (pattern.endsWith("|")) { anchoredEnd = true; pattern = pattern.dropLast(1) }
            else if (pattern.endsWith("^")) { trailingCaret = true; pattern = pattern.dropLast(1) }
            if (pattern.isEmpty() || pattern.length > 600) return false
            if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) return false // regex rule
            // a regex-like character cannot be matched literally: such a rule is skipped
            // (cutting it short would block far more than its author meant)
            if (pattern.any { it in REGEX_CHARS }) return false

            val segs = ArrayList<NetRule.Seg>(4)
            val cur = StringBuilder()
            var sep: Char? = null
            for (c in pattern) {
                if (c == '*' || c == '^') {
                    segs.add(NetRule.Seg(cur.toString(), sep)); cur.setLength(0); sep = c
                } else cur.append(c)
            }
            segs.add(NetRule.Seg(cur.toString(), sep))

            val kw = keywordOf(pattern) ?: return false
            val rule = NetRule(segs, anchoredStartDomain, anchoredStart, anchoredEnd, trailingCaret,
                thirdParty, important, domainAllow, domainDeny)
            (if (isAllow) allowIndex else blockIndex).getOrPut(kw) { ArrayList(2) }.add(rule)
            ruleCount++
            return true
        }
    }

    companion object {
        private const val CSS_MARK = "/*zephyr:eh*/"
        private const val HIDE_DECL = "{display:none!important}\n"

        /** Non-separators for `^` (ABP: separator = any non-alnum except -._% and ~). */
        private val SEP_NOT = setOf('-', '.', '_', '%', '~')
        private val REGEX_CHARS = setOf('\\', '(', ')', '[', ']', '{', '}', '+')
        private val ELEM_MARKERS = listOf("#@#", "#?#", "##")
        private val ADG_SCRIPTLET_MARKERS = listOf("#@%#//scriptlet(" to true, "#%#//scriptlet(" to false)
        /** Raw JS injection, CSS injection and HTML filtering: never run, skipped. */
        private val UNSUPPORTED_MARKERS = listOf("#%#", "#@%#", "#$#", "#@$#", "#$?#", "$$", "$@$")
        private val PROCS = listOf(
            ":has-text(", ":-abp-", ":matches-", ":style(", ":remove(", "[-abp-properties=",
            ":upward(", ":xpath(", ":min-text-length(", ":watch-attr(", ":others(", ":if(", ":if-not(",
            ":nth-ancestor(", ":remove-attr(", ":remove-class(", ":contains(",
        )
        private val SKIP_OPTS = setOf("document", "popup", "generichide", "genericblock", "elemhide", "webrtc", "badfilter")
        private val SKIP_OPT_PREFIXES = listOf("csp", "removeparam", "denyallow", "replace", "dnsrewrite",
            "redirect-rule", "permissions", "header", "urltransform", "cookie")
        private val HOSTS_LINE = Regex("^(\\d{1,3}\\.){3}\\d{1,3}\\s+[\\w.\\-]+\\s*$")
        private val WHITESPACE = Regex("\\s+")

        fun isSepChar(c: Char): Boolean = !c.isLetterOrDigit() && c !in SEP_NOT

        /** Longest literal token (>= 3 chars) of a pattern: its index key. Same runs as [tokensOf]. */
        fun keywordOf(pattern: String): String? {
            var best: String? = null
            val sb = StringBuilder()
            fun flush() {
                if (sb.length >= 3 && (best == null || sb.length > best!!.length)) best = sb.toString()
                sb.setLength(0)
            }
            for (c in pattern) if (c.isLetterOrDigit()) sb.append(c) else flush()
            flush()
            return best
        }

        /** The alnum runs of a URL (>= 3 chars) plus the host's labels: the keys to look rules up by. */
        private fun tokensOf(urlLower: String, requestHost: String): Set<String> {
            val tokens = HashSet<String>(32)
            val sb = StringBuilder(32)
            for (c in urlLower) {
                if (c.isLetterOrDigit()) sb.append(c) else {
                    if (sb.length >= 3) tokens.add(sb.toString())
                    sb.setLength(0)
                }
            }
            if (sb.length >= 3) tokens.add(sb.toString())
            for (part in requestHost.split('.')) if (part.length >= 3) tokens.add(part)
            return tokens
        }

        private fun hostOf(url: String): String = try {
            val sep = url.indexOf("://")
            if (sep < 0) ""
            else {
                var rest = url.substring(sep + 3)
                rest = rest.substringBefore('/').substringBefore('?').substringBefore('#')
                if (rest.contains('@')) rest = rest.substringAfter('@')
                rest.substringBefore(':').lowercase()
            }
        } catch (_: Exception) { "" }

        fun hostMatchesDomain(host: String, domainRule: String): Boolean {
            if (domainRule.startsWith("||")) {
                val d = domainRule.substring(2); return host == d || host.endsWith(".$d")
            }
            if (domainRule.startsWith(".")) return host.endsWith(domainRule)
            return host == domainRule || host.endsWith(".$domainRule")
        }

        private fun matchesAny(
            index: Map<String, List<NetRule>>, tokens: Set<String>,
            urlLower: String, requestHost: String, pageHost: String,
            importantOnly: Boolean = false,
        ): Boolean {
            for (kw in tokens) {
                val rules = index[kw] ?: continue
                for (r in rules) {
                    if (importantOnly && !r.important) continue
                    if (matchRule(r, urlLower, requestHost, pageHost)) return true
                }
            }
            return false
        }

        private fun matchRule(r: NetRule, urlLower: String, requestHost: String, pageHost: String): Boolean {
            if (r.thirdParty != null) {
                val isThird = requestHost.isNotEmpty() && pageHost.isNotEmpty() &&
                    !hostMatchesDomain(requestHost, pageHost.removePrefix("www."))
                if (isThird != r.thirdParty) return false
            }
            if (r.domainDeny?.any { hostMatchesDomain(pageHost, it) } == true) return false
            if (r.domainAllow != null && r.domainAllow.none { hostMatchesDomain(pageHost, it) }) return false
            var idx = 0
            var first = true
            for (seg in r.segs) {
                val text = seg.text
                if (text.isEmpty()) continue
                val found = urlLower.indexOf(text, idx)
                if (found < 0) return false
                if (first) {
                    if (r.anchoredStart && found != 0) return false
                    if (r.anchoredStartDomain) {
                        val dom = text.substringBefore('/')
                        if (requestHost != dom && !requestHost.endsWith(".$dom")) return false
                    }
                    first = false
                }
                if (seg.sepBefore == '^') {
                    if (found == 0) return false
                    if (!isSepChar(urlLower[found - 1])) return false
                }
                idx = found + text.length
            }
            if (r.anchoredEnd) {
                if (idx != urlLower.length) return false
            } else if (r.trailingCaret && idx < urlLower.length) {
                if (!isSepChar(urlLower[idx])) return false
            }
            return true
        }
    }
}
