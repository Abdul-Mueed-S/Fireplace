package com.evu.fireplace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The lines the behaviour chart can draw. [minSpan] stops a flat line from looking like a mountain. */
enum class Series(
    val label: String,
    val color: Int,
    val minSpan: Float,
    val value: (Sample) -> Float?,
    val format: (Float) -> String,
) {
    POWER("Power", 0xFFFF7A1A.toInt(), 0.2f, { it.duty }, { "%d%%".format((it * 100).roundToInt()) }),
    STRESS("Chip stress", 0xFFFFE066.toInt(), 0.1f, { it.headroom.takeIf { h -> !h.isNaN() } }, { "%d%%".format((it * 100).roundToInt()) }),
    BATTERY("Battery", 0xFFFF8A80.toInt(), 2f, { it.batteryC }, { "%.1f°C".format(it) }),
    CPU("Processor", 0xFF7FA7C9.toInt(), 2f, { it.cpuC }, { "%.1f°C".format(it) }),
    GPU("Graphics", 0xFFB39DDB.toInt(), 2f, { it.gpuC }, { "%.1f°C".format(it) }),
    SKIN("Skin", 0xFF7BC67B.toInt(), 2f, { it.skinC }, { "%.1f°C".format(it) }),
}

/**
 * Multi-line chart of how the phone behaves while the fire burns. Each line is scaled to its own
 * minimum and maximum, so small changes are visible; the legend shows the value and range.
 * Touch and drag to read the exact values at one moment.
 */
class MultiChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var samples: List<Sample> = emptyList()
    private var series: List<Series> = emptyList()
    private var slots = 0
    private var stepSec = 1
    private var touchIndex = -1

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFF3E6
        style = Paint.Style.STROKE
        strokeWidth = 1f * d
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC9A98C.toInt()
        textSize = 11f * sp
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFF3E6.toInt()
        textSize = 11f * sp
    }
    private val path = Path()

    /**
     * [slots] > 0 pins the newest sample to the right edge of a window that many samples wide
     * (the live view). 0 fits all samples across the width (the whole run).
     */
    fun submit(newSamples: List<Sample>, newSeries: Set<Series>, slots: Int, stepSec: Int) {
        samples = newSamples
        series = Series.values().filter { it in newSeries }
        this.slots = slots
        this.stepSec = stepSec
        if (touchIndex >= samples.size) touchIndex = -1
        invalidate()
    }

    private fun clampedTouch(): Int = if (touchIndex in samples.indices) touchIndex else -1

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val n = samples.size

        // --- legend (wraps onto as many rows as it needs)
        val rowH = 16f * d
        val touch = clampedTouch()
        val items = series.map { s ->
            val vals = samples.mapNotNull { s.value(it) }
            val now = if (touch >= 0) s.value(samples[touch]) else samples.lastOrNull()?.let { s.value(it) }
            val text = when {
                vals.isEmpty() -> "${s.label} n/a"
                else -> "${s.label} ${now?.let { s.format(it) } ?: "--"}  (${s.format(vals.min())} to ${s.format(vals.max())})"
            }
            s to text
        }
        var lx = 0f
        var row = 0
        val positions = ArrayList<Triple<Series, String, Pair<Float, Int>>>()
        for ((s, text) in items) {
            val itemW = 14f * d + legendPaint.measureText(text) + 10f * d
            if (lx + itemW > w && lx > 0f) { lx = 0f; row++ }
            positions.add(Triple(s, text, lx to row))
            lx += itemW
        }
        val legendRows = if (items.isEmpty()) 0 else row + 1
        for ((s, text, pos) in positions) {
            dotPaint.color = s.color
            val cy = pos.second * rowH + rowH / 2
            canvas.drawCircle(pos.first + 5f * d, cy, 4f * d, dotPaint)
            canvas.drawText(text, pos.first + 14f * d, cy + 4f * d, legendPaint)
        }

        val left = 4f * d
        val right = w - 4f * d
        val top = legendRows * rowH + 6f * d
        val bottom = h - 18f * d
        if (right <= left || bottom <= top + 20f * d) return

        for (frac in floatArrayOf(0f, 0.5f, 1f)) {
            val y = bottom - (bottom - top) * frac
            canvas.drawLine(left, y, right, y, gridPaint)
        }

        if (series.isEmpty()) {
            val hint = "Pick at least one line above"
            canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, (top + bottom) / 2f, textPaint)
            return
        }
        if (n < 2) {
            val hint = "The chart fills in once the fire is lit"
            canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, (top + bottom) / 2f, textPaint)
            return
        }

        val step = if (slots > 1) (right - left) / (slots - 1) else (right - left) / (n - 1)
        fun x(i: Int) = if (slots > 1) right - (n - 1 - i) * step else left + i * step

        for (s in series) {
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (smp in samples) {
                val v = s.value(smp) ?: continue
                lo = min(lo, v); hi = max(hi, v)
            }
            if (lo > hi) continue // no readings for this line
            if (hi - lo < s.minSpan) {
                val mid = (lo + hi) / 2f
                lo = mid - s.minSpan / 2f
                hi = mid + s.minSpan / 2f
            }
            path.reset()
            var pen = false
            for (i in 0 until n) {
                val v = samples[i].let { s.value(it) }
                if (v == null) { pen = false; continue }
                val y = bottom - (bottom - top) * ((v - lo) / (hi - lo))
                if (pen) path.lineTo(x(i), y) else path.moveTo(x(i), y)
                pen = true
            }
            linePaint.color = s.color
            canvas.drawPath(path, linePaint)
        }

        // --- time axis
        val first = if (slots > 1) "5 min ago" else "start"
        canvas.drawText(first, left, h - 4f * d, textPaint)
        val last = if (touch >= 0) timeLabel(touch, n) else "now"
        canvas.drawText(last, right - textPaint.measureText(last), h - 4f * d, textPaint)

        if (touch >= 0) {
            val tx = x(touch)
            canvas.drawLine(tx, top, tx, bottom, gridPaint)
        }
    }

    private fun timeLabel(i: Int, n: Int): String {
        val secs = if (slots > 1) (n - 1 - i) else i * stepSec
        return if (slots > 1) "${secs}s ago" else "%d:%02d into the run".format(secs / 60, secs % 60)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val n = samples.size
        if (n < 2) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val left = 4f * d
                val right = width - 4f * d
                val raw = if (slots > 1) {
                    val step = (right - left) / (slots - 1)
                    n - 1 - ((right - e.x) / step).roundToInt()
                } else {
                    (((e.x - left) / (right - left)) * (n - 1)).roundToInt()
                }
                touchIndex = raw.coerceIn(0, n - 1)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchIndex = -1
                invalidate()
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()
}