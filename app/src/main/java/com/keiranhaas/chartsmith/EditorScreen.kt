package com.keiranhaas.chartsmith

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView

@Composable
fun EditorScreen(vm: EditorViewModel) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(vm.document, vm.recovery) {
        delay(1500)
        vm.autosave()
    }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        vm.pause()
        vm.autosave()
    }

    LaunchedEffect(
        vm.document, vm.trackName, vm.metronome, vm.noteClicks,
        vm.muted, vm.soloed, vm.stems, vm.loop, vm.tonePreview
    ) {
        vm.updateAudio()
    }
    LaunchedEffect(vm.playing) {
        while (vm.playing) {
            withFrameNanos { }
            vm.follow()
        }
    }
    val view = LocalView.current
    DisposableEffect(vm.playing) {
        view.keepScreenOn = vm.playing
        onDispose { view.keepScreenOn = false }
    }

    fun back() {
        if (vm.dirty) leaving = true else vm.close()
    }
    BackHandler { back() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        Column {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Tool("Back") { back() }
                Tool("Save", vm.dirty) { vm.save() }
                Tool("Undo", vm.canUndo) { vm.undo() }
                Tool("Redo", vm.canRedo) { vm.redo() }
                Tool("Info") { showInfo = true }
                Tool("Original") { vm.restoreOriginal() }
                Text(
                    (if (vm.dirty) "• " else "") + vm.document.meta["Name"].orEmpty().ifEmpty { vm.song?.name.orEmpty() },
                    Modifier.padding(horizontal = 8.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (wide) {
                Row(Modifier.weight(1f)) {
                    Column(Modifier.width(240.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        Controls(vm)
                        ReducePanel(vm)
                        Transport(vm)
                    }
                    Column(Modifier.weight(1f)) {
                        Workspace(vm, true, Modifier.weight(1f).fillMaxWidth())
                        Position(vm)
                    }
                }
            } else {
                Controls(vm)
                ReducePanel(vm)
                Workspace(vm, false, Modifier.weight(1f).fillMaxWidth())
                Position(vm)
                Transport(vm)
            }
        }
    }

    if (showInfo) InfoDialog(vm) { showInfo = false }

    ToolDialogs(vm)

    if (vm.recovery != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Restore unsaved changes?") },
            text = { Text("ChartSmith autosaved edits to this song that were never saved.") },
            confirmButton = { TextButton({ vm.recover(true) }) { Text("Restore") } },
            dismissButton = { TextButton({ vm.recover(false) }) { Text("Discard") } }
        )
    }

    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text("Unsaved changes") },
            confirmButton = {
                TextButton({
                    leaving = false
                    vm.save { vm.close() }
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton({ leaving = false }) { Text("Cancel") }
                    TextButton({
                        leaving = false
                        vm.discard()
                    }) { Text("Discard") }
                }
            }
        )
    }
}

@Composable
fun Tool(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(label)
    }
}

@Composable
fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    if (on) FilledTonalButton(onClick, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
    else Tool(label, true, onClick)
}

