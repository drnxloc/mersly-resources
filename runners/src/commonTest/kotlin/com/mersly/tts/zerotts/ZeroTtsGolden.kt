package com.mersly.tts.zerotts

/**
 * Expected values of the reference Python (zeroweight-ai/ZeroTTS commit 319c3e07, `vi_normalizer.py` and
 * `chunking.py`) on inputs chosen to reach every pattern of the normaliser, run with `python3 -I` and the table
 * [ZeroTtsGolden.abbreviations].
 */
internal object ZeroTtsGolden {
    /** The abbreviation table the normaliser cases were run with (a subset of `abbreviations.txt`). */
    const val abbreviations = """
ATM:máy rút tiền tự động
BCS:ban cán sự,bao cao su
HCM:Hồ Chí Minh
NHNN:Ngân hàng Nhà nước
P:phố,phường
Q:quận
THPT:trung học phổ thông
TP:thành phố
TPHCM:Thành phố Hồ Chí Minh
TP.HCM:Thành phố Hồ Chí Minh
UBND:Ủy ban Nhân dân
USD:đô la mỹ
VN:Việt Nam
"""

    /** (input, expected) pairs for normalizer. */
    val normalizer = listOf(
        "Ngày 23/8/2024 lúc 15h30, giá là 1.250.000 đồng, tăng 12,5 điểm." to
            "Ngày hai mươi ba tháng tám năm hai nghìn không trăm hai mươi tư lúc mư" +
            "ời lăm giờ ba mươi phút, giá là một triệu hai trăm năm mươi nghìn đồng" +
            ", tăng mười hai phẩy năm điểm.",
        "Phiên bản v1.2.3 phát hành tháng 8/2024, còn 3/4 số máy chạy 1.2.3." to
            "Phiên bản v một chấm hai chấm ba phát hành tháng tám năm hai nghìn khô" +
            "ng trăm hai mươi tư, còn ba trên bốn số máy chạy một chấm hai chấm ba.",
        "UBND TP.HCM và ATM của NHNN, gửi mail tới abc@gmail.com nhé." to
            "Ủy ban Nhân dân Thành phố Hồ Chí Minh và máy rút tiền tự động của Ngân" +
            " hàng Nhà nước, gửi mail tới abc@gmail.com nhé.",
        "Tính 2+3, rồi 10 - 4, rồi 2^10 và 6 * 7 = 42." to
            "Tính hai cộng ba, rồi mười trừ bốn, rồi hai mũ mười và sáu nhân bảy = " +
            "bốn mươi hai.",
        "Họp lúc 9g45 hoặc 15:30:20, nghỉ lúc 17:00 và 8h." to
            "Họp lúc chín giờ bốn mươi lăm phút hoặc mười lăm giờ ba mươi phút hai " +
            "mươi giây, nghỉ lúc mười bảy giờ và tám giờ.",
        "Ngày 3/4 và NGÀY 5/6 đều là ngày, còn 3/4 là phân số." to
            "Ngày ba tháng tư và NGÀY năm tháng sáu đều là ngày, còn ba trên bốn là" +
            " phân số.",
        "Từ 12/10 đến 14/10, sáng 1/2." to
            "Từ mười hai tháng mười đến mười bốn tháng mười, sáng một tháng hai.",
        "Nhiệt độ 38°C, 100 °F, 25% và 12,5 % dân số." to
            "Nhiệt độ ba mươi tám độ xê, một trăm độ ép, hai mươi lăm phần trăm và " +
            "mười hai phẩy năm phần trăm dân số.",
        "Số 007, 0, 10, 15, 21, 24, 104, 1001, 2.000.000, 3.14, 1.000.000.000.0" +
        "00." to
            "Số bảy, không, mười, mười lăm, hai mươi mốt, hai mươi tư, một trăm lin" +
            "h tư, một nghìn không trăm linh một, hai triệu, ba chấm một bốn, một n" +
            "ghìn tỷ.",
        "Mã AB-1234, VN215, SE1 và USD/VND cùng THPT." to
            "Mã AB 1 2 3 4, VN 2 1 5, SE 1 và USD/VND cùng trung học phổ thông.",
        "Quý III năm nay, thứ IV, và ký hiệu III đứng một mình." to
            "Quý ba năm nay, thứ bốn, và ký hiệu III đứng một mình.",
        "Chúng tôi dùng ChatGPT, OpenAI, iPhone và MacBook, TTSModel." to
            "Chúng tôi dùng Chat GPT, Open AI, iPhone và MacBook, TTS Model.",
        "Xem https://example.com/a?b=1 hoặc www.test.vn và email a.b@c.vn nhé." to
            "Xem https://example.com/a?b=1 hoặc www.test.vn và email a.b@c.vn nhé.",
        "Số điện thoại 0987654321 và 1m65, 3G4, 5G." to
            "Số điện thoại 0987654321 và 1m65, 3G4, năm G.",
        "Làm ở FPT. Sau đó TP. HCM, Q. 1, P. 2 và BCS." to
            "Làm ở FPT. Sau đó thành phố Hồ Chí Minh, Q. một, P. hai và ban cán sự.",
        "Giá -7 và +3 và 1.250.000đ cùng 5kg." to
            "Giá trừ bảy và cộng ba và một triệu hai trăm năm mươi nghìn đ cùng năm" +
            " kg.",
        "Rất lớn: 1234567890123456789012345678901234567890 đồng." to
            "Rất lớn: 1234567890123456789012345678901234567890 đồng.",
        "Tháng 8/2024 và 8/2024 cùng 12-2023." to
            "Tháng tám năm hai nghìn không trăm hai mươi tư và tháng tám năm hai ng" +
            "hìn không trăm hai mươi tư cùng tháng mười hai năm hai nghìn không tră" +
            "m hai mươi ba.",
        "Email x@y.com, ký tự @ riêng và a còng." to
            "Email x@y.com, ký tự a còng riêng và a còng.",
        "   " to
            "   ",
        "" to
            "",
        "Tiếng Việt có dấu: Chiếc xe, Điều kiện, Ơn trời." to
            "Tiếng Việt có dấu: Chiếc xe, Điều kiện, Ơn trời.",
        "23.8.2024 và 23-8-2024 và 1/2/2024." to
            "hai mươi ba tháng tám năm hai nghìn không trăm hai mươi tư và hai mươi" +
            " ba tháng tám năm hai nghìn không trăm hai mươi tư và một tháng hai nă" +
            "m hai nghìn không trăm hai mươi tư.",
        "Phân số 1 / 2 và 5 - 3 và 5 / 3." to
            "Phân số một trên hai và năm trừ ba và năm trên ba.",
        "TP.HCM đông. (Ủy ban Nhân dân (UBND) họp)." to
            "Thành phố Hồ Chí Minh đông. (Ủy ban Nhân dân (UBND) họp)."
    )

