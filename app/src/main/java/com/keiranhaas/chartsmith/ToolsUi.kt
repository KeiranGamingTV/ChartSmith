package com.keiranhaas.chartsmith

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.max

@Composable
fun MoreMenu(vm: EditorViewModel, onInfo: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconBtn(AppIcons.More, "More options") { open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Song info…") }, {
                open = false
                onInfo()
            })
            if (!vm.isVocals) {
                DropdownMenuItem(
                    { Text(if (vm.preview) "Hide highway preview" else "Highway preview") },
                    {
                        open = false
                        vm.preview = !vm.preview
                    })
                DropdownMenuItem({ Text("Auto-reduce…") }, {
                    open = false
                    vm.toolDialog = "reduce"
                })
            }
            DropdownMenuItem({ Text("Check chart") }, {
                open = false
                vm.runCheck()
            })
            if (!vm.isVocals) {
                DropdownMenuItem({ Text("Stats and density") }, {
                    open = false
                    vm.toolDialog = "stats"
                })
            }
            HorizontalDivider()
            DropdownMenuItem({ Text("Restore original") }, {
                open = false
                vm.restoreOriginal()
            })
        }
    }
}

@Composable
fun ToolDialogs(vm: EditorViewModel) {
    when (vm.toolDialog) {
        "reduce" -> ReduceSetup(vm) { vm.toolDialog = null }
        "check" -> CheckDialog(vm) { vm.toolDialog = null }
        "stats" -> StatsDialog(vm) { vm.toolDialog = null }
        "lyric" -> LyricDialog(vm)
        "lyrics" -> LyricsDialog(vm)
        "vocalconvert" -> VocalConvertDialog(vm)
    }
}

