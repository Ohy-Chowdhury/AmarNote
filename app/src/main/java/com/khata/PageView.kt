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
import androidx.input.motionprediction.MotionEventPredictor
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import kotlin.math.*

enum class Pen(val label: String, val alpha: Int, val scale: Float) {
    FOUNTAIN("Fountain pen", 0xFF, 1f), BALL("Ball pen", 0xFE, 1f),
    BRUSH("Brush pen", 0xFF, 2.4f), PENCIL("Pencil", 0xB0, 0.7f)
}
private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
private fun family(color: Int) = when (color ushr 24) {
    0xFF -> StockBrushes.pressurePen()
    0xFE, 0xB0 -> StockBrushes.marker()
    else -> StockBrushes.highlighter()
}

enum class Tool { PEN, HIGHLIGHTER, ERASER, LASSO, PHOTO }
private data class P(val x: Float, val y: Float, val t: Long, val pr: Float, val tilt: Float, val turn: Float)

private fun points(s: Stroke) = List(s.inputs.size) {
    val p = s.inputs.get(it)
    P(p.x, p.y, p.elapsedTimeMillis, p.pressure, p.tiltRadians, p.orientationRadians)
}

private fun away(p: PointF, a: PointF, b: PointF): Float {
    val len = hypot(b.x - a.x, b.y - a.y)
    return if (len < 1f) hypot(p.x - a.x, p.y - a.y)
    else abs((b.x - a.x) * (a.y - p.y) - (a.x - p.x) * (b.y - a.y)) / len
}

private fun simplify(p: List<PointF>, eps: Float): List<PointF> {
    if (p.size < 3) return p
    val far = (1 until p.lastIndex).maxBy { away(p[it], p.first(), p.last()) }
    if (away(p[far], p.first(), p.last()) < eps) return listOf(p.first(), p.last())
    return simplify(p.subList(0, far + 1), eps).dropLast(1) + simplify(p.subList(far, p.size), eps)
}

private fun vertices(p: List<PointF>, eps: Float): List<PointF> {
    val far = p.indices.maxBy { hypot(p[it].x - p[0].x, p[it].y - p[0].y) }
    if (far == 0) return emptyList()
    val v = (simplify(p.subList(0, far + 1), eps).dropLast(1) +
        simplify(p.subList(far, p.size) + p[0], eps).dropLast(1)).toMutableList()
    var i = 0
    while (v.size > 3 && i < v.size) {
        if (away(v[i], v[(i + v.size - 1) % v.size], v[(i + 1) % v.size]) < eps) v.removeAt(i) else i++
    }
    return v
}

