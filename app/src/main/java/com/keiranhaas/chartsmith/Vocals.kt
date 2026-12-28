package com.keiranhaas.chartsmith

import kotlin.math.pow

const val VOCAL_LOW = 36
const val VOCAL_HIGH = 84
const val PERC_SHOWN = 96
const val PERC_HIDDEN = 97

val VOCAL_KEYS = listOf("Vocals", "Harmony1", "Harmony2", "Harmony3")
val VOCAL_LABELS = mapOf(
    "Vocals" to "Vocals", "Harmony1" to "Harmony 1", "Harmony2" to "Harmony 2", "Harmony3" to "Harmony 3"
)
val VOCAL_MIDI = mapOf(
    "Vocals" to "PART VOCALS", "Harmony1" to "HARM1", "Harmony2" to "HARM2", "Harmony3" to "HARM3"
)

fun instrumentLabel(key: String): String = INSTRUMENTS[key] ?: VOCAL_LABELS[key] ?: key

fun phraseKind(key: String) = when (key) {
    "Vocals", "Harmony1" -> 1
    "Harmony2" -> 2
    else -> 0
}

private val PITCH_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

fun pitchName(pitch: Int) = PITCH_NAMES[pitch % 12] + (pitch / 12 - 1)

fun pitchHz(pitch: Int) = 440.0 * 2.0.pow((pitch - 69) / 12.0)

object Vocals {
    fun isPercussion(note: Note) = note.lane == PERC_SHOWN || note.lane == PERC_HIDDEN

    fun isNonPitched(note: Note): Boolean {
        if (isPercussion(note)) return false
        val text = note.text.trimEnd()
        return text.endsWith("#") || text.endsWith("^") || text.endsWith("*")
    }

    fun hasTone(note: Note) = !isPercussion(note) && !isNonPitched(note)

    fun toggleNonPitched(text: String): String {
        val trimmed = text.trimEnd()
        return if (trimmed.endsWith("#") || trimmed.endsWith("^") || trimmed.endsWith("*")) trimmed.dropLast(1) else "$trimmed#"
    }

    fun minLength(res: Int) = (res / 16).coerceAtLeast(1)

    fun defaultLength(res: Int, snap: Int) = maxOf(res * 4 / snap, res / 2, minLength(res))

    fun phrases(track: Track, kind: Int) = track.phrases

    private fun sorted(notes: List<Note>) = notes.sortedWith(compareBy({ it.tick }, { it.lane }))

    fun put(track: Track, note: Note, res: Int): Track {
        if (isPercussion(note)) {
            val kept = track.notes.filterNot { it.tick == note.tick && isPercussion(it) }
            return track.copy(notes = sorted(kept + note))
        }
        val others = track.notes.filterNot { !isPercussion(it) && it.tick == note.tick }
        val next = others.filter { !isPercussion(it) && it.tick > note.tick }.minOfOrNull { it.tick }
        var length = note.length.coerceAtLeast(minLength(res))
        if (next != null) length = minOf(length, next - note.tick)
        val trimmed = others.map {
            if (!isPercussion(it) && it.tick < note.tick && it.tick + it.length > note.tick) it.copy(length = note.tick - it.tick)
            else it
        }
        return track.copy(notes = sorted(trimmed + note.copy(length = length)))
    }

    fun remove(track: Track, note: Note) = track.copy(notes = track.notes.filterNot { it == note })

    fun move(track: Track, note: Note, tick: Int, pitch: Int, res: Int): Track {
        val lane = if (isPercussion(note)) note.lane else pitch.coerceIn(VOCAL_LOW, VOCAL_HIGH)
        return put(remove(track, note), note.copy(tick = tick.coerceAtLeast(0), lane = lane), res)
    }

    fun nextTick(track: Track, note: Note) =
        track.notes.filter { !isPercussion(it) && it.tick > note.tick }.minOfOrNull { it.tick }

    fun resize(track: Track, note: Note, length: Int, res: Int): Track {
        if (isPercussion(note)) return track
        val next = nextTick(track, note)
        var value = length.coerceAtLeast(minLength(res))
        if (next != null) value = minOf(value, next - note.tick)
        return track.copy(notes = track.notes.map { if (it == note) it.copy(length = value) else it })
    }

