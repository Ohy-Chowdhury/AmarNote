package com.khata

import android.os.Bundle
import androidx.activity.compose.BackHandler
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = File(filesDir, "notebooks").apply { mkdirs() }
        setContent {
            MaterialTheme {
                var book by remember { mutableStateOf<File?>(null) }
                val open = book
                if (open == null) Library(root) { book = it }
                else {
                    BackHandler { book = null }
                    Editor(open) { book = null }
                }
            }
        }
    }
}

@Composable
fun Library(root: File, onOpen: (File) -> Unit) {
    var name by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
        Text("My Notebooks", style = MaterialTheme.typography.headlineMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, label = { Text("Notun notebook er naam") })
            Button({
                val clean = name.trim().replace("/", "-").trimStart('.')
                if (clean.isNotEmpty()) onOpen(File(root, clean).apply { mkdirs() })
            }, Modifier.padding(start = 12.dp)) { Text("Create") }
        }
        root.listFiles()?.sortedBy { it.name }?.forEach {
            Card({ onOpen(it) }, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(it.name, Modifier.padding(20.dp))
            }
        }
    }
}

@Composable
fun Editor(book: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val page = remember { PageView(context) }
    var number by remember { mutableIntStateOf(1) }
    var count by remember { mutableIntStateOf(maxOf(1, book.list()?.count { it.endsWith(".bin") } ?: 0)) }
    LaunchedEffect(number) { page.open(File(book, "$number.bin")) }
                var tool by remember { mutableStateOf(Tool.PEN) }
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onBack) { Text("Back") }
                        TextButton({ if (number > 1) number-- }) { Text("<") }
                        Text("$number / $count")
                        TextButton({ if (number < count) number++ }) { Text(">") }
                        TextButton({ count++; number = count }) { Text("+ Page") }
                        Tool.entries.forEach {
                            FilterChip(tool == it, { tool = it; page.tool = it }, { Text(it.name) })
                        }
                        listOf(0xFF111111, 0xFF1565C0, 0xFFC62828, 0xFF2E7D32, 0xFFFFD600, 0xFFFFFFFF).forEach {
                            Dot(it) { page.inkColor = it.toInt() }
                        }
                        TextButton({ page.penSize = 3f }) { Text("Thin") }
                        TextButton({ page.penSize = 8f }) { Text("Thick") }
                        TextButton({ page.undo() }) { Text("Undo") }
                        TextButton({ page.redo() }) { Text("Redo") }
                        Text("Paper:")
                        Paper.entries.forEach { TextButton({ page.paper = it }) { Text(it.name) } }
                        Text("Size:")
                        Ratio.entries.forEach { TextButton({ page.ratio = it }) { Text(it.label) } }
                        Text("Page:")
                        listOf(0xFFFFFFFF, 0xFFFFF8E1, 0xFFE8F5E9, 0xFFE3F2FD, 0xFF000000).forEach {
                            Dot(it) { page.pageColor = it.toInt() }
                        }
                    }
                    AndroidView({ page }, Modifier.fillMaxSize())
                }
}

@Composable
fun Dot(color: Long, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).background(Color(color), CircleShape)
        .border(1.dp, Color.Gray, CircleShape).clickable(onClick = onClick))
}