private fun build(brush: Brush, list: List<P>): Stroke {
    val batch = MutableStrokeInputBatch()
    list.forEach {
        batch.add(InputToolType.STYLUS, it.x, it.y, it.t,
            pressure = it.pr, tiltRadians = it.tilt, orientationRadians = it.turn)
    }
    return Stroke(brush, batch)
}
enum class Paper { BLANK, RULED, GRID }
enum class Ratio(val label: String, var h: Float) {
    A4("A4", 1414f), TALL("3:4", 1333f), SQUARE("1:1", 1000f), WIDE("16:9", 562f), SCREEN("Screen", 1600f);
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
    var fitPage = false
        set(v) { field = v; zoom = 1f; panX = 0f; panY = 0f; layoutPage() }
    var tool = Tool.PEN
        set(v) { field = v; clearSelection() }
    var smooth = true
    var pen = Pen.FOUNTAIN
    private val held = mutableSetOf<InProgressStrokeId>()
    private var stillX = 0f
    private var stillY = 0f
    private var stillSince = 0L
    private var lasso = mutableListOf<PointF>()
    private var selected = setOf<Stroke>()
    private var moving = false
    private var dx = 0f
    private var dy = 0f
    private var anchor = PointF()
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1976D2.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1976D2.toInt() }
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
            if (lasso.size > 1) lasso.zipWithNext { a, b -> canvas.drawLine(a.x, a.y, b.x, b.y, mark) }
            bounds()?.let { canvas.drawRect(it, mark) }
            picked?.takeIf { tool == Tool.PHOTO }?.let {
                canvas.drawRect(it.box, mark)
                corners(it.box).forEach { c -> canvas.drawCircle(c.x, c.y, 18f, dot) }
            }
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
            val st = if (dark && it.brush.colorIntArgb ushr 24 != 0x55 && it.brush.colorIntArgb and 0xFFFFFF == 0x111111)
                it.copy(it.brush.copyWithColorIntArgb(colorIntArgb = it.brush.colorIntArgb or 0xFFFFFF)) else it
            if (it in selected) {
                canvas.save()
                canvas.translate(dx, dy)
                renderer.draw(canvas, st, Matrix(matrix).apply { preTranslate(dx, dy) })
                canvas.restore()
            } else renderer.draw(canvas, st, matrix)
        }
    }

    private fun corners(r: RectF) =
        listOf(PointF(r.left, r.top), PointF(r.right, r.top), PointF(r.right, r.bottom), PointF(r.left, r.bottom))

    private fun bounds(): RectF? {
        if (selected.isEmpty()) return null
        val all = selected.flatMap { points(it) }
        return RectF(all.minOf { it.x }, all.minOf { it.y }, all.maxOf { it.x }, all.maxOf { it.y })
            .apply { offset(dx, dy); inset(-12f, -12f) }
    }

    private fun inside(x: Float, y: Float): Boolean {
        var hit = false
        var j = lasso.lastIndex
        for (i in lasso.indices) {
            val a = lasso[i]
            val b = lasso[j]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) hit = !hit
            j = i
        }
        return hit
    }

    fun clearSelection() { selected = emptySet(); lasso.clear(); dx = 0f; dy = 0f; dry.invalidate() }

    private fun replaceSelected(change: (Stroke) -> Stroke?) {
        if (selected.isEmpty()) return
        commit(strokes)
        val next = mutableSetOf<Stroke>()
        strokes = strokes.mapNotNull { s -> if (s in selected) change(s)?.also { next.add(it) } else s }
        selected = next
        dry.invalidate(); save()
    }

    fun deleteSelection() = replaceSelected { null }

    fun setColor(c: Int) {
        inkColor = c
        replaceSelected {
            val alpha = it.brush.colorIntArgb and 0xFF000000.toInt()
            it.copy(it.brush.copyWithColorIntArgb(colorIntArgb = (c and 0xFFFFFF) or alpha))
        }
    }

    private fun refine(s: Stroke, hold: Boolean): Stroke {
        var p = points(s)
        if (p.size < 3) return s
        val a = p.first()
        val b = p.last()
        val path = p.zipWithNext { m, n -> hypot(n.x - m.x, n.y - m.y) }.sum()
        val len = hypot(b.x - a.x, b.y - a.y)
        val off = p.maxOf { abs((b.x - a.x) * (a.y - it.y) - (a.x - it.x) * (b.y - a.y)) / maxOf(len, 1f) }
        val high = s.brush.colorIntArgb ushr 24 == 0x55
        val pressure = p.map { it.pr }.average().toFloat()
        fun shape(n: Int, at: (Float) -> Pair<Float, Float>) = build(s.brush, List(n + 1) {
            val (x, y) = at(it.toFloat() / n)
            P(x, y, it * 8L, pressure, a.tilt, a.turn)
        })
        if (len > 60 && ((high && off < maxOf(14f, len * 0.08f)) || (hold && off < len * 0.1f))) {
            var x1 = a.x
            var y1 = a.y
            var x2 = b.x
            var y2 = b.y
            if (abs(y2 - y1) < abs(x2 - x1) * 0.1f) { y1 = (y1 + y2) / 2; y2 = y1 }
            if (abs(x2 - x1) < abs(y2 - y1) * 0.1f) { x1 = (x1 + x2) / 2; x2 = x1 }
            return shape(40) { Pair(x1 + (x2 - x1) * it, y1 + (y2 - y1) * it) }
        }
        if (hold && path > 120 && len < path * 0.2f) {
            val l = p.minOf { it.x }
            val r = p.maxOf { it.x }
            val t = p.minOf { it.y }
            val u = p.maxOf { it.y }
            val cx = (l + r) / 2
            val cy = (t + u) / 2
            val rx = maxOf((r - l) / 2, 1f)
            val ry = maxOf((u - t) / 2, 1f)
            val error = p.map { abs(hypot((it.x - cx) / rx, (it.y - cy) / ry) - 1f) }.average()
            var v = if (error < 0.07) emptyList() else vertices(p.map { PointF(it.x, it.y) }, hypot(r - l, u - t) * 0.07f)
            if (v.size in 3..6) {
                val flat = v.indices.all {
                    val m = v[it]
                    val n = v[(it + 1) % v.size]
                    abs(m.x - n.x) < abs(m.y - n.y) * 0.25f || abs(m.y - n.y) < abs(m.x - n.x) * 0.25f
                }
                if (v.size == 4 && flat) v = listOf(PointF(l, t), PointF(r, t), PointF(r, u), PointF(l, u))
                return shape(v.size * 30) {
                    val f = minOf(it * v.size, v.size - 0.001f)
                    val m = v[f.toInt()]
                    val n = v[(f.toInt() + 1) % v.size]
                    val k = f - f.toInt()
                    Pair(m.x + (n.x - m.x) * k, m.y + (n.y - m.y) * k)
                }
            }
            return shape(90) {
                val angle = it * 2 * PI.toFloat()
                Pair(cx + rx * cos(angle), cy + ry * sin(angle))
            }
        }
        if (!smooth || high) return s
        repeat(3) {
            p = p.mapIndexed { i, c ->
                if (i == 0 || i == p.lastIndex) c else c.copy(
                    x = (p[i - 1].x + 2 * c.x + p[i + 1].x) / 4,
                    y = (p[i - 1].y + 2 * c.y + p[i + 1].y) / 4)
            }
        }
        return build(s.brush, p)
    }

    fun export(canvas: Canvas) = drawPage(canvas, Matrix())

    fun detach() { file = null; flush() }

    fun addPhoto(name: String, wide: Float = 500f) {
        val bmp = loadBitmap(File(file?.parentFile, name))
        pics.add(Pic(name, bmp, RectF(100f, 100f, 100f + wide, 100f + wide * bmp.height / bmp.width)))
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
    private val predictor = MotionEventPredictor.newInstance(this)
    private var current: InProgressStrokeId? = null
    private var erasing = false
    private var beforeErase = listOf<Stroke>()

    init {
        val m = resources.displayMetrics
        Ratio.SCREEN.h = W * maxOf(m.widthPixels, m.heightPixels) / minOf(m.widthPixels, m.heightPixels)
        addView(dry)
        addView(wet)
        wet.addFinishedStrokesListener(this)
        wet.eagerInit()
    }

    private fun commit(old: List<Stroke>) { undo.addLast(old); redo.clear() }

    private fun layoutPage() {
        if (width == 0) return
        val scale = (if (fitPage) minOf(width / W, height / pageH) else width / W) * zoom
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
        flush()
        file = null
        clearSelection(); strokes = emptyList(); undo.clear(); redo.clear()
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
                Stroke(Brush.createWithColorIntArgb(family(color), color, size, 0.1f), batch)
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

    private fun flush() { io.submit {}.get() }

    private fun save() {
        val atomic = AtomicFile(file ?: return)
        val ints = listOf(-2, pdfIndex, paper.ordinal, pageColor, ratio.ordinal)
        val ink = strokes
        val photos = pics.map { it.name to RectF(it.box) }
        io.execute {
            val out = atomic.startWrite()
            try {
                val d = DataOutputStream(out.buffered())
                ints.forEach(d::writeInt)
                d.writeInt(ink.size)
                ink.forEach { s ->
                    d.writeInt(s.brush.colorIntArgb); d.writeFloat(s.brush.size)
                    d.writeInt(s.inputs.size)
                    points(s).forEach { p ->
                        d.writeFloat(p.x); d.writeFloat(p.y); d.writeLong(p.t)
                        d.writeFloat(p.pr); d.writeFloat(p.tilt); d.writeFloat(p.turn)
                    }
                }
                d.writeInt(photos.size)
                photos.forEach { (name, box) ->
                    d.writeUTF(name)
                    listOf(box.left, box.top, box.right, box.bottom).forEach(d::writeFloat)
                }
                d.flush()
                atomic.finishWrite(out)
            } catch (e: Exception) {
                atomic.failWrite(out)
            }
        }
    }

    fun undo() {
        val previous = undo.removeLastOrNull() ?: return
        redo.addLast(strokes); strokes = previous; clearSelection(); save()
    }

    fun redo() {
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(strokes); strokes = next; clearSelection(); save()
    }

    private fun brush() = if (tool == Tool.HIGHLIGHTER)
        Brush.createWithColorIntArgb(StockBrushes.highlighter(), (inkColor and 0xFFFFFF) or 0x55000000, penSize * 6, 0.1f)
    else ((inkColor and 0xFFFFFF) or (pen.alpha shl 24)).let { Brush.createWithColorIntArgb(family(it), it, penSize * pen.scale, 0.1f) }

    private fun erase(x: Float, y: Float) {
        strokes = strokes.filterNot { s ->
            (0 until s.inputs.size).any { val p = s.inputs.get(it); hypot(p.x - x, p.y - y) < 16f }
        }
        dry.invalidate()
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    override fun onTouchEvent(e: MotionEvent): Boolean {
        predictor.record(e)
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
                    val corner = picked?.let { p -> corners(p.box).indexOfFirst { hypot(it.x - at[0], it.y - at[1]) < 50f } } ?: -1
                    resizing = corner >= 0
                    if (resizing) anchor = corners(picked!!.box)[(corner + 2) % 4]
                    else picked = pics.lastOrNull { it.box.contains(at[0], at[1]) }
                    dry.invalidate()
                    pointer = e.getPointerId(i); lastX = at[0]; lastY = at[1]
                    erasing = false
                    return true
                }
                requestUnbufferedDispatch(e)
                pointer = e.getPointerId(i)
                if (tool == Tool.LASSO && type != MotionEvent.TOOL_TYPE_ERASER) {
                    pointer = e.getPointerId(i); lastX = at[0]; lastY = at[1]
                    erasing = false
                    moving = bounds()?.contains(at[0], at[1]) == true
                    if (!moving) { clearSelection(); lasso.add(PointF(at[0], at[1])) }
                    return true
                }
                stillX = e.getX(i); stillY = e.getY(i); stillSince = e.eventTime
                erasing = tool == Tool.ERASER || type == MotionEvent.TOOL_TYPE_ERASER
                if (erasing) { beforeErase = strokes; erase(at[0], at[1]) }
                else current = wet.startStroke(e, pointer, brush(), toPage)
            }
            MotionEvent.ACTION_MOVE -> {
                val at = e.findPointerIndex(pointer)
                if (pointer == -1) finger(e)
                if (at < 0) return true
                if (tool == Tool.LASSO && !erasing) {
                    val pt = floatArrayOf(e.getX(at), e.getY(at))
                    toPage.mapPoints(pt)
                    if (moving) { dx = pt[0] - lastX; dy = pt[1] - lastY }
                    else lasso.add(PointF(pt[0], pt[1]))
                    dry.invalidate()
                    return true
                }
                if (hypot(e.getX(at) - stillX, e.getY(at) - stillY) > 12f) {
                    stillX = e.getX(at); stillY = e.getY(at); stillSince = e.eventTime
                }
                if (tool == Tool.PHOTO) {
                    val pt = floatArrayOf(e.getX(at), e.getY(at))
                    toPage.mapPoints(pt)
                    picked?.let {
                        if (resizing) {
                            val wide = maxOf(100f, abs(pt[0] - anchor.x))
                            val tall = wide * it.bmp.height / it.bmp.width
                            val left = if (pt[0] < anchor.x) anchor.x - wide else anchor.x
                            val top = if (pt[1] < anchor.y) anchor.y - tall else anchor.y
                            it.box.set(left, top, left + wide, top + tall)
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
                else current?.let { wet.addToStroke(e, pointer, it, predictor.predict()) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked != MotionEvent.ACTION_CANCEL && e.getPointerId(i) != pointer) return true
                val cancelled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
                if (tool == Tool.LASSO && !erasing) {
                    if (moving) {
                        val mx = dx
                        val my = dy
                        dx = 0f; dy = 0f
                        replaceSelected { s -> build(s.brush, points(s).map { it.copy(x = it.x + mx, y = it.y + my) }) }
                    } else {
                        selected = strokes.filter { s -> points(s).let { all -> all.count { inside(it.x, it.y) } > all.size / 2 } }.toSet()
                        lasso.clear()
                    }
                    pointer = -1
                    dry.invalidate()
                    return true
                }
                if (erasing) { if (strokes.size != beforeErase.size) { commit(beforeErase); save() } }
                else current?.let {
                    if (e.eventTime - stillSince > 500) held.add(it)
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
        this.strokes = this.strokes + strokes.map { (id, s) -> refine(s, held.remove(id)) }
        dry.invalidate()
        save()
        wet.removeFinishedStrokes(strokes.keys)
    }
}
