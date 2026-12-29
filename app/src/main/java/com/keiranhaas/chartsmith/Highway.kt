package com.keiranhaas.chartsmith

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

object Lens {
    const val DEPTH = 3.2f

    fun scale(d: Float) = 1f / (1f + DEPTH * d)

    fun depthOf(scale: Float) = (1f / scale - 1f) / DEPTH

    fun offset(index: Int, count: Int) = (2f * index + 1f - count) / count
}

private class Star(val x: Float, val y: Float, val r: Float, val a: Float)

private val fretColors = listOf(
    Color(0xFF3DDC5A), Color(0xFFFF4B4B), Color(0xFFFFE14B), Color(0xFF4B8DFF), Color(0xFFFF9D2E)
)
private val ghlBlackGem = Color(0xFF262626)
private val ghlWhiteGem = Color(0xFFF2F2F2)
private val padColors = listOf(Color(0xFFFF4B4B), Color(0xFFFFE14B), Color(0xFF4B8DFF))
private val starTint = Color(0xFF7FE9FF)

private fun padColor(lane: Int, mode: DrumMode) = when {
    lane <= 3 -> padColors[lane - 1]
    lane == 4 -> if (mode == DrumMode.FIVE) Color(0xFFFF9D2E) else Color(0xFF3DDC5A)
    else -> Color(0xFF3DDC5A)
}

private fun lowerBound(notes: List<Note>, tick: Int): Int {
    var lo = 0
    var hi = notes.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (notes[mid].tick < tick) lo = mid + 1 else hi = mid
    }
    return lo
}

@Composable
fun Workspace(vm: EditorViewModel, wide: Boolean, modifier: Modifier) {
    when {
        vm.isVocals -> PianoRoll(vm, modifier)
        !vm.preview -> ChartGrid(vm, modifier)
        wide -> Row(modifier) {
            ChartGrid(vm, Modifier.weight(1f).fillMaxHeight())
            Highway(vm, Modifier.weight(1f).fillMaxHeight())
        }
        else -> Highway(vm, modifier)
    }
}

