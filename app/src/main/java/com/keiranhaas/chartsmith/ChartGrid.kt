package com.keiranhaas.chartsmith

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

private val laneColors = listOf(
    Color(0xFF3DDC5A), Color(0xFFFF4B4B), Color(0xFFFFE14B), Color(0xFF4B8DFF), Color(0xFFFF9D2E)
)
private val openColor = Color(0xFFB26BFF)
private val ghlBlackColor = Color(0xFF2B2B2B)
private val ghlWhiteColor = Color(0xFFF2F2F2)
private val ghlHopoDot = Color(0xFF8F99A8)
private val ghlTapDot = Color(0xFF4B8DFF)
private val kickColor = Color(0xFFFF9D2E)
private val kick2Color = Color(0xFFFFC27A)
private val drumColors = listOf(kickColor, Color(0xFFFF4B4B), Color(0xFFFFE14B), Color(0xFF4B8DFF))
private const val STRIKE = 0.85f

private fun laneOf(column: Int) = if (column == 0) OPEN else column - 1
private fun drumColor(lane: Int, mode: DrumMode) = when (lane) {
    KICK2 -> kick2Color
    in 0..3 -> drumColors[lane]
    4 -> if (mode == DrumMode.FIVE) Color(0xFFFF9D2E) else Color(0xFF3DDC5A)
    else -> Color(0xFF3DDC5A)
}

