package com.evu.fireplace

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Oscilloscope-style viewer for the CSV runs the fire records. Pick a recording, pick a predefined
 * graph (or tick your own channels), then zoom, pan and measure with two cursors.
 */
class ScopeActivity : AppCompatActivity() {

    /** A ready-made view: which channels to show and how much of the run (0 = the whole run). */
    private class Preset(val name: String, val desc: String, val channels: List<Ch>, val spanSec: Float)

    private val presets = listOf(
        Preset(
            "Warm-up",
            "How fast the chip heats once the fire is lit. Chip stress climbs while power starts at full and then eases back; " +
                    "the battery lags far behind the chip. First 5 minutes.",
            listOf(Ch.POWER, Ch.STRESS, Ch.CPU, Ch.BATTERY), 300f,
        ),
        Preset(
            "Heat flow",
            "Heat travels from the chip to the outer shell and the battery. The chip reacts in seconds; the shell and battery take " +
                    "minutes. The gaps between the lines show how well heat escapes the chip.",
            listOf(Ch.CPU, Ch.GPU, Ch.SKIN, Ch.BATTERY), 0f,
        ),
        Preset(
            "Controller",
            "The governor at work: it spends full power until chip stress reaches its target, then trims power to hold it steady.",
            listOf(Ch.POWER, Ch.STRESS), 0f,
        ),
        Preset(
            "Throttling",
            "When Android starts throttling (light at about 85% chip stress) and how the app backs off. Steps in the throttle level " +
                    "line are Android reacting to heat.",
            listOf(Ch.THERMAL, Ch.STRESS, Ch.POWER, Ch.CPU), 0f,
        ),
        Preset(
            "Battery",
            "Battery drain and warming against power. The slope of the level line is how fast the fire drains the battery.",
            listOf(Ch.BATPCT, Ch.BATTERY, Ch.POWER), 0f,
        ),
        Preset(
            "Heating rates",
            "How fast things are heating, in degrees or percent per minute. Zero means thermal balance: the longer a line sits near " +
                    "zero, the steadier the heat.",
            listOf(Ch.BAT_RATE, Ch.CPU_RATE, Ch.STRESS_RATE), 0f,
        ),
    )

    private class Row(
        val ch: Ch,
        val check: CheckBox,
        val details: LinearLayout,
        val scaleText: TextView,
        val readout: TextView,
    )

    /** The screen's views, found by id (no generated binding class needed). */
    private class Views(a: AppCompatActivity) {
        val btnBack: MaterialButton = a.findViewById(R.id.btnBack)
        val scope: ScopeView = a.findViewById(R.id.scope)
        val switchFollow: SwitchMaterial = a.findViewById(R.id.switchFollow)
        val switchCursors: SwitchMaterial = a.findViewById(R.id.switchCursors)
        val positionSlider: Slider = a.findViewById(R.id.positionSlider)
        val btnZoomIn: MaterialButton = a.findViewById(R.id.btnZoomIn)
        val btnZoomOut: MaterialButton = a.findViewById(R.id.btnZoomOut)
        val btnFit: MaterialButton = a.findViewById(R.id.btnFit)
        val emptyText: TextView = a.findViewById(R.id.emptyText)
        val logSpinner: Spinner = a.findViewById(R.id.logSpinner)
        val presetRow: LinearLayout = a.findViewById(R.id.presetRow)
        val presetDesc: TextView = a.findViewById(R.id.presetDesc)
        val channelRows: LinearLayout = a.findViewById(R.id.channelRows)
    }

