package com.hamad.tvhome.ambient

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The ten screen-saver widgets. [span] is how many of the four grid columns the card takes. */
enum class AmbientWidget(val id: String, val title: String, val span: Int, val blurb: String) {
    Weather("weather", "Weather", 2, "Temperature, conditions, high and low"),
    Time("time", "Time", 2, "A large clock with a greeting"),
    Date("date", "Date", 1, "Day, month and weekday"),
    Prayer("prayer", "Prayer Times", 1, "Next prayer and countdown (Baghdad, Jafari)"),
    Hourly("hourly", "Hourly Forecast", 2, "The next six hours"),
    Week("week", "5-Day Forecast", 2, "Highs and lows for the week"),
    Wind("wind", "Wind", 1, "Speed and direction"),
    Air("air", "Conditions", 1, "Humidity, pressure, visibility and UV"),
    Sun("sun", "Sun", 1, "Sunrise, sunset and the sun's path"),
    Moon("moon", "Moon", 1, "Tonight's phase");

    companion object {
        fun byId(id: String): AmbientWidget? = entries.firstOrNull { it.id == id }
    }
}

/** Where one widget sits, in dp, before its slow drift is added. */
data class Slot(val widget: AmbientWidget, val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * Pure layout for the screen saver: widgets are packed into a four-column grid, each row is centred,
 * and the block is centred vertically. Keeping it free of Compose lets it unit-test.
 */
object AmbientLayout {
    const val COLS = 4
    const val GUTTER = 24f
    const val MAX_ROW_H = 150f

    /** Fills each row in order, pulling a later narrower widget forward when the next one doesn't fit. */
    fun pack(items: List<AmbientWidget>): List<List<AmbientWidget>> {
        val left = items.toMutableList()
        val rows = mutableListOf<List<AmbientWidget>>()
        while (left.isNotEmpty()) {
            val row = mutableListOf<AmbientWidget>()
            var free = COLS
            var i = 0
            while (i < left.size && free > 0) {
                if (left[i].span <= free) {
                    free -= left[i].span
                    row += left.removeAt(i)
                } else {
                    i++
                }
            }
            rows += row
        }
        return rows
    }

    fun place(rows: List<List<AmbientWidget>>, areaW: Float, areaH: Float): List<Slot> {
        if (rows.isEmpty()) return emptyList()
        val cellW = areaW / COLS
        val rowH = minOf(MAX_ROW_H, areaH / rows.size)
        val top = (areaH - rowH * rows.size) / 2f
        val out = ArrayList<Slot>()
        rows.forEachIndexed { r, row ->
            val used = row.sumOf { it.span }
            var cursor = (COLS - used) * cellW / 2f
            for (widget in row) {
                out += Slot(
                    widget = widget,
                    x = cursor + GUTTER / 2f,
                    y = top + r * rowH + GUTTER / 2f,
                    w = widget.span * cellW - GUTTER,
                    h = rowH - GUTTER,
                )
                cursor += widget.span * cellW
            }
        }
        return out
    }
}

/**
 * The slow float of each card: a pair of sines with different periods per widget, so neighbours
 * never move in step. Amplitudes stay below half the gutter, so cards never touch; the motion also
 * keeps any pixel from sitting lit in one place for hours.
 */
object Drift {
    const val AMP_X = 10f
    const val AMP_Y = 9f

    fun periodX(index: Int) = 61.0 + (index * 7) % 23
    fun periodY(index: Int) = 73.0 + (index * 11) % 19

    fun x(index: Int, seconds: Double): Float =
        (AMP_X * sin(2.0 * PI * seconds / periodX(index) + index * 1.3)).toFloat()

    fun y(index: Int, seconds: Double): Float =
        (AMP_Y * sin(2.0 * PI * seconds / periodY(index) + index * 2.2)).toFloat()
}

/**
 * The whole block of cards also travels round a slow ellipse at a steady speed, so it never stops
 * or turns back: every card is always moving, and no pixel stays lit in one place long enough to
 * burn in. A card's own drift is slower than this (see [Drift]), so it can never cancel the
 * travel out. The path stays inside the safe margins (40 dp at the sides, 30 dp top and bottom,
 * plus half the gutter the cards already leave).
 */
object Wander {
    const val AMP_X = 36f
    const val AMP_Y = 26f
    const val PERIOD = 97.0

    fun x(seconds: Double): Float = (AMP_X * cos(2.0 * PI * seconds / PERIOD)).toFloat()
    fun y(seconds: Double): Float = (AMP_Y * sin(2.0 * PI * seconds / PERIOD)).toFloat()
}

/** The moon's phase from the date alone (mean synodic month), so it works with no network. */
object MoonPhase {
    private const val SYNODIC_DAYS = 29.530588853
    /** A known new moon: 2000-01-06 18:14 UTC. */
    private const val NEW_MOON_MS = 947182440000L

    /** 0 = new, 0.25 = first quarter, 0.5 = full, 0.75 = last quarter. */
    fun fraction(epochMs: Long): Double {
        val days = (epochMs - NEW_MOON_MS) / 86_400_000.0
        return ((days % SYNODIC_DAYS) + SYNODIC_DAYS) % SYNODIC_DAYS / SYNODIC_DAYS
    }

    fun illumination(fraction: Double): Int = Math.round((1.0 - Math.cos(2.0 * PI * fraction)) / 2.0 * 100.0).toInt()

    fun name(fraction: Double): String = when {
        fraction < 0.03 || fraction >= 0.97 -> "New moon"
        fraction < 0.22 -> "Waxing crescent"
        fraction < 0.28 -> "First quarter"
        fraction < 0.47 -> "Waxing gibbous"
        fraction < 0.53 -> "Full moon"
        fraction < 0.72 -> "Waning gibbous"
        fraction < 0.78 -> "Last quarter"
        else -> "Waning crescent"
    }
}
