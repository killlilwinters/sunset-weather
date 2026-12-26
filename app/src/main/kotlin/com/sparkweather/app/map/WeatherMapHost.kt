package com.sparkweather.app.map

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sparkweather.app.R
import com.sparkweather.app.detail.GlassMenus
import com.sparkweather.app.detail.MenuHost
import com.sparkweather.app.detail.MenuItem
import com.sparkweather.app.detail.MenuSpec
import com.sparkweather.app.detail.SheetGlass
import com.sparkweather.app.detail.opensMenu
import com.sparkweather.app.detail.rememberMenuTrigger
import com.sparkweather.app.detail.turnsIntoMenu
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.app.titleRes
import com.sparkweather.core.designsystem.PixelTinyIcon
import com.sparkweather.core.model.AppPreferences
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.shaders.LocalAccessibilityStyle
import com.sparkweather.core.shaders.LocalHdrLight
import com.sparkweather.core.shaders.PixelLiquidGlassCircleButton
import com.sparkweather.core.shaders.glassButtonTint
import com.sparkweather.core.shaders.rememberSoftBackdrop
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private enum class MapPanel { NONE, LOCATIONS, SOURCES }

/**
 * Full-screen weather map above the whole app, growing out of [MapMorph.origin].
 *
 * [onCoveringChange] reports when the map hides everything below it, so the screen underneath can
 * stop drawing. [onReopen] is a touch on the map while it is on its way back.
 */
@Composable
internal fun WeatherMapHost(
    visible: Boolean,
    morph: MapMorph,
    activeLocation: SavedLocation,
    locations: List<SavedLocation>,
    snapshots: Map<String, WeatherSnapshot>,
    prefs: AppPreferences,
    onDismiss: () -> Unit,
    onReopen: () -> Unit,
    initialLayer: WeatherMapLayer? = null,
    onSelectLocation: (SavedLocation) -> Unit = {},
    onCoveringChange: (Boolean) -> Unit = {}
) {
    var lastLayer by rememberSaveable { mutableStateOf(WeatherMapLayer.PRECIPITATION) }
    val report by rememberUpdatedState(onCoveringChange)
    val reduceMotion = LocalAccessibilityStyle.current.reduceMotion
    LaunchedEffect(visible) { if (visible) morph.open(reduceMotion) else morph.close(reduceMotion) }
    LaunchedEffect(morph) { snapshotFlow { morph.isCovering }.collect { report(it) } }
    if (visible || morph.isShown) {
        // The place it opened on: a page swiped to meanwhile must not start another map
        val start = remember { activeLocation }
        WeatherMapScreen(
            morph = morph,
            isOpen = visible,
            activeLocation = start,
            locations = locations,
            snapshots = snapshots,
            prefs = prefs,
            startLayer = remember { initialLayer ?: lastLayer },
            onLayerChange = { lastLayer = it },
            onSelectLocation = onSelectLocation,
            onDismiss = onDismiss,
            onReopen = onReopen
        )
    }
}

