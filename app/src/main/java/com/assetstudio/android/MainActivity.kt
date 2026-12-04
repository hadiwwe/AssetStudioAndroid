package com.assetstudio.android

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.assetstudio.unity.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AssetStudioApp() }
    }
}

private data class FileResult(val uri: Uri, val name: String, val inspection: UnityInspection?, val error: String? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssetStudioApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<FileResult>>(emptyList()) }
    var selected by remember { mutableIntStateOf(-1) }
    var bundle by remember { mutableStateOf<UnityFsBundle?>(null) }
    var pendingNode by remember { mutableStateOf<UnityFsNode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("یک APK یا UnityFS Bundle انتخاب کن.") }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            busy = true
            scope.launch {
                val scanned = withContext(Dispatchers.IO) {
                    uris.map { uri ->
                        val name = runCatching {
                            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                                val col = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (c.moveToFirst() && col >= 0) c.getString(col) else null
                            }
                        }.getOrNull() ?: (uri.lastPathSegment ?: "file")
                        runCatching {
                            val stream = context.contentResolver.openInputStream(uri) ?: error("Cannot open file")
                            FileResult(uri, name, stream.use { AssetInputInspector.inspect(name, it) })
                        }.getOrElse { FileResult(uri, name, null, it.message ?: "Inspection failed") }
                    }
                }
                files = scanned
                selected = if (scanned.isEmpty()) -1 else 0
                bundle = (scanned.firstOrNull()?.inspection as? UnityInspection.UnityFs)?.bundle
                busy = false
                status = "بررسی تمام شد: " + scanned.size + " فایل"
            }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target ->
        val b = bundle
        val n = pendingNode
        if (target != null && b != null && n != null) {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = UnityFsReader.extractNode(b, n)
                        context.contentResolver.openOutputStream(target)?.use { it.write(bytes) }
                            ?: error("Cannot open output")
                        bytes.size
                    }
                }
                busy = false
                status = result.fold(
                    { "استخراج موفق؛ " + it + " بایت ذخیره شد." },
                    { "خطا: " + (it.message ?: "unknown") }
                )
                pendingNode = null
            }
        }
    }

    val current = files.getOrNull(selected)
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF80CBC4),
        secondary = Color(0xFFFFB74D),
        background = Color(0xFF0D1117),
        surface = Color(0xFF161B22)
    )) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("AssetStudio Android") },
                    actions = {
                        TextButton(onClick = { importer.launch(arrayOf("*/*")) }, enabled = !busy) {
                            Text("IMPORT")
                        }
                    }
                )
            },
            containerColor = MaterialTheme.colorScheme.background
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Unity Asset Explorer", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Text("بررسی APK و UnityFS، نمایش فایل‌های داخل Bundle و استخراج هر فایل به حافظه دستگاه.")
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { importer.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("انتخاب فایل یا چند فایل")
                        }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(status, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                if (files.isNotEmpty()) {
                    Text("فایل‌های واردشده: " + files.size, style = MaterialTheme.typography.titleMedium)
                    LazyColumn(Modifier.weight(0.38f)) {
                        items(files) { file ->
                            val index = files.indexOf(file)
                            ListItem(
                                headlineContent = { Text(file.name) },
                                supportingContent = {
                                    Text(file.error ?: when (val x = file.inspection) {
                                        is UnityInspection.Apk -> "APK • " + x.totalEntries + " entries"
                                        is UnityInspection.UnityFs -> "UnityFS • " + x.bundle.nodes.size + " entries"
                                        is UnityInspection.Unknown -> x.reason
                                        null -> "Unknown"
                                    })
                                },
                                modifier = Modifier.clickable {
                                    selected = index
                                    bundle = (file.inspection as? UnityInspection.UnityFs)?.bundle
                                }
                            )
                            HorizontalDivider()
                        }
                    }
                }
                when (val info = current?.inspection) {
                    is UnityInspection.UnityFs -> {
                        Text("Bundle entries (" + info.bundle.nodes.size + ")", style = MaterialTheme.typography.titleMedium)
                        Text("Unity " + info.bundle.header.engineVersion + " • Format " + info.bundle.header.formatVersion)
                        LazyColumn(Modifier.weight(0.62f)) {
                            items(info.bundle.nodes) { node ->
                                ListItem(
                                    headlineContent = { Text(node.path) },
                                    supportingContent = { Text(node.size.toString() + " bytes") },
                                    trailingContent = {
                                        TextButton(onClick = {
                                            pendingNode = node
                                            exporter.launch(node.path.substringAfterLast('/').ifBlank { "asset.bin" })
                                        }) { Text("EXPORT") }
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                    is UnityInspection.Apk -> {
                        Text("Unity paths in APK", style = MaterialTheme.typography.titleMedium)
                        LazyColumn(Modifier.weight(0.62f)) {
                            items(info.unityCandidates) { path ->
                                Text(path, Modifier.padding(vertical = 5.dp))
                                HorizontalDivider()
                            }
                        }
                    }
                    is UnityInspection.Unknown -> Text(info.reason)
                    null -> Text(current?.error ?: "فایلی برای نمایش انتخاب نشده است.")
                }
            }
        }
    }
}
