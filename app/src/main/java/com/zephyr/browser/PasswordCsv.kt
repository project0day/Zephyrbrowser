package com.zephyr.browser

/**
 * v1.9.23: password CSV in the format Chromium browsers read and write
 * (Kiwi, Chrome, Edge, Brave, Yandex): `name,url,username,password,note`.
 *
 * Import also understands the columns other managers use (Firefox `url`,
 * Bitwarden `login_uri`/`login_username`/`login_password`, our own older
 * `origin,username,password`), so one picker takes any of them. Pure text in,
 * text out: storage and encryption stay with the caller.
 */
object PasswordCsv {

    data class Entry(val origin: String, val username: String, val password: String)

    data class Parsed(val entries: List<Entry>, val skipped: Int)

    /** Thrown when the file has no column we can read a site or a password from. */
    class NotPasswordCsv : Exception()

    private val URL_COLS = listOf("url", "login_uri", "origin", "website", "hostname", "uri")
    private val USER_COLS = listOf("username", "login_username", "login", "user", "email")
    private val PASS_COLS = listOf("password", "login_password", "pass")

    fun parse(text: String): Parsed {
        val rows = rows(text.removePrefix("﻿"))
        if (rows.isEmpty()) throw NotPasswordCsv()
        val header = rows[0].map { it.trim().lowercase() }
        fun col(names: List<String>) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val ui = col(URL_COLS) ?: throw NotPasswordCsv()
        val pi = col(PASS_COLS) ?: throw NotPasswordCsv()
        val ni = col(USER_COLS)

        val out = ArrayList<Entry>()
        val seen = HashSet<Triple<String, String, String>>()
        var skipped = 0
        for (r in rows.drop(1)) {
            if (r.all { it.isBlank() }) continue
            val url = r.getOrNull(ui)?.trim().orEmpty()
            val pass = r.getOrNull(pi).orEmpty()
            val user = ni?.let { r.getOrNull(it)?.trim() }.orEmpty()
            // android:// app credentials have no web origin to fill on
            val origin = if (url.startsWith("http://") || url.startsWith("https://") || !url.contains("://"))
                Urls.originOf(url) else ""
            if (origin.isEmpty() || origin.endsWith("://") || pass.isEmpty()) { skipped++; continue }
            val key = Triple(origin, user, pass)
            if (seen.add(key)) out.add(Entry(origin, user, pass))
        }
        return Parsed(out, skipped)
    }

    /** Chromium's export layout, so Kiwi/Chrome import the file back as is. */
    fun write(entries: List<Entry>): String {
        val sb = StringBuilder("name,url,username,password,note\n")
        for (e in entries) {
            val host = android.net.Uri.parse(e.origin).host ?: e.origin
            sb.append(q(host)).append(',').append(q(e.origin + "/")).append(',')
                .append(q(e.username)).append(',').append(q(e.password)).append(",\n")
        }
        return sb.toString()
    }

    private fun q(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\""
        else s

    /** RFC 4180: quoted fields, "" inside quotes, line breaks inside quotes, CRLF or LF. */
    private fun rows(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val f = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { f.append('"'); i++ } else quoted = false
                } else f.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(f.toString()); f.setLength(0) }
                '\r' -> {}
                '\n' -> { row.add(f.toString()); f.setLength(0); rows.add(row); row = ArrayList() }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); rows.add(row) }
        return rows
    }
}
