package com.zephyr.browser

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.ui.MenuSheets
import kotlinx.coroutines.flow.first

/** Media found on the page: the sheet of its videos and their download. */
internal class PageMedia(private val activity: MainActivity) {

    /** Parsed media candidates found on the current page (deduped; the sheet
     *  Re-sorts them for display). Adaptive (video-only / audio-only) YouTube
     *  streams are kept too — the sheet muxes video+audio on download. */
    private val foundMedia = ArrayDeque<MainActivity.SniffedMedia>()

    /** Belt-and-braces reopen cap for the self-refreshing video sheet
     *  (native dedupe already makes reopen loops impossible — the probe adds
     *  nothing new the second time, so foundMedia stops growing). */
    private var videoSheetReopens = 0

    /** YouTube itags that carry BOTH audio+video (progressive). */
    private val YT_MUXED = mapOf(
        18 to "360p", 22 to "720p", 37 to "1080p", 35 to "480p", 34 to "360p", 36 to "240p")

    /** Adaptive VIDEO-only itags → quality label (kind=1; the audio
     *  track is muxed in on download). Modern YouTube serves everything above
     *  360p ONLY like this — rejecting these itags is exactly why the sheet
     *  used to find "nothing" on current watch pages. */
    private val YT_VIDEO = mapOf(
        133 to "240p", 134 to "360p", 135 to "480p", 136 to "720p", 137 to "1080p",
        160 to "144p", 242 to "360p", 243 to "480p", 244 to "480p", 247 to "720p",
        248 to "1080p", 271 to "1440p", 313 to "2160p",
        298 to "720p60", 299 to "1080p60", 302 to "720p60", 303 to "1080p60",
        308 to "1440p60", 315 to "2160p60")

    /** Adaptive AUDIO-only itags → bitrate label (kind=2). */
    private val YT_AUDIO = mapOf(
        139 to "48 kbps", 140 to "128 kbps", 258 to "160 kbps", 256 to "192 kbps")

    /** The shared audio track that adaptive (video-only) rows download
     *  together with their video stream — itag 140 preferred, then 139/258. */
    @Volatile private var bestAudioUrl: String? = null

    /** YouTube itag of a googlevideo URL (null for everything else). */
    private fun ytItagOf(url: String): Int? = try {
        val u = Uri.parse(url)
        if (u.host?.lowercase()?.endsWith("googlevideo.com") == true)
            u.getQueryParameter("itag")?.toIntOrNull() else null
    } catch (_: Exception) { null }

    /** Preference rank of an audio-only googlevideo URL for the mux download. */
    private fun audioRank(url: String): Int = when (ytItagOf(url)) {
        140 -> 4; 139 -> 3; 258 -> 3; 256 -> 2; else -> 0
    }

    /**
     * MSE players fetch googlevideo files in RANGE CHUNKS — the same itag shows
     * up as many different URLs (...&range=0-9999&...). Dropping the range
     * param turns a chunk URL back into the FULL-file URL (everything else
     * stays byte-for-byte identical, so signatures keep working).
     */
    private fun stripRangeParam(url: String): String {
        try {
            if (!url.contains("range=")) return url
            val q = url.indexOf('?')
            if (q < 0) return url
            val base = url.substring(0, q)
            val params = url.substring(q + 1).split('&')
                .filter { it.isNotEmpty() && !it.startsWith("range=") }
            return if (params.isEmpty()) base else base + "?" + params.joinToString("&")
        } catch (_: Exception) { return url }
    }

