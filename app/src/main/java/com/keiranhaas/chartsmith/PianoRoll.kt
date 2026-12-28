package com.keiranhaas.chartsmith

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

private val BLACK_KEYS = setOf(1, 3, 6, 8, 10)
private val TRACK_COLORS = mapOf(
    "Vocals" to Color(0xFF4FC3F7),
    "Harmony1" to Color(0xFFFFB74D),
    "Harmony2" to Color(0xFF81C784),
    "Harmony3" to Color(0xFFBA68C8)
)

private class Frame(val width: Float, val height: Float, d: Float) {
    val keys = 44 * d
    val ruler = 14 * d
    val strip = 24 * d
    val perc = 28 * d
    val top = ruler + strip
    val bottom = height - perc
    val rows = ((bottom - top) / (26 * d)).toInt().coerceIn(4, VOCAL_HIGH - VOCAL_LOW + 1)
    val rowHeight = (bottom - top) / rows
    val cursorX = keys + (width - keys) * 0.25f
    val edge = 18 * d
    val slack = 6 * d

    fun topPitch(value: Int) = value.coerceIn(VOCAL_LOW + rows - 1, VOCAL_HIGH)
    fun rowTop(pitch: Int, topPitch: Int) = top + (topPitch - pitch) * rowHeight
    fun pitchAt(y: Float, topPitch: Int) = (topPitch - floor((y - top) / rowHeight).toInt()).coerceIn(VOCAL_LOW, VOCAL_HIGH)
}

private class Drag(val kind: Int, val note: Note?, val phrase: Span?, val tick: Int, val pitch: Int, val end: Int, val blocked: Boolean = false)

