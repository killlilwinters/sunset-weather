package com.sparkweather.core.data

import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.WeatherCondition
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val marineJson = Json { ignoreUnknownKeys = true }

class MarineForecastTest {
    private val marine = marineJson.decodeFromString(
        MarineForecast.serializer(),
        """{"latitude":43.125,"longitude":27.958344,"timezone":"GMT",
            "hourly":{"time":[3600,7200,10800],"wave_height":[0.64,null,0.0]}}"""
    )

    @Test fun coastalHoursKeepGapsAndCalmWater() {
        val waves = marine.near(43.21, 27.91, 123)
        assertNull(waves.heightAt(3599))
        assertEquals(0.64f, waves.heightAt(7199))
        assertNull(waves.heightAt(7200))
        assertEquals(0f, waves.heightAt(10800))
        assertNull(waves.heightAt(14400))
    }

    @Test fun gpsDriftReusesTheOriginalLookupButCannotCrossTheSeaCutoff() {
        val origin = DefaultLocations.losAngeles.copy(latitude = 34.0, longitude = -118.5)
        val hours = MarineForecast.Hours(List(168) { it * 3600L }, List(168) { 0.8f })
        val sea = MarineForecast(33.74, origin.longitude, hours)
        val waves = sea.near(origin.latitude, origin.longitude, 1000L)
        assertTrue(waves.reusableAt(origin.copy(latitude = 34.00004), 2000L))
        assertFalse(waves.reusableAt(origin.copy(latitude = 34.02), 2000L)) // still nearby but >30 km from sea
        assertFalse(waves.reusableAt(origin.copy(latitude = 33.9), 2000L))
        assertFalse(waves.reusableAt(origin, 1000L + 3 * 3_600_000L))
        val empty = sea.near(34.02, origin.longitude, 1000L)
        assertTrue(empty.reusableAt(origin.copy(latitude = 34.021), 23 * 3_600_000L))
        assertFalse(empty.reusableAt(origin, 2000L))
        assertFalse(empty.reusableAt(origin.copy(latitude = 34.02), 1000L + 24 * 3_600_000L))
    }

    @Test fun marineExpiryIsIndependentOfTheWeatherAndPlaybackTime() {
        val now = 1_800_000_000_000L
        val wave = marine.near(43.21, 27.91, now - 3 * 3_600_000L + 1000L)
            .copy(startEpochSec = now / 1000L)
        val snapshot = DefaultLocations.fallbackSnapshot(DefaultLocations.losAngeles, WeatherCondition.CLEAR_DAY)
            .copy(fetchedAtEpochMs = now, waves = wave)
        assertEquals(1000L, snapshot.millisUntilReadingChanges(now))
        assertEquals(0f, snapshot.readAt(now).waves?.heightAt(now / 1000 + 7200))
        assertNull(snapshot.readAt(now + 1000).waves)
    }

    @Test fun rateLimitSurvivesRestartAndDoesNotSendAnotherRequest() = runBlocking {
        var now = 1_800_000_000_000L
        var until = 0L
        var calls = 0
        fun gate() = MarineRequests({ until }, { until = it }, { now })
        val error = OpenMeteoHttpException(429, "hourly limit", retryAfterMs = 7_200_000L)
        val first = gate()
        assertEquals(error, runCatching { first.fetch<Unit> { calls++; throw error } }.exceptionOrNull())
        assertEquals(now + 7_200_000L, until)
        val restarted = gate()
        now = until - 1L
        assertNull(restarted.fetch { ++calls })
        now++
        assertEquals(2, restarted.fetch { ++calls })
    }

    @Test fun rejectDistantOrMissingSeaCells() {
        assertTrue(marine.near(43.5, 27.91, 123).metres.isEmpty())
        val missing = marine.copy(hourly = marine.hourly.copy(wave_height = listOf(null, null, null)))
        assertTrue(missing.near(43.21, 27.91, 123).metres.isEmpty())
    }
}
