package com.keiranhaas.chartsmith

enum class Level { ERROR, WARNING, INFO }

data class Issue(val level: Level, val track: String?, val tick: Int, val text: String)

object Checker {
    fun run(chart: Chart, mode: DrumMode, hopo: Int, audioEnd: Double?): List<Issue> {
        val out = ArrayList<Issue>()
        val res = chart.resolution
        val sync = chart.sections["SyncTrack"].orEmpty()
        if (sync.none { it.key == "0" && it.value.startsWith("B ") }) {
            out += Issue(Level.WARNING, null, 0, "No tempo at the start. 120 BPM is assumed.")
        }
        if (sync.none { it.key == "0" && it.value.startsWith("TS") }) {
            out += Issue(Level.INFO, null, 0, "No time signature at the start. 4/4 is assumed.")
        }
        chart.tempos.forEach { (tick, bpm) ->
            if (bpm < 20 || bpm > 500) out += Issue(Level.WARNING, null, tick, "Unusual tempo of %.1f BPM.".format(bpm))
        }
        sync.filter { it.value.startsWith("B ") }.groupBy { it.key }.filter { it.value.size > 1 }.forEach {
            out += Issue(Level.WARNING, null, it.key.toIntOrNull() ?: 0, "Two tempo markers at the same tick.")
        }
        if (res != 192) out += Issue(Level.INFO, null, 0, "Resolution is $res. 192 is the usual value.")
        if (chart.tracks.values.all { it.notes.isEmpty() }) {
            out += Issue(Level.WARNING, null, 0, "The chart has no notes.")
        }

        for ((name, track) in chart.tracks) {
            if (name in VOCAL_KEYS) {
                vocalChecks(name, track, out)
                continue
            }
            val diff = DIFFICULTIES.firstOrNull { name.startsWith(it) } ?: continue
            val drums = name.removePrefix(diff) == "Drums"
            val ghl = name.removePrefix(diff) == GHL
            if (track.notes.isEmpty()) continue
            if (drums) drumChecks(name, diff, track, mode, out) else fretChecks(name, diff, track, res, ghl, out)
            commonChecks(chart, name, track, res, audioEnd, out)
        }

        val byInstrument = chart.tracks.filter { it.value.notes.isNotEmpty() }.keys.groupBy {
            val diff = DIFFICULTIES.firstOrNull { d -> it.startsWith(d) }
            if (diff == null) "" else it.removePrefix(diff)
        }
        for ((inst, names) in byInstrument) {
            if (inst.isEmpty()) continue
            val have = DIFFICULTIES.filter { (it + inst) in names }
            val highest = have.maxOfOrNull { DIFFICULTIES.indexOf(it) } ?: continue
            for (i in 0 until highest) {
                if (DIFFICULTIES[i] !in have) {
                    out += Issue(Level.INFO, null, 0, "No ${DIFFICULTIES[i]} chart for ${INSTRUMENTS[inst] ?: inst}.")
                }
            }
        }
        return out.sortedWith(compareBy({ it.level.ordinal }, { it.track.orEmpty() }, { it.tick }))
    }

    private fun vocalChecks(name: String, track: Track, out: MutableList<Issue>) {
        val label = VOCAL_LABELS.getValue(name)
        val pitched = track.notes.filter { !Vocals.isPercussion(it) }.sortedBy { it.tick }
        pitched.forEachIndexed { i, n ->
            val next = pitched.getOrNull(i + 1)
            if (n.lane !in VOCAL_LOW..VOCAL_HIGH) {
                out += Issue(Level.ERROR, name, n.tick, "$label note is outside the vocal range.")
            }
            if (next != null && next.tick < n.tick + n.length) {
                out += Issue(Level.ERROR, name, n.tick, "$label notes overlap.")
            }
        }
        val blank = pitched.filter { it.text.isEmpty() }
        if (blank.isNotEmpty()) {
            out += Issue(Level.WARNING, name, blank.first().tick, "${blank.size} $label notes have no lyric.")
        }
        val kind = phraseKind(name)
        if (kind == 1) {
            val outside = pitched.filter { n -> track.phrases.none { n.tick >= it.tick && n.tick < it.tick + it.length } }
            if (outside.isNotEmpty()) {
                out += Issue(Level.WARNING, name, outside.first().tick, "${outside.size} $label notes are outside any phrase.")
            }
            track.phrases.filter { p -> pitched.none { it.tick >= p.tick && it.tick < p.tick + p.length } }.forEach {
                out += Issue(Level.WARNING, name, it.tick, "$label phrase has no notes.")
            }
        }
    }

