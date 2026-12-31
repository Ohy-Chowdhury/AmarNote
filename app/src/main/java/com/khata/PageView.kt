package com.khata

import android.content.Context
import android.util.AtomicFile
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.ScaleGestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import kotlin.math.hypot

enum class Tool { PEN, HIGHLIGHTER, ERASER, PHOTO }
enum class Paper { BLANK, RULED, GRID }
enum class Ratio(val label: String, val h: Float) {
    A4("A4", 1414f), TALL("3:4", 1333f), SQUARE("1:1", 1000f), WIDE("16:9", 562f)
}
const val W = 1000f

class Pic(val name: String, val bmp: Bitmap, val box: RectF)

fun newPage(f: File, pdfIndex: Int) = DataOutputStream(f.outputStream()).use { d ->
    listOf(-2, pdfIndex, 1, -1, 0, 0, 0).forEach { d.writeInt(it) }
}

fun loadBitmap(f: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { dec, info, _ ->
    val k = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
    dec.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
    dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

class PageView(context: Context) : FrameLayout(context), InProgressStrokesFinishedListener {
    var tool = Tool.PEN
    var inkColor = 0xFF111111.toInt()
    var penSize = 5f
    var paper = Paper.RULED
        set(v) { field = v; dry.invalidate(); save() }
    var pageColor = 0xFFFFFFFF.toInt()
        set(v) { field = v; dry.invalidate(); save() }
    var ratio = Ratio.A4
        set(v) { field = v; layoutPage(); save() }
    private var pdfIndex = -1
    private var bg: Bitmap? = null
    private var pics = mutableListOf<Pic>()
    private var picked: Pic? = null
    private var resizing = false
    private var lastX = 0f
    private var lastY = 0f
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var fingers = 0
    val pageH: Float get() = bg?.let { W * it.height / it.width } ?: ratio.h
    private val zoomer = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(0.4f, 5f)
            val k = zoom / old
            panX = d.focusX - (d.focusX - panX) * k
            panY = d.focusY - (d.focusY - panY) * k
            layoutPage()
            return true
        }
    })
    private var file: File? = null
    private val toView = Matrix()
    private val toPage = Matrix()

    private var strokes = listOf<Stroke>()
    private val undo = ArrayDeque<List<Stroke>>()
    private val redo = ArrayDeque<List<Stroke>>()
    private val renderer = CanvasStrokeRenderer.create()
        private val line = Paint().apply { color = 0x553A6EA5; strokeWidth = 2f }
    private val margin = Paint().apply { color = 0x66D9534F; strokeWidth = 2f }

    private val dry = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(0xFF777777.toInt())
            canvas.save()
            canvas.concat(toView)
            drawPage(canvas, toView)
            canvas.restore()
        }
    }

    private fun drawPage(canvas: Canvas, matrix: Matrix) {
        val h = pageH
        canvas.clipRect(0f, 0f, W, h)
        canvas.drawColor(pageColor)
        val back = bg
        if (back != null) canvas.drawBitmap(back, null, RectF(0f, 0f, W, h), null)
        else if (paper != Paper.BLANK) {
            var y = 90f
            while (y < h) { canvas.drawLine(0f, y, W, y, line); y += 45f }
            if (paper == Paper.GRID) {
                var x = 45f
                while (x < W) { canvas.drawLine(x, 0f, x, h, line); x += 45f }
            } else canvas.drawLine(90f, 0f, 90f, h, margin)
        }
        pics.forEach { canvas.drawBitmap(it.bmp, null, it.box, null) }
        val dark = back == null && Color.luminance(pageColor) < 0.2f
        strokes.forEach {
            val st = if (dark && it.brush.colorIntArgb == 0xFF111111.toInt())
                it.copy(it.brush.copyWithColorIntArgb(colorIntArgb = -1)) else it
            renderer.draw(canvas, st, matrix)
        }
    }

    fun export(canvas: Canvas) = drawPage(canvas, Matrix())

    fun detach() { file = null }

    fun addPhoto(name: String) {
        val bmp = loadBitmap(File(file?.parentFile, name))
        pics.add(Pic(name, bmp, RectF(100f, 100f, 600f, 100f + 500f * bmp.height / bmp.width)))
        picked = pics.last()
        dry.invalidate(); save()
    }

    fun removePhoto() { pics.remove(picked); picked = null; dry.invalidate(); save() }

    private fun renderPdf(dir: File, index: Int): Bitmap =
        PdfRenderer(ParcelFileDescriptor.open(File(dir, "source.pdf"), ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
            pdf.openPage(index).use { p ->
                val bmp = Bitmap.createBitmap(1600, 1600 * p.height / p.width, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(-1)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }

    private val wet = InProgressStrokesView(context)
    private var pointer = -1
    private var current: InProgressStrokeId? = null
    private var erasing = false
    private var beforeErase = listOf<Stroke>()

    init {
        addView(dry)
        addView(wet)
        wet.addFinishedStrokesListener(this)
    }

    private fun commit(old: List<Stroke>) { undo.addLast(old); redo.clear() }

    private fun layoutPage() {
        if (width == 0) return
        val scale = width / W * zoom
        val pw = W * scale
        val ph = pageH * scale
        panX = if (pw <= width) (width - pw) / 2 else panX.coerceIn(width - pw, 0f)
        panY = if (ph <= height) 0f else panY.coerceIn(height - ph, 0f)
        toView.setScale(scale, scale)
        toView.postTranslate(panX, panY)
        toView.invert(toPage)
        dry.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = layoutPage()

    fun open(f: File) {
        file = null
        strokes = emptyList(); undo.clear(); redo.clear()
        paper = Paper.RULED; pageColor = -1; ratio = Ratio.A4
        pdfIndex = -1; bg = null; pics = mutableListOf(); picked = null; panY = 0f
        if (f.exists()) DataInputStream(AtomicFile(f).openRead().buffered()).use { d ->
            var first = d.readInt()
            val v2 = first == -2
            if (v2) { pdfIndex = d.readInt(); first = d.readInt() }
            paper = Paper.entries[first]
            pageColor = d.readInt()
            ratio = Ratio.entries[d.readInt()]
            strokes = List(d.readInt()) {
                val color = d.readInt()
                val size = d.readFloat()
                val batch = MutableStrokeInputBatch()
                repeat(d.readInt()) {
                    val x = d.readFloat()
                    val y = d.readFloat()
                    val t = d.readLong()
                    val pressure = d.readFloat()
                    val tilt = d.readFloat()
                    val turn = d.readFloat()
                    batch.add(InputToolType.STYLUS, x, y, t,
                        pressure = pressure, tiltRadians = tilt, orientationRadians = turn)
                }
                val family = if (color ushr 24 != 0xFF) StockBrushes.highlighter() else StockBrushes.pressurePen()
                Stroke(Brush.createWithColorIntArgb(family, color, size, 0.1f), batch)
            }
            if (v2) repeat(d.readInt()) {
                val name = d.readUTF()
                val box = RectF(d.readFloat(), d.readFloat(), d.readFloat(), d.readFloat())
                pics.add(Pic(name, loadBitmap(File(f.parentFile, name)), box))
            }
        }
        if (pdfIndex >= 0) bg = renderPdf(f.parentFile!!, pdfIndex)
        file = f
        if (!f.exists()) save()
        layoutPage()
    }

    private fun save() {
        val atomic = AtomicFile(file ?: return)
        val out = atomic.startWrite()
        try {
            val d = DataOutputStream(out.buffered())
            d.writeInt(-2); d.writeInt(pdfIndex); d.writeInt(paper.ordinal); d.writeInt(pageColor); d.writeInt(ratio.ordinal)
            d.writeInt(strokes.size)
            strokes.forEach { s ->
                d.writeInt(s.brush.colorIntArgb); d.writeFloat(s.brush.size)
                d.writeInt(s.inputs.size)
                for (i in 0 until s.inputs.size) {
                    val p = s.inputs.get(i)
                    d.writeFloat(p.x); d.writeFloat(p.y); d.writeLong(p.elapsedTimeMillis)
                    d.writeFloat(p.pressure); d.writeFloat(p.tiltRadians); d.writeFloat(p.orientationRadians)
                }
            }
            d.writeInt(pics.size)
            pics.forEach {
                d.writeUTF(it.name)
                listOf(it.box.left, it.box.top, it.box.right, it.box.bottom).forEach(d::writeFloat)
            }
            d.flush()
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
        }
    }

    fun undo() {
        val previous = undo.removeLastOrNull() ?: return
        redo.addLast(strokes); strokes = previous; dry.invalidate(); save()
    }

    fun redo() {
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(strokes); strokes = next; dry.invalidate(); save()
    }

    private fun brush() = if (tool == Tool.HIGHLIGHTER)
        Brush.createWithColorIntArgb(StockBrushes.highlighter(), (inkColor and 0xFFFFFF) or 0x55000000, penSize * 6, 0.1f)
    else Brush.createWithColorIntArgb(StockBrushes.pressurePen(), inkColor, penSize, 0.1f)

    private fun erase(x: Float, y: Float) {
        strokes = strokes.filterNot { s ->
            (0 until s.inputs.size).any { val p = s.inputs.get(it); hypot(p.x - x, p.y - y) < 16f }
        }
        dry.invalidate()
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val type = e.getToolType(i)
                if (pointer != -1) return true
                if (type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER) {
                    finger(e); return true
                }
                val at = floatArrayOf(e.getX(i), e.getY(i))
                toPage.mapPoints(at)
                if (at[0] !in 0f..W || at[1] !in 0f..pageH) return true
                if (tool == Tool.PHOTO) {
                    picked = pics.lastOrNull { it.box.contains(at[0], at[1]) }
                    resizing = picked?.let { at[0] > it.box.right - 80 && at[1] > it.box.bottom - 80 } == true
                    pointer = e.getPointerId(i); lastX = at[0]; lastY = at[1]
                    return true
                }
                requestUnbufferedDispatch(e)
                pointer = e.getPointerId(i)
                erasing = tool == Tool.ERASER || type == MotionEvent.TOOL_TYPE_ERASER
                if (erasing) { beforeErase = strokes; erase(at[0], at[1]) }
                else current = wet.startStroke(e, pointer, brush(), toPage)
            }
            MotionEvent.ACTION_MOVE -> {
                val at = e.findPointerIndex(pointer)
                if (pointer == -1) finger(e)
                if (at < 0) return true
                if (tool == Tool.PHOTO) {
                    val pt = floatArrayOf(e.getX(at), e.getY(at))
                    toPage.mapPoints(pt)
                    picked?.let {
                        if (resizing) {
                            val wide = maxOf(100f, pt[0] - it.box.left)
                            it.box.right = it.box.left + wide
                            it.box.bottom = it.box.top + wide * it.bmp.height / it.bmp.width
                        } else it.box.offset(pt[0] - lastX, pt[1] - lastY)
                    }
                    lastX = pt[0]; lastY = pt[1]
                    dry.invalidate()
                    return true
                }
                if (erasing) {
                    val pt = floatArrayOf(e.getX(at), e.getY(at))
                    toPage.mapPoints(pt)
                    erase(pt[0], pt[1])
                }
                else current?.let { wet.addToStroke(e, pointer, it) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked != MotionEvent.ACTION_CANCEL && e.getPointerId(i) != pointer) return true
                val cancelled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
                if (erasing) { if (strokes.size != beforeErase.size) { commit(beforeErase); save() } }
                else current?.let {
                    if (cancelled) wet.cancelStroke(it, e) else wet.finishStroke(e, pointer, it)
                }
                current = null
                pointer = -1
                if (tool == Tool.PHOTO) save()
            }
        }
        return true
    }

    private fun finger(e: MotionEvent) {
        zoomer.onTouchEvent(e)
        var x = 0f
        var y = 0f
        for (i in 0 until e.pointerCount) { x += e.getX(i) / e.pointerCount; y += e.getY(i) / e.pointerCount }
        if (e.actionMasked == MotionEvent.ACTION_MOVE && fingers == e.pointerCount) {
            panX += x - lastX; panY += y - lastY; layoutPage()
        }
        fingers = e.pointerCount; lastX = x; lastY = y
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        commit(this.strokes)
        this.strokes = this.strokes + strokes.values
        dry.invalidate()
        save()
        wet.removeFinishedStrokes(strokes.keys)
    }
}
