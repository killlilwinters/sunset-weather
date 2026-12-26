package com.sparkweather.core.data

import com.sparkweather.core.model.AirQualityInfo
import com.sparkweather.core.model.AstronomyInfo
import com.sparkweather.core.model.CurrentWeatherMetrics
import com.sparkweather.core.model.DailyForecastItem
import com.sparkweather.core.model.DayHours
import com.sparkweather.core.model.GeocodingResult
import com.sparkweather.core.model.HourlyForecastItem
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

class OpenMeteoClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
) {
    companion object {
        internal const val USER_AGENT = "SparkWeather-Android/0.2"
    }

    suspend fun fetchForecast(latitude: Double, longitude: Double): OpenMeteoForecastDto =
        withContext(Dispatchers.IO) {
            val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
                .addQueryParameter("latitude", latitude.toString())
                .addQueryParameter("longitude", longitude.toString())
                .addQueryParameter(
                    "current",
                    "temperature_2m,apparent_temperature,relative_humidity_2m,dew_point_2m,is_day," +
                        "precipitation,rain,showers,snowfall,weather_code,cloud_cover,pressure_msl," +
                        "wind_speed_10m,wind_direction_10m,wind_gusts_10m,visibility,uv_index"
                )
                .addQueryParameter(
                    "hourly",
                    "temperature_2m,precipitation_probability,precipitation,rain,snowfall,weather_code," +
                        "wind_speed_10m,wind_gusts_10m,wind_direction_10m,is_day,uv_index," +
                        "relative_humidity_2m,pressure_msl"
                )
                .addQueryParameter(
                    "daily",
                    "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum," +
                        "precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,uv_index_max"
                )
                .addQueryParameter("wind_speed_unit", "ms")
                // Yesterday's hours feed the 24-hour total and the pressure trend just after midnight.
                .addQueryParameter("past_days", "1")
                .addQueryParameter("forecast_days", "10")
                .addQueryParameter("timezone", "auto")
                .build()

            val body = executeGet(url.toString())
            json.decodeFromString(OpenMeteoForecastDto.serializer(), body)
        }

    internal suspend fun fetchMarine(latitude: Double, longitude: Double): MarineForecast =
        withContext(Dispatchers.IO) {
            val url = "https://marine-api.open-meteo.com/v1/marine".toHttpUrl().newBuilder()
                .addQueryParameter("latitude", latitude.toString())
                .addQueryParameter("longitude", longitude.toString())
                .addQueryParameter("cell_selection", "sea")
                .addQueryParameter("hourly", "wave_height")
                .addQueryParameter("timeformat", "unixtime")
                // UTC samples need padding on both sides for five full local calendar days.
                .addQueryParameter("past_days", "1")
                .addQueryParameter("forecast_days", "6")
                .build()
            json.decodeFromString(MarineForecast.serializer(), executeGet(url.toString(), timeoutSeconds = 3))
        }

    suspend fun fetchAirQuality(latitude: Double, longitude: Double): AirQualityInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://air-quality-api.open-meteo.com/v1/air-quality".toHttpUrl().newBuilder()
                    .addQueryParameter("latitude", latitude.toString())
                    .addQueryParameter("longitude", longitude.toString())
                    .addQueryParameter("current", "european_aqi,us_aqi,pm2_5,pm10,nitrogen_dioxide,ozone")
                    .addQueryParameter("timezone", "auto")
                    .build()

                val body = executeGet(url.toString())
                val dto = json.decodeFromString(OpenMeteoAqiDto.serializer(), body)
                val c = dto.current ?: return@runCatching null
                val eu = (c.europeanAqi ?: 0f).roundToInt()
                AirQualityInfo(
                    europeanAqi = eu,
                    usAqi = (c.usAqi ?: 0f).roundToInt(),
                    category = WmoCodeMapper.aqiCategory(eu),
                    pm25 = c.pm25 ?: 0f,
                    pm10 = c.pm10 ?: 0f,
                    no2 = c.no2 ?: 0f,
                    o3 = c.ozone ?: 0f
                )
            }.getOrNull()
        }

    suspend fun searchLocations(
        query: String,
        language: String = ShownLanguage.ofPlaceNames
    ): List<GeocodingResult> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.length < 2) return@withContext emptyList()
            val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("name", trimmed)
                .addQueryParameter("count", "12")
                .addQueryParameter("language", language)
                .addQueryParameter("format", "json")
                .build()

            val body = executeGet(url.toString())
            val dto = json.decodeFromString(OpenMeteoGeocodingDto.serializer(), body)
            dto.results.orEmpty().map {
                GeocodingResult(
                    id = it.id,
                    name = it.name,
                    admin1 = it.admin1.orEmpty(),
                    country = it.country.orEmpty(),
                    latitude = it.latitude,
                    longitude = it.longitude,
                    timezoneId = it.timezone ?: "UTC"
                )
            }
        }

    private fun executeGet(url: String, timeoutSeconds: Long? = null): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        val call = httpClient.newCall(req)
        if (timeoutSeconds != null) call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                throw openMeteoError(resp.code, req.url.host, body, resp.header("Retry-After"))
            }
            return resp.body?.string() ?: throw IOException("Empty body from $url")
        }
    }

    fun toSnapshot(
        location: SavedLocation,
        forecast: OpenMeteoForecastDto,
        astronomy: AstronomyInfo,
        airQuality: AirQualityInfo?,
        fetchedAtEpochMs: Long
    ): WeatherSnapshot {
        val cur = forecast.current
        val hourlyDto = forecast.hourly
        val dailyDto = forecast.daily
        val todayIdx = dailyDto.time.indexOf(cur.time.take(10)).coerceAtLeast(0)
        val curHourPrefix = cur.time.take(13)
        val startIdx = hourlyDto.time.indexOfFirst { it.startsWith(curHourPrefix) }.coerceAtLeast(0)

        val currentPrecip = max(cur.precipitation, cur.rain + cur.showers + cur.snowfall)
        val mappedCur = WmoCodeMapper.map(
            wmoCode = cur.weatherCode,
            isDay = cur.isDay == 1,
            solarElevationDeg = astronomy.solarElevationDeg,
            precipMmHr = currentPrecip,
            // Azimuth runs clockwise from north, so the sun climbs while it is in the east
            sunIsRising = astronomy.solarAzimuthDeg < 180f
        )

        val zone = zoneOrUtc(forecast.timezone?.ifBlank { null } ?: location.timezoneId)
        val offset = forecast.utcOffsetSeconds?.let(ZoneOffset::ofTotalSeconds)
        // Every hour that came, so a stored forecast lasts as long as its days do. See [readAt]
        val hourlyItems = ArrayList<HourlyForecastItem>(hourlyDto.time.size - startIdx)
        for (i in startIdx until hourlyDto.time.size) {
            val hCode = hourlyDto.weatherCode.getOrElse(i) { cur.weatherCode }
            val hIsDay = hourlyDto.isDay.getOrElse(i) { cur.isDay } == 1
            val hPrecip = hourlyDto.precipitation.getOrElse(i) { 0f }
            val hChance = hourlyDto.precipitationProbability.getOrElse(i) { 0 }
            val hWind = hourlyDto.windSpeed.getOrElse(i) { cur.windSpeed }
            val hGust = hourlyDto.windGusts.getOrElse(i) { hWind }
            val hDir = hourlyDto.windDir.getOrElse(i) { cur.windDir }
            val mapped = WmoCodeMapper.map(hCode, hIsDay, precipMmHr = hPrecip)
            // "Now" shows what the header shows, not the start of the hour
            val isNow = i == startIdx
            val label = if (isNow) "Now" else formatHourLabel(hourlyDto.time[i])
            hourlyItems.add(
                HourlyForecastItem(
                    time = label,
                    tempC = (if (isNow) cur.temperature else hourlyDto.temperature.getOrElse(i) { cur.temperature }).roundToInt(),
                    precipChancePct = hChance.coerceIn(0, 100),
                    intensityLabel = WmoCodeMapper.precipIntensityLabel(hPrecip, hChance),
                    windMs = hWind.roundToInt(),
                    gustMs = hGust.roundToInt(),
                    windDirDeg = hDir,
                    icon = if (isNow) mappedCur.icon else mapped.icon,
                    epochSec = runCatching {
                        val local = LocalDateTime.parse(hourlyDto.time[i])
                        offset?.let(local::toEpochSecond) ?: local.atZone(zone).toEpochSecond()
                    }.getOrDefault(0L),
                    precipMm = hPrecip,
                    isSnow = hourlyDto.snowfall.getOrElse(i) { 0f } > 0f,
                    windExactMs = hWind,
                    gustExactMs = hGust,
                    wmoCode = hourlyDto.weatherCode.getOrNull(i),
                    tempExactC = if (isNow) cur.temperature else hourlyDto.temperature.getOrNull(i),
                    humidityPct = hourlyDto.humidity.getOrNull(i)?.roundToInt()?.coerceIn(0, 100),
                    pressureHpa = hourlyDto.pressure.getOrNull(i),
                    uvIndex = hourlyDto.uvIndex.getOrNull(i)
                )
            )
        }

        val maxPrecipMm = (dailyDto.precipSum.drop(todayIdx).maxOrNull() ?: 1f).coerceAtLeast(1f)
        val dailyItems = ArrayList<DailyForecastItem>(dailyDto.time.size)
        for (i in todayIdx until dailyDto.time.size) {
            val dCode = dailyDto.weatherCode.getOrElse(i) { 3 }
            val dPrecipMm = dailyDto.precipSum.getOrElse(i) { 0f }
            val dChance = dailyDto.precipProbMax.getOrElse(i) { 0 }
            val mapped = WmoCodeMapper.map(dCode, isDay = true, precipMmHr = dPrecipMm / 6f)
            val hours = dayHours(hourlyDto, dailyDto.time[i])
            val windMax = dailyDto.windMax.getOrElse(i) { cur.windSpeed }
            val dayLabel = if (i == todayIdx) "Today" else formatDayLabel(dailyDto.time[i])
            dailyItems.add(
                DailyForecastItem(
                    day = dayLabel,
                    precipChancePct = dChance.coerceIn(0, 100),
                    precipMm = dPrecipMm.roundToInt(),
                    intensityFraction = (dPrecipMm / maxPrecipMm).coerceIn(0f, 1f),
                    lowC = dailyDto.tempMin.getOrElse(i) { cur.temperature }.roundToInt(),
                    highC = dailyDto.tempMax.getOrElse(i) { cur.temperature }.roundToInt(),
                    windMinMs = (hours.windMs.minOrNull() ?: windMax).roundToInt(),
                    windMaxMs = windMax.roundToInt(),
                    icon = mapped.icon,
                    isSnow = mapped.condition.isSnow,
                    precipExactMm = dPrecipMm,
                    hours = hours,
                    uvMax = dailyDto.uvIndexMax.getOrNull(i)
                )
            )
        }

        val precip24h = if (startIdx > 0) {
            var sum = 0f
            for (i in max(0, startIdx - 23)..startIdx) {
                sum += hourlyDto.precipitation.getOrElse(i) { 0f }
            }
            sum
        } else {
            dailyDto.precipSum.getOrNull(todayIdx) ?: 0f
        }

        val pressureTrend = if (startIdx >= 3) {
            val prev = hourlyDto.pressure.getOrElse(startIdx - 3) { cur.pressure }
            val diff = cur.pressure - prev
            when {
                diff >= 1.0f -> "Rising"
                diff <= -1.0f -> "Falling"
                else -> "Steady"
            }
        } else {
            "Steady"
        }

        val precipNorm = WmoCodeMapper.precipIntensityNorm(currentPrecip, mappedCur.condition.isSnow)

        val resolvedLocation = location.copy(
            timezoneId = forecast.timezone?.ifBlank { location.timezoneId } ?: location.timezoneId
        )

        val todayUvMax = dailyDto.uvIndexMax.getOrNull(todayIdx) ?: cur.uvIndex
        val todayHigh = dailyDto.tempMax.getOrNull(todayIdx)?.roundToInt() ?: cur.temperature.roundToInt()
        val todayLow = dailyDto.tempMin.getOrNull(todayIdx)?.roundToInt() ?: cur.temperature.roundToInt()

        return WeatherSnapshot(
            location = resolvedLocation,
            fetchedAtEpochMs = fetchedAtEpochMs,
            isLive = true,
            current = CurrentWeatherMetrics(
                tempC = cur.temperature.roundToInt(),
                feelsLikeC = cur.apparentTemperature.roundToInt(),
                highC = todayHigh,
                lowC = todayLow,
                wmoCode = cur.weatherCode,
                isDay = cur.isDay == 1,
                conditionLabel = mappedCur.label,
                condition = mappedCur.condition,
                cloudCoverFraction = (cur.cloudCover / 100f).coerceIn(0f, 1f),
                precipMmHr = currentPrecip,
                precipIntensityNorm = precipNorm,
                precip24hMm = precip24h,
                windSpeedMs = cur.windSpeed,
                windGustMs = cur.windGusts,
                windDirDeg = cur.windDir,
                windCardinal = WmoCodeMapper.windCardinal(cur.windDir),
                uvIndex = cur.uvIndex,
                uvMaxToday = todayUvMax,
                uvCategory = WmoCodeMapper.uvCategory(cur.uvIndex),
                humidityPct = cur.humidity.roundToInt().coerceIn(0, 100),
                dewPointC = cur.dewPoint.roundToInt(),
                visibilityKm = (cur.visibility / 1000f).coerceAtLeast(0.1f),
                pressureHpa = cur.pressure.roundToInt(),
                pressureTrend = pressureTrend,
                tempExactC = cur.temperature
            ),
            astronomy = astronomy,
            airQuality = airQuality,
            hourly = hourlyItems,
            daily = dailyItems
        )
    }

    /** The hours of [date], which are 24 except on the days the clocks change. */
    private fun dayHours(h: OpenMeteoHourlyDto, date: String): DayHours {
        val indices = h.time.indices.filter { h.time[it].startsWith(date) }
        fun pair(bin: Int) = indices.filter { (h.time[it].substring(11, 13).toIntOrNull() ?: 0) / 2 == bin }
        val bins = if (indices.isEmpty()) IntRange.EMPTY else 0 until 12
        return DayHours(
            windMs = indices.mapNotNull { h.windSpeed.getOrNull(it) },
            gustMs = indices.mapNotNull { h.windGusts.getOrNull(it) },
            precipMm = bins.map { bin -> pair(bin).sumOf { h.precipitation.getOrElse(it) { 0f }.toDouble() }.toFloat() },
            isSnow = bins.map { bin -> pair(bin).any { h.snowfall.getOrElse(it) { 0f } > 0f } },
            isDay = bins.map { bin -> pair(bin).lastOrNull()?.let { h.isDay.getOrNull(it) } == 1 }
        )
    }

    private fun formatHourLabel(iso: String): String = runCatching {
        val dt = LocalDateTime.parse(iso)
        val h = dt.hour
        when {
            h == 0 -> "12AM"
            h < 12 -> "${h}AM"
            h == 12 -> "12PM"
            else -> "${h - 12}PM"
        }
    }.getOrElse { iso.takeLast(5) }

    private fun formatDayLabel(iso: String): String = runCatching {
        LocalDate.parse(iso).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    }.getOrElse { iso }
}

