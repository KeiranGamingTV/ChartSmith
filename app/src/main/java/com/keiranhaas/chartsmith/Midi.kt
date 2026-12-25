package com.keiranhaas.chartsmith

import java.io.ByteArrayOutputStream
import java.io.IOException

class MidiEvent(
    val tick: Int,
    val status: Int,
    val a: Int = 0,
    val b: Int = 0,
    val data: ByteArray = ByteArray(0)
) {
    val isNoteOn get() = (status and 0xF0) == 0x90
    val isNoteOff get() = (status and 0xF0) == 0x80
    val isMeta get() = status == 0xFF
    val isText get() = status == 0xFF && a == 0x01

    override fun equals(other: Any?) = other is MidiEvent && tick == other.tick &&
        status == other.status && a == other.a && b == other.b && data.contentEquals(other.data)

    override fun hashCode() = (((tick * 31 + status) * 31 + a) * 31 + b) * 31 + data.contentHashCode()
}

class MidiTrackData(val name: String, val events: List<MidiEvent>)

class MidiData(val resolution: Int, val tracks: List<MidiTrackData>)

object MidiFile {
    fun parse(bytes: ByteArray): MidiData {
        if (bytes.size < 14 || String(bytes, 0, 4, Charsets.ISO_8859_1) != "MThd") {
            throw IOException("This is not a MIDI file.")
        }
        val headerLength = int32(bytes, 4)
        val division = u16(bytes, 12)
        if (division and 0x8000 != 0) throw IOException("SMPTE timing is not supported.")
        if (division == 0) throw IOException("This MIDI file has no resolution.")
        var position = 8L + headerLength.toLong().coerceIn(6, 1024)
        val tracks = ArrayList<MidiTrackData>()
        while (position + 8 <= bytes.size) {
            val start = position.toInt()
            val id = String(bytes, start, 4, Charsets.ISO_8859_1)
            val length = int32(bytes, start + 4).toLong() and 0xFFFFFFFFL
            val from = start + 8
            val to = minOf(bytes.size.toLong(), from + length).toInt()
            if (id == "MTrk") tracks += readTrack(bytes, from, to)
            position = to.toLong()
        }
        if (tracks.isEmpty()) throw IOException("This MIDI file has no tracks.")
        return MidiData(division, tracks)
    }

    private fun int32(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    private fun readTrack(b: ByteArray, from: Int, to: Int): MidiTrackData {
        var p = from
        var tick = 0L
        var running = 0
        var name = ""
        val events = ArrayList<MidiEvent>()

        fun byte(): Int {
            if (p >= to) throw IndexOutOfBoundsException()
            return b[p++].toInt() and 0xFF
        }

        fun vlq(): Int {
            var value = 0
            for (i in 0 until 4) {
                val c = byte()
                value = (value shl 7) or (c and 0x7F)
                if (c and 0x80 == 0) return value
            }
            throw IOException("Corrupt MIDI data.")
        }

        fun payload(): ByteArray {
            val length = vlq()
            if (length < 0 || p + length > to) throw IndexOutOfBoundsException()
            return b.copyOfRange(p, p + length).also { p += length }
        }

        try {
            loop@ while (p < to) {
                tick += vlq().toLong() and 0xFFFFFFFFL
                val at = tick.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                var status = byte()
                if (status < 0x80) {
                    if (running == 0) throw IOException("Corrupt MIDI data.")
                    p--
                    status = running
                } else if (status < 0xF0) {
                    running = status
                }
                when {
                    status == 0xFF -> {
                        val type = byte()
                        val data = payload()
                        when {
                            type == 0x2F -> break@loop
                            type == 0x03 && name.isEmpty() -> name = String(data, Charsets.UTF_8)
                            else -> events += MidiEvent(at, 0xFF, type, 0, data)
                        }
                    }
                    status == 0xF0 || status == 0xF7 -> events += MidiEvent(at, status, 0, 0, payload())
                    status >= 0xF0 -> throw IOException("This MIDI file uses an unsupported event.")
                    else -> {
                        val high = status and 0xF0
                        val first = byte()
                        val second = if (high == 0xC0 || high == 0xD0) 0 else byte()
                        events += if (high == 0x90 && second == 0) {
                            MidiEvent(at, 0x80 or (status and 0x0F), first, 0)
                        } else {
                            MidiEvent(at, status, first, second)
                        }
                    }
                }
            }
        } catch (_: IndexOutOfBoundsException) {
        }
        return MidiTrackData(name, events)
    }

    fun write(data: MidiData): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.ISO_8859_1))
        int32(out, 6)
        u16(out, 1)
        u16(out, data.tracks.size)
        u16(out, data.resolution)
        for (track in data.tracks) {
            val body = ByteArrayOutputStream()
            if (track.name.isNotEmpty()) {
                vlq(body, 0)
                meta(body, 0x03, track.name.toByteArray(Charsets.UTF_8))
            }
            var last = 0
            for (event in track.events.sortedBy { it.tick }) {
                vlq(body, maxOf(0, event.tick - last))
                last = maxOf(last, event.tick)
                when {
                    event.status == 0xFF -> meta(body, event.a, event.data)
                    event.status == 0xF0 || event.status == 0xF7 -> {
                        body.write(event.status)
                        vlq(body, event.data.size)
                        body.write(event.data)
                    }
                    else -> {
                        body.write(event.status)
                        body.write(event.a)
                        val high = event.status and 0xF0
                        if (high != 0xC0 && high != 0xD0) body.write(event.b)
                    }
                }
            }
            vlq(body, 0)
            meta(body, 0x2F, ByteArray(0))
            out.write("MTrk".toByteArray(Charsets.ISO_8859_1))
            int32(out, body.size())
            out.write(body.toByteArray())
        }
        return out.toByteArray()
    }

    private fun meta(out: ByteArrayOutputStream, type: Int, data: ByteArray) {
        out.write(0xFF)
        out.write(type)
        vlq(out, data.size)
        out.write(data)
    }

    private fun int32(out: ByteArrayOutputStream, value: Int) {
        out.write(value ushr 24)
        out.write(value ushr 16)
        out.write(value ushr 8)
        out.write(value)
    }

    private fun u16(out: ByteArrayOutputStream, value: Int) {
        out.write(value ushr 8)
        out.write(value)
    }

    private fun vlq(out: ByteArrayOutputStream, value: Int) {
        var rest = value ushr 7
        val bytes = ArrayList<Int>()
        bytes += value and 0x7F
        while (rest > 0) {
            bytes += (rest and 0x7F) or 0x80
            rest = rest ushr 7
        }
        for (i in bytes.indices.reversed()) out.write(bytes[i])
    }
}