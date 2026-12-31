package com.khata

import android.content.Context
import android.graphics.Color
import android.util.AtomicFile
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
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

enum class Tool { PEN, HIGHLIGHTER, ERASER }
enum class Paper { BLANK, RULED, GRID }
enum class Ratio(val label: String, val h: Float) {
    A4("A4", 1414f), TALL("3:4", 1333f), SQUARE("1:1", 1000f), WIDE("16:9", 562f)
}
const val W = 1000f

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
            val h = ratio.h
            canvas.clipRect(0f, 0f, W, h)
            canvas.drawColor(pageColor)
            if (paper != Paper.BLANK) {
                var y = 90f
                while (y < h) { canvas.drawLine(0f, y, W, y, line); y += 45f }
            }
            if (paper == Paper.GRID) {
                var x = 45f
                while (x < W) { canvas.drawLine(x, 0f, x, h, line); x += 45f }
            }
            if (paper == Paper.RULED) canvas.drawLine(90f, 0f, 90f, h, margin)
            val dark = Color.luminance(pageColor) < 0.2f
            strokes.forEach {
                val st = if (dark && it.brush.colorIntArgb == 0xFF111111.toInt())
                    it.copy(it.brush.copyWithColorIntArgb(colorIntArgb = -1)) else it
                renderer.draw(canvas, st, toView)
            }
            canvas.restore()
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
        val scale = minOf(width / W, height / ratio.h)
        toView.setScale(scale, scale)
        toView.postTranslate((width - W * scale) / 2, (height - ratio.h * scale) / 2)
        toView.invert(toPage)
        dry.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = layoutPage()

    fun open(f: File) {
        file = null
        strokes = emptyList(); undo.clear(); redo.clear()
        paper = Paper.RULED; pageColor = -1; ratio = Ratio.A4
        if (f.exists()) DataInputStream(AtomicFile(f).openRead().buffered()).use { d ->
            paper = Paper.entries[d.readInt()]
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
        }
        file = f
        save()
        layoutPage()
    }

    private fun save() {
        val atomic = AtomicFile(file ?: return)
        val out = atomic.startWrite()
        try {
            val d = DataOutputStream(out.buffered())
            d.writeInt(paper.ordinal); d.writeInt(pageColor); d.writeInt(ratio.ordinal)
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
                if (pointer != -1 || (type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER)) return true
                val at = floatArrayOf(e.getX(i), e.getY(i))
                toPage.mapPoints(at)
                if (at[0] !in 0f..W || at[1] !in 0f..ratio.h) return true
                requestUnbufferedDispatch(e)
                pointer = e.getPointerId(i)
                erasing = tool == Tool.ERASER || type == MotionEvent.TOOL_TYPE_ERASER
                if (erasing) { beforeErase = strokes; erase(at[0], at[1]) }
                else current = wet.startStroke(e, pointer, brush(), toPage)
            }
            MotionEvent.ACTION_MOVE -> {
                val at = e.findPointerIndex(pointer)
                if (at < 0) return true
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
            }
        }
        return true
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        commit(this.strokes)
        this.strokes = this.strokes + strokes.values
        dry.invalidate()
        save()
        wet.removeFinishedStrokes(strokes.keys)
    }
}
