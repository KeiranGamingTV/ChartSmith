package com.keiranhaas.chartsmith

import kotlin.math.roundToInt

const val OPEN = 7

val DIFFICULTIES = listOf("Easy", "Medium", "Hard", "Expert")
val INSTRUMENTS = linkedMapOf(
    "Single" to "Guitar",
    "DoubleBass" to "Bass",
    "DoubleRhythm" to "Rhythm",
    "DoubleGuitar" to "Co-op",
    "Keyboard" to "Keys"
)
private val EDITABLE = DIFFICULTIES.flatMap { d -> INSTRUMENTS.keys.map { d + it } }.toSet()

data class Entry(val key: String, val value: String)
data class Note(val tick: Int, val lane: Int, val length: Int = 0)
data class Span(val tick: Int, val length: Int)
data class Beat(val tick: Int, val measure: Int?)

data class Track(
    val notes: List<Note> = emptyList(),
    val forced: Set<Int> = emptySet(),
    val taps: Set<Int> = emptySet(),
    val star: List<Span> = emptyList(),
    val solos: List<Span> = emptyList(),
    val other: List<Entry> = emptyList()
) {
    private fun cleaned(): Track {
        val ticks = notes.mapTo(HashSet()) { it.tick }
        return copy(
            notes = notes.sortedWith(compareBy({ it.tick }, { it.lane })),
            forced = forced.intersect(ticks),
            taps = taps.intersect(ticks)
        )
    }

    fun toggleNote(tick: Int, lane: Int): Track {
        if (notes.any { it.tick == tick && it.lane == lane }) return removeNote(tick, lane)
        val kept = notes.filterNot { it.tick == tick && (lane == OPEN || it.lane == OPEN) }
        return copy(notes = kept + Note(tick, lane)).cleaned()
    }

    fun removeNote(tick: Int, lane: Int) =
        copy(notes = notes.filterNot { it.tick == tick && it.lane == lane }).cleaned()

    fun sustain(lane: Int, end: Int): Track {
        val note = notes.lastOrNull { it.lane == lane && it.tick <= end } ?: return this
        val next = notes.firstOrNull { it.lane == lane && it.tick > note.tick }
        val length = minOf(end, next?.tick ?: end) - note.tick
        return copy(notes = notes.map { if (it == note) note.copy(length = length) else it })
    }

    fun removeRange(range: IntRange) = copy(notes = notes.filterNot { it.tick in range }).cleaned()

    fun extract(range: IntRange) = Track(
        notes = notes.filter { it.tick in range }.map { it.copy(tick = it.tick - range.first) },
        forced = forced.filter { it in range }.map { it - range.first }.toSet(),
        taps = taps.filter { it in range }.map { it - range.first }.toSet()
    )

    fun paste(clip: Track, at: Int, length: Int): Track {
        val base = removeRange(at until at + length)
        return base.copy(
            notes = base.notes + clip.notes.map { it.copy(tick = it.tick + at) },
            forced = base.forced + clip.forced.map { it + at },
            taps = base.taps + clip.taps.map { it + at }
        ).cleaned()
    }

    fun toggleForced(range: IntRange) = copy(forced = flip(forced, range))

    fun toggleTaps(range: IntRange) = copy(taps = flip(taps, range))

    private fun flip(flags: Set<Int>, range: IntRange): Set<Int> {
        val ticks = notes.map { it.tick }.filter { it in range }.toSet()
        return if (flags.containsAll(ticks)) flags - ticks else flags + ticks
    }

    fun hopoTicks(threshold: Int): Set<Int> {
        val result = HashSet<Int>()
        var lastTick: Int? = null
        var lastLanes = emptySet<Int>()
        for ((tick, chord) in notes.groupBy { it.tick }) {
            val lanes = chord.map { it.lane }.toSet()
            val previous = lastTick
            var hopo = previous != null && lanes.size == 1 &&
                tick - previous <= threshold && lanes != lastLanes
            if (tick in forced) hopo = !hopo
            if (hopo && tick !in taps) result += tick
            lastTick = tick
            lastLanes = lanes
        }
        return result
    }

    fun toEntries(): List<Entry> {
        val rows = ArrayList<Pair<Int, String>>()
        notes.forEach { rows += it.tick to "N ${it.lane} ${it.length}" }
        forced.forEach { rows += it to "N 5 0" }
        taps.forEach { rows += it to "N 6 0" }
        star.forEach { rows += it.tick to "S 2 ${it.length}" }
        solos.forEach {
            rows += it.tick to "E solo"
            rows += it.tick + it.length to "E soloend"
        }
        other.forEach { rows += (it.key.toIntOrNull() ?: 0) to it.value }
        return rows.sortedBy { it.first }.map { Entry(it.first.toString(), it.second) }
    }

    companion object {
        fun parse(entries: List<Entry>): Track {
            val notes = LinkedHashMap<Pair<Int, Int>, Note>()
            val forced = HashSet<Int>()
            val taps = HashSet<Int>()
            val star = ArrayList<Span>()
            val solos = ArrayList<Span>()
            val other = ArrayList<Entry>()
            var soloStart: Int? = null
            for (entry in entries.sortedBy { it.key.toIntOrNull() ?: 0 }) {
                val tick = entry.key.toIntOrNull()
                val parts = entry.value.split(Regex("\\s+"))
                val number = parts.getOrNull(1)?.toIntOrNull()
                val length = parts.getOrNull(2)?.toIntOrNull() ?: 0
                when {
                    tick == null -> other += entry
                    parts[0] == "N" && number != null && (number in 0..4 || number == OPEN) ->
                        notes[tick to number] = Note(tick, number, length)
                    parts[0] == "N" && number == 5 -> forced += tick
                    parts[0] == "N" && number == 6 -> taps += tick
                    parts[0] == "S" && number == 2 -> star += Span(tick, length)
                    entry.value == "E solo" && soloStart == null -> soloStart = tick
                    entry.value == "E soloend" && soloStart != null -> {
                        solos += Span(soloStart!!, tick - soloStart!!)
                        soloStart = null
                    }
                    else -> other += entry
                }
            }
            soloStart?.let { other += Entry(it.toString(), "E solo") }
            return Track(notes.values.toList(), forced, taps, star, solos, other).cleaned()
        }
    }
}

