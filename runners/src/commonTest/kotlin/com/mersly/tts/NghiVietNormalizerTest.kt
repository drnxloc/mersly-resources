package com.mersly.tts

import com.mersly.tts.piper.NghiVietNormalizer
import com.mersly.tts.piper.NghiVietProcessor
import com.mersly.tts.piper.NghiVietTransliterator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NghiVietNormalizerTest {

    private val sampleAcronymsCsv = """
        acronym,transliteration
        UBND,ủy ban nhân dân
        tp.hcm,thành phố hồ chí minh
        NASA,na-sa
        TNHH,trách nhiệm hữu hạn
        CLB,câu lạc bộ
        AI,ây ai
        MC,em-si
    """.trimIndent()

    private val sampleNonVnCsv = """
        original,transliteration
        internet,in-tơ-nét
        camera,ca-mê-ra
        check-in,chét-in
        code,cốt
        video,vi-đê-ô
    """.trimIndent()

    private val normalizer = NghiVietNormalizer(
        acronymsCsvProvider = { sampleAcronymsCsv },
        nonVietnameseCsvProvider = { sampleNonVnCsv }
    )

    @Test
    fun `normalizes dates date ranges and birthdates`() {
        val full = normalizer.normalize("Hôm nay là 25/12/2023")
        assertEquals("hôm nay là ngày hai mươi lăm tháng mười hai năm hai nghìn không trăm hai mươi ba", full)

        val birth = normalizer.normalize("Sinh ngày 15/08/1990")
        assertTrue("mười lăm" in birth && "tháng tám" in birth && "một nghìn chín trăm chín mươi" in birth)

        val range = normalizer.normalize("Sự kiện diễn ra ngày 25-26/12/2023")
        assertTrue("ngày hai mươi lăm đến hai mươi sáu tháng mười hai" in range)
    }

    @Test
    fun `normalizes times currency percentages and decimals`() {
        val time = normalizer.normalize("Cuộc họp lúc 14:30")
        assertTrue("mười bốn giờ ba mươi phút" in time)

        val vnd = normalizer.normalize("Giá là 1.500.000 đồng")
        assertEquals("giá là một triệu năm trăm nghìn đồng", vnd)

        val usd = normalizer.normalize("Chi phí $100")
        assertEquals("chi phí một trăm đô la", usd)

        val pct = normalizer.normalize("Tăng 25% và dao động 3-5%")
        assertTrue("hai mươi lăm phần trăm" in pct)
        assertTrue("ba đến năm phần trăm" in pct)

        val dec = normalizer.normalize("Điểm trung bình 7,25")
        assertEquals("điểm trung bình bảy phẩy hai mươi lăm", dec)
    }

    @Test
    fun `normalizes addresses year ranges ordinals units and roman numerals`() {
        val addr = normalizer.normalize("Địa chỉ số 13/2/80 đường lớn")
        assertTrue("số mười ba trên hai trên tám mươi" in addr)

        val years = normalizer.normalize("Giai đoạn 1873-1907")
        assertTrue("một nghìn tám trăm bảy mươi ba đến một nghìn chín trăm lẻ bảy" in years)

        val ord = normalizer.normalize("Chương 1 phần 4 lần 1")
        assertEquals("chương nhất phần tư lần nhất", ord)

        val units = normalizer.normalize("Tốc độ 120km/h nhiệt độ 35°C diện tích 500m2")
        assertTrue("một trăm hai mươi ki-lô-mét trên giờ" in units)
        assertTrue("ba mươi lăm độ xê" in units)
        assertTrue("năm trăm mét vuông" in units)

        val roman = normalizer.normalize("Thế kỷ XXI và phần IV")
        assertTrue("hai mươi mốt" in roman)
        assertTrue("bốn" in roman)
    }

    @Test
    fun `expands acronyms and alphanumeric codes without mangling Vietnamese words`() {
        val acronym = normalizer.normalize("UBND TP.HCM và công nghệ AI")
        assertEquals("ủy ban nhân dân thành phố hồ chí minh và công nghệ ây ai", acronym)

        // Lowercase Vietnamese "ai" ("who") MUST stay "ai", never "ây ai"
        val vietAi = normalizer.normalize("Ai biết chuyện này?")
        assertEquals("ai biết chuyện này?", vietAi)

        // ALL-CAPS Vietnamese novel headings MUST NOT be spelled out letter-by-letter
        val capsTitle = normalizer.normalize("KHÔNG THỂ NÀO TRONG THÀNH")
        assertEquals("không thể nào trong thành", capsTitle)

        // Alphanumeric codes like SE3 are spelled out
        val code = normalizer.normalize("Tàu SE3 đã đến")
        assertEquals("tàu ét ê ba đã đến", code)
    }

    @Test
    fun `replaces csv loanwords including hyphenated entries and transliterates unmapped English`() {
        val csvWords = normalizer.normalize("Dùng internet để check-in và quay video")
        assertEquals("dùng in-tơ-nét để chét-in và quay vi-đê-ô", csvWords)

        // Unmapped non-Vietnamese word falls back to rule-based transliterator
        val transliterated = normalizer.normalize("Truy cập framework")
        assertFalse("framework" in transliterated)
        assertTrue(transliterated.startsWith("truy cập "))
    }

    @Test
    fun `cleans emojis urls emails and special characters`() {
        val cleaned = normalizer.normalize("Xem https://example.com & liên hệ a@b.com 😊")
        assertFalse("https" in cleaned)
        assertFalse("a@b.com" in cleaned)
        assertTrue("và" in cleaned)
    }

    @Test
    fun `vietnamese detector and processor helpers work accurately`() {
        assertTrue(NghiVietTransliterator.isVietnameseWord("người"))
        assertTrue(NghiVietTransliterator.isVietnameseWord("nam"))
        assertTrue(NghiVietTransliterator.isVietnameseWord("ai"))
        assertFalse(NghiVietTransliterator.isVietnameseWord("framework"))
        assertFalse(NghiVietTransliterator.isVietnameseWord("world"))

        assertEquals("không", NghiVietProcessor.numberToWords("0"))
        assertEquals("hai mươi mốt", NghiVietProcessor.numberToWords("21"))
        assertEquals("một trăm lẻ năm", NghiVietProcessor.numberToWords("105"))
        assertEquals("một tỷ", NghiVietProcessor.numberToWords("1000000000"))
    }
}
