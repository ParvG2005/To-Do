package daylight.store

/**
 * ZIP32 with one uncompressed member per Daylight record type. No filesystem
 * extraction, data descriptors, encryption, compression or nested paths.
 * Check both headers, offsets and CRCs before handing any bytes to the decoder.
 */
internal object DaylightZip {
    private const val LOCAL = 0x04034b50
    private const val CENTRAL = 0x02014b50
    private const val END = 0x06054b50
    private const val UTF8 = 0x0800
    private const val VERSION = 20
    private const val DOS_DATE = 33 // 1980-01-01, real time is recorded in the manifest.
    private const val MAX_MEMBERS = 64

    private val crcTable = IntArray(256) { index ->
        var value = index
        repeat(8) { value = (value ushr 1) xor if (value and 1 == 1) 0xedb88320.toInt() else 0 }
        value
    }
    private fun checksum(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): Int {
        var crc = -1
        for (i in start until end) crc = crcTable[(crc xor bytes[i].toInt()) and 255] xor (crc ushr 8)
        return crc.inv()
    }

    private class Writer(size: Int) {
        val bytes = ByteArray(size)
        var at = 0
        fun short(n: Int) {
            bytes[at++] = n.toByte()
            bytes[at++] = (n ushr 8).toByte()
        }
        fun int(n: Int) { short(n); short(n ushr 16) }
        fun add(data: ByteArray) {
            data.copyInto(bytes, at)
            at += data.size
        }
    }

    private class Member(val name: ByteArray, val body: ByteArray, val crc: Int, var offset: Int = 0) {
        fun write(target: Writer, directory: Boolean) = with(target) {
            int(if (directory) CENTRAL else LOCAL)
            if (directory) short(VERSION)
            short(VERSION); short(UTF8); short(0); short(0); short(DOS_DATE)
            int(crc); int(body.size); int(body.size); short(name.size); short(0)
            if (directory) {
                short(0); short(0); short(0); int(0); int(offset)
            }
            add(name)
            if (!directory) add(body)
        }
    }

    fun encodedSize(files: Map<String, ByteArray>): Long =
        22L + files.entries.sumOf { (name, data) -> 76L + 2 * name.encodeToByteArray().size + data.size }

    fun write(files: Map<String, ByteArray>): ByteArray {
        require(files.size in 1..MAX_MEMBERS)
        val members = files.map { (name, body) ->
            val encoded = name.encodeToByteArray()
            require(encoded.size in 1..255)
            Member(encoded, body, checksum(body))
        }
        val length = encodedSize(files)
        require(length <= Int.MAX_VALUE)
        val writer = Writer(length.toInt())
        for (entry in members) {
            entry.offset = writer.at
            entry.write(writer, false)
        }
        val directory = writer.at
        members.forEach { it.write(writer, true) }
        val size = writer.at - directory
        with(writer) {
            int(END); short(0); short(0); short(members.size); short(members.size)
            int(size); int(directory); short(0)
            check(at == bytes.size)
        }
        return writer.bytes
    }

    private class Reader(val bytes: ByteArray) {
        fun short(i: Int): Int {
            require(i >= 0 && i <= bytes.size - 2)
            return (bytes[i].toInt() and 255) or ((bytes[i + 1].toInt() and 255) shl 8)
        }
        fun int(i: Int) = short(i) or (short(i + 2) shl 16)
        fun size(i: Int) = int(i).also { require(it >= 0) }
        fun end(start: Int, length: Int, limit: Int): Int {
            require(start in 0..limit && length in 0..(limit - start))
            return start + length
        }
        fun name(start: Int, count: Int, limit: Int): String {
            require(count in 1..255)
            val value = bytes.decodeToString(start, end(start, count, limit), throwOnInvalidSequence = true)
            require(value.endsWith(".json") && value.dropLast(5).all { it in 'a'..'z' || it in 'A'..'Z' })
            return value
        }
    }

    fun read(bytes: ByteArray): Map<String, ByteArray> = with(Reader(bytes)) {
        val eof = bytes.size - 22
        require(eof >= 0 && int(eof) == END && short(eof + 20) == 0)
        val count = short(eof + 10)
        require(count in 1..MAX_MEMBERS && short(eof + 8) == count && int(eof + 4) == 0)
        val directory = size(eof + 16)
        require(end(directory, size(eof + 12), eof) == eof)
        var central = directory
        var local = 0
        val files = linkedMapOf<String, ByteArray>()
        repeat(count) {
            val nameStart = end(central, 46, eof)
            require(int(central) == CENTRAL && short(central + 34) == 0)
            require(size(central + 42) == local && int(local) == LOCAL)
            val flags = short(central + 8)
            require((flags == 0 || flags == UTF8) && short(local + 6) == flags)
            require(short(central + 10) == 0 && short(local + 8) == 0)
            val length = size(central + 24)
            require(size(central + 20) == length && size(local + 18) == length && size(local + 22) == length)
            val crc = int(central + 16)
            require(int(local + 14) == crc)
            val n = short(central + 28)
            val filename = name(nameStart, n, eof)
            require(filename !in files && short(local + 26) == n)
            val localName = end(local, 30, directory)
            require(name(localName, n, directory) == filename)
            val first = end(localName, n + short(local + 28), directory)
            local = end(first, length, directory)
            require(checksum(bytes, first, local) == crc)
            files[filename] = bytes.copyOfRange(first, local)
            central = end(nameStart, n + short(central + 30) + short(central + 32), eof)
        }
        require(central == eof && local == directory)
        files
    }
}
