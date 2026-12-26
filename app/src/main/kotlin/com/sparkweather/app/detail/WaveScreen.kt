package com.sparkweather.app.detail

import android.icu.number.NumberFormatter
import android.icu.number.NumberRangeFormatter
import android.icu.number.Precision
import android.icu.util.MeasureUnit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sparkweather.app.R
import com.sparkweather.core.model.DetailDay
import com.sparkweather.core.model.HourPoint
import com.sparkweather.core.model.WaveForecast
import com.sparkweather.core.model.WeatherDetailData
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** Group UTC samples by the coast's date, not the device's. Keep gaps and repeated DST hours. */
internal fun WaveForecast.detailDays(id: String, zone: ZoneId, today: LocalDate): WeatherDetailData {
    val days = (0..4).mapNotNull { offset ->
        val date = today.plusDays(offset.toLong())
        val start = date.atStartOfDay(zone).toEpochSecond()
        val end = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        // A sample lasts an hour. In a fractional zone both days share the one spanning midnight.
        val hours = buildList {
            var at = start
            while (at < end) {
                add(HourPoint(at, waveHeightM = heightAt(at)))
                at += SECONDS_PER_HOUR - Math.floorMod(at - startEpochSec, SECONDS_PER_HOUR)
            }
        }
        if (hours.none { it.waveHeightM != null }) return@mapNotNull null
        DetailDay(date.toString(), offset, hours)
    }
    return WeatherDetailData(id, zone.id, checkedAtMs, days)
}

internal class WaveFormat(locale: Locale) {
    private val metres = NumberFormatter.with().unit(MeasureUnit.METER).precision(Precision.maxFraction(2))
    private val single = metres.locale(locale)
    private val range = NumberRangeFormatter.withLocale(locale).numberFormatterBoth(metres)
        .collapse(NumberRangeFormatter.RangeCollapse.UNIT)

    fun height(m: Float?): String = if (m == null) NO_VALUE else single.format(m.toDouble()).toString()
    fun span(low: Float, high: Float): String = if (low == high) height(low)
        else range.formatRange(low.toDouble(), high.toDouble()).toString()
}

/** Plot elapsed time, not sample index: a clipped first/last bar can be shorter than an hour. */
internal class WaveAxis(day: DetailDay, zone: ZoneId) {
    private val date = LocalDate.parse(day.date)
    private val start = date.atStartOfDay(zone).toEpochSecond()
    private val end = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
    private val count = day.hours.size
    private fun position(at: Long) = (at - start).toFloat() * count / (end - start)

    val bars = ChartBars(
        FloatArray(count) { day.hours[it].waveHeightM ?: Float.NaN },
        FloatArray(count + 1) { position(day.hours.getOrNull(it)?.epochSec ?: end) }
    ) { 0xFF5DCFFF.toInt() }

    fun now(at: Long): Float? = if (at in start until end) position(at) else null

    fun ticks(zone: ZoneId, label: (Int) -> String) = (0..18 step 6).map { hour ->
        val time = date.atTime(hour, 0).atZone(zone)
        ChartTick(position(time.toEpochSecond()), label(time.hour))
    }
}

internal fun SheetContext.wavePage(day: DetailDay): HourlyPage {
    val format = WaveFormat(strings.locale)
    val values = day.hours.mapNotNull { it.waveHeightM }
    val low = values.min()
    val high = values.max()
    val axis = niceAxis(0f, high.coerceAtLeast(0.2f), minStep = 0.1f)
    val title = strings.get(R.string.card_wave_height)
    val timeline = WaveAxis(day, zone)
    return HourlyPage(
        headline = Headline(format.span(low, high), title),
        scrubbed = { position ->
            val hour = day.hours[timeline.bars.indexAt(position)]
            Headline(format.height(hour.waveHeightM), title, time = summaries.time(hour.epochSec))
        },
        chart = ChartSpec(
            slots = day.hours.size,
            min = axis.min,
            max = axis.max,
            bars = timeline.bars,
            now = timeline.now(nowSec),
            xTicks = timeline.ticks(zone, ::hourTick),
            yTicks = axis.ticks { format.height(it) },
            axisWidth = 56.dp
        )
    )
}

internal data class WavePeriod(val startSec: Long, val endSec: Long, val low: Float?, val high: Float?)

/** Anchor periods to the local clock, not batches of four samples: DST changes the sample count. */
internal fun DetailDay.wavePeriods(zone: ZoneId): List<WavePeriod> {
    val midnight = LocalDate.parse(date).atStartOfDay()
    return List(6) { index ->
        val boundary = midnight.plusHours(index * 4L)
        val start = boundary.atZone(zone).toEpochSecond()
        val end = boundary.plusHours(4).atZone(zone).toEpochSecond()
        val heights = hours.mapIndexedNotNull { i, hour ->
            val until = hours.getOrNull(i + 1)?.epochSec ?: (hour.epochSec + SECONDS_PER_HOUR)
            if (hour.epochSec < end && until > start) hour.waveHeightM else null
        }
        WavePeriod(start, end, heights.minOrNull(), heights.maxOrNull())
    }
}

@Composable
internal fun WavePeriods(ctx: SheetContext, day: DetailDay) {
    val rows = remember(day, ctx.zone, ctx.strings, ctx.is24Hour) {
        val format = WaveFormat(ctx.strings.locale)
        day.wavePeriods(ctx.zone).map { period ->
            val label = ctx.strings.get(
                R.string.visibility_range_value,
                ctx.summaries.hourName(period.startSec), ctx.summaries.hourName(period.endSec)
            )
            val value = if (period.low == null || period.high == null) NO_VALUE else format.span(period.low, period.high)
            label to value
        }
    }
    SectionTitle(stringResource(R.string.detail_section_forecast))
    DetailCard {
        rows.forEachIndexed { index, (time, height) ->
            if (index > 0) PixelDivider()
            ValueRow(time, height)
        }
    }
}
