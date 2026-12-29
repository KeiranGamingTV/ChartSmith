package com.keiranhaas.chartsmith

import kotlin.math.roundToInt

const val OPEN = 7
const val KICK2 = 6
const val CYMBAL = 1
const val ACCENT = 2
const val GHOST = 4
const val GHL_B3 = 8
const val GHL = "GHLGuitar"

enum class DrumMode { FOUR, PRO, FIVE }

val DIFFICULTIES = listOf("Easy", "Medium", "Hard", "Expert")
val INSTRUMENTS = linkedMapOf(
    "Single" to "Guitar",
    "GHL" to "6-Fret Guitar",
    "DoubleBass" to "Bass",
    "DoubleRhythm" to "Rhythm",
    "DoubleGuitar" to "Co-op",
    "Keyboard" to "Keys",
    "Drums" to "Drums"
)

private val GHL_BLACK = listOf(3, 4, GHL_B3)

fun ghlBlack(lane: Int) = lane in GHL_BLACK

fun ghlColumn(lane: Int) = when (lane) {
    0, 3 -> 0
    1, 4 -> 1
    2, GHL_B3 -> 2
    else -> -1
}

fun ghlLanes(column: Int) = listOf(GHL_BLACK[column], column)

fun ghlPartner(lane: Int) = ghlLanes(ghlColumn(lane)).first { it != lane }

private val EDITABLE = DIFFICULTIES.flatMap { d -> INSTRUMENTS.keys.map { d + it } }.toSet()

data class Entry(val key: String, val value: String)
data class Note(val tick: Int, val lane: Int, val length: Int = 0, val flags: Int = 0, val text: String = "")
data class Span(val tick: Int, val length: Int)
data class Beat(val tick: Int, val measure: Int?)