@Serializable
data class OpenMeteoForecastDto(
    val timezone: String? = null,
    /** The one offset all local times of the response are written with, across clock changes too. */
    @SerialName("utc_offset_seconds") val utcOffsetSeconds: Int? = null,
    val current: OpenMeteoCurrentDto,
    val hourly: OpenMeteoHourlyDto,
    val daily: OpenMeteoDailyDto
)

@Serializable
data class OpenMeteoCurrentDto(
    val time: String = "",
    @SerialName("temperature_2m") val temperature: Float = 0f,
    @SerialName("apparent_temperature") val apparentTemperature: Float = 0f,
    @SerialName("relative_humidity_2m") val humidity: Float = 0f,
    @SerialName("dew_point_2m") val dewPoint: Float = 0f,
    @SerialName("is_day") val isDay: Int = 1,
    val precipitation: Float = 0f,
    val rain: Float = 0f,
    val showers: Float = 0f,
    val snowfall: Float = 0f,
    @SerialName("weather_code") val weatherCode: Int = 3,
    @SerialName("cloud_cover") val cloudCover: Float = 50f,
    @SerialName("pressure_msl") val pressure: Float = 1013f,
    @SerialName("wind_speed_10m") val windSpeed: Float = 0f,
    @SerialName("wind_direction_10m") val windDir: Float = 0f,
    @SerialName("wind_gusts_10m") val windGusts: Float = 0f,
    val visibility: Float = 10000f,
    @SerialName("uv_index") val uvIndex: Float = 0f
)

