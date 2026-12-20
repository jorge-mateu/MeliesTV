// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Spain's free-to-air guide (XMLTV), published daily by the TDTChannels project. Neither TV lets
 * other apps read its own guide. It has no Atresmedia channels (Antena 3, laSexta, neox, nova...).
 */
private const val GUIDE_URL = "https://www.tdtchannels.com/epg/TV.xml.gz"
const val GUIDE_MAX_AGE_MS = 12 * 3600_000L
private const val GUIDE_BEFORE_MS = 3600_000L
private const val GUIDE_AHEAD_MS = 36 * 3600_000L
private const val GUIDE_BUDGET_NS = 120_000_000_000L // the whole download and parse: seconds on a good day

// Channel names the guide spells differently, as keys logoKey gives them.
private val ALIASES = mapOf(
    "tve1" to "la1", "tvela1" to "la1", "tve2" to "la2", "tvela2" to "la2",
    "24h" to "24horas", "canal24h" to "24horas", "canal24horas" to "24horas",
    "clantve" to "clan", "teledeporte" to "tdp", "bemadtv" to "bemad",
    "trece" to "13", "trecetv" to "13", "13tv" to "13", "golplay" to "gol",
    "realmadridtv" to "rmtv", "realmadrid" to "rmtv", "eltoro" to "eltorotv",
    "distritotv" to "distrito", "33" to "c33", "el33" to "c33", "canalsur" to "canalsura",
    "cmmtv" to "cmm", "tvg" to "tvgal", "galicia" to "tvgal",
)

private val GENRES = mapOf(
    "NEWS" to "Noticias", "ENTERTAINMENT" to "Entretenimiento", "DOCUMENTARY" to "Documental",
    "SPORTS" to "Deportes", "KIDS" to "Infantil", "SERIES" to "Series", "FILM" to "Cine",
    "MUSIC" to "Música", "CULTURE" to "Cultura",
)

/** Key of a guide channel id ("24Horas.TV" -> "24horas"), the same rule logoKey applies to names. */
fun guideKey(id: String) = logoKey(id.removeSuffix(".TV"))

/** The guide key the channel named [name] is listed under, among [keys]; null if it is not there. */
fun guideKeyFor(name: String, keys: Set<String>): String? {
    val key = logoKey(name)
    return key.takeIf { it in keys } ?: ALIASES[key]?.takeIf { it in keys }
}

private val XMLTV_TIME = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT) }

/** XMLTV's "20261128060000 +0000" in UTC millis; null if malformed. */
fun parseXmltvTime(s: String?): Long? = s?.let { runCatching { XMLTV_TIME.get()!!.parse(it)?.time }.getOrNull() }

fun genreLabel(category: String): String = GENRES[category.uppercase(Locale.ROOT)] ?: category

private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

/** One cache line: guide key, start, end, title, description, genre. */
fun encodeGuideLine(key: String, p: Program) =
    listOf(key, p.start.toString(), p.end.toString(), clean(p.title), clean(p.description), clean(p.genre)).joinToString("\t")

fun decodeGuide(lines: Sequence<String>): Map<String, List<Program>> = lines.mapNotNull { line ->
    val f = line.split('\t')
    if (f.size < 6) return@mapNotNull null
    val start = f[1].toLongOrNull() ?: return@mapNotNull null
    val end = f[2].toLongOrNull() ?: return@mapNotNull null
    f[0] to Program(title = f[3], start = start, end = end, description = f[4], genre = f[5], rating = "")
}.groupBy({ it.first }, { it.second })

/** What the guide says is on the channel named [name] at [now], or null. */
fun guideProgram(guide: Map<String, List<Program>>, name: String, now: Long): Program? =
    guideKeyFor(name, guide.keys)?.let { k -> guide[k]?.firstOrNull { it.start <= now && now < it.end } }

/**
 * Downloads the guide and keeps, in [out], the programmes of [names] from an hour ago to 36 h
 * ahead. A few seconds of CPU on the TCL: run it off the main and io threads.
 */
fun downloadGuide(names: List<String>, out: File, now: Long): Boolean = runCatching {
    val conn = URL(GUIDE_URL).openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 30_000
    val lines = ArrayList<String>()
    try {
        GZIPInputStream(conn.inputStream.buffered()).use { input ->
            val p = Xml.newPullParser()
            p.setInput(input, "UTF-8")
            val keys = HashSet<String>()
            val keyOf = HashMap<String, String>() // a few hundred ids over tens of thousands of programmes
            var wanted: Set<String>? = null // guide keys of [names], once all channels are listed
            val startedAt = System.nanoTime()
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                // readTimeout is per read: a feed that drips bytes, or never ends, would hold this thread for good.
                check(System.nanoTime() - startedAt < GUIDE_BUDGET_NS)
                if (p.eventType != XmlPullParser.START_TAG) continue
                if (p.name == "channel") {
                    p.getAttributeValue(null, "id")?.let { keys += guideKey(it) }
                } else if (p.name == "programme") {
                    val want = wanted ?: names.mapNotNull { guideKeyFor(it, keys) }.toSet().also { wanted = it }
                    val key = p.getAttributeValue(null, "channel")?.let { keyOf.getOrPut(it) { guideKey(it) } }?.takeIf { it in want } ?: continue
                    val start = parseXmltvTime(p.getAttributeValue(null, "start")) ?: continue
                    val end = parseXmltvTime(p.getAttributeValue(null, "stop")) ?: continue
                    if (end > now - GUIDE_BEFORE_MS && start < now + GUIDE_AHEAD_MS) {
                        lines += encodeGuideLine(key, readProgramme(p, start, end))
                    }
                }
            }
        }
    } finally {
        conn.disconnect()
    }
    saveGuide(lines, out, now)
}.isSuccess

/**
 * Replaces the cached guide with [lines]. A download that came back empty (trouble at the feed)
 * keeps the guide there was, which still holds hours of programmes, and only marks it fresh as of
 * [now]: either way nothing is fetched again for [GUIDE_MAX_AGE_MS].
 */
internal fun saveGuide(lines: List<String>, out: File, now: Long) {
    if (lines.isEmpty() && out.exists()) {
        check(out.setLastModified(now))
        return
    }
    val tmp = File(out.path + ".tmp")
    tmp.writeText(lines.joinToString("\n"))
    check(tmp.renameTo(out))
}

/** Reads a <programme>'s title, description and first category, leaving [p] at its end tag. */
private fun readProgramme(p: XmlPullParser, start: Long, end: Long): Program {
    var title = ""
    var desc = ""
    var category = ""
    var depth = 1
    while (depth > 0) {
        when (p.next()) {
            XmlPullParser.START_TAG -> when (p.name) {
                "title" -> title = p.nextText()
                "desc" -> desc = p.nextText()
                "category" -> p.nextText().let { if (category.isEmpty()) category = it }
                else -> depth++
            }
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> depth = 0
        }
    }
    return Program(title = title, start = start, end = end, description = desc, genre = genreLabel(category), rating = "")
}