@Composable
private fun WeatherMapScreen(
    morph: MapMorph,
    isOpen: Boolean,
    activeLocation: SavedLocation,
    locations: List<SavedLocation>,
    snapshots: Map<String, WeatherSnapshot>,
    prefs: AppPreferences,
    startLayer: WeatherMapLayer,
    onLayerChange: (WeatherMapLayer) -> Unit,
    onSelectLocation: (SavedLocation) -> Unit,
    onDismiss: () -> Unit,
    onReopen: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val assets = remember { WeatherMapAssets.get(context) }
    val cellPx = mapCellPx(prefs.pixelSizePx)
    val screen = LocalWindowInfo.current.containerSize
    val pins by remember(locations, snapshots) { derivedStateOf { pinSpaces(locations, snapshots) } }
    val state = remember(cellPx) {
        val opening = stageKey(activeLocation, pins, screen, cellPx)
        WeatherMapState(assets, density, cellPx, activeLocation, opening).apply { layer = startLayer }
    }
    val motion = remember(state) { MapMotion(state, scope) }
    val reduceMotion = LocalAccessibilityStyle.current.reduceMotion
    motion.reduceMotion = reduceMotion
    // Made anew when the window goes HDR, or a flash would stop at white in it
    val recording = key(LocalHdrLight.current.layerEpoch) { rememberGraphicsLayer() }
    val softened = rememberSoftBackdrop(SOFT_SHRINK, softBlur(prefs.tintAmount))
    val glass = remember(recording, softened, prefs.pixelSizePx, prefs.tintAmount) {
        MapGlass(recording, softened.layer, prefs.pixelSizePx, prefs.tintAmount)
    }
    val currentLocations by rememberUpdatedState(locations)
    var panel by remember { mutableStateOf(MapPanel.NONE) }
    val playback = remember(state) { MapPlayback() }
    // Only the Play button starts the timeline, including on the precipitation layer.
    var isPlaying by remember(state, isOpen) { mutableStateOf(false) }

    // A second press while it closes is one press too many, not a wish to leave the app
    BackHandler { if (panel != MapPanel.NONE) panel = MapPanel.NONE else if (isOpen) onDismiss() }
    if (!isOpen && panel != MapPanel.NONE) panel = MapPanel.NONE
    val menus = remember { MenuHost() }
    if (!isOpen) menus.clear()
    val listPicture = rememberGraphicsLayer()
    var listOrigin by remember { mutableStateOf(Offset.Zero) }
    val home = remember(state) { state.camera }
    var glides by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        var away: MapCamera? = null
        snapshotFlow { morph.isClosing }.collect { isClosing ->
            if (isClosing && away == null) {
                motion.stop()
                state.isMoving = true
                away = state.camera.takeIf { it != home && it.isNear(home, state) }
                glides = away != null
            }
            // The ground glides back under the card while the window closes around it
            morph.onBox = { t -> away?.let { state.glide(home, it, t) } }
            if (!isClosing) {
                state.isMoving = false
                away = null
                glides = false
            }
        }
    }
    val fadesIntoOrigin = { morph.origin?.matchesMap != true || (state.camera != home && !glides) }
    DisposableEffect(assets) { onDispose { assets.trim() } }
    val currentPins by rememberUpdatedState(pins)
    LaunchedEffect(state) { state.maintainBasemap { currentPins } }
    LaunchedEffect(state) { state.maintainForecast { currentLocations } }
    LaunchedEffect(state) {
        while (true) {
            state.nowSec = System.currentTimeMillis() / 1000.0
            delay(60_000L)
        }
    }
    // The first forecast comes in while the window opens. Closing takes the weather off at once
    val isWeatherOn by remember(state) { derivedStateOf { morph.isWeatherDue && state.isWeatherReady } }
    LaunchedEffect(state, isWeatherOn) {
        if (isWeatherOn) {
            animate(state.weatherStrength, 1f, animationSpec = tween(200, easing = LinearEasing)) { value, _ ->
                state.weatherStrength = value
            }
        } else {
            state.weatherStrength = 0f
        }
    }
    val showsRain = state.layer == WeatherMapLayer.PRECIPITATION
    if (isPlaying && isWeatherOn) {
        LaunchedEffect(state) {
            var last = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    playback.advance((now - last) / 1e9f, state.span)
                    last = now
                    state.hourOffset = playback.hourOffset
                }
            }
        }
    }
    fun seek(hour: Float) {
        playback.seek(hour)
        state.hourOffset = hour
    }
    val hasQuarterHours = showsRain && state.selectedId in state.quarterHourPlaces
    if (!hasQuarterHours && state.span == MapSpan.ONE_HOUR) {
        SideEffect {
            state.span = MapSpan.TWELVE_HOURS
            seek(0f)
        }
    }

    fun choose(location: SavedLocation) {
        state.selectedId = location.id
        motion.flyTo(location)
        onSelectLocation(location)
    }

    val selected = locations.firstOrNull { it.id == state.selectedId } ?: activeLocation
    if (showsRain && isWeatherOn) LaunchedEffect(state, selected.id) { state.checkQuarterHours(selected) }
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize().mapWindow(morph, fadesIntoOrigin).background(Color(0xFF17232F))) {
        Box(Modifier.fillMaxSize().mapShift(morph)) {
            WeatherMapSurface(
                state = state,
                motion = motion,
                recording = recording,
                locations = locations,
                snapshots = snapshots,
                prefs = prefs,
                morph = morph,
                onSelect = ::choose,
                modifier = Modifier.fillMaxSize()
            )
            morph.origin?.badge?.let { badge ->
                Box(Modifier.align(Alignment.Center).graphicsLayer {
                    // Gone at the first touch, back as the pin leaves and the map nears the card
                    alpha = if (!morph.isClosing) 0f else
                        (1f - 2f * morph.pin.value).coerceIn(0f, 1f) * (1f - 2f * morph.box.value).coerceIn(0f, 1f)
                }) { badge() }
            }
        }
        val parts = morph.controlParts
        if (parts == 0) {
            if (!morph.isSettled) TurnRound(isOpen, onReopen)
            return@Box
        }
        val buttonsFade = Modifier.graphicsLayer { alpha = morph.buttons.value }
        val panelsFade = Modifier.graphicsLayer { alpha = morph.panels.value }
        // The strip along the top that holds every icon button; drawn after the map, which records it
        Spacer(
            Modifier.fillMaxSize().drawBehind {
                val strip = Rect(0f, 0f, size.width, (statusBar + ICON_STRIP).toPx())
                softened.run { record(recording, Offset.Zero, strip) }
            }
        )

        val strings = rememberAppStrings()
        Column(Modifier.padding(start = 14.dp, top = statusBar + 8.dp)) {
            Box(buttonsFade) { GlassButton(glass, "close", stringResource(R.string.map_close_cd), onDismiss) }
            if (parts > MapControlPart.LEGEND) {
                Spacer(Modifier.height(12.dp))
                MapLegend(state.layer, prefs, cellPx, showsSnow = state.field?.hasSnow == true, modifier = panelsFade)
                MapDataLink(cellPx, onClick = { panel = MapPanel.SOURCES }, modifier = panelsFade)
            }
        }

        if (parts > MapControlPart.LAYERS) Column(buttonsFade.align(Alignment.TopEnd).padding(end = 14.dp, top = statusBar + 8.dp)) {
            // The whole capsule turns into the menu, as on the iPhone, though only one half opens it
            val layers = rememberMenuTrigger(menus, glass.iconPillAtRest, { CapsuleIcons() }) {
                MenuSpec(
                    items = WeatherMapLayer.entries.map { MenuItem(strings.get(it.titleRes()), icon = it.icon) },
                    selected = state.layer.ordinal,
                    onSelect = {
                        val layer = WeatherMapLayer.entries[it]
                        if (layer != state.layer) {
                            state.layer = layer
                            isPlaying = false
                            seek(0f)
                        }
                        onLayerChange(layer)
                    }
                )
            }
            MapGlassPanel(
                glass,
                Modifier.width(48.dp).height(98.dp).turnsIntoMenu(layers),
                corner = 24.dp,
                holdsText = false
            ) {
                Column {
                    MapIconTarget(
                        "layers",
                        stringResource(R.string.map_choose_layer_cd, stringResource(state.layer.titleRes())),
                        layers::open,
                        Modifier.size(48.dp, 49.dp).opensMenu(layers)
                    )
                    MapIconTarget(
                        "nav",
                        stringResource(R.string.map_centre_on_cd, selected.mapName(strings)),
                        { motion.flyTo(selected) },
                        Modifier.size(48.dp, 49.dp)
                    )
                }
            }
            if (parts > MapControlPart.LIST) Spacer(Modifier.height(12.dp))
            if (parts > MapControlPart.LIST) GlassButton(
                glass, "list", stringResource(R.string.map_your_locations_cd), { panel = MapPanel.LOCATIONS },
                Modifier.onGloballyPositioned { listOrigin = it.positionInRoot() }.drawWithContent {
                    listPicture.record { this@drawWithContent.drawContent() }
                    drawLayer(listPicture)
                }
            )
        }

        if (parts > MapControlPart.TIMELINE) Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = panelsFade
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = navigationBar + 4.dp)
        ) {
            MapGlassPanel(glass, Modifier.fillMaxWidth().height(112.dp)) {
                MapTimeline(
                    state, zoneOf(selected), isPlaying && isOpen,
                    hasSpans = hasQuarterHours,
                    onPlayingChange = { isPlaying = it },
                    onSpanChange = {
                        state.span = it
                        seek(0f)
                    },
                    onScrub = {
                        isPlaying = false
                        seek(it)
                    }
                )
            }
            // Fades but keeps its place, so the panel above does not move
            val credit = remember { Animatable(1f) }
            LaunchedEffect(credit) {
                snapshotFlow { morph.panels.value >= 1f || morph.fade.value < 1f }.first { it }
                delay(CREDIT_MS)
                credit.animateTo(0f, tween(400))
            }
            val isCredited by remember { derivedStateOf { credit.value > 0f } }
            if (isCredited) {
                MapAttribution(
                    cellPx,
                    onClick = { panel = MapPanel.SOURCES },
                    modifier = Modifier.height(CREDIT_HEIGHT).graphicsLayer { alpha = credit.value }
                )
            } else {
                Spacer(Modifier.height(CREDIT_HEIGHT))
            }
        }

        if (menus.menus.isNotEmpty()) {
            // The menu grows over the button below, which shows through its glass like the map does
            val behindMenu = rememberGraphicsLayer()
            Spacer(
                Modifier.fillMaxSize().drawBehind {
                    behindMenu.record {
                        drawLayer(recording)
                        translate(listOrigin.x, listOrigin.y) { drawLayer(listPicture) }
                    }
                }
            )
            GlassMenus(menus, SheetGlass(behindMenu, { Offset.Zero }, prefs.pixelSizePx, prefs.tintAmount))
        }

        if (parts <= MapControlPart.REST) {
            if (!morph.isSettled) TurnRound(isOpen, onReopen)
            return@Box
        }
        // The iPhone's sheets come up from below the screen over a dimmed map, and their button stays
        AnimatedVisibility(
            visible = panel != MapPanel.NONE,
            enter = fadeIn(if (reduceMotion) tween(140) else sheetSpring()),
            exit = fadeOut(if (reduceMotion) tween(140) else sheetOut())
        ) {
            Box(
                Modifier.fillMaxSize().background(SheetDim).then(
                    if (panel == MapPanel.NONE) Modifier
                    else Modifier.pointerInput(Unit) { detectTapGestures { panel = MapPanel.NONE } }
                )
            )
        }
        val below = with(LocalDensity.current) { (navigationBar + 8.dp).roundToPx() }
        val bottomPanel = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 10.dp, end = 10.dp, bottom = navigationBar + 8.dp)
        AnimatedVisibility(
            visible = panel == MapPanel.LOCATIONS,
            enter = sheetEnter(reduceMotion, below),
            exit = sheetExit(reduceMotion, below),
            modifier = bottomPanel
        ) {
            MapGlassPanel(glass, Modifier.fillMaxWidth(), corner = 30.dp) {
                MapLocationsSheet(state, locations, snapshots, prefs, onSelect = {
                    panel = MapPanel.NONE
                    choose(it)
                }, onClose = { panel = MapPanel.NONE })
            }
        }
        AnimatedVisibility(
            visible = panel == MapPanel.SOURCES,
            enter = sheetEnter(reduceMotion, below),
            exit = sheetExit(reduceMotion, below),
            modifier = bottomPanel
        ) {
            MapGlassPanel(glass, Modifier.fillMaxWidth(), corner = 30.dp) {
                MapSourcesSheet(onClose = { panel = MapPanel.NONE })
            }
        }
        if (!morph.isSettled) TurnRound(isOpen, onReopen)
    }
}

