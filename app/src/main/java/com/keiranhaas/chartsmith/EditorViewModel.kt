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

data class Document(
    val chart: Chart,
    val meta: Map<String, String>,
    val shiftMs: Int = 0,
    val drumMode: DrumMode = DrumMode.FOUR
)

private class Parsed(val doc: Document, val ini: String, val midi: Boolean, val both: Boolean)

private data class Loaded(val saved: Document, val ini: String, val draft: Document?, val parsed: Parsed)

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
    var progress by mutableStateOf<String?>(null)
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
    private var clipDrums = false
    private var clipGhl = false

    private val undoStack = ArrayDeque<Document>()
    private val redoStack = ArrayDeque<Document>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    val canPaste get() = clipboard != null

    private var ini = ""

    var preview by mutableStateOf(false)
    var highwaySpeed by mutableFloatStateOf(1f)
    var toolDialog by mutableStateOf<String?>(null)
    var reduce by mutableStateOf<ReduceSession?>(null)
        private set
    var issues by mutableStateOf<List<Issue>?>(null)
        private set
    var isMidi by mutableStateOf(false)
        private set
    var placeFlags by mutableIntStateOf(0)
    var twoKick by mutableStateOf(false)
    val isDrums get() = instrument == "Drums"
    val isGhl get() = instrument == GHL
    var ghlPlace by mutableIntStateOf(0)
    val isVocals get() = instrument in VOCAL_KEYS
    val vocalKind get() = phraseKind(instrument)
    var vNote by mutableStateOf<Note?>(null)
    var vPhrase by mutableStateOf<Span?>(null)
    var vTop by mutableIntStateOf(70)
    var fitRequest by mutableIntStateOf(0)
    var tonePreview by mutableStateOf(true)
    var lyricQueue by mutableStateOf<List<String>>(emptyList())
    private var pendingInstrument: String? = null
    val drumMode get() = document.drumMode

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
        engine.tones = if (isVocals && tonePreview) {
            val voiced = track.notes.filter { Vocals.hasTone(it) }.sortedBy { it.tick }
            Tones(
                LongArray(voiced.size) { frameOf(voiced[it].tick) },
                LongArray(voiced.size) { frameOf(voiced[it].tick + voiced[it].length) },
                DoubleArray(voiced.size) { pitchHz(voiced[it].lane) }
            )
        } else Tones()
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

    val trackName get() = if (isVocals) instrument else difficulty + instrument
    val track get() = document.chart.tracks[trackName] ?: Track()
    val shownTrack get() = reduce?.let { it.result.tracks[it.shown] } ?: track
    val reduceSources get() = DIFFICULTIES.filter { it != "Easy" && hasNotes(it) }

    fun hasNotes(level: String) = document.chart.tracks[level + instrument]?.notes?.isNotEmpty() == true

    fun startReduce(source: String, targets: List<String>) {
        if (targets.isEmpty()) return
        val result = Reducer.run(document.chart, instrument, source, targets, drumMode)
        val first = result.tracks.keys.firstOrNull()
        if (first == null) {
            message = "Nothing to reduce"
            return
        }
        pause()
        clearSelection()
        preview = false
        reduce = ReduceSession(instrument, source, targets, result, first)
    }

    fun showReduce(level: String) {
        reduce = reduce?.copy(shown = level)
    }

    fun cancelReduce() {
        reduce = null
    }

    fun applyReduce() {
        val session = reduce ?: return
        val result = Reducer.run(document.chart, session.instrument, session.source, session.targets, drumMode)
        edit { doc ->
            var tracks = doc.chart.tracks
            result.tracks.forEach { (level, track) -> tracks = tracks + ((level + session.instrument) to track) }
            doc.copy(chart = doc.chart.copy(tracks = tracks))
        }
        reduce = null
        message = "Created ${result.tracks.keys.joinToString()}. Undo reverts it."
    }

    fun runCheck() {
        val audio = stems.maxOfOrNull { it.frames }?.let { it.toDouble() / RATE - document.shiftMs / 1000.0 }
        issues = Checker.run(document.chart, document.drumMode, hopoThreshold, audio)
        toolDialog = "check"
    }

    fun jumpTo(issue: Issue) {
        pause()
        issue.track?.let { name ->
            if (name in VOCAL_KEYS) {
                instrument = name
                vNote = null
                vPhrase = null
            }
            val level = DIFFICULTIES.firstOrNull { name.startsWith(it) }
            if (level != null) {
                difficulty = level
                instrument = name.removePrefix(level)
            }
        }
        clearSelection()
        cursor = issue.tick.toFloat().coerceAtLeast(minCursor)
        toolDialog = null
    }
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

    private fun iniDrumMode(text: String): DrumMode? {
        val pro = iniGet(text, "pro_drums").equals("true", true)
        val five = iniGet(text, "five_lane_drums").equals("true", true)
        return when {
            pro && !five -> DrumMode.PRO
            five && !pro -> DrumMode.FIVE
            else -> null
        }
    }

    private fun parse(dir: SongDir): Parsed? {
        val iniText = dir.read(INI_FILE)?.let(::decode).orEmpty()
        val chartBytes = dir.read(CHART_FILE)
        val midBytes = dir.read(MID_FILE)
        val midi = chartBytes == null
        val fromIni = iniDrumMode(iniText)
        val chart: Chart
        val mode: DrumMode
        if (chartBytes != null) {
            chart = Chart.parse(decode(chartBytes))
            mode = fromIni ?: detectDrumMode(chart)
        } else if (midBytes != null) {
            val threshold = iniGet(iniText, "hopo_frequency")?.toIntOrNull()
            val read = MidiCodec.read(midBytes, fromIni, threshold)
            chart = read.first
            mode = read.second
        } else return null
        val meta = META_KEYS.associateWith { iniGet(iniText, it.lowercase()) ?: chart.meta(it) }
        val delay = iniGet(iniText, "delay")?.toIntOrNull()?.takeIf { it != 0 }
        val shift = delay ?: (chart.offsetSeconds * 1000).roundToInt()
        return Parsed(Document(chart, meta, shift, mode), iniText, midi, chartBytes != null && midBytes != null)
    }

    fun open(dir: SongDir) = io {
        val loaded = withContext(Dispatchers.IO) {
            val parsed = parse(dir) ?: error("No notes.chart or notes.mid in this folder.")
            val current = parsed.doc
            val draft = runCatching { parse(safety.draft(dir))?.doc }.getOrNull()
            Loaded(current, parsed.ini, draft?.takeIf { it != current }, parsed)
        }
        resetAudio()

        ini = loaded.ini
        isMidi = loaded.parsed.midi
        placeFlags = 0
        twoKick = false
        if (loaded.parsed.both) message = "Found both notes.chart and notes.mid. Editing notes.chart."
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

    fun importPackage(uri: android.net.Uri, sng: Boolean) = io {
        withContext(Dispatchers.IO) { if (sng) library.importSng(uri) else library.importZip(uri) }
        libraryVersion++
        message = "Song imported"
    }

    fun importMidi(uris: List<android.net.Uri>) = io {
        if (uris.isEmpty()) return@io
        var done = 0
        var failure: String? = null
        withContext(Dispatchers.IO) {
            for (uri in uris) {
                try {
                    library.importMidi(uri)
                    done++
                } catch (e: Exception) {
                    if (failure == null) failure = e.message ?: "Could not import a file"
                }
            }
        }
        libraryVersion++
        val problem = failure
        message = when {
            problem == null -> if (done == 1) "Song imported" else "$done songs imported"
            done == 0 -> problem
            else -> "Imported $done of ${uris.size}. $problem"
        }
    }

    fun exportPackage(dir: File, uri: android.net.Uri, sng: Boolean) = io {
        try {
            withContext(Dispatchers.IO) {
                if (sng) library.exportSng(dir, uri) { progress = it } else library.exportZip(dir, uri) { progress = it }
            }
        } finally {
            progress = null
        }
        message = "Song exported"
    }

    fun exportSong(dir: File, uri: android.net.Uri) = io {
        try {
            withContext(Dispatchers.IO) { library.export(dir, uri) { progress = it } }
        } finally {
            progress = null
        }
        message = "Song exported"
    }

    fun renameSong(dir: File, name: String) {
        if (name.isBlank()) return
        runCatching {
            val target = library.rename(dir, name)
            if (target != dir) safety.move(LocalDir(dir), LocalDir(target))
            libraryVersion++
        }.onFailure { message = it.message ?: "Could not rename" }
    }

    fun deleteSong(dir: File) {
        safety.clearDraft(LocalDir(dir))
        dir.deleteRecursively()
        libraryVersion++
    }

    private fun files(doc: Document, midi: Boolean = isMidi): Pair<ByteArray, String> {
        var chart = doc.chart.withMeta(doc.meta)
        var text = ini
        if (chart.tracks.keys.any { it.endsWith("Drums") }) {
            text = iniSet(text, "pro_drums", if (doc.drumMode == DrumMode.PRO) "True" else "False")
            text = iniSet(text, "five_lane_drums", if (doc.drumMode == DrumMode.FIVE) "True" else "False")
        }
        doc.meta.forEach { (key, value) -> text = iniSet(text, key.lowercase(), value) }
        if (doc.shiftMs != (chart.offsetSeconds * 1000).roundToInt()) chart = chart.withOffset(doc.shiftMs)
        if (doc.shiftMs != 0 || iniGet(text, "delay") != null) {
            text = iniSet(text, "delay", "${doc.shiftMs}")
        }
        if (midi) {
            val threshold = iniGet(text, "hopo_frequency")?.toIntOrNull() ?: (chart.resolution * 65 / 192)
            return MidiCodec.write(chart, doc.drumMode, threshold) to text
        }

        return chart.write().toByteArray() to text
    }

    private val fileName get() = if (isMidi) MID_FILE else CHART_FILE

    fun save(then: () -> Unit = {}) {
        val dir = song ?: return
        val doc = document
        io {
            val (chart, iniText) = files(doc)
            withContext(Dispatchers.IO) {
                safety.backupOnce(dir)
                dir.write(fileName, chart)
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
                draft.write(fileName, chart)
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
        runCatching { parse(safety.backup(dir)) }.getOrNull()?.let { parsed ->
            edit { parsed.doc }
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
        val existing = doc.chart.tracks[trackName]
        val sibling = if (isMidi && existing == null) {
            DIFFICULTIES.firstNotNullOfOrNull { doc.chart.tracks[it + instrument] }
        } else null
        val old = existing ?: Track(star = sibling?.star.orEmpty(), solos = sibling?.solos.orEmpty())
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

    fun toggleNote(tick: Int, lane: Int) = editTrack { it.toggleNote(tick, lane, flagsFor(lane)) }

    private fun flagsFor(lane: Int): Int {
        if (!isDrums || lane !in 1..5) return 0
        var flags = placeFlags and (ACCENT or GHOST)
        if (flags == ACCENT or GHOST) flags = ACCENT
        if (placeFlags and CYMBAL != 0 && drumMode == DrumMode.PRO && lane in 2..4) flags = flags or CYMBAL
        return flags
    }

    fun ghlPlaced(column: Int): List<Int> {
        val (black, white) = ghlLanes(column)
        return when (ghlPlace) {
            0 -> listOf(black)
            1 -> listOf(white)
            else -> listOf(black, white)
        }
    }

    fun toggleLanes(tick: Int, lanes: List<Int>) = editTrack { it.toggleLanes(tick, lanes) }

    fun sustainColumn(column: Int, tick: Int) = editTrack { it.sustainColumn(ghlLanes(column), tick) }

    fun toggleFlag(flag: Int) {
        val range = selection ?: return
        editTrack { it.toggleFlag(range, flag) }
    }

    fun setDrumMode(mode: DrumMode) {
        val doc = document
        if (mode == doc.drumMode) return
        if (doc.drumMode == DrumMode.FIVE && doc.chart.tracks.any { (name, t) ->
                name.endsWith("Drums") && t.notes.any { it.lane == 5 }
            }
        ) {
            message = "Remove the green (lane 5) drum notes before leaving 5-lane."
            return
        }
        edit { d ->
            val tracks = d.chart.tracks.mapValues { (name, t) -> if (name.endsWith("Drums")) t.forMode(mode) else t }
            d.copy(chart = d.chart.copy(tracks = tracks), drumMode = mode)
        }
        if (mode != DrumMode.PRO) placeFlags = placeFlags and CYMBAL.inv()
    }

    fun convertFormat(then: () -> Unit = {}) {
        val dir = song ?: return
        val toMidi = !isMidi
        val doc = document
        val converted = if (toMidi) doc else doc.copy(
            chart = doc.chart.copy(midi = null, tracks = doc.chart.tracks.filterKeys { it !in VOCAL_KEYS })
        )
        val old = fileName
        val next = if (toMidi) MID_FILE else CHART_FILE
        io {
            val (bytes, iniText) = files(converted, toMidi)
            withContext(Dispatchers.IO) {
                safety.backupOnce(dir)
                dir.write(next, bytes)
                dir.write(INI_FILE, iniText.toByteArray())
                dir.rename(old, "$old.bak")
                safety.clearDraft(dir)
            }
            isMidi = toMidi
            ini = iniText
            document = converted
            saved = converted
            if (!toMidi && isVocals) chooseInstrument(INSTRUMENTS.keys.first())
            message = "Converted to $next. The old file is kept as $old.bak."
            then()
        }
    }

    fun removeNote(tick: Int, lane: Int) = editTrack { it.removeNote(tick, lane) }

    private val res get() = document.chart.resolution

    fun chooseInstrument(key: String) {
        if (key in VOCAL_KEYS && !isMidi) {
            pendingInstrument = key
            toolDialog = "vocalconvert"
            return
        }
        instrument = key
        clearSelection()
        vNote = null
        vPhrase = null
        if (key in VOCAL_KEYS) {
            selectMode = false
            syncMode = false
            preview = false
        }
    }

    fun confirmVocalConvert() {
        val key = pendingInstrument ?: return
        toolDialog = null
        convertFormat { chooseInstrument(key) }
    }

    fun fitVocalRange(rows: Int) {
        val pitched = track.notes.filter { !Vocals.isPercussion(it) }
        if (pitched.isEmpty()) return
        val high = pitched.maxOf { it.lane }
        val low = pitched.minOf { it.lane }
        val top = if (high - low + 1 <= rows) high + (rows - (high - low + 1)) / 2 + 1 else high + 1
        vTop = top.coerceIn(VOCAL_LOW + rows - 1, VOCAL_HIGH)
    }

    fun previewPitch(pitch: Int) {
        if (!tonePreview || playing || pitch !in VOCAL_LOW..VOCAL_HIGH) return
        runCatching { engine.beep(pitchHz(pitch)) }
    }

    private fun findVocal(tick: Int, perc: Boolean) =
        track.notes.firstOrNull { it.tick == tick && Vocals.isPercussion(it) == perc }

    fun addVocalNote(tick: Int, pitch: Int) {
        val perc = pitch == PERC_SHOWN
        val text = if (perc) "" else lyricQueue.firstOrNull().orEmpty()
        val length = if (perc) maxOf(res / 8, 1) else Vocals.defaultLength(res, snap)
        editTrack { Vocals.put(it, Note(tick, pitch, length, 0, text), res) }
        if (!perc && lyricQueue.isNotEmpty()) lyricQueue = lyricQueue.drop(1)
        vNote = findVocal(tick, perc)
        vPhrase = null
        previewPitch(pitch)
    }

    fun selectVocalNote(note: Note?) {
        vNote = note
        vPhrase = null
        if (note != null && Vocals.hasTone(note)) previewPitch(note.lane)
    }

    fun moveVocalNote(note: Note, tick: Int, pitch: Int) {
        editTrack { Vocals.move(it, note, tick, pitch, res) }
        vNote = findVocal(tick.coerceAtLeast(0), Vocals.isPercussion(note))
        previewPitch(pitch)
    }

    fun resizeVocalNote(note: Note, length: Int) {
        editTrack { Vocals.resize(it, note, length, res) }
        vNote = findVocal(note.tick, false)
    }

    fun setVocalText(note: Note, text: String) {
        editTrack { Vocals.setText(it, note, text) }
        vNote = note.copy(text = text)
    }

    fun toggleVocalNonPitched() {
        val note = vNote ?: return
        setVocalText(note, Vocals.toggleNonPitched(note.text))
    }

    fun toggleVocalHidden() {
        val note = vNote ?: return
        editTrack { Vocals.toggleHidden(it, note) }
        vNote = findVocal(note.tick, true)
    }

    fun deleteVocalNote() {
        val note = vNote ?: return
        editTrack { Vocals.remove(it, note) }
        vNote = null
    }

    fun selectNextVocalNote(): Boolean {
        val current = vNote ?: return false
        val next = track.notes.filter { !Vocals.isPercussion(it) && it.tick > current.tick }
            .minByOrNull { it.tick } ?: return false
        vNote = next
        cursor = next.tick.toFloat()
        return true
    }

    fun addVocalPhrase(tick: Int) {
        val kind = vocalKind
        if (kind == 0) return
        editTrack { Vocals.addPhrase(it, kind, Span(tick, res * 4)) }
        vPhrase = Vocals.phrases(track, kind).firstOrNull { it.tick == tick }
        vNote = null
    }

    fun selectVocalPhrase(span: Span?) {
        vPhrase = span
        vNote = null
    }

    fun resizeVocalPhrase(span: Span, end: Int) {
        val kind = vocalKind
        editTrack { Vocals.resizePhrase(it, kind, span, end, res) }
        vPhrase = Vocals.phrases(track, kind).firstOrNull { it.tick == span.tick }
    }

    fun deleteVocalPhrase() {
        val span = vPhrase ?: return
        val kind = vocalKind
        editTrack { Vocals.removePhrase(it, kind, span) }
        vPhrase = null
    }

    fun toggleVocalStar() {
        val span = vPhrase ?: return
        if (vocalKind != 1) return
        editTrack { Vocals.toggleStar(it, span) }
    }

    fun autoPhrases() {
        val kind = vocalKind
        if (kind == 0) return
        editTrack { Vocals.autoPhrases(it, kind, res * 2) }
        vPhrase = null
    }

    fun fillLyrics(lines: List<List<String>>, makePhrases: Boolean): Int {
        val from = cursor.roundToInt().coerceAtLeast(0)
        val kind = if (makePhrases) vocalKind else 0
        val used = Lyrics.assign(track, lines, from, kind, true).second
        editTrack { Lyrics.assign(it, lines, from, kind, true).first }
        vNote = vNote?.let { n -> track.notes.firstOrNull { it.tick == n.tick && it.lane == n.lane } }
        return used
    }

    fun queueLyrics(lines: List<List<String>>) {
        lyricQueue = lines.flatten()
    }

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
        clipDrums = isDrums
        clipGhl = isGhl
        clipboard = track.extract(range) to (range.last - range.first + step)
        message = "Copied"
    }

    fun cut() {
        copy()
        delete()
    }

    fun paste() {
        val (clip, length) = clipboard ?: return
        val drums = clipDrums
        if (drums != isDrums) {
            message = "Drum parts and fretted parts can't be pasted into each other."
            return
        }
        if (clipGhl != isGhl) {
            message = "6-fret parts and 5-fret parts can't be pasted into each other."
            return
        }
        val at = document.chart.snap(cursor, snap)
        val mode = drumMode
        val fitted = if (!drums) clip else clip.copy(
            notes = clip.notes.filter { mode == DrumMode.FIVE || it.lane != 5 }
        ).forMode(mode)
        editTrack { it.paste(fitted, at, length) }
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
        editSpans { t ->
            val hit = t.star.filter {
                it.tick <= range.last && it.tick + maxOf(it.length, 1) > range.first
            }
            if (hit.isNotEmpty()) t.copy(star = t.star - hit.toSet())
            else t.copy(star = t.star + Span(range.first, range.last - range.first + step))
        }
    }

    private fun editSpans(change: (Track) -> Track) = edit { doc ->
        val old = doc.chart.tracks[trackName] ?: Track()
        val new = change(old)
        if (new == old) return@edit doc
        var tracks = doc.chart.tracks + (trackName to new)
        if (isMidi) {
            for (d in DIFFICULTIES) {
                val key = d + instrument
                val other = tracks[key]
                if (key != trackName && other != null) tracks = tracks + (key to other.copy(star = new.star, solos = new.solos))
            }
        }
        doc.copy(chart = doc.chart.copy(tracks = tracks))
    }

    fun toggleSolo() {
        val range = selection ?: return
        editSpans { t ->
            val hit = t.solos.filter { it.tick <= range.last && it.tick + it.length >= range.first }
            if (hit.isNotEmpty()) t.copy(solos = t.solos - hit.toSet())
            else t.copy(solos = t.solos + Span(range.first, range.last - range.first))
        }
    }
}