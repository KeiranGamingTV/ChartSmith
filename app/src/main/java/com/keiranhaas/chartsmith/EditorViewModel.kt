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
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

val META_KEYS = listOf("Name", "Artist", "Album", "Charter", "Genre", "Year")
val SNAPS = listOf(4, 8, 12, 16, 24, 32, 48, 64)

data class Document(val chart: Chart, val meta: Map<String, String>, val shiftMs: Int = 0)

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

    private val engine = AudioEngine()
    private val loader = AudioLoader(app)
    private var audioJob: Job? = null
    var stems by mutableStateOf<List<Stem>>(emptyList())
        private set
    var loading by mutableStateOf<String?>(null)
        private set
    var muted by mutableStateOf(emptySet<String>())
        private set
    var soloed by mutableStateOf(emptySet<String>())
        private set
    var playing by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var loop by mutableStateOf<IntRange?>(null)
        private set
    var metronome by mutableStateOf(false)
    var noteClicks by mutableStateOf(false)
    var syncMode by mutableStateOf(false)
    private var endFrame = 0L

    val audibleStems
        get() = stems.filter { if (soloed.isEmpty()) it.name !in muted else it.name in soloed }

    fun audioSeconds(tick: Double) = document.chart.seconds(tick) + document.shiftMs / 1000.0

    private fun frameOf(tick: Int) = (audioSeconds(tick.toDouble()) * RATE).toLong()

    val minCursor: Float
        get() = minOf(0.0, document.chart.tickAt(-document.shiftMs / 1000.0)).toFloat()

    val endTick: Int
        get() {
            val chart = document.chart
            val lastNote = chart.tracks.values.maxOfOrNull { it.notes.lastOrNull()?.tick ?: 0 } ?: 0
            val longest = (stems.maxOfOrNull { it.frames } ?: 0).toDouble() / RATE
            val audioEnd = chart.tickAt(longest - document.shiftMs / 1000.0).toInt()
            return maxOf(lastNote + chart.resolution * 32, audioEnd)
        }

    fun updateAudio() {
        val chart = document.chart
        val end = endTick
        val list = ArrayList<Pair<Long, Int>>()
        if (metronome) {
            chart.beats(0, end).forEach { list += frameOf(it.tick) to if (it.measure != null) 0 else 1 }
        }
        if (noteClicks) {
            track.notes.map { it.tick }.distinct().forEach { list += frameOf(it) to 2 }
        }
        list.sortBy { it.first }
        engine.clicks = Clicks(
            LongArray(list.size) { list[it].first },
            IntArray(list.size) { list[it].second }
        )
        engine.stems = audibleStems
        engine.loop = loop?.let { frameOf(it.first) until maxOf(frameOf(it.last), frameOf(it.first) + RATE / 10) }
        endFrame = frameOf(end)
    }

    fun play() {
        if (loading != null) return
        updateAudio()
        val range = engine.loop
        var from = frameOf(cursor.roundToInt())
        if (range != null && from !in range) from = range.first
        runCatching { engine.play(from, speed) }
            .onSuccess { playing = true }
            .onFailure { message = "Playback failed: ${it.message}" }
    }

    fun pause() {
        if (!playing) return
        engine.stop()
        playing = false
    }

    fun follow() {
        if (!playing) return
        val frame = engine.position()
        val tick = document.chart.tickAt(frame.toDouble() / RATE - document.shiftMs / 1000.0)
        cursor = tick.toFloat().coerceAtLeast(minCursor)
        if (engine.loop == null && frame >= endFrame) pause()
    }

    fun changeSpeed(value: Float) {
        val resume = playing
        pause()
        speed = value
        if (resume) play()
    }

    fun toggleLoop() {
        val range = selection
        when {
            loop != null -> loop = null
            range != null -> loop = range.first..(range.last + step)
            else -> message = "Select a range first"
        }
    }

    fun muteStem(name: String) {
        muted = if (name in muted) muted - name else muted + name
    }

    fun soloStem(name: String) {
        soloed = if (name in soloed) soloed - name else soloed + name
    }

    private fun loadAudio(dir: SongDir) {
        audioJob?.cancel()
        stems = emptyList()
        loading = "Loading audio…"
        audioJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val files = runCatching { dir.audio() }.getOrDefault(emptyList())
                runCatching { loader.keepOnly(files) }
                files.mapNotNull { file ->
                    if (!isActive) return@mapNotNull null
                    loading = "Decoding ${file.name}…"
                    runCatching { loader.load(file) { !isActive } }
                        .onFailure { if (isActive) message = "Could not load ${file.name}" }
                        .getOrNull()
                }
            }
            stems = loaded
            loading = null
        }
    }

    private fun resetAudio() {
        pause()
        audioJob?.cancel()
        stems = emptyList()
        loading = null
        muted = emptySet()
        soloed = emptySet()
        loop = null
        speed = 1f
        syncMode = false
    }

    fun addAudio(stem: String, uri: Uri) {
        val dir = song ?: return
        pause()
        io {
            val app = getApplication<Application>()
            withContext(Dispatchers.IO) {
                val extension = DocumentFile.fromSingleUri(app, uri)?.name
                    ?.substringAfterLast('.', "")?.lowercase()
                require(extension != null && extension in AUDIO_EXTENSIONS) {
                    "Use an ogg, opus, mp3, wav, flac or m4a file"
                }
                app.contentResolver.openInputStream(uri)?.use { dir.addAudio(stem, extension, it) }
                    ?: error("Could not open that file")
            }
            loadAudio(dir)
        }
    }

    fun setTempo(tick: Int, bpm: Double) = edit {
        if (bpm in 20.0..999.0) it.copy(chart = it.chart.withTempo(tick, bpm)) else it
    }

    fun removeTempo(tick: Int) = edit { it.copy(chart = it.chart.withoutTempo(tick)) }

    fun setSignature(tick: Int, count: Int, unit: Int) = edit {
        if (count !in 1..64) it
        else it.copy(chart = it.chart.withSignature(tick, count, Integer.numberOfTrailingZeros(unit)))
    }

    fun removeSignature(tick: Int) = edit { it.copy(chart = it.chart.withoutSignature(tick)) }

    fun setOffset(ms: Int) = edit { it.copy(shiftMs = ms) }

    fun firstBeatHere() {
        setOffset((audioSeconds(cursor.toDouble()) * 1000).roundToInt())
        cursor = 0f
    }

    fun syncBeat(rawTick: Float) {
        val chart = document.chart
        val next = chart.synced(chart.snap(rawTick, 4), chart.seconds(rawTick.toDouble()))
        if (next == null) message = "That beat cannot be moved there"
        else edit { it.copy(chart = next) }
    }

    override fun onCleared() {
        engine.stop()
    }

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
        val delay = iniGet(iniText, "delay")?.toIntOrNull()?.takeIf { it != 0 }
        val shift = delay ?: (chart.offsetSeconds * 1000).roundToInt()
        return Document(chart, meta, shift) to iniText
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
        resetAudio()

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

        loadAudio(dir)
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
        var chart = doc.chart.withMeta(doc.meta)
        var text = ini
        doc.meta.forEach { (key, value) -> text = iniSet(text, key.lowercase(), value) }
        if (doc.shiftMs != (chart.offsetSeconds * 1000).roundToInt()) chart = chart.withOffset(doc.shiftMs)
        if (doc.shiftMs != 0 || iniGet(text, "delay") != null) {
            text = iniSet(text, "delay", "${doc.shiftMs}")
        }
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
        resetAudio()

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
        doc.copy(chart = chart, meta = meta)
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