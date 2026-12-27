package com.keiranhaas.chartsmith

object MidiVocals {
    private const val LYRIC = 0x05

    fun keyOf(name: String): String? = when (name.trim().uppercase()) {
        "PART VOCALS" -> "Vocals"
        "HARM1", "PART HARM1" -> "Harmony1"
        "HARM2", "PART HARM2" -> "Harmony2"
        "HARM3", "PART HARM3" -> "Harmony3"
        else -> null
    }

    private fun known(pitch: Int) = pitch in VOCAL_LOW..VOCAL_HIGH || pitch == PERC_SHOWN || pitch == PERC_HIDDEN ||
            pitch == 105 || pitch == 106 || pitch == 116

    private fun lyricText(e: MidiEvent): String? {
        if (e.status != 0xFF) return null
        if (e.a == LYRIC) return String(e.data, Charsets.UTF_8)
        if (e.a == 0x01) {
            val text = String(e.data, Charsets.UTF_8)
            if (!text.trim().startsWith("[")) return text
        }
        return null
    }

    private class Hold(val pitch: Int, val start: Int, val end: Int)

    fun read(events: List<MidiEvent>): Pair<Track, List<MidiEvent>> {
        val last = events.maxOfOrNull { it.tick } ?: 0
        val pending = HashMap<Int, MidiEvent>()
        val holds = ArrayList<Hold>()
        val rest = ArrayList<MidiEvent>()
        for (e in events) {
            if ((e.isNoteOn || e.isNoteOff) && known(e.a)) {
                pending.remove(e.a)?.let { holds += Hold(e.a, it.tick, e.tick) }
                if (e.isNoteOn) pending[e.a] = e
            } else {
                rest += e
            }
        }
        pending.values.forEach { holds += Hold(it.a, it.tick, maxOf(last, it.tick)) }

        val lyrics = HashMap<Int, ArrayDeque<MidiEvent>>()
        val others = ArrayList<MidiEvent>()
        for (e in rest) {
            if (lyricText(e) != null) lyrics.getOrPut(e.tick) { ArrayDeque() }.addLast(e) else others += e
        }

        val notes = ArrayList<Note>()
        for (h in holds.sortedWith(compareBy({ it.start }, { it.pitch }))) {
            val isNote = h.pitch in VOCAL_LOW..VOCAL_HIGH || h.pitch == PERC_SHOWN || h.pitch == PERC_HIDDEN
            if (!isNote) continue
            val event = lyrics[h.start]?.removeFirstOrNull()
            val text = event?.let { lyricText(it) }.orEmpty()
            notes += Note(h.start, h.pitch, maxOf(1, h.end - h.start), 0, text)
        }
        for (queue in lyrics.values) others += queue
        fun spans(pitch: Int) = holds.filter { it.pitch == pitch }.map { Span(it.start, it.end - it.start) }.sortedBy { it.tick }
        val track = Track(
            notes = notes.sortedWith(compareBy({ it.tick }, { it.lane })),
            star = spans(116),
            phrases = spans(105),
            phrases2 = spans(106)
        )
        return track to others.sortedBy { it.tick }
    }

    private fun span(add: (MidiEvent, Int) -> Unit, pitch: Int, list: List<Span>) {
        for (s in list.distinct().sortedBy { it.tick }) {
            add(MidiEvent(s.tick, 0x90, pitch, 100), 3)
            add(MidiEvent(s.tick + maxOf(s.length, 1), 0x80, pitch, 0), 0)
        }
    }

    fun write(track: Track, add: (MidiEvent, Int) -> Unit) {
        for (n in track.notes) {
            if (n.text.isNotEmpty()) add(MidiEvent(n.tick, 0xFF, LYRIC, 0, n.text.toByteArray(Charsets.UTF_8)), 2)
            add(MidiEvent(n.tick, 0x90, n.lane, 100), 3)
            add(MidiEvent(n.tick + maxOf(n.length, 1), 0x80, n.lane, 0), 0)
        }
        span(add, 105, track.phrases)
        span(add, 106, track.phrases2)
        span(add, 116, track.star)
    }
}