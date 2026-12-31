package com.khata

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
        val page = PageView(this)
        setContent {
            MaterialTheme {
                var tool by remember { mutableStateOf(Tool.PEN) }
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tool.entries.forEach {
                            FilterChip(tool == it, { tool = it; page.tool = it }, { Text(it.name) })
                        }
                        listOf(0xFF111111, 0xFF1565C0, 0xFFC62828, 0xFF2E7D32, 0xFFFFD600).forEach {
                            Dot(it) { page.inkColor = it.toInt() }
                        }
                        TextButton({ page.penSize = 3f }) { Text("Thin") }
                        TextButton({ page.penSize = 8f }) { Text("Thick") }
                        TextButton({ page.undo() }) { Text("Undo") }
                        TextButton({ page.redo() }) { Text("Redo") }
                        Text("Paper:")
                        Paper.entries.forEach { TextButton({ page.paper = it }) { Text(it.name) } }
                        Text("Page:")
                        listOf(0xFFFFFFFF, 0xFFFFF8E1, 0xFFE8F5E9, 0xFFE3F2FD).forEach {
                            Dot(it) { page.pageColor = it.toInt() }
                        }
                    }
                    AndroidView({ page }, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
fun Dot(color: Long, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).background(Color(color), CircleShape)
        .border(1.dp, Color.Gray, CircleShape).clickable(onClick = onClick))
}