data class Track(
    val notes: List<Note> = emptyList(),
    val forced: Set<Int> = emptySet(),
    val taps: Set<Int> = emptySet(),
    val star: List<Span> = emptyList(),
    val solos: List<Span> = emptyList(),
    val other: List<Entry> = emptyList(),
    val phrases: List<Span> = emptyList(),
    val phrases2: List<Span> = emptyList()
) {
    private fun cleaned(): Track {
        val ticks = notes.mapTo(HashSet()) { it.tick }
        return copy(
            notes = notes.sortedWith(compareBy({ it.tick }, { it.lane })),
            forced = forced.intersect(ticks),
            taps = taps.intersect(ticks)
        )
    }

    fun toggleNote(tick: Int, lane: Int, flags: Int = 0): Track {
        if (notes.any { it.tick == tick && it.lane == lane }) return removeNote(tick, lane)
        val kept = notes.filterNot { it.tick == tick && (lane == OPEN || it.lane == OPEN) }
        return copy(notes = kept + Note(tick, lane, 0, flags)).cleaned()
    }

    fun toggleLanes(tick: Int, lanes: List<Int>): Track {
        val have = lanes.filter { lane -> notes.any { it.tick == tick && it.lane == lane } }
        if (have.size == lanes.size) return copy(notes = notes.filterNot { it.tick == tick && it.lane in lanes }).cleaned()
        val kept = notes.filterNot { it.tick == tick && it.lane == OPEN }
        return copy(notes = kept + lanes.filter { it !in have }.map { Note(tick, it) }).cleaned()
    }

    fun sustainColumn(lanes: List<Int>, end: Int): Track {
        val tick = notes.filter { it.lane in lanes && it.tick <= end }.maxOfOrNull { it.tick } ?: return this
        val next = notes.filter { it.lane in lanes && it.tick > tick }.minOfOrNull { it.tick }
        val length = minOf(end, next ?: end) - tick
        return copy(notes = notes.map { if (it.tick == tick && it.lane in lanes) it.copy(length = length) else it })
    }

    fun toggleFlag(range: IntRange, flag: Int): Track {
        val lanes = if (flag == CYMBAL) 2..4 else 1..5
        val hit = notes.filter { it.tick in range && it.lane in lanes }
        if (hit.isEmpty()) return this
        val remove = hit.all { it.flags and flag != 0 }
        val clear = if (flag == ACCENT) GHOST else if (flag == GHOST) ACCENT else 0
        val changed = hit.toSet()
        return copy(
            notes = notes.map {
                if (it !in changed) it
                else if (remove) it.copy(flags = it.flags and flag.inv())
                else it.copy(flags = (it.flags and clear.inv()) or flag)
            }
        )
    }

    fun forMode(mode: DrumMode) = copy(
        notes = notes.map {
            it.copy(
                length = if (mode == DrumMode.FIVE) it.length else 0,
                flags = if (mode == DrumMode.PRO) it.flags else it.flags and CYMBAL.inv()
            )
        }
    )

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

    fun toEntries(drums: Boolean = false): List<Entry> {
        val rows = ArrayList<Pair<Int, String>>()
        if (drums) {
            for (n in notes) {
                if (n.lane == KICK2) {
                    rows += n.tick to "N 32 0"
                    continue
                }
                rows += n.tick to "N ${n.lane} ${n.length}"
                if (n.lane in 1..5 && n.flags and ACCENT != 0) rows += n.tick to "N ${33 + n.lane} 0"
                if (n.lane in 1..5 && n.flags and GHOST != 0) rows += n.tick to "N ${39 + n.lane} 0"
                if (n.lane in 2..4 && n.flags and CYMBAL != 0) rows += n.tick to "N ${64 + n.lane} 0"
            }
        } else {
            notes.forEach { rows += it.tick to "N ${it.lane} ${it.length}" }
            forced.forEach { rows += it to "N 5 0" }
            taps.forEach { rows += it to "N 6 0" }
        }
        star.forEach { rows += it.tick to "S 2 ${it.length}" }
        solos.forEach {
            rows += it.tick to "E solo"
            rows += it.tick + it.length to "E soloend"
        }
        other.forEach { rows += (it.key.toIntOrNull() ?: 0) to it.value }
        return rows.sortedBy { it.first }.map { Entry(it.first.toString(), it.second) }
    }

    companion object {
        fun parseDrums(entries: List<Entry>): Track {
            val notes = LinkedHashMap<Pair<Int, Int>, Note>()
            val marks = ArrayList<Triple<Int, Int, Int>>()
            val star = ArrayList<Span>()
            val solos = ArrayList<Span>()
            val other = ArrayList<Entry>()
            var soloStart: Int? = null
            for (entry in entries.sortedBy { it.key.toIntOrNull() ?: 0 }) {
                val tick = entry.key.toIntOrNull()
                val parts = entry.value.split(Regex("\\s+"))
                val number = parts.getOrNull(1)?.toIntOrNull()
                val length = parts.getOrNull(2)?.toIntOrNull() ?: 0
                val note = parts[0] == "N" && number != null
                when {
                    tick == null -> other += entry
                    note && number in 0..5 -> notes[tick to number!!] = Note(tick, number, length)
                    note && number == 32 -> notes[tick to KICK2] = Note(tick, KICK2, 0)
                    note && number in 34..38 -> marks += Triple(tick, number!! - 33, ACCENT)
                    note && number in 40..44 -> marks += Triple(tick, number!! - 39, GHOST)
                    note && number in 66..68 -> marks += Triple(tick, number!! - 64, CYMBAL)
                    parts[0] == "S" && number == 2 -> star += Span(tick, length)
                    entry.value == "E solo" && soloStart == null -> soloStart = tick
                    entry.value == "E soloend" && soloStart != null -> {
                        solos += Span(soloStart!!, tick - soloStart!!)
                        soloStart = null
                    }
                    else -> other += entry
                }
            }
            for ((tick, lane, flag) in marks) {
                val key = tick to lane
                val existing = notes[key]
                if (existing != null) notes[key] = existing.copy(flags = existing.flags or flag)
                else other += Entry("$tick", "N ${if (flag == ACCENT) 33 + lane else if (flag == GHOST) 39 + lane else 64 + lane} 0")
            }
            soloStart?.let { other += Entry(it.toString(), "E solo") }
            return Track(notes.values.toList(), emptySet(), emptySet(), star, solos, other).cleaned()
        }

        fun parse(entries: List<Entry>, ghl: Boolean = false): Track {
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
                    parts[0] == "N" && number != null && (number in 0..4 || number == OPEN || (ghl && number == GHL_B3)) ->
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

fun detectDrumMode(chart: Chart): DrumMode {
    val notes = chart.tracks.filterKeys { it.endsWith("Drums") }.values.flatMap { it.notes }
    return when {
        notes.any { it.flags and CYMBAL != 0 } -> DrumMode.PRO
        notes.any { it.lane == 5 || it.length > 0 } -> DrumMode.FIVE
        else -> DrumMode.FOUR
    }
}

data class Chart(
    val sections: Map<String, List<Entry>>,
    val tracks: Map<String, Track> = emptyMap(),
    val midi: MidiExtra? = null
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

    val tempos: List<Pair<Int, Double>> by lazy {
        val found = sections["SyncTrack"].orEmpty().mapNotNull {
            val tick = it.key.toIntOrNull()
            val parts = it.value.split(Regex("\\s+"))
            val bpm = parts.getOrNull(1)?.toDoubleOrNull()?.div(1000)
            if (tick == null || parts[0] != "B" || bpm == null || bpm <= 0) null else tick to bpm
        }.sortedBy { it.first }
        if (found.firstOrNull()?.first == 0) found else listOf(0 to 120.0) + found
    }

    private val tempoTimes: List<Double> by lazy {
        var time = 0.0
        tempos.mapIndexed { i, (tick, _) ->
            if (i > 0) time += (tick - tempos[i - 1].first) * 60.0 / (tempos[i - 1].second * resolution)
            time
        }
    }

    fun seconds(tick: Double): Double {
        val i = tempos.indexOfLast { it.first <= tick }.coerceAtLeast(0)
        return tempoTimes[i] + (tick - tempos[i].first) * 60.0 / (tempos[i].second * resolution)
    }

    fun tickAt(seconds: Double): Double {
        val i = tempoTimes.indexOfLast { it <= seconds }.coerceAtLeast(0)
        return tempos[i].first + (seconds - tempoTimes[i]) * tempos[i].second * resolution / 60.0
    }

    fun bpmAt(tick: Int) = tempos.last { it.first <= tick }.second

    fun signatureLabels(): List<Pair<Int, String>> = sections["SyncTrack"].orEmpty().mapNotNull {
        val tick = it.key.toIntOrNull()
        val parts = it.value.split(Regex("\\s+"))
        if (tick == null || parts[0] != "TS") return@mapNotNull null
        val power = parts.getOrNull(2)?.toIntOrNull() ?: 2
        tick to "${parts.getOrNull(1)}/${1 shl power.coerceIn(0, 6)}"
    }

    private fun withSync(tick: Int, kind: String, value: String?): Chart {
        val entries = sections["SyncTrack"].orEmpty().filterNot {
            val at = it.key.toIntOrNull() ?: return@filterNot false
            (at == tick && it.value.startsWith("$kind ")) ||
                (kind == "B" && at >= tick && it.value.startsWith("A "))
        }.toMutableList()
        if (value != null) entries += Entry("$tick", "$kind $value")
        val order = listOf("TS", "B", "A")
        val sorted = entries.sortedWith(
            compareBy({ it.key.toIntOrNull() ?: 0 }, { order.indexOf(it.value.substringBefore(' ')) })
        )
        return copy(sections = sections + ("SyncTrack" to sorted))
    }

    fun withTempo(tick: Int, bpm: Double) = withSync(tick, "B", "${(bpm * 1000).roundToInt()}")

    fun withoutTempo(tick: Int) = if (tick == 0) this else withSync(tick, "B", null)

    fun withSignature(tick: Int, count: Int, power: Int) =
        withSync(tick, "TS", if (power == 2) "$count" else "$count $power")

    fun withoutSignature(tick: Int) = if (tick == 0) this else withSync(tick, "TS", null)

    fun synced(beat: Int, time: Double): Chart? {
        if (beat <= 0) return null
        val marker = tempos.last { it.first < beat }.first
        val span = time - seconds(marker.toDouble())
        if (span <= 0) return null
        val bpm = (beat - marker) * 60.0 / (resolution * span)
        if (bpm !in 20.0..999.0) return null
        return withTempo(marker, bpm).withTempo(beat, bpm)
    }

    val offsetSeconds: Double get() = meta("Offset").toDoubleOrNull() ?: 0.0

    fun withOffset(ms: Int): Chart {
        val entries = sections["Song"].orEmpty().filterNot { it.key.equals("Offset", true) }
        return copy(sections = sections + ("Song" to entries + Entry("Offset", "${ms / 1000.0}")))
    }

    fun labels(): List<Pair<Int, String>> = sections["Events"].orEmpty().mapNotNull {
        val tick = it.key.toIntOrNull() ?: return@mapNotNull null
        val text = it.value.removePrefix("E ").trim('"')
        if (text.startsWith("section ")) tick to text.removePrefix("section ")
        else if (text.startsWith("prc_")) tick to text.removePrefix("prc_")
        else null
    }

    fun write(): String {
        val names = sections.keys + tracks.keys.filter { it !in sections && it !in VOCAL_KEYS }
        return buildString {
            for (name in names) {
                val entries = tracks[name]?.toEntries(name.endsWith("Drums")) ?: sections[name].orEmpty()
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
            val tracks = sections.filterKeys { it in EDITABLE }
                .mapValues {
                    if (it.key.endsWith("Drums")) Track.parseDrums(it.value)
                    else Track.parse(it.value, it.key.endsWith(GHL))
                }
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