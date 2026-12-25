package com.keiranhaas.chartsmith

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest

const val CHART_FILE = "notes.chart"
const val INI_FILE = "song.ini"

interface SongDir {
    val name: String
    val key: String
    fun files(): List<String>
    fun read(file: String): ByteArray?
    fun write(file: String, bytes: ByteArray)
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

    fun import(uri: Uri) {
        val source = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
        val files = source.listFiles().filter { it.isFile }
        if (files.none { it.name.equals(CHART_FILE, true) || it.name.equals("notes.mid", true) }) {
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

    fun export(song: File, uri: Uri) {
        val parent = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Folder unavailable")
        val folder = parent.createDirectory(song.name) ?: throw IOException("Could not create folder")
        for (file in song.listFiles().orEmpty().filter { it.isFile }) {
            val out = folder.createFile("application/octet-stream", file.name)
                ?: throw IOException("Could not create ${file.name}")
            context.contentResolver.openOutputStream(out.uri)?.use { output ->
                file.inputStream().use { it.copyTo(output) }
            }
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
        for (file in listOf(CHART_FILE, INI_FILE)) {
            if (target.read(file) == null) song.read(file)?.let { target.write(file, it) }
        }
    }

    fun clearDraft(song: SongDir) {
        File(drafts, id(song.key)).deleteRecursively()
    }
}