package com.sparkweather.core.data

import com.sparkweather.core.model.AstronomyInfo
import com.sparkweather.core.model.CurrentWeatherMetrics
import com.sparkweather.core.model.HourlyForecastItem
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.SunEvent
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/*
 * A stored forecast is read for the moment it is shown, by the app and by the widgets alike: what is
 * over drops out, and current conditions older than [CURRENT_VALID_MS] give way to the forecast for
 * the present hour. Nothing here asks the network.
 */

/** How many hours from the present a reading hands on, out of the days of them that are stored. */
const val SHOWN_HOURS = 24

/** How long the fetched "current" values are preferred over the forecast for the present hour. */
const val CURRENT_VALID_MS = 60 * 60_000L

/** The sun's upper edge touches the horizon, with the air's refraction. */
const val SUNRISE_ELEVATION_DEG = -0.833f

/** In place of a condition when the stored hours are all over. */
const val OUT_OF_DATE = "Out of date"

private const val HOUR_SEC = 3600L

/** Where a moment falls in a stored forecast. */
private class Moment(
    /** Into the stored hours, and their number once all of them are over. */
    val hour: Int,
    /** Into the stored days, likewise. */
    val day: Int,
    /** Start of the first stored hour, in the city's zone. */
    val firstHour: ZonedDateTime,
    val isCurrentFresh: Boolean
) {
    val firstDate: LocalDate get() = firstHour.toLocalDate()

    fun hourStartSec(item: HourlyForecastItem, index: Int): Long =
        item.epochSec.takeIf { it > 0L } ?: firstHour.plusHours(index.toLong()).toEpochSecond()
}

private fun WeatherSnapshot.momentAt(nowMs: Long): Moment {
    val zone = zoneOrUtc(location.timezoneId)
    // Forecasts stored by older versions carry no times: their first hour is that of the fetch
    val firstHour = hourly.firstOrNull()?.epochSec?.takeIf { it > 0L }
        ?.let { Instant.ofEpochSecond(it).atZone(zone) }
        ?: Instant.ofEpochMilli(fetchedAtEpochMs).atZone(zone).truncatedTo(ChronoUnit.HOURS)
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val day = ChronoUnit.DAYS.between(firstHour.toLocalDate(), now.toLocalDate()).coerceAtLeast(0).toInt()
    val bare = Moment(0, day, firstHour, false)
    val running = hourly.indices.firstOrNull { bare.hourStartSec(hourly[it], it) + HOUR_SEC > now.toEpochSecond() }
    return Moment(
        hour = running ?: hourly.size,
        day = day,
        firstHour = firstHour,
        isCurrentFresh = nowMs - fetchedAtEpochMs < CURRENT_VALID_MS && day < daily.size
    )
}

/**
 * This snapshot as it reads at [nowMs], with the sun and moon of [astronomy]. Always call it on the
 * snapshot as fetched, not on an earlier reading of it.
 *
 * Hours and days that are over are gone, and the first of each is "Now" and "Today" in the city's
 * zone; of the hours, [SHOWN_HOURS] are left. Once the days have run out too the result is not live:
 * an empty sky without any figure.
 */
