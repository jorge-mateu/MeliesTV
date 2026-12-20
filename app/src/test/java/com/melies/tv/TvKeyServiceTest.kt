// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvKeyServiceTest {
    @Test
    fun tvButtonOpensMelies() {
        assertTrue("KEYCODE_TV", TvKeyService.opensMelies(170))
        assertEquals("TCL's own code, TCL build only", TCL, TvKeyService.opensMelies(4001))
        assertFalse("other keys", TvKeyService.opensMelies(4)) // Back
    }

    @Test
    fun bringsMeliesBackOnlyAfterTclsGuideWasShownAndClosed() {
        val s = TvKeyService
        val live = "com.tcl.tv.TVActivity"
        val guide = "com.tcl.dtv.manage.newguide.activity.EpgActivity"
        assertEquals("TCL's task comes forward first", s.GUIDE_ASKED, s.guideStep(s.GUIDE_ASKED, "com.tcl.tv", live))
        assertEquals("a TCL label", s.GUIDE_ASKED, s.guideStep(s.GUIDE_ASKED, "com.tcl.tv", "android.tclwidget.TCLDLabelGoogle"))
        assertEquals(s.GUIDE_SHOWN, s.guideStep(s.GUIDE_ASKED, "com.tcl.tv", guide))
        assertEquals("details screen", s.GUIDE_SHOWN, s.guideStep(s.GUIDE_SHOWN, "com.tcl.tv", "com.tcl.dtv.manage.newguide.activity.EpgDetailActivity"))
        assertEquals("closing shows only TCL's info bar", s.GUIDE_CLOSED, s.guideStep(s.GUIDE_SHOWN, "com.tcl.tv", "com.tcl.infoBar.LeftInfoBar"))
        assertEquals(s.GUIDE_CLOSED, s.guideStep(s.GUIDE_SHOWN, "com.tcl.tv", live))
        assertEquals("user went home instead", s.GUIDE_NONE, s.guideStep(s.GUIDE_SHOWN, "com.google.android.tvlauncher", null))
        assertEquals("Méliès still on screen", s.GUIDE_ASKED, s.guideStep(s.GUIDE_ASKED, "com.melies.tv", null))
    }

    @Test
    fun takesOnlyItsOwnServiceOffTheEnabledList() {
        val pkg = "com.melies.tv"
        assertEquals("a.b/.S", TvKeyService.withoutPackage("$pkg/.TvKeyService:a.b/.S", pkg))
        assertEquals("a.b/.S", TvKeyService.withoutPackage("a.b/.S:$pkg/$pkg.TvKeyService", pkg))
        assertEquals("", TvKeyService.withoutPackage("$pkg/.TvKeyService", pkg))
        assertEquals("", TvKeyService.withoutPackage(null, pkg))
        assertEquals("com.melies.tvx/.S", TvKeyService.withoutPackage("com.melies.tvx/.S", pkg))
    }

    @Test
    fun guideKeysAndTheStatesThatMustNotBringMeliesBack() {
        val s = TvKeyService
        assertTrue(s.isTclGuideKey(4001))
        assertTrue("KEYCODE_GUIDE", s.isTclGuideKey(172))
        assertFalse("KEYCODE_TV", s.isTclGuideKey(170))
        assertEquals("guide never opened", s.GUIDE_NONE, s.guideStep(s.GUIDE_NONE, "com.tcl.tv", "com.tcl.tv.TVActivity"))
        assertEquals("Méliès back on its own", s.GUIDE_NONE, s.guideStep(s.GUIDE_SHOWN, "com.melies.tv", null))
        assertEquals("another app while asking", s.GUIDE_NONE, s.guideStep(s.GUIDE_ASKED, "com.netflix.ninja", null))
        assertEquals("a TCL window with no class", s.GUIDE_SHOWN, s.guideStep(s.GUIDE_SHOWN, "com.tcl.tv", null))
    }
}
