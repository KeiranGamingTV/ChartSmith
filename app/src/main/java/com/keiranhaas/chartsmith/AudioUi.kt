package com.keiranhaas.chartsmith

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f)
private val ADDABLE = listOf("song", "guitar", "bass", "rhythm", "keys", "drums", "vocals", "crowd")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Transport(vm: EditorViewModel) {
    var mixer by rememberSaveable { mutableStateOf(false) }
    var tempo by rememberSaveable { mutableStateOf(false) }

    var sheet by rememberSaveable { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PlayButton(vm.playing) { if (vm.playing) vm.pause() else vm.play() }
        Clock(vm)
        Picker(vm.speed, SPEEDS, { "${(it * 100).roundToInt()}%" }) { vm.changeSpeed(it) }
        Spacer(Modifier.weight(1f))
        Toggle("Loop", vm.loop != null) { vm.toggleLoop() }
        IconBtn(AppIcons.Tune, "Playback settings") { sheet = true }
    }
    vm.loading?.let { Text(it, Modifier.padding(horizontal = 8.dp)) }

    val pending = rememberSaveable { mutableStateOf("song") }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) vm.addAudio(pending.value, uri)
    }
    if (sheet) {
        ModalBottomSheet({ sheet = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                SwitchRow("Metronome", vm.metronome) { vm.metronome = it }
                SwitchRow("Note clicks", vm.noteClicks) { vm.noteClicks = it }
                if (vm.preview && !vm.isVocals) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Highway speed  %.2fx".format(java.util.Locale.US, vm.highwaySpeed), Modifier.weight(1f))
                        Tool("−", vm.highwaySpeed > 0.5f) {
                            vm.highwaySpeed = (vm.highwaySpeed - 0.25f).coerceAtLeast(0.5f)
                        }
                        Tool("+", vm.highwaySpeed < 3f) {
                            vm.highwaySpeed = (vm.highwaySpeed + 0.25f).coerceAtMost(3f)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SheetAction("Mixer…") {
                    sheet = false
                    mixer = true
                }
                SheetAction("Tempo and time signatures…") {
                    sheet = false
                    vm.pause()
                    tempo = true
                }
            }
        }
    }
    if (mixer) {
        MixerDialog(vm, { mixer = false }) {
            pending.value = it
            mixer = false
            picker.launch(arrayOf("audio/*", "application/ogg"))
        }
    }
    if (tempo) TempoDialog(vm) { tempo = false }
}

@Composable
private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(on, onChange)
    }
}

@Composable
private fun SheetAction(label: String, onClick: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp))
}

@Composable
private fun Clock(vm: EditorViewModel) {
    val seconds = vm.audioSeconds(vm.cursor.toDouble()).coerceAtLeast(0.0)
    val minutes = (seconds / 60).toInt()
    Text(
        "%d:%05.2f".format(minutes, seconds - minutes * 60),
        Modifier.padding(horizontal = 6.dp),
        fontFamily = FontFamily.Monospace
    )
}

@Composable
private fun MixerDialog(vm: EditorViewModel, onClose: () -> Unit, onAdd: (String) -> Unit) {
    var choice by remember { mutableStateOf("song") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Mixer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (vm.stems.isEmpty()) Text("This song has no audio loaded.")
                vm.stems.forEach { stem ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stem.name, Modifier.weight(1f))
                        Toggle("Mute", stem.name in vm.muted) { vm.muteStem(stem.name) }
                        Toggle("Solo", stem.name in vm.soloed) { vm.soloStem(stem.name) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Picker(choice, ADDABLE, { it }) { choice = it }
                    Tool("Add audio file", vm.loading == null) { onAdd(choice) }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Done") } }
    )
}

@Composable
private fun TempoDialog(vm: EditorViewModel, onClose: () -> Unit) {
    val chart = vm.document.chart
    val tick = remember { chart.snap(vm.cursor, vm.snap) }
    var bpm by remember { mutableStateOf("%.3f".format(java.util.Locale.US, chart.bpmAt(tick))) }
    var count by remember { mutableStateOf("4") }
    var unit by remember { mutableStateOf(4) }
    var offset by remember { mutableStateOf(vm.document.shiftMs.toString()) }
    val taps = remember { ArrayList<Long>() }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Tempo at the strike line") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(bpm, { bpm = it }, label = { Text("BPM") }, singleLine = true)
                Row {
                    Tool("Tap tempo") {
                        val now = System.nanoTime()
                        if (taps.isNotEmpty() && now - taps.last() > 2_000_000_000L) taps.clear()
                        taps.add(now)
                        if (taps.size > 9) taps.removeAt(0)
                        if (taps.size > 1) {
                            val average = (taps.last() - taps.first()) / 1e9 / (taps.size - 1)
                            bpm = "%.1f".format(java.util.Locale.US, 60 / average)
                        }
                    }
                    Tool("Set BPM") {
                        bpm.toDoubleOrNull()?.let { vm.setTempo(tick, it) }
                        onClose()
                    }
                    Tool("Remove", tick > 0) {
                        vm.removeTempo(tick)
                        onClose()
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        count, { count = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Beats per bar") },
                        singleLine = true
                    )
                    Picker(unit, listOf(2, 4, 8, 16), { "/ $it" }) { unit = it }
                }
                Row {
                    Tool("Set signature") {
                        count.toIntOrNull()?.let { vm.setSignature(tick, it, unit) }
                        onClose()
                    }
                    Tool("Remove", tick > 0) {
                        vm.removeSignature(tick)
                        onClose()
                    }
                }
                OutlinedTextField(offset, { offset = it }, label = { Text("Audio offset (ms)") }, singleLine = true)
                Row {
                    Tool("Set offset") {
                        offset.toIntOrNull()?.let { vm.setOffset(it) }
                        onClose()
                    }
                    Tool("First beat here") {
                        vm.firstBeatHere()
                        onClose()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } }
    )
}