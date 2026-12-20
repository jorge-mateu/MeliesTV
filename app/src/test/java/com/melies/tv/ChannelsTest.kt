// Copyright (C) 2026 Jorge Mateu
// SPDX-License-Identifier: GPL-3.0-only

package com.melies.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelsTest {
    private fun ch(n: String, id: Long = 0, key: Int = 0, name: String = "c$n") =
        Channel(id, "com.tcl.tvinput/.TDTVInputService/HW1", n, name, key)

    @Test
    fun sortsNumericallyAndFindsTypedNumber() {
        val sorted = sortChannels(listOf(ch("10"), ch("02"), ch(""), ch("5-1"), ch("1")))
        assertEquals(listOf("1", "02", "5-1", "10", ""), sorted.map { it.number })
        assertEquals(3, indexOfNumber(sorted, "10"))
        assertEquals(1, indexOfNumber(sorted, "2"))
        assertEquals(1, indexOfNumber(sorted, "02"))
        assertEquals(2, indexOfNumber(sorted, "5"))
        assertEquals(-1, indexOfNumber(sorted, ""))
        assertEquals(-1, indexOfNumber(sorted, "99"))
    }

    @Test
    fun listLabelsLineUpNames() {
        val width = listOf("1", "18", "112", "").maxOf { it.length }
        assertEquals("  1  La 1", listLabel(ch("1", name = "La 1"), width))
        assertEquals("112  Radio", listLabel(ch("112", name = "Radio"), width))
        assertEquals("     Sin número", listLabel(ch("", name = "Sin número"), width))
    }

    @Test
    fun detectsWhenTypedDigitsAreUnambiguous() {
        val list = sortChannels(listOf(ch("1"), ch("2"), ch("5-1"), ch("18"), ch("19")))
        assertTrue(canExtendNumber(list, "1"))   // "18" and "19" start with "1"
        assertFalse(canExtendNumber(list, "18")) // no 180+ channel: commit at once
        assertFalse(canExtendNumber(list, "2"))  // no 20+ channel: commit at once
        assertFalse(canExtendNumber(list, "5"))  // remote only sends digits, no 50+ channel
        assertFalse(canExtendNumber(list, ""))
    }

    @Test
    fun roundTripsSnapshotWithControlCharactersAndSkipsMalformedLines() {
        val original = listOf(
            ch("1", id = 101, key = 12, name = "La\t1\r\nHD"),
            ch("18", id = 144, key = 56, name = "FDF"),
        )
        val raw = encodeSnapshot(144L, original) + "corrupt\tline\nbad_id\tinp\t0\t1\tX\n"
        val (lastId, restored) = decodeSnapshot(raw)
        assertEquals(144L, lastId)
        assertEquals(2, restored.size)
        assertEquals("La 1  HD", restored[0].name)
        assertEquals(original[1], restored[1])
        assertEquals(-1L to emptyList<Channel>(), decodeSnapshot(""))
    }

    @Test
    fun snapshotKeepsRadioAndReadsOldFiveFieldLines() {
        val radio = Channel(7, "sony/tuner", "500", "Radio3 HQ RNE", radio = true)
        assertEquals(radio, decodeSnapshot(encodeSnapshot(7L, listOf(radio))).second.single())
        val old = decodeSnapshot("7\n7\tsony/tuner\t0\t500\tRadio3 HQ RNE\n").second.single()
        assertEquals("Radio3 HQ RNE", old.name)
        assertFalse(old.radio)
    }

    @Test
    fun tellsRadioAndUhdChannels() {
        assertTrue(isRadio("SERVICE_TYPE_AUDIO")) // Sony
        assertTrue(isRadio("EN_TCL_RADIO"))
        assertFalse(isRadio("SERVICE_TYPE_AUDIO_VIDEO"))
        assertFalse(isRadio("EN_TCL_DTV"))
        assertFalse(isRadio(null))
        assertTrue(isUhd("La 1 UHD"))
        assertTrue(isUhd("A3 UHD "))
        assertFalse(isUhd("La 1 HD"))
    }

    @Test
    fun logoKeysIgnoreCaseAccentsAndHd() {
        assertEquals("la1", logoKey("La 1 HD"))
        assertEquals("bemadtv", logoKey("BeMad tv HD"))
        assertEquals("apunt", logoKey("À Punt"))
        assertEquals("a3", logoKey("A3 UHD"))
        assertEquals("canalsurandalucia", logoKey("Canal Sur Andalucía"))
        assertEquals("", logoKey("HD"))
    }

    @Test
    fun numberKeysAndTiesBetweenEqualNumbers() {
        assertEquals(12, numberKey("12"))
        assertEquals(5, numberKey("5-1"))
        assertEquals(Int.MAX_VALUE, numberKey(""))
        assertEquals(Int.MAX_VALUE, numberKey("A1"))
        assertEquals(listOf("5", "5-1", "5-2"), sortChannels(listOf(ch("5-2"), ch("5-1"), ch("5"))).map { it.number })
    }

    @Test
    fun aFourthDigitAlwaysCommits() {
        val list = listOf(ch("1234"), ch("12345"))
        assertTrue(canExtendNumber(list, "123"))
        assertFalse(canExtendNumber(list, "1234"))
    }

    @Test
    fun labelsAChannelWithoutNumberByItsName() {
        assertEquals("La 1", ch("", name = "La 1").label)
        assertEquals("1  La 1", ch("1", name = "La 1").toString())
    }

    @Test
    fun snapshotSurvivesABadHeaderAndBadFields() {
        val (lastId, list) = decodeSnapshot("garbage\r\n1\tinp\tx\t5\tName\r\n2\t\t0\t6\tNoInput\n\n")
        assertEquals(-1L, lastId)
        assertEquals(listOf(Channel(1, "inp", "5", "Name", key = 0)), list)
    }
}
