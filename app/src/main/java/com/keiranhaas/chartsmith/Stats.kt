package com.keiranhaas.chartsmith

import kotlin.math.ceil

data class TrackStats(
    val notes: Int,
    val hits: Int,
    val chords: Int,
    val sustains: Int,
    val hopos: Int,
    val taps: Int,
    val opens: Int,
    val star: Int,
    val solos: Int,
    val seconds: Double,
    val average: Double,
    val peak: Double,
    val peakAt: Double,
    val kicks: Int,
    val cymbals: Int,
    val toms: Int,
    val accents: Int,
    val ghosts: Int,
    val barres: Int = 0
)

object Stats {
    fun of(chart: Chart, track: Track, drums: Boolean, hopoThreshold: Int, ghl: Boolean = false): TrackStats {
        val ticks = track.notes.map { it.tick }.distinct()
        val times = ticks.map { chart.seconds(it.toDouble()) }
        val span = if (times.size > 1) times.last() - times.first() else 0.0
        var peak = 0
        var peakAt = 0.0
        var low = 0
        for (high in times.indices) {
            while (times[high] - times[low] > 1.0) low++
            if (high - low + 1 > peak) {
                peak = high - low + 1
                peakAt = times[low]
            }
        }
        val groups = track.notes.groupBy { it.tick }
        return TrackStats(
            notes = track.notes.size,
            hits = ticks.size,
            chords = groups.count { it.value.size > 1 },
            sustains = track.notes.count { it.length > 0 },
            hopos = if (drums) 0 else track.hopoTicks(hopoThreshold).size,
            taps = track.taps.size,
            opens = track.notes.count { it.lane == OPEN },
            star = track.star.size,
            solos = track.solos.size,
            seconds = span,
            average = if (span > 0) ticks.size / span else 0.0,
            peak = peak.toDouble(),
            peakAt = peakAt,
            kicks = if (drums) track.notes.count { it.lane == 0 || it.lane == KICK2 } else 0,
            cymbals = track.notes.count { it.flags and CYMBAL != 0 },
            toms = if (drums) track.notes.count { it.lane in 2..4 && it.flags and CYMBAL == 0 } else 0,
            accents = track.notes.count { it.flags and ACCENT != 0 },
            ghosts = track.notes.count { it.flags and GHOST != 0 },
            barres = if (ghl) groups.count { (_, g) ->
                val lanes = g.map { it.lane }.toSet()
                (0..2).any { c -> ghlLanes(c).all { it in lanes } }
            } else 0
        )
    }

    fun perSecond(chart: Chart, track: Track): IntArray {
        val times = track.notes.map { it.tick }.distinct().map { chart.seconds(it.toDouble()) }
        val size = (ceil(times.maxOrNull() ?: 0.0).toInt() + 1).coerceAtLeast(1)
        val result = IntArray(size)
        times.forEach { result[it.toInt().coerceIn(0, size - 1)]++ }
        return result
    }

    fun density(track: Track, buckets: Int, endTick: Int): FloatArray {
        val result = FloatArray(buckets)
        if (endTick <= 0) return result
        track.notes.map { it.tick }.distinct().forEach {
            val i = (it.toLong() * buckets / endTick).toInt()
            if (i in 0 until buckets) result[i]++
        }
        return result
    }
}