@Composable
fun ChartGrid(vm: EditorViewModel, modifier: Modifier) {
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val label = remember { TextStyle(color = Color(0xFF9AA3AD), fontSize = 11.sp) }

    fun pxPerTick() = vm.zoom * density / vm.document.chart.resolution

    val scroll = rememberScrollableState { delta ->
        vm.pause()
        val old = vm.cursor
        vm.cursor = (old + delta / pxPerTick()).coerceAtLeast(vm.minCursor)
        (vm.cursor - old) * pxPerTick()
    }

    Canvas(
        modifier
            .clipToBounds()
            .scrollable(scroll, Orientation.Vertical)
            .pointerInput(Unit) {
                fun handle(position: Offset, long: Boolean) {
                    if (vm.reduce != null) return
                    val ruler = 48.dp.toPx()
                    val drums = vm.isDrums
                    val ghl = vm.isGhl
                    val cols = if (drums && vm.drumMode != DrumMode.FIVE) 5 else if (ghl) 4 else 6
                    val width = (size.width - ruler) / cols
                    val strike = size.height * STRIKE
                    val raw = vm.cursor + (strike - position.y) / pxPerTick()
                    val tick = vm.document.chart.snap(raw, vm.snap)
                    if (vm.syncMode) {
                        vm.syncBeat(raw)
                        return
                    }
                    if (vm.selectMode) {
                        vm.select(tick)
                        return
                    }
                    if (position.x < ruler) return
                    val column = ((position.x - ruler) / width).toInt().coerceIn(0, cols - 1)
                    if (ghl && column > 0) {
                        val fret = column - 1
                        val pool = if (long) ghlLanes(fret) else vm.ghlPlaced(fret)
                        val near = vm.track.notes.filter { it.lane in pool }
                            .minByOrNull { abs(it.tick - raw) }
                            ?.takeIf { abs(it.tick - raw) * pxPerTick() < 12.dp.toPx() }
                        when {
                            long -> vm.sustainColumn(fret, near?.tick ?: tick)
                            else -> vm.toggleLanes(near?.tick ?: tick, pool)
                        }
                        return
                    }
                    val lane = when {
                        !drums -> laneOf(column)
                        column == 0 && vm.twoKick && vm.difficulty == "Expert" -> KICK2
                        else -> column
                    }
                    val pool = if (drums && column == 0) setOf(0, KICK2) else setOf(lane)
                    val hit = vm.track.notes.filter { it.lane in pool }
                        .minByOrNull { abs(it.tick - raw) }
                        ?.takeIf { abs(it.tick - raw) * pxPerTick() < 12.dp.toPx() }
                    if (long && drums && vm.drumMode != DrumMode.FIVE) return
                    when {
                        long && hit != null -> vm.sustain(hit.lane, hit.tick)
                        long -> vm.sustain(lane, tick)
                        hit != null -> vm.removeNote(hit.tick, hit.lane)
                        else -> vm.toggleNote(tick, lane)
                    }
                }
                detectTapGestures(
                    onTap = { handle(it, false) },
                    onLongPress = { handle(it, true) }
                )
            }
    ) {
        val chart = vm.document.chart
        val track = vm.shownTrack
        val ruler = 48.dp.toPx()
        val drums = vm.isDrums
        val ghl = vm.isGhl
        val mode = vm.drumMode
        val cols = if (drums && mode != DrumMode.FIVE) 5 else if (ghl) 4 else 6
        val width = (size.width - ruler) / cols
        val strike = size.height * STRIKE
        val scale = pxPerTick()
        val noteHeight = 14.dp.toPx()
        val from = (vm.cursor - (size.height - strike) / scale).toInt() - 1
        val to = (vm.cursor + strike / scale).toInt() + 1

        fun y(tick: Int) = strike - (tick - vm.cursor) * scale
        fun left(lane: Int) = ruler + width * when {
            drums -> if (lane == KICK2) 0 else lane
            lane == OPEN -> 0
            ghl -> ghlColumn(lane) + 1
            else -> lane + 1
        }

        fun band(start: Int, end: Int, x: Float, w: Float, color: Color) {
            if (end < from || start > to) return
            drawRect(color, Offset(x, y(end)), Size(w, y(start) - y(end)))
        }

        fun text(value: String, x: Float, top: Float) {
            if (top < 0 || top > size.height - 16.dp.toPx() || x >= size.width - 24.dp.toPx()) return
            drawText(measurer, value, Offset(x, top), label)
        }

        drawRect(Color(0xFF0B0D0F))
        drawRect(Color(0xFF15121C), Offset(ruler, 0f), Size(width, size.height))
        track.solos.forEach {
            band(it.tick, it.tick + maxOf(it.length, 1), ruler, size.width - ruler, Color(0x224FC3F7))
        }
        track.star.forEach {
            band(it.tick, it.tick + maxOf(it.length, 1), ruler - 8.dp.toPx(), 6.dp.toPx(), Color.Cyan)
        }

        val audible = vm.audibleStems
        if (audible.isNotEmpty()) {
            val row = 2.dp.toPx()
            val center = ruler + width * (1 + cols) / 2f
            val half = width * (cols - 1) / 2f
            fun peakAt(position: Float) =
                (vm.audioSeconds((vm.cursor + (strike - position) / scale).toDouble()) * PEAKS_PER_SECOND).toInt()
            var top = 0f
            while (top < size.height) {
                var peak = 0f
                for (index in peakAt(top + row)..peakAt(top)) {
                    for (stem in audible) {
                        if (index >= 0 && index < stem.peaks.size) peak = maxOf(peak, stem.peaks[index])
                    }
                }
                if (peak > 0f) {
                    drawRect(Color(0x554FC3F7), Offset(center - half * peak, top), Size(half * 2 * peak, row))
                }
                top += row
            }
        }

        for (column in 0..cols) {
            val x = ruler + column * width
            drawLine(Color(0xFF2A2F36), Offset(x, 0f), Offset(x, size.height), 1f)
        }

        val step = chart.resolution * 4f / vm.snap
        if (step * scale > 5.dp.toPx()) {
            var tick = (maxOf(from, 0) / step).toInt() * step
            while (tick <= to) {
                val line = y(tick.toInt())
                drawLine(Color(0xFF1C2025), Offset(ruler, line), Offset(size.width, line), 1f)
                tick += step
            }
        }
        for (beat in chart.beats(maxOf(from, 0), to)) {
            val line = y(beat.tick)
            val major = beat.measure != null
            drawLine(
                if (major) Color(0xFF8A929C) else Color(0xFF3A4149),
                Offset(ruler, line), Offset(size.width, line), if (major) 2f else 1f
            )
            if (major) text(beat.measure.toString(), 4.dp.toPx(), line - 8.dp.toPx())
        }
        chart.labels().filter { it.first in from..to }.forEach {
            text(it.second, ruler + 4.dp.toPx(), y(it.first) - 16.dp.toPx())
        }
        val right = size.width - 52.dp.toPx()
        chart.tempos.filter { it.first in from..to }.forEach {
            val value = "%.1f".format(it.second)
            text(value, right, y(it.first) - 16.dp.toPx())
        }
        chart.signatureLabels().filter { it.first in from..to }.forEach {
            text(it.second, right, y(it.first) + 2.dp.toPx())
        }
        vm.loop?.let {
            band(it.first, it.last, size.width - 6.dp.toPx(), 6.dp.toPx(), Color(0xFF7CFF8A))
        }
        val names = when {
            ghl -> listOf("Open", "1", "2", "3")
            !drums -> listOf("Open", "G", "R", "Y", "B", "O")
            mode == DrumMode.FIVE -> listOf("Kick", "R", "Y", "B", "O", "G")
            else -> listOf("Kick", "R", "Y", "B", "G")
        }
        names.forEachIndexed { i, name ->
            text(name, ruler + i * width + 4.dp.toPx(), size.height - 18.dp.toPx())
        }

        val hopos = if (drums) emptySet() else track.hopoTicks(vm.hopoThreshold)
        val placed = if (ghl) track.notes.mapTo(HashSet()) { it.tick to it.lane } else emptySet()
        for (note in track.notes) {
            if (note.tick > to || note.tick + note.length < from) continue
            val open = if (drums) note.lane == 0 || note.lane == KICK2 else note.lane == OPEN
            val color = when {
                drums -> drumColor(note.lane, mode)
                open -> openColor
                ghl -> if (ghlBlack(note.lane)) ghlBlackColor else ghlWhiteColor
                else -> laneColors[note.lane]
            }
            val x = left(note.lane)
            val barre = ghl && !open && (note.tick to ghlPartner(note.lane)) in placed
            val lift = if (barre) (if (ghlBlack(note.lane)) 1f else -1f) * noteHeight * 0.5f else 0f
            val center = y(note.tick) + lift
            val noteLeft = if (open) ruler + width else x + 3.dp.toPx()
            val noteWidth = if (open) width * (cols - 1) else width - 6.dp.toPx()
            if (note.length > 0) {
                val tail = 8.dp.toPx()
                val shift = if (barre) (if (ghlBlack(note.lane)) -1f else 1f) * tail * 0.7f else 0f
                val tailColor = if (ghl && ghlBlack(note.lane)) Color(0xFF8A8A8A) else color
                drawRect(
                    tailColor.copy(alpha = 0.55f),
                    Offset(x + width / 2 - tail / 2 + shift, y(note.tick + note.length)),
                    Size(tail, note.length * scale)
                )
            }
            val ghost = note.flags and GHOST != 0
            val accent = note.flags and ACCENT != 0
            val height = noteHeight * if (ghost) 0.7f else if (accent) 1.3f else 1f
            val corner = CornerRadius(height / 2)
            val top = Offset(noteLeft, center - height / 2)
            val fade = if (ghost) 0.5f else 1f
            drawRoundRect(color.copy(alpha = (if (open) 0.7f else 1f) * fade), top, Size(noteWidth, height), corner)
            if (open) drawRoundRect(color, Offset(x + 3.dp.toPx(), top.y), Size(width - 6.dp.toPx(), height), corner)
            if (ghl && !open) {
                val rim = if (ghlBlack(note.lane)) Color.White else Color(0xFF6B7480)
                drawRoundRect(rim, top, Size(noteWidth, height), corner, style = Stroke(1.5.dp.toPx()))
            }
            if (note.flags and CYMBAL != 0) {
                val stripe = Offset(x + 6.dp.toPx(), center - 1.5.dp.toPx())
                drawRect(Color.White, stripe, Size(width - 12.dp.toPx(), 3.dp.toPx()))
            }
            if (accent) drawRoundRect(Color.White, top, Size(noteWidth, height), corner, style = Stroke(1.5.dp.toPx()))
            val dot = Offset(x + width / 2, center)
            if (note.tick in track.taps) drawCircle(if (ghl) ghlTapDot else Color.Black, noteHeight / 2.6f, dot)
            else if (note.tick in hopos) drawCircle(if (ghl) ghlHopoDot else Color.White, noteHeight / 2.6f, dot)
            if (track.star.any { note.tick >= it.tick && note.tick < it.tick + maxOf(it.length, 1) }) {
                drawRoundRect(Color.Cyan, top, Size(noteWidth, height), corner, style = Stroke(2.dp.toPx()))
            }
        }

        vm.reduce?.let { session ->
            for (note in session.result.removed[session.shown].orEmpty()) {
                if (note.tick > to || note.tick < from) continue
                val wideNote = if (drums) note.lane == 0 || note.lane == KICK2 else note.lane == OPEN
                val noteX = left(note.lane)
                val outlineLeft = if (wideNote) ruler + width else noteX + 3.dp.toPx()
                val outlineWidth = if (wideNote) width * (cols - 1) else width - 6.dp.toPx()
                drawRoundRect(
                    Color(0xFFFF5252), Offset(outlineLeft, y(note.tick) - noteHeight / 2),
                    Size(outlineWidth, noteHeight), CornerRadius(noteHeight / 2), style = Stroke(1.5.dp.toPx())
                )
            }
        }

        vm.selection?.let {
            val top = y(it.last) - noteHeight / 2
            val height = y(it.first) - y(it.last) + noteHeight
            drawRect(Color(0x33FFFFFF), Offset(ruler, top), Size(size.width - ruler, height))
        }
        drawLine(Color.White, Offset(0f, strike), Offset(size.width, strike), 2.dp.toPx())
    }
}