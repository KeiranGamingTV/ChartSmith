package com.keiranhaas.chartsmith

import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class RawTrack(val name: String, val events: List<MidiEvent>)

data class MidiExtra(val order: List<String>, val raw: Map<String, RawTrack>)

val MIDI_NAMES = linkedMapOf(
    "Single" to "PART GUITAR",
    "GHL" to "PART GUITAR GHL",
    "DoubleBass" to "PART BASS",
    "DoubleRhythm" to "PART RHYTHM",
    "DoubleGuitar" to "PART GUITAR COOP",
    "Keyboard" to "PART KEYS",
    "Drums" to "PART DRUMS"
)

private val BASES = intArrayOf(60, 72, 84, 96)
private val GHL_BASES = intArrayOf(58, 70, 82, 94)
private const val CONDUCTOR = "@conductor"
private const val EVENTS = "@events"
private const val DYNAMICS = "[ENABLE_CHART_DYNAMICS]"

private class Held(val pitch: Int, val start: Int, val end: Int, val velocity: Int)
private class Phrase(val diff: Int, val modifier: Int, val start: Int, val end: Int)
private class Item(val event: MidiEvent, val rank: Int, val seq: Int)

private fun covers(h: Held, tick: Int) = tick >= h.start && tick < maxOf(h.end, h.start + 1)

private fun midiText(tick: Int, value: String) =
    MidiEvent(tick, 0xFF, 0x01, 0, value.toByteArray(Charsets.UTF_8))

private fun phraseEvent(tick: Int, diff: Int, modifier: Int, on: Boolean) = MidiEvent(
    tick, 0xF0, 0, 0,
    byteArrayOf(0x50, 0x53, 0x00, 0x00, diff.toByte(), modifier.toByte(), if (on) 1 else 0, 0xF7.toByte())
)

private fun pair(events: List<MidiEvent>, known: (Int) -> Boolean, last: Int): Pair<List<Held>, List<MidiEvent>> {
    val pending = HashMap<Int, MidiEvent>()
    val held = ArrayList<Held>()
    val rest = ArrayList<MidiEvent>()
    for (e in events) {
        if ((e.isNoteOn || e.isNoteOff) && known(e.a)) {
            val open = pending.remove(e.a)
            if (open != null) held += Held(open.a, open.tick, e.tick, open.b)
            if (e.isNoteOn) pending[e.a] = e
        } else {
            rest += e
        }
    }
    pending.values.forEach { held += Held(it.a, it.tick, maxOf(last, it.tick), it.b) }
    return held.sortedBy { it.start } to rest
}

private fun ghlPitch(base: Int, lane: Int) = base + when (lane) {
    OPEN -> 0
    GHL_B3 -> 6
    else -> lane + 1
}

private fun ghlLaneOf(offset: Int) = when (offset) {
    0 -> OPEN
    6 -> GHL_B3
    else -> offset - 1
}

private fun phrases(
    events: List<MidiEvent>,
    last: Int,
    modifiers: Set<Int> = setOf(1, 4)
): Pair<List<Phrase>, List<MidiEvent>> {
    val open = HashMap<Pair<Int, Int>, Int>()
    val found = ArrayList<Phrase>()
    val raw = ArrayList<MidiEvent>()
    for (e in events) {
        val d = e.data
        val ok = e.status == 0xF0 && d.size >= 7 && d[0].toInt() == 0x50 && d[1].toInt() == 0x53 &&
            d[2].toInt() == 0 && d[3].toInt() == 0
        val diff = if (ok) d[4].toInt() and 0xFF else -1
        val modifier = if (ok) d[5].toInt() and 0xFF else -1
        if (!ok || modifier !in modifiers || (diff !in 0..3 && diff != 0xFF)) {
            raw += e
            continue
        }
        val key = diff to modifier
        if (d[6].toInt() == 1) {
            open.putIfAbsent(key, e.tick)
        } else {
            open.remove(key)?.let { found += Phrase(diff, modifier, it, e.tick) }
        }
    }
    open.forEach { (key, start) -> found += Phrase(key.first, key.second, start, last) }
    return found to raw
}

