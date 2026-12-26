package com.sparkweather.app

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sparkweather.app.detail.DetailStore
import com.sparkweather.app.detail.unitFormat
import com.sparkweather.app.map.MapMorph
import com.sparkweather.app.map.MapOrigin
import com.sparkweather.app.map.PinSpace
import com.sparkweather.app.map.PrecipitationMapCard
import com.sparkweather.app.map.WindMapCard
import com.sparkweather.app.map.fadesBehindMap
import com.sparkweather.core.model.AppPreferences
import com.sparkweather.core.model.DetailMetric
import com.sparkweather.core.model.DetailRequest
import com.sparkweather.core.model.ForecastTab
import com.sparkweather.core.model.SampleWeatherData
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.shaders.CardPinLine
import com.sparkweather.core.shaders.LocalCardPinLine

/** The iPhone's margin beside the cards, and the gap between them. */
private val CardSide = 20.dp
internal val CardGap = 10.dp

/**
 * One city in the pager: the header and all its cards. Everything it is given stays the same while
 * pages are swiped, so a moving page is never recomposed.
 */
@Composable
internal fun CityPage(
    assembly: PageAssembly,
    location: SavedLocation,
    mapPins: List<PinSpace>,
    snapshot: WeatherSnapshot,
    demoOverride: WeatherCondition?,
    prefs: AppPreferences,
    forecastTab: ForecastTab,
    detailStore: DetailStore,
    mapMorph: MapMorph,
    statusBar: Dp,
    navigationBar: Dp,
    note: String?,
    /** Null where nothing stretches. Drawn around the whole pager, not here. */
    overscroll: OverscrollEffect?,
    onSelectTab: (ForecastTab) -> Unit,
    onOpenDetail: (DetailRequest) -> Unit,
    onOpenMap: (MapOrigin, WeatherMapLayer) -> Unit
) {
    val hours = remember(demoOverride, snapshot) { demoOverride?.let { SampleWeatherData.hourlyFor(it) } ?: snapshot.hourly }
    val days = remember(demoOverride, snapshot) { demoOverride?.let { SampleWeatherData.dailyFor(it) } ?: snapshot.daily }
    val sunEvents = remember(demoOverride, snapshot) { if (demoOverride == null) snapshot.sunEvents else emptyList() }
    val strings = rememberAppStrings()
    val units = remember(prefs, strings) { prefs.unitFormat(strings) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val scroll = rememberScrollState()
    val pinLine = remember(scroll) { CardPinLine { scroll.value } }

    val hasWeather = demoOverride != null || snapshot.isLive
    val parts = assembly.parts(isScrolled = { scroll.value > 0 })
        .coerceAtMost(if (hasWeather) CityPagePart.COUNT else CityPagePart.HOURS)
    // A page that was left scrolled down must not lose its place while it is still too short for it
    val room = if (parts >= CityPagePart.COUNT) {
        Modifier
    } else {
        val restored = remember(scroll) { Snapshot.withoutReadObservation { scroll.value } }
        Modifier.heightIn(min = with(LocalDensity.current) { (restored + windowHeight).toDp() })
    }

    CompositionLocalProvider(LocalCardPinLine provides pinLine) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(state = scroll, overscrollEffect = overscroll)
                .then(room)
                .onPlaced { pinLine.content = it }
                .padding(top = statusBar + 18.dp, bottom = Dock.cover(navigationBar), start = CardSide, end = CardSide),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (parts > CityPagePart.HEADER) {
                CollapsingWeatherHeader(
                    snapshot = snapshot,
                    demoOverride = demoOverride,
                    missing = note.takeIf { !hasWeather },
                    useFahrenheit = prefs.useFahrenheit,
                    scrollState = scroll,
                    pinLine = pinLine,
                    placement = remember(windowHeight, statusBar, navigationBar) {
                        HeaderPlacement(
                            windowHeightPx = windowHeight,
                            columnTop = statusBar + 18.dp,
                            pinnedTop = statusBar + 6.dp,
                            bottomCover = Dock.cover(navigationBar),
                            skyTop = statusBar
                        )
                    }
                )
            }

            // All but the header makes way for the map
            Column(modifier = Modifier.fadesBehindMap(mapMorph), horizontalAlignment = Alignment.CenterHorizontally) {
                if (parts > CityPagePart.HOURS) {
                    HourlyForecastCard(
                        selectedTab = forecastTab,
                        onSelectTab = onSelectTab,
                        onOpenDetail = { onOpenDetail(DetailRequest(forecastTab.detailMetric)) },
                        hours = hours,
                        sunEvents = sunEvents,
                        timezoneId = snapshot.location.timezoneId,
                        useFahrenheit = prefs.useFahrenheit,
                        windUnit = prefs.windUnit,
                        isWhole = parts > CityPagePart.MORE_HOURS
                    )
                }
                if (parts > CityPagePart.DAYS) {
                    Spacer(modifier = Modifier.height(CardGap))
                    TenDayForecastCard(
                        selectedTab = forecastTab,
                        onOpenDay = { onOpenDetail(DetailRequest(forecastTab.detailMetric, it)) },
                        items = days,
                        nowC = demoOverride?.defaultTempC ?: snapshot.current.tempC,
                        timezoneId = snapshot.location.timezoneId,
                        useFahrenheit = prefs.useFahrenheit,
                        windUnit = prefs.windUnit,
                        units = units,
                        isWhole = parts > CityPagePart.MORE_DAYS
                    )
                }
                if (parts > CityPagePart.MAP) {
                    Spacer(modifier = Modifier.height(CardGap))
                    if (forecastTab == ForecastTab.WIND) {
                        WindMapCard(location, prefs, snapshot) { onOpenMap(it, WeatherMapLayer.WIND) }
                    } else {
                        PrecipitationMapCard(
                            location = location,
                            pins = mapPins,
                            prefs = prefs,
                            snapshot = snapshot,
                            morph = mapMorph,
                            onOpen = { onOpenMap(it, WeatherMapLayer.PRECIPITATION) }
                        )
                    }
                }
                if (parts > CityPagePart.WAVES && demoOverride == null) {
                    snapshot.waves?.takeIf { it.metres.isNotEmpty() }?.let { waves ->
                        WaveHeightCard(waves) { onOpenDetail(DetailRequest(DetailMetric.WAVES)) }
                    }
                }
                if (parts > CityPagePart.METRICS) {
                    Spacer(modifier = Modifier.height(CardGap))
                    WeatherBentoGrid(
                        metrics = snapshot.current,
                        astronomy = snapshot.astronomy,
                        airQuality = snapshot.airQuality,
                        daily = snapshot.daily,
                        sunEvents = snapshot.sunEvents,
                        timezoneId = snapshot.location.timezoneId,
                        windUnit = prefs.windUnit,
                        units = units,
                        normals = detailStore.todaysNormals(snapshot.location),
                        normalsLoading = detailStore.isLoadingClimate(snapshot.location),
                        onAveragesShown = { detailStore.requestClimate(snapshot.location) },
                        averagesKey = remember(snapshot) { snapshot.location to snapshot.fetchedAtEpochMs },
                        todayHighC = snapshot.current.highC?.toFloat()?.takeIf { snapshot.fetchedAtEpochMs > 0L },
                        isSouthernHemisphere = location.latitude < 0.0,
                        rows = parts - CityPagePart.METRICS,
                        onOpenDetail = { onOpenDetail(DetailRequest(it)) }
                    )
                }
                if (parts > CityPagePart.FOOTER) {
                    Spacer(modifier = Modifier.height(12.dp))
                    ReportIssueCard()
                    Spacer(modifier = Modifier.height(20.dp))
                    OpenInMapsRow(location)
                    Spacer(modifier = Modifier.height(20.dp))
                    DataCredits(note = note)
                }
            }
        }
    }
}

private val ForecastTab.detailMetric: DetailMetric
    get() = when (this) {
        ForecastTab.CONDITIONS -> DetailMetric.CONDITIONS
        ForecastTab.PRECIPITATION -> DetailMetric.PRECIPITATION
        ForecastTab.WIND -> DetailMetric.WIND
    }