    private lateinit var b: Views
    private val rows = LinkedHashMap<Ch, Row>()
    private var files: List<File> = emptyList()
    private var selected: File? = null
    private var lastSize = -1L
    private var syncing = false
    private var preset: Preset = presets[0]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scope)
        b = Views(this)

        b.btnBack.setOnClickListener { finish() }
        buildPresets()
        buildRows()

        b.scope.onViewChanged = { _ ->
            syncUi()
        }
        b.switchFollow.setOnCheckedChangeListener { _, on ->
            if (syncing) return@setOnCheckedChangeListener
            b.scope.follow = on
            if (on) b.scope.goLive() else b.scope.invalidate()
        }
        b.switchCursors.setOnCheckedChangeListener { _, on ->
            if (syncing) return@setOnCheckedChangeListener
            b.scope.setCursors(on)
        }
        b.positionSlider.addOnChangeListener { _, v, fromUser ->
            if (fromUser) b.scope.setStart(v / 1000f * b.scope.maxStart(), true)
        }
        b.btnZoomIn.setOnClickListener { b.scope.zoomBy(2f) }
        b.btnZoomOut.setOnClickListener { b.scope.zoomBy(0.5f) }
        b.btnFit.setOnClickListener {
            b.scope.fitAll()
            b.scope.follow = false
            syncUi()
        }

        refreshFiles()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2000)
                    val f = selected ?: continue
                    // A fire that is burning right now keeps adding rows: reload when the file grew.
                    if (f == LogWriter.current() && f.length() != lastSize) loadFile(f, fresh = false)
                }
            }
        }
    }

    // ---------------------------------------------------------------- recordings

    private fun refreshFiles() {
        files = LogWriter.all(this)
        val live = LogWriter.current()
        val names = files.map { f ->
            // fireplace_20261128_114419_high.csv  ->  28 Nov 11:44 - High
            val parts = f.nameWithoutExtension.split("_")
            val label = if (parts.size >= 4) {
                val d = parts[1]
                val t = parts[2]
                val month = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
                    .getOrElse((d.substring(4, 6).toIntOrNull() ?: 1) - 1) { "?" }
                "${d.substring(6, 8)} $month ${t.substring(0, 2)}:${t.substring(2, 4)} - ${parts[3].replaceFirstChar { it.uppercase() }}"
            } else f.nameWithoutExtension
            if (f == live) "$label  (live)" else label
        }
        b.emptyText.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        b.logSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        b.logSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val f = files.getOrNull(position) ?: return
                if (f == selected) return
                selected = f
                lastSize = -1L
                loadFile(f, fresh = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (files.isEmpty()) {
            selected = null
            b.scope.setData(null, false)
            applyPreset(preset)
        }
    }

    private fun loadFile(file: File, fresh: Boolean) {
        lifecycleScope.launch {
            val size = file.length()
            val data = withContext(Dispatchers.Default) { ScopeLoader.load(file) }
            if (file != selected) return@launch
            lastSize = size
            b.scope.setData(data, !fresh)
            if (fresh) applyPreset(preset) else syncUi()
        }
    }

    // ---------------------------------------------------------------- presets

    private fun buildPresets() {
        presets.forEach { p ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = p.name
                setOnClickListener { applyPreset(p) }
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(8)
            b.presetRow.addView(btn, lp)
        }
    }

    private fun applyPreset(p: Preset) {
        preset = p
        b.presetDesc.text = p.desc
        val scope = b.scope
        val dur = scope.data?.duration ?: 0f
        if (p.spanSec > 0f) scope.setWindow(0f, p.spanSec.coerceAtMost(max(dur, 10f))) else scope.fitAll()
        scope.follow = false
        val from = scope.visibleStart()
        val to = scope.visibleEnd()
        for (ch in Ch.values()) {
            val cfg = scope.traces[ch] ?: continue
            cfg.enabled = ch in p.channels
            if (cfg.enabled) scope.autoScale(ch, from, to)
        }
        syncUi()
    }

    // ---------------------------------------------------------------- channel rows

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun smallButton(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 14f
            minimumWidth = 0
            minWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }

    private fun buildRows() {
        val scope = b.scope
        Ch.values().forEach { ch ->
            val cfg = scope.traces[ch]!!
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val check = CheckBox(this).apply {
                text = ch.label
                setTextColor(ch.color)
                buttonTintList = ColorStateList.valueOf(ch.color)
                setOnCheckedChangeListener { _, on ->
                    if (syncing) return@setOnCheckedChangeListener
                    cfg.enabled = on
                    if (on) scope.autoScale(ch, scope.visibleStart(), scope.visibleEnd())
                    syncUi()
                }
            }
            val scaleText = TextView(this).apply {
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(scaleText)
                addView(smallButton("−") {
                    cfg.perDiv = ScopeView.stepNice(cfg.perDiv, true); syncUi()
                })
                addView(smallButton("+") {
                    cfg.perDiv = max(ScopeView.stepNice(cfg.perDiv, false), ch.minPerDiv / 10f); syncUi()
                })
                addView(smallButton("▲") { cfg.pos += 0.5f; syncUi() })
                addView(smallButton("▼") { cfg.pos -= 0.5f; syncUi() })
                addView(smallButton("A") { scope.autoScale(ch, scope.visibleStart(), scope.visibleEnd()); syncUi() })
            }
            val readout = TextView(this).apply {
                setTextColor(ch.color)
                typeface = Typeface.MONOSPACE
                textSize = 12f
            }
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(controls)
                addView(readout)
            }
            box.addView(check)
            box.addView(details)
            b.channelRows.addView(box)
            rows[ch] = Row(ch, check, details, scaleText, readout)
        }
    }

    // ---------------------------------------------------------------- keeping the screen in step

    private fun syncUi() {
        val scope = b.scope
        syncing = true
        for ((ch, row) in rows) {
            val cfg = scope.traces[ch] ?: continue
            row.check.isChecked = cfg.enabled
            row.details.visibility = if (cfg.enabled) View.VISIBLE else View.GONE
            row.scaleText.text = "${fmtScale(cfg.perDiv)} ${ch.unit}/div"
        }
        b.switchFollow.isChecked = scope.follow
        b.switchCursors.isChecked = scope.cursorsOn
        val maxStart = scope.maxStart()
        b.positionSlider.isEnabled = maxStart > 0f
        b.positionSlider.value = if (maxStart > 0f) (scope.viewStart / maxStart * 1000f).coerceIn(0f, 1000f) else 0f
        syncing = false
        updateReadouts()
        scope.invalidate()
    }

    private fun fmtScale(v: Float): String =
        if (v >= 10f) "%.0f".format(v) else if (v >= 1f) "%.1f".format(v) else if (v >= 0.1f) "%.2f".format(v) else "%.3f".format(v)

    private fun updateReadouts() {
        val scope = b.scope
        val data = scope.data
        for ((ch, row) in rows) {
            val cfg = scope.traces[ch] ?: continue
            if (!cfg.enabled) continue
            if (data == null) {
                row.readout.text = "no data"
                continue
            }
            row.readout.text = if (scope.cursorsOn) {
                val a = data.valueAt(ch, scope.cursorA)
                val bb = data.valueAt(ch, scope.cursorB)
                if (a == null || bb == null) {
                    "A ${a?.let { fmtValue(ch, it) } ?: "--"}   B ${bb?.let { fmtValue(ch, it) } ?: "--"}   ${ch.unit}"
                } else {
                    val dv = bb - a
                    val dt = scope.cursorB - scope.cursorA
                    val rate = if (dt != 0f && ch.unit != "°C/min" && ch.unit != "%/min") {
                        "   %+.2f ${ch.unit}/min".format(dv / dt * 60f)
                    } else ""
                    "A ${fmtValue(ch, a)}   B ${fmtValue(ch, bb)}   Δ ${"%+.${ch.decimals}f".format(dv)} ${ch.unit}$rate"
                }
            } else {
                val st = data.stats(ch, scope.visibleStart(), scope.visibleEnd())
                if (st == null) "no readings in view" else
                    "min ${fmtValue(ch, st.min)}  max ${fmtValue(ch, st.max)}  avg ${fmtValue(ch, st.avg)}  end ${fmtValue(ch, st.last)} ${ch.unit}"
            }
        }
    }
}