data class Chart(
    val sections: Map<String, List<Entry>>,
    val tracks: Map<String, Track> = emptyMap()
) {
    private fun song(key: String) =
        sections["Song"]?.firstOrNull { it.key.equals(key, true) }?.value?.trim('"')

    val resolution: Int get() = song("Resolution")?.toIntOrNull()?.takeIf { it > 0 } ?: 192

    fun meta(key: String) = song(key).orEmpty().removePrefix(", ")

    fun withMeta(values: Map<String, String>): Chart {
        val entries = sections["Song"].orEmpty().toMutableList()
        for ((key, value) in values) {
            val clean = value.replace("\"", "'").replace("\n", " ")
            val text = if (key == "Year" && clean.isNotEmpty()) "\", $clean\"" else "\"$clean\""
            val index = entries.indexOfFirst { it.key.equals(key, true) }
            if (index >= 0) entries[index] = Entry(entries[index].key, text)
            else if (clean.isNotEmpty()) entries += Entry(key, text)
        }
        return copy(sections = sections + ("Song" to entries))
    }

    val startBpm: Double
        get() = sections["SyncTrack"].orEmpty()
            .firstOrNull { it.key == "0" && it.value.startsWith("B ") }
            ?.value?.substring(2)?.trim()?.toDoubleOrNull()?.div(1000) ?: 120.0

    fun withStartBpm(bpm: Double): Chart {
        val entry = Entry("0", "B ${(bpm * 1000).roundToInt()}")
        val sync = sections["SyncTrack"].orEmpty().toMutableList()
        val index = sync.indexOfFirst { it.key == "0" && it.value.startsWith("B ") }
        if (index >= 0) sync[index] = entry else sync.add(0, entry)
        return copy(sections = sections + ("SyncTrack" to sync))
    }

    private fun signatures(): List<Pair<Int, Pair<Int, Int>>> {
        val found = sections["SyncTrack"].orEmpty().mapNotNull {
            val tick = it.key.toIntOrNull()
            val parts = it.value.split(Regex("\\s+"))
            if (tick == null || parts[0] != "TS") return@mapNotNull null
            val count = parts.getOrNull(1)?.toIntOrNull() ?: 4
            val power = parts.getOrNull(2)?.toIntOrNull() ?: 2
            val beat = (resolution * 4 / (1 shl power.coerceIn(0, 6))).coerceAtLeast(1)
            tick to (count.coerceAtLeast(1) to beat)
        }.sortedBy { it.first }
        return if (found.firstOrNull()?.first == 0) found
        else listOf(0 to (4 to resolution)) + found
    }

    fun beats(from: Int, to: Int): List<Beat> {
        val result = ArrayList<Beat>()
        val changes = signatures()
        var measure = 0
        for ((i, change) in changes.withIndex()) {
            val (start, signature) = change
            val (count, length) = signature
            val end = changes.getOrNull(i + 1)?.first ?: (to + 1)
            var tick = start
            var index = 0
            while (tick < end && tick <= to) {
                if (index % count == 0) measure++
                if (tick >= from) result += Beat(tick, if (index % count == 0) measure else null)
                tick += length
                index++
            }
        }
        return result
    }

    fun snap(tick: Float, division: Int): Int {
        val start = signatures().lastOrNull { it.first <= tick }?.first ?: 0
        val step = resolution * 4f / division
        return (start + (((tick - start) / step).roundToInt() * step).roundToInt()).coerceAtLeast(0)
    }

    fun labels(): List<Pair<Int, String>> = sections["Events"].orEmpty().mapNotNull {
        val tick = it.key.toIntOrNull() ?: return@mapNotNull null
        val text = it.value.removePrefix("E ").trim('"')
        if (text.startsWith("section ")) tick to text.removePrefix("section ")
        else if (text.startsWith("prc_")) tick to text.removePrefix("prc_")
        else null
    }

    fun write(): String {
        val names = sections.keys + tracks.keys.filter { it !in sections }
        return buildString {
            for (name in names) {
                val entries = tracks[name]?.toEntries() ?: sections[name].orEmpty()
                append("[").append(name).append("]\r\n{\r\n")
                entries.forEach {
                    append("  ").append(it.key)
                    if (it.value.isNotEmpty()) append(" = ").append(it.value)
                    append("\r\n")
                }
                append("}\r\n")
            }
        }
    }

    companion object {
        fun parse(text: String): Chart {
            val sections = LinkedHashMap<String, MutableList<Entry>>()
            var current: MutableList<Entry>? = null
            for (raw in text.removePrefix("\uFEFF").lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("[") && line.endsWith("]") ->
                        current = sections.getOrPut(line.substring(1, line.length - 1)) { ArrayList() }
                    line.isEmpty() || line == "{" || line == "}" -> Unit
                    else -> {
                        val parts = line.split("=", limit = 2)
                        current?.add(Entry(parts[0].trim(), parts.getOrElse(1) { "" }.trim()))
                    }
                }
            }
            require("Song" in sections) { "This is not a valid .chart file." }
            val tracks = sections.filterKeys { it in EDITABLE }.mapValues { Track.parse(it.value) }
            return Chart(sections, tracks)
        }

        fun blank() = Chart(
            linkedMapOf(
                "Song" to listOf(Entry("Resolution", "192"), Entry("Offset", "0")),
                "SyncTrack" to listOf(Entry("0", "TS 4"), Entry("0", "B 120000")),
                "Events" to emptyList()
            )
        )
    }
}