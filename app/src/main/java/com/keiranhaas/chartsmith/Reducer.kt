package com.keiranhaas.chartsmith

data class ReduceStat(val from: String, val before: Int, val after: Int, val replaced: Int)

class ReduceResult(
    val tracks: Map<String, Track>,
    val removed: Map<String, List<Note>>,
    val stats: Map<String, ReduceStat>
)

data class ReduceSession(
    val instrument: String,
    val source: String,
    val targets: List<String>,
    val result: ReduceResult,
    val shown: String
)

object Reducer {
    private val ORDER = listOf("Easy", "Medium", "Hard", "Expert")

    private const val GHL_LANE_B1 = 3

    private class FretRule(val gap: Double, val maxLane: Int, val chord: Int, val open: Boolean)
    private class DrumRule(val padGap: Double, val kickGap: Double, val maxPad: Int, val pads: Int, val ghosts: Boolean)

    private val FRET = mapOf(
        "Hard" to FretRule(0.33, 4, 3, true),
        "Medium" to FretRule(0.5, 3, 2, true),
        "Easy" to FretRule(0.75, 2, 1, false)
    )
    private class GhlRule(val gap: Double, val chord: Int, val open: Boolean, val black: Boolean)

    private val GHL_RULES = mapOf(
        "Hard" to GhlRule(0.33, 2, true, false),
        "Medium" to GhlRule(0.5, 1, true, false),
        "Easy" to GhlRule(0.75, 1, false, true)
    )

    private val DRUM = mapOf(
        "Hard" to DrumRule(0.33, 0.5, 5, 2, true),
        "Medium" to DrumRule(0.5, 0.75, 4, 2, false),
        "Easy" to DrumRule(0.75, 1.0, 3, 1, false)
    )

    fun targetsBelow(source: String) = ORDER.take(ORDER.indexOf(source).coerceAtLeast(0)).reversed()

    fun run(chart: Chart, instrument: String, source: String, targets: List<String>, mode: DrumMode): ReduceResult {
        val original = chart.tracks[source + instrument] ?: Track()
        val res = chart.resolution
        val drums = instrument == "Drums"
        val tracks = LinkedHashMap<String, Track>()
        val removed = LinkedHashMap<String, List<Note>>()
        val stats = LinkedHashMap<String, ReduceStat>()
        var current = original
        var from = source
        for (level in targetsBelow(source)) {
            if (level !in targets) continue
            val next = when {
                drums -> drumStep(current, level, mode, res)
                instrument == GHL -> ghlStep(current, level, res)
                else -> fretStep(current, level, res)
            }
            val kept = next.notes.mapTo(HashSet()) { it.tick }
            tracks[level] = next
            removed[level] = original.notes.filter { it.tick !in kept }
            stats[level] = ReduceStat(from, current.notes.size, next.notes.size, chart.tracks[level + instrument]?.notes?.size ?: 0)
            current = next
            from = level
        }
        return ReduceResult(tracks, removed, stats)
    }

    private fun strength(tick: Int, res: Int) = when {
        tick % res == 0 -> 3
        tick % (res / 2).coerceAtLeast(1) == 0 -> 2
        tick % (res / 4).coerceAtLeast(1) == 0 -> 1
        else -> 0
    }

    private fun thin(ticks: List<Int>, gap: Int, res: Int): Set<Int> {
        val kept = ArrayList<Int>()
        for (t in ticks) {
            val last = kept.lastOrNull()
            if (last == null || t - last >= gap) {
                kept += t
            } else if (strength(t, res) > strength(last, res)) {
                val before = kept.getOrNull(kept.size - 2)
                if (before == null || t - before >= gap) kept[kept.size - 1] = t
            }
        }
        return kept.toSet()
    }

    private fun capSustains(notes: List<Note>, res: Int, allow: Boolean): List<Note> {
        val ticks = notes.map { it.tick }.distinct().sorted()
        return notes.map { n ->
            if (n.length <= 0 || !allow) return@map n.copy(length = 0)
            val next = ticks.firstOrNull { it > n.tick }
            val length = if (next == null) n.length else minOf(n.length, next - n.tick)
            n.copy(length = if (length < res / 4) 0 else length)
        }
    }