@Composable
private fun ReduceSetup(vm: EditorViewModel, onClose: () -> Unit) {
    val sources = vm.reduceSources
    val name = INSTRUMENTS[vm.instrument] ?: vm.instrument
    if (sources.isEmpty()) {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Auto-reduce $name") },
            text = { Text("Chart a Medium, Hard or Expert $name part first. Auto-reduce builds the easier ones from it.") },
            confirmButton = { TextButton(onClose) { Text("OK") } }
        )
        return
    }
    var source by remember { mutableStateOf(sources.last()) }
    var picked by remember(source) { mutableStateOf(Reducer.targetsBelow(source).toSet()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Auto-reduce $name") },
        text = {
            Column {
                Text("Reduce from")
                Row {
                    sources.forEach { Toggle(it, source == it) { source = it } }
                }
                Text("Create", Modifier.padding(top = 8.dp))
                Row {
                    Reducer.targetsBelow(source).forEach { level ->
                        val exists = vm.hasNotes(level)
                        Toggle(level + if (exists) " (replaces)" else "", level in picked) {
                            picked = if (level in picked) picked - level else picked + level
                        }
                    }
                }
                Text(
                    "You will see the result and what gets removed before anything changes.",
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton({
                vm.startReduce(source, Reducer.targetsBelow(source).filter { it in picked })
                onClose()
            }, enabled = picked.isNotEmpty()) { Text("Preview") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } }
    )
}

@Composable
fun ReducePanel(vm: EditorViewModel) {
    val session = vm.reduce ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(
            "Previewing auto-reduce from ${session.source}. Red outlines are notes that would be removed.",
            style = MaterialTheme.typography.bodySmall
        )
        Row {
            session.result.tracks.keys.forEach { level -> Toggle(level, session.shown == level) { vm.showReduce(level) } }
        }
        session.result.stats[session.shown]?.let {
            val removed = it.before - it.after
            val extra = if (it.replaced > 0) " It replaces ${it.replaced} existing notes." else ""
            Text("From ${it.from}: ${it.before} to ${it.after} notes (-$removed).$extra", style = MaterialTheme.typography.bodySmall)
        }
        Row {
            Button({ vm.applyReduce() }) { Text("Apply") }
            TextButton({ vm.cancelReduce() }) { Text("Cancel") }
        }
    }
}

@Composable
private fun CheckDialog(vm: EditorViewModel, onClose: () -> Unit) {
    val issues = vm.issues.orEmpty()
    val chart = vm.document.chart
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            val errors = issues.count { it.level == Level.ERROR }
            val warnings = issues.count { it.level == Level.WARNING }
            Text(if (issues.isEmpty()) "No problems found" else "$errors errors, $warnings warnings")
        },
        text = {
            if (issues.isEmpty()) {
                Text("The checker found nothing wrong with any part of this chart.")
            } else {
                LazyColumn {
                    items(issues.take(250)) { issue ->
                        val mark = when (issue.level) {
                            Level.ERROR -> "✖" to Color(0xFFFF5252)
                            Level.WARNING -> "▲" to Color(0xFFFFC107)
                            Level.INFO -> "ℹ" to Color(0xFF4FC3F7)
                        }
                        val seconds = chart.seconds(issue.tick.toDouble()).coerceAtLeast(0.0)
                        val where = issue.track?.let { track ->
                            val diff = DIFFICULTIES.firstOrNull { track.startsWith(it) }.orEmpty()
                            val label = instrumentLabel(track.removePrefix(diff))
                            "${if (diff.isEmpty()) label else "$label $diff"}, " +
                                "%d:%05.2f".format((seconds / 60).toInt(), seconds % 60)
                        } ?: "Whole chart"
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.jumpTo(issue) }.padding(vertical = 6.dp)
                        ) {
                            Text(mark.first, Modifier.padding(end = 8.dp), color = mark.second)
                            Column {
                                Text(issue.text)
                                Text(where, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (issues.size > 250) item { Text("…and ${issues.size - 250} more.") }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
        dismissButton = { TextButton({ vm.runCheck() }) { Text("Check again") } }
    )
}

@Composable
private fun StatsDialog(vm: EditorViewModel, onClose: () -> Unit) {
    val chart = vm.document.chart
    val track = vm.track
    val drums = vm.isDrums
    val ghl = vm.isGhl
    val stats = remember(vm.document, vm.trackName) { Stats.of(chart, track, drums, vm.hopoThreshold, ghl) }
    val perSecond = remember(vm.document, vm.trackName) { Stats.perSecond(chart, track) }
    val name = "${INSTRUMENTS[vm.instrument] ?: vm.instrument} ${vm.difficulty}"
    fun time(seconds: Double) = "%d:%04.1f".format((seconds / 60).toInt(), seconds % 60)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (track.notes.isEmpty()) {
                    Text("This part has no notes yet.")
                } else {
                    val lines = buildList {
                        add("Notes" to "${stats.notes}")
                        add("Hits (chords count once)" to "${stats.hits}")
                        add("Chords" to "${stats.chords}")
                        add("Sustains" to "${stats.sustains}")
                        if (drums) {
                            add("Kicks" to "${stats.kicks}")
                            add("Cymbals / toms" to "${stats.cymbals} / ${stats.toms}")
                            add("Accents / ghosts" to "${stats.accents} / ${stats.ghosts}")
                        } else {
                            add("HOPOs / taps / opens" to "${stats.hopos} / ${stats.taps} / ${stats.opens}")
                            if (ghl) add("Barres (black + white)" to "${stats.barres}")
                        }
                        add("Star power / solos" to "${stats.star} / ${stats.solos}")
                        add("Chart length" to time(stats.seconds))
                        add("Average speed" to "%.1f hits/s".format(stats.average))
                        add("Fastest second" to "%.0f hits/s at %s".format(stats.peak, time(stats.peakAt)))
                    }
                    lines.forEach {
                        Row(Modifier.fillMaxWidth()) {
                            Text(it.first, Modifier.weight(1f))
                            Text(it.second)
                        }
                    }
                    Text("Notes per second (tap to jump)", Modifier.padding(top = 12.dp))
                    DensityChart(perSecond, vm.cursor, chart, onJump = { second ->
                        vm.pause()
                        vm.cursor = chart.tickAt(second).toFloat().coerceAtLeast(vm.minCursor)
                        onClose()
                    })
                    Text("All difficulties", Modifier.padding(top = 12.dp))
                    DIFFICULTIES.reversed().forEach { level ->
                        val other = chart.tracks[level + vm.instrument] ?: return@forEach
                        if (other.notes.isEmpty()) return@forEach
                        val s = Stats.of(chart, other, drums, vm.hopoThreshold, ghl)
                        Row(Modifier.fillMaxWidth()) {
                            Text(level, Modifier.weight(1f))
                            Text("${s.hits} hits, %.1f avg, %.0f peak".format(s.average, s.peak))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } }
    )
}

@Composable
private fun DensityChart(counts: IntArray, cursor: Float, chart: Chart, onJump: (Double) -> Unit) {
    val peak = max(counts.maxOrNull() ?: 1, 1)
    Canvas(
        Modifier.fillMaxWidth().height(80.dp).pointerInput(counts) {
            detectTapGestures { onJump(it.x / size.width * counts.size.toDouble()) }
        }
    ) {
        drawRect(Color(0x22888888))
        val bar = size.width / counts.size
        counts.forEachIndexed { i, count ->
            if (count == 0) return@forEachIndexed
            val share = count.toFloat() / peak
            val color = when {
                share > 0.8f -> Color(0xFFFF5252)
                share > 0.5f -> Color(0xFFFFC107)
                else -> Color(0xFF39B8FF)
            }
            val height = size.height * share
            drawRect(color, Offset(i * bar, size.height - height), Size(max(bar - 0.5f, 0.5f), height))
        }
        val at = chart.seconds(cursor.toDouble()).coerceIn(0.0, counts.size.toDouble()).toFloat()
        drawRect(Color.White, Offset(at / counts.size * size.width, 0f), Size(2f, size.height))
    }
}