    private fun fretChecks(name: String, diff: String, track: Track, res: Int, ghl: Boolean, out: MutableList<Issue>) {
        val byLane = track.notes.groupBy { it.lane }
        for ((lane, list) in byLane) {
            val sorted = list.sortedBy { it.tick }
            sorted.forEachIndexed { i, n ->
                val next = sorted.getOrNull(i + 1)
                if (n.length > 0 && next != null && next.tick < n.tick + n.length) {
                    out += Issue(Level.ERROR, name, n.tick, "Sustain runs into the next ${laneName(lane, ghl)} note.")
                }
            }
        }
        for ((tick, chord) in track.notes.groupBy { it.tick }) {
            if (chord.size > 1 && chord.any { it.lane == OPEN }) {
                out += Issue(Level.ERROR, name, tick, "An open note shares its tick with other notes.")
            }
            if (diff == "Easy" && chord.size > 1) out += Issue(Level.INFO, name, tick, "Chord on Easy.")
        }
        val high = if (ghl) emptyList() else track.notes.filter {
            (diff == "Easy" && it.lane in 3..4) || (diff == "Medium" && it.lane == 4)
        }
        high.firstOrNull()?.let {
            val colors = if (diff == "Easy") "Blue and orange" else "Orange"
            out += Issue(Level.INFO, name, it.tick, "$colors notes on $diff (${high.size} in total).")
        }
        for (tick in track.taps) {
            if (track.notes.any { it.tick == tick && it.lane == OPEN }) {
                out += Issue(Level.INFO, name, tick, "Tap flag on an open note.")
            }
        }
    }

    private fun drumChecks(name: String, diff: String, track: Track, mode: DrumMode, out: MutableList<Issue>) {
        if (mode != DrumMode.FIVE) {
            track.notes.filter { it.lane == 5 }.forEach {
                out += Issue(Level.ERROR, name, it.tick, "Green lane-5 note, but the drums are not 5-lane.")
            }
        }
        if (mode != DrumMode.PRO) {
            track.notes.firstOrNull { it.flags and CYMBAL != 0 }?.let {
                out += Issue(Level.WARNING, name, it.tick, "Cymbal flags are ignored unless the drums are Pro.")
            }
        }
        if (diff != "Expert") {
            track.notes.filter { it.lane == KICK2 }.forEach {
                out += Issue(Level.WARNING, name, it.tick, "2x kick is only read on Expert.")
            }
        }
        track.notes.filter { it.flags and ACCENT != 0 && it.flags and GHOST != 0 }.forEach {
            out += Issue(Level.ERROR, name, it.tick, "A note is both accent and ghost.")
        }
        if (mode != DrumMode.FIVE) {
            track.notes.firstOrNull { it.length > 0 }?.let {
                out += Issue(Level.WARNING, name, it.tick, "Drum sustains only work in 5-lane.")
            }
        }
        for ((tick, group) in track.notes.groupBy { it.tick }) {
            if (group.count { it.lane in 1..5 } >= 4) {
                out += Issue(Level.WARNING, name, tick, "Four or more pads at the same time.")
            }
            if (group.any { it.lane == 0 } && group.any { it.lane == KICK2 }) {
                out += Issue(Level.ERROR, name, tick, "Kick and 2x kick on the same tick.")
            }
        }
    }

    private fun commonChecks(chart: Chart, name: String, track: Track, res: Int, audioEnd: Double?, out: MutableList<Issue>) {
        track.notes.firstOrNull { it.tick < 0 }?.let {
            out += Issue(Level.ERROR, name, 0, "A note sits before the start of the chart.")
        }
        track.notes.filter { it.length in 1 until res / 3 }.forEach {
            out += Issue(Level.WARNING, name, it.tick, "Very short sustain of ${it.length} ticks.")
        }
        val ticks = track.notes.map { it.tick }.distinct().sorted()
        ticks.zipWithNext().filter { it.second - it.first in 1 until res / 16 }.forEach {
            out += Issue(Level.WARNING, name, it.first, "Notes only ${it.second - it.first} ticks apart.")
        }
        val star = track.star.sortedBy { it.tick }
        star.forEachIndexed { i, s ->
            val end = s.tick + maxOf(s.length, 1)
            if (track.notes.none { it.tick >= s.tick && it.tick < end }) {
                out += Issue(Level.WARNING, name, s.tick, "Star power phrase with no notes in it.")
            }
            val next = star.getOrNull(i + 1)
            if (next != null && next.tick < end) out += Issue(Level.ERROR, name, next.tick, "Star power phrases overlap.")
        }
        val solos = track.solos.sortedBy { it.tick }
        solos.forEachIndexed { i, s ->
            if (track.notes.none { it.tick >= s.tick && it.tick <= s.tick + s.length }) {
                out += Issue(Level.WARNING, name, s.tick, "Solo with no notes in it.")
            }
            val next = solos.getOrNull(i + 1)
            if (next != null && next.tick < s.tick + s.length) out += Issue(Level.ERROR, name, next.tick, "Solos overlap.")
        }
        if (track.other.any { it.value == "E solo" }) {
            val tick = track.other.first { it.value == "E solo" }.key.toIntOrNull() ?: 0
            out += Issue(Level.WARNING, name, tick, "A solo starts here but never ends.")
        }
        if (audioEnd != null) {
            val late = ticks.firstOrNull { chart.seconds(it.toDouble()) > audioEnd + 1.0 }
            if (late != null) out += Issue(Level.WARNING, name, late, "Notes continue after the audio ends.")
        }
    }

    private fun laneName(lane: Int, ghl: Boolean) = if (ghl) when (lane) {
        OPEN -> "open"
        0 -> "white 1"
        1 -> "white 2"
        2 -> "white 3"
        3 -> "black 1"
        4 -> "black 2"
        else -> "black 3"
    } else when (lane) {
        OPEN -> "open"
        0 -> "green"
        1 -> "red"
        2 -> "yellow"
        3 -> "blue"
        else -> "orange"
    }
}