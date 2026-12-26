package com.sparkweather.app

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkweather.app.detail.UnitFormat
import com.sparkweather.app.detail.DetailStore
import com.sparkweather.app.detail.WeatherDetailHost
import com.sparkweather.app.detail.AppSettingsSheet
import com.sparkweather.app.detail.UnitsSheet
import com.sparkweather.app.detail.drawnAboveSheet
import com.sparkweather.app.map.MapOrigin
import com.sparkweather.app.map.WeatherMapHost
import com.sparkweather.app.map.pinSpaces
import com.sparkweather.app.map.rememberMapMorph
import com.sparkweather.app.widget.WidgetSync
import com.sparkweather.core.data.PreferencesRepository
import com.sparkweather.core.data.REFRESH_AGE_MS
import com.sparkweather.core.data.RefreshGate
import com.sparkweather.core.data.WeatherRepository
import com.sparkweather.core.data.isAwayFrom
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelTinyIcon
import com.sparkweather.core.designsystem.PixelWeatherIcon
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.core.designsystem.PixelWeatherTheme
import com.sparkweather.core.model.AppPreferences
import com.sparkweather.core.model.DailyForecastItem
import com.sparkweather.core.model.DefaultLocations
import com.sparkweather.core.model.DetailRequest
import com.sparkweather.core.model.ForecastTab
import com.sparkweather.core.model.HourlyForecastItem
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.TypographyMode
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.data.shortAirportName
import com.sparkweather.core.model.LocationList
import com.sparkweather.core.model.PixelScale
import com.sparkweather.core.model.WindUnit
import com.sparkweather.core.model.formatTemp
import com.sparkweather.core.shaders.HoistedBackdropHost
import com.sparkweather.core.shaders.LightningControl
import com.sparkweather.core.shaders.GlassTouchState
import com.sparkweather.core.shaders.PixelLiquidGlassControl
import com.sparkweather.core.shaders.PixelLiquidGlassPanel
import com.sparkweather.core.shaders.PixelLiquidGlassSlider
import com.sparkweather.core.shaders.RecordedBackdropProvider
import com.sparkweather.core.shaders.ScreenGravity
import com.sparkweather.core.shaders.rememberScreenGravity
import com.sparkweather.core.shaders.recordBackdropOnce
import com.sparkweather.core.shaders.rememberSceneStretch
import com.sparkweather.core.shaders.stretchesPages
import com.sparkweather.core.shaders.trackGlassTouch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.rememberGraphicsLayer
import com.sparkweather.core.shaders.LocalAccessibilityStyle
import com.sparkweather.core.shaders.LocalHdrLight
import com.sparkweather.core.shaders.PinnedCardColumn
import com.sparkweather.core.shaders.PixelLiquidGlassCard
import com.sparkweather.core.shaders.FreezableGlassCircleButton
import com.sparkweather.core.shaders.PixelLiquidGlassSegmentedPill
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
internal fun Phase1ShowcaseScreen(
    start: StartState,
    launchCityId: String? = null,
    onLaunchCityShown: () -> Unit = {}
) {
    val context = LocalContext.current
    val strings = rememberAppStrings()
    val scope = rememberCoroutineScope()
    val repository = remember(context) { WeatherRepository(context.applicationContext) }
    val prefsRepo = remember(context) { PreferencesRepository(context.applicationContext) }
    val prefs by prefsRepo.preferences.collectAsState(initial = start.prefs)
    ObeyVibrations(prefs.vibrations)

    var savedLocations by remember { mutableStateOf(start.locations) }
    // Fetched forecasts go in; what comes out reads them for the present, see [PresentSnapshots]
    val forecasts = remember { PresentSnapshots(start.snapshots) }
    val snapshotsById = forecasts.shown
    val mapPins by remember(savedLocations, snapshotsById) {
        derivedStateOf { pinSpaces(savedLocations, snapshotsById) }
    }
    var demoOverride by remember { mutableStateOf<WeatherCondition?>(null) }
    // From the lab, for the ice on the glass only: no figure on screen is made up from it
    var labCold by remember { mutableStateOf<LabCold?>(null) }
    var forecastTab by remember { mutableStateOf(ForecastTab.CONDITIONS) }
    var showTuningDrawer by remember { mutableStateOf(false) }
    val gravity = rememberScreenGravity()
    var labPose by remember { mutableStateOf<ScreenGravity.Pose?>(null) }
    var showUnits by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var openDetail by remember { mutableStateOf<DetailRequest?>(null) }
    var showMap by remember { mutableStateOf(false) }
    val mapMorph = rememberMapMorph()
    val dockMapOrigin = remember { MapOrigin(30.dp) }
    var detailCovering by remember { mutableStateOf(false) }
    val detailStore = remember(context) { DetailStore.get(context) }
    var mapLayer by remember { mutableStateOf<WeatherMapLayer?>(null) }
    var mapCovering by remember { mutableStateOf(false) }
    // Requests that are out
    var refreshing by remember { mutableIntStateOf(0) }
    val isRefreshing = refreshing > 0
    val gate = RefreshGate.ofThisRun
    val statusNotes = remember {
        mutableStateMapOf<String, String>().apply {
            snapshotsById.values.filter { it.isLive }.forEach {
                put(it.location.id, context.getString(R.string.status_cached_at, formatEpochTime(it.fetchedAtEpochMs)))
            }
        }
    }

    val transitionState = rememberWeatherTransitionState(DefaultLocations.MY_LOCATION_ID)
    val pagerState = rememberPagerState(
        initialPage = start.pageOf(launchCityId),
        pageCount = { savedLocations.size.coerceAtLeast(1) }
    )
    val assemblies = rememberPageAssemblies(pagerState)
    ReadForecastsForNow(forecasts, pagerState, repository::withSkyOfNow)

    /** Where "My Location" is now. Asks Android only, never Open-Meteo. */
    suspend fun locate(location: SavedLocation): SavedLocation {
        if (!repository.locationProvider.hasLocationPermission()) return location
        val found = repository.refreshCurrentGpsLocation() ?: return location
        if (found.id != location.id) return found
        val isMoved = found.isAwayFrom(location)
        if (isMoved) gate.moved(found.id)
        // A step within the same place is not worth composing the screen again for
        if (isMoved || found.name != location.name) {
            pagerState.awaitRest()
            savedLocations = savedLocations.map { if (it.id == found.id) found else it }
        }
        return found
    }

    suspend fun fetch(place: SavedLocation) {
        gate.started(place.id)
        refreshing++
        try {
            val result = repository.refresh(place)
            result.onSuccess { gate.succeeded(place.id) }
                .onFailure { gate.failed(place.id, it, System.currentTimeMillis()) }
            pagerState.awaitRest()
            result.onSuccess { liveSnap ->
                // An airport arrives without a time zone; the forecast is what knows it
                val zone = liveSnap.location.timezoneId
                if (savedLocations.any { it.id == place.id && it.timezoneId != zone }) {
                    savedLocations = savedLocations.map { if (it.id == place.id) it.copy(timezoneId = zone) else it }
                }
                forecasts[liveSnap.location.id] = liveSnap
                statusNotes[liveSnap.location.id] = context.getString(
                    R.string.status_live_at,
                    formatEpochTime(liveSnap.fetchedAtEpochMs)
                )
            }.onFailure {
                val existing = snapshotsById[place.id]
                statusNotes[place.id] = if (existing?.isLive == true) {
                    context.getString(R.string.status_cached_offline)
                } else {
                    context.getString(R.string.no_weather_data)
                }
            }
        } finally {
            gate.ended(place.id)
            refreshing--
        }
    }

    suspend fun refreshLocation(location: SavedLocation, checkGpsIfPermitted: Boolean = false) {
        fetch(if (checkGpsIfPermitted && location.isCurrentLocation) locate(location) else location)
    }

    /** The visible city first, then the others side by side. */
    suspend fun visibleFirst(refresh: suspend (SavedLocation) -> Unit) {
        val cities = savedLocations
        val visible = cities.getOrNull(pagerState.currentPage.coerceIn(0, cities.lastIndex.coerceAtLeast(0)))
        if (visible != null) refresh(visible)
        coroutineScope {
            cities.filter { it.id != visible?.id }.forEach { launch { refresh(it) } }
        }
    }

    /** What the user asks for always goes out, however young the forecasts and whatever failed. */
    suspend fun refreshAllLocations(checkGps: Boolean) {
        visibleFirst { refreshLocation(it, checkGpsIfPermitted = checkGps) }
    }

    fun millisUntilRefresh(city: SavedLocation): Long =
        gate.millisUntilRefresh(city, forecasts.fetched(city.id), System.currentTimeMillis())

    /** Asks only for what has aged, see [RefreshGate]. Returns how long until the next one does. */
    suspend fun refreshAged(isArrival: Boolean): Long {
        pagerState.awaitRest()
        visibleFirst { city ->
            // The widgets may have fetched it since
            repository.loadNewer(city, forecasts.fetched(city.id)?.fetchedAtEpochMs ?: 0L)?.let {
                pagerState.awaitRest()
                forecasts[city.id] = it
            }
            val place = if (city.isCurrentLocation && (isArrival || millisUntilRefresh(city) <= 0L)) {
                locate(city)
            } else {
                city
            }
            if (millisUntilRefresh(place) <= 0L) {
                fetch(place)
            } else if (!gate.isAsking(place.id) && forecasts.fetched(place.id)?.isLive != true) {
                // Held back after a failure: nothing is on its way
                statusNotes[place.id] = context.getString(R.string.no_weather_data)
            }
        }
        return savedLocations.minOfOrNull { millisUntilRefresh(it) } ?: REFRESH_AGE_MS
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        scope.launch {
            val first = savedLocations.firstOrNull() ?: return@launch
            refreshLocation(first, checkGpsIfPermitted = granted)
        }
    }

    KeepForecastsFresh { refreshAged(it) }

    LaunchedEffect(launchCityId) {
        val id = launchCityId ?: return@LaunchedEffect
        val index = savedLocations.indexOfFirst { it.id == id }
        if (index >= 0) {
            openDetail = null
            showMap = false
            showTuningDrawer = false
            showUnits = false
            showSettings = false
            pagerState.scrollToPage(index)
            if (transitionState.isShowingLocations) transitionState.openFromCard(id)
        }
        onLaunchCityShown()
    }

    WidgetSync(prefs = prefs, locations = savedLocations, snapshots = snapshotsById)

    // PagerSky and frost follow the gesture independently. Don't invalidate the whole screen
    // (including the map and location layers) every time the finger crosses the midpoint.
    val safePage = pagerState.settledPage.coerceIn(0, savedLocations.lastIndex.coerceAtLeast(0))
    val activeLocation = savedLocations.getOrNull(safePage) ?: DefaultLocations.losAngeles
    val activeSnapshot = snapshotsById[activeLocation.id] ?: remember(activeLocation) { repository.clearSky(activeLocation) }

    val scene = remember(demoOverride, activeSnapshot) {
        demoOverride?.toSceneState(moonPhase = activeSnapshot.astronomy.moonPhase)
            ?: activeSnapshot.toSceneState()
    }

    val accessibility = accessibilityStyle(prefs, rememberAnimatorDurationScale())

    // The weather of every page, for the sky between two cities. Asked on the sky's ticks, not here:
    // the pager's position in composition would compose the whole screen on every frame of a swipe.
    val pageScenes = remember { PageScenes() }
    val scrub = rememberPageScrub(pagerState, isCalm = accessibility.reduceMotion)
    val pagerSky = remember(pagerState, scrub) {
        PagerSky(
            pager = pagerState,
            sceneOf = { page ->
                val city = savedLocations.getOrNull(page) ?: savedLocations.lastOrNull() ?: DefaultLocations.losAngeles
                val forecast = snapshotsById[city.id]
                val override = demoOverride
                pageScenes.find(page, forecast ?: city, override) ?: pageScenes.put(
                    page, forecast ?: city, override,
                    (forecast ?: repository.clearSky(city)).let {
                        override?.toSceneState(moonPhase = it.astronomy.moonPhase) ?: it.toSceneState()
                    }
                )
            },
            cityOf = { page -> savedLocations.getOrNull(page)?.id },
            target = { scrub.target }
        )
    }

    WeatherBackHandler(
        transitionState = transitionState,
        isDrawerOpen = { showTuningDrawer },
        onCloseDrawer = { showTuningDrawer = false },
        onOpenDetail = {
            scope.launch { transitionState.openFromCard(activeLocation.id) }
        }
    )

    val statusBarPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    SideEffect { transitionState.reduceMotion = accessibility.reduceMotion }
    val frost = rememberCityFrost(
        isEnabled = prefs.frozenGlass,
        pager = pagerState,
        fades = accessibility.reduceMotion,
        isHidden = { !transitionState.showDetailLayer || detailCovering || mapCovering },
        target = { scrub.target }
    ) { page ->
        val city = savedLocations.getOrNull(page)
        val cityId = city?.id.orEmpty()
        val testC = labCold?.takeIf { it.cityId == cityId }?.tempC ?: demoOverride?.defaultTempC?.toFloat()
        if (testC != null) CityCold(ThawedGlass.inLab(cityId), testC)
        else CityCold(cityId, snapshotsById[cityId]?.frostTemperatureC())
    }
    // A bolt is felt only on a city's own screen at rest: not under a sheet or the map, in the list,
    // between two cities, or while the window is behind something
    val thunder = rememberThunderHaptics()
    val isInFront by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    val lightning = remember(pagerState, thunder) {
        LightningControl().apply {
            mayBeFelt = {
                isInFront && openDetail == null && !showMap && !showUnits && !showSettings &&
                    transitionState.showDetailLayer && !pagerState.isScrollInProgress
            }
            onStroke = thunder::play
        }
    }
    val listScene = remember(demoOverride) {
        { city: SavedLocation, forecast: WeatherSnapshot? ->
            (forecast ?: repository.clearSky(city)).let {
                demoOverride?.toSceneState(moonPhase = it.astronomy.moonPhase) ?: it.toSceneState()
            }
        }
    }
    val isListShown = transitionState.isShowingLocations
    val hdrLight = rememberHdrLight(
        isEnabled = prefs.hdrEnabled,
        intensity = prefs.hdrIntensity,
        skyRoom = if (isListShown) {
            // The brightest city of the list; its card may be further down
            remember(savedLocations, snapshotsById.toMap(), listScene) {
                savedLocations.maxOfOrNull { desiredHeadroom(listScene(it, snapshotsById[it.id])) } ?: 1f
            }
        } else {
            desiredHeadroom(scene)
        },
        shownSky = when {
            detailCovering || mapCovering -> ShownSky.NONE
            isListShown -> ShownSky.LIST
            else -> ShownSky.CITY
        }
    )

    val appLayer = key(hdrLight.layerEpoch) { rememberGraphicsLayer() }
    // A texture: every piece of glass in the drawer samples it without replaying the app below
    remember(appLayer) { appLayer.compositingStrategy = CompositingStrategy.Offscreen }

    PixelWeatherTheme(typographyMode = prefs.typographyMode, increaseContrast = accessibility.increaseContrast) {
        // Android's stretch at the ends of whatever scrolls, sheets and menus included
        val overscroll = LocalOverscrollFactory.current.takeUnless { accessibility.reduceMotion }
        CompositionLocalProvider(
            LocalAccessibilityStyle provides accessibility,
            LocalHdrLight provides hdrLight,
            LocalOverscrollFactory provides overscroll
        ) {
        Box(modifier = Modifier.fillMaxSize()) {
            WeatherMorphHost(
                // Not drawn at all behind an open map and only above an open sheet, where it stands
                // still, so the sky and rain cost no GPU time
                modifier = Modifier
                    // Not taken away: the layers of a whole page made anew are a late frame as the map closes
                    .graphicsLayer { alpha = if (mapCovering) 0f else 1f }
                    .drawnAboveSheet(statusBarPad) { detailCovering }
                    // A screen reader stays in the sheet
                    .then(if (detailCovering) Modifier.clearAndSetSemantics {} else Modifier)
                    // Both screens at once, so the drawer's glass stays right while one turns into the other
                    .then(if (showTuningDrawer) Modifier.recordBackdropOnce(appLayer) else Modifier),
                transitionState = transitionState,
                locations = savedLocations,
                snapshots = snapshotsById,
                activeLocation = activeLocation,
                useFahrenheit = prefs.useFahrenheit,
                pixelSizePx = prefs.pixelSizePx,
                tintAmount = prefs.tintAmount,
                sceneOf = listScene,
                isListCovered = { detailCovering || mapCovering },
                onSelectLocation = { idx, locId ->
                    scope.launch {
                        pagerState.scrollToPage(idx.coerceIn(0, savedLocations.lastIndex.coerceAtLeast(0)))
                        transitionState.openFromCard(locId)
                    }
                },
                onEditLocations = { updated ->
                    val old = savedLocations
                    val page = LocationList.pageAfterChange(old, updated, pagerState.currentPage)
                    savedLocations = updated
                    (old.map { it.id } - updated.mapTo(HashSet()) { it.id }).forEach { id ->
                        forecasts.remove(id)
                        statusNotes.remove(id)
                    }
                    pagerState.requestScrollToPage(page)
                    scope.launch { repository.saveLocationList(updated) }
                },
                onSearch = repository::search,
                onSelectFahrenheit = { scope.launch { prefsRepo.setUseFahrenheit(it) } },
                onOpenUnits = { showUnits = true },
                onOpenSettings = { showSettings = true },
                onAddCity = { geo ->
                    val newId = geo.locationId
                    val existingIdx = savedLocations.indexOfFirst { it.id == newId }
                    if (existingIdx >= 0) {
                        scope.launch {
                            pagerState.scrollToPage(existingIdx)
                            transitionState.openFromCard(newId)
                        }
                    } else {
                        val nextOrder = (savedLocations.maxOfOrNull { it.sortOrder } ?: 0) + 1
                        val newLoc = SavedLocation(
                            id = newId,
                            name = if (geo.isAirport) shortAirportName(geo.name) else geo.name,
                            airportCode = geo.iata,
                            admin1 = geo.admin1,
                            country = geo.country,
                            latitude = geo.latitude,
                            longitude = geo.longitude,
                            timezoneId = geo.timezoneId,
                            isCurrentLocation = false,
                            sortOrder = nextOrder
                        )
                        val updated = savedLocations + newLoc
                        savedLocations = updated
                        forecasts[newId] = repository.clearSky(newLoc)
                        val newIndex = updated.lastIndex
                        scope.launch {
                            repository.upsertLocation(newLoc)
                            pagerState.scrollToPage(newIndex)
                            transitionState.openFromCard(newId)
                            refreshLocation(newLoc, checkGpsIfPermitted = false)
                        }
                    }
                },
                onOpenLab = { showTuningDrawer = true },
                awaitDetailBuilt = assemblies::awaitDone
            ) { morphTProvider ->
                val stretch = rememberSceneStretch()
                HoistedBackdropHost(
                    scene = scene,
                    pixelSizePx = prefs.pixelSizePx,
                    tintAmount = prefs.tintAmount,
                    isDark = true,
                    modifier = Modifier.fillMaxSize(),
                    isPaused = detailCovering || mapCovering || !transitionState.showDetailLayer,
                    isMoving = { pagerState.isScrollInProgress || mapMorph.isOnItsWay },
                    isFading = { mapMorph.isPageFaded },
                    skyAim = pagerSky,
                    gravity = gravity,
                    gravityEffects = prefs.gravityEffects,
                    stretch = stretch,
                    lightning = lightning,
                    scrollableContent = {
                        // White text over a bright daytime sky needs the sky turned down
                        if (accessibility.increaseContrast) {
                            Box(Modifier.fillMaxSize().background(Color(0xA6060B12)))
                        }
                        HorizontalPager(
                            state = pagerState,
                            // The neighbours stand ready beside the page, see [PageAssemblies]
                            beyondViewportPageCount = PageAssemblies.READY_BESIDE,
                            overscrollEffect = stretch?.ofPager,
                            modifier = Modifier.fillMaxSize().stretchesPages(stretch)
                        ) { pageIdx ->
                            // Reads nothing of the current page: a swipe past the middle must not
                            // recompose the cards that are moving
                            val loc = savedLocations.getOrNull(pageIdx) ?: savedLocations.lastOrNull() ?: DefaultLocations.losAngeles
                            val snap = snapshotsById[loc.id] ?: remember(loc) { repository.clearSky(loc) }
                            val is24Hour = rememberIs24Hour()
                            val latest = PageContent(
                                location = loc,
                                snapshot = snap,
                                demoOverride = demoOverride,
                                forecastTab = forecastTab,
                                note = when {
                                    demoOverride != null -> stringResource(
                                        R.string.status_demo_preview,
                                        stringResource(demoOverride!!.stringRes())
                                    )
                                    !snap.isLive && snap.isOutdated && !isRefreshing ->
                                        stringResource(R.string.no_weather_data)
                                    !snap.isLive -> statusNotes[loc.id].takeIf { !isRefreshing }
                                        ?: stringResource(R.string.state_loading)
                                    isRefreshing -> stringResource(R.string.status_updating_open_meteo)
                                    snap.isOutdated -> savedNote(
                                        snap.fetchedAtEpochMs,
                                        System.currentTimeMillis(),
                                        zoneOf(loc.timezoneId),
                                        is24Hour,
                                        strings
                                    )
                                    else -> null
                                }
                            )
                            val assembly = assemblies.rememberPage(pageIdx, pagerState, latest)
                            val content = assembly.content(latest)
                            CityPage(
                                assembly = assembly,
                                location = content.location,
                                mapPins = mapPins,
                                snapshot = content.snapshot,
                                demoOverride = content.demoOverride,
                                prefs = prefs,
                                forecastTab = content.forecastTab,
                                detailStore = detailStore,
                                mapMorph = mapMorph,
                                statusBar = statusBarPad,
                                navigationBar = navBarPad,
                                note = content.note,
                                overscroll = remember(stretch) { stretch?.ofPage() },
                                onSelectTab = { forecastTab = it },
                                onOpenDetail = { openDetail = it },
                                onOpenMap = { origin, layer ->
                                    mapMorph.from(origin)
                                    mapLayer = layer
                                    showMap = true
                                }
                            )
                        }
                    },
                    overlayChrome = {
                        // Top status-bar gradient scrim
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(statusBarPad + 22.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color(0x7A09111A), Color.Transparent)
                                    )
                                )
                        )

                        // Bottom vignette
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(navBarPad + 100.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, Color(0x2E0B131C))
                                    )
                                )
                        )

                        // Three pieces of glass in a row; the middle one shows the pages, as on the iPhone
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(start = Dock.Side, end = Dock.Side, bottom = Dock.bottom(navBarPad))
                                .graphicsLayer {
                                    alpha = (1f - morphTProvider() * 2.5f).coerceIn(0f, 1f)
                                }
                        ) {
                            val weatherMapCd = stringResource(R.string.dock_weather_map_cd)
                            val pagesCd = stringResource(
                                R.string.dock_pages_cd,
                                safePage + 1,
                                savedLocations.size,
                                strings.displayLocationName(activeLocation)
                            )
                            val yourCitiesCd = stringResource(R.string.dock_your_cities_cd)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(Dock.Height)
                            ) {
                                FreezableGlassCircleButton(
                                    ice = frost?.of(FreezingButton.MAP),
                                    size = Dock.Height,
                                    onClick = {
                                        mapMorph.from(dockMapOrigin)
                                        mapLayer = null
                                        showMap = true
                                    },
                                    modifier = dockMapOrigin.follow(Modifier)
                                        .align(Alignment.CenterStart)
                                        .semantics { contentDescription = weatherMapCd }
                                ) {
                                    PixelTinyIcon(type = "map", modifier = Modifier.size(24.dp))
                                }

                                FreezableGlassCircleButton(
                                    ice = frost?.of(FreezingButton.PAGES),
                                    size = Dock.Height,
                                    width = Dock.pagesWidth(savedLocations, safePage),
                                    onClick = click@{
                                        if (scrub.hasMoved) return@click
                                        demoOverride = null
                                        scope.launch {
                                            if (accessibility.reduceMotion) {
                                                pagerState.scrollToPage(0)
                                            } else {
                                                pagerState.animateScrollToPage(0)
                                            }
                                        }
                                        if (repository.locationProvider.hasLocationPermission()) {
                                            scope.launch {
                                                refreshAllLocations(checkGps = true)
                                            }
                                        } else {
                                            locationPermissionLauncher.launch(
                                                Manifest.permission.ACCESS_COARSE_LOCATION
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .scrubsPages(scrub)
                                        .semantics { contentDescription = pagesCd }
                                ) {
                                    // Under the finger the dots are ahead of the pages
                                    Dock.Pages(savedLocations, (scrub.goal ?: safePage).coerceIn(0, savedLocations.lastIndex.coerceAtLeast(0)))
                                }

                                FreezableGlassCircleButton(
                                    ice = frost?.of(FreezingButton.LIST),
                                    size = Dock.Height,
                                    onClick = {
                                        scope.launch {
                                            transitionState.closeToLocations(activeLocation.id)
                                        }
                                    },
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .semantics { contentDescription = yourCitiesCd }
                                ) {
                                    PixelTinyIcon(type = "list", modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                    }
                )
            }

            // The drawer would draw above whatever opens, and its glass shows only the screens below
            val isCovered = openDetail != null || showMap || showUnits
            LaunchedEffect(isCovered) {
                if (isCovered) showTuningDrawer = false
            }

            WeatherDetailHost(
                request = openDetail,
                snapshot = activeSnapshot,
                store = detailStore,
                prefs = prefs,
                prefsRepository = prefsRepo,
                onOpenWindMap = {
                    mapMorph.from(it)
                    mapLayer = WeatherMapLayer.WIND
                    showMap = true
                },
                onDismiss = { openDetail = null },
                onCoveringChange = { detailCovering = it }
            )

            // Above the sheets: the wind sheet opens it too
            WeatherMapHost(
                visible = showMap,
                morph = mapMorph,
                activeLocation = activeLocation,
                locations = savedLocations,
                snapshots = snapshotsById,
                prefs = prefs,
                initialLayer = mapLayer,
                onDismiss = { showMap = false },
                onReopen = { showMap = true },
                onCoveringChange = { mapCovering = it }
            )

            UnitsSheet(
                visible = showUnits,
                prefs = prefs,
                prefsRepository = prefsRepo,
                onDismiss = { showUnits = false }
            )

            AppSettingsSheet(
                visible = showSettings,
                prefs = prefs,
                prefsRepository = prefsRepo,
                scene = scene,
                onDismiss = { showSettings = false }
            )

            // Shader, Units & Font Lab drawer rendered ABOVE both detail & locations screens
            AnimatedVisibility(
                visible = showTuningDrawer,
                enter = if (accessibility.reduceMotion) {
                    fadeIn(tween(180))
                } else {
                    fadeIn(tween(180)) + slideInVertically { it / 2 }
                },
                exit = if (accessibility.reduceMotion) {
                    fadeOut(tween(140))
                } else {
                    fadeOut(tween(140)) + slideOutVertically { it / 2 }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 14.dp, end = 14.dp, bottom = Dock.bottom(navBarPad) + Dock.Height + 12.dp)
            ) {
                RecordedBackdropProvider(appLayer, prefs.pixelSizePx, prefs.tintAmount) {
                ShaderTuningSheet(
                    demoOverride = demoOverride,
                    onSelectLive = {
                        demoOverride = null
                        scope.launch { refreshAllLocations(checkGps = true) }
                    },
                    onSelectCondition = {
                        demoOverride = it
                        ThawedGlass.ofThisRun.refreezeLab()
                    },
                    labColdC = labCold?.tempC,
                    onLabCold = { cold ->
                        labCold = cold?.let { LabCold(activeLocation.id, it) }
                        ThawedGlass.ofThisRun.refreezeLab()
                    },
                    onRefresh = {
                        demoOverride = null
                        scope.launch { refreshAllLocations(checkGps = true) }
                    },
                    prefs = prefs,
                    onSelectTypography = { mode ->
                        scope.launch { prefsRepo.setTypographyMode(mode) }
                    },
                    onToggleTempUnit = { useF ->
                        scope.launch { prefsRepo.setUseFahrenheit(useF) }
                    },
                    onSelectWindUnit = { unit ->
                        scope.launch { prefsRepo.setWindUnit(unit) }
                    },
                    onTintAmountChange = { v ->
                        scope.launch { prefsRepo.setTintAmount(v) }
                    },
                    pose = labPose,
                    onPoseChange = {
                        labPose = it
                        gravity.override = it
                    },
                    onStrikeBolt = lightning::strikeBolt,
                    onFlashCloud = lightning::flashCloud,
                    onPixelSizeChange = { px ->
                        scope.launch { prefsRepo.setPixelSizePx(px) }
                    },
                    motionReducedBySystem = accessibility.reduceMotion && !prefs.reduceMotion,
                    onReduceTransparency = { scope.launch { prefsRepo.setReduceTransparency(it) } },
                    onReduceMotion = { scope.launch { prefsRepo.setReduceMotion(it) } },
                    onIncreaseContrast = { scope.launch { prefsRepo.setIncreaseContrast(it) } },
                    onClose = { showTuningDrawer = false }
                )
                }
            }
        }
        }
    }
}

/** Own scope: opening or closing the city list must not recompose the whole showcase screen. */
@Composable
private fun WeatherBackHandler(
    transitionState: WeatherTransitionState,
    isDrawerOpen: () -> Boolean,
    onCloseDrawer: () -> Unit,
    onOpenDetail: () -> Unit
) {
    BackHandler(enabled = isDrawerOpen() || transitionState.isShowingLocations) {
        if (isDrawerOpen()) onCloseDrawer() else onOpenDetail()
    }
}

private val UpdatedTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatEpochTime(epochMs: Long): String = runCatching {
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(UpdatedTimeFormatter)
}.getOrDefault("--:--")
