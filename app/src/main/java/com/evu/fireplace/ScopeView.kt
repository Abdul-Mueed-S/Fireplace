package com.evu.fireplace

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Vertical setup of one channel: [perDiv] units per grid square, [mid] is the value at the centre line. */
class TraceCfg(var enabled: Boolean = false, var perDiv: Float = 1f, var mid: Float = 0f, var pos: Float = 0f)

/**
 * An oscilloscope-style screen: 10 x 8 graticule, one trace per enabled channel, each with its own
 * volts-per-division style scale and position. Drag to pan, pinch to zoom time, double-tap to fit
 * everything. With cursors on, drag to move cursor A or B.
 */
class ScopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    companion object {
        const val COLS = 10
        const val ROWS = 8

        /** The next 1-2-5 step above ([larger] = true) or below the given scale. */
        fun stepNice(cur: Float, larger: Boolean): Float {
            val e = Math.floor(Math.log10(cur.toDouble())).toInt()
            val base = Math.pow(10.0, e.toDouble()).toFloat()
            val m = cur / base
            return if (larger) {
                when {
                    m < 1.5f -> 2f * base
                    m < 3.5f -> 5f * base
                    else -> 10f * base
                }
            } else {
                when {
                    m < 1.5f -> 0.5f * base
                    m < 3.5f -> 1f * base
                    m < 7f -> 2f * base
                    else -> 5f * base
                }
            }
        }

        /** Smallest 1-2-5 value that is at least [x]. */
        fun niceCeil(x: Float): Float {
            if (x <= 0f) return 1f
            val e = Math.floor(Math.log10(x.toDouble())).toInt()
            val base = Math.pow(10.0, e.toDouble()).toFloat()
            val m = x / base
            return when {
                m <= 1.0001f -> base
                m <= 2.0001f -> 2f * base
                m <= 5.0001f -> 5f * base
                else -> 10f * base
            }
        }

        fun fmtClock(sec: Float): String {
            val s = max(0, sec.toInt())
            return "%d:%02d".format(s / 60, s % 60)
        }

