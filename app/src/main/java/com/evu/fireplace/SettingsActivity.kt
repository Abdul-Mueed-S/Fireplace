package com.evu.fireplace

import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.evu.fireplace.databinding.ActivitySettingsBinding
import com.google.android.material.slider.Slider

/** Sliders for the Custom heat level and timer. Changes save as you move them. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        b.btnReset.setOnClickListener {
            Prefs.resetCustom(this)
            build()
        }
        build()
    }

    private fun build() {
        b.rows.removeAllViews()
        row(
            Prefs.Custom.STRESS, "Target chip stress", { "$it%" }, 1,
            "How hard the chip is allowed to work. Higher is hotter. Android begins light throttling at about 84-85%.",
        )
        row(
            Prefs.Custom.BATTERY_C, "Battery limit", { "$it°C" }, 1,
            "Power is held back so the battery stays under this temperature.",
        )
        row(
            Prefs.Custom.RISE_C, "Battery warm-up limit", { "+$it°C" }, 1,
            "Most the battery may warm above where it started.",
        )
        row(
            Prefs.Custom.POWER, "Maximum power", { "$it%" }, 5,
            "Cap on how hard the processor works.",
        )
        row(
            Prefs.Custom.CORES, "Processor cores used", { "$it%" }, 25,
            "Share of the cores that do the work. Fewer cores means a gentler, more even warmth.",
        )
        row(
            Prefs.Custom.MINUTES, "Custom timer", { "$it min" }, 5,
            "Length of the Custom timer button.",
        )
    }

    private fun row(s: Prefs.Setting, title: String, fmt: (Int) -> String, step: Int, help: String) {
        val value = Prefs.get(this, s)
        val d = resources.displayMetrics.density

        val head = TextView(this).apply {
            text = "$title: ${fmt(value)}"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 15f
            setPadding(0, (16 * d).toInt(), 0, 0)
        }
        val slider = Slider(this).apply {
            valueFrom = s.min.toFloat()
            valueTo = s.max.toFloat()
            stepSize = step.toFloat()
            // snap the saved value onto the step grid so the slider accepts it
            this.value = (s.min + ((value - s.min) / step) * step).toFloat().coerceIn(valueFrom, valueTo)
            addOnChangeListener { _, v, _ ->
                Prefs.set(this@SettingsActivity, s, v.toInt())
                head.text = "$title: ${fmt(v.toInt())}"
            }
        }
        val note = TextView(this).apply {
            text = help
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 12f
        }
        b.rows.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        b.rows.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        b.rows.addView(note, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}