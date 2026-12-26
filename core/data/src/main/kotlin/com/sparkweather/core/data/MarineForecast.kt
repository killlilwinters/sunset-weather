package com.sparkweather.core.data

import com.sparkweather.core.model.MarineSite
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WaveForecast
import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
internal data class MarineForecast(
    val latitude: Double,
    val longitude: Double,
    val hourly: Hours
) {
    @Serializable
    data class Hours(val time: List<Long>, val wave_height: List<Float?>)

    fun near(lat: Double, lon: Double, nowMs: Long): WaveForecast {
        val site = MarineSite(lat, lon, latitude, longitude)
        val times = hourly.time
        require(times.isNotEmpty() && times.size == hourly.wave_height.size)
        require(times.indices.all { times[it] == times.first() + it * 3600L })
        val heights = hourly.wave_height.map { it?.takeIf { m -> m.isFinite() && m >= 0f } }
        if (!site.inRange(lat, lon) || heights.all { it == null }) return WaveForecast(nowMs, 0, emptyList(), site)
        return WaveForecast(nowMs, times.first(), heights, site)
    }
}

private fun distanceKm(lat: Double, lon: Double, otherLat: Double, otherLon: Double): Double {
    val dy = sin(Math.toRadians(otherLat - lat) / 2)
    val dx = sin(Math.toRadians(otherLon - lon) / 2)
    val h = dy * dy + cos(Math.toRadians(lat)) * cos(Math.toRadians(otherLat)) * dx * dx
    return 12742.0 * atan2(sqrt(h), sqrt((1 - h).coerceAtLeast(0.0)))
}

private fun MarineSite.inRange(lat: Double, lon: Double) = distanceKm(lat, lon, seaLatitude, seaLongitude) <= 30.0

/** Roughly the same 5 km as the weather cache, but never cross the marine cut-off in either direction. */
internal fun WaveForecast.reusableAt(place: SavedLocation, nowMs: Long): Boolean {
    val origin = site ?: return false // Older caches lack the coordinates needed to verify the sea cell.
    if (!isFreshAt(nowMs) || metres.size in 1..72) return false
    if (distanceKm(place.latitude, place.longitude, origin.latitude, origin.longitude) > 5.0) return false
    return origin.inRange(place.latitude, place.longitude) == origin.inRange(origin.latitude, origin.longitude)
}
