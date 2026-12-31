package com.khata

import android.os.Bundle
import androidx.activity.compose.BackHandler
import java.io.File
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = File(filesDir, "notebooks").apply { mkdirs() }
        setContent {
            MaterialTheme {
                Surface {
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
fun Library(root: File, onOpen: (File) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var doomed by remember { mutableStateOf<File?>(null) }
    var version by remember { mutableIntStateOf(0) }
    fun clean() = name.trim().replace("/", "-").trimStart('.')
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val dir = File(root, clean().ifEmpty { "PDF ${System.currentTimeMillis() / 1000}" })
            if (!dir.exists()) runCatching {
                dir.mkdirs()
                val pdf = File(dir, "source.pdf")
                context.contentResolver.openInputStream(uri)!!.use { i -> pdf.outputStream().use { i.copyTo(it) } }
                PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use {
                    for (n in 0 until it.pageCount) newPage(File(dir, "${n + 1}.bin"), n)
                }
                onOpen(dir)
            }.onFailure { dir.deleteRecursively() }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
        Text("My Notebooks", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(name, { name = it }, label = { Text("Notun notebook er naam") })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ if (clean().isNotEmpty()) onOpen(File(root, clean()).apply { mkdirs() }) }) { Text("Create") }
            OutlinedButton({ pick.launch(arrayOf("application/pdf")) }) { Text("Import PDF") }
        }
        key(version) {
            root.listFiles()?.sortedBy { it.name }?.forEach { dir ->
                Card({ onOpen(dir) }, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(dir.name, Modifier.weight(1f))
                        TextButton({
                            if (doomed == dir) { dir.deleteRecursively(); version++ } else doomed = dir
                        }) { Text(if (doomed == dir) "Sure?" else "Delete") }
                    }
                }
            }
        }
    }
}

@Composable
fun Editor(book: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val page = remember { PageView(context) }
    fun pages() = maxOf(1, book.listFiles()?.count { it.name.endsWith(".bin") } ?: 0)
    fun at(n: Int) = File(book, "$n.bin")
    var number by remember { mutableIntStateOf(1) }
    var count by remember { mutableIntStateOf(pages()) }
    var version by remember { mutableIntStateOf(0) }
    var tab by remember { mutableStateOf("Pen") }
    var tool by remember { mutableStateOf(Tool.PEN) }
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(number, version) { page.open(at(number)); sure = false }
    fun use(t: Tool) { tool = t; page.tool = t }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) runCatching {
            val img = File(book, "img_${System.currentTimeMillis()}")
            context.contentResolver.openInputStream(uri)!!.use { i -> img.outputStream().use { i.copyTo(it) } }
            page.addPhoto(img.name)
            use(Tool.PHOTO)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        if (uri != null) runCatching {
            val doc = PdfDocument()
            val sheet = PageView(context)
            for (n in 1..count) {
                sheet.open(at(n))
                val p = doc.startPage(PdfDocument.PageInfo.Builder(W.toInt(), sheet.pageH.toInt(), n).create())
                sheet.export(p.canvas)
                doc.finishPage(p)
                sheet.detach()
            }
            context.contentResolver.openOutputStream(uri)!!.use { doc.writeTo(it) }
            doc.close()
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onBack) { Text("Back") }
            listOf("Pen", "Page", "Insert").forEach { FilterChip(tab == it, { tab = it }, { Text(it) }) }
            TextButton({ page.undo() }) { Text("Undo") }
            TextButton({ page.redo() }) { Text("Redo") }
            TextButton({ if (number > 1) number-- }) { Text("<") }
            Text("$number / $count")
            TextButton({ if (number < count) number++ }) { Text(">") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                "Pen" -> {
                    listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER).forEach {
                        FilterChip(tool == it, { use(it) }, { Text(it.name) })
                    }
                    listOf(0xFF111111, 0xFF1565C0, 0xFFC62828, 0xFF2E7D32, 0xFFFFD600, 0xFFFFFFFF).forEach {
                        Dot(it) { page.inkColor = it.toInt() }
                    }
                    listOf("Thin" to 3f, "Medium" to 5f, "Thick" to 9f).forEach { (label, size) ->
                        TextButton({ page.penSize = size }) { Text(label) }
                    }
                }
                "Page" -> {
                    TextButton({
                        for (n in count downTo number + 1) at(n).renameTo(at(n + 1))
                        newPage(at(number + 1), -1)
                        count++; number++
                    }) { Text("+ Page") }
                    TextButton({
                        if (count > 1) {
                            if (!sure) sure = true
                            else {
                                page.detach()
                                at(number).delete()
                                for (n in number + 1..count) at(n).renameTo(at(n - 1))
                                count--
                                if (number > count) number = count
                                version++
                            }
                        }
                    }) { Text(if (sure) "Sure delete?" else "Delete page") }
                    Paper.entries.forEach { TextButton({ page.paper = it }) { Text(it.name) } }
                    Ratio.entries.forEach { TextButton({ page.ratio = it }) { Text(it.label) } }
                    listOf(0xFFFFFFFF, 0xFFFFF8E1, 0xFFE8F5E9, 0xFFE3F2FD, 0xFF000000).forEach {
                        Dot(it) { page.pageColor = it.toInt() }
                    }
                }
                else -> {
                    TextButton({ photo.launch("image/*") }) { Text("Add photo") }
                    FilterChip(tool == Tool.PHOTO, { use(Tool.PHOTO) }, { Text("Move/Resize") })
                    TextButton({ page.removePhoto() }) { Text("Remove photo") }
                    TextButton({ export.launch("${book.name}.pdf") }) { Text("Export PDF") }
                }
            }
        }
        AndroidView({ page }, Modifier.fillMaxSize().clipToBounds())
    }
}

@Composable
fun Dot(color: Long, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).background(Color(color), CircleShape)
        .border(1.dp, Color.Gray, CircleShape).clickable(onClick = onClick))
}
