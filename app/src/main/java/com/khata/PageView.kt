package com.khata

import android.content.Context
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

class PageView(context: Context) : FrameLayout(context), InProgressStrokesFinishedListener {
    var tool = Tool.PEN
    var inkColor = 0xFF111111.toInt()
    var penSize = 5f
    var paper = Paper.RULED
        set(v) { field = v; dry.invalidate() }
    var pageColor = 0xFFFFFFFF.toInt()
        set(v) { field = v; dry.invalidate() }

    private var strokes = listOf<Stroke>()
    private val undo = ArrayDeque<List<Stroke>>()
    private val redo = ArrayDeque<List<Stroke>>()
    private val renderer = CanvasStrokeRenderer.create()
    private val identity = Matrix()
    private val line = Paint().apply { color = 0x553A6EA5; strokeWidth = 2f }
    private val margin = Paint().apply { color = 0x66D9534F; strokeWidth = 2f }

    private val dry = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(pageColor)
            if (paper != Paper.BLANK) {
                var y = 120f
                while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, line); y += 64f }
            }
            if (paper == Paper.GRID) {
                var x = 64f
                while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), line); x += 64f }
            }
            if (paper == Paper.RULED) canvas.drawLine(120f, 0f, 120f, height.toFloat(), margin)
            strokes.forEach { renderer.draw(canvas, it, identity) }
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

    fun undo() {
        val previous = undo.removeLastOrNull() ?: return
        redo.addLast(strokes); strokes = previous; dry.invalidate()
    }

    fun redo() {
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(strokes); strokes = next; dry.invalidate()
    }

    private fun brush() = if (tool == Tool.HIGHLIGHTER)
        Brush.createWithColorIntArgb(StockBrushes.highlighter(), (inkColor and 0xFFFFFF) or 0x55000000, penSize * 6, 0.1f)
    else Brush.createWithColorIntArgb(StockBrushes.pressurePen(), inkColor, penSize, 0.1f)

    private fun erase(x: Float, y: Float) {
        strokes = strokes.filterNot { s ->
            (0 until s.inputs.size).any { val p = s.inputs.get(it); hypot(p.x - x, p.y - y) < 24f }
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
                requestUnbufferedDispatch(e)
                pointer = e.getPointerId(i)
                erasing = tool == Tool.ERASER || type == MotionEvent.TOOL_TYPE_ERASER
                if (erasing) { beforeErase = strokes; erase(e.getX(i), e.getY(i)) }
                else current = wet.startStroke(e, pointer, brush())
            }
            MotionEvent.ACTION_MOVE -> {
                val at = e.findPointerIndex(pointer)
                if (at < 0) return true
                if (erasing) erase(e.getX(at), e.getY(at))
                else current?.let { wet.addToStroke(e, pointer, it) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked != MotionEvent.ACTION_CANCEL && e.getPointerId(i) != pointer) return true
                val cancelled = e.actionMasked == MotionEvent.ACTION_CANCEL || (e.flags and MotionEvent.FLAG_CANCELED) != 0
                if (erasing) { if (strokes.size != beforeErase.size) commit(beforeErase) }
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
        wet.removeFinishedStrokes(strokes.keys)
    }
}
