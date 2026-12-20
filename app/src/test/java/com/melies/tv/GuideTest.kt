// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideTest {
    private val keys = setOf("la1", "24horas", "distrito", "tdp", "boing", "la1cat")

    @Test
    fun matchesTheTvsChannelNamesToTheGuide() {
        assertEquals("la1", guideKey("La1.TV"))
        assertEquals("24horas", guideKey("24Horas.TV"))
        assertEquals("la1", guideKeyFor("La 1 UHD", keys))
        assertEquals("24horas", guideKeyFor("24h HD", keys))
        assertEquals("distrito", guideKeyFor("DISTRITO TV HD", keys))
        assertEquals("tdp", guideKeyFor("Teledeporte HD", keys))
        assertEquals("boing", guideKeyFor("Boing", keys))
        assertNull("Atresmedia is not in the guide", guideKeyFor("MEGA", keys))
    }

    @Test
    fun readsXmltvTimesInAnyZone() {
        assertEquals(1795845600000L, parseXmltvTime("20261128060000 +0000"))
        assertEquals(1795845600000L, parseXmltvTime("20261128070000 +0100"))
        assertNull(parseXmltvTime("garbage"))
        assertNull(parseXmltvTime(null))
    }

    @Test
    fun cachesAndFindsWhatIsOnNow() {
        val news = Program("Noticias\t24H", 1_000, 2_000, "Línea\nsegunda", "Noticias", "")
        val next = Program("Audiencia abierta", 2_000, 3_000, "", "Noticias", "")
        val guide = decodeGuide(sequenceOf(encodeGuideLine("la1", news), encodeGuideLine("la1", next), "broken"))
        assertEquals("Noticias 24H", guideProgram(guide, "La 1 HD", 1_500)?.title)
        assertEquals("Línea segunda", guideProgram(guide, "La 1 HD", 1_500)?.description)
        assertEquals("Audiencia abierta", guideProgram(guide, "La 1 HD", 2_000)?.title) // one ends where the next starts
        assertNull(guideProgram(guide, "La 1 HD", 3_000))
        assertNull(guideProgram(guide, "MEGA", 1_500))
        assertEquals("Infantil", genreLabel("KIDS"))
        assertEquals("OTHER", genreLabel("OTHER"))
    }

    @Test
    fun anEmptyDownloadKeepsTheGuideItHadButStopsAskingAgain() {
        val out = java.io.File.createTempFile("guide", ".tsv").apply { deleteOnExit() }
        saveGuide(listOf("la1\t1\t2\tCine\t\t"), out, now = 5_000_000)
        assertEquals("la1\t1\t2\tCine\t\t", out.readText())

        saveGuide(emptyList(), out, now = 9_000_000) // the feed came back with nothing for these channels
        assertEquals("still the last good guide", "la1\t1\t2\tCine\t\t", out.readText())
        assertEquals("counts as fresh: no new download for GUIDE_MAX_AGE_MS", 9_000_000L, out.lastModified())

        out.delete()
        saveGuide(emptyList(), out, now = 9_000_000) // no guide yet: an empty one, so it is not fetched on every start
        assertEquals("", out.readText())
    }

    @Test
    fun anAliasCountsOnlyWhenTheGuideListsIt() {
        assertEquals("13", guideKeyFor("TRECE TV", setOf("13")))
        assertNull(guideKeyFor("TRECE TV", setOf("la1")))
        assertEquals("exact name wins over its alias", "trece", guideKeyFor("Trece", setOf("trece", "13")))
    }

    @Test
    fun cacheSkipsLinesWithBadTimesAndGroupsByChannel() {
        val p = Program("  Cine  ", 1, 2, "", "", "")
        val guide = decodeGuide(sequenceOf(encodeGuideLine("la1", p), encodeGuideLine("tdp", p), "la1\tx\t2\tT\tD\tG", "la1\t1\ty\tT\tD\tG"))
        assertEquals(setOf("la1", "tdp"), guide.keys)
        assertEquals("Cine", guide.getValue("la1").single().title)
        assertEquals("Infantil", genreLabel("kids"))
        assertNull(parseXmltvTime("20261128060000")) // no zone
    }
}
