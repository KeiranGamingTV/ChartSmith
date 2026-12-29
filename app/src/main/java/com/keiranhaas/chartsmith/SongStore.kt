package com.keiranhaas.chartsmith

import android.content.Context
import android.media.MediaExtractor
import java.io.InputStream
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import android.provider.OpenableColumns

const val CHART_FILE = "notes.chart"
const val MID_FILE = "notes.mid"
const val INI_FILE = "song.ini"
val AUDIO_EXTENSIONS = setOf("ogg", "opus", "mp3", "wav", "flac", "m4a")
private val STEM_NAMES = setOf(
    "song", "guitar", "bass", "rhythm", "keys", "drums", "drums_1", "drums_2", "drums_3",
    "drums_4", "vocals", "vocals_1", "vocals_2", "crowd"
)

fun isStem(file: String) = file.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS &&
    file.substringBeforeLast('.').lowercase() in STEM_NAMES

class AudioFile(val name: String, val stamp: String, val open: (MediaExtractor) -> Unit)

interface SongDir {
    val name: String
    val key: String
    fun files(): List<String>
    fun read(file: String): ByteArray?
    fun write(file: String, bytes: ByteArray)
    fun rename(file: String, to: String)
    fun audio(): List<AudioFile>
    fun addAudio(stem: String, extension: String, input: InputStream)
}

class LocalDir(private val dir: File) : SongDir {
    override val name: String get() = dir.name
    override val key: String get() = dir.absolutePath
    override fun files() = dir.listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()

    private fun find(file: String) = dir.listFiles()?.firstOrNull { it.name.equals(file, true) }

    override fun read(file: String) = find(file)?.readBytes()

    override fun write(file: String, bytes: ByteArray) {
        dir.mkdirs()
        val target = find(file) ?: File(dir, file)
        val temp = File(dir, "$file.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) throw IOException("Could not write $file")
    }

    override fun rename(file: String, to: String) {
        val source = find(file) ?: return
        val target = File(dir, to)
        target.delete()
        if (!source.renameTo(target)) throw IOException("Could not rename $file")
    }

    override fun audio() = dir.listFiles().orEmpty()
        .filter { it.isFile && isStem(it.name) }
        .sortedBy { it.name }
        .map { file ->
            AudioFile(file.name, "${file.absolutePath}:${file.length()}:${file.lastModified()}") {
                it.setDataSource(file.absolutePath)
            }
        }

    override fun addAudio(stem: String, extension: String, input: InputStream) {
        dir.mkdirs()
        val temp = File(dir, "$stem.$extension.tmp")
        temp.outputStream().use { input.copyTo(it) }
        dir.listFiles().orEmpty()
            .filter { isStem(it.name) && it.nameWithoutExtension.equals(stem, true) }
            .forEach { it.renameTo(File(dir, "${it.name}.${System.currentTimeMillis()}.old")) }
        if (!temp.renameTo(File(dir, "$stem.$extension"))) throw IOException("Could not add the audio")
    }
}

class TreeDir(private val context: Context, private val dir: DocumentFile) : SongDir {
    override val name: String get() = dir.name ?: "Song"
    override val key: String get() = dir.uri.toString()
    override fun files() = dir.listFiles().filter { it.isFile }.mapNotNull { it.name }

    private fun find(file: String) =
        dir.listFiles().firstOrNull { it.name.equals(file, true) }

    override fun read(file: String): ByteArray? {
        val doc = find(file) ?: return null
        return context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
    }

    override fun write(file: String, bytes: ByteArray) {
        val doc = find(file) ?: dir.createFile("application/octet-stream", file)
            ?: throw IOException("Could not create $file")
        context.contentResolver.openOutputStream(doc.uri, "wt")?.use { it.write(bytes) }
            ?: throw IOException("Could not write $file")
    }

    override fun rename(file: String, to: String) {
        val source = find(file) ?: return
        find(to)?.delete()
        if (!source.renameTo(to)) throw IOException("Could not rename $file")
    }

    override fun audio() = dir.listFiles()
        .filter { it.isFile && isStem(it.name.orEmpty()) }
        .sortedBy { it.name }
        .map { file ->
            AudioFile(file.name.orEmpty(), "${file.uri}:${file.length()}:${file.lastModified()}") {
                it.setDataSource(context, file.uri, null)
            }
        }

