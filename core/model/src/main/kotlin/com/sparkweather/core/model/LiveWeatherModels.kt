package com.sparkweather.core.model

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
enum class WindUnit(val label: String) {
    MS("m/s"),
    KMH("km/h"),
    MPH("mph");

    fun formatSpeed(ms: Float): String = when (this) {
        MS -> "${ms.roundToInt()} m/s"
        KMH -> "${(ms * 3.6f).roundToInt()} km/h"
        MPH -> "${(ms * 2.23694f).roundToInt()} mph"
    }

    fun formatSpeedValue(ms: Float): String = when (this) {
        MS -> ms.roundToInt().toString()
        KMH -> (ms * 3.6f).roundToInt().toString()
        MPH -> (ms * 2.23694f).roundToInt().toString()
    }
}

fun formatTemp(tempC: Int, useFahrenheit: Boolean): String {
    val value = if (useFahrenheit) (tempC * 9f / 5f + 32f).roundToInt() else tempC
    return "$value°"
}

@Serializable
data class SavedLocation(
    val id: String,
    val name: String,
    val admin1: String = "",
    val country: String = "",
    val latitude: Double,
    val longitude: Double,
    val timezoneId: String = "Europe/Kyiv",
    val isCurrentLocation: Boolean = false,
    val sortOrder: Int = 0,
    /** IATA code when the place was added as an airport, else empty. */
    val airportCode: String = ""
)

@Serializable
data class GeocodingResult(
    val id: Long,
    val name: String,
    val admin1: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
    /** Empty for airports: the forecast reports the zone once the place has been fetched. */
    val timezoneId: String,
    val iata: String = "",
    val icao: String = ""
) {
    val isAirport: Boolean get() = iata.isNotEmpty()

    /** The id a saved location made from this result gets. */
    val locationId: String get() = if (isAirport) "air_$iata" else "geo_$id"
}

@Serializable
data class AstronomyInfo(
    val solarElevationDeg: Float,
    val solarAzimuthDeg: Float,
    val sunriseTime: String,
    val sunsetTime: String,
    val sunriseEpochSec: Long,
    val sunsetEpochSec: Long,
    val nowEpochSec: Long,
    val moonPhase: Float,
    val moonIlluminationPct: Int,
    val moonPhaseName: String,
    val nextFullMoonDays: Int,
    val moonriseTime: String,
    val moonsetTime: String,
    /** The Moon's next rise or set after [nowEpochSec], today or later. */
    val nextMoonEventEpochSec: Long? = null,
    val nextMoonEventIsSet: Boolean = true,
    /** Counter-clockwise lean of lunar north from straight up at [nowEpochSec], radians. */
    val moonTiltRad: Float? = null
)

@Serializable
data class AirQualityInfo(
    val europeanAqi: Int,
    val usAqi: Int,
    val category: String,
    val pm25: Float,
    val pm10: Float,
    val no2: Float,
    val o3: Float
)

/** A null is a figure that is not known for the present moment, and shows as "--". */
@Serializable
data class CurrentWeatherMetrics(
    val tempC: Int?,
    val feelsLikeC: Int?,
    val highC: Int?,
    val lowC: Int?,
    val wmoCode: Int?,
    val isDay: Boolean,
    val conditionLabel: String,
    val condition: WeatherCondition,
    val cloudCoverFraction: Float,
    val precipMmHr: Float,
    val precipIntensityNorm: Float,
    val precip24hMm: Float?,
    val windSpeedMs: Float?,
    val windGustMs: Float?,
    val windDirDeg: Float?,
    val windCardinal: String?,
    val uvIndex: Float?,
    val uvMaxToday: Float?,
    val uvCategory: String?,
    val humidityPct: Int?,
    val dewPointC: Int?,
    val visibilityKm: Float?,
    val pressureHpa: Int?,
    val pressureTrend: String?,
    /** Unrounded, for what turns on a threshold. Null in forecasts stored by older versions. */
    val tempExactC: Float? = null
)