object MidiCodec {
    fun read(bytes: ByteArray, iniMode: DrumMode?, hopoFrequency: Int?): Pair<Chart, DrumMode> {
        val file = MidiFile.parse(bytes)
        val res = file.resolution
        val threshold = hopoFrequency ?: (res * 65 / 192)
        val order = ArrayList<String>()
        val raw = LinkedHashMap<String, RawTrack>()
        val sync = ArrayList<Entry>()
        val events = ArrayList<Entry>()
        val tracks = LinkedHashMap<String, Track>()
        var mode = iniMode
        val taken = HashSet<String>()

        file.tracks.forEachIndexed { index, track ->
            val inst = MIDI_NAMES.entries.firstOrNull { it.value.equals(track.name, true) }?.key
            val vocal = MidiVocals.keyOf(track.name)
            when {
                index == 0 -> {
                    order += CONDUCTOR
                    val rest = ArrayList<MidiEvent>()
                    for (e in track.events) {
                        if (e.isMeta && e.a == 0x51 && e.data.size == 3) {
                            val micros = ((e.data[0].toInt() and 0xFF) shl 16) or
                                ((e.data[1].toInt() and 0xFF) shl 8) or (e.data[2].toInt() and 0xFF)
                            if (micros > 0) {
                                sync += Entry("${e.tick}", "B ${(60_000_000_000.0 / micros).roundToLong()}")
                            } else rest += e
                        } else if (e.isMeta && e.a == 0x58 && e.data.size >= 2) {
                            val power = e.data[1].toInt() and 0xFF
                            val count = e.data[0].toInt() and 0xFF
                            sync += Entry("${e.tick}", if (power == 2) "TS $count" else "TS $count $power")
                        } else rest += e
                    }
                    raw[CONDUCTOR] = RawTrack(track.name, rest)
                }
                track.name.equals("EVENTS", true) && EVENTS !in order -> {
                    order += EVENTS
                    val rest = ArrayList<MidiEvent>()
                    for (e in track.events) {
                        if (e.isText) {
                            val text = String(e.data, Charsets.UTF_8).trim().removePrefix("[").removeSuffix("]")
                            events += Entry("${e.tick}", "E \"$text\"")
                        } else rest += e
                    }
                    raw[EVENTS] = RawTrack(track.name, rest)
                }
                vocal != null && vocal !in tracks -> {
                    val name = VOCAL_MIDI.getValue(vocal)
                    order += name
                    val (found, rest) = MidiVocals.read(track.events)
                    if (found.notes.isNotEmpty() || found.phrases.isNotEmpty() || found.phrases2.isNotEmpty() || found.star.isNotEmpty()) {
                        tracks[vocal] = found
                    }
                    raw[name] = RawTrack(track.name, rest)
                }
                inst != null && taken.add(inst) -> {
                    val name = MIDI_NAMES.getValue(inst)
                    order += name
                    if (inst == "Drums") {
                        val (found, rest, used) = readDrums(track.events, res, mode)
                        tracks += found
                        mode = used
                        raw[name] = RawTrack(track.name, rest)
                    } else if (inst == GHL) {
                        val (found, rest) = readGhl(track.events, res, threshold)
                        tracks += found
                        raw[name] = RawTrack(track.name, rest)
                    } else {
                        val (found, rest) = readGuitar(inst, track.events, res, threshold)
                        tracks += found
                        raw[name] = RawTrack(track.name, rest)
                    }
                }
                else -> {
                    val key = "#$index"
                    order += key
                    raw[key] = RawTrack(track.name, track.events)
                }
            }
        }
        sync.sortWith(compareBy({ it.key.toInt() }, { if (it.value.startsWith("TS")) 0 else 1 }))
        val sections = linkedMapOf(
            "Song" to listOf(Entry("Resolution", "$res"), Entry("Offset", "0")),
            "SyncTrack" to sync.toList(),
            "Events" to events.sortedBy { it.key.toInt() }
        )
        return Chart(sections, tracks, MidiExtra(order, raw)) to (mode ?: DrumMode.FOUR)
    }

