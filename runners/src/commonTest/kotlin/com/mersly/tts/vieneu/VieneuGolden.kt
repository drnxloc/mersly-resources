package com.mersly.tts.vieneu

/**
 * Expected values of the reference Python (`vieneu` 3.8.3, `vieneu_utils/core_utils.py` and `phonemize_text.py`),
 * run with `python3 -I` against the same fake G2P engine as [FakeG2p]: normalize lower-cases, phonemize is the
 * identity (with the fake punc_norm when asked), punc_norm follows the D17 rule. Only the pure Python functions ran.
 */
internal object VieneuGolden {
    class Chunks(val text: String, val maxChars: Int, val chunks: List<String>, val gaps: List<String>)
    class Pack(val sentences: List<String>, val maxChars: Int, val chunks: List<String>)
    class Ids(val text: String, val ids: List<List<Long>>, val gaps: List<String?>)

    val sentences = listOf<Pair<String, List<String>>>(
        "" to listOf(),
        "Xin chào các bạn. Hôm nay trời đẹp! Bạn có khỏe không? Tôi khỏe." to listOf("Xin chào các bạn.", "Hôm nay trời đẹp!", "Bạn có khỏe không?", "Tôi khỏe."),
        "Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh?" to listOf("Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh?"),
        "Cô ấy hỏi (thế à? thật sao!) rồi đi. Anh ta cười." to listOf("Cô ấy hỏi (thế à? thật sao!) rồi đi.", "Anh ta cười."),
        "Giá là 3.5 triệu, lúc 8.30 sáng. Hết." to listOf("Giá là 3.5 triệu, lúc 8.30 sáng.", "Hết."),
        "Câu thiếu nháy \"mở không đóng. Câu sau nữa. Và thêm một câu." to listOf("Câu thiếu nháy \"mở không đóng.", "Câu sau nữa.", "Và thêm một câu."),
        "Đợi đã... Thật sao?! Được rồi." to listOf("Đợi đã...", "Thật sao?!", "Được rồi."),
        "Dòng một.   Dòng hai?\"  Dòng ba" to listOf("Dòng một.", "Dòng hai?\"", "Dòng ba"),
        "Anh nói “Đi đâu? Về nhà.” rồi quay đi. Ok." to listOf("Anh nói “Đi đâu? Về nhà.” rồi quay đi.", "Ok."),
        "Chữ [cười] giữa câu. Rồi tiếp [thở dài]! Hết." to listOf("Chữ [cười] giữa câu.", "Rồi tiếp [thở dài]!", "Hết."),
        "don't stop. l’ordre est là. Done." to listOf("don't stop.", "l’ordre est là.", "Done."),
        "Không có dấu kết câu ở cuối" to listOf("Không có dấu kết câu ở cuối"),
        "…Mở đầu bằng dấu ba chấm. Rồi hết…" to listOf("…Mở đầu bằng dấu ba chấm.", "Rồi hết…"),
    )