@Serializable
data class WeatherSnapshot(
    val location: SavedLocation,
    val fetchedAtEpochMs: Long,
    val isLive: Boolean,
    val current: CurrentWeatherMetrics,
    val astronomy: AstronomyInfo,
    val airQuality: AirQualityInfo?,
    val hourly: List<HourlyForecastItem>,
    val daily: List<DailyForecastItem>,
    /** Today's and tomorrow's. */
    val sunEvents: List<SunEvent> = emptyList(),
    /**
     * The fetched current conditions were too old to show, so [current] comes from the stored
     * forecast. Set only on a snapshot read for a later moment, which is never stored.
     */
    val isOutdated: Boolean = false,
    val waves: WaveForecast? = null
) {
    fun toSceneState(lightningFlash: Float = 0f): WeatherSceneState = WeatherSceneState(
        condition = current.condition,
        solarElevationDeg = astronomy.solarElevationDeg,
        cloudCover = current.cloudCoverFraction,
        precipIntensity = current.precipIntensityNorm,
        windSpeed = ((current.windSpeedMs ?: 0f) / 10f).coerceIn(0.12f, 1.5f),
        lightningFlash = lightningFlash,
        moonPhase = astronomy.moonPhase,
        dayProgress = WeatherSceneState.dayProgress(astronomy.sunriseEpochSec, astronomy.sunsetEpochSec, astronomy.nowEpochSec)
    )
}

/** Keep both ends of a marine lookup: GPS drift must not move either end of the cached query. */
@Serializable
data class MarineSite(val latitude: Double, val longitude: Double, val seaLatitude: Double, val seaLongitude: Double)

/** Hourly significant wave height in metres. An empty series caches a negative coastal lookup. */
@Serializable
data class WaveForecast(
    val checkedAtMs: Long,
    val startEpochSec: Long,
    val metres: List<Float?>,
    val site: MarineSite? = null
) {
    /** Age is wall time, never the hour the user scrubbed to on the map. */
    val expiresAtMs: Long get() = checkedAtMs + (if (metres.isEmpty()) 24 else 3) * 3_600_000L
    fun isFreshAt(nowMs: Long): Boolean = nowMs in checkedAtMs until expiresAtMs

    fun heightAt(epochSec: Long): Float? {
        if (epochSec < startEpochSec) return null
        return metres.getOrNull(((epochSec - startEpochSec) / 3600L).toInt())
    }
}

@Serializable
data class AppPreferences(
    val typographyMode: TypographyMode = TypographyMode.CRISP_PIXEL_SANS,
    val tintAmount: Float = 0f,
    val pixelSizePx: Float = PixelScale.DEFAULT,
    val useFahrenheit: Boolean = false,
    /** [useFahrenheit] then comes from the phone's own setting. */
    val usesSystemTemperature: Boolean = false,
    val windUnit: WindUnit = WindUnit.MS,
    val precipUnit: PrecipUnit = PrecipUnit.MM,
    val pressureUnit: PressureUnit = PressureUnit.HPA,
    val distanceUnit: DistanceUnit = DistanceUnit.KM,
    val selectedLocationId: String = DefaultLocations.MY_LOCATION_ID,
    val reduceTransparency: Boolean = false,
    val reduceMotion: Boolean = false,
    val increaseContrast: Boolean = false,
    /** Light brighter than white, on displays that can show it. */
    val hdrEnabled: Boolean = false,
    /** How far above white that light goes, see [HdrIntensity]. */
    val hdrIntensity: Float = HdrIntensity.DEFAULT,
    /** Whether anything in the app may be felt. Off silences it all, whatever the phone allows. */
    val vibrations: Boolean = true,
    /** Glass buttons of a city below zero are iced over. */
    val frozenGlass: Boolean = true,
    /** Rain and snow lean with the phone, and land on the glass once the screen faces the ground. */
    val gravityEffects: Boolean = true
)

object DefaultLocations {
    const val MY_LOCATION_ID = "my_location"