    override fun addAudio(stem: String, extension: String, input: InputStream) {
        val temp = dir.createFile("application/octet-stream", "$stem.$extension.tmp")
            ?: throw IOException("Could not add the audio")
        context.contentResolver.openOutputStream(temp.uri)?.use { input.copyTo(it) }
            ?: throw IOException("Could not add the audio")
        dir.listFiles()
            .filter { isStem(it.name.orEmpty()) && it.name!!.substringBeforeLast('.').equals(stem, true) }
            .forEach { it.renameTo("${it.name}.${System.currentTimeMillis()}.old") }
        if (!temp.renameTo("$stem.$extension")) throw IOException("Could not add the audio")
    }
}

fun decode(bytes: ByteArray): String {
    val utf16 = bytes.size >= 2 &&
        ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
            (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
    return String(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8).removePrefix("\uFEFF")
}

fun iniGet(text: String, key: String): String? = text.lineSequence()
    .map { it.split("=", limit = 2) }
    .firstOrNull { it.size == 2 && it[0].trim().equals(key, true) }
    ?.get(1)?.trim()

fun iniSet(text: String, key: String, value: String): String {
    val lines = text.lines().dropLastWhile { it.isBlank() }.toMutableList()
    var section = lines.indexOfFirst { it.trim().equals("[song]", true) }
    if (section < 0) {
        lines.add(0, "[song]")
        section = 0
    }
    val line = "$key = ${value.replace("\n", " ")}"
    val index = lines.indexOfFirst { it.substringBefore("=").trim().equals(key, true) }
    if (index >= 0) lines[index] = line
    else if (value.isNotEmpty()) lines.add(section + 1, line)
    return lines.joinToString("\r\n", postfix = "\r\n")
}

private const val MAX_IMPORT = 3L * 1024 * 1024 * 1024

class Library(private val context: Context) {
    private val root = File(context.filesDir, "library")

    fun songs(): List<File> =
        root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }.orEmpty()

    fun newFolder(name: String): File {
        val base = safeName(name)
        var dir = File(root, base)
        var count = 2
        while (dir.exists()) dir = File(root, "$base ($count)").also { count++ }
        if (!dir.mkdirs()) throw IOException("Could not create the song folder")
        return dir
    }

    fun rename(dir: File, name: String): File {
        val base = safeName(name)
        if (base == dir.name) return dir
        val target = File(root, base)
        if (target.exists() && !target.name.equals(dir.name, true)) throw IOException("A song named \"$base\" already exists")
        if (!dir.renameTo(target)) throw IOException("Could not rename the song")
        return target
    }

    fun import(uri: Uri) {
        val source = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
        val files = source.listFiles().filter { it.isFile }
        if (files.none { it.name.equals(CHART_FILE, true) || it.name.equals(MID_FILE, true) }) {
            throw IOException("That folder has no notes.chart or notes.mid")
        }
        val target = newFolder(source.name ?: "Imported song")
        for (file in files) {
            val out = File(target, safeName(file.name ?: continue))
            context.contentResolver.openInputStream(file.uri)?.use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
        }
    }

    private fun encodeStems(song: File, work: File, progress: (String) -> Unit): Map<String, File> {
        work.deleteRecursively()
        work.mkdirs()
        val loader = AudioLoader(context)
        val stems = LocalDir(song).audio().sortedBy { it.name.lowercase() }
        val result = LinkedHashMap<String, File>()
        val byBase = HashMap<String, File>()
        val todo = stems.distinctBy { it.name.substringBeforeLast('.').lowercase() }
        todo.forEachIndexed { index, audio ->
            val target = File(work, audio.name.substringBeforeLast('.') + ".mp3")
            val label = "Encoding ${target.name} (${index + 1}/${todo.size})"
            progress(label)
            val stem = loader.load(audio) { false }
            var last = -1
            target.outputStream().buffered().use { out ->
                Mp3.encode(stem.pcm, stem.frames, out, { fraction ->
                    val percent = (fraction * 100).toInt()
                    if (percent != last) {
                        last = percent
                        progress("$label $percent%")
                    }
                })
            }
            byBase[audio.name.substringBeforeLast('.').lowercase()] = target
        }
        for (audio in stems) result[audio.name] = byBase.getValue(audio.name.substringBeforeLast('.').lowercase())
        return result
    }

    private fun withMp3(song: File, progress: (String) -> Unit, block: (List<Pair<String, File>>) -> Unit) {
        val work = File(context.cacheDir, "export")
        try {
            val encoded = encodeStems(song, work, progress)
            val files = song.listFiles().orEmpty()
                .filter { it.isFile && isPackable(it.name) && it.name !in encoded }
                .map { it.name to it } + encoded.values.distinct().map { it.name to it }
            progress("Writing…")
            block(files.sortedBy { it.first })
        } finally {
            work.deleteRecursively()
        }
    }

    fun export(song: File, uri: Uri, progress: (String) -> Unit) {
        val parent = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
        withMp3(song, progress) { files ->
            val folder = parent.createDirectory(song.name) ?: throw IOException("Could not create folder")
            for ((name, file) in files) {
                val out = folder.createFile("application/octet-stream", name)
                    ?: throw IOException("Could not create $name")
                context.contentResolver.openOutputStream(out.uri)?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                }
            }
        }
    }