    private fun fretStep(track: Track, level: String, res: Int): Track {
        val rule = FRET.getValue(level)
        fun lane(l: Int) = when (rule.maxLane) {
            4 -> l
            3 -> minOf(l, 3)
            else -> (l * 2 + 2) / 4
        }
        val mapped = HashMap<Int, List<Note>>()
        for ((tick, chord) in track.notes.groupBy { it.tick }) {
            val open = chord.filter { it.lane == OPEN }
            if (open.isNotEmpty()) {
                val length = open.maxOf { it.length }
                mapped[tick] = listOf(Note(tick, if (rule.open) OPEN else 0, length))
                continue
            }
            val merged = chord.groupBy { lane(it.lane) }
                .map { (l, list) -> Note(tick, l, list.maxOf { it.length }) }
                .sortedBy { it.lane }
            mapped[tick] = when {
                merged.size <= rule.chord -> merged
                rule.chord == 1 -> listOf(merged.last())
                rule.chord == 2 -> listOf(merged.first(), merged.last())
                else -> listOf(merged.first(), merged[merged.size / 2], merged.last()).distinctBy { it.lane }
            }
        }
        val keep = thin(mapped.keys.sorted(), (rule.gap * res * 0.95).toInt(), res).sorted()
        val notes = capSustains(keep.flatMap { mapped.getValue(it) }, res, true)
        return Track(notes = notes, star = track.star, solos = track.solos)
    }

    private fun ghlStep(track: Track, level: String, res: Int): Track {
        val rule = GHL_RULES.getValue(level)
        fun order(lane: Int) = ghlColumn(lane) * 2 + if (ghlBlack(lane)) 0 else 1
        val mapped = HashMap<Int, List<Note>>()
        for ((tick, chord) in track.notes.groupBy { it.tick }) {
            val open = chord.filter { it.lane == OPEN }
            if (open.isNotEmpty()) {
                mapped[tick] = listOf(Note(tick, if (rule.open) OPEN else GHL_LANE_B1, open.maxOf { it.length }))
                continue
            }
            val merged = chord.groupBy { if (rule.black) ghlLanes(ghlColumn(it.lane))[0] else it.lane }
                .map { (lane, list) -> Note(tick, lane, list.maxOf { it.length }) }
                .sortedBy { order(it.lane) }
            mapped[tick] = when {
                merged.size <= rule.chord -> merged
                rule.chord == 1 -> listOf(merged.last())
                else -> listOf(merged.first(), merged.last())
            }
        }
        val keep = thin(mapped.keys.sorted(), (rule.gap * res * 0.95).toInt(), res).sorted()
        val notes = capSustains(keep.flatMap { mapped.getValue(it) }, res, true)
        return Track(notes = notes, star = track.star, solos = track.solos)
    }

    private fun drumStep(track: Track, level: String, mode: DrumMode, res: Int): Track {
        val rule = DRUM.getValue(level)
        val kickTicks = track.notes.filter { it.lane == 0 || it.lane == KICK2 }.map { it.tick }.distinct().sorted()
        val padGroups = HashMap<Int, List<Note>>()
        val source = track.notes.filter { it.lane in 1..5 && (rule.ghosts || it.flags and GHOST == 0) }
        for ((tick, group) in source.groupBy { it.tick }) {
            val merged = group.map { it.copy(lane = minOf(it.lane, rule.maxPad)) }
                .groupBy { it.lane }.map { it.value.first() }
                .sortedBy { it.lane }
                .take(rule.pads)
            padGroups[tick] = merged.map {
                if (rule.ghosts) it else it.copy(flags = it.flags and (ACCENT or GHOST).inv())
            }
        }
        val keepKicks = thin(kickTicks, (rule.kickGap * res * 0.95).toInt(), res)
        val keepPads = thin(padGroups.keys.sorted(), (rule.padGap * res * 0.95).toInt(), res)
        val pads = capSustains(
            keepPads.sorted().flatMap { padGroups.getValue(it) },
            res,
            mode == DrumMode.FIVE && level == "Hard"
        )
        val notes = (keepKicks.map { Note(it, 0) } + pads).sortedWith(compareBy({ it.tick }, { it.lane }))
        return Track(
            notes = notes,
            star = track.star,
            solos = track.solos,
            other = track.other.filter { it.value.startsWith("S ") }
        )
    }
}