    private fun readGuitar(
        inst: String,
        events: List<MidiEvent>,
        res: Int,
        threshold: Int
    ): Pair<Map<String, Track>, List<MidiEvent>> {
        val last = events.maxOfOrNull { it.tick } ?: 0
        fun known(p: Int) = p in 59..66 || p in 71..78 || p in 83..90 || p in 95..102 ||
            p == 103 || p == 104 || p == 116
        val (held, rest) = pair(events, ::known, last)
        val (marks, raw) = phrases(rest, last)
        val cutoff = res / 3
        val star = held.filter { it.pitch == 116 }.map { Span(it.start, it.end - it.start) }
        val solos = held.filter { it.pitch == 103 }.map { Span(it.start, it.end - it.start) }
        val tapMarks = held.filter { it.pitch == 104 }
        val result = LinkedHashMap<String, Track>()
        for (d in 0..3) {
            val base = BASES[d]
            val opens = marks.filter { it.modifier == 1 && (it.diff == d || it.diff == 0xFF) }
            val taps = marks.filter { it.modifier == 4 && (it.diff == d || it.diff == 0xFF) }
            val found = ArrayList<Note>()
            for (h in held) {
                val offset = h.pitch - base
                if (offset !in -1..4) continue
                val length = if (h.end - h.start < cutoff) 0 else h.end - h.start
                val open = offset == -1 ||
                    (offset == 0 && opens.any { h.start >= it.start && h.start < maxOf(it.end, it.start + 1) })
                found += Note(h.start, if (open) OPEN else offset, length)
            }
            val notes = found.groupBy { it.tick }.flatMap { (_, group) ->
                val open = group.filter { it.lane == OPEN }
                if (open.isNotEmpty()) listOf(open.maxByOrNull { it.length }!!) else group.distinctBy { it.lane }
            }.sortedWith(compareBy({ it.tick }, { it.lane }))
            if (notes.isEmpty()) continue
            val natural = Track(notes = notes).hopoTicks(threshold)
            val hopoMarks = held.filter { it.pitch == base + 5 }
            val strumMarks = held.filter { it.pitch == base + 6 }
            val forced = HashSet<Int>()
            val tapped = HashSet<Int>()
            for (tick in notes.map { it.tick }.distinct()) {
                val hopo = hopoMarks.any { covers(it, tick) }
                val strum = strumMarks.any { covers(it, tick) }
                if (hopo && tick !in natural) forced += tick
                else if (strum && !hopo && tick in natural) forced += tick
                if (taps.any { tick >= it.start && tick <= it.end } || tapMarks.any { covers(it, tick) }) tapped += tick
            }
            result[DIFFICULTIES[d] + inst] = Track(notes, forced, tapped, star, solos)
        }
        return result to raw
    }