    fun setText(track: Track, note: Note, text: String) =
        track.copy(notes = track.notes.map { if (it == note) it.copy(text = text) else it })

    fun toggleHidden(track: Track, note: Note): Track {
        val lane = if (note.lane == PERC_HIDDEN) PERC_SHOWN else PERC_HIDDEN
        return track.copy(notes = track.notes.map { if (it == note) it.copy(lane = lane) else it })
    }

    private fun withPhrases(track: Track, list: List<Span>) = track.copy(phrases = list.sortedBy { it.tick })

    fun addPhrase(track: Track, kind: Int, span: Span): Track {
        if (kind == 0) return track
        val end = span.tick + span.length
        val kept = phrases(track, kind).mapNotNull { e ->
            val eEnd = e.tick + e.length
            when {
                eEnd <= span.tick || e.tick >= end -> e
                e.tick < span.tick -> Span(e.tick, span.tick - e.tick)
                else -> null
            }
        }
        return withPhrases(track, kept + span)
    }

    fun removePhrase(track: Track, kind: Int, span: Span): Track {
        val cleared = withPhrases(track, phrases(track, kind).filterNot { it == span })
        return if (kind == 1) cleared.copy(star = cleared.star.filterNot { it.tick == span.tick }) else cleared
    }

    fun resizePhrase(track: Track, kind: Int, span: Span, end: Int, res: Int): Track {
        val length = (end - span.tick).coerceAtLeast(minLength(res))
        val moved = Span(span.tick, length)
        val base = removePhrase(track, kind, span)
        val hadStar = track.star.any { it.tick == span.tick }
        val result = addPhrase(base, kind, moved)
        return if (kind == 1 && hadStar) result.copy(star = result.star + moved) else result
    }

    fun toggleStar(track: Track, span: Span): Track {
        val has = track.star.any { it.tick == span.tick }
        return track.copy(star = if (has) track.star.filterNot { it.tick == span.tick } else (track.star + span).sortedBy { it.tick })
    }

    fun autoPhrases(track: Track, kind: Int, gap: Int): Track {
        if (kind == 0) return track
        val pitched = track.notes.filter { !isPercussion(it) }.sortedBy { it.tick }
        if (pitched.isEmpty()) return track
        val groups = ArrayList<MutableList<Note>>()
        for (note in pitched) {
            val last = groups.lastOrNull()?.last()
            if (last == null || note.tick - (last.tick + last.length) >= gap) groups += mutableListOf(note)
            else groups.last() += note
        }
        val spans = groups.map { g -> Span(g.first().tick, g.last().tick + g.last().length - g.first().tick) }
        return withPhrases(track, spans)
    }
}

object Lyrics {
    fun syllables(word: String) = word.split(Regex("(?<=-)(?=[^-])")).filter { it.isNotEmpty() }

    fun parse(text: String): List<List<String>> = text.lines()
        .map { line -> line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap(::syllables) }
        .filter { it.isNotEmpty() }

    fun assign(
        track: Track,
        lines: List<List<String>>,
        from: Int,
        phraseKind: Int,
        onlyEmpty: Boolean
    ): Pair<Track, Int> {
        val targets = track.notes
            .filter { !Vocals.isPercussion(it) && it.tick >= from && (!onlyEmpty || it.text.isEmpty()) }
            .sortedBy { it.tick }
        val replaced = HashMap<Note, Note>()
        val ranges = ArrayList<Span>()
        var index = 0
        for (line in lines) {
            val first = index
            for (syllable in line) {
                if (index >= targets.size) break
                replaced[targets[index]] = targets[index].copy(text = syllable)
                index++
            }
            if (index > first) {
                val a = targets[first]
                val b = targets[index - 1]
                ranges += Span(a.tick, b.tick + maxOf(b.length, 1) - a.tick)
            }
            if (index >= targets.size) break
        }
        var result = track.copy(notes = track.notes.map { replaced[it] ?: it })
        if (phraseKind != 0) for (range in ranges) result = Vocals.addPhrase(result, phraseKind, range)
        return result to index
    }
}