@Composable
fun Highway(vm: EditorViewModel, modifier: Modifier) {
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val stars = remember {
        val random = Random(7)
        List(90) { Star(random.nextFloat(), random.nextFloat(), 0.5f + random.nextFloat() * 1.5f, 0.25f + random.nextFloat() * 0.6f) }
    }
    val chart = vm.document.chart
    val track = vm.track
    val maxLength = remember(track) { track.notes.maxOfOrNull { it.length } ?: 0 }
    val sections = remember(chart) { chart.labels() }
    val hopos = remember(track, vm.isDrums, vm.hopoThreshold) {
        if (vm.isDrums) emptySet() else track.hopoTicks(vm.hopoThreshold)
    }
    val end = vm.endTick
    val heat = remember(track, end) { Stats.density(track, 120, end) }
    val title = remember(vm.instrument, vm.difficulty) {
        "${INSTRUMENTS[vm.instrument] ?: vm.instrument} - ${vm.difficulty}"
    }
    val titleStyle = remember { TextStyle(color = Color(0xFF7CFF8A), fontSize = 18.sp) }
    val clockStyle = remember { TextStyle(color = Color.White, fontSize = 18.sp) }
    val labelStyle = remember { TextStyle(color = Color(0xFFDDE6F2), fontSize = 11.sp) }

    Canvas(
        modifier
            .clipToBounds()
            .pointerInput(Unit) {
                detectTapGestures { if (vm.playing) vm.pause() else vm.play() }
            }
    ) {
        val w = size.width
        val h = size.height
        val dp = density
        val showLabels = w / dp >= 560f
        val margin = (if (showLabels) 150f else 30f) * dp
        val area = w - margin
        val cx = area / 2f
        val strikeY = h * 0.82f
        val vanishY = h * 0.06f
        val half = min(area * 0.42f, h * 0.5f)
        val window = 1.5f / vm.highwaySpeed
        val nowT = chart.seconds(vm.cursor.toDouble())
        val drums = vm.isDrums
        val ghl = vm.isGhl
        val mode = vm.drumMode
        val lanes = if (drums) (if (mode == DrumMode.FIVE) 5 else 4) else if (ghl) 3 else 5
        val bottomScale = (h - vanishY) / (strikeY - vanishY)
        val dMin = Lens.depthOf(bottomScale)

        fun sc(d: Float) = Lens.scale(d)
        fun yOf(d: Float) = vanishY + (strikeY - vanishY) * sc(d)
        fun xOf(offset: Float, d: Float) = cx + offset * half * sc(d)
        fun dOf(tick: Int) = ((chart.seconds(tick.toDouble()) - nowT) / window).toFloat()
        fun laneOffset(note: Note) =
            Lens.offset(if (drums) note.lane - 1 else if (ghl) ghlColumn(note.lane) else note.lane, lanes)

        drawRect(Brush.verticalGradient(listOf(Color(0xFF050B1F), Color(0xFF0B2A5B), Color(0xFF1A5C9E))))
        drawCircle(
            Brush.radialGradient(listOf(Color(0x66BFE6FF), Color.Transparent), Offset(area * 0.12f, h * 0.45f), 70f * dp),
            70f * dp, Offset(area * 0.12f, h * 0.45f)
        )
        drawCircle(
            Brush.radialGradient(listOf(Color(0x55FFE9B0), Color.Transparent), Offset(area * 0.2f, h * 0.78f), 55f * dp),
            55f * dp, Offset(area * 0.2f, h * 0.78f)
        )
        stars.forEach { drawCircle(Color.White.copy(alpha = it.a), it.r * dp, Offset(it.x * area, it.y * h)) }

        val road = Path().apply {
            moveTo(xOf(-1f, dMin), yOf(dMin))
            lineTo(xOf(-1f, 1f), yOf(1f))
            lineTo(xOf(1f, 1f), yOf(1f))
            lineTo(xOf(1f, dMin), yOf(dMin))
            close()
        }
        drawPath(road, Brush.verticalGradient(listOf(Color(0xFF0B1226), Color.Black), yOf(1f), h))

        val inStar = track.star.any { vm.cursor >= it.tick && vm.cursor < it.tick + max(it.length, 1) }
        val edge = if (inStar) starTint else Color.White
        for (side in listOf(-1f, 1f)) {
            drawLine(edge, Offset(xOf(side, dMin), yOf(dMin)), Offset(xOf(side, 1f), yOf(1f)), 3f * dp)
        }
        for (i in 1 until lanes) {
            val o = -1f + 2f * i / lanes
            drawLine(
                Color(0x66FFFFFF), Offset(xOf(o, dMin), yOf(dMin)), Offset(xOf(o, 1f), yOf(1f)), 1f * dp
            )
        }

        val fromTick = max(0, chart.tickAt(nowT + dMin * window).toInt())
        val toTick = chart.tickAt(nowT + window).toInt() + 1
        for (beat in chart.beats(fromTick, toTick)) {
            val d = dOf(beat.tick)
            if (d < dMin || d > 1f) continue
            val major = beat.measure != null
            drawLine(
                Color.White.copy(alpha = if (major) 0.7f else 0.28f),
                Offset(xOf(-1f, d), yOf(d)), Offset(xOf(1f, d), yOf(d)),
                (if (major) 2f else 1f) * dp * max(sc(d), 0.5f)
            )
        }

        fun laneWidth(d: Float) = 2f * half / lanes * sc(d)

        fun oval(x: Float, y: Float, width: Float, height: Float, color: Color, rim: Color?, rimWidth: Float) {
            drawOval(color, Offset(x - width / 2, y - height / 2), Size(width, height))
            if (rim != null) {
                drawOval(rim, Offset(x - width / 2, y - height / 2), Size(width, height), style = Stroke(rimWidth))
            }
        }

        for (i in 0 until lanes) {
            val o = Lens.offset(i, lanes)
            val color = if (drums) padColor(i + 1, mode) else if (ghl) ghlWhiteGem else fretColors[i]
            val lw = laneWidth(0f)
            drawOval(
                color, Offset(xOf(o, 0f) - lw * 0.42f, strikeY - lw * 0.15f), Size(lw * 0.84f, lw * 0.3f),
                style = Stroke(3f * dp)
            )
        }
        if (drums) {
            drawRoundRect(
                Color(0xFFFF9D2E), Offset(xOf(-1f, 0f), strikeY - 3f * dp), Size(2f * half, 6f * dp),
                CornerRadius(3f * dp), alpha = 0.8f
            )
        }

        val first = lowerBound(track.notes, fromTick - maxLength)
        val visible = ArrayList<Note>()
        for (i in first until track.notes.size) {
            val note = track.notes[i]
            if (note.tick > toTick) break
            visible += note
        }
        val playing = vm.playing
        val placed = if (ghl) track.notes.mapTo(HashSet()) { it.tick to it.lane } else emptySet()

        fun paired(note: Note) = ghl && note.lane != OPEN && (note.tick to ghlPartner(note.lane)) in placed

        fun starred(tick: Int) = track.star.any { tick >= it.tick && tick < it.tick + max(it.length, 1) }

        fun tail(note: Note, color: Color) {
            if (note.length <= 0 || note.lane == OPEN || (drums && note.lane == 0)) return
            val d0 = max(dOf(note.tick), 0f)
            val d1 = min(dOf(note.tick + note.length), 1f)
            if (d1 <= d0 || d1 < 0f) return
            val o = laneOffset(note) + if (paired(note)) (if (ghlBlack(note.lane)) -0.25f else 0.25f) / lanes else 0f
            val w0 = laneWidth(d0) * 0.1f
            val w1 = laneWidth(d1) * 0.1f
            val path = Path().apply {
                moveTo(xOf(o, d0) - w0, yOf(d0))
                lineTo(xOf(o, d1) - w1, yOf(d1))
                lineTo(xOf(o, d1) + w1, yOf(d1))
                lineTo(xOf(o, d0) + w0, yOf(d0))
                close()
            }
            drawPath(path, color.copy(alpha = 0.85f))
        }

        fun body(note: Note) {
            val d = dOf(note.tick)
            if (d < dMin || d > 1f || (playing && d < 0f)) return
            val fade = if (d > 0.9f) ((1f - d) / 0.1f).coerceIn(0f, 1f) else 1f
            val y = yOf(d)
            val star = starred(note.tick)
            val base = base(note, drums, mode, ghl)
            val color = (if (star) lerp(base, starTint, 0.55f) else base).copy(alpha = fade)
            val rim = Color.White.copy(alpha = fade)
            val lw = laneWidth(d)
            if (note.lane == OPEN || (drums && (note.lane == 0 || note.lane == KICK2))) {
                val width = 2f * half * sc(d) * 0.96f
                val height = max(lw * if (note.lane == OPEN) 0.3f else 0.22f, 2f * dp)
                drawRoundRect(
                    color, Offset(xOf(0f, d) - width / 2, y - height / 2), Size(width, height),
                    CornerRadius(height / 2)
                )
                drawRoundRect(
                    rim, Offset(xOf(0f, d) - width / 2, y - height / 2), Size(width, height),
                    CornerRadius(height / 2), style = Stroke(1.5f * dp)
                )
                return
            }
            val x = xOf(laneOffset(note), d)
            val cymbal = note.flags and CYMBAL != 0
            val ghost = note.flags and GHOST != 0
            val accent = note.flags and ACCENT != 0
            var width = lw * if (cymbal) 0.98f else 0.8f
            var height = width * if (cymbal) 0.26f else 0.36f
            if (accent) {
                width *= 1.12f
                height *= 1.12f
            }
            if (ghost) {
                width *= 0.7f
                height *= 0.7f
            }
            val alpha = if (ghost) 0.55f else 1f
            val lift = if (paired(note)) (if (ghlBlack(note.lane)) 1f else -1f) * height * 0.55f else 0f
            val gy = y + lift
            val gemRim = if (ghl && !ghlBlack(note.lane)) Color(0xFF6B7480).copy(alpha = fade) else rim
            oval(x, gy, width, height, color.copy(alpha = color.alpha * alpha), gemRim.copy(alpha = gemRim.alpha * alpha), 2f * dp * max(sc(d), 0.6f))
            if (cymbal) {
                drawLine(rim, Offset(x - width * 0.3f, y), Offset(x + width * 0.3f, y), 1.5f * dp)
            }
            if (!drums) {
                val hopo = note.tick in hopos
                val tap = note.tick in track.taps
                val tapColor = if (ghl) Color(0xFF4B8DFF) else Color.Black
                val hopoColor = if (ghl) Color(0xFF8F99A8) else Color.White
                if (tap) oval(x, gy, width * 0.5f, height * 0.5f, tapColor.copy(alpha = fade), null, 0f)
                else if (hopo) oval(x, gy, width * 0.5f, height * 0.5f, hopoColor.copy(alpha = fade), null, 0f)
            }
        }

        for (note in visible.asReversed()) tail(note, base(note, drums, mode, ghl))
        if (drums) {
            for (note in visible.asReversed()) if (note.lane == 0 || note.lane == KICK2) body(note)
            for (note in visible.asReversed()) if (note.lane in 1..5) body(note)
        } else {
            for (note in visible.asReversed()) body(note)
        }

        if (playing) {
            for (note in visible) {
                val age = (nowT - chart.seconds(note.tick.toDouble())).toFloat()
                if (age < 0f || age > 0.14f) continue
                val glow = 1f - age / 0.14f
                if (note.lane == OPEN || (drums && (note.lane == 0 || note.lane == KICK2))) {
                    drawRoundRect(
                        Color(0xFFFFD27F).copy(alpha = 0.6f * glow), Offset(xOf(-1f, 0f), strikeY - 8f * dp),
                        Size(2f * half, 16f * dp), CornerRadius(8f * dp)
                    )
                } else {
                    val lw = laneWidth(0f)
                    val x = xOf(laneOffset(note), 0f)
                    val color = base(note, drums, mode, ghl)
                    drawOval(
                        color.copy(alpha = 0.85f * glow), Offset(x - lw * 0.6f, strikeY - lw * 0.28f), Size(lw * 1.2f, lw * 0.56f)
                    )
                    drawOval(
                        Color.White.copy(alpha = 0.8f * glow), Offset(x - lw * 0.3f, strikeY - lw * 0.12f), Size(lw * 0.6f, lw * 0.24f)
                    )
                }
            }
        }

        val barWidth = 10f * dp
        val barX = w - 16f * dp
        val barTop = 12f * dp
        val barBottom = h - 12f * dp
        val barHeight = barBottom - barTop
        drawRect(Color(0x44FFFFFF), Offset(barX, barTop), Size(barWidth, barHeight))
        val peak = heat.maxOrNull() ?: 0f
        if (peak > 0f) {
            val slice = barHeight / heat.size
            heat.forEachIndexed { i, value ->
                if (value > 0f) {
                    drawRect(
                        Color(0xFF39B8FF), Offset(barX, barBottom - (i + 1) * slice),
                        Size(barWidth * (value / peak), slice + 0.5f)
                    )
                }
            }
        }
        val span = max(end, 1).toFloat()
        if (showLabels) {
            var lastY = Float.MAX_VALUE
            for ((tick, name) in sections.sortedByDescending { it.first }) {
                val y = barBottom - tick / span * barHeight
                if (lastY - y < 14f * dp) continue
                lastY = y
                val text = measurer.measure(name, labelStyle)
                drawText(text, topLeft = Offset(barX - 18f * dp - text.size.width, y - text.size.height / 2f))
                drawCircle(Color.White, 3.5f * dp, Offset(barX - 8f * dp, y))
            }
        }
        val markY = barBottom - (vm.cursor / span).coerceIn(0f, 1f) * barHeight
        drawLine(Color(0xFFFFE14B), Offset(barX - 5f * dp, markY), Offset(barX + barWidth + 5f * dp, markY), 2f * dp)

        drawText(measurer.measure(title, titleStyle), topLeft = Offset(12f * dp, 8f * dp))
        val seconds = max(0.0, vm.audioSeconds(vm.cursor.toDouble()))
        val clock = "%02d:%02d.%02d".format(
            (seconds / 60).toInt(), (seconds % 60).toInt(), ((seconds * 100) % 100).toInt()
        )
        val clockText = measurer.measure(clock, clockStyle)
        drawText(clockText, topLeft = Offset(area - clockText.size.width - 12f * dp, 8f * dp))
    }
}

private fun base(note: Note, drums: Boolean, mode: DrumMode, ghl: Boolean): Color = when {
    drums && note.lane == 0 -> Color(0xFFFF9D2E)
    drums && note.lane == KICK2 -> Color(0xFFFFC27A)
    drums -> padColor(note.lane, mode)
    note.lane == OPEN -> Color(0xFFB26BFF)
    ghl -> if (ghlBlack(note.lane)) ghlBlackGem else ghlWhiteGem
    else -> fretColors[note.lane]
}