    private fun readGhl(
        events: List<MidiEvent>,
        res: Int,
        threshold: Int
    ): Pair<Map<String, Track>, List<MidiEvent>> {
        val last = events.maxOfOrNull { it.tick } ?: 0
        fun known(p: Int) = GHL_BASES.any { p in it..it + 8 } || p == 103 || p == 104 || p == 116
        val (held, rest) = pair(events, ::known, last)
        val (marks, raw) = phrases(rest, last, setOf(4))
        val cutoff = res / 3
        val star = held.filter { it.pitch == 116 }.map { Span(it.start, it.end - it.start) }
        val solos = held.filter { it.pitch == 103 }.map { Span(it.start, it.end - it.start) }
        val tapMarks = held.filter { it.pitch == 104 }
        val result = LinkedHashMap<String, Track>()
        for (d in 0..3) {
            val base = GHL_BASES[d]
            val taps = marks.filter { it.diff == d || it.diff == 0xFF }
            val found = ArrayList<Note>()
            for (h in held) {
                val offset = h.pitch - base
                if (offset !in 0..6) continue
                val length = if (h.end - h.start < cutoff) 0 else h.end - h.start
                found += Note(h.start, ghlLaneOf(offset), length)
            }
            val notes = found.groupBy { it.tick }.flatMap { (_, group) ->
                val open = group.filter { it.lane == OPEN }
                if (open.isNotEmpty()) listOf(open.maxByOrNull { it.length }!!) else group.distinctBy { it.lane }
            }.sortedWith(compareBy({ it.tick }, { it.lane }))
            if (notes.isEmpty()) continue
            val natural = Track(notes = notes).hopoTicks(threshold)
            val hopoMarks = held.filter { it.pitch == base + 7 }
            val strumMarks = held.filter { it.pitch == base + 8 }
            val forced = HashSet<Int>()
            val tapped = HashSet<Int>()
            for (tick in notes.map { it.tick }.distinct()) {
                val hopo = hopoMarks.any { covers(it, tick) }
                val strum = strumMarks.any { covers(it, tick) }
                if (hopo && tick !in natural) forced += tick
                else if (strum && !hopo && tick in natural) forced += tick
                if (taps.any { tick >= it.start && tick <= it.end } || tapMarks.any { covers(it, tick) }) tapped += tick
            }
            result[DIFFICULTIES[d] + GHL] = Track(notes, forced, tapped, star, solos)
        }
        return result to raw
    }

    private fun readDrums(
        events: List<MidiEvent>,
        res: Int,
        iniMode: DrumMode?
    ): Triple<Map<String, Track>, List<MidiEvent>, DrumMode> {
        val last = events.maxOfOrNull { it.tick } ?: 0
        fun known(p: Int) = p in 60..65 || p in 72..77 || p in 84..89 || p in 95..101 ||
            p in 110..112 || p == 103 || p == 116
        val (held, rest) = pair(events, ::known, last)
        val cutoff = res / 3
        val dynamics = events.any { it.isText && String(it.data, Charsets.UTF_8).trim().equals(DYNAMICS, true) }
        val toms = held.filter { it.pitch in 110..112 }
        val pads = held.filter { it.pitch !in 110..112 && it.pitch != 103 && it.pitch != 116 }
        val five = pads.any { it.pitch == 65 || it.pitch == 77 || it.pitch == 89 || it.pitch == 101 } ||
            pads.any { it.end - it.start >= cutoff }
        val mode = iniMode ?: when {
            toms.isNotEmpty() -> DrumMode.PRO
            five -> DrumMode.FIVE
            else -> DrumMode.FOUR
        }
        val star = held.filter { it.pitch == 116 }.map { Span(it.start, it.end - it.start) }
        val solos = held.filter { it.pitch == 103 }.map { Span(it.start, it.end - it.start) }
        val result = LinkedHashMap<String, Track>()
        for (d in 0..3) {
            val base = BASES[d]
            val notes = HashMap<Pair<Int, Int>, Note>()
            for (h in pads) {
                val lane = if (d == 3 && h.pitch == 95) KICK2 else h.pitch - base
                if (lane !in 0..6 || (lane == 6 && h.pitch != 95) || (lane in 0..5 && h.pitch !in base..base + 5)) continue
                var flags = 0
                if (dynamics && lane in 1..5) {
                    if (h.velocity == 127) flags = flags or ACCENT
                    if (h.velocity == 1) flags = flags or GHOST
                }
                if (mode == DrumMode.PRO && lane in 2..4 &&
                    toms.none { it.pitch == 110 + lane - 2 && covers(it, h.start) }
                ) flags = flags or CYMBAL
                val length = if (mode == DrumMode.FIVE && h.end - h.start >= cutoff) h.end - h.start else 0
                notes[h.start to lane] = Note(h.start, lane, length, flags)
            }
            if (notes.isEmpty()) continue
            val sorted = notes.values.sortedWith(compareBy({ it.tick }, { it.lane }))
            result[DIFFICULTIES[d] + "Drums"] = Track(sorted, emptySet(), emptySet(), star, solos)
        }
        return Triple(result, rest, mode)
    }

