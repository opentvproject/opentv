/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingNamesTest {
    @Test
    fun `letters of every script stay, and what a drive refuses goes`() {
        for (name in listOf("Ирония судьбы, или С лёгким паром!", "となりのトトロ", "नमस्ते", "Dune (2021)", "Zoë & Élodie's", "S.W.A.T. 1x02")) {
            assertThat(RecordingStorage.safeName(name)).isEqualTo(name)
        }
        assertThat(RecordingStorage.safeName("a/b\\c:d*e?f\"g<h>i|j\nk#l%m")).isEqualTo("a_b_c_d_e_f_g_h_i_j_k_l_m")
        assertThat(RecordingStorage.safeName("Film \uD83C\uDFAC")).isEqualTo("Film _")
        assertThat(RecordingStorage.safeName("  ")).isEmpty()
    }

    /** A name may have 255 bytes, and the date and " (2)" come after this one. */
    @Test
    fun `long names are cut where a drive can still take them`() {
        assertThat(RecordingStorage.safeName("a".repeat(300))).hasLength(80)
        for (letter in listOf("Ж", "字", "\uD842\uDFB7")) {
            val name = RecordingStorage.safeName(letter.repeat(300))
            assertThat(name.toByteArray().size).isAtMost(180)
            assertThat(name).isEqualTo(letter.repeat(name.length / letter.length))
            assertThat(name.length).isAtLeast(60)
        }
    }
}
