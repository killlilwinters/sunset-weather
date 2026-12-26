package com.sparkweather.app.detail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sparkweather.app.AppStrings
import com.sparkweather.app.R
import com.sparkweather.app.choiceRes
import com.sparkweather.app.labelRes
import com.sparkweather.core.data.PreferencesRepository
import com.sparkweather.core.data.systemUsesFahrenheit
import com.sparkweather.core.model.CurrentWeatherMetrics
import com.sparkweather.core.model.DetailDay
import com.sparkweather.core.model.DistanceUnit
import com.sparkweather.core.model.HourPoint
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.PrecipUnit
import com.sparkweather.core.model.PressureUnit
import com.sparkweather.core.model.WeatherDetailData
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.model.WindUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Everything a screen needs to describe the loaded forecast. */
@Stable
internal class SheetContext(
    val data: WeatherDetailData,
    val snapshot: WeatherSnapshot,
    val units: UnitFormat,
    val zone: ZoneId,
    val is24Hour: Boolean,
    val nowSec: Long,
    val pickers: UnitPickers,
    val menus: MenuHost
) {
    val strings: AppStrings get() = units.strings
    val summaries = DetailSummaries(units, zone, is24Hour, units.strings)

    /**
     * Lowest and highest temperature, actual or felt, over every loaded day, in the chosen unit. The
     * temperature charts share it, so a flat day looks flat beside a changeable one.
     */
    val temperatureRange: Pair<Float, Float>? by lazy {
        val hours = data.allHours()
        fun values(select: (HourPoint) -> Float?) =
            FloatArray(hours.size) { i -> select(hours[i])?.let(units::tempValue) ?: Float.NaN }
        finiteRange(values { it.tempC }, values { it.feelsLikeC })
    }

    /** The hour in progress with the live readings in it, so a sheet says the same as its card. */
    fun current(day: DetailDay): HourPoint? {
        if (day.dayOffset != 0) return null
        val hour = data.hourAt(nowSec) ?: return null
        val age = nowSec - snapshot.fetchedAtEpochMs / 1000
        return if (age in 0..SECONDS_PER_HOUR) hour.withLive(snapshot.current) else hour
    }

    val yesterday: DetailDay? get() = data.day(-1)

    /** The time [position] hours into a day, to the minute. */
    fun timeAt(day: DetailDay, position: Float): String {
        val hour = day.hours.getOrNull(position.toInt()) ?: return ""
        return summaries.time(hour.epochSec + ((position - position.toInt()) * SECONDS_PER_HOUR).toLong())
    }

    /** Lowest and highest of a figure over every loaded day, so all of them share one scale. */
    fun rangeOverDays(select: (HourPoint) -> Float?): Pair<Float, Float>? {
        val span = data.allHours().span(select) ?: return null
        return span.min.value to span.max.value
    }

    /** Values at each hour boundary, closing the day with the next day's first hour. */
    fun series(day: DetailDay, select: (HourPoint) -> Float?): FloatArray {
        val next = data.day(day.dayOffset + 1)?.hours?.firstOrNull()
        return FloatArray(day.hours.size + 1) { i ->
            val hour = if (i < day.hours.size) day.hours[i] else next
            hour?.let(select) ?: Float.NaN
        }
    }

    fun hourTick(hour: Int): String = if (is24Hour) {
        String.format(Locale.US, "%02d", hour)
    } else {
        DetailSummaries.twelveHour(hour).replace(" ", "")
    }

    fun xTicks(day: DetailDay): List<ChartTick> = buildList {
        var previous = -1
        day.hours.forEachIndexed { index, hour ->
            val local = hour.localHour(zone)
            if (local % 6 == 0 && local != previous) {
                add(ChartTick(index.toFloat(), hourTick(local)))
            }
            previous = local
        }
    }

    fun clock(epochSec: Long): String =
        Instant.ofEpochSecond(epochSec).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
}

internal class Headline(
    val value: String,
    val caption: String,
    /** Shown beside the value: dimmed, or if it names a level, white and smaller. */
    val secondary: String? = null,
    val icon: HourlyIconKind? = null,
    val secondaryIsLevel: Boolean = false,
    /** While a finger is on the chart: the time under it, above the figure. */
    val time: String? = null
)

/** One day of one metric: the figure at the top and the chart under it. */
internal class HourlyPage(
    val headline: Headline,
    /** What is under the finger, at a position counted in hours from the start of the day. */
    val scrubbed: (Float) -> Headline,
    val chart: ChartSpec,
    val emptyMessage: String? = null
)

internal class Axis(val min: Float, val max: Float, val step: Float) {
    fun ticks(label: (Float) -> String): List<ChartTick> {
        val count = floor((max - min) / step + 0.5f).toInt()
        return (0..count).map { min + it * step }.map { ChartTick(it, label(it)) }
    }
}

/** Round limits around [low]..[high] with about [count] intervals no finer than [minStep]. */
internal fun niceAxis(low: Float, high: Float, count: Int = 5, minStep: Float = 1f, quarters: Boolean = false): Axis {
    var lo = low
    var hi = high
    if (hi - lo < minStep * 2) {
        lo -= minStep
        hi += minStep
    }
    val raw = ((hi - lo) / count).coerceAtLeast(minStep)
    val magnitude = 10f.pow(floor(log10(raw)))
    val step = magnitude * when {
        raw / magnitude <= 1f -> 1f
        !quarters && raw / magnitude <= 2f -> 2f
        quarters && raw / magnitude <= 2.5f -> 2.5f
        raw / magnitude <= 5f -> 5f
        else -> 10f
    }
    return Axis(floor(lo / step) * step, ceil(hi / step) * step, step)
}

