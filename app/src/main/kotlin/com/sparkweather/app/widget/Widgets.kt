package com.sparkweather.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.text.format.DateFormat
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import androidx.core.net.toUri
import com.sparkweather.app.AppStrings
import com.sparkweather.app.ContextStrings
import com.sparkweather.app.MainActivity
import com.sparkweather.app.R
import com.sparkweather.app.displayLocationName
import com.sparkweather.core.data.DeviceLocationProvider
import com.sparkweather.core.data.PreferencesRepository
import com.sparkweather.core.data.SunCalcService
import com.sparkweather.core.data.WeatherCacheDatabase
import com.sparkweather.core.data.isAwayFrom
import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.model.formatTemp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import kotlin.math.roundToInt

/** Draws the placed widgets from the app's own cache. Nothing here touches the network. */
internal object Widgets {
    private const val TAG = "PixelWidgets"
    private val lock = Mutex()

    private val providers = listOf(
        SmallWidgetProvider::class.java,
        MediumWidgetProvider::class.java,
        LargeWidgetProvider::class.java
    )

    fun placedIds(context: Context): IntArray {
        val manager = AppWidgetManager.getInstance(context) ?: return IntArray(0)
        return providers.flatMap { manager.getAppWidgetIds(ComponentName(context, it)).asList() }.toIntArray()
    }

    suspend fun updateAll(context: Context) = update(context, placedIds(context))

    suspend fun update(context: Context, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        lock.withLock {
            val locations = WeatherCacheDatabase.get(app).getSavedLocations()
            val useFahrenheit = PreferencesRepository(app).preferences.first().useFahrenheit
            val renderer = WidgetRenderer(app)
            ids.forEach { id ->
                runCatching { draw(app, manager, renderer, id, locations, useFahrenheit) }
                    .onFailure { Log.w(TAG, "Widget $id not drawn", it) }
            }
        }
    }

    /** True when a placed widget's city has nothing cached, or the cache is for a place it has left. */
    suspend fun needsFetch(context: Context): Boolean {
        val locations = WeatherCacheDatabase.get(context).getSavedLocations()
        val store = WidgetStore(context)
        return placedIds(context).any { id ->
            val location = locations.firstOrNull { it.id == store.locationId(id) } ?: return@any false
            val snapshot = WeatherCacheDatabase.get(context).getSnapshot(location.id)
            snapshot == null || snapshot.location.isAwayFrom(location)
        }
    }

    private suspend fun draw(
        context: Context,
        manager: AppWidgetManager,
        renderer: WidgetRenderer,
        id: Int,
        locations: List<SavedLocation>,
        useFahrenheit: Boolean
    ) {
        val strings = ContextStrings(context)
        val cityId = WidgetStore(context).locationId(id)
        val location = locations.firstOrNull { it.id == cityId }
        val content = content(context, cityId, location, strings)
        val click = if (location == null) configureIntent(context, id) else openAppIntent(context, id, location.id)
        val description = describe(content, useFahrenheit, strings)
        val density = context.resources.displayMetrics.density
        val cellPx = density.roundToInt().coerceAtLeast(2)

        val views = sizes(manager.getAppWidgetOptions(id)).associateWith { size ->
            val width = (size.width * density).roundToInt()
            val height = (size.height * density).roundToInt()
            val image = renderer.encode(content, width, height, cellPx, useFahrenheit)
            Log.i(TAG, "Widget $id ${width}x$height px, payload ${image.size} bytes")
            RemoteViews(context.packageName, R.layout.widget_frame).apply {
                setImageViewIcon(R.id.widget_image, Icon.createWithData(image, 0, image.size))
                setContentDescription(R.id.widget_image, description)
                setOnClickPendingIntent(R.id.widget_root, click)
            }
        }
        manager.updateAppWidget(id, views.values.singleOrNull() ?: RemoteViews(views))
    }

