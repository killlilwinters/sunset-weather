package com.sparkweather.app

import androidx.annotation.StringRes
import com.sparkweather.app.detail.Trend
import com.sparkweather.core.data.OUT_OF_DATE
import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.DetailMetric
import com.sparkweather.core.model.DistanceUnit
import com.sparkweather.core.model.ForecastTab
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.MoonPhase
import com.sparkweather.core.model.PrecipUnit
import com.sparkweather.core.model.PressureUnit
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WindUnit
import java.time.DayOfWeek
import kotlin.math.abs

@StringRes
internal fun WeatherCondition.stringRes(): Int = when (this) {
    WeatherCondition.HEAVY_RAIN -> R.string.condition_heavy_rain
    WeatherCondition.PARTLY_CLOUDY_NIGHT -> R.string.condition_cloudy_night
    WeatherCondition.CLEAR_DAY -> R.string.condition_sunny
    WeatherCondition.SUNSET -> R.string.condition_sunset
    WeatherCondition.THUNDERSTORM -> R.string.condition_thunderstorm
    WeatherCondition.SNOW -> R.string.condition_snow
    WeatherCondition.FOG -> R.string.condition_morning_mist
    WeatherCondition.CLEAR_NIGHT -> R.string.condition_clear_night
}

@StringRes
internal fun ForecastTab.shortTitleRes(): Int = when (this) {
    ForecastTab.CONDITIONS -> R.string.tab_conditions
    ForecastTab.PRECIPITATION -> R.string.tab_precipitation
    ForecastTab.WIND -> R.string.tab_wind
}

@StringRes
internal fun ForecastTab.spokenTitleRes(): Int = when (this) {
    ForecastTab.CONDITIONS -> R.string.tab_conditions
    ForecastTab.PRECIPITATION -> R.string.tab_precipitation
    ForecastTab.WIND -> R.string.tab_wind_gusts_spoken
}

@StringRes
internal fun HourlyIconKind.spokenRes(): Int = when (this) {
    HourlyIconKind.SUN -> R.string.icon_spoken_sun
    HourlyIconKind.PARTLY_CLOUDY_NIGHT -> R.string.icon_spoken_partly_cloudy_night
    HourlyIconKind.CLOUDY -> R.string.icon_spoken_cloudy
    HourlyIconKind.LIGHT_RAIN -> R.string.icon_spoken_light_rain
    HourlyIconKind.MOD_RAIN -> R.string.icon_spoken_mod_rain
    HourlyIconKind.HEAVY_RAIN -> R.string.icon_spoken_heavy_rain
    HourlyIconKind.THUNDERSTORM -> R.string.icon_spoken_thunderstorm
    HourlyIconKind.SNOW -> R.string.icon_spoken_snow
    HourlyIconKind.FOG -> R.string.icon_spoken_fog
    HourlyIconKind.CLEAR_NIGHT -> R.string.icon_spoken_clear_night
}

@StringRes
internal fun WindUnit.labelRes(): Int = when (this) {
    WindUnit.MS -> R.string.unit_ms
    WindUnit.KMH -> R.string.unit_kmh
    WindUnit.MPH -> R.string.unit_mph
}

@StringRes
internal fun PrecipUnit.labelRes(): Int = when (this) {
    PrecipUnit.MM -> R.string.unit_mm
    PrecipUnit.INCH -> R.string.unit_in
}

@StringRes
internal fun PrecipUnit.choiceRes(): Int = when (this) {
    PrecipUnit.MM -> R.string.unit_mm_cm
    PrecipUnit.INCH -> R.string.unit_in
}

@StringRes
internal fun PrecipUnit.rateRes(): Int = when (this) {
    PrecipUnit.MM -> R.string.unit_mm_per_hour
    PrecipUnit.INCH -> R.string.unit_in_per_hour
}

@StringRes
internal fun PressureUnit.labelRes(): Int = when (this) {
    PressureUnit.HPA -> R.string.unit_hpa
    PressureUnit.MBAR -> R.string.unit_mbar
    PressureUnit.MMHG -> R.string.unit_mmhg
    PressureUnit.INHG -> R.string.unit_inhg
}

@StringRes
internal fun DistanceUnit.labelRes(): Int = when (this) {
    DistanceUnit.KM -> R.string.unit_km
    DistanceUnit.MI -> R.string.unit_mi
}

