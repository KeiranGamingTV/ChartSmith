package com.keiranhaas.chartsmith

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VocalControls(vm: EditorViewModel) {
    val note = vm.vNote
    val phrase = vm.vPhrase
    Toggle("Tone", vm.tonePreview) { vm.tonePreview = !vm.tonePreview }
    Tool("Fit") { vm.fitRequest++ }
    Tool("Lyrics…") { vm.toolDialog = "lyrics" }
    if (vm.vocalKind != 0) Tool("Auto phrases") { vm.autoPhrases() }
    if (vm.lyricQueue.isNotEmpty()) Tool("Queue ${vm.lyricQueue.size} ✕") { vm.lyricQueue = emptyList() }
    if (note != null && !Vocals.isPercussion(note)) {
        Tool("Lyric…") { vm.toolDialog = "lyric" }
        Toggle("Non-pitched", Vocals.isNonPitched(note)) { vm.toggleVocalNonPitched() }
        Tool("Delete note") { vm.deleteVocalNote() }
    }
    if (note != null && Vocals.isPercussion(note)) {
        Toggle("Hidden", note.lane == PERC_HIDDEN) { vm.toggleVocalHidden() }
        Tool("Delete") { vm.deleteVocalNote() }
    }
    if (phrase != null) {
        if (vm.vocalKind == 1) {
            Toggle("Star", vm.track.star.any { it.tick == phrase.tick }) { vm.toggleVocalStar() }
        }
        Tool("Delete phrase") { vm.deleteVocalPhrase() }
    }
}

@Composable
fun LyricDialog(vm: EditorViewModel) {
    val note = vm.vNote
    if (note == null || Vocals.isPercussion(note)) {
        LaunchedEffect(Unit) { vm.toolDialog = null }
        return
    }
    var text by remember(note.tick, note.lane) { mutableStateOf(note.text) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(note.tick, note.lane) { runCatching { focus.requestFocus() } }

    fun commit(next: Boolean) {
        vm.setVocalText(note, text)
        if (next) {
            if (!vm.selectNextVocalNote()) vm.toolDialog = null
        } else vm.toolDialog = null
    }

    AlertDialog(
        onDismissRequest = { vm.toolDialog = null },
        title = { Text("Lyric at ${pitchName(note.lane)}") },
        text = {
            Column {
                OutlinedTextField(
                    text, { text = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { commit(true) })
                )
                Text(
                    "End a syllable with - to join it to the next one. # makes it a talk note, + slides, = is a literal hyphen.",
                    Modifier.padding(top = 8.dp)
                )
            }
        },
        confirmButton = { TextButton({ commit(true) }) { Text("Save and next") } },
        dismissButton = {
            Row {
                TextButton({ vm.toolDialog = null }) { Text("Cancel") }
                TextButton({ commit(false) }) { Text("Save") }
            }
        }
    )
}

@Composable
fun LyricsDialog(vm: EditorViewModel) {
    var text by remember { mutableStateOf("") }
    var phrases by remember { mutableStateOf(vm.vocalKind != 0) }
    val lines = Lyrics.parse(text)
    val count = lines.sumOf { it.size }
    val empty = vm.track.notes.count { !Vocals.isPercussion(it) && it.text.isEmpty() }
    AlertDialog(
        onDismissRequest = { vm.toolDialog = null },
        title = { Text("Paste lyrics") },
        text = {
            Column {
                OutlinedTextField(
                    text, { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 6,
                    maxLines = 10,
                    placeholder = { Text("One phrase per line. Write hel-lo to split a word into syllables.") }
                )
                Text("$count syllables on ${lines.size} lines. $empty notes have no lyric.", Modifier.padding(top = 8.dp))
                if (vm.vocalKind != 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(phrases, { phrases = it })
                        Text("Make a phrase for each line")
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val used = vm.fillLyrics(lines, phrases)
                vm.message = "Filled $used notes"
                vm.toolDialog = null
            }, enabled = count > 0) { Text("Fill empty notes") }
        },
        dismissButton = {
            Row {
                TextButton({ vm.toolDialog = null }) { Text("Cancel") }
                TextButton({
                    vm.queueLyrics(lines)
                    vm.message = "Queued $count syllables for new notes"
                    vm.toolDialog = null
                }, enabled = count > 0) { Text("Queue") }
            }
        }
    )
}

@Composable
fun VocalConvertDialog(vm: EditorViewModel) {
    AlertDialog(
        onDismissRequest = { vm.toolDialog = null },
        title = { Text("Convert to notes.mid?") },
        text = {
            Text(
                "Pitched vocals can't be stored in a .chart file. Converting writes notes.mid and keeps " +
                        "notes.chart as notes.chart.bak."
            )
        },
        confirmButton = { TextButton({ vm.confirmVocalConvert() }) { Text("Convert") } },
        dismissButton = { TextButton({ vm.toolDialog = null }) { Text("Cancel") } }
    )
}