// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

/** [key] is the tuner's own id for the channel (TCL keeps it in a provider flag); 0 if unknown. */
data class Channel(
    val id: Long,
    val inputId: String,
    val number: String,
    val name: String,
    val key: Int = 0,
    val radio: Boolean = false,
) {
    val label: String = if (number.isEmpty()) name else "$number  $name"
    override fun toString() = label
}

// Compiled once: the guide download keys every one of its channels and programmes.
private val ACCENTS = Regex("\\p{Mn}+")
private val NOT_ALNUM = Regex("[^a-z0-9]")

/**
 * Name of the channel's logo in res/values/channel_logos.xml ("logo_" + this).
 * "La 1 HD" -> "la1": case, accents, spaces, punctuation and an HD/UHD ending ignored.
 */
fun logoKey(name: String): String = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
    .replace(ACCENTS, "")
    .lowercase()
    .replace(NOT_ALNUM, "")
    .removeSuffix("uhd").removeSuffix("hd")

/** Sony stores SERVICE_TYPE_AUDIO for a radio station, TCL its own "EN_TCL_RADIO". */
fun isRadio(serviceType: String?) = serviceType == "SERVICE_TYPE_AUDIO" || serviceType?.endsWith("RADIO") == true

/**
 * The channel list's row: the number padded with figure spaces (U+2007, a digit's width) to the
 * longest number, so every name starts in the same column.
 */
fun listLabel(c: Channel, numberWidth: Int): String = c.number.padStart(numberWidth, ' ') + "  " + c.name

/** "La 1 UHD": a 2160p broadcast (the tuners store no video format, only the name tells). */
fun isUhd(name: String) = name.trimEnd().endsWith("UHD", ignoreCase = true)

/** "12" -> 12, "5-1" -> 5, "" -> last. */
fun numberKey(number: String) = number.takeWhile { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE

fun sortChannels(list: List<Channel>) = list.sortedWith(compareBy({ numberKey(it.number) }, { it.number }))

/** Position of the channel the user typed on the remote, or -1. */
fun indexOfNumber(list: List<Channel>, digits: String): Int {
    if (digits.isEmpty()) return -1
    val exact = list.indexOfFirst { it.number == digits }
    if (exact >= 0) return exact
    val num = digits.toIntOrNull() ?: return -1
    return list.indexOfFirst { numberKey(it.number) == num }
}

/** True when typing more digits on the remote could still match another channel in [list]. */
fun canExtendNumber(list: List<Channel>, digits: String): Boolean =
    digits.isNotEmpty() && digits.length < 4 && list.any {
        val prefix = it.number.takeWhile(Char::isDigit)
        prefix.length > digits.length && prefix.startsWith(digits)
    }

private fun cleanTsvField(value: String): String =
    value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

/** Compact on-disk snapshot so cold starts can tune at 0 ms before querying TvProvider. */
fun encodeSnapshot(lastId: Long, list: List<Channel>): String = buildString(list.size * 48 + 16) {
    append(lastId).append('\n')
    for (c in list) {
        append(c.id).append('\t')
            .append(cleanTsvField(c.inputId)).append('\t')
            .append(c.key).append('\t')
            .append(cleanTsvField(c.number)).append('\t')
            .append(cleanTsvField(c.name)).append('\t')
            .append(if (c.radio) 1 else 0).append('\n')
    }
}

fun decodeSnapshot(text: String): Pair<Long, List<Channel>> {
    val lines = text.lineSequence().iterator()
    if (!lines.hasNext()) return -1L to emptyList()
    val lastId = lines.next().toLongOrNull() ?: -1L
    val out = ArrayList<Channel>()
    while (lines.hasNext()) {
        val line = lines.next()
        if (line.isEmpty()) continue
        val p = line.split('\t', limit = 6) // a sixth field, radio, since 0.6.1
        if (p.size < 5) continue
        val id = p[0].toLongOrNull() ?: continue
        val inputId = p[1]
        if (inputId.isEmpty()) continue
        val key = p[2].toIntOrNull() ?: 0
        out += Channel(id, inputId, p[3], p[4], key, radio = p.getOrNull(5) == "1")
    }
    return lastId to out
}
