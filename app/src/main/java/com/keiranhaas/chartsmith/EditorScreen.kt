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

@Composable
fun EditorScreen(vm: EditorViewModel) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(vm.document, vm.recovery) {
        delay(1500)
        vm.autosave()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.autosave() }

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
                    }
                    Column(Modifier.weight(1f)) {
                        ChartGrid(vm, Modifier.weight(1f).fillMaxWidth())
                        Position(vm)
                    }
                }
            } else {
                Controls(vm)
                ChartGrid(vm, Modifier.weight(1f).fillMaxWidth())
                Position(vm)
            }
        }
    }

    if (showInfo) InfoDialog(vm) { showInfo = false }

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
private fun Tool(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(label)
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    if (on) FilledTonalButton(onClick, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
    else Tool(label, true, onClick)
}

@Composable
private fun <T> Picker(value: T, options: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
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
        Picker(vm.instrument, INSTRUMENTS.keys.toList(), { INSTRUMENTS.getValue(it) }) {
            vm.instrument = it
            vm.clearSelection()
        }
        Picker(vm.difficulty, DIFFICULTIES, { it }) {
            vm.difficulty = it
            vm.clearSelection()
        }
        Picker(vm.snap, SNAPS, { "1/$it" }) { vm.snap = it }
        Toggle("Place", !vm.selectMode) {
            vm.selectMode = false
            vm.clearSelection()
        }
        Toggle("Select", vm.selectMode) { vm.selectMode = true }
        Tool("Zoom −", vm.zoom > 32f) { vm.zoom /= 1.33f }
        Tool("Zoom +", vm.zoom < 400f) { vm.zoom *= 1.33f }
        Tool("Paste", vm.canPaste) { vm.paste() }
        if (vm.selectMode) {
            val has = vm.selection != null
            Tool("Copy", has) { vm.copy() }
            Tool("Cut", has) { vm.cut() }
            Tool("Delete", has) { vm.delete() }
            Tool("HOPO", has) { vm.toggleHopo() }
            Tool("Tap", has) { vm.toggleTap() }
            Tool("Star", has) { vm.toggleStar() }
            Tool("Solo", has) { vm.toggleSolo() }
        }
    }
}

@Composable
private fun Position(vm: EditorViewModel) {
    val chart = vm.document.chart
    val last = vm.track.notes.lastOrNull()?.tick ?: 0
    val end = maxOf(last + chart.resolution * 32f, vm.cursor)
    Slider(
        value = vm.cursor,
        onValueChange = { vm.cursor = it },
        valueRange = 0f..end,
        modifier = Modifier.padding(horizontal = 16.dp).height(32.dp)
    )
}

@Composable
private fun InfoDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var meta by remember { mutableStateOf(vm.document.meta) }
    var bpm by remember { mutableStateOf(vm.document.chart.startBpm.toString()) }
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