@StringRes
internal fun WeatherMapLayer.titleRes(): Int = when (this) {
    WeatherMapLayer.PRECIPITATION -> R.string.map_layer_precipitation
    WeatherMapLayer.TEMPERATURE -> R.string.map_layer_temperature
    WeatherMapLayer.AIR_QUALITY -> R.string.map_layer_air_quality
    WeatherMapLayer.WIND -> R.string.map_layer_wind
}

@StringRes
internal fun WeatherMapLayer.timelineTitleRes(): Int = when (this) {
    WeatherMapLayer.PRECIPITATION -> R.string.map_timeline_precipitation
    WeatherMapLayer.TEMPERATURE -> R.string.map_timeline_temperature
    WeatherMapLayer.WIND -> R.string.map_timeline_wind
    WeatherMapLayer.AIR_QUALITY -> R.string.map_timeline_air_quality
}

@StringRes
internal fun DetailMetric.titleRes(): Int = when (this) {
    DetailMetric.CONDITIONS -> R.string.detail_metric_conditions
    DetailMetric.UV -> R.string.detail_metric_uv
    DetailMetric.WIND -> R.string.detail_metric_wind
    DetailMetric.PRECIPITATION -> R.string.detail_metric_precipitation
    DetailMetric.HUMIDITY -> R.string.detail_metric_humidity
    DetailMetric.VISIBILITY -> R.string.detail_metric_visibility
    DetailMetric.PRESSURE -> R.string.detail_metric_pressure
    DetailMetric.AIR_QUALITY -> R.string.detail_metric_air_quality
    DetailMetric.AVERAGES -> R.string.detail_metric_averages
    DetailMetric.SUN -> R.string.detail_metric_sunrise
    DetailMetric.MOON -> R.string.detail_metric_moon
    DetailMetric.WAVES -> R.string.card_wave_height
}

@StringRes
internal fun MoonPhase.titleRes(): Int = when (this) {
    MoonPhase.NEW -> R.string.moon_phase_new
    MoonPhase.WAXING_CRESCENT -> R.string.moon_phase_waxing_crescent
    MoonPhase.FIRST_QUARTER -> R.string.moon_phase_first_quarter
    MoonPhase.WAXING_GIBBOUS -> R.string.moon_phase_waxing_gibbous
    MoonPhase.FULL -> R.string.moon_phase_full
    MoonPhase.WANING_GIBBOUS -> R.string.moon_phase_waning_gibbous
    MoonPhase.LAST_QUARTER -> R.string.moon_phase_last_quarter
    MoonPhase.WANING_CRESCENT -> R.string.moon_phase_waning_crescent
}

@StringRes
internal fun Trend.labelRes(): Int = when (this) {
    Trend.RISING -> R.string.pressure_trend_rising
    Trend.STEADY -> R.string.pressure_trend_steady
    Trend.FALLING -> R.string.pressure_trend_falling
}

@StringRes
internal fun Trend.inlineRes(): Int = when (this) {
    Trend.RISING -> R.string.pressure_trend_inline_rising
    Trend.STEADY -> R.string.pressure_trend_inline_steady
    Trend.FALLING -> R.string.pressure_trend_inline_falling
}

@StringRes
internal fun uvCategoryRes(index: Int): Int = when {
    index <= 2 -> R.string.uv_low
    index <= 5 -> R.string.uv_moderate
    index <= 7 -> R.string.uv_high
    index <= 10 -> R.string.uv_very_high
    else -> R.string.uv_extreme
}

@StringRes
internal fun aqiCategoryRes(aqi: Int, hazardousTop: Boolean = false): Int = when {
    aqi <= 20 -> R.string.aqi_good
    aqi <= 40 -> R.string.aqi_fair
    aqi <= 60 -> R.string.aqi_moderate
    aqi <= 80 -> R.string.aqi_poor
    aqi <= 100 -> R.string.aqi_very_poor
    hazardousTop -> R.string.aqi_hazardous
    else -> R.string.aqi_extremely_poor
}

@StringRes
internal fun aqiInlineRes(aqi: Int): Int = when {
    aqi <= 20 -> R.string.aqi_inline_good
    aqi <= 40 -> R.string.aqi_inline_fair
    aqi <= 60 -> R.string.aqi_inline_moderate
    aqi <= 80 -> R.string.aqi_inline_poor
    aqi <= 100 -> R.string.aqi_inline_very_poor
    else -> R.string.aqi_inline_extremely_poor
}