    /** (input, expected) pairs for punctuation. */
    val punctuation = listOf(
        "Xin chào. Hôm nay trời đẹp! Bạn khỏe không? Tôi rất khỏe… Cảm ơn bạn." to
            "Xin chào. Hôm nay trời đẹp! Bạn khỏe không? Tôi rất khỏe… Cảm ơn bạn.",
        "Một dòng\nHai dòng.\nBa dòng;\nBốn dòng,\n\n\nNăm dòng" to
            "Một dòng. Hai dòng. Ba dòng, Bốn dòng, Năm dòng",
        "\nLeading newline và trailing newline\n" to
            "Leading newline và trailing newline.",
        "Câu rất dài từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
        "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
        " từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ " +
        "từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
        "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
        " từ từ từ từ từ từ từ kết thúc. Câu hai ngắn." to
            "Câu rất dài từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
            "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
            " từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ " +
            "từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
            "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
            " từ từ từ từ từ từ từ kết thúc. Câu hai ngắn.",
        "Phần một, phần hai phần hai phần hai phần hai phần hai phần hai phần h" +
        "ai phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần" +
        " hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai ph" +
        "ần hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai " +
        "phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần ha" +
        "i phần hai phần hai , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba ." to
            "Phần một, phần hai phần hai phần hai phần hai phần hai phần hai phần h" +
            "ai phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần" +
            " hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai ph" +
            "ần hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai " +
            "phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần ha" +
            "i phần hai phần hai , phần ba , phần ba , phần ba , phần ba , phần ba " +
            ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
            ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
            ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
            ", phần ba , phần ba , phần ba , phần ba .",
        "Siêudàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
        "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
        "àidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidà" +
        "idàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
        "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
        "àidàidàidàidài" to
            "Siêudàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
            "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
            "àidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidà" +
            "idàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
            "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
            "àidàidàidàidài",
        "A. B. C. D. E." to
            "A. B. C. D. E.",
        "Đoạn một.\n\nĐoạn hai?\n\nĐoạn ba!" to
            "Đoạn một. Đoạn hai? Đoạn ba!",
        "3.5 điểm. Mr. Smith đến lúc 5.30 chiều." to
            "3.5 điểm. Mr. Smith đến lúc 5.30 chiều."
    )