        fun fmtSpan(sec: Float): String = when {
            sec < 1f -> "%.1f s".format(sec)
            sec < 60f -> if (abs(sec - sec.toInt()) < 0.05f) "${sec.toInt()} s" else "%.1f s".format(sec)
            else -> {
                val m = sec / 60f
                if (abs(m - m.toInt()) < 0.05f) "${m.toInt()} min" else "%.1f min".format(m)
            }
        }
    }

    var data: ScopeData? = null
        private set
    val traces = LinkedHashMap<Ch, TraceCfg>()

    /** Time at the left edge, and seconds per horizontal division. */
    var viewStart = 0f
        private set
    var secPerDiv = 30f
        private set

    var follow = false
    var cursorsOn = false
        private set
    var cursorA = 0f
        private set
    var cursorB = 0f
        private set

    /** Called after every change to the view or cursors; the flag is true when the person caused it. */
    var onViewChanged: ((Boolean) -> Unit)? = null

    private var activeCursor = 0
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val plot = RectF()

    private val bgPaint = Paint().apply { color = 0xFF040A06.toInt() }
    private val minorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3300E676
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x6600E676
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * d
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7FBF9F.toInt()
        textSize = 10f * sp
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        pathEffect = DashPathEffect(floatArrayOf(8f * d, 5f * d), 0f)
    }
    private val path = Path()
    private val marker = Path()

    init {
        Ch.values().forEach { traces[it] = TraceCfg() }
    }

    // ---------------------------------------------------------------- data and view control

    private fun duration() = data?.duration ?: 0f
    private fun span() = COLS * secPerDiv
    private fun minSecPerDiv() = 1f
    private fun maxSecPerDiv() = max(duration() * 1.05f / COLS, 2f)

    private fun clampView() {
        secPerDiv = secPerDiv.coerceIn(minSecPerDiv(), maxSecPerDiv())
        viewStart = viewStart.coerceIn(0f, max(0f, duration() - span()))
    }

    private fun changed(user: Boolean) {
        invalidate()
        onViewChanged?.invoke(user)
    }

    fun setData(newData: ScopeData?, keepView: Boolean) {
        data = newData
        if (!keepView) fitAll() else {
            clampView()
            if (follow) goLive()
        }
        if (cursorA > duration()) cursorA = duration()
        if (cursorB > duration()) cursorB = duration()
        changed(false)
    }

    fun fitAll() {
        secPerDiv = max(duration() / COLS, minSecPerDiv())
        viewStart = 0f
        changed(false)
    }

    fun goLive() {
        viewStart = max(0f, duration() - span())
        changed(false)
    }

    fun setWindow(start: Float, spanSec: Float) {
        secPerDiv = (spanSec / COLS).coerceIn(minSecPerDiv(), maxSecPerDiv())
        viewStart = start
        clampView()
        changed(false)
    }

    fun setStart(start: Float, user: Boolean) {
        viewStart = start
        clampView()
        if (user) follow = false
        changed(user)
    }

    fun zoomBy(factor: Float) {
        val centre = viewStart + span() / 2f
        secPerDiv = (secPerDiv / factor).coerceIn(minSecPerDiv(), maxSecPerDiv())
        viewStart = centre - span() / 2f
        clampView()
        follow = false
        changed(true)
    }

    fun visibleStart() = viewStart
    fun visibleEnd() = min(viewStart + span(), duration())
    fun maxStart() = max(0f, duration() - span())

    fun setCursors(on: Boolean) {
        cursorsOn = on
        if (on) {
            cursorA = viewStart + span() * 0.3f
            cursorB = viewStart + span() * 0.7f
            clampCursors()
        }
        changed(true)
    }

    private fun clampCursors() {
        cursorA = cursorA.coerceIn(0f, duration())
        cursorB = cursorB.coerceIn(0f, duration())
    }

    /** Fits one channel to the given stretch of the recording: centred, with room to spare. */
    fun autoScale(ch: Ch, from: Float = 0f, to: Float = duration()) {
        val cfg = traces[ch] ?: return
        val st = data?.stats(ch, from, to)
        if (st == null) {
            cfg.perDiv = max(ch.minPerDiv, 1f); cfg.mid = 0f; cfg.pos = 0f
        } else {
            val range = max(st.max - st.min, ch.minPerDiv * 2f)
            cfg.perDiv = niceCeil(range / 6.4f)
            cfg.mid = (st.max + st.min) / 2f
            cfg.pos = 0f
        }
        invalidate()
    }

    // ---------------------------------------------------------------- drawing

    private fun xOf(t: Float) = plot.left + (t - viewStart) / span() * plot.width()
    private fun tOf(x: Float) = viewStart + (x - plot.left) / plot.width() * span()

    override fun onDraw(canvas: Canvas) {
        plot.set(6f * d, 6f * d, width - 6f * d, height - 20f * d)
        canvas.drawPaint(bgPaint)
        textPaint.color = 0xFF7FBF9F.toInt()
        val divW = plot.width() / COLS
        val divH = plot.height() / ROWS

        // graticule
        for (i in 0..COLS) {
            val x = plot.left + i * divW
            canvas.drawLine(x, plot.top, x, plot.bottom, if (i == COLS / 2) centerPaint else minorPaint)
        }
        for (j in 0..ROWS) {
            val y = plot.top + j * divH
            canvas.drawLine(plot.left, y, plot.right, y, if (j == ROWS / 2) centerPaint else minorPaint)
        }
        // fine ticks along the centre lines
        for (i in 0 until COLS * 5) {
            val x = plot.left + i * divW / 5f
            canvas.drawLine(x, plot.centerY() - 3f * d, x, plot.centerY() + 3f * d, minorPaint)
        }
        for (j in 0 until ROWS * 5) {
            val y = plot.top + j * divH / 5f
            canvas.drawLine(plot.centerX() - 3f * d, y, plot.centerX() + 3f * d, y, minorPaint)
        }

        val dat = data
        if (dat == null || dat.t.size < 2) {
            val msg = "No data yet - light the fire to record a run"
            canvas.drawText(msg, (width - textPaint.measureText(msg)) / 2f, plot.centerY(), textPaint)
            return
        }

        // traces
        canvas.save()
        canvas.clipRect(plot)
        val i0 = max(0, dat.indexAt(viewStart) - 1)
        val i1 = min(dat.t.size - 1, dat.indexAt(viewStart + span()) + 1)
        for ((ch, cfg) in traces) {
            if (!cfg.enabled) continue
            val vals = dat.values[ch] ?: continue
            path.reset()
            var pen = false
            for (i in i0..i1) {
                val v = vals[i]
                if (v.isNaN()) { pen = false; continue }
                val x = xOf(dat.t[i])
                val y = plot.centerY() - ((v - cfg.mid) / cfg.perDiv + cfg.pos) * divH
                if (pen) path.lineTo(x, y) else path.moveTo(x, y)
                pen = true
            }
            tracePaint.color = ch.color
            canvas.drawPath(path, tracePaint)
        }

        // channel level markers on the left edge (where the centre value of each trace sits)
        for ((ch, cfg) in traces) {
            if (!cfg.enabled) continue
            val y = plot.centerY() - cfg.pos * divH
            markerPaint.color = ch.color
            marker.reset()
            marker.moveTo(plot.left, y - 5f * d)
            marker.lineTo(plot.left + 8f * d, y)
            marker.lineTo(plot.left, y + 5f * d)
            marker.close()
            canvas.drawPath(marker, markerPaint)
        }

        // cursors
        if (cursorsOn) {
            cursorPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawLine(xOf(cursorA), plot.top, xOf(cursorA), plot.bottom, cursorPaint)
            cursorPaint.color = 0xFFFFD54F.toInt()
            canvas.drawLine(xOf(cursorB), plot.top, xOf(cursorB), plot.bottom, cursorPaint)
            textPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawText("A", xOf(cursorA) + 3f * d, plot.top + 12f * d, textPaint)
            textPaint.color = 0xFFFFD54F.toInt()
            canvas.drawText("B", xOf(cursorB) + 3f * d, plot.top + 12f * d, textPaint)
            textPaint.color = 0xFF7FBF9F.toInt()
        }
        canvas.restore()

        // time labels under each division
        val skip = if (divW < 46f * d) 2 else 1
        for (i in 0..COLS step skip) {
            val label = fmtClock(viewStart + i * secPerDiv)
            val w = textPaint.measureText(label)
            val x = (plot.left + i * divW - w / 2f).coerceIn(0f, width - w)
            canvas.drawText(label, x, height - 5f * d, textPaint)
        }

        // corner readouts
        val top = "${fmtSpan(secPerDiv)}/div"
        canvas.drawText(top, plot.left + 14f * d, plot.top + 12f * d, textPaint)
        if (follow) {
            textPaint.color = 0xFF00E676.toInt()
            val f = "FOLLOW"
            canvas.drawText(f, plot.right - textPaint.measureText(f) - 4f * d, plot.top + 12f * d, textPaint)
            textPaint.color = 0xFF7FBF9F.toInt()
        }
        if (cursorsOn) {
            val dt = "Δt " + fmtClock(abs(cursorB - cursorA)) + "  (" + "%.0f".format(abs(cursorB - cursorA)) + " s)"
            canvas.drawText(dt, plot.centerX() - textPaint.measureText(dt) / 2f, plot.bottom - 6f * d, textPaint)
        }
    }

    // ---------------------------------------------------------------- touch

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (plot.width() <= 0f) return true
                val fx = detector.focusX
                val tFocus = tOf(fx)
                secPerDiv = (secPerDiv / detector.scaleFactor).coerceIn(minSecPerDiv(), maxSecPerDiv())
                viewStart = tFocus - (fx - plot.left) / plot.width() * span()
                clampView()
                follow = false
                changed(true)
                return true
            }
        },
    )

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                fitAll()
                follow = false
                changed(true)
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (cursorsOn || scaleDetector.isInProgress || plot.width() <= 0f) return false
                viewStart += distanceX / plot.width() * span()
                clampView()
                follow = false
                changed(true)
                return true
            }
        },
    )

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(e)
        if (cursorsOn && !scaleDetector.isInProgress && e.pointerCount == 1) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeCursor = if (abs(e.x - xOf(cursorA)) <= abs(e.x - xOf(cursorB))) 0 else 1
                    moveCursor(e.x)
                }
                MotionEvent.ACTION_MOVE -> moveCursor(e.x)
            }
            return true
        }
        gestures.onTouchEvent(e)
        return true
    }

    private fun moveCursor(x: Float) {
        val t = tOf(x).coerceIn(0f, duration())
        if (activeCursor == 0) cursorA = t else cursorB = t
        changed(true)
    }
}