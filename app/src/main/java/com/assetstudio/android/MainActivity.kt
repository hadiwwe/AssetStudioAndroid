package com.assetstudio.android

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AssetStudioApp() }
    }
}

@Composable
private fun AssetStudioApp() {
    var selected by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        selected = it
    }
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF80CBC4),
        background = Color(0xFF101316),
        surface = Color(0xFF1A2024)
    )) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
                Text("AssetStudio Android", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(8.dp))
                Text("Unity asset inspector • Android", color = Color.LightGray)
                Spacer(Modifier.height(24.dp))
                Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Import files")
                }
                Spacer(Modifier.height(16.dp))
                Text("Imported items (${selected.size})", style = MaterialTheme.typography.titleMedium)
                LazyColumn {
                    items(selected) { uri ->
                        Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                            Text(uri.lastPathSegment ?: uri.toString(), Modifier.padding(14.dp))
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text("Early development build — parsing and export modules are being added.", color = Color.Gray)
            }
        }
    }
}
