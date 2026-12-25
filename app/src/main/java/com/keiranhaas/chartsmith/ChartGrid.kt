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
private const val STRIKE = 0.85f

private fun laneOf(column: Int) = if (column == 0) OPEN else column - 1

@Composable
fun ChartGrid(vm: EditorViewModel, modifier: Modifier) {
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val label = remember { TextStyle(color = Color(0xFF9AA3AD), fontSize = 11.sp) }

    fun pxPerTick() = vm.zoom * density / vm.document.chart.resolution

    val scroll = rememberScrollableState { delta ->
        val old = vm.cursor
        vm.cursor = (old + delta / pxPerTick()).coerceAtLeast(0f)
        (vm.cursor - old) * pxPerTick()
    }

    Canvas(
        modifier
            .clipToBounds()
            .scrollable(scroll, Orientation.Vertical)
            .pointerInput(Unit) {
                fun handle(position: Offset, long: Boolean) {
                    val ruler = 48.dp.toPx()
                    val width = (size.width - ruler) / 6
                    val strike = size.height * STRIKE
                    val raw = vm.cursor + (strike - position.y) / pxPerTick()
                    val tick = vm.document.chart.snap(raw, vm.snap)
                    if (vm.selectMode) {
                        vm.select(tick)
                        return
                    }
                    if (position.x < ruler) return
                    val lane = laneOf(((position.x - ruler) / width).toInt().coerceIn(0, 5))
                    val hit = vm.track.notes.filter { it.lane == lane }
                        .minByOrNull { abs(it.tick - raw) }
                        ?.takeIf { abs(it.tick - raw) * pxPerTick() < 12.dp.toPx() }
                    when {
                        long && hit != null -> vm.sustain(lane, hit.tick)
                        long -> vm.sustain(lane, tick)
                        hit != null -> vm.removeNote(hit.tick, lane)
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
        val track = vm.track
        val ruler = 48.dp.toPx()
        val width = (size.width - ruler) / 6
        val strike = size.height * STRIKE
        val scale = pxPerTick()
        val noteHeight = 14.dp.toPx()
        val from = (vm.cursor - (size.height - strike) / scale).toInt() - 1
        val to = (vm.cursor + strike / scale).toInt() + 1

        fun y(tick: Int) = strike - (tick - vm.cursor) * scale
        fun left(lane: Int) = ruler + width * if (lane == OPEN) 0 else lane + 1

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

        for (column in 0..6) {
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
        listOf("Open", "G", "R", "Y", "B", "O").forEachIndexed { i, name ->
            text(name, ruler + i * width + 4.dp.toPx(), size.height - 18.dp.toPx())
        }

        val hopos = track.hopoTicks(vm.hopoThreshold)
        for (note in track.notes) {
            if (note.tick > to || note.tick + note.length < from) continue
            val open = note.lane == OPEN
            val color = if (open) openColor else laneColors[note.lane]
            val x = left(note.lane)
            val center = y(note.tick)
            val noteLeft = if (open) ruler + width else x + 3.dp.toPx()
            val noteWidth = if (open) width * 5 else width - 6.dp.toPx()
            if (note.length > 0) {
                val tail = 8.dp.toPx()
                drawRect(
                    color.copy(alpha = 0.55f),
                    Offset(x + width / 2 - tail / 2, y(note.tick + note.length)),
                    Size(tail, note.length * scale)
                )
            }
            val corner = CornerRadius(noteHeight / 2)
            val top = Offset(noteLeft, center - noteHeight / 2)
            drawRoundRect(color.copy(alpha = if (open) 0.7f else 1f), top, Size(noteWidth, noteHeight), corner)
            if (open) drawRoundRect(color, Offset(x + 3.dp.toPx(), top.y), Size(width - 6.dp.toPx(), noteHeight), corner)
            val dot = Offset(x + width / 2, center)
            if (note.tick in track.taps) drawCircle(Color.Black, noteHeight / 2.6f, dot)
            else if (note.tick in hopos) drawCircle(Color.White, noteHeight / 2.6f, dot)
            if (track.star.any { note.tick >= it.tick && note.tick < it.tick + maxOf(it.length, 1) }) {
                drawRoundRect(Color.Cyan, top, Size(noteWidth, noteHeight), corner, style = Stroke(2.dp.toPx()))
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