// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import java.util.Locale

/** The programme on a channel now, from the TV's guide (TvContract.Programs). Times in UTC millis. */
data class Program(
    val title: String,
    val start: Long,
    val end: Long,
    val description: String,
    val genre: String,
    val rating: String,
)

/** Thousandths of [start]..[end] gone by at [now], for a ProgressBar with max 1000. */
fun progressPermille(start: Long, end: Long, now: Long): Int =
    if (end <= start) 0 else ((now - start) * 1000 / (end - start)).coerceIn(0, 1000).toInt()

/** "FHD 1920×1080", the quality tag TCL's info bar shows; "" when the tuner gives no size. */
fun resolutionLabel(width: Int, height: Int): String {
    if (width <= 0 || height <= 0) return ""
    val tag = when {
        height >= 2160 -> "UHD"
        height >= 1080 -> "FHD"
        height >= 720 -> "HD"
        else -> "SD"
    }
    return "$tag ${width}×$height"
}

fun soundLabel(channelCount: Int): String = when (channelCount) {
    0 -> ""
    1 -> "Mono"
    2 -> "Estéreo"
    6 -> "5.1"
    8 -> "7.1"
    else -> "" // TCL reports 3 for plain stereo: not a channel count worth showing
}

private val iso3ToIso2 by lazy { Locale.getISOLanguages().associateBy { Locale.forLanguageTag(it).isO3Language } }

/** Name of an ISO 639 code (DVB sends three letters: "spa") in [inLocale]; the code itself if unknown. */
fun languageName(code: String, inLocale: Locale): String {
    val lower = code.lowercase(Locale.ROOT)
    val tag = if (lower.length == 3) iso3ToIso2[lower] ?: lower else lower
    return Locale.forLanguageTag(tag).getDisplayLanguage(inLocale)
        .ifEmpty { code }
        .replaceFirstChar { it.titlecase(inLocale) }
}

/** "+7" from a TvContentRating string such as "com.android.tv/DVB/DVB_7"; "" when there is none. */
fun ratingLabel(flattened: String?): String {
    val rating = flattened?.substringBefore(',')?.split('/')?.getOrNull(2) ?: return ""
    val age = rating.takeLastWhile(Char::isDigit)
    return if (age.isEmpty()) rating else "+$age"
}
