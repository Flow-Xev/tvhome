package com.hamad.tvhome.ambient

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The ten screen-saver widgets. [span] is how many of the four grid columns the card is given;
 * [prefW] is the widest the pill needs to be (dp), so a card with little in it is not stretched across its columns.
 */
enum class AmbientWidget(val id: String, val title: String, val span: Int, val blurb: String, val prefW: Float = Float.MAX_VALUE) {
    Weather("weather", "Weather", 2, "Temperature, conditions, high and low", 300.0f),
    Time("time", "Time", 2, "A large clock with a greeting", 230.0f),
    Date("date", "Date", 1, "Day, month and weekday", 150.0f),
    Prayer("prayer", "Prayer Times", 1, "Next prayer and countdown (Jafari, for your city)"),
    Hourly("hourly", "Hourly Forecast", 2, "The next six hours", 380.0f),
    Week("week", "5-Day Forecast", 2, "Highs and lows for the week", 360.0f),
    Wind("wind", "Wind", 1, "Speed and direction", 170.0f),
    Air("air", "Conditions", 1, "Humidity, pressure, visibility and UV"),
    Sun("sun", "Sun", 1, "Sunrise, sunset and the sun's path"),
    Moon("moon", "Moon", 1, "Current lunar phase", 170.0f);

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

    /** Keep-clear margins (dp). Wider than the HIG 40/30 so TVs that overscan do not crop the cards. */
    const val SAFE_X = 56f
    const val SAFE_Y = 44f
    const val MAX_ROW_H = 260f

    /** Packs consecutive widgets into the fewest rows, balancing leftover columns between rows. */
    fun pack(items: List<AmbientWidget>): List<List<AmbientWidget>> {
        if (items.isEmpty()) return emptyList()

        data class Packing(val rows: List<List<AmbientWidget>>, val wastedScore: Int)
        val memo = arrayOfNulls<Packing>(items.size + 1)
        memo[items.size] = Packing(emptyList(), 0)

        fun bestFrom(start: Int): Packing {
            memo[start]?.let { return it }
            var best: Packing? = null
            var used = 0
            for (end in start until items.size) {
                used += items[end].span
                if (used > COLS) break
                val tail = bestFrom(end + 1)
                val candidate = Packing(
                    rows = listOf(items.subList(start, end + 1)) + tail.rows,
                    wastedScore = (COLS - used) * (COLS - used) + tail.wastedScore,
                )
                val current = best
                if (current == null || candidate.rows.size < current.rows.size ||
                    (candidate.rows.size == current.rows.size && candidate.wastedScore < current.wastedScore)
                ) best = candidate
            }
            return requireNotNull(best).also { memo[start] = it }
        }

        return bestFrom(0).rows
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
                val allotted = widget.span * cellW - GUTTER
                val cardW = minOf(allotted, widget.prefW)
                out += Slot(
                    widget = widget,
                    // A pill narrower than its columns sits in the middle of them.
                    x = cursor + GUTTER / 2f + (allotted - cardW) / 2f,
                    y = top + r * rowH + GUTTER / 2f,
                    w = cardW,
                    h = rowH - GUTTER,
                )
                cursor += widget.span * cellW
            }
        }
        return out
    }
}

/** A weather answer is current only for its selected city and a bounded age; cached values expire. */
internal const val AMBIENT_WEATHER_MAX_AGE_MS = 90L * 60L * 1000L

internal fun weatherSnapshotUsable(
    snapshotCityId: String?,
    fetchedAtMs: Long?,
    selectedCityId: String,
    nowMs: Long,
): Boolean {
    if (snapshotCityId != selectedCityId || fetchedAtMs == null) return false
    val age = nowMs - fetchedAtMs
    return age in 0..AMBIENT_WEATHER_MAX_AGE_MS
}

/** First hourly point no more than half an hour behind the current instant; -1 means no useful data. */
internal fun hourlyStartIndex(epochMs: List<Long>, nowMs: Long): Int =
    epochMs.indexOfFirst { it >= nowMs - 30L * 60L * 1000L }

/** Hide optional forecast widgets when their source fields are absent rather than drawing empty cards. */
internal fun visibleWidgets(
    hiddenIds: Set<String>,
    weatherAvailable: Boolean,
    hourlyAvailable: Boolean,
    weekAvailable: Boolean,
    airAvailable: Boolean,
    sunAvailable: Boolean,
): List<AmbientWidget> = AmbientWidget.entries.filter { widget ->
    widget.id !in hiddenIds && when (widget) {
        AmbientWidget.Weather, AmbientWidget.Wind -> weatherAvailable
        AmbientWidget.Hourly -> weatherAvailable && hourlyAvailable
        AmbientWidget.Week -> weatherAvailable && weekAvailable
        AmbientWidget.Air -> weatherAvailable && airAvailable
        AmbientWidget.Sun -> weatherAvailable && sunAvailable
        AmbientWidget.Time, AmbientWidget.Date, AmbientWidget.Prayer, AmbientWidget.Moon -> true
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
 * travel out. The path stays inside the safe margins (SAFE_X and SAFE_Y,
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
