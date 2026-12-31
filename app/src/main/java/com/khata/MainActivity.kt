package com.khata

import android.os.Bundle
import androidx.activity.compose.BackHandler
import java.io.File
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import android.graphics.Bitmap
import android.text.StaticLayout
import android.text.TextPaint
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.graphics.asImageBitmap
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
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) runCatching {
            ZipOutputStream(context.contentResolver.openOutputStream(uri)!!).use { zip ->
                root.walk().filter { it.isFile }.forEach { f ->
                    zip.putNextEntry(ZipEntry(f.relativeTo(root).path))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) runCatching {
            ZipInputStream(context.contentResolver.openInputStream(uri)!!).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val f = File(root, entry.name)
                    if (!f.canonicalPath.startsWith(root.canonicalPath + "/")) continue
                    f.parentFile!!.mkdirs()
                    f.outputStream().use { zip.copyTo(it) }
                }
            }
            version++
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState())) {
        Text("My Notebooks", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(name, { name = it }, label = { Text("Notebook name (type to search)") })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ if (clean().isNotEmpty()) onOpen(File(root, clean()).apply { mkdirs() }) }) { Text("Create") }
            OutlinedButton({ pick.launch(arrayOf("application/pdf")) }) { Text("Import PDF") }
        }
        Row {
            TextButton({ backup.launch("khata-backup.zip") }) { Text("Backup all") }
            TextButton({ restore.launch(arrayOf("application/zip")) }) { Text("Restore") }
        }
        key(version) {
            root.listFiles()?.filter { it.name.contains(name.trim(), true) }?.sortedBy { it.name }?.forEach { dir ->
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

@OptIn(ExperimentalLayoutApi::class)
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
    val prefs = remember { context.getSharedPreferences("khata", 0) }
    var saved by remember {
        mutableStateOf(prefs.getString("colors", "")!!.split(",").mapNotNull { it.toLongOrNull() })
    }
    var picking by remember { mutableStateOf(false) }
    var smooth by remember { mutableStateOf(true) }
    var typing by remember { mutableStateOf(false) }
    var grid by remember { mutableStateOf(false) }
    if (typing) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { typing = false },
            text = { OutlinedTextField(text, { text = it }, label = { Text("Type your text") }) },
            confirmButton = { TextButton({
                if (text.isNotBlank()) {
                    val paint = TextPaint(1).apply { textSize = 80f; color = page.inkColor }
                    val wide = text.lines().maxOf { paint.measureText(it) }.toInt().coerceIn(1, 1600) + 4
                    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, wide).build()
                    val bmp = Bitmap.createBitmap(wide, layout.height, Bitmap.Config.ARGB_8888)
                    layout.draw(android.graphics.Canvas(bmp))
                    val img = File(book, "img_${System.currentTimeMillis()}")
                    img.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    page.addPhoto(img.name, minOf(800f, wide / 2f))
                    use(Tool.PHOTO)
                }
                typing = false
            }) { Text("Add") } })
    }
    if (grid) {
        val sheet = remember { PageView(context) }
        AlertDialog(
            onDismissRequest = { grid = false },
            confirmButton = { TextButton({ grid = false }) { Text("Close") } },
            text = {
                LazyVerticalGrid(GridCells.Adaptive(100.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(count) { i ->
                        val thumb = remember {
                            sheet.open(at(i + 1))
                            val bmp = Bitmap.createBitmap(250, (sheet.pageH / 4).toInt(), Bitmap.Config.ARGB_8888)
                            val canvas = android.graphics.Canvas(bmp)
                            canvas.scale(0.25f, 0.25f)
                            sheet.export(canvas)
                            sheet.detach()
                            bmp.asImageBitmap()
                        }
                        Column(Modifier.clickable { number = i + 1; grid = false }) {
                            Image(thumb, null, Modifier.fillMaxWidth().border(1.dp, Color.Gray))
                            Text("${i + 1}")
                        }
                    }
                }
            })
    }
    var jumping by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf(false) }
    if (jumping) {
        var target by remember { mutableStateOf("") }
        val n = target.toIntOrNull()?.takeIf { it in 1..count }
        AlertDialog(
            onDismissRequest = { jumping = false },
            text = { OutlinedTextField(target, { target = it }, singleLine = true,
                label = { Text("Go to page (1 to $count)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton({ number = n!!; jumping = false }, enabled = n != null) { Text("Go") } })
    }
    if (picking) ColorPicker({ picking = false }) { c ->
        saved = (listOf(c) + saved).distinct().take(8)
        prefs.edit().putString("colors", saved.joinToString(",")).apply()
        page.setColor(c.toInt())
        picking = false
    }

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
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onBack) { Text("Back") }
            listOf("Pen", "Page", "Insert").forEach { FilterChip(tab == it, { tab = it }, { Text(it) }) }
            TextButton({ page.undo() }) { Text("Undo") }
            TextButton({ page.redo() }) { Text("Redo") }
            TextButton({ if (number > 1) number-- }) { Text("<") }
            TextButton({ jumping = true }) { Text("$number / $count") }
            TextButton({ if (number < count) number++ }) { Text(">") }
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            when (tab) {
                "Pen" -> {
                    listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO).forEach {
                        FilterChip(tool == it, { use(it) }, { Text(it.name) })
                    }
                    listOf(0xFF111111, 0xFF1565C0, 0xFFC62828, 0xFF2E7D32, 0xFFFFD600, 0xFFFFFFFF).forEach {
                        Dot(it) { page.setColor(it.toInt()) }
                    }
                    saved.forEach { Dot(it) { page.setColor(it.toInt()) } }
                    TextButton({ picking = true }) { Text("+ Color") }
                    FilterChip(smooth, { smooth = !smooth; page.smooth = smooth }, { Text("Smooth") })
                    if (tool == Tool.LASSO) TextButton({ page.deleteSelection() }) { Text("Delete selected") }
                    listOf("Thin" to 3f, "Medium" to 5f, "Thick" to 9f).forEach { (label, size) ->
                        TextButton({ page.penSize = size }) { Text(label) }
                    }
                }
                "Page" -> {
                    TextButton({ grid = true }) { Text("All pages") }
                    FilterChip(fit, { fit = !fit; page.fitPage = fit }, { Text("Fit whole page") })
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
                    listOf("Move page left" to -1, "Move page right" to 1).forEach { (label, step) ->
                        TextButton({
                            val to = number + step
                            if (to in 1..count) {
                                page.detach()
                                val temp = File(book, "swap")
                                at(number).renameTo(temp); at(to).renameTo(at(number)); temp.renameTo(at(to))
                                number = to; version++
                            }
                        }) { Text(label) }
                    }
                    Paper.entries.forEach { TextButton({ page.paper = it }) { Text(it.name) } }
                    Ratio.entries.forEach { TextButton({ page.ratio = it }) { Text(it.label) } }
                    listOf(0xFFFFFFFF, 0xFFFFF8E1, 0xFFE8F5E9, 0xFFE3F2FD, 0xFF000000).forEach {
                        Dot(it) { page.pageColor = it.toInt() }
                    }
                }
                else -> {
                    TextButton({ photo.launch("image/*") }) { Text("Add photo") }
                    TextButton({ typing = true }) { Text("Add text") }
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
fun ColorPicker(onClose: () -> Unit, onPick: (Long) -> Unit) {
    val hsv = remember { mutableStateListOf(200f, 0.8f, 0.8f) }
    var hex by remember { mutableStateOf("") }
    val typed = hex.removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)
    val color = typed?.let { 0xFF000000 or it }
        ?: (android.graphics.Color.HSVToColor(hsv.toFloatArray()).toLong() and 0xFFFFFFFF)
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton({ onPick(color) }) { Text("OK") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().height(48.dp).background(Color(color)))
                listOf("Hue" to 360f, "Saturation" to 1f, "Brightness" to 1f).forEachIndexed { i, (label, max) ->
                    Text(label)
                    Slider(hsv[i], { hsv[i] = it; hex = "" }, valueRange = 0f..max)
                }
                OutlinedTextField(hex, { hex = it }, label = { Text("Color code, e.g. #FF5722") })
            }
        })
}

@Composable
fun Dot(color: Long, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).background(Color(color), CircleShape)
        .border(1.dp, Color.Gray, CircleShape).clickable(onClick = onClick))
}
