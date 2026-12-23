/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WithReasonTest {
    @Test
    fun `the first sentence of the reason follows, with a full stop`() {
        assertThat(withReason("News could not be recorded.", "Nothing was recorded")).isEqualTo("News could not be recorded. Nothing was recorded.")
        assertThat(withReason("News could not be recorded.", "No USB folder chosen. Open Recording settings and pick a folder on your drive."))
            .isEqualTo("News could not be recorded. No USB folder chosen.")
        assertThat(withReason("News could not be recorded.", null)).isEqualTo("News could not be recorded.")
        assertThat(withReason("News could not be recorded.", " ")).isEqualTo("News could not be recorded.")
    }

    @Test
    fun `other languages have other full stops, or none`() {
        assertThat(withReason("Newsを録画できませんでした。", "何も録画されませんでした")).isEqualTo("Newsを録画できませんでした。何も録画されませんでした。")
        assertThat(withReason("无法录制 News。", "尚未选择 USB 文件夹。请打开“录制”设置，在你的存储设备上选择一个文件夹。"))
            .isEqualTo("无法录制 News。尚未选择 USB 文件夹。")
        assertThat(withReason("News रिकॉर्ड नहीं हो सका।", "कुछ भी रिकॉर्ड नहीं हुआ")).isEqualTo("News रिकॉर्ड नहीं हो सका। कुछ भी रिकॉर्ड नहीं हुआ।")
        assertThat(withReason("บันทึก News ไม่ได้", "ไม่มีการบันทึก")).isEqualTo("บันทึก News ไม่ได้ ไม่มีการบันทึก")
    }

    @Test
    fun `dots within a sentence don't end it`() {
        assertThat(withReason("News 5.1 could not be recorded.", "The server at 10.0.2.2 refused it. Try later."))
            .isEqualTo("News 5.1 could not be recorded. The server at 10.0.2.2 refused it.")
    }
}