    /** The sizes the launcher reports in dp: usually one for portrait and one for landscape. */
    private fun sizes(options: Bundle): List<SizeF> {
        val reported = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
            .orEmpty()
            .filter { it.width >= 40f && it.height >= 40f }
            .distinct()
        if (reported.isNotEmpty()) return reported.take(4)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        return listOf(SizeF(if (width > 0) width.toFloat() else 160f, if (height > 0) height.toFloat() else 160f))
    }

    private suspend fun content(
        context: Context,
        cityId: String?,
        location: SavedLocation?,
        strings: AppStrings
    ): WidgetContent {
        if (cityId == null) {
            return WidgetContent.Message(strings.get(R.string.widget_app_name), strings.get(R.string.widget_choose_city))
        }
        if (location == null) {
            return WidgetContent.Message(strings.get(R.string.widget_city_removed), strings.get(R.string.widget_choose_another))
        }

        val permitted = DeviceLocationProvider(context).hasLocationPermission()
        // Without permission the seeded entry was never located, so it is not where the user is.
        val neverLocated = location.latitude == DefaultLocations.losAngeles.latitude &&
            location.longitude == DefaultLocations.losAngeles.longitude
        if (location.isCurrentLocation && !permitted && neverLocated) {
            return WidgetContent.Message(
                strings.get(R.string.widget_location_off),
                strings.get(R.string.widget_location_off_detail)
            )
        }
        val snapshot = WeatherCacheDatabase.get(context).getSnapshot(location.id)
            ?: return WidgetContent.Message(strings.displayLocationName(location), strings.get(R.string.widget_no_data_detail))

        val now = System.currentTimeMillis()
        val sun = SunCalcService().compute(
            snapshot.location.latitude,
            snapshot.location.longitude,
            snapshot.location.timezoneId
        )
        return WidgetContent.Weather(
            city = strings.displayLocationName(snapshot.location),
            forecast = widgetForecast(
                snapshot,
                now,
                sun.solarElevationDeg,
                ZoneId.systemDefault(),
                strings,
                sun.solarAzimuthDeg,
                is24Hour = DateFormat.is24HourFormat(context)
            ),
            note = if (location.isCurrentLocation && !permitted) strings.get(R.string.widget_location_off) else null
        )
    }

    private fun describe(content: WidgetContent, useF: Boolean, strings: AppStrings): String = when (content) {
        is WidgetContent.Message -> "${content.title}. ${content.detail}"
        is WidgetContent.Weather -> buildString {
            val forecast = content.forecast
            val unknown = strings.get(R.string.unknown)
            fun temp(value: Int?) = value?.let { formatTemp(it, useF) } ?: unknown
            append(
                strings.get(
                    R.string.widget_cd_summary,
                    content.city,
                    temp(forecast.tempC),
                    forecast.conditionLabel,
                    temp(forecast.highC),
                    temp(forecast.lowC)
                )
            )
            content.note?.let { append(" $it.") }
            forecast.waveHeightM?.let { height ->
                val value = com.sparkweather.app.detail.WaveFormat(strings.locale).height(height)
                append(' ').append(strings.get(R.string.card_wave_height)).append(' ').append(value)
            }
            forecast.updatedLabel?.let { append(" $it.") }
            if (forecast.hours.size > 1) {
                val hoursList = forecast.hours.drop(1).take(5).joinToString { "${it.label} ${temp(it.tempC)}" }
                append(" ")
                append(strings.get(R.string.widget_cd_next_hours, hoursList))
            }
            if (forecast.days.size > 1) {
                val daysList = forecast.days.drop(1).take(5).joinToString {
                    strings.get(R.string.widget_cd_day_range, it.label, temp(it.lowC), temp(it.highC))
                }
                append(" ")
                append(strings.get(R.string.widget_cd_next_days, daysList))
            }
        }
    }

    private fun openAppIntent(context: Context, widgetId: Int, locationId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData("sparkweather://widget/$widgetId".toUri())
            .putExtra(MainActivity.EXTRA_LOCATION_ID, locationId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, widgetId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun configureIntent(context: Context, widgetId: Int): PendingIntent {
        val intent = Intent(context, WidgetConfigActivity::class.java)
            .setData("sparkweather://widget/$widgetId/city".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(context, widgetId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