/**
 * The axis of a temperature chart around [low]..[high], both in the chosen unit. Steps of 3° (5° in
 * Fahrenheit), with a little room below, more above for the marker's letter, and at least seven
 * intervals so a few degrees of change never fill the chart. A wider range takes a coarser step.
 */
internal fun temperatureAxis(low: Float, high: Float, fahrenheit: Boolean): Axis {
    val steps = if (fahrenheit) floatArrayOf(5f, 10f, 20f, 50f) else floatArrayOf(3f, 5f, 10f, 20f)
    val below = if (fahrenheit) 2f else 1f
    val above = if (fahrenheit) 5f else 3f
    var min = 0f
    var max = 0f
    var step = steps.first()
    for (candidate in steps) {
        step = candidate
        min = floor((low - below) / step) * step
        max = ceil((high + above) / step) * step
        if ((max - min) / step <= MAX_TEMPERATURE_INTERVALS) break
    }
    var upward = true
    while ((max - min) / step < MIN_TEMPERATURE_INTERVALS - 0.5f) {
        if (upward) max += step else min -= step
        upward = !upward
    }
    return Axis(min, max, step)
}

private const val MIN_TEMPERATURE_INTERVALS = 7
private const val MAX_TEMPERATURE_INTERVALS = 9

/** Lowest and highest finite value across several series, or null if there is none. */
internal fun finiteRange(vararg series: FloatArray): Pair<Float, Float>? {
    var low = Float.MAX_VALUE
    var high = -Float.MAX_VALUE
    for (values in series) {
        for (value in values) {
            if (value.isNaN()) continue
            low = minOf(low, value)
            high = maxOf(high, value)
        }
    }
    return if (high >= low) low to high else null
}

internal fun indexOfMin(values: FloatArray, count: Int): Int? =
    (0 until minOf(count, values.size)).filter { !values[it].isNaN() }.minByOrNull { values[it] }

internal fun indexOfMax(values: FloatArray, count: Int): Int? =
    (0 until minOf(count, values.size)).filter { !values[it].isNaN() }.maxByOrNull { values[it] }

private fun HourPoint.withLive(now: CurrentWeatherMetrics): HourPoint = copy(
    tempC = now.tempC?.toFloat() ?: tempC,
    feelsLikeC = now.feelsLikeC?.toFloat() ?: feelsLikeC,
    windMs = now.windSpeedMs ?: windMs,
    gustMs = now.windGustMs ?: gustMs,
    windDirDeg = now.windDirDeg ?: windDirDeg,
    uvIndex = now.uvIndex ?: uvIndex,
    humidityPct = now.humidityPct ?: humidityPct,
    dewPointC = now.dewPointC?.toFloat() ?: dewPointC,
    visibilityKm = now.visibilityKm ?: visibilityKm,
    pressureHpa = now.pressureHpa?.toFloat() ?: pressureHpa
)

/** A setting shown in a screen's Options card. */
internal class UnitOption(
    val label: String,
    val choices: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit
)

/** The unit settings, each written straight back to preferences. */
internal class UnitPickers(
    private val units: UnitFormat,
    private val usesSystemTemperature: Boolean,
    private val repository: PreferencesRepository,
    private val scope: CoroutineScope
) {
    private val strings: AppStrings get() = units.strings

    fun temperature() = UnitOption(
        label = strings.get(R.string.units_temperature),
        choices = listOf(
            strings.get(R.string.unit_celsius_full),
            strings.get(R.string.unit_fahrenheit_full),
            strings.get(R.string.unit_system_setting, if (systemUsesFahrenheit()) "°F" else "°C")
        ),
        selected = if (usesSystemTemperature) 2 else if (units.useFahrenheit) 1 else 0
    ) {
        scope.launch { if (it == 2) repository.useSystemTemperature() else repository.setUseFahrenheit(it == 1) }
    }

    fun wind() = UnitOption(
        strings.get(R.string.units_wind),
        WindUnit.entries.map { strings.get(it.labelRes()) },
        units.wind.ordinal
    ) {
        scope.launch { repository.setWindUnit(WindUnit.entries[it]) }
    }

    fun precipitation() = UnitOption(
        strings.get(R.string.units_precipitation),
        PrecipUnit.entries.map { strings.get(it.choiceRes()) },
        units.precip.ordinal
    ) {
        scope.launch { repository.setPrecipUnit(PrecipUnit.entries[it]) }
    }

    fun pressure() = UnitOption(
        strings.get(R.string.units_pressure),
        PressureUnit.entries.map { strings.get(it.labelRes()) },
        units.pressure.ordinal
    ) {
        scope.launch { repository.setPressureUnit(PressureUnit.entries[it]) }
    }

    fun distance() = UnitOption(
        strings.get(R.string.units_distance),
        DistanceUnit.entries.map { strings.get(it.labelRes()) },
        units.distance.ordinal
    ) {
        scope.launch { repository.setDistanceUnit(DistanceUnit.entries[it]) }
    }
}

@Composable
internal fun OptionsSection(
    menus: MenuHost,
    vararg options: UnitOption,
    title: String? = stringResource(R.string.units_options_title),
    margin: Dp = SheetMargin
) {
    if (title != null) SectionTitle(title)
    val singleLabel = stringResource(R.string.units_single_label)
    DetailCard(padding = 0.dp, margin = margin) {
        options.forEachIndexed { index, option ->
            if (index > 0) RowRule()
            // The only choice on a sheet needs no name of its own
            OptionRow(menus, if (options.size == 1) singleLabel else option.label, option.choices[option.selected]) {
                MenuSpec(option.choices.map { MenuItem(it) }, option.selected, option.onSelect)
            }
        }
    }
}