    fun write(chart: Chart, mode: DrumMode, threshold: Int): ByteArray {
        val res = chart.resolution
        val extra = chart.midi ?: MidiExtra(emptyList(), emptyMap())
        val order = extra.order.toMutableList()
        if (CONDUCTOR !in order) order.add(0, CONDUCTOR)
        if (EVENTS !in order && chart.sections["Events"].orEmpty().isNotEmpty()) order.add(1, EVENTS)
        for ((inst, name) in MIDI_NAMES) {
            val has = DIFFICULTIES.any { (it + inst) in chart.tracks }
            if (has && name !in order) order.add(name)
        }
        for ((vocal, name) in VOCAL_MIDI) {
            val t = chart.tracks[vocal]
            val has = t != null && (t.notes.isNotEmpty() || t.phrases.isNotEmpty() || t.phrases2.isNotEmpty() || t.star.isNotEmpty())
            if (has && name !in order) order.add(name)
        }
        val out = ArrayList<MidiTrackData>()
        for (key in order) {
            val raw = extra.raw[key]
            when {
                key == CONDUCTOR -> out += MidiTrackData(raw?.name.orEmpty(), sortItems(conductor(chart, raw)))
                key == EVENTS -> {
                    val items = eventsTrack(chart, raw)
                    if (items.isNotEmpty()) out += MidiTrackData(raw?.name ?: "EVENTS", sortItems(items))
                }
                key.startsWith("#") -> if (raw != null) out += MidiTrackData(raw.name, raw.events)
                key in VOCAL_MIDI.values -> {
                    val vocal = VOCAL_MIDI.entries.first { it.value == key }.key
                    val track = chart.tracks[vocal]
                    if (track == null && raw?.events.isNullOrEmpty()) continue
                    val items = ArrayList<Item>()
                    var seq = 0
                    fun add(e: MidiEvent, rank: Int) {
                        items += Item(e, rank, seq++)
                    }
                    if (track != null) MidiVocals.write(track, ::add)
                    raw?.events?.forEach { add(it, if (it.isNoteOff) 0 else 3) }
                    out += MidiTrackData(raw?.name ?: key, sortItems(items))
                }
                else -> {
                    val inst = MIDI_NAMES.entries.firstOrNull { it.value == key }?.key ?: continue
                    val has = DIFFICULTIES.any { (it + inst) in chart.tracks }
                    if (!has && raw?.events.isNullOrEmpty()) continue
                    val items = ArrayList<Item>()
                    var seq = 0
                    fun add(e: MidiEvent, rank: Int) {
                        items += Item(e, rank, seq++)
                    }
                    if (inst == "Drums") writeDrums(chart, mode, res, raw, ::add)
                    else if (inst == GHL) writeGhl(chart, res, threshold, ::add)
                    else writeGuitar(inst, chart, res, threshold, ::add)
                    raw?.events?.forEach { add(it, if (it.isNoteOff) 0 else 3) }
                    out += MidiTrackData(raw?.name ?: key, sortItems(items))
                }
            }
        }
        return MidiFile.write(MidiData(res, out))
    }

    private fun sortItems(items: List<Item>) =
        items.sortedWith(compareBy({ it.event.tick }, { it.rank }, { it.seq })).map { it.event }

    private fun conductor(chart: Chart, raw: RawTrack?): List<Item> {
        val items = ArrayList<Item>()
        var seq = 0
        for (entry in chart.sections["SyncTrack"].orEmpty()) {
            val tick = entry.key.toIntOrNull() ?: continue
            val parts = entry.value.split(Regex("\\s+"))
            if (parts[0] == "B") {
                val value = parts.getOrNull(1)?.toDoubleOrNull() ?: continue
                if (value <= 0) continue
                val micros = (60_000_000_000.0 / value).roundToInt()
                val data = byteArrayOf((micros shr 16).toByte(), (micros shr 8).toByte(), micros.toByte())
                items += Item(MidiEvent(tick, 0xFF, 0x51, 0, data), 1, seq++)
            } else if (parts[0] == "TS") {
                val count = parts.getOrNull(1)?.toIntOrNull() ?: continue
                val power = parts.getOrNull(2)?.toIntOrNull() ?: 2
                val data = byteArrayOf(count.toByte(), power.toByte(), 24, 8)
                items += Item(MidiEvent(tick, 0xFF, 0x58, 0, data), 1, seq++)
            }
        }
        raw?.events?.forEach { items += Item(it, 2, seq++) }
        return items
    }

