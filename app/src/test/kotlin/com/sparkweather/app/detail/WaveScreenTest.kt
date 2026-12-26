package com.sparkweather.app.detail

import com.sparkweather.core.model.WaveForecast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class WaveScreenTest {
    private fun forecast(date: LocalDate): WaveForecast {
        val first = date.minusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        return WaveForecast(0L, first, List(168) { it.toFloat() })
    }

    @Test fun fiveLocalDatesStartAtTheCoastNotAtUtcMidnight() {
        val today = LocalDate.of(2026, 12, 30)
        val data = forecast(today).detailDays("tokyo", ZoneId.of("Asia/Tokyo"), today)
        assertEquals(5, data.days.size)
        assertEquals(15f, data.days.first().hours.first().waveHeightM)
        assertEquals("2027-01-03", data.days.last().date)
        assertEquals(134f, data.days.last().hours.last().waveHeightM)
    }

    @Test fun fractionalZonesClipTheMidnightBarAndAlignTicksScrubbingAndNow() {
        val date = LocalDate.of(2026, 6, 1)
        val waves = forecast(date)
        for (name in listOf("Asia/Kolkata", "Asia/Kathmandu", "Australia/Adelaide")) {
            val zone = ZoneId.of(name)
            val start = date.atStartOfDay(zone).toEpochSecond()
            val day = waves.detailDays("coast", zone, date).days.first()
            val axis = WaveAxis(day, zone)
            assertEquals(25, day.hours.size)
            assertEquals(start, day.hours.first().epochSec)
            assertEquals(waves.heightAt(start), day.hours.first().waveHeightM)
            assertEquals(0f, axis.now(start)!!, 0f)
            assertNull(axis.now(start + 86400))
            val ticks = axis.ticks(zone) { it.toString() }
            for (i in 0..3) assertEquals(axis.now(start + i * 21600L), ticks[i].at)
            for (minute in 0 until 1440) {
                val instant = start + minute * 60L
                val position = axis.now(instant)!!
                val bar = axis.bars.indexAt(position)
                assertEquals(waves.heightAt(instant), day.hours[bar].waveHeightM)
                assertEquals(bar, axis.bars.indexAt(axis.bars.centreAt(position)))
            }
            val periods = day.wavePeriods(zone)
            assertEquals(waves.heightAt(start + 4 * 3600 - 1), periods[0].high)
            assertEquals(periods[0].high, periods[1].low)
        }
    }

    @Test fun repeatedAndSkippedHoursStayOnTheirLocalDay() {
        val zone = ZoneId.of("Europe/Sofia")
        for ((date, size) in listOf(LocalDate.of(2026, 3, 29) to 23, LocalDate.of(2026, 10, 25) to 25)) {
            val day = forecast(date).detailDays("varna", zone, date).days.first()
            assertEquals(size, day.hours.size)
            assertEquals(size, day.hours.distinctBy { it.epochSec }.size)
            val periods = day.wavePeriods(zone)
            assertEquals(6, periods.size)
            assertEquals((size - 20) * 3600L, periods.first().endSec - periods.first().startSec)
            assertEquals(day.hours.last().waveHeightM, periods.last().high)
        }
    }

    @Test fun periodsShowExtremesNotJustTheFirstReading() {
        val date = LocalDate.of(2026, 5, 1)
        val start = date.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        val waves = WaveForecast(0L, start, listOf(0.7f, null, 1.4f, 0f, null, null, null, null, 0.3f))
        val periods = waves.detailDays("test", ZoneOffset.UTC, date).days.first().wavePeriods(ZoneOffset.UTC)
        assertEquals(0f, periods.first().low)
        assertEquals(1.4f, periods.first().high)
        assertNull(periods[1].low)
        assertNull(periods[1].high)
        assertEquals(0.3f, periods[2].low)
        assertEquals(0.3f, periods[2].high)
    }

    @Test fun missingDaysAreNotSelectableAndMissingHoursStayEmpty() {
        val date = LocalDate.of(2026, 5, 1)
        val source = forecast(date)
        val waves = source.copy(metres = source.metres.mapIndexed { i, m -> if (i == 25 || i in 48..71) null else m })
        val data = waves.detailDays("test", ZoneOffset.UTC, date)
        assertEquals(listOf(0, 2, 3, 4), data.days.map { it.dayOffset })
        assertNull(data.days.first().hours[1].waveHeightM)
    }
}