@Composable
fun <T> Picker(value: T, options: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        Tool("${label(value)} ▾") { open = true }
        DropdownMenu(open, { open = false }) {
            options.forEach { option ->
                DropdownMenuItem({ Text(label(option)) }, {
                    onPick(option)
                    open = false
                })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(vm: EditorViewModel) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Picker(vm.instrument, INSTRUMENTS.keys.toList() + VOCAL_KEYS, { instrumentLabel(it) }) {
            vm.chooseInstrument(it)
        }
        if (vm.isVocals) {
            Picker(vm.snap, SNAPS, { "1/$it" }) { vm.snap = it }
            Tool("Zoom −", vm.zoom > 32f) { vm.zoom /= 1.33f }
            Tool("Zoom +", vm.zoom < 400f) { vm.zoom *= 1.33f }
            MoreMenu(vm)
            VocalControls(vm)
            return@FlowRow
        }
        Picker(vm.difficulty, DIFFICULTIES, { it }) {
            vm.difficulty = it
            vm.clearSelection()
        }
        Picker(vm.snap, SNAPS, { "1/$it" }) { vm.snap = it }
        Toggle("Place", !vm.selectMode && !vm.syncMode) {
            vm.selectMode = false
            vm.syncMode = false
            vm.clearSelection()
        }
        Toggle("Select", vm.selectMode) {
            vm.selectMode = true
            vm.syncMode = false
        }
        Toggle("Sync", vm.syncMode) {
            vm.syncMode = true
            vm.selectMode = false
            vm.clearSelection()
        }
        Tool("Zoom −", vm.zoom > 32f) { vm.zoom /= 1.33f }
        Tool("Zoom +", vm.zoom < 400f) { vm.zoom *= 1.33f }
        Tool("Paste", vm.canPaste) { vm.paste() }
        if (vm.preview) {
            Tool("Speed −", vm.highwaySpeed > 0.5f) { vm.highwaySpeed = (vm.highwaySpeed - 0.25f).coerceAtLeast(0.5f) }
            Tool("Speed +", vm.highwaySpeed < 3f) { vm.highwaySpeed = (vm.highwaySpeed + 0.25f).coerceAtMost(3f) }
        }
        MoreMenu(vm)

        if (vm.isDrums && !vm.selectMode && !vm.syncMode) {
            if (vm.drumMode == DrumMode.PRO) {
                Toggle("Cymbal", vm.placeFlags and CYMBAL != 0) { vm.placeFlags = vm.placeFlags xor CYMBAL }
            }
            Toggle("Accent", vm.placeFlags and ACCENT != 0) {
                vm.placeFlags = (vm.placeFlags xor ACCENT) and GHOST.inv()
            }
            Toggle("Ghost", vm.placeFlags and GHOST != 0) {
                vm.placeFlags = (vm.placeFlags xor GHOST) and ACCENT.inv()
            }
            if (vm.difficulty == "Expert") Toggle("2x kick", vm.twoKick) { vm.twoKick = !vm.twoKick }
        }

        if (vm.isGhl && !vm.selectMode && !vm.syncMode) {
            Toggle("Black", vm.ghlPlace == 0) { vm.ghlPlace = 0 }
            Toggle("White", vm.ghlPlace == 1) { vm.ghlPlace = 1 }
            Toggle("Both", vm.ghlPlace == 2) { vm.ghlPlace = 2 }
        }

        if (vm.selectMode) {
            val has = vm.selection != null
            Tool("Copy", has) { vm.copy() }
            Tool("Cut", has) { vm.cut() }
            Tool("Delete", has) { vm.delete() }
            if (vm.isDrums) {
                if (vm.drumMode == DrumMode.PRO) Tool("Cymbal", has) { vm.toggleFlag(CYMBAL) }
                Tool("Accent", has) { vm.toggleFlag(ACCENT) }
                Tool("Ghost", has) { vm.toggleFlag(GHOST) }
            } else {
                Tool("HOPO", has) { vm.toggleHopo() }
                Tool("Tap", has) { vm.toggleTap() }
            }
            Tool("Star", has) { vm.toggleStar() }
            Tool("Solo", has) { vm.toggleSolo() }
        }
    }
}

@Composable
private fun Position(vm: EditorViewModel) {
    val end = maxOf(vm.endTick.toFloat(), vm.cursor)
    Slider(
        value = vm.cursor,
        onValueChange = {
            vm.pause()
            vm.cursor = it
        },
        valueRange = vm.minCursor..end,
        modifier = Modifier.padding(horizontal = 16.dp).height(32.dp)
    )
}

@Composable
private fun InfoDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var meta by remember { mutableStateOf(vm.document.meta) }
    var bpm by remember { mutableStateOf(vm.document.chart.startBpm.toString()) }
    var converting by remember { mutableStateOf(false) }
    if (converting) {
        val target = if (vm.isMidi) "notes.chart" else "notes.mid"
        val old = if (vm.isMidi) "notes.mid" else "notes.chart"
        AlertDialog(
            onDismissRequest = { converting = false },
            title = { Text("Convert to $target?") },
            text = {
                Text(
                    "Notes, tempo, time signatures and events for guitar, bass, rhythm, co-op, keys and drums " +
                            "are converted." +
                            (if (vm.isMidi) " Vocals can't be stored in a .chart file, so they are left out. " else " ") +
                            "Venue and any other part this editor doesn't edit are left out too. " +
                            "$old is kept as $old.bak."
                )
            },
            confirmButton = {
                TextButton({
                    converting = false
                    vm.convertFormat()
                    onClose()
                }) { Text("Convert") }
            },
            dismissButton = { TextButton({ converting = false }) { Text("Cancel") } }
        )
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Song info") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                META_KEYS.forEach { key ->
                    OutlinedTextField(
                        meta[key].orEmpty(),
                        { meta = meta + (key to it) },
                        label = { Text(key) },
                        singleLine = true
                    )
                }
                OutlinedTextField(bpm, { bpm = it }, label = { Text("Starting BPM") }, singleLine = true)
                Text("Drum type", Modifier.padding(top = 8.dp))
                Row {
                    listOf(DrumMode.FOUR to "4-lane", DrumMode.PRO to "Pro", DrumMode.FIVE to "5-lane").forEach {
                        Toggle(it.second, vm.drumMode == it.first) { vm.setDrumMode(it.first) }
                    }
                }
                Tool(if (vm.isMidi) "Convert to .chart" else "Convert to .mid") { converting = true }
            }
        },
        confirmButton = {
            TextButton({
                vm.setInfo(meta, bpm.toDoubleOrNull())
                onClose()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } }
    )
}