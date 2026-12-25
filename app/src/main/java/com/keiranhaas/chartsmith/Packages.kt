package com.keiranhaas.chartsmith

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackFile(val name: String, val length: Long, val open: () -> InputStream)

fun isPackable(name: String): Boolean {
    val lower = name.lowercase()
    return !name.startsWith(".") && listOf(".tmp", ".old", ".part", ".bak").none { lower.endsWith(it) }
}

fun iniPairs(text: String): List<Pair<String, String>> {
    val seen = HashSet<String>()
    val result = ArrayList<Pair<String, String>>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("[") || line.startsWith(";") || line.startsWith("#")) continue
        val parts = line.split("=", limit = 2)
        if (parts.size != 2) continue
        val key = parts[0].trim()
        if (key.isNotEmpty() && seen.add(key.lowercase())) result += key to parts[1].trim()
    }
    return result
}

fun iniFromPairs(pairs: List<Pair<String, String>>) = buildString {
    append("[song]\r\n")
    pairs.filter { it.first.isNotBlank() }.forEach {
        append(it.first.trim()).append(" = ").append(it.second.replace("\n", " ").replace("\r", "")).append("\r\n")
    }
}

fun songRoot(names: List<String>): String? {
    val clean = names.map { it.replace('\\', '/') }
    val found = clean.filter {
        val file = it.substringAfterLast('/').lowercase()
        file == CHART_FILE || file == MID_FILE
    }
    val best = found.minByOrNull { it.count { c -> c == '/' } } ?: return null
    return best.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
}

object Zips {
    fun write(out: OutputStream, folder: String, files: List<PackFile>) {
        ZipOutputStream(out).use { zip ->
            for (file in files) {
                zip.putNextEntry(ZipEntry("$folder/${file.name}"))
                file.open().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}

object Sng {
    private val MAGIC = "SNGPKG".toByteArray(Charsets.US_ASCII)
    private const val HEADER = 26L
    private const val MAX_SECTION = 64L * 1024 * 1024

    fun write(
        out: OutputStream,
        meta: List<Pair<String, String>>,
        files: List<PackFile>,
        mask: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
    ) {
        val pairs = meta.map { it.first.toByteArray(Charsets.UTF_8) to it.second.toByteArray(Charsets.UTF_8) }
        val names = files.map { it.name.toByteArray(Charsets.UTF_8) }
        names.forEachIndexed { i, name ->
            if (name.isEmpty() || name.size > 255) throw IOException("File name too long: ${files[i].name}")
        }
        val metaBody = pairs.sumOf { 8L + it.first.size + it.second.size }
        val indexBody = names.sumOf { 17L + it.size }
        var offset = HEADER + 16 + metaBody + 16 + indexBody + 8

        out.write(MAGIC)
        out.write(le32(1))
        out.write(mask)
        out.write(le64(8 + metaBody))
        out.write(le64(pairs.size.toLong()))
        for ((key, value) in pairs) {
            out.write(le32(key.size))
            out.write(key)
            out.write(le32(value.size))
            out.write(value)
        }
        out.write(le64(8 + indexBody))
        out.write(le64(files.size.toLong()))
        files.forEachIndexed { i, file ->
            out.write(names[i].size)
            out.write(names[i])
            out.write(le64(file.length))
            out.write(le64(offset))
            offset += file.length
        }
        out.write(le64(files.sumOf { it.length }))
        val buffer = ByteArray(65536)
        for (file in files) {
            var position = 0L
            file.open().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    for (i in 0 until count) {
                        val at = position + i
                        buffer[i] = (buffer[i].toInt() xor mask[(at and 15).toInt()].toInt() xor (at.toInt() and 0xFF)).toByte()
                    }
                    out.write(buffer, 0, count)
                    position += count
                }
            }
            if (position != file.length) throw IOException("${file.name} changed while exporting")
        }
    }

    fun read(
        input: InputStream,
        onMeta: (List<Pair<String, String>>) -> Unit,
        onFile: (name: String, length: Long, content: InputStream) -> Unit
    ) {
        val header = readBytes(input, HEADER.toInt())
        if (!header.copyOfRange(0, 6).contentEquals(MAGIC)) throw IOException("This is not a .sng file.")
        val version = ByteBuffer.wrap(header, 6, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (version != 1) throw IOException("Unsupported .sng version $version.")
        val mask = header.copyOfRange(10, 26)
        var position = HEADER

        val metaLength = section(input)
        position += 8 + metaLength
        val meta = ByteBuffer.wrap(readBytes(input, metaLength.toInt())).order(ByteOrder.LITTLE_ENDIAN)
        val pairs = ArrayList<Pair<String, String>>()
        repeat(meta.long.toInt().coerceIn(0, 100_000)) {
            val key = text(meta)
            val value = text(meta)
            pairs += key to value
        }
        onMeta(pairs)

        val indexLength = section(input)
        position += 8 + indexLength
        val index = ByteBuffer.wrap(readBytes(input, indexLength.toInt())).order(ByteOrder.LITTLE_ENDIAN)
        class Entry(val name: String, val length: Long, val at: Long)
        val entries = ArrayList<Entry>()
        repeat(index.long.toInt().coerceIn(0, 100_000)) {
            val size = index.get().toInt() and 0xFF
            val raw = ByteArray(size).also { index.get(it) }
            entries += Entry(String(raw, Charsets.UTF_8), index.long, index.long)
        }
        readBytes(input, 8)
        position += 8

        for (entry in entries.sortedBy { it.at }) {
            if (entry.length < 0 || entry.at < position) throw IOException("Unsupported .sng layout.")
            skip(input, entry.at - position)
            val stream = Unmasked(input, mask, entry.length)
            onFile(entry.name, entry.length, stream)
            stream.drain()
            position = entry.at + entry.length
        }
    }

    private fun section(input: InputStream): Long {
        val length = ByteBuffer.wrap(readBytes(input, 8)).order(ByteOrder.LITTLE_ENDIAN).long
        if (length < 8 || length > MAX_SECTION) throw IOException("Corrupt .sng file.")
        return length
    }

    private fun text(buffer: ByteBuffer): String {
        val length = buffer.int
        if (length < 0 || length > buffer.remaining()) throw IOException("Corrupt .sng file.")
        return String(ByteArray(length).also { buffer.get(it) }, Charsets.UTF_8)
    }

    private fun readBytes(input: InputStream, count: Int): ByteArray {
        val result = ByteArray(count)
        var done = 0
        while (done < count) {
            val read = input.read(result, done, count - done)
            if (read < 0) throw IOException("The .sng file is truncated.")
            done += read
        }
        return result
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        val sink = ByteArray(8192)
        while (left > 0) {
            val read = input.read(sink, 0, minOf(left, sink.size.toLong()).toInt())
            if (read < 0) throw IOException("The .sng file is truncated.")
            left -= read
        }
    }

    private fun le32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun le64(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()

    private class Unmasked(
        private val source: InputStream,
        private val mask: ByteArray,
        private val length: Long
    ) : InputStream() {
        private var position = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
            if (position >= length) return -1
            val read = source.read(buffer, offset, minOf(count.toLong(), length - position).toInt())
            if (read < 0) throw IOException("The .sng file is truncated.")
            for (i in 0 until read) {
                val at = position + i
                buffer[offset + i] =
                    (buffer[offset + i].toInt() xor mask[(at and 15).toInt()].toInt() xor (at.toInt() and 0xFF)).toByte()
            }
            position += read
            return read
        }

        fun drain() {
            val sink = ByteArray(8192)
            while (read(sink, 0, sink.size) >= 0) Unit
        }
    }
}