    private fun packFiles(files: List<Pair<String, File>>) =
        files.map { (name, file) -> PackFile(name, file.length()) { file.inputStream() } }

    private fun requireSong(files: List<PackFile>) {
        if (files.none { it.name.equals(CHART_FILE, true) || it.name.equals(MID_FILE, true) }) {
            throw IOException("This song has no notes.chart or notes.mid")
        }
    }

    fun exportZip(song: File, uri: Uri, progress: (String) -> Unit) {
        withMp3(song, progress) { found ->
            val files = packFiles(found)
            requireSong(files)
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not write the file")
            out.use { Zips.write(it, safeName(song.name), files) }
        }
    }

    fun exportSng(song: File, uri: Uri, progress: (String) -> Unit) {
        withMp3(song, progress) { found ->
            val files = packFiles(found.filter { !it.first.equals(INI_FILE, true) })
            requireSong(files)
            val ini = File(song, INI_FILE).takeIf { it.exists() }?.readBytes()?.let(::decode).orEmpty()
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not write the file")
            out.use { Sng.write(it, iniPairs(ini), files) }
        }
    }

    fun importZip(uri: Uri) {
        val temp = File(context.cacheDir, "import.zip")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { input.copyTo(it) }
            } ?: throw IOException("File unavailable")
            java.util.zip.ZipFile(temp).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
                val root = songRoot(entries.map { it.name })
                    ?: throw IOException("That zip has no notes.chart or notes.mid")
                val chosen = entries.filter {
                    val name = it.name.replace('\\', '/')
                    name.startsWith(root) && !name.removePrefix(root).contains('/') &&
                        isPackable(name.removePrefix(root))
                }
                val title = root.trimEnd('/').substringAfterLast('/')
                    .ifEmpty { uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported song" }
                val target = newFolder(title)
                try {
                    var total = 0L
                    for (entry in chosen) {
                        val file = File(target, safeName(entry.name.replace('\\', '/').substringAfterLast('/')))
                        zip.getInputStream(entry).use { input ->
                            file.outputStream().use { output ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > MAX_IMPORT) throw IOException("That zip is too large")
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    target.deleteRecursively()
                    throw e
                }
            }
        } finally {
            temp.delete()
        }
    }

    fun importSng(uri: Uri) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("File unavailable")
        var target: File? = null
        try {
            input.buffered().use { stream ->
                var meta = emptyList<Pair<String, String>>()
                var total = 0L
                Sng.read(stream, { meta = it }) { name, length, content ->
                    total += length
                    if (total > MAX_IMPORT) throw IOException("That .sng is too large")
                    val dir = target ?: newFolder(
                        meta.firstOrNull { it.first.equals("name", true) }?.second.orEmpty().ifBlank { "Imported song" }
                    ).also { target = it }
                    val clean = name.replace('\\', '/').substringAfterLast('/')
                    if (isPackable(clean)) File(dir, safeName(clean)).outputStream().use { content.copyTo(it) }
                }
                val dir = target ?: throw IOException("That .sng has no files")
                if (File(dir, CHART_FILE).exists() || File(dir, MID_FILE).exists()) {
                    File(dir, INI_FILE).writeText(iniFromPairs(meta))
                } else {
                    throw IOException("That .sng has no notes.chart or notes.mid")
                }
            }
        } catch (e: Exception) {
            target?.deleteRecursively()
            throw e
        }
    }

    fun importMidi(uri: Uri) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > MidiImport.MAX_BYTES) throw IOException("That file is too large to be a MIDI chart")
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: throw IOException("File unavailable")
        MidiImport.check(bytes)
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val title = MidiImport.title(name ?: uri.lastPathSegment?.substringAfterLast('/'))
        val folder = newFolder(title)
        try {
            val dir = LocalDir(folder)
            dir.write(MID_FILE, bytes)
            dir.write(INI_FILE, iniSet("", "name", title).toByteArray())
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }

    private fun safeName(name: String) =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trim('.').ifEmpty { "Song" }
}

class Safety(context: Context) {
    private val backups = File(context.filesDir, "backups")
    private val drafts = File(context.filesDir, "drafts")

    private fun id(key: String) = MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    fun draft(song: SongDir) = LocalDir(File(drafts, id(song.key)))

    fun backup(song: SongDir) = LocalDir(File(backups, id(song.key)))

    fun backupOnce(song: SongDir) {
        val target = backup(song)
        for (file in listOf(CHART_FILE, MID_FILE, INI_FILE)) {
            if (target.read(file) == null) song.read(file)?.let { target.write(file, it) }
        }
    }

    fun move(from: SongDir, to: SongDir) {
        File(drafts, id(from.key)).renameTo(File(drafts, id(to.key)))
        File(backups, id(from.key)).renameTo(File(backups, id(to.key)))
    }

    fun clearDraft(song: SongDir) {
        File(drafts, id(song.key)).deleteRecursively()
    }
}