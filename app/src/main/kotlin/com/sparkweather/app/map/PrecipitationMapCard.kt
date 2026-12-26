package com.sparkweather.app.map

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sparkweather.app.BentoHeader
import com.sparkweather.app.R
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.core.data.GridSource
import com.sparkweather.core.data.GridStatus
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.core.model.AppPreferences
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.model.formatTemp
import com.sparkweather.core.shaders.LocalAccessibilityStyle
import com.sparkweather.core.shaders.LocalGlassBackdrop
import com.sparkweather.core.shaders.PinnedCardColumn
import com.sparkweather.core.shaders.PixelLiquidGlassCard
import com.sparkweather.core.shaders.WeatherMapShader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val LAYER = WeatherMapLayer.PRECIPITATION
private val CORNER = 12.dp

/**
 * Card with a square map on which the next twelve hours of rain play over and over. It opens the
 * full map, which starts from the same ground: see [StageKey].
 */
@Composable
internal fun PrecipitationMapCard(
    location: SavedLocation,
    pins: List<PinSpace>,
    prefs: AppPreferences,
    snapshot: WeatherSnapshot?,
    morph: MapMorph,
    onOpen: (MapOrigin) -> Unit
) {
    val strings = rememberAppStrings()
    val mapName = location.mapName(strings)
    val value = placeTemperature(snapshot, prefs)
    val wave = currentWaveLabel(snapshot)
    val badge by rememberUpdatedState<@Composable () -> Unit> {
        PlaceDot(value, mapName, mapCellPx(prefs.pixelSizePx), wave)
    }
    val origin = remember { MapOrigin(CORNER, badge = { badge() }, matchesMap = true) }
    var hasStorms by remember(location.id) { mutableStateOf(false) }
    val cardCd = stringResource(
        if (hasStorms) R.string.map_precip_card_storms_cd else R.string.map_precip_card_cd,
        mapName
    ).withWaveReading(wave)

    PixelLiquidGlassCard(cornerRadius = 30.dp, modifier = Modifier.fillMaxWidth()) {
        PinnedCardColumn(
            header = { BentoHeader(iconType = "drop", title = stringResource(R.string.card_precip_title)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Spacer(Modifier.height(10.dp))
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier = origin.follow(Modifier.fillMaxWidth().aspectRatio(1f))
                    .clip(RoundedCornerShape(CORNER))
                    .background(Color(0xFF17232F))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(origin) }
                    .clearAndSetSemantics {
                        role = Role.Button
                        contentDescription = cardCd
                        onClick {
                            onOpen(origin)
                            true
                        }
                    }
            ) {
                val size = IntSize(constraints.maxWidth, constraints.maxHeight)
                PlayingMap(location, pins, prefs, size, origin, morph, onStorms = { hasStorms = it })
                badge()
            }
        }
    }
}