@StringRes
internal fun aqiMapRes(aqi: Int): Int = when {
    aqi <= 20 -> R.string.aqi_good
    aqi <= 40 -> R.string.aqi_fair
    aqi <= 60 -> R.string.aqi_moderate
    aqi <= 80 -> R.string.aqi_poor
    aqi <= 100 -> R.string.aqi_map_very_poor
    else -> R.string.aqi_map_extremely_poor
}

@StringRes
internal fun visibilityWordRes(km: Float): Int = when {
    km < 1f -> R.string.visibility_very_poor
    km < 4f -> R.string.visibility_poor
    km < 10f -> R.string.visibility_fairly_clear
    km < 20f -> R.string.visibility_clear
    else -> R.string.visibility_perfectly_clear
}

@StringRes
internal fun visibilityTitleRes(km: Float): Int = when {
    km < 1f -> R.string.visibility_title_very_poor
    km < 4f -> R.string.visibility_title_poor
    km < 10f -> R.string.visibility_title_fairly_clear
    km < 20f -> R.string.visibility_title_clear
    else -> R.string.visibility_title_perfectly_clear
}

@StringRes
internal fun beaufortRes(force: Int): Int = when (force.coerceIn(0, 12)) {
    0 -> R.string.beaufort_0
    1 -> R.string.beaufort_1
    2 -> R.string.beaufort_2
    3 -> R.string.beaufort_3
    4 -> R.string.beaufort_4
    5 -> R.string.beaufort_5
    6 -> R.string.beaufort_6
    7 -> R.string.beaufort_7
    8 -> R.string.beaufort_8
    9 -> R.string.beaufort_9
    10 -> R.string.beaufort_10
    11 -> R.string.beaufort_11
    else -> R.string.beaufort_12
}

private val CompassShortRes = intArrayOf(
    R.string.compass_short_n, R.string.compass_short_nne, R.string.compass_short_ne, R.string.compass_short_ene,
    R.string.compass_short_e, R.string.compass_short_ese, R.string.compass_short_se, R.string.compass_short_sse,
    R.string.compass_short_s, R.string.compass_short_ssw, R.string.compass_short_sw, R.string.compass_short_wsw,
    R.string.compass_short_w, R.string.compass_short_wnw, R.string.compass_short_nw, R.string.compass_short_nnw
)

private val CompassLongRes = intArrayOf(
    R.string.compass_long_n, R.string.compass_long_nne, R.string.compass_long_ne, R.string.compass_long_ene,
    R.string.compass_long_e, R.string.compass_long_ese, R.string.compass_long_se, R.string.compass_long_sse,
    R.string.compass_long_s, R.string.compass_long_ssw, R.string.compass_long_sw, R.string.compass_long_wsw,
    R.string.compass_long_w, R.string.compass_long_wnw, R.string.compass_long_nw, R.string.compass_long_nnw
)

internal fun compassIndex16(deg: Float): Int = (((deg % 360f + 360f) % 360f + 11.25f) / 22.5f).toInt() % 16

@StringRes
internal fun compassShortRes(deg: Float): Int = CompassShortRes[compassIndex16(deg)]

@StringRes
internal fun compassLongRes(deg: Float): Int = CompassLongRes[compassIndex16(deg)]

/** Maps canonical condition keys stored in cached snapshots to string resources. */
@StringRes
internal fun conditionLabelRes(canonical: String): Int? = when (canonical) {
    "Clear" -> R.string.condition_clear
    "Clear Night" -> R.string.condition_clear_night
    "Sunny" -> R.string.condition_sunny
    "Mainly Clear" -> R.string.condition_mainly_clear
    "Partly Cloudy" -> R.string.condition_partly_cloudy
    "Cloudy" -> R.string.condition_cloudy
    "Cloudy Night" -> R.string.condition_cloudy_night
    "Overcast" -> R.string.condition_overcast
    "Sunrise" -> R.string.condition_sunrise
    "Sunset" -> R.string.condition_sunset
    "Fog" -> R.string.condition_fog
    "Rime Fog" -> R.string.condition_rime_fog
    "Morning Mist" -> R.string.condition_morning_mist
    "Drizzle" -> R.string.condition_drizzle
    "Dense Drizzle" -> R.string.condition_dense_drizzle
    "Freezing Drizzle" -> R.string.condition_freezing_drizzle
    "Light Rain" -> R.string.condition_light_rain
    "Rain" -> R.string.condition_rain
    "Heavy Rain" -> R.string.condition_heavy_rain
    "Freezing Rain" -> R.string.condition_freezing_rain
    "Heavy Freezing Rain" -> R.string.condition_heavy_freezing_rain
    "Light Snow" -> R.string.condition_light_snow
    "Snow" -> R.string.condition_snow
    "Heavy Snow" -> R.string.condition_heavy_snow
    "Snow Grains" -> R.string.condition_snow_grains
    "Thunderstorm" -> R.string.condition_thunderstorm
    "Severe Storm" -> R.string.condition_severe_storm
    OUT_OF_DATE -> R.string.condition_out_of_date
    else -> null
}

