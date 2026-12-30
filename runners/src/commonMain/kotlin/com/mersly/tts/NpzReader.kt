package com.mersly.tts

/** Reads the entries of a `.npz` (a zip archive) that are stored without compression, which is how `np.savez` writes them. */
object NpzReader {
    private const val END_RECORD = 0x06054b50
    private const val CENTRAL_ENTRY = 0x02014b50
    private const val LOCAL_ENTRY = 0x04034b50
    private const val STORED = 0

    /** The bytes of the `.npy` file for [name] (without the `.npy` suffix). */
    fun entry(archive: ByteArray, name: String): ByteArray {
        val end = (archive.size - 22 downTo 0).firstOrNull { int(archive, it, 4) == END_RECORD }
        require(end != null) { "not a zip archive" }
        var at = int(archive, end + 16, 4)
        repeat(int(archive, end + 10, 2)) {
            require(int(archive, at, 4) == CENTRAL_ENTRY) { "broken zip directory" }
            val method = int(archive, at + 10, 2)
            val size = int(archive, at + 20, 4)
            val nameLength = int(archive, at + 28, 2)
            val extraLength = int(archive, at + 30, 2)
            val commentLength = int(archive, at + 32, 2)
            val local = int(archive, at + 42, 4)
            if (archive.decodeToString(at + 46, at + 46 + nameLength) == "$name.npy") {
                require(method == STORED) { "compressed npz entry $name" }
                require(int(archive, local, 4) == LOCAL_ENTRY) { "broken zip entry $name" }
                val start = local + 30 + int(archive, local + 26, 2) + int(archive, local + 28, 2)
                return archive.copyOfRange(start, start + size)
            }
            at += 46 + nameLength + extraLength + commentLength
        }
        error("no entry $name in the archive")
    }

    private fun int(bytes: ByteArray, at: Int, size: Int): Int {
        var value = 0
        for (i in size - 1 downTo 0) value = (value shl 8) or (bytes[at + i].toInt() and 0xFF)
        return value
    }
}
