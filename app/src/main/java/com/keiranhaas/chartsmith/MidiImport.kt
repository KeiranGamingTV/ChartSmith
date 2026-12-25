package com.keiranhaas.chartsmith

import java.io.IOException

object MidiImport {
    const val MAX_BYTES = 32 * 1024 * 1024

    fun check(bytes: ByteArray): Chart {
        val chart = try {
            MidiCodec.read(bytes, null, null).first
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Could not read that MIDI file.")
        }
        if (chart.tracks.values.all { it.notes.isEmpty() }) {
            throw IOException(
                "That MIDI file has no chart notes. Tracks must be named PART GUITAR, PART BASS, PART KEYS, PART DRUMS and so on."
            )
        }
        return chart
    }

    fun title(fileName: String?): String {
        val base = fileName.orEmpty().substringBeforeLast('.').trim()
        return if (base.isEmpty() || base.equals("notes", true)) "Imported MIDI" else base
    }
}