@Serializable
data class OpenMeteoHourlyDto(
    val time: List<String> = emptyList(),
    @SerialName("temperature_2m") val temperature: List<Float> = emptyList(),
    @SerialName("precipitation_probability") val precipitationProbability: List<Int> = emptyList(),
    val precipitation: List<Float> = emptyList(),
    val rain: List<Float> = emptyList(),
    val snowfall: List<Float> = emptyList(),
    @SerialName("weather_code") val weatherCode: List<Int> = emptyList(),
    @SerialName("wind_speed_10m") val windSpeed: List<Float> = emptyList(),
    @SerialName("wind_gusts_10m") val windGusts: List<Float> = emptyList(),
    @SerialName("wind_direction_10m") val windDir: List<Float> = emptyList(),
    @SerialName("is_day") val isDay: List<Int> = emptyList(),
    @SerialName("uv_index") val uvIndex: List<Float> = emptyList(),
    @SerialName("relative_humidity_2m") val humidity: List<Float> = emptyList(),
    @SerialName("pressure_msl") val pressure: List<Float> = emptyList()
)

@Serializable
data class OpenMeteoDailyDto(
    val time: List<String> = emptyList(),
    @SerialName("weather_code") val weatherCode: List<Int> = emptyList(),
    @SerialName("temperature_2m_max") val tempMax: List<Float> = emptyList(),
    @SerialName("temperature_2m_min") val tempMin: List<Float> = emptyList(),
    @SerialName("precipitation_sum") val precipSum: List<Float> = emptyList(),
    @SerialName("precipitation_probability_max") val precipProbMax: List<Int> = emptyList(),
    @SerialName("wind_speed_10m_max") val windMax: List<Float> = emptyList(),
    @SerialName("wind_gusts_10m_max") val gustMax: List<Float> = emptyList(),
    @SerialName("uv_index_max") val uvIndexMax: List<Float> = emptyList()
)

@Serializable
data class OpenMeteoAqiDto(
    val current: OpenMeteoAqiCurrentDto? = null
)

@Serializable
data class OpenMeteoAqiCurrentDto(
    @SerialName("european_aqi") val europeanAqi: Float? = null,
    @SerialName("us_aqi") val usAqi: Float? = null,
    @SerialName("pm2_5") val pm25: Float? = null,
    val pm10: Float? = null,
    @SerialName("nitrogen_dioxide") val no2: Float? = null,
    val ozone: Float? = null
)

@Serializable
data class OpenMeteoGeocodingDto(
    val results: List<OpenMeteoGeoItemDto>? = null
)

@Serializable
data class OpenMeteoGeoItemDto(
    val id: Long,
    val name: String,
    val admin1: String? = null,
    val country: String? = null,
    val latitude: Double,
    val longitude: Double,
    val timezone: String? = null
)