    /** (input, expected) pairs for chunks. */
    val chunks = listOf(
        "Xin chào. Hôm nay trời đẹp! Bạn khỏe không? Tôi rất khỏe… Cảm ơn bạn." to
            listOf(
                "Xin chào. Hôm nay trời đẹp! Bạn khỏe không? Tôi rất khỏe… Cảm ơn bạn."
            ),
        "Một dòng\nHai dòng.\nBa dòng;\nBốn dòng,\n\n\nNăm dòng" to
            listOf(
                "Một dòng. Hai dòng. Ba dòng, Bốn dòng, Năm dòng"
            ),
        "\nLeading newline và trailing newline\n" to
            listOf(
                "Leading newline và trailing newline."
            ),
        "Câu rất dài từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
        "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
        " từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ " +
        "từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
        "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
        " từ từ từ từ từ từ từ kết thúc. Câu hai ngắn." to
            listOf(
                "Câu rất dài từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
                "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
                " từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ " +
                "từ từ từ từ từ",
                "từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ t" +
                "ừ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ từ" +
                " từ từ kết thúc. Câu hai ngắn."
            ),
        "Phần một, phần hai phần hai phần hai phần hai phần hai phần hai phần h" +
        "ai phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần" +
        " hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai ph" +
        "ần hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai " +
        "phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần ha" +
        "i phần hai phần hai , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba " +
        ", phần ba , phần ba , phần ba , phần ba ." to
            listOf(
                "Phần một,",
                "phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần ha" +
                "i phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần " +
                "hai phần hai phần hai phần hai phần hai phần hai phần hai phần hai phầ" +
                "n hai phần hai",
                "phần hai phần hai phần hai phần hai phần hai phần hai phần hai phần ha" +
                "i phần hai phần hai phần hai phần hai phần hai phần hai phần hai , phầ" +
                "n ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phầ" +
                "n ba ,",
                "phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , " +
                "phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , " +
                "phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , phần ba , " +
                "phần ba ."
            ),
        "Siêudàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
        "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
        "àidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidà" +
        "idàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
        "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
        "àidàidàidàidài" to
            listOf(
                "Siêudàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
                "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàid" +
                "àidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidà" +
                "idàidàidàidàidà",
                "idàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài" +
                "dàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidàidài"
            ),
        "A. B. C. D. E." to
            listOf(
                "A. B. C. D. E."
            ),
        "Đoạn một.\n\nĐoạn hai?\n\nĐoạn ba!" to
            listOf(
                "Đoạn một. Đoạn hai? Đoạn ba!"
            ),
        "3.5 điểm. Mr. Smith đến lúc 5.30 chiều." to
            listOf(
                "3.5 điểm. Mr. Smith đến lúc 5.30 chiều."
            )
    )

    /** (input, expected) pairs for cleaned. */
    val cleaned = listOf(
        "Xin chào, các bạn" to
            "Xin chào, các bạn.",
        "Câu hỏi?" to
            "Câu hỏi?",
        "Chào!!!" to
            "Chào!",
        "Đã xong; rồi (xong) [nhé] {ok} — hết" to
            "Đã xong, rồi, xong, nhé, ok, hết.",
        "Hello\"world\" say 'hi' 50% a/b c-d e:f @x" to
            "Hello\"world\" say 'hi' 50% a/b c-d e:f @x.",
        "..." to
            "",
        ",,, ," to
            "",
        "Hết rồi..." to
            "Hết rồi.",
        "Nói \"được\" rồi." to
            "Nói \"được\" rồi.",
        "Ba, , bốn,   năm ," to
            "Ba, bốn, năm.",
        "" to
            ""
    )

}
