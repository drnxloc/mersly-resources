package com.mersly.tts

import kotlin.test.Test
import kotlin.test.assertEquals

class SentenceSegmentationTest {
    @Test
    fun `keeps Vietnamese abbreviations intact without splitting`() {
        val sample = "Chiều nay GS. TS. Nguyễn Văn A từ TP. HCM gặp BS. Lan tại Q. 1, P. 5 v.v. để họp."
        assertEquals(listOf(sample), splitSentences(sample))

        val extra = "PGS. TS. Trần và ThS. Minh nói về TP.HCM, STT. 12 là phòng đầu tiên."
        assertEquals(listOf(extra), splitSentences(extra))
    }

    @Test
    fun `keeps lowercase-continued quoted ellipses intact`() {
        val sample = "\"Chờ đã...\" cô nói khẽ."
        assertEquals(listOf(sample), splitSentences(sample))

        val unicodeEllipsis = "\"Khoan đã…\" anh đáp lại."
        assertEquals(listOf(unicodeEllipsis), splitSentences(unicodeEllipsis))
    }

    @Test
    fun `splits when uppercase sentence follows ellipsis`() {
        val sample = "\"Chờ đã...\" Cô ấy quay đi."
        assertEquals(listOf("\"Chờ đã...\"", "Cô ấy quay đi."), splitSentences(sample))
    }

    @Test
    fun `still splits on English and Vietnamese terminators`() {
        val sample = "Hôm nay trời đẹp. Bạn đi đâu thế? Tuyệt vời!"
        assertEquals(
            listOf("Hôm nay trời đẹp.", "Bạn đi đâu thế?", "Tuyệt vời!"),
            splitSpeechSentences(sample)
        )
    }
}