/** Takes the place of [PrecipitationMapCard] while the forecast above shows wind: the wind there is now. */
@Composable
internal fun WindMapCard(
    location: SavedLocation,
    prefs: AppPreferences,
    snapshot: WeatherSnapshot?,
    onOpen: (MapOrigin) -> Unit
) {
    PixelLiquidGlassCard(cornerRadius = 30.dp, modifier = Modifier.fillMaxWidth()) {
        PinnedCardColumn(
            header = { BentoHeader(iconType = "wind", title = stringResource(R.string.card_wind_map_title)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Spacer(Modifier.height(10.dp))
            WeatherMapCard(
                location = location,
                layer = WeatherMapLayer.WIND,
                prefs = prefs,
                onClick = onOpen,
                snapshot = snapshot,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f)
            )
        }
    }
}

/** The ground and names under the rain, ready to draw, and the film that plays on it. */
@Stable
private class CardScene(
    val plate: MapPlate,
    val frame: MapFrame,
    val film: MapFilm?,
    /** Where the forecast has thunderstorms, if anywhere. */
    val storms: Thunderstorms?,
    private val camera: MapCamera,
    private val halfWidth: Double,
    private val halfHeight: Double
) {
    /** Twinkling snow and lightning while the film plays; they keep the clock of the full map. */
    private val live = MapLiveEffects()
    /** Three, so the one being painted has not been on screen for a whole tick. */
    private val pictures = film?.let { f -> List(3) { Bitmap.createBitmap(f.columns, f.rows, Bitmap.Config.ARGB_8888) } }
    private val images = pictures?.map { it.asImageBitmap() }
    private var next = 0
    /** Read while drawing, which the sky's tick asks for: writing it must not ask again. */
    @Volatile var shown = images?.first()
        private set

    /** [isLive] lets snow twinkle and storms flash: only while the film plays, never in a still picture. */
    suspend fun paint(epochSec: Double, strength: Float, isLive: Boolean = false) {
        if (film == null || pictures == null || images == null) return
        val at = next
        withContext(Dispatchers.Default) {
            val effects = if (isLive) {
                live.advance(
                    System.currentTimeMillis() / 1000.0, epochSec, storms, film.hasSnow,
                    camera.x - halfWidth, camera.y - halfHeight, camera.x + halfWidth, camera.y + halfHeight, camera.zoom
                )
                live.on(plate.geometry, epochSec, storms)
            } else {
                live.stop()
                null
            }
            film.paint(epochSec, strength, pictures[at], effects)
        }
        shown = images[at]
        next = (at + 1) % pictures.size
    }
}

@Composable
private fun PlayingMap(
    location: SavedLocation,
    pins: List<PinSpace>,
    prefs: AppPreferences,
    size: IntSize,
    origin: MapOrigin,
    morph: MapMorph,
    onStorms: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val screen = LocalWindowInfo.current.containerSize
    val cellPx = mapCellPx(prefs.pixelSizePx)
    val key = remember(location, pins, screen, cellPx) { stageKey(location, pins, screen, cellPx) }
    val backdrop = LocalGlassBackdrop.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    var isNear by remember { mutableStateOf(false) }
    var isVisible by remember { mutableStateOf(false) }
    var isInFront by remember { mutableStateOf(false) }
    // Off the page's left or right edge there is no height left either
    LaunchedEffect(origin, screen) {
        snapshotFlow { origin.visible }.collect {
            isVisible = it.height > 0f && it.width > 0f
            // The forecast is only asked for once somebody scrolls towards the card
            if (origin.bounds.width > 0f && origin.bounds.top < screen.height * 1.4f && it.width > 0f || isVisible) isNear = true
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.collect { isInFront = it.isAtLeast(Lifecycle.State.RESUMED) }
    }

    val strings = rememberAppStrings()
    var scene by remember(key, size) { mutableStateOf<CardScene?>(null) }
    var noticeRes by remember(key, size) { mutableIntStateOf(R.string.map_loading) }
    /** Redraws a still picture; while it plays, the sky's tick does. */
    var revision by remember { mutableIntStateOf(0) }
    if (isNear && isInFront) {
        LaunchedEffect(key, size) {
            val assets = WeatherMapAssets.get(context)
            while (true) {
                val isFinal = loadScene(assets, key, location, size, density) { next ->
                    next.paint(System.currentTimeMillis() / 1000.0, if (morph.isShown) 0f else 1f)
                    onStorms(next.storms?.isNear(System.currentTimeMillis() / 1000.0, MapSpan.TWELVE_HOURS.aheadHours.toInt()) == true)
                    scene = next
                    revision++
                }
                if (isFinal) {
                    // Another hour begins: the last one of the loop is not in the forecast yet
                    delay(3_600_000L - System.currentTimeMillis() % 3_600_000L + 5_000L)
                } else {
                    noticeRes = R.string.map_unavailable
                    delay(60_000L)
                }
            }
        }
    }

    var label by remember(strings) { mutableStateOf(cardTimeLabel(0f, strings)) }
    val isStill = LocalAccessibilityStyle.current.reduceMotion
    val current = scene
    // Covered by the full map it starts over from Now, on dry ground, as the map leaves it behind
    LaunchedEffect(morph.isShown, current, isStill, strings) {
        label = cardTimeLabel(0f, strings)
        current?.paint(System.currentTimeMillis() / 1000.0, if (morph.isShown) 0f else if (isStill) 1f else 0f)
        revision++
    }
    val isPlaying = isVisible && isInFront && !isStill && !morph.isShown && current?.film != null && backdrop != null
    if (isPlaying) {
        LaunchedEffect(current, backdrop, strings) {
            val playback = MapPlayback()
            var last = 0L
            var shownFor = 0f
            // In step with the sky, which redraws the page anyway
            snapshotFlow { backdrop.skyTick }.collect { tick ->
                val seconds = if (last == 0L) 0f else ((tick - last) / 1e9f).coerceIn(0f, 0.1f)
                last = tick
                shownFor += seconds
                playback.advance(seconds, MapSpan.TWELVE_HOURS)
                label = cardTimeLabel(playback.hourOffset, strings)
                current.paint(
                    System.currentTimeMillis() / 1000.0 + playback.hourOffset * 3600.0,
                    (shownFor / FADE_IN_SECONDS).coerceAtMost(1f),
                    isLive = true
                )
            }
        }
    }

    if (current == null) {
        Text(stringResource(noticeRes), style = PixelTheme.typography.caption, modifier = Modifier.offset(y = 44.dp))
        return
    }
    val dryShader = remember { WeatherMapShader() }
    Box(Modifier.fillMaxSize()) {
        Spacer(
            Modifier
                .fillMaxSize()
                // Own render node: a new picture must not record the names again
                .graphicsLayer {}
                .drawBehind {
                    // Both only ask for a redraw
                    revision
                    if (isPlaying) backdrop.skyTick
                    val film = current.film
                    val image = current.shown
                    if (film != null && image != null) {
                        drawImage(
                            image = image,
                            dstOffset = IntOffset(film.left, film.top),
                            dstSize = IntSize(film.columns * film.cellPx, film.rows * film.cellPx),
                            filterQuality = FilterQuality.None
                        )
                    } else {
                        drawGround(current.frame, current.plate, null, LAYER, 0.0, dryShader, strength = 0f)
                    }
                }
        )
        Spacer(Modifier.fillMaxSize().graphicsLayer {}.drawBehind { drawLabels(current.frame, current.plate.cardLabels) })
        AnimatedVisibility(
            visible = !morph.isShown,
            enter = if (isStill) EnterTransition.None else fadeIn(tween(200)),
            exit = fadeOut(tween(1)),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 8.dp)
        ) {
            Text(
                if (current.film == null) stringResource(R.string.map_no_forecast) else label,
                style = PixelTheme.typography.caption.copy(color = PixelWeatherPalette.TextPrimary, shadow = PinShadow)
            )
        }
    }
}

private const val FADE_IN_SECONDS = 0.2f

/**
 * Hands over what there is as it comes: the ground first, then the rain. False if either is still
 * missing and worth another try.
 */
private suspend fun loadScene(
    assets: WeatherMapAssets,
    key: StageKey,
    location: SavedLocation,
    size: IntSize,
    density: Float,
    show: suspend (CardScene) -> Unit
): Boolean = coroutineScope {
    val camera = key.camera
    val width = size.width.toFloat()
    val height = size.height.toFloat()
    val window = gridWindow(camera, width, height, density)
    val forecast = async { assets.grids.refresh(GridSource.WEATHER, window, listOf(location)) }

    fun frameOf(plate: MapPlate): MapFrame {
        val scale = pixelsPerWorld(camera.zoom, density)
        return MapFrame(
            plate.geometry,
            plateOrigin(plate.geometry.left, camera.x, scale, width),
            plateOrigin(plate.geometry.top, camera.y, scale, height),
            key.cellPx.toFloat()
        )
    }

    suspend fun sceneOf(plate: MapPlate): CardScene = withContext(Dispatchers.Default) {
        val grid = assets.grids.cached(GridSource.WEATHER, window)
        val frame = frameOf(plate)
        val film = if (!grid.covers) null else MapFilm(
            plate, MapField.build(LAYER, grid), frame.originX.toInt(), frame.originY.toInt(), key.cellPx, size.width, size.height
        )
        val scale = pixelsPerWorld(camera.zoom, density)
        CardScene(
            plate, frame, film,
            storms = Thunderstorms(grid).takeIf { film != null && it.isForecast },
            camera = camera, halfWidth = width / 2 / scale, halfHeight = height / 2 / scale
        )
    }

    val ready = assets.stage(key, forCard = true)
    val plate = if (ready != null) ready else {
        val card = CardWindow(camera.x, camera.y, width, height)
        val previews = Channel<MapPlate>(Channel.CONFLATED)
        val job = async { assets.prepareStage(key, density, card) { previews.trySend(it) } }
        // Without names there is no ground either: better a notice than an empty square
        previews.receive().takeIf { it.cardLabels.isNotEmpty() }?.let { show(sceneOf(it)) }
        job.await()
    }
    val hasGround = plate.missing.isEmpty() || plate.cardLabels.isNotEmpty()
    var scene = sceneOf(plate)
    if (hasGround) show(scene)
    val status = forecast.await()
    if (hasGround && scene.film?.isComplete != true) {
        scene = sceneOf(plate)
        show(scene)
    }
    plate.missing.isEmpty() && status == GridStatus.Complete
}

/** The temperature the page shows, or dashes while there is nothing but sample weather. */
internal fun placeTemperature(snapshot: WeatherSnapshot?, prefs: AppPreferences): String =
    snapshot?.takeIf { it.isLive }?.current?.tempC?.let { formatTemp(it, prefs.useFahrenheit) } ?: NO_VALUE

/** Marks the place on a card: a small disc with the temperature, its middle on the spot. */
@Composable
internal fun PlaceDot(value: String, name: String, cellPx: Int, wave: String?) {
    Box(contentAlignment = Alignment.Center) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(DOT).drawBehind { drawPlaceDisc(cellPx.toFloat()) }) {
            Text(
                value.removeSuffix("°"),
                style = PixelTheme.typography.metricValue.copy(color = Color.White),
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            name,
            style = PixelTheme.typography.caption.copy(color = PixelWeatherPalette.TextPrimary, shadow = PinShadow),
            maxLines = 1,
            modifier = Modifier.offset(y = DOT / 2 + 10.dp)
        )
        if (wave != null) MapWaveBadge(wave, Modifier.offset(y = DOT / 2 + 31.dp))
    }
}

private val DOT = 28.dp