    /** Bridge entry — the page reported a playable/streamable media URL. */
    fun onMediaFoundInternal(rawUrl: String) {
        if (rawUrl.length < 8 || !rawUrl.startsWith("http")) return
        // Chunked MSE requests become their full-file URL before parsing
        val url = if (rawUrl.contains("googlevideo.com")) stripRangeParam(rawUrl) else rawUrl
        val candidate = parseSniffed(url) ?: return
        activity.main.post {
            // Remember the best audio-only track…
            if (candidate.kind == 2) {
                val cur = bestAudioUrl
                if (cur == null || audioRank(candidate.url) >= audioRank(cur)) {
                    bestAudioUrl = candidate.url
                    // …and attach it to every already-collected video-only row
                    foundMedia.forEach { if (it.kind == 1) it.audioUrl = bestAudioUrl }
                }
            } else if (candidate.kind == 1 && candidate.audioUrl == null) {
                candidate.audioUrl = bestAudioUrl
            }
            // Dedup — by exact URL always, googlevideo streams additionally
            // by ITAG (the same itag legitimately arrives with different
            // query params from different page paths)
            val itag = ytItagOf(candidate.url)
            foundMedia.removeAll { m ->
                m.url == candidate.url || (itag != null && ytItagOf(m.url) == itag)
            }
            foundMedia.addFirst(candidate)
            while (foundMedia.size > 12) foundMedia.removeLast()
        }
    }

    /** Bridge entry — the page reported a cross-origin iframe PLAYER
     *  source (see Scripts.MEDIA_PROBE / MEDIA_SNIFFER embeds()). Movie sites
     *  embed players from other origins; the DOM walk cannot enter them, so
     *  the sheet offers opening the player page in a new tab instead, where
     *  the sniffer then catches the direct media URLs. */
    fun onEmbedFoundInternal(rawUrl: String) {
        if (rawUrl.length < 8 || !rawUrl.startsWith("http")) return
        try {
            // dedupe by exact URL + cap: max 5 embed rows, 12 rows total
            // (the same total cap onMediaFoundInternal keeps)
            if (foundMedia.any { it.url == rawUrl }) return
            if (foundMedia.count { it.kind == 3 } >= 5) return
            val host = (Uri.parse(rawUrl).host ?: "").removePrefix("www.")
            val candidate = MainActivity.SniffedMedia(rawUrl, activity.getString(R.string.sniff_embed, host),
                isHls = false, size = 0, kind = 3)
            foundMedia.addFirst(candidate)
            while (foundMedia.size > 12) foundMedia.removeLast()
        } catch (_: Exception) {}
    }

