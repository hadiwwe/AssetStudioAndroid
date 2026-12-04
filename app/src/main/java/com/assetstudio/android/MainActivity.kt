package com.assetstudio.android

import android.net.Uri
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
private data class PendingSerializedExport(
    val uri: Uri?,
    val sourceBytes: ByteArray?,
    val header: SerializedFileHeader,
    val objectInfo: SerializedObjectInfo
)
private data class PendingArchiveExport(val uri: Uri?, val sourceBytes: ByteArray?, val entryName: String)
private data class PendingRawExport(val uri: Uri?, val sourceBytes: ByteArray?, val fileName: String)
private data class PendingMediaExport(val fileName: String, val bytes: ByteArray, val format: String)
private data class MediaImagePreview(val name: String, val image: ImageBitmap, val format: String)
private data class ResolvedMediaPayload(
    val fields: Map<String, Any?>,
    val format: String,
    val bytes: ByteArray
)

/**
 * Reads inline media first, then resolves Unity StreamingInfo against imported
 * companion files such as .resS and .resource. Ambiguous matches are rejected.
 */
private fun resolveMediaPayload(
    context: android.content.Context,
    importedFiles: List<FileResult>,
    sourceBytes: ByteArray?,
    sourceUri: Uri?,
    header: SerializedFileHeader,
    objectInfo: SerializedObjectInfo,
    typeInfo: SerializedTypeInfo
): ResolvedMediaPayload {
    fun openSerialized() = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
        ?: sourceUri?.let { context.contentResolver.openInputStream(it) }
        ?: error("Cannot open SerializedFile")
    val fields = openSerialized().use {
        SerializedObjectDecoder.decodeObjectFields(it, header, objectInfo, typeInfo).fields
    }
    val inline = openSerialized().use {
        SerializedObjectDecoder.extractMediaPayload(it, header, objectInfo, typeInfo)
    }
    if (inline.second.isNotEmpty()) return ResolvedMediaPayload(fields, inline.first, inline.second)

    val stream = SerializedObjectDecoder.findStreamedResource(fields)
        ?: error("No inline payload or external resource reference was found")
    require(stream.size in 1..(512L * 1024 * 1024)) { "External media resource exceeds the 512 MB safety limit" }

    val leafName = stream.path.substringAfterLast('/').substringAfterLast('\\')
    val exact = importedFiles.filter { it.name.equals(leafName, ignoreCase = true) }
    val extension = leafName.substringAfterLast('.', "").lowercase()
    val companionCandidates = importedFiles.filter {
        val name = it.name.lowercase()
        when (extension) {
            "ress" -> name.endsWith(".ress")
            "resource" -> name.endsWith(".resource")
            else -> false
        }
    }
    val candidates = when {
        exact.size == 1 -> exact
        exact.size > 1 -> error("More than one imported file matches $leafName")
        companionCandidates.size == 1 -> companionCandidates
        companionCandidates.isEmpty() -> error("Companion resource not imported: $leafName")
        else -> error("Cannot uniquely identify $leafName; ${companionCandidates.size} companion files were imported")
    }
    val resourceInput = context.contentResolver.openInputStream(candidates.single().uri)
        ?: error("Cannot open companion resource: ${candidates.single().name}")
    val bytes = resourceInput.use { input ->
        var remaining = stream.offset
        val skipBuffer = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped
            else {
                val read = input.read(skipBuffer, 0, minOf(skipBuffer.size.toLong(), remaining).toInt())
                if (read < 0) error("External resource ended before the requested offset")
                if (read == 0) {
                    if (input.read() < 0) error("External resource ended before the requested offset")
                    remaining--
                } else remaining -= read
            }
        }
        val output = ByteArray(stream.size.toInt())
        var position = 0
        while (position < output.size) {
            val read = input.read(output, position, output.size - position)
            if (read < 0) error("External resource is shorter than its declared size")
            if (read == 0) {
                val single = input.read()
                if (single < 0) error("External resource is shorter than its declared size")
                output[position++] = single.toByte()
            } else position += read
        }
        output
    }
    val format = UnityAssetFeatureSupport.detectPayloadFormat(bytes) ?: "Unity raw/compressed data"
    return ResolvedMediaPayload(fields, format, bytes)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssetStudioApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<FileResult>>(emptyList()) }
    var selected by remember { mutableIntStateOf(-1) }
    var bundle by remember { mutableStateOf<UnityFsBundle?>(null) }
    var pendingNode by remember { mutableStateOf<UnityFsNode?>(null) }
    var pendingSerialized by remember { mutableStateOf<PendingSerializedExport?>(null) }
    var pendingArchive by remember { mutableStateOf<PendingArchiveExport?>(null) }
    var pendingRaw by remember { mutableStateOf<PendingRawExport?>(null) }
    var nestedInspection by remember { mutableStateOf<UnityInspection?>(null) }
    var nestedName by remember { mutableStateOf<String?>(null) }
    var nestedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var textAssetPreview by remember { mutableStateOf<TextAssetPreview?>(null) }
    var pendingTextSave by remember { mutableStateOf<TextAssetPreview?>(null) }
    var selectedAssetDetails by remember { mutableStateOf<UnityAssetDetails?>(null) }
    var objectFieldsPreview by remember { mutableStateOf<SerializedObjectFieldsPreview?>(null) }
    var mediaImagePreview by remember { mutableStateOf<MediaImagePreview?>(null) }
    var pendingMediaExport by remember { mutableStateOf<PendingMediaExport?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("یک فایل، ZIP یا پوشه از بازی را انتخاب کن.") }

    fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && col >= 0) c.getString(col) else null
        }
    }.getOrNull() ?: (uri.lastPathSegment ?: "file")

    suspend fun inspectUris(uris: List<Uri>): List<FileResult> = withContext(Dispatchers.IO) {
        uris.map { uri ->
            val name = displayName(uri)
            runCatching {
                val stream = context.contentResolver.openInputStream(uri) ?: error("Cannot open file")
                FileResult(uri, name, stream.use { AssetInputInspector.inspect(name, it) })
            }.getOrElse { FileResult(uri, name, null, it.message ?: "Inspection failed") }
        }
    }

    fun openArchiveEntry(parentUri: Uri?, parentBytes: ByteArray?, entryName: String) {
        if (busy) return
        busy = true
        status = "در حال بازکردن $entryName …"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val source = parentBytes?.let { java.io.ByteArrayInputStream(it) }
                        ?: parentUri?.let { context.contentResolver.openInputStream(it) }
                        ?: error("Cannot open archive")
                    source.use { ArchiveEntryExtractor.readEntry(it, entryName) }
                }
            }
            result.fold(
                { bytes ->
                    val inspected = runCatching {
                        AssetInputInspector.inspect(entryName, java.io.ByteArrayInputStream(bytes))
                    }
                    inspected.fold(
                        { inspection ->
                            nestedBytes = bytes
                            nestedName = entryName
                            nestedInspection = inspection
                            bundle = (inspection as? UnityInspection.UnityFs)?.bundle
                            status = "محتوای داخلی باز شد: $entryName"
                        },
                        { error -> status = "خطا در بررسی فایل داخلی: ${error.message ?: "unknown"}" }
                    )
                },
                { error -> status = "خطا در بازکردن آرشیو: ${error.message ?: "unknown"}" }
            )
            busy = false
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            busy = true
            status = "در حال بررسی ${uris.size} فایل…"
            scope.launch {
                val scanned = inspectUris(uris)
                files = scanned
                selected = if (scanned.isEmpty()) -1 else 0
                nestedInspection = null
                nestedName = null
                nestedBytes = null
                bundle = (scanned.firstOrNull()?.inspection as? UnityInspection.UnityFs)?.bundle
                busy = false
                status = "بررسی تمام شد: ${scanned.size} فایل"
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            busy = true
            status = "در حال اسکن پوشه و زیرپوشه‌ها…"
            scope.launch {
                val scannedUris = withContext(Dispatchers.IO) {
                    runCatching {
                        runCatching {
                            context.contentResolver.takePersistableUriPermission(
                                tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val found = ArrayList<Uri>()
                        val pending = ArrayDeque<String>()
                        pending.add(DocumentsContract.getTreeDocumentId(tree))
                        var visited = 0
                        while (pending.isNotEmpty() && visited < 50000 && found.size < 20000) {
                            val parentId = pending.removeFirst()
                            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
                            context.contentResolver.query(
                                childrenUri,
                                arrayOf(
                                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                    DocumentsContract.Document.COLUMN_MIME_TYPE
                                ), null, null, null
                            )?.use { cursor ->
                                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                                while (cursor.moveToNext() && visited < 50000 && found.size < 20000) {
                                    visited++
                                    val id = cursor.getString(idCol)
                                    if (cursor.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR) {
                                        pending.add(id)
                                    } else {
                                        // Include every regular file, not only known Unity extensions.
                                        found.add(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                                    }
                                }
                            }
                        }
                        found
                    }.getOrElse { emptyList() }
                }
                val results = inspectUris(scannedUris)
                files = results
                selected = if (results.isEmpty()) -1 else 0
                nestedInspection = null
                nestedName = null
                nestedBytes = null
                bundle = (results.firstOrNull()?.inspection as? UnityInspection.UnityFs)?.bundle
                busy = false
                status = "اسکن پوشه تمام شد؛ ${results.size} فایل قابل بررسی پیدا شد."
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
                    { "استخراج موفق؛ $it بایت ذخیره شد." },
                    { "خطا: ${it.message ?: "unknown"}" }
                )
                pendingNode = null
            }
        }
    }

    val serializedExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { target ->
        val pendingExport = pendingSerialized
        if (target != null && pendingExport != null) {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val input = pendingExport.sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                            ?: pendingExport.uri?.let { context.contentResolver.openInputStream(it) }
                            ?: error("Cannot open source SerializedFile")
                        val output = context.contentResolver.openOutputStream(target)
                            ?: error("Cannot open destination")
                        input.use { source ->
                            output.use { destination ->
                                SerializedFileReader.copyObjectData(
                                    source, destination, pendingExport.header, pendingExport.objectInfo
                                )
                            }
                        }
                        pendingExport.objectInfo.byteSize
                    }
                }
                busy = false
                status = result.fold(
                    { "استخراج Object موفق بود؛ $it بایت ذخیره شد." },
                    { "خطا در استخراج Object: ${it.message ?: "unknown"}" }
                )
                pendingSerialized = null
            }
        }
    }

    val mediaExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { target ->
        val media = pendingMediaExport
        if (target != null && media != null) {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(target)?.use { it.write(media.bytes) }
                            ?: error("Cannot open destination")
                        media.bytes.size
                    }
                }
                busy = false
                status = result.fold(
                    { "دادهٔ رسانه با فرمت ${media.format} استخراج شد؛ $it بایت." },
                    { "خطا در ذخیرهٔ رسانه: ${it.message ?: "unknown"}" }
                )
                pendingMediaExport = null
            }
        }
    }
    val archiveExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { target ->
        val pendingExport = pendingArchive
        if (target != null && pendingExport != null) {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val input = pendingExport.sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                            ?: pendingExport.uri?.let { context.contentResolver.openInputStream(it) }
                            ?: error("Cannot open source archive")
                        val output = context.contentResolver.openOutputStream(target)
                            ?: error("Cannot open destination")
                        input.use { source ->
                            output.use { destination ->
                                ArchiveEntryExtractor.copyEntry(source, pendingExport.entryName, destination)
                            }
                        }
                    }
                }
                busy = false
                status = result.fold(
                    { "استخراج فایل آرشیو موفق بود؛ $it بایت ذخیره شد." },
                    { "خطا در استخراج فایل: ${it.message ?: "unknown"}" }
                )
                pendingArchive = null
            }
        }
    }

    val textExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { target ->
        val preview = pendingTextSave
        if (target != null && preview != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(target)?.use {
                            it.write(preview.text.toByteArray(Charsets.UTF_8))
                        } ?: error("Cannot open text destination")
                        preview.text.toByteArray(Charsets.UTF_8).size
                    }
                }
                status = result.fold(
                    { "TextAsset به‌صورت TXT ذخیره شد؛ $it بایت." },
                    { "خطا در ذخیره TXT: ${it.message ?: "unknown"}" }
                )
                pendingTextSave = null
            }
        }
    }

    val rawExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { target ->
        val pendingExport = pendingRaw
        if (target != null && pendingExport != null) {
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val input = pendingExport.sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                            ?: pendingExport.uri?.let { context.contentResolver.openInputStream(it) }
                            ?: error("Cannot open source file")
                        val output = context.contentResolver.openOutputStream(target)
                            ?: error("Cannot open destination")
                        var copied = 0L
                        input.use { source ->
                            output.use { destination ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val read = source.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    copied += read
                                    require(copied <= 2L * 1024 * 1024 * 1024) {
                                        "File exceeds raw export safety limit"
                                    }
                                    destination.write(buffer, 0, read)
                                }
                            }
                        }
                        copied
                    }
                }
                busy = false
                status = result.fold(
                    { "فایل اصلی ذخیره شد؛ $it بایت." },
                    { "خطا در ذخیره فایل: ${it.message ?: "unknown"}" }
                )
                pendingRaw = null
            }
        }
    }

    val current = files.getOrNull(selected)
    val activeInspection = nestedInspection ?: current?.inspection
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF80CBC4), secondary = Color(0xFFFFB74D),
        background = Color(0xFF0D1117), surface = Color(0xFF161B22)
    )) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("AssetStudio Android") },
                    actions = {
                        TextButton(onClick = { importer.launch(arrayOf("*/*")) }, enabled = !busy) { Text("فایل‌ها") }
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
                        Text("ورود فایل، آرشیو و پوشه؛ بررسی UnityFS و SerializedFile، نمایش Objectها و استخراج محتوا.")
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { importer.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("انتخاب فایل یا چند فایل")
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { folderPicker.launch(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("انتخاب پوشه و اسکن همه محتویات")
                        }
                        if (busy) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(status, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                if (files.isNotEmpty()) {
                    Text("فایل‌های واردشده: ${files.size}", style = MaterialTheme.typography.titleMedium)
                    LazyColumn(Modifier.weight(0.38f)) {
                        items(files) { file ->
                            val index = files.indexOf(file)
                            ListItem(
                                headlineContent = { Text(file.name, maxLines = 1) },
                                supportingContent = {
                                    Text(file.error ?: when (val x = file.inspection) {
                                        is UnityInspection.Apk -> "APK • ${x.totalEntries} entries"
                                        is UnityInspection.UnityFs -> "UnityFS • ${x.bundle.nodes.size} entries"
                                        is UnityInspection.Zip -> "ZIP • ${x.info.entryCount} entries"
                                        is UnityInspection.Serialized -> "SerializedFile • version ${x.header.formatVersion}"
                                        is UnityInspection.Unknown -> x.reason
                                        null -> "Unknown"
                                    }, maxLines = 2)
                                },
                                modifier = Modifier.clickable {
                                    selected = index
                                    nestedInspection = null
                                    nestedName = null
                                    nestedBytes = null
                                    bundle = (file.inspection as? UnityInspection.UnityFs)?.bundle
                                }
                            )
                            HorizontalDivider()
                        }
                    }
                }
                if (nestedInspection != null) {
                    Text("داخل آرشیو: ${nestedName ?: ""}", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = {
                        nestedInspection = null
                        nestedName = null
                        nestedBytes = null
                        bundle = (current?.inspection as? UnityInspection.UnityFs)?.bundle
                    }, enabled = !busy) { Text("بازگشت به آرشیو") }
                }
                when (val info = activeInspection) {
                    is UnityInspection.UnityFs -> {
                        Text("Bundle entries (${info.bundle.nodes.size})", style = MaterialTheme.typography.titleMedium)
                        Text("Unity ${info.bundle.header.engineVersion} • Format ${info.bundle.header.formatVersion}")
                        LazyColumn(Modifier.weight(0.62f)) {
                            items(info.bundle.nodes) { node ->
                                ListItem(
                                    headlineContent = { Text(node.path) },
                                    supportingContent = { Text("${node.size} bytes") },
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
                        Text("محتویات APK • ${info.totalEntries} فایل", style = MaterialTheme.typography.titleMedium)
                        Text("Unity candidates: ${info.unityCandidates.size} • نمایش حداکثر ${info.entries.size} ورودی")
                        LazyColumn(Modifier.weight(0.62f)) {
                            items(info.entries) { path ->
                                ListItem(
                                    headlineContent = { Text(path, maxLines = 2) },
                                    modifier = Modifier.clickable {
                                        val bytes = nestedBytes
                                        if (bytes == null) openArchiveEntry(current?.uri, null, path)
                                        else openArchiveEntry(null, bytes, path)
                                    },
                                    trailingContent = {
                                        TextButton(enabled = !busy, onClick = {
                                            pendingArchive = PendingArchiveExport(
                                                if (nestedBytes == null) current!!.uri else null, nestedBytes, path
                                            )
                                            archiveExporter.launch(path.substringAfterLast('/').ifBlank { "unity_asset.bin" })
                                        }) { Text("EXPORT") }
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                    is UnityInspection.Zip -> {
                        Text("محتویات ZIP (${info.info.entryCount})", style = MaterialTheme.typography.titleMedium)
                        Text("Unity Bundle: ${info.info.bundles.size} • SerializedFile: ${info.info.serializedFiles.size}")
                        LazyColumn(Modifier.weight(0.62f)) {
                            items(info.info.entries) { name ->
                                ListItem(
                                    headlineContent = { Text(name, maxLines = 2) },
                                    modifier = Modifier.clickable {
                                        val bytes = nestedBytes
                                        if (bytes == null) openArchiveEntry(current?.uri, null, name)
                                        else openArchiveEntry(null, bytes, name)
                                    },
                                    trailingContent = {
                                        TextButton(enabled = !busy, onClick = {
                                            pendingArchive = PendingArchiveExport(
                                                if (nestedBytes == null) current!!.uri else null, nestedBytes, name
                                            )
                                            archiveExporter.launch(name.substringAfterLast('/').ifBlank { "archive_entry.bin" })
                                        }) { Text("EXPORT") }
                                    }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                    is UnityInspection.Serialized -> {
                        val h = info.header
                        Text("SerializedFile", style = MaterialTheme.typography.titleMedium)
                        Text("Format: ${h.formatVersion} • Unity: ${h.unityVersion ?: "نامشخص"}")
                        Text("Size: ${h.fileSize} bytes • Metadata: ${h.metadataSize} bytes")
                        Text("Data offset: ${h.dataOffset} • Endian: ${h.endian}")
                        Text("Platform: ${h.targetPlatform ?: "نامشخص"} • TypeTree: ${h.typeTreeEnabled ?: "نامشخص"}")
                        if (!h.metadataParsed) {
                            Text("خواندن جدول Objectها کامل نشد: ${h.warning ?: "ساختار ناشناخته"}",
                                color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("Objects: ${h.objectCount} • Types: ${h.types.size} • External refs: ${h.externalReferences.size}",
                                style = MaterialTheme.typography.titleSmall)
                            if (h.externalReferences.isNotEmpty()) {
                                Text("وابستگی‌های خارجی", style = MaterialTheme.typography.titleMedium)
                                LazyColumn(Modifier.heightIn(max = 150.dp)) {
                                    items(h.externalReferences.take(200)) { reference ->
                                        ListItem(
                                            headlineContent = { Text(reference.path.ifBlank { "(بدون مسیر)" }, maxLines = 2) },
                                            supportingContent = { Text("GUID: ${reference.guid} • Type: ${reference.type}", maxLines = 2) }
                                        )
                                        HorizontalDivider()
                                    }
                                }
                            }
                            LazyColumn(Modifier.weight(0.62f)) {
                                items(h.objects) { obj ->
                                    val className = h.types.getOrNull(obj.typeId)?.typeTree?.firstOrNull()?.typeName
                                        ?.takeIf { it.isNotBlank() }
                                        ?: UnityClassNames.nameOf(obj.classId ?: h.types.getOrNull(obj.typeId)?.classId)
                                    ListItem(
                                        headlineContent = { Text(className, maxLines = 1) },
                                        supportingContent = {
                                            Text("Path ID: ${obj.pathId} • ${obj.byteSize} bytes • Offset: ${obj.byteStart}")
                                        },
                                        trailingContent = {
                                            Row {
                                                val typeInfo = h.types.getOrNull(obj.typeId)
                                                val resolvedClassId = obj.classId ?: typeInfo?.classId
                                                if (resolvedClassId in setOf(28, 213, 83, 43, 21, 48, 114) && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val source = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                                                                        ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    source.use { SerializedObjectDecoder.decodeObjectFields(it, h, obj, typeInfo!!) }
                                                                }
                                                            }
                                                            result.fold(
                                                                { objectFieldsPreview = it; status = "خواندن مقادیر Object انجام شد." },
                                                                { status = "خواندن مقادیر ممکن نشد: ${it.message ?: "unknown"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("VALUES") }
                                                }
                                                if (resolvedClassId == 213 && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        val spriteType = typeInfo
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    fun openSource() = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                                                                        ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    val sprite = openSource().use {
                                                                        SerializedObjectDecoder.decodeObjectFields(it, h, obj, spriteType!!)
                                                                    }
                                                                    val pointer = SerializedObjectDecoder.findObjectPointer(sprite.fields, "texture")
                                                                        ?: error("Sprite texture pointer was not found")
                                                                    val sourceName = nestedName ?: files.getOrNull(selected)?.name ?: "selected.assets"
                                                                    val candidates = files.mapNotNull { file ->
                                                                        val candidateHeader = (file.inspection as? UnityInspection.Serialized)?.header
                                                                        candidateHeader?.let { SerializedFileCandidate(file.name, it) }
                                                                    }
                                                                    val target = SerializedReferenceResolver.resolve(
                                                                        pointer, h, sourceName, candidates
                                                                    )
                                                                    require((target.objectInfo.classId ?: target.typeInfo.classId) == 28) {
                                                                        "Sprite pointer does not reference a Texture2D"
                                                                    }
                                                                    val targetFile = if (pointer.fileId == 0) null else
                                                                        files.firstOrNull { it.name == target.fileName }
                                                                            ?: error("Referenced file is not available in the current import session")
                                                                    val targetBytes = if (pointer.fileId == 0) sourceBytes else null
                                                                    val targetUri = if (pointer.fileId == 0) sourceUri else targetFile?.uri
                                                                    val mediaPayload = resolveMediaPayload(
                                                                        context, files, targetBytes, targetUri,
                                                                        target.header, target.objectInfo, target.typeInfo
                                                                    )
                                                                    var format = mediaPayload.format
                                                                    var bytes = mediaPayload.bytes
                                                                    if (format == "Unity raw/compressed data") {
                                                                        UnityTextureDecoder.decodeToPng(mediaPayload.fields, bytes)?.let { png ->
                                                                            bytes = png
                                                                            format = "PNG"
                                                                        }
                                                                    }
                                                                    val bitmap = if (format in setOf("PNG", "JPEG", "WebP") && bytes.size <= 32 * 1024 * 1024) {
                                                                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                                                        if (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                                                                            bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000L) {
                                                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                                                        } else null
                                                                    } else null
                                                                    Triple(format, bytes, bitmap)
                                                                }
                                                            }
                                                            result.fold(
                                                                { (format, bytes, bitmap) ->
                                                                    if (bitmap != null) mediaImagePreview = MediaImagePreview("Sprite • Path ID ${obj.pathId}", bitmap, format)
                                                                    val extension = when (format) {
                                                                        "PNG" -> "png"; "JPEG" -> "jpg"; "WebP" -> "webp"; "DDS" -> "dds"; "KTX" -> "ktx"; else -> "bin"
                                                                    }
                                                                    pendingMediaExport = PendingMediaExport("sprite_${obj.pathId}.$extension", bytes, format)
                                                                    status = "تصویر Texture2D وابسته به Sprite استخراج شد؛ فرمت: $format"
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "استخراج Sprite ناموفق بود: ${it.message ?: "ساختار پشتیبانی نمی‌شود"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("IMAGE") }
                                                }
                                                if (resolvedClassId in setOf(21, 48, 74, 90, 91, 95, 114) && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val source = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                                                                        ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    val decoded = source.use {
                                                                        SerializedObjectDecoder.decodeObjectFields(it, h, obj, typeInfo!!)
                                                                    }
                                                                    UnityObjectJsonExporter.export(decoded.fields, decoded.className)
                                                                }
                                                            }
                                                            result.fold(
                                                                { json ->
                                                                    pendingMediaExport = PendingMediaExport("asset_${obj.pathId}_object.json", json.toByteArray(Charsets.UTF_8), "JSON")
                                                                    status = "اطلاعات Object به JSON تبدیل شد؛ آمادهٔ ذخیره است."
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "تبدیل Object به JSON انجام نشد: ${it.message ?: "ساختار پشتیبانی نمی‌شود"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("JSON") }
                                                }
                                                if (resolvedClassId == 74 && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val source = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                                                                        ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    val decoded = source.use {
                                                                        SerializedObjectDecoder.decodeObjectFields(it, h, obj, typeInfo!!)
                                                                    }
                                                                    AnimationClipExporter.export(decoded.fields)
                                                                }
                                                            }
                                                            result.fold(
                                                                { json ->
                                                                    pendingMediaExport = PendingMediaExport(
                                                                        "animation_${obj.pathId}_curves.json",
                                                                        json.toByteArray(Charsets.UTF_8),
                                                                        "Animation Curves • JSON"
                                                                    )
                                                                    status = "منحنی‌های انیمیشن استخراج شدند؛ فایل JSON آمادهٔ ذخیره است."
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "استخراج منحنی‌های انیمیشن ناموفق بود: ${it.message ?: "ساختار پشتیبانی نمی‌شود"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("CURVES") }
                                                }
                                                if (resolvedClassId == 43 && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val source = sourceBytes?.let { java.io.ByteArrayInputStream(it) }
                                                                        ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    val decoded = source.use {
                                                                        SerializedObjectDecoder.decodeObjectFields(it, h, obj, typeInfo!!)
                                                                    }
                                                                    MeshObjExporter.export(decoded.fields, h.endian == "Little endian")
                                                                }
                                                            }
                                                            result.fold(
                                                                { objText ->
                                                                    val bytes = objText.toByteArray(Charsets.UTF_8)
                                                                    pendingMediaExport = PendingMediaExport("asset_${obj.pathId}_mesh.obj", bytes, "Wavefront OBJ")
                                                                    status = "مدل Mesh به OBJ تبدیل شد؛ آمادهٔ ذخیره است."
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "تبدیل Mesh به OBJ انجام نشد: ${it.message ?: "ساختار پشتیبانی نمی‌شود"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("OBJ") }
                                                }
                                                if (resolvedClassId == 28 && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val resolved = resolveMediaPayload(
                                                                        context, files, sourceBytes, sourceUri, h, obj, typeInfo!!
                                                                    )
                                                                    require(resolved.format == "Unity raw/compressed data") {
                                                                        "Mipmap export requires raw Unity texture block data"
                                                                    }
                                                                    if (AstcTextureExporter.isAstcTexture(resolved.fields)) {
                                                                        AstcTextureExporter.mipmapsToZip(resolved.fields, resolved.bytes)
                                                                            ?: error("ASTC mipmaps are unavailable, truncated, or exceed safe export limits")
                                                                    } else {
                                                                        UnityTextureDecoder.decodeMipmapsToZip(resolved.fields, resolved.bytes)
                                                                            ?: error("PNG mipmaps are unavailable, unsupported, or exceed safe export limits")
                                                                    }
                                                                }
                                                            }
                                                            result.fold(
                                                                { zipBytes ->
                                                                    pendingMediaExport = PendingMediaExport(
                                                                        "asset_${obj.pathId}_mipmaps.zip", zipBytes, "ZIP • texture mipmaps"
                                                                    )
                                                                    status = "سطوح Mipmap استخراج شدند؛ فایل ZIP آمادهٔ ذخیره است."
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "استخراج Mipmap انجام نشد: ${it.message ?: "ساختار پشتیبانی نمی‌شود"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("MIPS") }
                                                }
                                                if (resolvedClassId == 28 || resolvedClassId == 83) {
                                                    TextButton(enabled = !busy && typeInfo?.typeTree?.isNotEmpty() == true, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val resolved = resolveMediaPayload(
                                                                        context, files, sourceBytes, sourceUri, h, obj, typeInfo!!
                                                                    )
                                                                    var format = resolved.format
                                                                    var bytes = resolved.bytes
                                                                    if (resolvedClassId == 28 && format == "Unity raw/compressed data") {
                                                                        if (AstcTextureExporter.isAstcTexture(resolved.fields)) {
                                                                            bytes = AstcNativeDecoder.decodeToPng(resolved.fields, bytes)
                                                                                ?: error(
                                                                                    if (AstcNativeDecoder.isAvailable())
                                                                                        "ASTC decoding failed: unsupported or truncated texture data"
                                                                                    else
                                                                                        "ASTC native decoder is not available in this app build"
                                                                                )
                                                                            format = "PNG"
                                                                        } else {
                                                                            UnityTextureDecoder.decodeToPng(resolved.fields, bytes)?.let { png ->
                                                                                bytes = png
                                                                                format = "PNG"
                                                                            }
                                                                        }
                                                                    }
                                                                    val bitmap = if (resolvedClassId == 28 &&
                                                                        format in setOf("PNG", "JPEG", "WebP") &&
                                                                        bytes.size <= 32 * 1024 * 1024) {
                                                                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                                                        if (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                                                                            bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000L) {
                                                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                                                        } else null
                                                                    } else null
                                                                    Triple(format, bytes, bitmap)
                                                                }
                                                            }
                                                            result.fold(
                                                                { (format, bytes, bitmap) ->
                                                                    if (bitmap != null) {
                                                                        mediaImagePreview = MediaImagePreview("Texture2D • Path ID ${obj.pathId}", bitmap, format)
                                                                    }
                                                                    val extension = when (format) {
                                                                        "PNG" -> "png"; "JPEG" -> "jpg"; "WebP" -> "webp"
                                                                        "Ogg" -> "ogg"; "WAV" -> "wav"; "MP3" -> "mp3"; "FLAC" -> "flac"
                                                                        "DDS" -> "dds"; else -> if (format.startsWith("ASTC")) "astc" else "bin"
                                                                    }
                                                                    pendingMediaExport = PendingMediaExport(
                                                                        "asset_${obj.pathId}_${if (resolvedClassId == 83) "audio" else "texture"}.$extension",
                                                                        bytes, format
                                                                    )
                                                                    status = "دادهٔ رسانه آمادهٔ ذخیره است؛ فرمت: $format"
                                                                    mediaExporter.launch(pendingMediaExport!!.fileName)
                                                                },
                                                                { status = "استخراج دادهٔ رسانه ناموفق بود: ${it.message ?: "unknown"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("DATA") }
                                                }
                                                if (obj.classId == 49 && typeInfo?.typeTree?.isNotEmpty() == true) {
                                                    TextButton(enabled = !busy, onClick = {
                                                        val sourceBytes = nestedBytes
                                                        val sourceUri = if (sourceBytes == null) current!!.uri else null
                                                        busy = true
                                                        scope.launch {
                                                            val result = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    val source = sourceBytes?.let {
                                                                        java.io.ByteArrayInputStream(it)
                                                                    } ?: context.contentResolver.openInputStream(sourceUri!!)
                                                                        ?: error("Cannot open SerializedFile")
                                                                    source.use {
                                                                        SerializedObjectDecoder.decodeTextAsset(it, h, obj, typeInfo!!)
                                                                    } ?: error("TextAsset preview is unavailable")
                                                                }
                                                            }
                                                            result.fold(
                                                                { textAssetPreview = it; status = "پیش‌نمایش TextAsset آماده شد." },
                                                                { status = "خطا در پیش‌نمایش: ${it.message ?: "unknown"}" }
                                                            )
                                                            busy = false
                                                        }
                                                    }) { Text("VIEW") }
                                                }
                                                TextButton(
                                                    enabled = !busy && obj.byteSize <= 512L * 1024 * 1024,
                                                    onClick = {
                                                        pendingSerialized = PendingSerializedExport(
                                                            if (nestedBytes == null) current!!.uri else null, nestedBytes, h, obj
                                                        )
                                                        val details = UnityAssetFeatureSupport.details(h, obj, h.types.getOrNull(obj.typeId))
                                                        serializedExporter.launch(UnityAssetFeatureSupport.exportFileName(obj, details))
                                                    }
                                                ) { Text("EXPORT") }
                                            }
                                        }
                                    )
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                    is UnityInspection.Unknown -> {
                        Text(info.reason)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            enabled = !busy && current != null,
                            onClick = {
                                val file = current ?: return@OutlinedButton
                                pendingRaw = PendingRawExport(
                                    if (nestedBytes == null) file.uri else null, nestedBytes, nestedName ?: file.name
                                )
                                rawExporter.launch((nestedName ?: file.name).substringAfterLast('/').ifBlank { "exported_file.bin" })
                            }
                        ) { Text("استخراج فایل اصلی") }
                    }
                    null -> Text(current?.error ?: "فایلی برای نمایش انتخاب نشده است.")
                }
                mediaImagePreview?.let { preview ->
                    AlertDialog(
                        onDismissRequest = { mediaImagePreview = null },
                        title = { Text(preview.name) },
                        text = {
                            Column(Modifier.heightIn(max = 420.dp)) {
                                Text("فرمت: ${preview.format}")
                                Image(
                                    bitmap = preview.image,
                                    contentDescription = preview.name,
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                        },
                        confirmButton = { TextButton(onClick = { mediaImagePreview = null }) { Text("بستن") } }
                    )
                }
                objectFieldsPreview?.let { preview ->
                    AlertDialog(
                        onDismissRequest = { objectFieldsPreview = null },
                        title = { Text("${preview.className} • مقادیر Object") },
                        text = {
                            Column(Modifier.heightIn(max = 420.dp)) {
                                Text("اندازه داده: ${preview.byteSize} بایت")
                                Spacer(Modifier.height(8.dp))
                                Text(preview.fields.toString().take(12000))
                            }
                        },
                        confirmButton = { TextButton(onClick = { objectFieldsPreview = null }) { Text("بستن") } }
                    )
                }
                selectedAssetDetails?.let { details ->
                    AlertDialog(
                        onDismissRequest = { selectedAssetDetails = null },
                        title = { Text(details.kind.label) },
                        text = {
                            Column {
                                Text("Class ID: ${details.classId ?: "نامشخص"} • Path ID: ${details.pathId}")
                                Text("اندازه داده: ${details.byteSize} بایت")
                                Text("TypeTree: ${if (details.typeTreeAvailable) "موجود" else "در دسترس نیست"}")
                                Text("فرمت قابل‌شناسایی: ${details.payloadFormat ?: "نامشخص؛ دادهٔ خام Unity"}")
                                Text("پسوند پیشنهادی: .${details.suggestedExtension}")
                                Spacer(Modifier.height(8.dp))
                                Text("فیلدهای اصلی: ${details.fieldNames.joinToString()}")
                                Spacer(Modifier.height(8.dp))
                                Text("ساختار TypeTree (حداکثر 160 سطر):")
                                Text(details.schemaPreview.joinToString(" | ").ifBlank { "ساختار در فایل موجود نیست." })
                            }
                        },
                        confirmButton = { TextButton(onClick = { selectedAssetDetails = null }) { Text("بستن") } }
                    )
                }
                textAssetPreview?.let { preview ->
                    AlertDialog(
                        onDismissRequest = { textAssetPreview = null },
                        title = { Text(preview.name) },
                        text = { Text(preview.text.take(8000)) },
                        confirmButton = {
                            Row {
                                TextButton(onClick = {
                                    pendingTextSave = preview
                                    textExporter.launch("${preview.name.ifBlank { "TextAsset" }}.txt")
                                    textAssetPreview = null
                                }) { Text("ذخیره TXT") }
                                TextButton(onClick = { textAssetPreview = null }) { Text("بستن") }
                            }
                        }
                    )
                }
            }
        }
    }
}