fun WeatherSnapshot.readAt(
    nowMs: Long,
    astronomy: AstronomyInfo = this.astronomy,
    sunEvents: List<SunEvent> = this.sunEvents
): WeatherSnapshot {
    // A stand-in for a city without any forecast has nothing to move on
    if (fetchedAtEpochMs <= 0L) return copy(astronomy = astronomy, sunEvents = sunEvents)
    val moment = momentAt(nowMs)
    val today = daily.getOrNull(moment.day)
        ?: return copy(
            isLive = false,
            isOutdated = true,
            waves = null,
            current = unknownCurrent(astronomy),
            astronomy = astronomy,
            sunEvents = sunEvents,
            airQuality = null,
            hourly = emptyList(),
            daily = emptyList()
        )

    val hour = hourly.getOrNull(moment.hour)
    val shown = when {
        !moment.isCurrentFresh -> (hour?.let { forecastCurrent(moment.hour, astronomy) } ?: unknownCurrent(astronomy))
            .copy(
                highC = today.highC,
                lowC = today.lowC,
                uvMaxToday = if (moment.day == 0) current.uvMaxToday else today.uvMax
            )
        // Past midnight the fetched range and peak are yesterday's
        moment.day > 0 -> current.copy(highC = today.highC, lowC = today.lowC, uvMaxToday = today.uvMax)
        else -> current
    }

    val zone = moment.firstHour.zone
    val hours = hourly.drop(moment.hour).take(SHOWN_HOURS).mapIndexed { offset, item ->
        val start = moment.hourStartSec(item, moment.hour + offset)
        val timed = item.copy(
            time = if (offset == 0) "Now" else hourLabel(Instant.ofEpochSecond(start).atZone(zone)),
            epochSec = start
        )
        if (offset == 0 && moment.isCurrentFresh) {
            // "Now" shows what the header shows, whose icon is the one stored with the fetch's hour
            timed.copy(tempC = current.tempC ?: item.tempC, icon = hourly.first().icon)
        } else {
            timed
        }
    }
    val days = daily.drop(moment.day).mapIndexed { offset, item ->
        val date = moment.firstDate.plusDays((moment.day + offset).toLong())
        item.copy(day = if (offset == 0) "Today" else date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
    }

    return copy(
        isOutdated = !moment.isCurrentFresh,
        waves = waves?.takeIf { it.isFreshAt(nowMs) },
        current = shown,
        astronomy = astronomy,
        sunEvents = sunEvents,
        // Measured once, with the current conditions, and not forecast
        airQuality = airQuality.takeIf { moment.isCurrentFresh },
        hourly = hours,
        daily = days
    )
}

/** How long until [readAt] can answer differently: the city's next full hour, or the fetch going stale. */
fun WeatherSnapshot.millisUntilReadingChanges(nowMs: Long): Long {
    val now = Instant.ofEpochMilli(nowMs).atZone(zoneOrUtc(location.timezoneId))
    val nextHour = now.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli() - nowMs
    val untilStale = fetchedAtEpochMs + CURRENT_VALID_MS - nowMs
    val untilMarineExpiry = waves?.let { it.expiresAtMs - nowMs } ?: nextHour
    return minOf(nextHour, if (untilStale > 0) untilStale else nextHour, if (untilMarineExpiry > 0) untilMarineExpiry else nextHour)
}

/** The stored forecast for the hour [index], as the current conditions. What it lacks stays null. */
private fun WeatherSnapshot.forecastCurrent(index: Int, astronomy: AstronomyInfo): CurrentWeatherMetrics {
    val hour = hourly[index]
    val isDay = astronomy.solarElevationDeg > SUNRISE_ELEVATION_DEG
    val mapped = WmoCodeMapper.map(
        wmoCode = hour.wmoCode ?: hour.icon.typicalCode,
        isDay = isDay,
        solarElevationDeg = astronomy.solarElevationDeg,
        precipMmHr = hour.precipMm,
        sunIsRising = astronomy.solarAzimuthDeg < 180f
    )
    val before = hourly.getOrNull(index - 3)?.pressureHpa
    val trend = hour.pressureHpa?.let { now ->
        before?.let {
            when {
                now - it >= 1f -> "Rising"
                now - it <= -1f -> "Falling"
                else -> "Steady"
            }
        }
    }
    return unknownCurrent(astronomy).copy(
        tempC = hour.tempC,
        tempExactC = hour.tempExactC,
        wmoCode = hour.wmoCode,
        // Without a code only the icon is known, so it names the weather
        conditionLabel = if (hour.wmoCode != null) mapped.label else hour.icon.forDaylight(isDay).label,
        condition = mapped.condition,
        cloudCoverFraction = cloudCover(hour.wmoCode ?: hour.icon.typicalCode, mapped.condition),
        precipMmHr = hour.precipMm,
        precipIntensityNorm = WmoCodeMapper.precipIntensityNorm(hour.precipMm, mapped.condition.isSnow),
        windSpeedMs = hour.windExactMs ?: hour.windMs.toFloat(),
        windGustMs = hour.gustExactMs ?: hour.gustMs.toFloat(),
        windDirDeg = hour.windDirDeg,
        windCardinal = WmoCodeMapper.windCardinal(hour.windDirDeg),
        uvIndex = hour.uvIndex,
        uvCategory = hour.uvIndex?.let(WmoCodeMapper::uvCategory),
        humidityPct = hour.humidityPct,
        pressureHpa = hour.pressureHpa?.roundToInt(),
        pressureTrend = trend
    )
}

/** No figure at all, under a clear sky with the sun or moon where they are. */
private fun unknownCurrent(astronomy: AstronomyInfo): CurrentWeatherMetrics {
    val isDay = astronomy.solarElevationDeg > SUNRISE_ELEVATION_DEG
    val condition = if (isDay) WeatherCondition.CLEAR_DAY else WeatherCondition.CLEAR_NIGHT
    return CurrentWeatherMetrics(
        tempC = null,
        feelsLikeC = null,
        highC = null,
        lowC = null,
        wmoCode = null,
        isDay = isDay,
        conditionLabel = OUT_OF_DATE,
        condition = condition,
        cloudCoverFraction = condition.defaultCloudCover,
        precipMmHr = 0f,
        precipIntensityNorm = 0f,
        precip24hMm = null,
        windSpeedMs = null,
        windGustMs = null,
        windDirDeg = null,
        windCardinal = null,
        uvIndex = null,
        uvMaxToday = null,
        uvCategory = null,
        humidityPct = null,
        dewPointC = null,
        visibilityKm = null,
        pressureHpa = null,
        pressureTrend = null
    )
}

/** The hourly forecast has no cloud cover; the sky takes what the code says. */
private fun cloudCover(wmoCode: Int, condition: WeatherCondition): Float = when (wmoCode) {
    0 -> 0.08f
    1 -> 0.24f
    2 -> 0.55f
    3 -> 0.92f
    else -> condition.defaultCloudCover
}

private fun hourLabel(time: ZonedDateTime): String {
    val hour = time.hour
    return "${(hour + 11) % 12 + 1}${if (hour < 12) "AM" else "PM"}"
}

private val HourlyIconKind.typicalCode: Int
    get() = when (this) {
        HourlyIconKind.SUN, HourlyIconKind.CLEAR_NIGHT -> 0
        HourlyIconKind.PARTLY_CLOUDY_NIGHT -> 2
        HourlyIconKind.CLOUDY -> 3
        HourlyIconKind.LIGHT_RAIN -> 61
        HourlyIconKind.MOD_RAIN -> 63
        HourlyIconKind.HEAVY_RAIN -> 65
        HourlyIconKind.THUNDERSTORM -> 95
        HourlyIconKind.SNOW -> 73
        HourlyIconKind.FOG -> 45
    }

/** Only clear skies have separate day and night art. */
fun HourlyIconKind.forDaylight(isDaylight: Boolean): HourlyIconKind = when {
    this == HourlyIconKind.SUN && !isDaylight -> HourlyIconKind.CLEAR_NIGHT
    this == HourlyIconKind.CLEAR_NIGHT && isDaylight -> HourlyIconKind.SUN
    this == HourlyIconKind.PARTLY_CLOUDY_NIGHT && isDaylight -> HourlyIconKind.CLOUDY
    else -> this
}

val HourlyIconKind.label: String
    get() = when (this) {
        HourlyIconKind.SUN -> "Sunny"
        HourlyIconKind.CLEAR_NIGHT -> "Clear"
        HourlyIconKind.PARTLY_CLOUDY_NIGHT -> "Partly Cloudy"
        HourlyIconKind.CLOUDY -> "Cloudy"
        HourlyIconKind.LIGHT_RAIN -> "Light Rain"
        HourlyIconKind.MOD_RAIN -> "Rain"
        HourlyIconKind.HEAVY_RAIN -> "Heavy Rain"
        HourlyIconKind.THUNDERSTORM -> "Thunderstorm"
        HourlyIconKind.SNOW -> "Snow"
        HourlyIconKind.FOG -> "Fog"
    }