    /** Stands in for the user's own place until the phone has been located. */
    val losAngeles = SavedLocation(
        id = MY_LOCATION_ID,
        name = "Los Angeles",
        admin1 = "California",
        country = "United States",
        latitude = 34.0522,
        longitude = -118.2437,
        timezoneId = "America/Los_Angeles",
        isCurrentLocation = true,
        sortOrder = 0
    )

    val kyiv = SavedLocation(
        id = "kyiv_ua",
        name = "Kyiv",
        admin1 = "Kyiv",
        country = "Ukraine",
        latitude = 50.4501,
        longitude = 30.5234,
        timezoneId = "Europe/Kyiv",
        sortOrder = 1
    )

    val tokyo = SavedLocation(
        id = "tokyo_jp",
        name = "Tokyo",
        admin1 = "Tokyo",
        country = "Japan",
        latitude = 35.6762,
        longitude = 139.6503,
        timezoneId = "Asia/Tokyo",
        sortOrder = 2
    )

    val reykjavik = SavedLocation(
        id = "reykjavik_is",
        name = "Reykjavik",
        admin1 = "Capital Region",
        country = "Iceland",
        latitude = 64.1466,
        longitude = -21.9426,
        timezoneId = "Atlantic/Reykjavik",
        sortOrder = 3
    )

    fun initialList(): List<SavedLocation> = listOf(losAngeles, kyiv, tokyo, reykjavik)

    fun fallbackSnapshot(
        location: SavedLocation = losAngeles,
        condition: WeatherCondition = WeatherCondition.HEAVY_RAIN
    ): WeatherSnapshot {
        val nowSec = System.currentTimeMillis() / 1000L
        return WeatherSnapshot(
            location = location,
            fetchedAtEpochMs = 0L,
            isLive = false,
            current = CurrentWeatherMetrics(
                tempC = condition.defaultTempC,
                feelsLikeC = condition.feelsLikeC,
                highC = condition.highC,
                lowC = condition.lowC,
                wmoCode = if (condition.isSnow) 73 else if (condition.isStorm) 95 else 65,
                isDay = !condition.isNight,
                conditionLabel = condition.displayName,
                condition = condition,
                cloudCoverFraction = condition.defaultCloudCover,
                precipMmHr = if (condition.defaultPrecipIntensity > 0f) 3.2f else 0f,
                precipIntensityNorm = condition.defaultPrecipIntensity,
                precip24hMm = if (condition.defaultPrecipIntensity > 0f) 11.4f else 0f,
                windSpeedMs = (condition.defaultWindSpeed * 6f).coerceAtLeast(1.5f),
                windGustMs = (condition.defaultWindSpeed * 11f).coerceAtLeast(3.0f),
                windDirDeg = 220f,
                windCardinal = "SW",
                uvIndex = if (condition.isNight) 0f else 2.4f,
                uvMaxToday = 4.1f,
                uvCategory = if (condition.isNight) "Low" else "Moderate",
                humidityPct = 82,
                dewPointC = condition.defaultTempC - 3,
                visibilityKm = if (condition.isFog) 1.2f else 10.0f,
                pressureHpa = 1013,
                pressureTrend = "Steady"
            ),
            astronomy = AstronomyInfo(
                solarElevationDeg = condition.defaultSolarElevationDeg,
                solarAzimuthDeg = 205f,
                sunriseTime = "07:28",
                sunsetTime = "15:46",
                sunriseEpochSec = nowSec - 10_800L,
                sunsetEpochSec = nowSec + 10_800L,
                nowEpochSec = nowSec,
                moonPhase = 0.72f,
                moonIlluminationPct = 66,
                moonPhaseName = "Waning Gibbous",
                nextFullMoonDays = 10,
                moonriseTime = "21:14",
                moonsetTime = "10:02"
            ),
            airQuality = AirQualityInfo(
                europeanAqi = 24,
                usAqi = 32,
                category = "Good",
                pm25 = 7.4f,
                pm10 = 13.8f,
                no2 = 11.2f,
                o3 = 52.0f
            ),
            hourly = SampleWeatherData.hourlyFor(condition),
            daily = SampleWeatherData.dailyFor(condition)
        )
    }
}