    /** Raw URL → labeled candidate; null = junk to ignore.
     *  Googlevideo URLs now map through the FULL itag table — muxed,
     *  adaptive video (kind=1) and audio-only (kind=2) streams all survive. */
    private fun parseSniffed(url: String): MainActivity.SniffedMedia? {
        return try {
            val u = Uri.parse(url)
            val host = u.host?.lowercase() ?: ""
            val lower = url.lowercase()
            when {
                host.endsWith("googlevideo.com") -> {
                    // YouTube CDN — the itag decides what the stream carries
                    val itag = u.getQueryParameter("itag")?.toIntOrNull() ?: return null
                    val size = u.getQueryParameter("clen")?.toLongOrNull() ?: 0L
                    when {
                        YT_MUXED.containsKey(itag) ->
                            MainActivity.SniffedMedia(url, "YouTube · " + YT_MUXED[itag] + " · MP4",
                                isHls = false, size = size, kind = 0)
                        YT_VIDEO.containsKey(itag) ->
                            MainActivity.SniffedMedia(url, "YouTube · " + YT_VIDEO[itag],
                                isHls = false, size = size, needsAudio = true, kind = 1)
                        YT_AUDIO.containsKey(itag) ->
                            MainActivity.SniffedMedia(url, "YouTube · M4A · " + YT_AUDIO[itag],
                                isHls = false, size = size, kind = 2)
                        else -> null
                    }
                }
                lower.contains(".mpd") -> null   // DASH manifest — can't stitch without muxing
                lower.contains(".m3u8") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_hls), isHls = true, size = 0)
                lower.contains(".mp4") || lower.contains("videoplayback") && !host.endsWith("googlevideo.com") ->
                    MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "MP4", host.removePrefix("www.")), isHls = false, size = 0)
                lower.contains(".webm") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "WebM", host.removePrefix("www.")), isHls = false, size = 0)
                lower.contains(".m4v") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "M4V", host.removePrefix("www.")), isHls = false, size = 0)
                // Movie sites hand out these direct-link extensions too
                lower.contains(".mov") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "MOV", host.removePrefix("www.")), isHls = false, size = 0)
                lower.contains(".mkv") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "MKV", host.removePrefix("www.")), isHls = false, size = 0)
                lower.contains(".flv") -> MainActivity.SniffedMedia(url, activity.getString(R.string.sniff_video_kind, "FLV", host.removePrefix("www.")), isHls = false, size = 0)
                else -> null
            }
        } catch (_: Exception) { null }
    }

    /** Sheet ordering helpers — resolution from the label ("720p60"→720). */
    private fun sniffRes(m: MainActivity.SniffedMedia): Int =
        Regex("""(\d{3,4})p""").find(m.label)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** Bitrate from an audio-only label ("M4A · 128 kbps"→128). */
    private fun sniffKbps(m: MainActivity.SniffedMedia): Int =
        Regex("""(\d+)\s*kbps""").find(m.label)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /**
     * The floating pill is GONE. The sniffer now lives in the main menu and opens
     * a premium sheet: quality-labeled rows + download / external-player actions
     * + the sniffer toggle right inside. Every open fires a one-shot MEDIA_PROBE
     * and the sheet self-reopens once if the probe lands new finds. Cross-origin
     * iframe players appear as "Player · host" rows (kind 3 — the pill opens the
     * player in a new tab), the refresh row is rendered ALWAYS (even on an empty
     * sheet — "start playback, then retry"), and the empty state explains that
     * flow under the scanning line.
     */
    fun showVideoSheet(fromMenu: Boolean = true) {
        // Opening the sheet fires a ONE-SHOT on-demand probe
        // (Scripts.MEDIA_PROBE). The passive sniffer pref governs only the
        // always-on hooks — the sheet itself always scans the current page on
        // demand.
        if (fromMenu) videoSheetReopens = 0
        val wvProbe = activity.tabs.current?.webView
        try { wvProbe?.evaluateJavascript(Scripts.MEDIA_PROBE, null) } catch (_: Exception) {}

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(activity)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        val onSurface = com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnSurface)
        val onVariant = com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnSurfaceVariant)
        val primary = com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorPrimary)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(20))
        }
        val host = Urls.domainOf(activity.tabs.current?.webView?.url ?: activity.tabs.current?.pageUrlSnapshot ?: "")
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.sniff_title)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
        })
        val subLine = TextView(activity).apply {
            text = if (host.isEmpty()) activity.getString(R.string.sniff_sheet_sub)
            else activity.getString(R.string.sniff_sheet_sub_site, host)
            textSize = 12.5f
            setPadding(activity.dp(4), 0, activity.dp(4), activity.dp(10))
            setTextColor(onVariant)
        }
        root.addView(subLine)

        // rows live in their own column so background probes can refresh in place
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (activity.resources.displayMetrics.heightPixels * 0.58f).toInt()
            )
        }
        root.addView(scroll)

        val tab = activity.tabs.current
        val pageUa = tab?.webView?.settings?.userAgentString
        val pageRef = tab?.pageUrlSnapshot
        val pageCookies = try { PrivateProfile.cookies(activity.tabs.current?.incognito == true).getCookie(pageRef ?: "") } catch (_: Exception) { null }

        lateinit var rebuild: () -> Unit

        /** Background: real resolution + preview frame straight from the stream. */
        fun probeMeta(m: MainActivity.SniffedMedia) {
            if (m.probeState != 0 || m.kind == 3) return
            MediaThumbs.cached(m.url)?.let {
                m.width = it.width; m.height = it.height
                m.durationMs = it.durationMs; m.thumb = it.frame
                m.probeState = 2
                return
            }
            m.probeState = 1
            Thread {
                val meta = MediaThumbs.probe(m.url, pageUa, pageRef, pageCookies)
                activity.main.post {
                    if (meta != null) {
                        m.width = meta.width; m.height = meta.height
                        m.durationMs = meta.durationMs; m.thumb = meta.frame
                    }
                    m.probeState = 2
                    if (sheet.isShowing) rebuild()
                }
            }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }

        /** Background: dig the real media links out of an iframe player page. */
        fun resolveEmbed(m: MainActivity.SniffedMedia) {
            if (m.resolveState != 0) return
            m.resolveState = 1
            rebuild()
            Thread {
                val found = EmbedResolver.resolve(m.url, pageRef, pageUa, pageCookies)
                activity.main.post {
                    m.resolveState = if (found.isEmpty()) 3 else 2
                    for (f in found) {
                        if (foundMedia.any { it.url == f.url }) continue
                        val fHost = (Uri.parse(f.url).host ?: "").removePrefix("www.")
                        val label = buildString {
                            if (f.quality.isNotBlank()) append(f.quality).append(" · ")
                            append(if (f.isHls) "HLS" else f.url.substringAfterLast('.')
                                .substringBefore('?').uppercase().take(4))
                            if (fHost.isNotBlank()) append(" · ").append(fHost)
                        }
                        foundMedia.addFirst(MainActivity.SniffedMedia(f.url, label, isHls = f.isHls, size = 0, kind = 0))
                    }
                    while (foundMedia.size > 16) foundMedia.removeLast()
                    if (found.isNotEmpty()) {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.sniff_found_n, found.size),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    if (sheet.isShowing) rebuild()
                }
            }.apply { isDaemon = true }.start()
        }

        /** 16:9 preview tile: the probed frame, or a placeholder glyph. */
        fun thumbTile(m: MainActivity.SniffedMedia): View {
            val frame = android.widget.FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(activity.dp(92), activity.dp(58)).apply { marginEnd = activity.dp(12) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = activity.dp(12).toFloat()
                    setColor(com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorSurfaceVariant))
                }
                clipToOutline = true
            }
            val img = ImageView(activity).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val bmp = m.thumb
            if (bmp != null && !bmp.isRecycled) {
                img.setImageBitmap(bmp)
            } else {
                img.scaleType = ImageView.ScaleType.CENTER
                img.setImageResource(
                    when {
                        m.kind == 3 -> R.drawable.ic_website
                        m.kind == 2 -> R.drawable.ic_music_note
                        else -> R.drawable.ic_video
                    }
                )
                img.imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                if (m.probeState == 1) img.alpha = 0.35f
            }
            frame.addView(img)

            // duration chip in the corner, once we know it
            val dur = MediaThumbs.formatDuration(m.durationMs)
            if (dur.isNotEmpty()) frame.addView(TextView(activity).apply {
                text = dur
                textSize = 9.5f
                setTextColor(android.graphics.Color.WHITE)
                setPadding(activity.dp(4), activity.dp(1), activity.dp(4), activity.dp(1))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = activity.dp(5).toFloat()
                    setColor(0xCC000000.toInt())
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                ).apply { bottomMargin = activity.dp(4); marginEnd = activity.dp(4) }
            })
            return frame
        }

        /** Small accent pill used for the download / open actions. */
        fun actionPill(labelRes: Int, iconRes: Int, onClick: () -> Unit): View =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(12), activity.dp(8), activity.dp(14), activity.dp(8))
                background = com.zephyr.browser.settings.SettingsUi.roundedFill(activity, activity.dp(18))
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = activity.dp(6) }
                addView(ImageView(activity).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnPrimary))
                    layoutParams = LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply { marginEnd = activity.dp(6) }
                })
                addView(TextView(activity).apply {
                    text = activity.getString(labelRes)
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnPrimary))
                })
                setOnClickListener { onClick() }
            }

        rebuild = fun() {
            listCol.removeAllViews()

            if (!Prefs.videoSniffer) {
                listCol.addView(TextView(activity).apply {
                    text = activity.getString(R.string.sniff_disabled_note)
                    textSize = 13.5f
                    setPadding(activity.dp(4), 0, activity.dp(4), activity.dp(8))
                    setTextColor(onVariant)
                })
            }

            // Ordering: playable rows first by resolution, audio next,
            // unresolved players last.
            val ordered = foundMedia.toList().sortedWith(
                compareBy<MainActivity.SniffedMedia> { it.kind }
                    .thenByDescending {
                        when (it.kind) {
                            2 -> sniffKbps(it)
                            3 -> 0
                            else -> if (it.height > 0) it.height else sniffRes(it)
                        }
                    })

            if (ordered.isEmpty() && Prefs.videoSniffer) {
                listCol.addView(TextView(activity).apply {
                    text = activity.getString(R.string.sniff_scanning)
                    textSize = 13.5f
                    setPadding(activity.dp(4), activity.dp(6), activity.dp(4), activity.dp(4))
                    setTextColor(onVariant)
                })
                listCol.addView(TextView(activity).apply {
                    text = activity.getString(R.string.sniff_none_hint)
                    textSize = 12.5f
                    setPadding(activity.dp(4), 0, activity.dp(4), activity.dp(8))
                    setTextColor(onVariant)
                })
            }

            for (m in ordered) {
                if (m.kind != 3) probeMeta(m)

                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
                    background = com.zephyr.browser.settings.SettingsUi.rounded(activity, activity.dp(18))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(8) }
                }
                card.addView(thumbTile(m))

                val textCol = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                // title: the PROBED resolution wins over the guessed label
                val badge = MediaThumbs.resolutionBadge(m.width, m.height)
                val title = when {
                    m.kind == 3 -> m.label
                    badge.isNotEmpty() && !m.label.contains(badge) -> badge + " · " + m.label
                    else -> if (m.kind == 0 && m.label.startsWith("YouTube"))
                        m.label + " · " + activity.getString(R.string.sniff_mux_badge) else m.label
                }
                textCol.addView(TextView(activity).apply {
                    text = title
                    textSize = 14f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(onSurface)
                })
                // subtitle: exact pixels + size, else the bare url
                val bits = ArrayList<String>()
                if (m.width > 0 && m.height > 0) bits.add(m.width.toString() + "×" + m.height)
                if (m.size > 0) bits.add(android.text.format.Formatter.formatFileSize(activity, m.size))
                if (bits.isEmpty()) bits.add(
                    m.url.substringAfter("//").let { if (it.length > 42) it.take(39) + "…" else it }
                )
                textCol.addView(TextView(activity).apply {
                    text = bits.joinToString(" · ")
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setPadding(0, activity.dp(2), 0, 0)
                    setTextColor(onVariant)
                })
                // adaptive / audio-only / resolver hints
                val hint = when {
                    m.kind == 1 -> activity.getString(R.string.sniff_mux_needed)
                    m.kind == 2 -> activity.getString(R.string.sniff_mux_audio_only)
                    m.kind == 3 && m.resolveState == 1 -> activity.getString(R.string.sniff_resolving)
                    m.kind == 3 && m.resolveState == 3 -> activity.getString(R.string.sniff_resolve_empty)
                    m.kind == 3 -> activity.getString(R.string.sniff_resolve_hint)
                    else -> null
                }
                if (hint != null) textCol.addView(TextView(activity).apply {
                    text = hint
                    textSize = 11.5f
                    maxLines = 2
                    setPadding(0, activity.dp(1), 0, 0)
                    setTextColor(primary)
                })
                card.addView(textCol)

                if (m.kind == 3) {
                    // player page: try to dig the real links out of it, or open it
                    card.addView(ImageButton(activity).apply {
                        setImageResource(R.drawable.ic_open_new)
                        background = com.zephyr.browser.ui.MenuSheets.roundedRipple(activity, 22)
                        setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
                        layoutParams = LinearLayout.LayoutParams(activity.dp(42), activity.dp(42))
                        imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                        contentDescription = activity.getString(R.string.sniff_open_tab)
                        setOnClickListener {
                            sheet.dismiss()
                            openEmbedInTab(m.url)
                        }
                    })
                    if (m.resolveState != 1) card.addView(
                        actionPill(R.string.sniff_find_video, R.drawable.ic_search) { resolveEmbed(m) }
                    )
                } else {
                    card.addView(ImageButton(activity).apply {
                        setImageResource(R.drawable.ic_play)
                        background = com.zephyr.browser.ui.MenuSheets.roundedRipple(activity, 22)
                        setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
                        layoutParams = LinearLayout.LayoutParams(activity.dp(42), activity.dp(42))
                        imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                        contentDescription = activity.getString(R.string.sniff_open_player)
                        setOnClickListener {
                            try {
                                activity.startActivity(android.content.Intent.createChooser(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                        setDataAndType(Uri.parse(m.url), "video/*")
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }, activity.getString(R.string.sniff_open_player)))
                            } catch (_: Exception) {
                                Toast.makeText(activity, R.string.app_not_found, Toast.LENGTH_SHORT).show()
                            }
                        }
                    })
                    card.addView(actionPill(R.string.dm_download, R.drawable.ic_download) {
                        sheet.dismiss()
                        if (m.kind == 1) enqueueMuxDownloadFor(m) else downloadMediaUrl(m.url, m.label, m.kind)
                    })
                }
                listCol.addView(card)
            }
        }
        rebuild()

        // auto-resolve the player rows as soon as the sheet opens — this is the
        // whole point: the user wants the VIDEO, not a link to the player page
        foundMedia.toList().filter { it.kind == 3 && it.resolveState == 0 }
            .take(3).forEach { resolveEmbed(it) }

        // Sniffer toggle INSIDE the sheet
        val toggleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(4), activity.dp(8), activity.dp(4), 0)
            isClickable = true
        }
        val sw = com.google.android.material.materialswitch.MaterialSwitch(activity).apply { isChecked = Prefs.videoSniffer }
        toggleRow.addView(TextView(activity).apply {
            text = activity.getString(R.string.sniff_toggle)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(onSurface)
        })
        toggleRow.addView(sw)
        toggleRow.setOnClickListener { sw.toggle() }
        sw.setOnCheckedChangeListener { _, on -> Prefs.setVideoSniffer(on); rebuild() }
        root.addView(toggleRow)

        // «scan again» — re-probes the page in place, no sheet flicker
        root.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(12), 0, activity.dp(12))
            background = com.zephyr.browser.ui.MenuSheets.roundedRipple(activity, 18)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(6) }
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_refresh_list)
                setPadding(0, 0, activity.dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(activity.dp(22), activity.dp(22))
                imageTintList = android.content.res.ColorStateList.valueOf(primary)
            })
            addView(TextView(activity).apply {
                text = activity.getString(R.string.sniff_refresh)
                textSize = 14f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(primary)
            })
            setOnClickListener {
                try { activity.tabs.current?.webView?.evaluateJavascript(Scripts.MEDIA_PROBE, null) } catch (_: Exception) {}
                activity.main.postDelayed({ if (sheet.isShowing) rebuild() }, 900)
            }
        })

        sheet.setContentView(root)
        sheet.show()
        // Results from the probe land through the bridge a moment later —
        // refresh the rows IN PLACE instead of reopening the sheet.
        activity.main.postDelayed({ try { if (sheet.isShowing) rebuild() } catch (_: Exception) {} }, 900)
        activity.main.postDelayed({ try { if (sheet.isShowing) rebuild() } catch (_: Exception) {} }, 2200)
    }

    /**
     * An embedded player refuses to render as a TOP-LEVEL page — it checks the
     * Referer and serves a blank body to direct hits. Opening it in a tab now
     * replays the page it was embedded on as the Referer, which is exactly
     * what the player expects.
     */
    fun openEmbedInTab(embedUrl: String) {
        val referer = activity.tabs.current?.pageUrlSnapshot
        val tab = activity.tabs.newTab(embedUrl, activity.tabs.current?.incognito ?: false)
        val wv = activity.tabs.ensureWebView(tab)
        activity.wireWebView(wv, tab)
        activity.attachPageView(wv)
        activity.hideHome()
        try {
            if (!referer.isNullOrBlank()) {
                wv.loadUrl(embedUrl, mapOf("Referer" to referer))
            } else {
                wv.loadUrl(embedUrl)
            }
        } catch (_: Exception) {
            try { wv.loadUrl(embedUrl) } catch (_: Exception) {}
        }
        tab.pageUrlSnapshot = embedUrl
    }

    /** Downloads a sniffed media URL (HLS → segment stitcher, direct → normal chain). */
    fun downloadMediaUrl(url: String, label: String = "", kind: Int = 0) {
        val tab = activity.tabs.current
        val ua = tab?.webView?.settings?.userAgentString
        val referer = tab?.pageUrlSnapshot
        val cookies = try { PrivateProfile.cookies(activity.tabs.current?.incognito == true).getCookie(url) } catch (_: Exception) { null }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        if (url.contains(".m3u8", ignoreCase = true)) {
            DownloadEngine.enqueueHls(url, "video_$stamp.ts", ua, cookies, referer)
            Toast.makeText(activity, R.string.dl_started, Toast.LENGTH_SHORT).show()
        } else {
            // Youtube CDN hits get a meaningful name (the old chain saved them as
            // the useless "videoplayback" without extension). Audio itags get an
            // .m4a name; adaptive video names resolve through the video table
            // (used when no audio track was sniffed).
            val name = if (url.contains("googlevideo.com")) {
                val itag = Regex("""\bitag=(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()
                when {
                    kind == 2 || YT_AUDIO.containsKey(itag) -> "youtube_audio_$stamp.m4a"
                    else -> {
                        val q = YT_MUXED[itag] ?: YT_VIDEO[itag] ?: "video"
                        "youtube_${q}_$stamp.mp4"
                    }
                }
            } else {
                Urls.guessName(url).ifBlank { "video_$stamp" }.let {
                    if (it.contains('.')) it else "$it.mp4"
                }
            }
            activity.downloads.startDownload(url, ua, null, name)
        }
    }

    /**
     * An ADAPTIVE (video-only) YouTube stream is downloaded together with the
     * best sniffed audio track — DownloadEngine.enqueueMuxDownload fetches both
     * and merges them into a single .mp4 (MediaMuxer).
     */
    private fun enqueueMuxDownloadFor(m: MainActivity.SniffedMedia) {
        val tab = activity.tabs.current
        val ua = tab?.webView?.settings?.userAgentString
        val referer = tab?.pageUrlSnapshot
        val audio = m.audioUrl ?: bestAudioUrl
        if (audio == null) {
            // no audio track was sniffed on this page — download the video
            // alone rather than nothing (name says the quality)
            downloadMediaUrl(m.url, m.label, kind = 1)
            return
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val q = Regex("""(\d{3,4}p\d*)""").find(m.label)?.groupValues?.get(1) ?: "video"
        val name = "youtube_${q}_$stamp.mp4"
        val cookies = try { PrivateProfile.cookies(activity.tabs.current?.incognito == true).getCookie(m.url) } catch (_: Exception) { null }
        DownloadEngine.enqueueMuxDownload(
            videoUrl = m.url,
            audioUrl = audio,
            fileName = name,
            userAgent = ua,
            cookies = cookies,
            referer = referer
        )
        Toast.makeText(activity, R.string.sniff_mux_progress, Toast.LENGTH_SHORT).show()
    }
}
