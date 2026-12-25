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

@Composable
fun LibraryScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("chartsmith", Context.MODE_PRIVATE) }
    var root by remember { mutableStateOf(prefs.getString("root", null)) }
    var browsing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var exportPath by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }
    val songs = remember(vm.libraryVersion) { vm.library.songs() }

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

    val current = root
    if (browsing && current != null) {
        FolderBrowser(vm, Uri.parse(current), { pickRoot.launch(null) }) { browsing = false }
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("ChartSmith", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ naming = true }) { Text("New") }
            OutlinedButton({ pickImport.launch(null) }) { Text("Import") }
            OutlinedButton({ if (root == null) pickRoot.launch(null) else browsing = true }) {
                Text("Songs folder")
            }
        }
        Text("Library", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        if (songs.isEmpty()) Text("No songs yet. Create one or import a song folder.")
        LazyColumn {
            items(songs, key = { it.path }) { dir ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.open(LocalDir(dir)) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(dir.name, Modifier.weight(1f).padding(vertical = 14.dp))
                    TextButton({
                        exportPath = dir.path
                        pickExport.launch(null)
                    }) { Text("Export") }
                    TextButton({ deleting = dir }) { Text("Delete") }
                }
                HorizontalDivider()
            }
        }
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

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ up() }) { Text("Back") }
            Text(here?.name ?: "Folder unavailable", Modifier.weight(1f))
            TextButton(onChange) { Text("Change") }
        }
        if (here != null) {
            Button({ vm.open(TreeDir(context, here)) }) { Text("Open this folder as a song") }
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