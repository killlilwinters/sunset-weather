package com.sparkweather.app.detail

import androidx.compose.foundation.layout.fillMaxWidth
import com.sparkweather.app.map.MapOrigin
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.app.map.WeatherMapCard
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sparkweather.app.AppStrings
import com.sparkweather.app.R
import com.sparkweather.app.shortDate
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.app.titleRes
import com.sparkweather.core.data.PreferencesRepository
import com.sparkweather.core.data.SunDetailsCalculator
import com.sparkweather.core.model.AppPreferences
import com.sparkweather.core.model.DetailMetric
import com.sparkweather.core.model.DetailRequest
import com.sparkweather.core.model.SunDetails
import com.sparkweather.core.model.WeatherSnapshot
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Opening a sheet downloads anything older than 30 minutes, so data older than this once the load is
 * over is a saved copy, and gets labelled with when it was fetched.
 */
private const val STALE_AFTER_MS = 35 * 60 * 1000L

@Composable
internal fun MetricDetailSheet(
    request: DetailRequest,
    snapshot: WeatherSnapshot,
    store: DetailStore,
    prefs: AppPreferences,
    prefsRepository: PreferencesRepository,
    onOpenWindMap: (MapOrigin) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val strings = rememberAppStrings()
    val scope = rememberCoroutineScope()
    val location = snapshot.location
    var metric by remember { mutableStateOf(request.metric) }
    val units = remember(prefs, strings) { prefs.unitFormat(strings) }
    val is24Hour = remember { DateFormat.is24HourFormat(context) }
    val zone = remember(location.timezoneId) {
        runCatching { ZoneId.of(location.timezoneId) }.getOrDefault(ZoneId.systemDefault())
    }
    // Moves the "now" marker and the figures for the present hour once a minute
    val nowSec by produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            value = System.currentTimeMillis() / 1000
        }
    }

    var attempt by remember { mutableIntStateOf(0) }
    if (metric != DetailMetric.WAVES) {
        LaunchedEffect(location, attempt) { store.requestForecast(location) }
    }
    if (metric == DetailMetric.AVERAGES) {
        LaunchedEffect(location, attempt) { store.requestClimate(location) }
    }

    val scroll = rememberScrollState()
    val contentLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val menus = remember { MenuHost() }
    val glass = remember(contentLayer, prefs.pixelSizePx, prefs.tintAmount) {
        SheetGlass(contentLayer, { origin }, prefs.pixelSizePx, prefs.tintAmount)
    }
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val pickers = remember(units, prefs.usesSystemTemperature, prefsRepository) {
        UnitPickers(units, prefs.usesSystemTemperature, prefsRepository, scope)
    }

    // Worked out on the device; a fraction of a second, as it walks the year
    val today = Instant.ofEpochSecond(nowSec).atZone(zone).toLocalDate()
    val sun by produceState<SunDetails?>(null, location, today, metric) {
        if (metric == DetailMetric.SUN) value = SunDetailsCalculator().load(location)
    }
    val isSunUp = sun?.isUpAt(nowSec) == true

    val forecast = store.forecast(location)
    val readings = if (metric == DetailMetric.WAVES) {
        remember(snapshot.waves, location, today) {
            snapshot.waves?.detailDays(location.id, zone, today)
        }
    } else forecast.value
    val sheetContext = readings?.takeIf { it.days.isNotEmpty() }?.let { data ->
        remember(data, snapshot, units, zone, is24Hour, nowSec, pickers) {
            SheetContext(data, snapshot, units, zone, is24Hour, nowSec, pickers, menus)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Kept as a layer for the header and menus to blur and refract
                .drawWithContent {
                    contentLayer.record {
                        drawRect(DetailColors.Sheet)
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(contentLayer)
                }
                .verticalScroll(scroll)
                .padding(top = DetailHeaderHeight, bottom = navBar + 28.dp)
        ) {
            val retry: () -> Unit = { attempt++ }
            when (metric) {
                DetailMetric.WAVES -> if (sheetContext == null) {
                    Footnote(stringResource(R.string.hourly_empty))
                } else {
                    HourlyScreen(sheetContext, metric, request.dayOffset, windMap = {}, onMetric = {})
                }
                DetailMetric.SUN -> {
                    val summaries = remember(units, zone, is24Hour) { DetailSummaries(units, zone, is24Hour) }
                    sun?.let { SunScreen(it, summaries, is24Hour, nowSec) } ?: LoadingSkeleton()
                }

                DetailMetric.AVERAGES -> {
                    val climate = store.climate(location)
                    val normals = climate.value
                    when {
                        normals != null -> {
                            if (climate.failed) {
                                StaleBanner(
                                    stringResource(R.string.detail_climate_stale, stringResource(loadErrorRes(climate.error))),
                                    climate.isLoading,
                                    retry
                                )
                            }
                            val summaries = remember(units, zone, is24Hour) {
                                DetailSummaries(units, zone, is24Hour)
                            }
                            // Today's forecast high, or the live snapshot's, never sample data
                            val todayHigh = sheetContext?.data?.day(0)?.high()
                                ?: snapshot.current.highC?.toFloat()?.takeIf { snapshot.fetchedAtEpochMs > 0L }
                            AveragesScreen(
                                normals = normals,
                                ctx = sheetContext,
                                units = units,
                                summaries = summaries,
                                todayHighC = todayHigh,
                                menus = menus,
                                pickers = pickers
                            )
                        }
                        climate.failed -> LoadFailed(
                            stringResource(R.string.detail_climate_failed_title),
                            stringResource(loadErrorRes(climate.error)),
                            retry
                        )
                        else -> LoadingSkeleton(stringResource(R.string.detail_climate_loading))
                    }
                }

                else -> when {
                    sheetContext != null -> {
                        val data = sheetContext.data
                        val old = nowSec * 1000 - data.fetchedAtEpochMs > STALE_AFTER_MS
                        if (forecast.failed || (old && !forecast.isLoading)) {
                            StaleBanner(
                                staleMessage(data.fetchedAtEpochMs, forecast.failed, zone, is24Hour, strings),
                                forecast.isLoading,
                                retry
                            )
                        }
                        HourlyScreen(
                            ctx = sheetContext,
                            metric = metric,
                            initialDayOffset = request.dayOffset,
                            windMap = {
                                WeatherMapCard(
                                    location = location,
                                    layer = WeatherMapLayer.WIND,
                                    prefs = prefs,
                                    snapshot = snapshot,
                                    onClick = onOpenWindMap,
                                    modifier = Modifier.fillMaxWidth().height(200.dp)
                                )
                            }
                        ) { metric = it }
                    }
                    // Not having started yet counts as loading
                    forecast.failed || (!forecast.isLoading && forecast.value != null) -> LoadFailed(
                        stringResource(R.string.detail_forecast_failed_title),
                        stringResource(loadErrorRes(forecast.error)),
                        retry
                    )
                    else -> LoadingSkeleton()
                }
            }
            DataCredit()
        }
        DetailHeader(
            icon = if (isSunUp) "sunset" else metric.icon,
            title = stringResource(if (isSunUp) R.string.detail_metric_sunset else metric.titleRes()),
            glass = glass,
            scrolled = { scroll.value },
            onClose = onDismiss
        )
        GlassMenus(menus, glass)
    }
}

private fun staleMessage(
    fetchedAtMs: Long,
    failed: Boolean,
    zone: ZoneId,
    is24Hour: Boolean,
    strings: AppStrings
): String {
    val fetched = Instant.ofEpochMilli(fetchedAtMs).atZone(zone)
    val isToday = fetched.toLocalDate() == Instant.now().atZone(zone).toLocalDate()
    val timePattern = if (is24Hour) "HH:mm" else "h:mm a"
    val time = fetched.format(DateTimeFormatter.ofPattern(timePattern, Locale.US))
    val saved = if (isToday) time else "${strings.shortDate(fetched.toLocalDate())}, $time"
    return strings.get(if (failed) R.string.detail_stale_failed else R.string.detail_stale_saved, saved)
}