/** Maps canonical Moon phase names stored in cached snapshots to string resources. */
@StringRes
internal fun moonPhaseLabelRes(canonical: String): Int? = when (canonical) {
    "New Moon" -> R.string.moon_phase_new
    "Waxing Crescent" -> R.string.moon_phase_waxing_crescent
    "First Quarter" -> R.string.moon_phase_first_quarter
    "Waxing Gibbous" -> R.string.moon_phase_waxing_gibbous
    "Full Moon" -> R.string.moon_phase_full
    "Waning Gibbous" -> R.string.moon_phase_waning_gibbous
    "Last Quarter" -> R.string.moon_phase_last_quarter
    "Waning Crescent" -> R.string.moon_phase_waning_crescent
    else -> null
}

@StringRes
internal fun pressureTrendInlineRes(canonical: String?): Int? = when (canonical) {
    "Rising" -> R.string.pressure_trend_inline_rising
    "Steady" -> R.string.pressure_trend_inline_steady
    "Falling" -> R.string.pressure_trend_inline_falling
    else -> null
}

@StringRes
internal fun precipIntensityRes(canonical: String): Int? = when (canonical) {
    "Heavy" -> R.string.precip_intensity_heavy
    "Mod." -> R.string.precip_intensity_mod
    "Light" -> R.string.precip_intensity_light
    "Chance" -> R.string.precip_intensity_chance
    "None" -> R.string.precip_intensity_none
    "Flurry" -> R.string.precip_intensity_flurry
    "Cloudy" -> R.string.precip_intensity_cloudy
    else -> null
}

private val CanonicalShortWeekdays = mapOf(
    "Mon" to DayOfWeek.MONDAY,
    "Tue" to DayOfWeek.TUESDAY,
    "Wed" to DayOfWeek.WEDNESDAY,
    "Thu" to DayOfWeek.THURSDAY,
    "Fri" to DayOfWeek.FRIDAY,
    "Sat" to DayOfWeek.SATURDAY,
    "Sun" to DayOfWeek.SUNDAY
)

internal fun AppStrings.displayCondition(canonical: String): String =
    conditionLabelRes(canonical)?.let(::get) ?: canonical

internal fun AppStrings.displayMoonPhase(canonical: String): String =
    moonPhaseLabelRes(canonical)?.let(::get) ?: canonical

internal fun AppStrings.displayPrecipIntensity(canonical: String): String =
    precipIntensityRes(canonical)?.let(::get) ?: canonical

internal fun AppStrings.displayDayShort(canonical: String): String = when {
    canonical == "Today" -> get(R.string.today_short)
    canonical in CanonicalShortWeekdays -> formatShortWeekday(CanonicalShortWeekdays.getValue(canonical), locale)
    else -> canonical
}

internal fun AppStrings.displayHourLabel(canonical: String): String =
    if (canonical == "Now") get(R.string.time_now) else canonical

internal fun AppStrings.displayLocationName(location: SavedLocation): String =
    when {
        !location.isCurrentLocation -> location.name
        location.name == "My Location" -> get(R.string.my_location)
        location.name == DefaultLocations.losAngeles.name -> get(R.string.default_city)
        else -> location.name
    }

internal fun AppStrings.spokenTemperature(temperature: String): String {
    val clean = temperature.trim()
    val negative = clean.startsWith("-") || clean.startsWith("−")
    val digits = clean.removePrefix("-").removePrefix("−").removeSuffix("°").toIntOrNull()
    if (digits != null) {
        val phrase = plural(R.plurals.spoken_temp_degrees, abs(digits), abs(digits))
        return if (negative) get(R.string.spoken_temp_minus, phrase) else phrase
    }
    return temperature
}
