package com.keiranhaas.chartsmith

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

val META_KEYS = listOf("Name", "Artist", "Album", "Charter", "Genre", "Year")
val SNAPS = listOf(4, 8, 12, 16, 24, 32, 48, 64)

data class Document(val chart: Chart, val meta: Map<String, String>)

private data class Loaded(val saved: Document, val ini: String, val draft: Document?)

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    val library = Library(app)
    private val safety = Safety(app)

    var song by mutableStateOf<SongDir?>(null)
        private set
    var document by mutableStateOf(Document(Chart.blank(), emptyMap()))
        private set
    private var saved by mutableStateOf(document)
    val dirty by derivedStateOf { document != saved }

    var recovery by mutableStateOf<Document?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set
    var libraryVersion by mutableIntStateOf(0)
        private set

    var difficulty by mutableStateOf("Expert")
    var instrument by mutableStateOf("Single")
    var selectMode by mutableStateOf(false)
    var snap by mutableIntStateOf(16)
    var zoom by mutableFloatStateOf(96f)
    var cursor by mutableFloatStateOf(0f)
    var selection by mutableStateOf<IntRange?>(null)
        private set
    private var anchor: Int? = null
    private var clipboard by mutableStateOf<Pair<Track, Int>?>(null)

    private val undoStack = ArrayDeque<Document>()
    private val redoStack = ArrayDeque<Document>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    val canPaste get() = clipboard != null

    private var ini = ""

    val trackName get() = difficulty + instrument
    val track get() = document.chart.tracks[trackName] ?: Track()
    private val step get() = (document.chart.resolution * 4 / snap).coerceAtLeast(1)

    val hopoThreshold: Int
        get() = iniGet(ini, "hopo_frequency")?.toIntOrNull()
            ?: (document.chart.resolution * 65 / 192)

    private fun io(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                message = e.message ?: "Something went wrong"
            } finally {
                busy = false
            }
        }
    }

    private fun parse(dir: SongDir): Pair<Document, String>? {
        val bytes = dir.read(CHART_FILE) ?: return null
        val chart = Chart.parse(decode(bytes))
        val iniText = dir.read(INI_FILE)?.let(::decode).orEmpty()
        val meta = META_KEYS.associateWith { iniGet(iniText, it.lowercase()) ?: chart.meta(it) }
        return Document(chart, meta) to iniText
    }

    fun open(dir: SongDir) = io {
        val loaded = withContext(Dispatchers.IO) {
            val (current, iniText) = parse(dir) ?: error(
                if (dir.files().any { it.equals("notes.mid", true) }) "MIDI support arrives in stage 3."
                else "No notes.chart in this folder."
            )
            val draft = runCatching { parse(safety.draft(dir))?.first }.getOrNull()
            Loaded(current, iniText, draft?.takeIf { it != current })
        }
        ini = loaded.ini
        document = loaded.saved
        saved = loaded.saved
        recovery = loaded.draft
        undoStack.clear()
        redoStack.clear()
        updateHistory()
        cursor = 0f
        clearSelection()
        difficulty = "Expert"
        instrument = INSTRUMENTS.keys.firstOrNull { "Expert$it" in loaded.saved.chart.tracks } ?: "Single"
        song = dir
    }

    fun create(name: String) {
        val title = name.trim().ifEmpty { "New song" }
        runCatching {
            val dir = LocalDir(library.newFolder(title))
            val chart = Chart.blank().withMeta(mapOf("Name" to title))
            dir.write(CHART_FILE, chart.write().toByteArray())
            dir.write(INI_FILE, iniSet("", "name", title).toByteArray())
            libraryVersion++
            open(dir)
        }.onFailure { message = it.message }
    }

    fun importSong(uri: android.net.Uri) = io {
        withContext(Dispatchers.IO) { library.import(uri) }
        libraryVersion++
        message = "Song imported"
    }

    fun exportSong(dir: File, uri: android.net.Uri) = io {
        withContext(Dispatchers.IO) { library.export(dir, uri) }
        message = "Song exported"
    }

    fun deleteSong(dir: File) {
        safety.clearDraft(LocalDir(dir))
        dir.deleteRecursively()
        libraryVersion++
    }

    private fun files(doc: Document): Pair<ByteArray, String> {
        val chart = doc.chart.withMeta(doc.meta)
        var text = ini
        doc.meta.forEach { (key, value) -> text = iniSet(text, key.lowercase(), value) }
        return chart.write().toByteArray() to text
    }

    fun save(then: () -> Unit = {}) {
        val dir = song ?: return
        val doc = document
        io {
            val (chart, iniText) = files(doc)
            withContext(Dispatchers.IO) {
                safety.backupOnce(dir)
                dir.write(CHART_FILE, chart)
                dir.write(INI_FILE, iniText.toByteArray())
                safety.clearDraft(dir)
            }
            ini = iniText
            saved = doc
            message = "Saved"
            then()
        }
    }

    fun autosave() {
        val dir = song ?: return
        if (recovery != null) return
        runCatching {
            if (dirty) {
                val (chart, iniText) = files(document)
                val draft = safety.draft(dir)
                draft.write(CHART_FILE, chart)
                draft.write(INI_FILE, iniText.toByteArray())
            } else {
                safety.clearDraft(dir)
            }
        }.onFailure { message = "Autosave failed: ${it.message}" }
    }

    fun recover(accept: Boolean) {
        val draft = recovery ?: return
        recovery = null
        if (accept) edit { draft } else song?.let(safety::clearDraft)
    }

    fun restoreOriginal() {
        val dir = song ?: return
        runCatching { parse(safety.backup(dir)) }.getOrNull()?.let { (original, _) ->
            edit { original }
            message = "Original loaded. Save to keep it, or undo."
        } ?: run { message = "No backup yet. One is made on the first save." }
    }

    fun close() {
        song = null
        recovery = null
        libraryVersion++
    }

    fun discard() {
        song?.let(safety::clearDraft)
        close()
    }

    private fun edit(change: (Document) -> Document) {
        if (busy && song != null) return
        val next = change(document)
        if (next == document) return
        undoStack.addLast(document)
        if (undoStack.size > 200) undoStack.removeFirst()
        redoStack.clear()
        document = next
        updateHistory()
    }

    private fun editTrack(change: (Track) -> Track) = edit { doc ->
        val old = doc.chart.tracks[trackName] ?: Track()
        val new = change(old)
        if (new == old) doc
        else doc.copy(chart = doc.chart.copy(tracks = doc.chart.tracks + (trackName to new)))
    }

    private fun updateHistory() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun undo() {
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(document)
        document = previous
        updateHistory()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(document)
        document = next
        updateHistory()
    }

    fun setInfo(meta: Map<String, String>, bpm: Double?) = edit { doc ->
        var chart = doc.chart
        if (bpm != null && bpm in 1.0..999.0 && bpm != chart.startBpm) chart = chart.withStartBpm(bpm)
        Document(chart, meta)
    }

    fun toggleNote(tick: Int, lane: Int) = editTrack { it.toggleNote(tick, lane) }

    fun removeNote(tick: Int, lane: Int) = editTrack { it.removeNote(tick, lane) }

    fun sustain(lane: Int, tick: Int) = editTrack { it.sustain(lane, tick) }

    fun select(tick: Int) {
        val start = anchor
        if (start == null) {
            anchor = tick
            selection = tick..tick
        } else {
            selection = minOf(start, tick)..maxOf(start, tick)
            anchor = null
        }
    }

    fun clearSelection() {
        selection = null
        anchor = null
    }

    fun copy() {
        val range = selection ?: return
        clipboard = track.extract(range) to (range.last - range.first + step)
        message = "Copied"
    }

    fun cut() {
        copy()
        delete()
    }

    fun paste() {
        val (clip, length) = clipboard ?: return
        val at = document.chart.snap(cursor, snap)
        editTrack { it.paste(clip, at, length) }
    }

    fun delete() {
        val range = selection ?: return
        editTrack { it.removeRange(range) }
    }

    fun toggleHopo() {
        val range = selection ?: return
        editTrack { it.toggleForced(range) }
    }

    fun toggleTap() {
        val range = selection ?: return
        editTrack { it.toggleTaps(range) }
    }

    fun toggleStar() {
        val range = selection ?: return
        editTrack { t ->
            val hit = t.star.filter {
                it.tick <= range.last && it.tick + maxOf(it.length, 1) > range.first
            }
            if (hit.isNotEmpty()) t.copy(star = t.star - hit.toSet())
            else t.copy(star = t.star + Span(range.first, range.last - range.first + step))
        }
    }

    fun toggleSolo() {
        val range = selection ?: return
        editTrack { t ->
            val hit = t.solos.filter { it.tick <= range.last && it.tick + it.length >= range.first }
            if (hit.isNotEmpty()) t.copy(solos = t.solos - hit.toSet())
            else t.copy(solos = t.solos + Span(range.first, range.last - range.first))
        }
    }
}