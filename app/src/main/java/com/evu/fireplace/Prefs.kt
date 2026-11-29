package com.evu.fireplace

import android.content.Context

/** The settings the app remembers. Also used by the tile, shortcuts and settings screen. */
object Prefs {
    private const val FILE = "fireplace"

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---- what was picked on the main screen

    fun level(c: Context): HeatLevel =
        HeatLevel.values().getOrElse(sp(c).getInt("level", HeatLevel.MEDIUM.ordinal)) { HeatLevel.MEDIUM }

    fun setLevel(c: Context, level: HeatLevel) {
        sp(c).edit().putInt("level", level.ordinal).apply()
        FireWidget.refreshAll(c)
    }

    fun minutes(c: Context): Int = sp(c).getInt("minutes", 30).coerceIn(1, HeatLevel.MAX_MINUTES)

    fun setMinutes(c: Context, minutes: Int) {
        sp(c).edit().putInt("minutes", minutes).apply()
        FireWidget.refreshAll(c)
    }

    fun keepScreenOn(c: Context): Boolean = sp(c).getBoolean("keep_screen_on", false)

    fun setKeepScreenOn(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("keep_screen_on", on).apply()
    }

    // ---- the behaviour chart: which lines are drawn, and whether it shows the whole run

    fun chartSeries(c: Context): Set<Series> {
        val saved = sp(c).getString("chart_series", null)
            ?: return setOf(Series.STRESS, Series.BATTERY, Series.CPU, Series.SKIN)
        return saved.split(",").mapNotNull { n -> Series.values().firstOrNull { it.name == n } }.toSet()
    }

    fun setChartSeries(c: Context, set: Set<Series>) {
        sp(c).edit().putString("chart_series", set.joinToString(",") { it.name }).apply()
    }

    fun chartWholeRun(c: Context): Boolean = sp(c).getBoolean("chart_whole_run", false)

    fun setChartWholeRun(c: Context, whole: Boolean) {
        sp(c).edit().putBoolean("chart_whole_run", whole).apply()
    }

    // ---- the Custom heat level and timer (whole numbers, set in Settings)
    // The ranges stop short of anything the safety checks wouldn't catch anyway: the hard
    // battery ceiling, the rise limit, moderate throttling and the rest still apply to Custom.

    object Custom {
        val STRESS = Setting("c_stress", 80, 60, 88)      // target chip stress, %
        val BATTERY_C = Setting("c_batt", 40, 34, 43)     // battery temperature to stay under, °C
        val RISE_C = Setting("c_rise", 6, 2, 10)          // allowed battery warm-up, °C
        val POWER = Setting("c_power", 75, 20, 100)       // maximum power, %
        val CORES = Setting("c_cores", 75, 25, 100)       // share of CPU cores used, %
        val MINUTES = Setting("c_minutes", 45, 5, 180)    // custom timer, minutes
        val all = listOf(STRESS, BATTERY_C, RISE_C, POWER, CORES, MINUTES)
    }

    class Setting(val key: String, val default: Int, val min: Int, val max: Int)

    fun get(c: Context, s: Setting): Int = sp(c).getInt(s.key, s.default).coerceIn(s.min, s.max)

    fun set(c: Context, s: Setting, value: Int) {
        sp(c).edit().putInt(s.key, value.coerceIn(s.min, s.max)).apply()
    }

    fun resetCustom(c: Context) {
        val e = sp(c).edit()
        Custom.all.forEach { e.remove(it.key) }
        e.apply()
    }

    fun customMinutes(c: Context): Int = get(c, Custom.MINUTES)

    /** Copies the saved Custom settings into HeatLevel.CUSTOM, which the governor then reads. */
    fun loadCustom(c: Context) {
        HeatLevel.CUSTOM.apply {
            targetHeadroom = get(c, Custom.STRESS) / 100f
            targetC = get(c, Custom.BATTERY_C).toFloat()
            riseC = get(c, Custom.RISE_C).toFloat()
            maxDuty = get(c, Custom.POWER) / 100f
            coreFraction = get(c, Custom.CORES) / 100f
        }
    }
}