    private fun eventsTrack(chart: Chart, raw: RawTrack?): List<Item> {
        val items = ArrayList<Item>()
        var seq = 0
        for (entry in chart.sections["Events"].orEmpty()) {
            val tick = entry.key.toIntOrNull() ?: continue
            if (!entry.value.startsWith("E ")) continue
            val text = entry.value.removePrefix("E ").trim().trim('"')
            if (text.isEmpty() || text.startsWith("lyric") || text.startsWith("phrase_")) continue
            items += Item(midiText(tick, "[$text]"), 1, seq++)
        }
        raw?.events?.forEach { items += Item(it, 2, seq++) }
        return items
    }

    private fun on(add: (MidiEvent, Int) -> Unit, tick: Int, pitch: Int, velocity: Int = 100) =
        add(MidiEvent(tick, 0x90, pitch, velocity), 3)

    private fun off(add: (MidiEvent, Int) -> Unit, tick: Int, pitch: Int) =
        add(MidiEvent(tick, 0x80, pitch, 0), 0)

    private fun spans(add: (MidiEvent, Int) -> Unit, pitch: Int, list: List<Span>) {
        for (s in list.distinct().sortedBy { it.tick }) {
            on(add, s.tick, pitch)
            off(add, s.tick + maxOf(s.length, 1), pitch)
        }
    }

    private fun runs(all: List<Int>, flagged: Set<Int>): List<Pair<Int, Int>> {
        val result = ArrayList<Pair<Int, Int>>()
        var start = -1
        var last = 0
        for (tick in all) {
            if (tick in flagged) {
                if (start < 0) start = tick
                last = tick
            } else if (start >= 0) {
                result += start to last
                start = -1
            }
        }
        if (start >= 0) result += start to last
        return result
    }

    private fun noteEvents(
        track: Track,
        res: Int,
        fallback: Int,
        pitchOf: (Note) -> Int,
        velocityOf: (Note) -> Int,
        add: (MidiEvent, Int) -> Unit
    ) {
        for ((pitch, group) in track.notes.groupBy(pitchOf)) {
            val sorted = group.sortedBy { it.tick }
            sorted.forEachIndexed { i, note ->
                var length = maxOf(1, if (note.length > 0) note.length else fallback)
                val next = sorted.getOrNull(i + 1)?.tick
                if (next != null) length = minOf(length, next - note.tick)
                on(add, note.tick, pitch, velocityOf(note))
                off(add, note.tick + length, pitch)
            }
        }
    }

    private fun writeGuitar(
        inst: String,
        chart: Chart,
        res: Int,
        threshold: Int,
        add: (MidiEvent, Int) -> Unit
    ) {
        val star = ArrayList<Span>()
        val solos = ArrayList<Span>()
        for (d in 0..3) {
            val track = chart.tracks[DIFFICULTIES[d] + inst] ?: continue
            star += track.star
            solos += track.solos
            val base = BASES[d]
            noteEvents(track, res, res / 4, { base + if (it.lane == OPEN) 0 else it.lane }, { 100 }, add)
            val ticks = track.notes.map { it.tick }.distinct()
            val opens = track.notes.filter { it.lane == OPEN }.map { it.tick }.toSet()
            for ((first, last) in runs(ticks, opens)) {
                add(phraseEvent(first, d, 1, true), 2)
                add(phraseEvent(last + 1, d, 1, false), 1)
            }
            for ((first, last) in runs(ticks, track.taps)) {
                add(phraseEvent(first, d, 4, true), 2)
                add(phraseEvent(last, d, 4, false), 4)
            }
            val natural = Track(notes = track.notes).hopoTicks(threshold)
            for (tick in track.forced.sorted()) {
                val index = ticks.binarySearch(tick)
                val next = ticks.getOrNull(index + 1)
                val length = maxOf(1, minOf(res / 16, (next ?: Int.MAX_VALUE) - tick))
                val pitch = base + if (tick !in natural) 5 else 6
                on(add, tick, pitch)
                off(add, tick + length, pitch)
            }
        }
        spans(add, 116, star)
        spans(add, 103, solos)
    }

