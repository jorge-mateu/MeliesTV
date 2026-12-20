// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgramsTest {
    @Test
    fun progressStaysWithinTheProgramme() {
        assertEquals(500, progressPermille(start = 1_000, end = 3_000, now = 2_000))
        assertEquals(0, progressPermille(start = 1_000, end = 3_000, now = 0)) // not started yet
        assertEquals(1000, progressPermille(start = 1_000, end = 3_000, now = 9_000)) // guide is late
        assertEquals(0, progressPermille(start = 3_000, end = 3_000, now = 3_000)) // no duration
    }

    @Test
    fun labelsTheStreamLikeTclsInfoBar() {
        assertEquals("FHD 1920×1080", resolutionLabel(1920, 1080))
        assertEquals("SD 720×576", resolutionLabel(720, 576))
        assertEquals("", resolutionLabel(0, 0))
        assertEquals("Estéreo", soundLabel(2))
        assertEquals("", soundLabel(0))
        assertEquals("", soundLabel(3)) // what TCL's tuner reports for stereo
    }

    @Test
    fun namesDvbLanguageCodes() {
        val es = Locale.forLanguageTag("es")
        assertEquals("Español", languageName("spa", es))
        assertEquals("Inglés", languageName("eng", es))
        assertEquals("Español", languageName("es", es))
        assertEquals("qaa", languageName("qaa", es).lowercase()) // DVB's "original version": no name
    }

    @Test
    fun readsTheAgeFromContentRatings() {
        assertEquals("+7", ratingLabel("com.android.tv/DVB/DVB_7"))
        assertEquals("+12", ratingLabel("com.android.tv/DVB/DVB_12,com.android.tv/DVB/DVB_7"))
        assertEquals("ES_TV_ALL", ratingLabel("com.android.tv/ES_TV/ES_TV_ALL"))
        assertEquals("", ratingLabel(null))
        assertEquals("", ratingLabel("garbage"))
        assertEquals("", ratingLabel("com.android.tv/DVB"))
    }

    @Test
    fun labelsEveryResolutionAndSoundTier() {
        assertEquals("UHD 3840×2160", resolutionLabel(3840, 2160))
        assertEquals("HD 1280×720", resolutionLabel(1280, 720))
        assertEquals("", resolutionLabel(1920, 0))
        assertEquals("", resolutionLabel(-1, 1080))
        assertEquals("Mono", soundLabel(1))
        assertEquals("5.1", soundLabel(6))
        assertEquals("7.1", soundLabel(8))
        assertEquals(0, progressPermille(start = 3_000, end = 1_000, now = 2_000)) // guide times swapped
        assertEquals("Español", languageName("SPA", Locale.forLanguageTag("es")))
    }
}