/** While the map is on its way it only answers to one touch: on the way out, by coming back. */
@Composable
private fun TurnRound(isOpen: Boolean, onReopen: () -> Unit) {
    Box(Modifier.fillMaxSize().pointerInput(isOpen) { detectTapGestures { if (!isOpen) onReopen() } })
}

private fun sheetEnter(reduceMotion: Boolean, below: Int): EnterTransition =
    if (reduceMotion) fadeIn(tween(140)) else slideInVertically(sheetSpring()) { it + below }

private fun sheetExit(reduceMotion: Boolean, below: Int): ExitTransition =
    if (reduceMotion) fadeOut(tween(140)) else slideOutVertically(sheetOut()) { it + below }

// Both read off frames of the iPhone's "Your Locations" sheet
private fun <T> sheetSpring() = spring<T>(Spring.DampingRatioNoBouncy, stiffness = 361f)
private fun <T> sheetOut() = tween<T>(400, easing = CubicBezierEasing(0.45f, 0f, 0.7f, 0.85f))
private val SheetDim = Color(0x73000000)

/** What lies on the glass of the capsule, for the menu to draw while it is out. */
@Composable
private fun CapsuleIcons() {
    Column {
        listOf("layers", "nav").forEach {
            Box(Modifier.size(48.dp, 49.dp), contentAlignment = Alignment.Center) {
                PixelTinyIcon(type = it, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun GlassButton(
    glass: MapGlass,
    icon: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PixelLiquidGlassCircleButton(
        onClick = onClick,
        size = 48.dp,
        customBackdropLayer = glass.softened,
        customBackdropRootOrigin = Offset.Zero,
        pixelSizePxOverride = glass.pixelSizePx,
        tintAmountOverride = glass.iconTintAmount,
        customTint = glassButtonTint(glass.tintAmount),
        modifier = modifier.semantics { contentDescription = label }
    ) {
        PixelTinyIcon(type = icon, modifier = Modifier.size(22.dp))
    }
}

private const val CREDIT_MS = 6_000L
private val CREDIT_HEIGHT = 22.dp

/** From the status bar to a little below the lowest icon button. */
private val ICON_STRIP = 190.dp

/** Close enough for the map to glide home rather than fade: about two screens and one zoom level. */
private fun MapCamera.isNear(home: MapCamera, state: WeatherMapState): Boolean {
    val scale = state.pixelsPerWorld
    return abs(zoom - home.zoom) <= 1.2 && abs(x - home.x) * scale <= state.viewport.width * 2 &&
        abs(y - home.y) * scale <= state.viewport.height
}
