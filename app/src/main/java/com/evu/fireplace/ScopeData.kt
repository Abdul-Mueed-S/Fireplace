package com.evu.fireplace

import java.io.File
import kotlin.math.max

/** The signals the scope can show. [minPerDiv] is the most sensitive vertical scale that makes sense. */
enum class Ch(
    val label: String,
    val unit: String,
    val color: Int,
    val minPerDiv: Float,
    val decimals: Int,
) {
    POWER("Power", "%", 0xFFFF7A1A.toInt(), 5f, 0),
    STRESS("Chip stress", "%", 0xFFFFE066.toInt(), 1f, 0),
    BATTERY("Battery temperature", "°C", 0xFFFF6B6B.toInt(), 0.5f, 1),
    CPU("Processor temperature", "°C", 0xFF4FC3F7.toInt(), 1f, 1),
    GPU("Graphics temperature", "°C", 0xFFCE93D8.toInt(), 1f, 1),
    SKIN("Skin temperature", "°C", 0xFF81C784.toInt(), 0.5f, 1),
    BATPCT("Battery level", "%", 0xFFFFFFFF.toInt(), 0.5f, 0),
    THERMAL("Throttle level (0-6)", "", 0xFFF48FB1.toInt(), 0.5f, 0),
    BAT_RATE("Battery heating rate", "°C/min", 0xFFFFAB91.toInt(), 0.1f, 2),
    CPU_RATE("Processor heating rate", "°C/min", 0xFF80DEEA.toInt(), 1f, 1),
    STRESS_RATE("Chip stress rate", "%/min", 0xFFFFF59D.toInt(), 1f, 1),
}

fun fmtValue(ch: Ch, v: Float): String = "%.${ch.decimals}f".format(v)

/** One recorded run: sample times in seconds and one array of values per channel (NaN = no reading). */
class ScopeData(val t: FloatArray, val values: Map<Ch, FloatArray>) {

    class Stats(val min: Float, val max: Float, val avg: Float, val last: Float)

    val duration: Float get() = if (t.isEmpty()) 0f else t[t.size - 1]

    /** Index of the sample nearest to [time]. */
    fun indexAt(time: Float): Int {
        if (t.isEmpty()) return 0
        val i = java.util.Arrays.binarySearch(t, time)
        if (i >= 0) return i
        val ins = -i - 1
        if (ins <= 0) return 0
        if (ins >= t.size) return t.size - 1
        return if (time - t[ins - 1] <= t[ins] - time) ins - 1 else ins
    }

    fun valueAt(ch: Ch, time: Float): Float? {
        val a = values[ch] ?: return null
        if (a.isEmpty()) return null
        return a[indexAt(time)].takeIf { !it.isNaN() }
    }

    fun stats(ch: Ch, from: Float, to: Float): Stats? {
        val a = values[ch] ?: return null
        if (a.isEmpty()) return null
        val i0 = indexAt(from)
        val i1 = max(i0, indexAt(to))
        var mn = Float.MAX_VALUE
        var mx = -Float.MAX_VALUE
        var sum = 0.0
        var n = 0
        for (i in i0..i1) {
            val v = a[i]
            if (v.isNaN()) continue
            if (v < mn) mn = v
            if (v > mx) mx = v
            sum += v
            n++
        }
        if (n == 0) return null
        val last = a[i1].takeIf { !it.isNaN() } ?: (sum / n).toFloat()
        return Stats(mn, mx, (sum / n).toFloat(), last)
    }
}

/** Reads one of the app's CSV logs (the file the fire writes every second). */
object ScopeLoader {

    fun load(file: File): ScopeData? {
        val lines = try {
            file.readLines()
        } catch (e: Exception) {
            return null
        }
        if (lines.size < 2) return null
        val head = lines[0].split(",")
        fun col(name: String) = head.indexOf(name)
        val cT = col("elapsed_s")
        val cB = col("battery_c")
        val cC = col("cpu_c")
        val cG = col("gpu_c")
        val cS = col("skin_c")
        val cH = col("headroom")
        val cTh = col("thermal")
        val cD = col("duty_pct")
        val cP = col("battery_pct")
        if (cT < 0) return null

        val t = ArrayList<Float>()
        val bat = ArrayList<Float>()
        val cpu = ArrayList<Float>()
        val gpu = ArrayList<Float>()
        val skin = ArrayList<Float>()
        val stress = ArrayList<Float>()
        val thermal = ArrayList<Float>()
        val power = ArrayList<Float>()
        val pct = ArrayList<Float>()

        for (i in 1 until lines.size) {
            val f = lines[i].split(",")
            fun num(c: Int): Float = if (c < 0 || c >= f.size) Float.NaN else f[c].toFloatOrNull() ?: Float.NaN
            val time = num(cT)
            if (time.isNaN()) continue
            val b = num(cB)
            val h = num(cH)
            val c = num(cC)
            if (b.isNaN() && h.isNaN() && c.isNaN()) continue // the "start" row has no readings
            t.add(time)
            bat.add(b)
            cpu.add(c)
            gpu.add(num(cG))
            skin.add(num(cS))
            stress.add(if (h.isNaN()) Float.NaN else h * 100f)
            thermal.add(num(cTh))
            power.add(num(cD))
            pct.add(num(cP))
        }
        if (t.size < 2) return null

        val tt = t.toFloatArray()
        val stressA = stress.toFloatArray()
        val batA = bat.toFloatArray()
        val cpuA = cpu.toFloatArray()
        val map = LinkedHashMap<Ch, FloatArray>()
        map[Ch.POWER] = power.toFloatArray()
        map[Ch.STRESS] = stressA
        map[Ch.BATTERY] = batA
        map[Ch.CPU] = cpuA
        map[Ch.GPU] = gpu.toFloatArray()
        map[Ch.SKIN] = skin.toFloatArray()
        map[Ch.BATPCT] = pct.toFloatArray()
        map[Ch.THERMAL] = thermal.toFloatArray()
        map[Ch.BAT_RATE] = rate(tt, batA, 60f)
        map[Ch.CPU_RATE] = rate(tt, cpuA, 20f)
        map[Ch.STRESS_RATE] = rate(tt, stressA, 30f)
        return ScopeData(tt, map)
    }

    /** Change per minute over the previous [windowSec] seconds. */
    private fun rate(t: FloatArray, v: FloatArray, windowSec: Float): FloatArray {
        val out = FloatArray(t.size) { Float.NaN }
        var j = 0
        for (i in t.indices) {
            while (j < i && t[i] - t[j + 1] >= windowSec) j++
            if (t[i] - t[j] < windowSec * 0.8f) continue
            val a = v[i]
            val b = v[j]
            if (a.isNaN() || b.isNaN()) continue
            out[i] = (a - b) / (t[i] - t[j]) * 60f
        }
        return out
    }
}