    val packs = listOf(
        Pack(listOf("Một câu ngắn.", "Câu thứ hai cũng ngắn.", "Câu ba."), 140, listOf("Một câu ngắn. Câu thứ hai cũng ngắn. Câu ba.")),
        Pack(listOf("Một câu ngắn.", "Câu thứ hai cũng ngắn.", "Câu ba."), 60, listOf("Một câu ngắn. Câu thứ hai cũng ngắn. Câu ba.")),
        Pack(listOf("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx.", "Câu sau.", "Thêm một câu nữa cho đủ dài để vượt trần ký tự của chunk thứ hai nhé."), 140, listOf("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx. Câu sau.", "Thêm một câu nữa cho đủ dài để vượt trần ký tự của chunk thứ hai nhé.")),
        Pack(listOf("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx.", "Câu sau.", "Thêm một câu nữa cho đủ dài để vượt trần ký tự của chunk thứ hai nhé."), 60, listOf("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx.", "Câu sau.", "Thêm một câu nữa cho đủ dài", "để vượt trần ký tự của chunk thứ hai nhé.")),
        Pack(listOf("Câu rất dài mệnh đề số 1 với vài từ nữa, mệnh đề số 2 với vài từ nữa, mệnh đề số 3 với vài từ nữa, mệnh đề số 4 với vài từ nữa, mệnh đề số 5 với vài từ nữa, mệnh đề số 6 với vài từ nữa, mệnh đề số 7 với vài từ nữa, mệnh đề số 8 với vài từ nữa."), 140, listOf("Câu rất dài mệnh đề số 1 với vài từ nữa, mệnh đề số 2 với vài từ nữa, mệnh đề số 3 với vài từ nữa, mệnh đề số 4 với vài từ nữa,", "mệnh đề số 5 với vài từ nữa, mệnh đề số 6 với vài từ nữa, mệnh đề số 7 với vài từ nữa, mệnh đề số 8 với vài từ nữa.")),
        Pack(listOf("Câu rất dài mệnh đề số 1 với vài từ nữa, mệnh đề số 2 với vài từ nữa, mệnh đề số 3 với vài từ nữa, mệnh đề số 4 với vài từ nữa, mệnh đề số 5 với vài từ nữa, mệnh đề số 6 với vài từ nữa, mệnh đề số 7 với vài từ nữa, mệnh đề số 8 với vài từ nữa."), 60, listOf("Câu rất dài mệnh đề số 1 với vài từ nữa,", "mệnh đề số 2 với vài từ nữa, mệnh đề số 3 với vài từ nữa,", "mệnh đề số 4 với vài từ nữa, mệnh đề số 5 với vài từ nữa,", "mệnh đề số 6 với vài từ nữa, mệnh đề số 7 với vài từ nữa,", "mệnh đề số 8 với vài từ nữa.")),
        Pack(listOf("Anh ấy đã làm việc rất chăm chỉ suốt nhiều năm trời và nhưng rồi vì một lý do nào đó mà sau khi mọi việc kết thúc thì hai nghìn không trăm ba mươi mốt người đã rời đi khỏi nơi đó cho đến khi trời sáng hẳn lên."), 140, listOf("Anh ấy đã làm việc rất chăm chỉ suốt nhiều năm trời và nhưng rồi vì một lý do nào đó mà", "sau khi mọi việc kết thúc thì hai nghìn không trăm ba mươi mốt người đã rời đi khỏi nơi đó cho đến khi trời sáng hẳn lên.")),
        Pack(listOf("Anh ấy đã làm việc rất chăm chỉ suốt nhiều năm trời và nhưng rồi vì một lý do nào đó mà sau khi mọi việc kết thúc thì hai nghìn không trăm ba mươi mốt người đã rời đi khỏi nơi đó cho đến khi trời sáng hẳn lên."), 60, listOf("Anh ấy đã làm việc rất chăm chỉ suốt nhiều năm trời", "và nhưng rồi vì một lý do nào đó mà", "sau khi mọi việc kết thúc thì", "hai nghìn không trăm ba mươi mốt người đã rời đi khỏi nơi đó", "cho đến khi trời sáng hẳn lên.")),
        Pack(listOf("Từ dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài hết."), 140, listOf("Từ dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài", "dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài hết.")),
        Pack(listOf("Từ dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài dài hết."), 60, listOf("Từ dài dài dài dài dài dài dài dài dài dài dài dài dài", "dài dài dài dài dài dài dài dài dài dài dài dài dài dài", "dài dài dài dài dài dài dài dài dài dài dài dài dài hết.")),
        Pack(listOf("Tiêu đề", "Nội dung đầu tiên của đoạn văn nằm ở đây, khá dài nhưng vẫn vừa một chunk thôi."), 140, listOf("Tiêu đề Nội dung đầu tiên của đoạn văn nằm ở đây, khá dài nhưng vẫn vừa một chunk thôi.")),
        Pack(listOf("Tiêu đề", "Nội dung đầu tiên của đoạn văn nằm ở đây, khá dài nhưng vẫn vừa một chunk thôi."), 60, listOf("Tiêu đề", "Nội dung đầu tiên của đoạn văn nằm ở đây,", "khá dài nhưng vẫn vừa một chunk thôi.")),
        Pack(listOf("<en>u s d</en> là đồng tiền rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất <en>dollar rate</en> mạnh."), 140, listOf("<en>u s d</en> là đồng tiền rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất", "rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất <en>dollar rate</en> mạnh.")),
        Pack(listOf("<en>u s d</en> là đồng tiền rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất rất <en>dollar rate</en> mạnh."), 60, listOf("<en>u s d</en> là đồng tiền rất rất rất rất rất rất rất", "rất rất rất rất rất rất rất rất rất rất rất rất rất", "rất rất rất rất rất rất rất rất rất rất rất rất rất", "rất rất rất rất rất rất rất <en>dollar rate</en> mạnh.")),
        Pack(listOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"), 140, listOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
        Pack(listOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"), 60, listOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
        Pack(listOf("", "   ", "Câu duy nhất."), 140, listOf("Câu duy nhất.")),
        Pack(listOf("", "   ", "Câu duy nhất."), 60, listOf("Câu duy nhất.")),
    )

    val chunks = listOf(
        Chunks("", 140, listOf(), listOf()),
        Chunks("", 60, listOf(), listOf()),
        Chunks("Xin chào các bạn. Hôm nay trời đẹp! Bạn có khỏe không?", 140, listOf("xin chào các bạn. hôm nay trời đẹp! bạn có khỏe không?"), listOf()),
        Chunks("Xin chào các bạn. Hôm nay trời đẹp! Bạn có khỏe không?", 60, listOf("xin chào các bạn. hôm nay trời đẹp! bạn có khỏe không?"), listOf()),
        Chunks("Chương một\nNội dung chương bắt đầu từ đây. Có nhiều câu ngắn. Và một câu dài hơn một chút để thử.\n\nĐoạn hai bắt đầu.", 140, listOf("chương một. nội dung chương bắt đầu từ đây. có nhiều câu ngắn. và một câu dài hơn một chút để thử. đoạn hai bắt đầu."), listOf()),
        Chunks("Chương một\nNội dung chương bắt đầu từ đây. Có nhiều câu ngắn. Và một câu dài hơn một chút để thử.\n\nĐoạn hai bắt đầu.", 60, listOf("chương một. nội dung chương bắt đầu từ đây. có nhiều câu ngắn.", "và một câu dài hơn một chút để thử. đoạn hai bắt đầu."), listOf("sentence")),
        Chunks("Ừ.\nTôi đi đây.\nHẹn gặp lại các bạn vào ngày mai nhé!", 140, listOf("ừ. tôi đi đây. hẹn gặp lại các bạn vào ngày mai nhé!"), listOf()),
        Chunks("Ừ.\nTôi đi đây.\nHẹn gặp lại các bạn vào ngày mai nhé!", 60, listOf("ừ. tôi đi đây. hẹn gặp lại các bạn vào ngày mai nhé!"), listOf()),
        Chunks("Anh cười [cười] rồi nói tiếp. Cô thở dài [thở dài]. Hệ thống báo [Hệ thống] đã sẵn sàng!", 140, listOf("anh cười  <|emotion_1|>  rồi nói tiếp. cô thở dài  <|emotion_2|> . hệ thống báo  [Hệ thống]  đã sẵn sàng!"), listOf()),
        Chunks("Anh cười [cười] rồi nói tiếp. Cô thở dài [thở dài]. Hệ thống báo [Hệ thống] đã sẵn sàng!", 60, listOf("anh cười  <|emotion_1|>  rồi nói tiếp.", "cô thở dài  <|emotion_2|> . hệ thống báo  [Hệ thống]  đã sẵn sàng!"), listOf("sentence")),
        Chunks("[hắng giọng] Thưa quý vị, <|emotion_2|> xin chào.", 140, listOf("<|emotion_3|>  thưa quý vị,  <|emotion_2|>  xin chào."), listOf()),
        Chunks("[hắng giọng] Thưa quý vị, <|emotion_2|> xin chào.", 60, listOf("<|emotion_3|>  thưa quý vị,  <|emotion_2|>  xin chào."), listOf()),
        Chunks("Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh? Em không biết.", 140, listOf("có phải anh nói: \"rồi sao nữa? mình phải làm đến bao giờ?\", đúng không anh? em không biết."), listOf()),
        Chunks("Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh? Em không biết.", 60, listOf("có phải anh nói: \"rồi sao nữa? mình phải làm đến bao giờ?\",", "đúng không anh? em không biết."), listOf("minor")),
        Chunks("Giá 3.5 triệu. Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, kết thúc ở đây.", 140, listOf("giá 3.5 triệu. đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài, kết thúc ở đây."), listOf("minor", "minor")),
        Chunks("Giá 3.5 triệu. Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, kết thúc ở đây.", 60, listOf("giá 3.5 triệu. đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài,", "đây là một câu khá dài, đây là một câu khá dài, kết thúc ở đây."), listOf("minor", "minor", "minor", "minor", "minor")),
        Chunks("Ngắn\n\nHai\n\nBa chữ nữa ở đây cho đủ", 140, listOf("ngắn. hai. ba chữ nữa ở đây cho đủ."), listOf()),
        Chunks("Ngắn\n\nHai\n\nBa chữ nữa ở đây cho đủ", 60, listOf("ngắn. hai. ba chữ nữa ở đây cho đủ."), listOf()),
        Chunks("Câu một rất dài để nó đứng riêng thành một chunk đầy đủ và không bị gộp.\nA.\nCâu hai cũng rất dài để nó đứng riêng thành chunk khác.", 140, listOf("câu một rất dài để nó đứng riêng thành một chunk đầy đủ và không bị gộp.", "a. câu hai cũng rất dài để nó đứng riêng thành chunk khác."), listOf("para")),
        Chunks("Câu một rất dài để nó đứng riêng thành một chunk đầy đủ và không bị gộp.\nA.\nCâu hai cũng rất dài để nó đứng riêng thành chunk khác.", 60, listOf("câu một rất dài để nó đứng riêng thành một chunk đầy đủ. và không bị gộp. a.", "câu hai cũng rất dài để nó đứng riêng thành chunk khác."), listOf("para")),
        Chunks("[cười]\nXin chào mọi người ở đây nhé.", 140, listOf("<|emotion_1|>. xin chào mọi người ở đây nhé."), listOf()),
        Chunks("[cười]\nXin chào mọi người ở đây nhé.", 60, listOf("<|emotion_1|>. xin chào mọi người ở đây nhé."), listOf()),
    )

    val phonemes = listOf<Pair<String, String>>(
        "xin chào các bạn" to "xin chào các bạn.",
        "xin chào các bạn." to "xin chào các bạn.",
        "hôm nay [cười]" to "hôm nay  <|emotion_1|>.",
        "một [cười] hai [thở dài]. ba [hắng giọng]!" to "một  <|emotion_1|>  hai  <|emotion_2|>. ba  <|emotion_3|>!",
        "[Hệ thống] bắt đầu" to "[Hệ thống]  bắt đầu.",
        "<|emotion_1|>, tiếp tục nào các bạn" to "<|emotion_1|>, tiếp tục nào các bạn.",
        "xin [chuckle] chào [sigh], mọi [clear throat] người [unknown tag] ơi" to "xin  <|emotion_1|>  chào  <|emotion_2|>, mọi  <|emotion_3|>  người  [unknown tag]  ơi.",
        "[cười][cười] hai lần" to "<|emotion_1|> <|emotion_1|>  hai lần.",
        "[] không có gì [   ] hết" to "[] không có gì  [   ]  hết.",
        "mở [chưa đóng" to "mở [chưa đóng.",
        "a [cuoi] b [tho dai] c [hang giong] d" to "a  <|emotion_1|>  b  <|emotion_2|>  c  <|emotion_3|>  d.",
    )

    val encoded = listOf<Pair<String, List<Long>>>(
        "xin chào" to listOf(1L, 35L, 22L, 27L, 3L, 17L, 21L, 28L, 2L),
        "xin chào ① rồi ② nữa ③." to listOf(1L, 35L, 22L, 27L, 3L, 17L, 21L, 28L, 3L, 72L, 3L, 71L, 22L, 3L, 73L, 3L, 27L, 15L, 3L, 74L, 7L, 2L),
        "<|emotion_1|> a <|emotion_3|>. z~€" to listOf(1L, 72L, 3L, 15L, 3L, 74L, 7L, 3L, 37L, 2L),
        "" to listOf(1L, 2L),
        "ký tự lạ: 日本 😀 và chữ" to listOf(1L, 24L, 3L, 31L, 3L, 25L, 3L, 3L, 3L, 33L, 3L, 17L, 21L, 2L),
        "[ không phải tag" to listOf(1L, 3L, 24L, 21L, 27L, 3L, 29L, 21L, 22L, 3L, 31L, 15L, 2L),
    )

    val ids = listOf(
        Ids("", listOf(), listOf()),
        Ids("Xin chào các bạn. Hôm nay trời đẹp! Bạn có khỏe không?", listOf(listOf(1L, 35L, 22L, 27L, 3L, 17L, 21L, 28L, 3L, 17L, 17L, 3L, 16L, 27L, 7L, 3L, 21L, 26L, 3L, 27L, 15L, 36L, 3L, 31L, 71L, 22L, 3L, 29L, 4L, 3L, 16L, 27L, 3L, 17L, 3L, 24L, 21L, 19L, 3L, 24L, 21L, 27L, 14L, 2L)), listOf(null)),
        Ids("Chương một\nNội dung chương bắt đầu từ đây. Có nhiều câu ngắn. Và một câu dài hơn một chút để thử.\n\nĐoạn hai bắt đầu.", listOf(listOf(1L, 17L, 21L, 27L, 3L, 26L, 31L, 7L, 3L, 27L, 22L, 3L, 18L, 32L, 27L, 3L, 17L, 21L, 27L, 3L, 16L, 31L, 3L, 32L, 3L, 31L, 3L, 36L, 7L, 3L, 17L, 3L, 27L, 21L, 22L, 32L, 3L, 17L, 32L, 3L, 27L, 27L, 7L, 3L, 33L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 18L, 22L, 3L, 21L, 27L, 3L, 26L, 31L, 3L, 17L, 21L, 31L, 3L, 3L, 31L, 21L, 7L, 3L, 28L, 27L, 3L, 21L, 15L, 22L, 3L, 16L, 31L, 3L, 32L, 7L, 2L)), listOf(null)),
        Ids("Ừ.\nTôi đi đây.\nHẹn gặp lại các bạn vào ngày mai nhé!", listOf(listOf(1L, 7L, 3L, 31L, 22L, 3L, 22L, 3L, 36L, 7L, 3L, 21L, 27L, 3L, 29L, 3L, 25L, 22L, 3L, 17L, 17L, 3L, 16L, 27L, 3L, 33L, 28L, 3L, 27L, 36L, 3L, 26L, 15L, 22L, 3L, 27L, 21L, 4L, 2L)), listOf(null)),
        Ids("Anh cười [cười] rồi nói tiếp. Cô thở dài [thở dài]. Hệ thống báo [Hệ thống] đã sẵn sàng!", listOf(listOf(1L, 15L, 27L, 21L, 3L, 17L, 22L, 3L, 3L, 3L, 72L, 3L, 3L, 3L, 71L, 22L, 3L, 27L, 22L, 3L, 31L, 22L, 29L, 7L, 3L, 17L, 3L, 31L, 21L, 3L, 18L, 22L, 3L, 3L, 3L, 73L, 3L, 3L, 7L, 3L, 21L, 3L, 31L, 21L, 27L, 3L, 16L, 28L, 3L, 3L, 3L, 3L, 31L, 21L, 27L, 3L, 3L, 3L, 3L, 30L, 27L, 3L, 30L, 27L, 4L, 2L)), listOf(null)),
        Ids("[hắng giọng] Thưa quý vị, <|emotion_2|> xin chào.", listOf(listOf(1L, 74L, 3L, 3L, 3L, 31L, 21L, 15L, 3L, 32L, 3L, 33L, 5L, 3L, 3L, 3L, 73L, 3L, 3L, 3L, 35L, 22L, 27L, 3L, 17L, 21L, 28L, 7L, 2L)), listOf(null)),
        Ids("Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh? Em không biết.", listOf(listOf(1L, 17L, 3L, 29L, 21L, 22L, 3L, 15L, 27L, 21L, 3L, 27L, 22L, 3L, 71L, 22L, 3L, 30L, 15L, 28L, 3L, 27L, 15L, 14L, 3L, 26L, 27L, 21L, 3L, 29L, 21L, 22L, 3L, 25L, 26L, 3L, 27L, 3L, 16L, 15L, 28L, 3L, 22L, 14L, 5L, 3L, 27L, 3L, 24L, 21L, 27L, 3L, 15L, 27L, 21L, 14L, 3L, 19L, 26L, 3L, 24L, 21L, 27L, 3L, 16L, 22L, 31L, 7L, 2L)), listOf(null)),
        Ids("Giá 3.5 triệu. Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, Đây là một câu khá dài, kết thúc ở đây.", listOf(listOf(1L, 22L, 3L, 7L, 11L, 3L, 31L, 71L, 22L, 32L, 7L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 2L), listOf(1L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 2L), listOf(1L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 36L, 3L, 25L, 3L, 26L, 31L, 3L, 17L, 32L, 3L, 24L, 21L, 3L, 18L, 22L, 5L, 3L, 24L, 31L, 3L, 31L, 21L, 17L, 3L, 3L, 36L, 7L, 2L)), listOf("minor", "minor", null)),
        Ids("Ngắn\n\nHai\n\nBa chữ nữa ở đây cho đủ", listOf(listOf(1L, 27L, 27L, 7L, 3L, 21L, 15L, 22L, 7L, 3L, 16L, 15L, 3L, 17L, 21L, 3L, 27L, 15L, 3L, 3L, 36L, 3L, 17L, 21L, 28L, 3L, 7L, 2L)), listOf(null)),
        Ids("Câu một rất dài để nó đứng riêng thành một chunk đầy đủ và không bị gộp.\nA.\nCâu hai cũng rất dài để nó đứng riêng thành chunk khác.", listOf(listOf(1L, 17L, 32L, 3L, 26L, 31L, 3L, 71L, 31L, 3L, 18L, 22L, 3L, 3L, 27L, 3L, 27L, 3L, 71L, 22L, 27L, 3L, 31L, 21L, 27L, 21L, 3L, 26L, 31L, 3L, 17L, 21L, 32L, 27L, 24L, 3L, 36L, 3L, 3L, 33L, 3L, 24L, 21L, 27L, 3L, 16L, 3L, 29L, 7L, 2L), listOf(1L, 15L, 7L, 3L, 17L, 32L, 3L, 21L, 15L, 22L, 3L, 17L, 27L, 3L, 71L, 31L, 3L, 18L, 22L, 3L, 3L, 27L, 3L, 27L, 3L, 71L, 22L, 27L, 3L, 31L, 21L, 27L, 21L, 3L, 17L, 21L, 32L, 27L, 24L, 3L, 24L, 21L, 17L, 7L, 2L)), listOf("para", null)),
        Ids("[cười]\nXin chào mọi người ở đây nhé.", listOf(listOf(1L, 72L, 7L, 3L, 35L, 22L, 27L, 3L, 17L, 21L, 28L, 3L, 26L, 22L, 3L, 27L, 22L, 3L, 3L, 36L, 3L, 27L, 21L, 7L, 2L)), listOf(null)),
    )
}