    private fun writeGhl(
        chart: Chart,
        res: Int,
        threshold: Int,
        add: (MidiEvent, Int) -> Unit
    ) {
        val star = ArrayList<Span>()
        val solos = ArrayList<Span>()
        for (d in 0..3) {
            val track = chart.tracks[DIFFICULTIES[d] + GHL] ?: continue
            star += track.star
            solos += track.solos
            val base = GHL_BASES[d]
            noteEvents(track, res, res / 4, { ghlPitch(base, it.lane) }, { 100 }, add)
            val ticks = track.notes.map { it.tick }.distinct()
            for ((first, last) in runs(ticks, track.taps)) {
                add(phraseEvent(first, d, 4, true), 2)
                add(phraseEvent(last, d, 4, false), 4)
            }
            val natural = Track(notes = track.notes).hopoTicks(threshold)
            for (tick in track.forced.sorted()) {
                val index = ticks.binarySearch(tick)
                val next = ticks.getOrNull(index + 1)
                val length = maxOf(1, minOf(res / 16, (next ?: Int.MAX_VALUE) - tick))
                val pitch = base + if (tick !in natural) 7 else 8
                on(add, tick, pitch)
                off(add, tick + length, pitch)
            }
        }
        spans(add, 116, star)
        spans(add, 103, solos)
    }

    private fun writeDrums(
        chart: Chart,
        mode: DrumMode,
        res: Int,
        raw: RawTrack?,
        add: (MidiEvent, Int) -> Unit
    ) {
        val star = ArrayList<Span>()
        val solos = ArrayList<Span>()
        var dynamics = false
        val tom = HashMap<Pair<Int, Int>, Boolean>()
        val seen = HashMap<Int, MutableSet<Int>>()
        for (d in 3 downTo 0) {
            val track = chart.tracks[DIFFICULTIES[d] + "Drums"] ?: continue
            star += track.star
            solos += track.solos
            val base = BASES[d]
            val usable = track.copy(notes = track.notes.filter { it.lane != KICK2 || d == 3 })
            noteEvents(
                usable, res, res / 8,
                { if (it.lane == KICK2) 95 else base + it.lane },
                {
                    when {
                        it.flags and ACCENT != 0 -> 127
                        it.flags and GHOST != 0 -> 1
                        else -> 100
                    }
                },
                add
            )
            if (usable.notes.any { it.flags and (ACCENT or GHOST) != 0 }) dynamics = true
            for (n in usable.notes) {
                if (n.lane in 2..4 && tom.putIfAbsent(n.tick to n.lane, n.flags and CYMBAL == 0) == null) {
                    seen.getOrPut(n.lane) { HashSet() }.add(n.tick)
                }
            }
        }
        if (mode == DrumMode.PRO) {
            for (lane in 2..4) {
                val ticks = seen[lane].orEmpty().sorted()
                val tomTicks = ticks.filter { tom[it to lane] == true }.toSet()
                for ((first, last) in runs(ticks, tomTicks)) {
                    on(add, first, 110 + lane - 2)
                    off(add, last + 1, 110 + lane - 2)
                }
            }
        }
        spans(add, 116, star)
        spans(add, 103, solos)
        val has = raw?.events.orEmpty().any { it.isText && String(it.data, Charsets.UTF_8).trim().equals(DYNAMICS, true) }
        if (dynamics && !has) add(midiText(0, DYNAMICS), 1)
    }
}