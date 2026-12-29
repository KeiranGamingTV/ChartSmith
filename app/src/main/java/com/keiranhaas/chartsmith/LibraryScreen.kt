package com.keiranhaas.chartsmith

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.material3.Icon
import androidx.compose.ui.text.style.TextOverflow

@Composable
fun LibraryScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("chartsmith", Context.MODE_PRIVATE) }
    var root by remember { mutableStateOf(prefs.getString("root", null)) }
    var browsing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var exportPath by rememberSaveable { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<File?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }
    var renaming by remember { mutableStateOf<File?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val songs = remember(vm.libraryVersion) { vm.library.songs() }
    val shown = remember(songs, query) { songs.filter { it.name.contains(query.trim(), true) } }

    val pickRoot = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            prefs.edit().putString("root", uri.toString()).apply()
            root = uri.toString()
            browsing = true
        }
    }
    val pickImport = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if (uri != null) vm.importSong(uri)
    }
    val pickExport = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        val path = exportPath
        if (uri != null && path != null) vm.exportSong(File(path), uri)
    }
    val pickZip = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) vm.importPackage(uri, false)
    }
    val pickSng = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) vm.importPackage(uri, true)
    }
    val pickMid = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importMidi(uris)
    }
    val saveZip = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        val path = exportPath
        if (uri != null && path != null) vm.exportPackage(File(path), uri, false)
    }
    val saveSng = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        val path = exportPath
        if (uri != null && path != null) vm.exportPackage(File(path), uri, true)
    }

    val current = root
    if (browsing && current != null) {
        FolderBrowser(vm, Uri.parse(current), { pickRoot.launch(null) }) { browsing = false }
        return
    }

        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("ChartSmith", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            Box {
                TextButton({ importing = true }) { Text("Import") }
                DropdownMenu(importing, { importing = false }) {
                    DropdownMenuItem({ Text("Song folder") }, {
                        importing = false
                        pickImport.launch(null)
                    })
                    DropdownMenuItem({ Text(".zip file") }, {
                        importing = false
                        pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    })
                    DropdownMenuItem({ Text(".sng file") }, {
                        importing = false
                        pickSng.launch(arrayOf("*/*"))
                    })
                    DropdownMenuItem({ Text(".mid file(s)") }, {
                        importing = false
                        pickMid.launch(arrayOf("*/*"))
                    })
                }
            }
            TextButton({ if (root == null) pickRoot.launch(null) else browsing = true }) { Text("Songs folder") }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.weight(1f),
                placeholder = { Text("Search songs") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) IconBtn(AppIcons.Close, "Clear search") { query = "" }
                }
            )
            Button({ naming = true }) {
                Icon(AppIcons.Add, null)
                Text("New", Modifier.padding(start = 4.dp))
            }
        }
        if (songs.isEmpty()) {
            Text("No songs yet. Create one or import a song.", Modifier.padding(vertical = 16.dp))
        } else if (shown.isEmpty()) {
            Text("No songs match \"$query\".", Modifier.padding(vertical = 16.dp))
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.path }) { dir ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.open(LocalDir(dir)) }.padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                        Text(dir.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            details(dir),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconBtn(AppIcons.More, "Song options") { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Export…") }, {
                                menu = false
                                exportPath = dir.path
                                exporting = dir
                            })
                            DropdownMenuItem({ Text("Rename…") }, {
                                menu = false
                                renaming = dir
                            })
                            DropdownMenuItem({ Text("Delete…") }, {
                                menu = false
                                deleting = dir
                            })
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }

    renaming?.let { dir ->
        var name by remember(dir) { mutableStateOf(dir.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename song") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Song name") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    renaming = null
                    vm.renameSong(dir, name)
                }, enabled = name.isNotBlank()) { Text("Rename") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } }
        )
    }

    if (naming) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("New song") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Song name") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    naming = false
                    vm.create(name)
                }) { Text("Create") }
            },
            dismissButton = { TextButton({ naming = false }) { Text("Cancel") } }
        )
    }

    exporting?.let { dir ->
        AlertDialog(
            onDismissRequest = { exporting = null },
            title = { Text("Export ${dir.name}") },
            text = {
                Column {
                    TextButton({
                        exporting = null
                        pickExport.launch(null)
                    }) { Text("To a folder") }
                    TextButton({
                        exporting = null
                        saveZip.launch("${dir.name}.zip")
                    }) { Text("As a .zip") }
                    TextButton({
                        exporting = null
                        saveSng.launch("${dir.name}.sng")
                    }) { Text("As a .sng") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ exporting = null }) { Text("Cancel") } }
        )
    }

    deleting?.let { dir ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${dir.name}?") },
            text = { Text("This removes the library copy and cannot be undone.") },
            confirmButton = {
                TextButton({
                    vm.deleteSong(dir)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun FolderBrowser(
    vm: EditorViewModel,
    root: Uri,
    onChange: () -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    var path by remember(root) {
        mutableStateOf(listOfNotNull(DocumentFile.fromTreeUri(context, root)))
    }
    var folders by remember { mutableStateOf<List<Pair<String, DocumentFile>>?>(null) }
    val here = path.lastOrNull()

    LaunchedEffect(here?.uri) {
        folders = null
        folders = withContext(Dispatchers.IO) {
            runCatching {
                here?.listFiles().orEmpty()
                    .filter { it.isDirectory }
                    .map { (it.name ?: "?") to it }
                    .sortedBy { it.first.lowercase() }
            }.getOrDefault(emptyList())
        }
    }

    fun up() {
        if (path.size > 1) path = path.dropLast(1) else onExit()
    }
    BackHandler { up() }

        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(AppIcons.Back, "Back") { up() }
            Text(
                here?.name ?: "Folder unavailable",
                Modifier.weight(1f).padding(horizontal = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium
            )
            TextButton(onChange) { Text("Change folder") }
        }
        if (here != null) {
            Button({ vm.open(TreeDir(context, here)) }, Modifier.fillMaxWidth()) { Text("Open this folder as a song") }
        }
        val list = folders
        if (list == null) Text("Loading…")
        LazyColumn {
            items(list.orEmpty()) { (name, folder) ->
                Text(
                    name,
                    Modifier.fillMaxWidth().clickable { path = path + folder }.padding(vertical = 14.dp)
                )
                HorizontalDivider()
            }
        }
    }
}

private fun details(dir: File): String {
    val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
    val kind = when {
        files.any { it.name.equals(MID_FILE, true) } -> ".mid"
        files.any { it.name.equals(CHART_FILE, true) } -> ".chart"
        else -> "No chart"
    }
    val edited = files.maxOfOrNull { it.lastModified() } ?: dir.lastModified()
    val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(edited))
    return "$kind · Edited $date"
}