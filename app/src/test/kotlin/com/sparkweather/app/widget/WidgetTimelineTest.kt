package com.sparkweather.app.widget

import com.sparkweather.app.TestAppStrings
import com.sparkweather.core.model.DailyForecastItem
import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.HourlyForecastItem
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class WidgetTimelineTest {
    private val kyiv = ZoneId.of("Europe/Kyiv")
    private val utc = ZoneId.of("UTC")

    /** Friday 2026-12-25, 22:40 in Kyiv (UTC+2). */
    private val fetched = ZonedDateTime.of(2026, 12, 25, 22, 40, 0, 0, kyiv)

    private val snapshot: WeatherSnapshot = DefaultLocations
        .fallbackSnapshot(DefaultLocations.kyiv, WeatherCondition.CLEAR_DAY)
        .let { base ->
            base.copy(
                fetchedAtEpochMs = fetched.toInstant().toEpochMilli(),
                current = base.current.copy(tempC = 30, conditionLabel = "Fetched"),
                hourly = List(24) { HourlyForecastItem("x", it, 0, "None", 1, 1, 0f, HourlyIconKind.SUN) },
                daily = List(3) { DailyForecastItem("x", 0, 0, 0f, -it, 10 + it, 1, 1, HourlyIconKind.CLOUDY) }
            )
        }

    private val en = TestAppStrings.english()

    private fun at(minutesLater: Long, elevation: Float = -30f) = widgetForecast(
        snapshot,
        fetched.plusMinutes(minutesLater).toInstant().toEpochMilli(),
        elevation,
        utc,
        en
    )

    @Test
    fun waveBadgeTracksTheForecastHourAndDisappearsWhenUnavailable() {
        val first = fetched.withMinute(0).toEpochSecond()
        val waves = com.sparkweather.core.model.WaveForecast(first * 1000, first, listOf(0.8f, 0f, null))
        fun waveAt(minutes: Long) = widgetForecast(
            snapshot.copy(waves = waves), fetched.plusMinutes(minutes).toInstant().toEpochMilli(), 5f, utc, en
        ).waveHeightM
        assertNull(at(0).waveHeightM)
        assertEquals(0.8f, waveAt(19))
        assertEquals(0f, waveAt(20))
        assertNull(waveAt(80))
        assertNull(waveAt(140))
    }

    @Test
    fun waveBadgeYieldsToWarningsAndSavedTimesOnTightWidgets() {
        val row = (250 - 2 * 12) * 3 / 5
        // 16 px DotGothic: 104 px for the saved time, 96 for the location warning.
        assertEquals(0, waveBadgeSpace(68, row - 104))
        assertEquals(0, waveBadgeSpace(68, row - 96))
        assertEquals(0, waveBadgeSpace(68, 71))
        assertEquals(72, waveBadgeSpace(68, 72))
        assertEquals(72, waveBadgeSpace(68, row - 40))
    }

    @Test
    fun freshDataKeepsFetchedValuesAndShowsNoAge() {
        val forecast = at(10)
        assertEquals(30, forecast.tempC)
        assertEquals("Fetched", forecast.conditionLabel)
        assertEquals(listOf("Now", "11PM", "12AM"), forecast.hours.take(3).map { it.label })
        assertEquals("Today", forecast.days.first().label)
        assertNull(forecast.updatedLabel)
    }

    @Test
    fun hourBoundaryAdvancesTheStripBeforeTheFetchIsAnHourOld() {
        val forecast = at(30)
        assertEquals(listOf("Now", "12AM"), forecast.hours.take(2).map { it.label })
        assertEquals(30, forecast.hours.first().tempC)
    }

    @Test
    fun oldDataFallsBackToTheForecastForThisHour() {
        val forecast = at(3 * 60)
        assertEquals(3, forecast.tempC)
        assertEquals("Clear", forecast.conditionLabel)
        assertEquals(listOf("Now", "2AM"), forecast.hours.take(2).map { it.label })
        assertEquals("Updated 20:40", forecast.updatedLabel)
        assertEquals("Updated Fri 20:40", at(5 * 60).updatedLabel)
    }

    @Test
    fun midnightInTheCitysZoneMovesToTheNextDay() {
        val forecast = at(90)
        assertEquals(11, forecast.highC)
        assertEquals(-1, forecast.lowC)
        assertEquals(listOf("Today", "Sun"), forecast.days.map { it.label })
    }

    @Test
    fun dayAndNightFollowTheSunNotTheFetch() {
        assertEquals(HourlyIconKind.SUN, at(10, elevation = 20f).icon)
        assertEquals(WeatherCondition.CLEAR_DAY, at(10, elevation = 20f).sky)
        assertEquals(HourlyIconKind.CLEAR_NIGHT, at(10, elevation = -20f).icon)
        assertEquals(WeatherCondition.CLEAR_NIGHT, at(10, elevation = -20f).sky)
        assertEquals(WeatherCondition.SUNSET, at(10, elevation = 2f).sky)
    }

    @Test
    fun exhaustedHoursStillShowTheDay() {
        val forecast = at(25 * 60)
        assertNull(forecast.tempC)
        assertTrue(forecast.hours.isEmpty())
        assertEquals(11, forecast.highC)
    }

    @Test
    fun exhaustedForecastShowsNothingInvented() {
        val forecast = at(5 * 24 * 60)
        assertNull(forecast.tempC)
        assertNull(forecast.highC)
        assertNull(forecast.icon)
        assertTrue(forecast.hours.isEmpty())
        assertTrue(forecast.days.isEmpty())
        assertEquals("Out of date", forecast.conditionLabel)
    }

    @Test
    fun clockBehindTheFetchStaysOnTheFirstHour() {
        assertEquals(30, at(-120).tempC)
        assertEquals("Today", at(-24 * 60).days.first().label)
    }
}
