package com.sparkweather.core.model

import kotlinx.serialization.Serializable

enum class DetailMetric {
    CONDITIONS, UV, WIND, PRECIPITATION, HUMIDITY, VISIBILITY, PRESSURE, AIR_QUALITY, AVERAGES, SUN, MOON, WAVES
}

/** [dayOffset] is relative to today in the location's timezone: 0 = today, -1 = yesterday. */
data class DetailRequest(val metric: DetailMetric, val dayOffset: Int = 0)

/** One forecast hour. Fields are null when the source has no value; never substitute a guess. */
@Serializable
data class HourPoint(
    val epochSec: Long,
    val tempC: Float? = null,
    val feelsLikeC: Float? = null,
    val icon: HourlyIconKind? = null,
    val isDay: Boolean = true,
    val precipChancePct: Int? = null,
    val precipMm: Float? = null,
    val rainMm: Float? = null,
    val snowCm: Float? = null,
    val windMs: Float? = null,
    val gustMs: Float? = null,
    val windDirDeg: Float? = null,
    val uvIndex: Float? = null,
    val humidityPct: Int? = null,
    val dewPointC: Float? = null,
    val visibilityKm: Float? = null,
    val pressureHpa: Float? = null,
    val europeanAqi: Int? = null,
    val waveHeightM: Float? = null
)

/** [date] is ISO yyyy-MM-dd, local to the location. [hours] can have 23 or 25 entries on DST days. */
@Serializable
data class DetailDay(
    val date: String,
    val dayOffset: Int,
    val hours: List<HourPoint>,
    val lowC: Float? = null,
    val highC: Float? = null,
    val precipMm: Float? = null,
    val precipChancePct: Int? = null
)

/** Hourly data from yesterday (dayOffset -1) through the last forecast day, in order. */
@Serializable
data class WeatherDetailData(
    val locationId: String,
    val timezoneId: String,
    val fetchedAtEpochMs: Long,
    val days: List<DetailDay>
) {
    fun day(offset: Int): DetailDay? = days.firstOrNull { it.dayOffset == offset }
}

@Serializable
data class MonthNormal(val month: Int, val avgLowC: Float, val avgHighC: Float, val avgPrecipMm: Float)

/** Climate normals for one location and calendar day, from reanalysis history. */
@Serializable
data class ClimateNormals(
    val locationId: String,
    val date: String,
    val firstYear: Int,
    val lastYear: Int,
    val avgHighC: Float,
    val avgLowC: Float,
    /** 10th to 90th percentile per local hour, 24 entries each; empty if only daily history is used. */
    val hourlyP10C: List<Float> = emptyList(),
    val hourlyP90C: List<Float> = emptyList(),
    val normalLowC: Float,
    val normalHighC: Float,
    /** Running totals over the 30 days ending today, oldest first. */
    val last30DaysMm: List<Float>,
    val average30DaysMm: List<Float>,
    /** How the average total goes on over the days after today. */
    val averageAheadMm: List<Float> = emptyList(),
    val months: List<MonthNormal>
)

/** Everything the detail sheets load on demand. Implemented by core:data. */
interface WeatherDetailSource {
    suspend fun loadDetail(location: SavedLocation): Result<WeatherDetailData>
    suspend fun loadClimate(location: SavedLocation): Result<ClimateNormals>
}