@Composable
fun PianoRoll(vm: EditorViewModel, modifier: Modifier) {
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val label = remember { TextStyle(color = Color(0xFF9AA3AD), fontSize = 10.sp) }
    val lyric = remember { TextStyle(color = Color(0xFF06121A), fontSize = 12.sp) }
    var drag by remember { mutableStateOf<Drag?>(null) }
    var area by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(vm.fitRequest, vm.instrument, area) {
        if (area.height > 0) vm.fitVocalRange(Frame(area.width.toFloat(), area.height.toFloat(), density).rows)
    }

    fun scale() = vm.zoom * density / vm.document.chart.resolution

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { area = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val f = Frame(size.width.toFloat(), size.height.toFloat(), density)
                    val k = scale()
                    val chart = vm.document.chart
                    val kind = vm.vocalKind
                    val track = vm.track
                    val topPitch = f.topPitch(vm.vTop)
                    val start = down.position
                    fun xOf(tick: Int) = f.cursorX + (tick - vm.cursor) * k
                    fun tickAt(x: Float) = vm.cursor + (x - f.cursorX) / k

                    var hitNote: Note? = null
                    var hitEdge = false
                    var hitPhrase: Span? = null
                    if (start.x >= f.keys) {
                        when {
                            start.y >= f.bottom -> hitNote = track.notes.filter { Vocals.isPercussion(it) }
                                .minByOrNull { kotlin.math.abs(xOf(it.tick) - start.x) }
                                ?.takeIf { kotlin.math.abs(xOf(it.tick) - start.x) < 14 * density }
                            start.y >= f.top -> for (n in track.notes) {
                                if (Vocals.isPercussion(n)) continue
                                val x0 = xOf(n.tick)
                                val x1 = xOf(n.tick + n.length)
                                val y0 = f.rowTop(n.lane, topPitch)
                                if (start.y in y0..y0 + f.rowHeight && start.x in (x0 - f.slack)..(x1 + f.slack)) {
                                    hitNote = n
                                    hitEdge = start.x > x1 - minOf(f.edge, (x1 - x0) * 0.4f)
                                    break
                                }
                            }
                            start.y >= f.ruler -> if (kind != 0) for (p in Vocals.phrases(track, kind)) {
                                val x0 = xOf(p.tick)
                                val x1 = xOf(p.tick + p.length)
                                if (start.x in x0..x1) {
                                    hitPhrase = p
                                    hitEdge = start.x > x1 - minOf(f.edge, (x1 - x0) * 0.4f)
                                    break
                                }
                            }
                        }
                    }

                    var moved = false
                    var finished = false
                    var panY = 0f
                    var last = start
                    while (!finished) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) {
                            drag = null
                            return@awaitEachGesture
                        }
                        if (!change.pressed) {
                            finished = true
                            continue
                        }
                        val pos = change.position
                        if (!moved && (pos - start).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (moved) {
                            change.consume()
                            val n = hitNote
                            val p = hitPhrase
                            when {
                                n != null && !Vocals.isPercussion(n) && hitEdge -> {
                                    val wanted = chart.snap(tickAt(pos.x), vm.snap)
                                    val limit = Vocals.nextTick(track, n)
                                    val end = if (limit != null) minOf(wanted, limit) else wanted
                                    drag = Drag(1, n, null, n.tick, n.lane, end, limit != null && wanted > limit)
                                }
                                n != null -> {
                                    val tick = chart.snap(n.tick + (pos.x - start.x) / k, vm.snap).coerceAtLeast(0)
                                    val pitch = if (Vocals.isPercussion(n)) n.lane
                                    else (n.lane - ((pos.y - start.y) / f.rowHeight).roundToInt()).coerceIn(VOCAL_LOW, VOCAL_HIGH)
                                    drag = Drag(0, n, null, tick, pitch, tick + n.length)
                                }
                                p != null && hitEdge -> drag = Drag(2, null, p, p.tick, 0, chart.snap(tickAt(pos.x), vm.snap))
                                else -> {
                                    vm.pause()
                                    vm.cursor = (vm.cursor - (pos.x - last.x) / k).coerceAtLeast(vm.minCursor)
                                    panY += pos.y - last.y
                                    val steps = (panY / f.rowHeight).toInt()
                                    if (steps != 0) {
                                        vm.vTop = f.topPitch(topPitch + steps)
                                        panY -= steps * f.rowHeight
                                    }
                                }
                            }
                        }
                        last = pos
                    }

                    val d = drag
                    drag = null
                    if (moved) {
                        if (d != null) when (d.kind) {
                            0 -> d.note?.let { vm.moveVocalNote(it, d.tick, d.pitch) }
                            1 -> d.note?.let {
                                vm.resizeVocalNote(it, d.end - it.tick)
                                if (d.blocked) vm.message = "Another note starts right after this one, so it can't be longer. Notes above or below the view are marked with triangles."
                            }
                            else -> d.phrase?.let { vm.resizeVocalPhrase(it, d.end) }
                        }
                        return@awaitEachGesture
                    }

                    val raw = tickAt(start.x)
                    val tick = chart.snap(raw, vm.snap).coerceAtLeast(0)
                    when {
                        start.x < f.keys -> if (start.y in f.top..f.bottom) vm.previewPitch(f.pitchAt(start.y, topPitch))
                        start.y < f.ruler -> {
                            vm.pause()
                            vm.cursor = raw.coerceAtLeast(vm.minCursor)
                        }
                        start.y < f.top -> {
                            val p = hitPhrase
                            if (p != null) vm.selectVocalPhrase(p) else vm.addVocalPhrase(tick)
                        }
                        start.y >= f.bottom -> {
                            val n = hitNote
                            if (n != null) vm.selectVocalNote(n) else vm.addVocalNote(tick, PERC_SHOWN)
                        }
                        else -> {
                            val n = hitNote
                            if (n != null) vm.selectVocalNote(n)
                            else vm.addVocalNote(tick, f.pitchAt(start.y, topPitch))
                        }
                    }
                }
            }
    ) {
        val f = Frame(size.width, size.height, density)
        val chart = vm.document.chart
        val track = vm.shownTrack
        val k = scale()
        val kind = vm.vocalKind
        val topPitch = f.topPitch(vm.vTop)
        val accent = TRACK_COLORS[vm.instrument] ?: Color(0xFF4FC3F7)
        val from = (vm.cursor - (f.cursorX - f.keys) / k).toInt() - 1
        val to = (vm.cursor + (size.width - f.cursorX) / k).toInt() + 1
        val current = drag

        fun x(tick: Int) = f.cursorX + (tick - vm.cursor) * k

        fun text(value: String, px: Float, py: Float) {
            if (px < f.keys || px > size.width - 20 * density) return
            drawText(measurer, value, Offset(px, py), label)
        }

        val guide = if (vm.instrument == "Vocals" || kind == 1) track.phrases
        else vm.document.chart.tracks["Harmony1"]?.phrases.orEmpty()

        drawRect(Color(0xFF0B0D0F))
        clipRect(f.keys, f.ruler, size.width, f.bottom) {
            for (row in 0 until f.rows) {
                val pitch = topPitch - row
                val y = f.top + row * f.rowHeight
                val black = pitch % 12 in BLACK_KEYS
                drawRect(if (black) Color(0xFF101317) else Color(0xFF15191D), Offset(f.keys, y), Size(size.width - f.keys, f.rowHeight))
                drawLine(
                    if (pitch % 12 == 0) Color(0xFF3A4149) else Color(0xFF1C2025),
                    Offset(f.keys, y + f.rowHeight), Offset(size.width, y + f.rowHeight), 1f
                )
            }

            val audible = vm.audibleStems
            if (audible.isNotEmpty()) {
                val column = 3 * density
                val mid = (f.top + f.bottom) / 2
                val half = (f.bottom - f.top) / 2
                fun peakAt(px: Float) =
                    (vm.audioSeconds((vm.cursor + (px - f.cursorX) / k).toDouble()) * PEAKS_PER_SECOND).toInt()
                var px = f.keys
                while (px < size.width) {
                    var peak = 0f
                    for (index in peakAt(px)..peakAt(px + column)) {
                        for (stem in audible) {
                            if (index >= 0 && index < stem.peaks.size) peak = maxOf(peak, stem.peaks[index])
                        }
                    }
                    if (peak > 0f) drawRect(Color(0x334FC3F7), Offset(px, mid - half * peak), Size(column, half * 2 * peak))
                    px += column
                }
            }

            guide.forEach {
                if (it.tick + it.length >= from && it.tick <= to) {
                    drawRect(Color(0x0DFFFFFF), Offset(x(it.tick), f.top), Size(it.length * k, f.bottom - f.top))
                }
            }

            val step = chart.resolution * 4f / vm.snap
            if (step * k > 6 * density) {
                var tick = (maxOf(from, 0) / step).toInt() * step
                while (tick <= to) {
                    drawLine(Color(0xFF1C2025), Offset(x(tick.toInt()), f.top), Offset(x(tick.toInt()), f.bottom), 1f)
                    tick += step
                }
            }
            for (beat in chart.beats(maxOf(from, 0), to)) {
                val major = beat.measure != null
                drawLine(
                    if (major) Color(0xFF8A929C) else Color(0xFF3A4149),
                    Offset(x(beat.tick), f.ruler), Offset(x(beat.tick), f.bottom), if (major) 2f else 1f
                )
            }

            for (n in track.notes) {
                if (Vocals.isPercussion(n) || n.tick > to || n.tick + n.length < from) continue
                val moving = current != null && current.note == n
                var tick = n.tick
                var pitch = n.lane
                var length = n.length
                if (moving && current != null) {
                    if (current.kind == 0) {
                        tick = current.tick
                        pitch = current.pitch
                    } else if (current.kind == 1) {
                        length = (current.end - n.tick).coerceAtLeast(Vocals.minLength(chart.resolution))
                    }
                    drawRoundRect(
                        accent.copy(alpha = 0.25f),
                        Offset(x(n.tick), f.rowTop(n.lane, topPitch) + 2 * density),
                        Size(n.length * k, f.rowHeight - 4 * density), CornerRadius(5 * density)
                    )
                }
                val left = x(tick)
                val width = maxOf(length * k, 4 * density)
                val topY = f.rowTop(pitch, topPitch) + 2 * density
                val height = f.rowHeight - 4 * density
                val corner = CornerRadius(5 * density)
                val talk = Vocals.isNonPitched(n)
                if (talk) {
                    drawRoundRect(accent.copy(alpha = 0.18f), Offset(left, topY), Size(width, height), corner)
                    drawRoundRect(accent, Offset(left, topY), Size(width, height), corner, style = Stroke(1.5f * density))
                } else {
                    drawRoundRect(accent, Offset(left, topY), Size(width, height), corner)
                }
                if (n.text.isNotEmpty() && width > 14 * density) {
                    val style = if (talk) lyric.copy(color = Color.White) else lyric
                    drawText(
                        measurer, n.text, Offset(left + 4 * density, topY + (height - 15 * density) / 2), style,
                        overflow = TextOverflow.Clip, softWrap = false, maxLines = 1,
                        size = Size(width - 6 * density, 16 * density)
                    )
                }
                if (n == vm.vNote) {
                    drawRoundRect(Color.White, Offset(left, topY), Size(width, height), corner, style = Stroke(2 * density))
                }
            }
        }

        clipRect(f.keys, f.top, size.width, f.bottom) {
            val lowPitch = topPitch - f.rows + 1
            val size6 = 6 * density
            for (n in track.notes) {
                if (Vocals.isPercussion(n) || n.tick > to || n.tick + n.length < from) continue
                val above = n.lane > topPitch
                val below = n.lane < lowPitch
                if (!above && !below) continue
                val px = x(n.tick).coerceAtLeast(f.keys + size6)
                val path = androidx.compose.ui.graphics.Path().apply {
                    if (above) {
                        moveTo(px, f.top + 2 * density)
                        lineTo(px - size6, f.top + 2 * density + size6 * 1.5f)
                        lineTo(px + size6, f.top + 2 * density + size6 * 1.5f)
                    } else {
                        moveTo(px, f.bottom - 2 * density)
                        lineTo(px - size6, f.bottom - 2 * density - size6 * 1.5f)
                        lineTo(px + size6, f.bottom - 2 * density - size6 * 1.5f)
                    }
                    close()
                }
                drawPath(path, accent)
            }
            if (current != null && current.kind == 1 && current.blocked && current.note != null) {
                val limit = Vocals.nextTick(track, current.note)
                if (limit != null) drawLine(Color(0xFFFF5252), Offset(x(limit), f.top), Offset(x(limit), f.bottom), 2 * density)
            }
        }

        clipRect(f.keys, f.top - f.strip, size.width, f.top) {
            drawRect(Color(0xFF12161A), Offset(f.keys, f.ruler), Size(size.width - f.keys, f.strip))
            guide.forEach {
                if (kind != 1 && it.tick + it.length >= from && it.tick <= to) {
                    drawRect(Color(0x22FFFFFF), Offset(x(it.tick), f.ruler + 3 * density), Size(it.length * k, f.strip - 6 * density))
                }
            }
            if (kind != 0) {
                for (p in Vocals.phrases(track, kind)) {
                    if (p.tick + p.length < from || p.tick > to) continue
                    var end = p.tick + p.length
                    if (current != null && current.phrase == p) end = maxOf(current.end, p.tick + 1)
                    val left = x(p.tick)
                    val width = maxOf((end - p.tick) * k, 4 * density)
                    val starred = kind == 1 && track.star.any { it.tick == p.tick }
                    val inset = 3 * density
                    drawRoundRect(
                        accent.copy(alpha = 0.55f), Offset(left, f.ruler + inset),
                        Size(width, f.strip - 2 * inset), CornerRadius(5 * density)
                    )
                    if (starred) drawText(measurer, "★", Offset(left + 4 * density, f.ruler + 4 * density), lyric)
                    if (p == vm.vPhrase) {
                        drawRoundRect(
                            Color.White, Offset(left, f.ruler + inset), Size(width, f.strip - 2 * inset),
                            CornerRadius(5 * density), style = Stroke(2 * density)
                        )
                    }
                }
            } else {
                text("Phrases come from Harmony 1", f.keys + 6 * density, f.ruler + 6 * density)
            }
        }

        clipRect(f.keys, f.ruler - 1f, size.width, f.ruler) {
            for (beat in chart.beats(maxOf(from, 0), to)) {
                if (beat.measure != null) text(beat.measure.toString(), x(beat.tick) + 3 * density, 0f)
            }
            vm.loop?.let {
                drawRect(Color(0xFF7CFF8A), Offset(x(it.first), 0f), Size((it.last - it.first) * k, 3 * density))
            }
        }

        drawRect(Color(0xFF12161A), Offset(0f, f.bottom), Size(size.width, f.perc))
        clipRect(f.keys, f.bottom, size.width, size.height) {
            for (n in track.notes) {
                if (!Vocals.isPercussion(n) || n.tick > to || n.tick < from) continue
                val px = if (current != null && current.note == n && current.kind == 0) x(current.tick) else x(n.tick)
                val cy = f.bottom + f.perc / 2
                val r = 7 * density
                val shown = n.lane == PERC_SHOWN
                val outline = if (n == vm.vNote) Color.White else accent
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(px, cy - r)
                    lineTo(px + r, cy)
                    lineTo(px, cy + r)
                    lineTo(px - r, cy)
                    close()
                }
                if (shown) drawPath(path, accent) else drawPath(path, outline, style = Stroke(1.5f * density))
                if (n == vm.vNote && shown) drawPath(path, Color.White, style = Stroke(2 * density))
            }
        }
        text("Percussion", f.keys + 6 * density, f.bottom + 2 * density)

        drawRect(Color(0xFF0B0D0F), Offset(0f, f.ruler), Size(f.keys, size.height - f.ruler))
        drawRect(Color(0xFF0B0D0F), Offset(0f, 0f), Size(f.keys, f.ruler))
        for (row in 0 until f.rows) {
            val pitch = topPitch - row
            val y = f.top + row * f.rowHeight
            val black = pitch % 12 in BLACK_KEYS
            drawRect(
                if (black) Color(0xFF2A2F36) else Color(0xFFD7DDE3),
                Offset(0f, y + 0.5f), Size(if (black) f.keys * 0.62f else f.keys, f.rowHeight - 1f)
            )
            if (pitch % 12 == 0) drawText(measurer, pitchName(pitch), Offset(f.keys - 26 * density, y + f.rowHeight / 2 - 7 * density), label.copy(color = Color(0xFF222222)))
        }
        drawLine(Color(0xFF3A4149), Offset(f.keys, f.ruler), Offset(f.keys, size.height), 1f)
        drawLine(Color.White, Offset(f.cursorX, f.ruler), Offset(f.cursorX, f.bottom), 2 * density)
    }
}