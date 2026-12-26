package com.sparkweather.core.shaders

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy as UiStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sparkweather.core.model.PixelScale
import com.sparkweather.core.model.WeatherSceneState
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

/**
 * Shared triple-layer hoisted rendering state (zero CPU readback, zero glass recursion):
 *  - [skyLowResLayer]: virtual pixel grid resolution (e.g. 540x1080 at 2px)
 *  - [skyBlurLayer]:   fixed compact 180x360 blurred sky, kept as a texture
 *  - [sceneLayer]:     composited sky + scrollable foreground UI (cards, text, bars),
 *                      sampled by the floating bottom circular Liquid Glass dock buttons
 *                      so they genuinely magnify, bend & refract everything scrolling behind them!
 *
 * Whoever draws one of these layers only holds a reference to it. The renderer repaints all users
 * when a layer gets new content, so a sky tick records the sky and nothing else.
 */
@Stable
class LiquidGlassBackdropState(
    val skyLowResLayer: GraphicsLayer,
    val skyBlurLayer: GraphicsLayer,
    val sceneLayer: GraphicsLayer,
    val pixelSizePx: Float,
    val tintAmount: Float,
    val isDark: Boolean,
    val lights: SkyLights = SkyLights()
) {
    val lowResScale: Float get() = pixelSizePx
    var blurScaleX by mutableFloatStateOf(6f)
    var blurScaleY by mutableFloatStateOf(6f)
    var rootOrigin by mutableStateOf(Offset.Zero)

    /**
     * Time of the latest sky tick, frame clock nanoseconds; stands still while the sky does. What
     * moves on the page in step with it costs the page no extra frames.
     */
    var skyTick by mutableLongStateOf(0L)
        internal set
}

/** What the sky was last drawn with. Plain, for the same reason as the key it goes with. */
private class SkyGrid {
    var width = 0
    var height = 0
    var revision = -1L

    /** The frost's layer and the sky in it, which can be an older one, see isFading. */
    var frost: GraphicsLayer? = null
    var frostRevision = -1L

    /** True while the sky ticks. Behind a sheet or the city list it does not. */
    var isTicking = false

    /** Counts the skies taken at once while nothing ticked, each of which is to be drawn. */
    var snaps = 0
}

/** The frost may stay behind the sky for so long, longer than anything takes to fade. */
private const val FROST_HELD_NS = 1_000_000_000L

val LocalGlassBackdrop = staticCompositionLocalOf<LiquidGlassBackdropState?> { null }

/** Live root-space bounds of one card. Mutated in place during layout; never observed by Compose. */
class CardWeatherBounds(
    var rectInRoot: Rect,
    var cornerRadiusPx: Float,
    var collidesWithWeather: Boolean = false
)

/**
 * Cards that rain and snow can land on. Deliberately plain, main-thread-only state: scrolling
 * rewrites bounds every frame, and [PixelPrecipitationOverlay] polls them while drawing. Only
 * [moves] is observed, and only by the water on the glass while there is some.
 */
class WeatherCardBoundsRegistry {
    private val boundsByKey: MutableMap<Any, CardWeatherBounds> = LinkedHashMap()
    val cards: Map<Any, CardWeatherBounds> get() = boundsByKey

    /** Bumped only when a card is added or removed, not when one moves. */
    var structureVersion = 0
        private set

    /** Changes whenever a card moves, comes or goes, for what is not drawn anew in every frame anyway. */
    var moves by mutableIntStateOf(0)
        private set

    fun register(cardKey: Any, bounds: CardWeatherBounds) {
        if (boundsByKey.put(cardKey, bounds) !== bounds) {
            structureVersion++
            hasMoved()
        }
    }

    fun hasMoved() {
        moves = (moves + 1) and Int.MAX_VALUE
    }

    fun unregister(cardKey: Any, bounds: CardWeatherBounds) {
        if (boundsByKey[cardKey] === bounds) {
            boundsByKey.remove(cardKey)
            structureVersion++
            hasMoved()
        }
    }
}

val LocalWeatherCardRegistry = staticCompositionLocalOf<WeatherCardBoundsRegistry?> { null }

/**
 * The animated sky with the weather content and glass on top. [isPaused] freezes the sky and the
 * precipitation where they are; set it while something opaque covers the whole host.
 */
@Composable
fun HoistedBackdropHost(
    /** The weather of the page in view. Shown as it is while [isPaused] and under Reduce Motion. */
    scene: WeatherSceneState,
    pixelSizePx: Float,
    tintAmount: Float,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    isPaused: Boolean = false,
    /** True while something moves over the sky, which must then not hold up a frame, see [SkyBands]. */
    isMoving: () -> Boolean = { false },
    /**
     * True while the cards are a picture that fades. The sky behind their frost then stands still, though
     * the sky itself does not, or that picture would be painted anew with every tick.
     */
    isFading: () -> Boolean = { false },
    /**
     * Says on every tick which sky to show, so that the weather can change with the pages as they
     * move, see [SkyAim]. Without it the sky is [scene]'s, and changes to a new one in its own time.
     */
    skyAim: ((SkyAim) -> Unit)? = null,
    /** Rain and snow fall where it pulls. */
    gravity: ScreenGravity = rememberScreenGravity(),
    /**
     * Whether how the phone is held counts at all: rain and snow lean with it, see [FallLean], and
     * with the screen turned to the ground they land on the inside of the glass, see [GlassDrops].
     */
    gravityEffects: Boolean = true,
    /** How the scrollable content stretches at its ends, so that rain and snow stay on its cards. */
    stretch: SceneStretch? = null,
    /** Whether a bolt may be felt and what then happens, and strikes asked for by hand. */
    lightning: LightningControl? = null,
    scrollableContent: @Composable BoxScope.() -> Unit,
    overlayChrome: @Composable BoxScope.() -> Unit
) {
    val hdr = LocalHdrLight.current
    val layerEpoch = hdr.layerEpoch
    val skyLowResLayer = key(layerEpoch) { rememberGraphicsLayer() }
    // The renderer repeats a RenderEffect for every place a layer is drawn with another clip, which
    // is every card. Drawing the blur into a compact 180x360 texture first runs it once per sky tick.
    val skyBlurSource = key(layerEpoch) { rememberGraphicsLayer() }
    val skyBlurLayer = key(layerEpoch) { rememberGraphicsLayer() }
    val sceneLayer = key(layerEpoch) { rememberGraphicsLayer() }
    val skyHolder = remember { WeatherSkyShaderHolder() }
    skyHolder.lightningControl = lightning
    val weatherCardRegistry = remember { WeatherCardBoundsRegistry() }

    val blurComposeEffect = remember(layerEpoch > 0) {
        withFrostCeiling(frostBlur(), isHdr = layerEpoch > 0).asComposeRenderEffect()
    }
    remember(skyBlurSource, skyBlurLayer, sceneLayer, blurComposeEffect) {
        skyBlurSource.renderEffect = blurComposeEffect
        skyBlurLayer.compositingStrategy = CompositingStrategy.Offscreen
        // Kept as a texture: drawn to screen and refracted by the dock buttons without replaying
        // the sky, cards, or text; also stays cached on frames where only rain or a sheet moves.
        sceneLayer.compositingStrategy = CompositingStrategy.Offscreen
    }

    val safePx = pixelSizePx.coerceAtLeast(2f)
    val state = remember(skyLowResLayer, skyBlurLayer, sceneLayer, safePx, tintAmount, isDark) {
        LiquidGlassBackdropState(
            skyLowResLayer = skyLowResLayer,
            skyBlurLayer = skyBlurLayer,
            sceneLayer = sceneLayer,
            pixelSizePx = safePx,
            tintAmount = tintAmount,
            isDark = isDark,
            lights = skyHolder.lights
        )
    }

    val upscaleCache = remember { UpscaleEffectCache() }

    val timeSecondsState = remember { mutableStateOf(0f) }
    val skyRevisionState = remember { mutableLongStateOf(0L) }
    val isStill = LocalAccessibilityStyle.current.reduceMotion
    val currentState by rememberUpdatedState(state)
    val currentScene by rememberUpdatedState(scene)
    val currentlyMoving by rememberUpdatedState(isMoving)
    val currentlyFading by rememberUpdatedState(isFading)
    val currentAim by rememberUpdatedState(skyAim)
    val graphics = LocalGraphicsContext.current
    val bands = remember(graphics, layerEpoch) { SkyBands(graphics) }
    val grid = remember { SkyGrid() }
    // The first sky is the scene's own: nothing changes into it
    val director = remember { SkyDirector().also { it.snapTo(scene) } }
    val aim = remember { SkyAim() }
    val lean = remember { FallLean() }
    // Switched off or under Reduce Motion there is no such thing: nothing comes towards the glass
    val drops = if (gravityEffects && !isStill) rememberGlassDrops() else null
    val currentDrops by rememberUpdatedState(drops)
    SideEffect { gravity.isEnabled = gravityEffects }
    val view = LocalView.current
    LaunchedEffect(isPaused, isStill, bands, gravity) {
        if (isPaused) return@LaunchedEffect
        grid.isTicking = true
        try {
            if (isStill) {
                // No staging and no ticks: a short, plain change whenever the scene is another
                var isFirst = true
                snapshotFlow { currentScene }.collectLatest { target ->
                    val wasFirst = isFirst
                    isFirst = false
                    if (director.isAt(target)) return@collectLatest
                    if (wasFirst) {
                        director.snapTo(target)
                        skyRevisionState.longValue++
                        return@collectLatest
                    }
                    aim.rest(target)
                    var startNanos = -1L
                    do {
                        withFrameNanos { frameNanos ->
                            if (startNanos < 0L) {
                                startNanos = frameNanos
                                director.changePlainlyTo(target, now = 0f)
                            }
                            director.advance(aim, (frameNanos - startNanos) / 1_000_000_000f, SkyDirector.PLAIN_S)
                            skyRevisionState.longValue = frameNanos
                        }
                    } while (director.isChanging)
                }
                return@LaunchedEffect
            }
            var startNanos = -1L
            var isFirst = true
            while (true) {
                var now = 0f
                var tick = 0L
                var parts = 1
                fun show() {
                    timeSecondsState.value = now
                    skyRevisionState.longValue = tick
                    currentState.skyTick = tick
                }
                fun paintBand() = bands.paintNext { topLeft, size -> skyHolder.drawPrepared(this, topLeft, size) }
                withFrameNanos { frameNanos ->
                    // Carries on from the time it was paused at, so the clouds do not jump
                    if (startNanos < 0L) startNanos = frameNanos - (timeSecondsState.value * 1e9).toLong()
                    now = (frameNanos - startNanos) / 1_000_000_000f
                    tick = frameNanos
                    lean.advance(frameNanos, gravity.read(frameNanos))
                    // The weather of this tick. Read here and not in composition, which a pager's
                    // position would otherwise run on every frame of a swipe.
                    currentAim?.invoke(aim) ?: aim.rest(currentScene, place = director)
                    // Whatever was asked for while nothing ticked is simply there
                    if (isFirst) director.snapTo(aim) else director.advance(aim, now)
                    isFirst = false
                    // A banded picture arrives several frames late. During sunrise/sunset draw
                    // the whole virtual grid together so the sun tracks the current gesture.
                    if (grid.width > 0 && currentlyMoving() && !director.crossesHorizon) {
                        parts = SkyBands.countFor(view.display?.refreshRate ?: 60f)
                    }
                    if (parts > 1) {
                        skyHolder.intensity = hdr.intensity
                        skyHolder.prepare(grid.width.toFloat(), grid.height.toFloat(), director.frame, now, currentState.pixelSizePx, headroom = hdr.headroom, lean = lean, towards = currentDrops?.towards ?: 0f)
                        bands.begin(grid.width, grid.height, parts, tick)
                        paintBand()
                    } else {
                        bands.giveUp()
                        show()
                    }
                }
                for (part in 1 until parts) {
                    val goesOn = withFrameNanos { paintBand().also { if (bands.isReady) show() } }
                    if (!goesOn) break
                }
                val spent = if (parts > 1) (System.nanoTime() - tick) / 1_000_000L else 0L
                if (!director.crossesHorizon) delay((SKY_TICK_MS - spent).coerceAtLeast(0L))
            }
        } finally {
            grid.isTicking = false
        }
    }

    // Plain, not snapshot state: it is written while drawing, and an observed write there would
    // invalidate the node it was drawn from and double every sky frame.
    val lastRecordedKey = remember { arrayOf("") }

    CompositionLocalProvider(
        LocalGlassBackdrop provides state,
        LocalWeatherCardRegistry provides weatherCardRegistry
    ) {
        Box(
            modifier = modifier.onGloballyPositioned { coords ->
                state.rootOrigin = coords.positionInRoot()
            }
        ) {
            bands.Workshop()
            // Recorded full scene (sky + scrollable cards/text/bars) — sibling BELOW overlayChrome
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // While the cards are a picture that fades, the scene is another one in every
                        // frame, and a screen's texture painted anew each time makes frames late. It is
                        // two pictures then, the sky and the cards, which cost no more drawn as they are
                        state.sceneLayer.compositingStrategy =
                            if (currentlyFading()) CompositingStrategy.Auto else CompositingStrategy.Offscreen
                        state.sceneLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(state.sceneLayer)
                    }
            ) {
                // Layer 1: Low-res Bayer-dithered sky (30 Hz) + compact fixed 180x360 blur layer
                key(layerEpoch) { Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        // The sky's picture for that time: without it, the sky would be enlarged again for
                        // every button that refracts it
                        .graphicsLayer {
                            compositingStrategy = if (currentlyFading()) UiStrategy.Offscreen else UiStrategy.Auto
                        }
                        .graphicsLayer {
                            renderEffect = upscaleCache.getOrCreate(
                                shader = skyHolder.upscaleShader,
                                pixelSizePx = safePx,
                                gridW = ceil(size.width / safePx).coerceAtLeast(1f),
                                gridH = ceil(size.height / safePx).coerceAtLeast(1f)
                            )
                            clip = true
                        }
                        .drawBehind {
                            val skyRev = skyRevisionState.longValue
                            // Behind a sheet or the city list nothing ticks. A city opened from
                            // there is a jump: its first picture has its own sky.
                            if (!grid.isTicking && !director.isAt(scene)) {
                                director.snapTo(scene)
                                grid.snaps++
                            }
                            val key = "$skyRev|${grid.snaps}|$safePx|${size.width}|${size.height}|$isStill|$layerEpoch|${hdr.headroom}|${hdr.intensity}"
                            if (key != lastRecordedKey[0]) {
                                lastRecordedKey[0] = key
                                // Time zero has no lightning, so a still sky never freezes mid-flash
                                val t = if (isStill) 0f else timeSecondsState.value
                                val gridW = ceil(size.width / safePx).toInt().coerceAtLeast(1)
                                val gridH = ceil(size.height / safePx).toInt().coerceAtLeast(1)
                                val blurW = SKY_BLUR_W
                                val blurH = SKY_BLUR_H
                                val wholeSize = size
                                state.blurScaleX = size.width / blurW.toFloat()
                                state.blurScaleY = size.height / blurH.toFloat()

                                // The sky of this tick is in the bands, with the weather it had
                                // when they were begun; otherwise it is painted here in one go
                                val isInBands = bands.isReadyFor(skyRev) && !isStill &&
                                    grid.width == gridW && grid.height == gridH && grid.revision != skyRev
                                if (!isInBands) {
                                    bands.giveUp()
                                    skyHolder.intensity = hdr.intensity
                                    skyHolder.prepare(
                                        gridW = gridW.toFloat(),
                                        gridH = gridH.toFloat(),
                                        frame = director.frame,
                                        timeSeconds = t,
                                        pixelSizePx = safePx,
                                        isStill = isStill,
                                        headroom = hdr.headroom,
                                        lean = lean.takeUnless { isStill },
                                        towards = drops?.towards ?: 0f
                                    )
                                }
                                grid.width = gridW
                                grid.height = gridH
                                grid.revision = skyRev
                                skyHolder.showPreparedLights()

                                skyLowResLayer.record(
                                    density = this,
                                    layoutDirection = layoutDirection,
                                    size = IntSize(gridW, gridH)
                                ) {
                                    if (isInBands) bands.draw(this) else skyHolder.drawPrepared(this)
                                }

                                // Never for long, so it is never an old sky, and not in a storm: a
                                // flash shows through the frost at once
                                val holdsFrost = grid.frost === skyBlurLayer && skyHolder.lights.lightning.level == 0f &&
                                    skyRev - grid.frostRevision in 0 until FROST_HELD_NS &&
                                    Snapshot.withoutReadObservation { currentlyFading() }
                                if (!holdsFrost) {
                                    grid.frost = skyBlurLayer
                                    grid.frostRevision = skyRev
                                    // The same sky again, small, for the blur that all cards share: it
                                    // changes in the same frame as the sky itself
                                    skyBlurSource.record(
                                        density = this,
                                        layoutDirection = layoutDirection,
                                        size = IntSize(blurW, blurH)
                                    ) {
                                        scale(
                                            scaleX = blurW.toFloat() / gridW.toFloat(),
                                            scaleY = blurH.toFloat() / gridH.toFloat(),
                                            pivot = Offset.Zero
                                        ) {
                                            // Not from the bands: scaling a texture would smooth its cells
                                            skyHolder.drawPrepared(this, size = Size(gridW.toFloat(), gridH.toFloat()))
                                        }
                                        // Water that runs on behind the cards shows through their frost
                                        if (drops != null) {
                                            drawWaterBehindFrost(drops.simulation, wholeSize.width / density, wholeSize.height / density)
                                        }
                                    }
                                    skyBlurLayer.record(
                                        density = this,
                                        layoutDirection = layoutDirection,
                                        size = IntSize(blurW, blurH)
                                    ) {
                                        drawLayer(skyBlurSource)
                                    }
                                }
                            }

                            drawLayer(skyLowResLayer)
                        }
                ) }

                // Layer 2: Scrollable weather content (hero, Hourly, 10-Day, Bento cards)
                scrollableContent()
            }

            // Layer 3: 60 Hz precipitation. Kept OUT of the sceneLayer Box so its ticks never
            // re-record the 24 Hz sky or the cards.
            if (!isStill) {
                PixelPrecipitationOverlay(
                    sky = director,
                    backdrop = state,
                    registry = weatherCardRegistry,
                    lean = lean,
                    gravity = gravity,
                    isPaused = isPaused,
                    modifier = Modifier.matchParentSize().stretchesWithPages(stretch),
                    hits = drops
                )
            }

            // Water on the inside of the screen. It refracts the sceneLayer, as the chrome does,
            // and lies under the chrome, which stays as clear to read and to touch as ever, and
            // under the cards, which shelter what is on them. It is on the glass and not on the
            // pages: it does not stretch with them.
            if (drops != null) {
                GlassDropOverlay(
                    drops = drops,
                    sky = director,
                    backdrop = state,
                    cards = weatherCardRegistry,
                    gravity = gravity,
                    isPaused = isPaused,
                    modifier = Modifier.matchParentSize()
                )
            }

            // Layer 4: Floating chrome (dock circular buttons + tuning sheet) refracting sceneLayer
            overlayChrome()
        }
    }
}

/** The coarsest pixels that small things can be made of and still be read, whatever the pixel size setting. */
object FinePixels {
    /** Header lines of about 12 to 20 sp. */
    val SmallText = 1.1.dp

    /** The rings of ticks on the wind and pressure cards. */
    val Dial = 1.1.dp
}

/** [cell] px, or as many whole pixels as fit into [coarsest]. Never below the finest pixel size. */
fun Density.cellUpTo(cell: Float, coarsest: Dp): Float = minOf(cell, floor(coarsest.toPx()).coerceAtLeast(PixelScale.FINEST))

/**
 * 1-tap high-DPI pixel quantizer wrapper for tall iOS-proportioned hero typography. Its pixels grow
 * with the pixel size setting up to [coarsest]. Where there is no [LocalGlassBackdrop] to know that
 * setting from, as in the city list, it must be told as [cell].
 */
@Composable
fun PixelQuantizedBox(
    modifier: Modifier = Modifier,
    coarsest: Dp = Dp.Infinity,
    cell: Float? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val backdrop = LocalGlassBackdrop.current
    val shader = SharedGlass.textQuantize
    val pixelSizePx = LocalDensity.current.cellUpTo(cell ?: backdrop?.pixelSizePx ?: 2f, coarsest)
    val effectCache = remember { QuantizeEffectCache() }
    Box(
        modifier = modifier.graphicsLayer {
            renderEffect = if (size.width > 0.5f && size.height > 0.5f) {
                effectCache.getOrCreate(
                    shader = shader,
                    width = size.width,
                    height = size.height,
                    pixelSizePx = pixelSizePx
                )
            } else {
                null
            }
            clip = true
        },
        content = content
    )
}

internal class UpscaleEffectCache {
    private var lastPx = -1f
    private var lastGridW = -1f
    private var lastGridH = -1f
    private var cached: androidx.compose.ui.graphics.RenderEffect? = null

    fun getOrCreate(
        shader: android.graphics.RuntimeShader,
        pixelSizePx: Float,
        gridW: Float,
        gridH: Float
    ): androidx.compose.ui.graphics.RenderEffect {
        val current = cached
        if (current != null && lastPx == pixelSizePx && lastGridW == gridW && lastGridH == gridH) {
            return current
        }
        lastPx = pixelSizePx
        lastGridW = gridW
        lastGridH = gridH
        shader.setFloatUniform("uPixelSize", pixelSizePx)
        shader.setFloatUniform("uGridSize", gridW, gridH)
        return RenderEffect.createRuntimeShaderEffect(shader, "uLowRes")
            .asComposeRenderEffect()
            .also { cached = it }
    }
}

private class QuantizeEffectCache {
    private var lastW = -1f
    private var lastH = -1f
    private var lastPx = -1f
    private var cached: androidx.compose.ui.graphics.RenderEffect? = null

    fun getOrCreate(
        shader: android.graphics.RuntimeShader,
        width: Float,
        height: Float,
        pixelSizePx: Float
    ): androidx.compose.ui.graphics.RenderEffect {
        val current = cached
        if (current != null && lastW == width && lastH == height && lastPx == pixelSizePx) {
            return current
        }
        lastW = width
        lastH = height
        lastPx = pixelSizePx
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uPixelSize", pixelSizePx)
        return RenderEffect.createRuntimeShaderEffect(shader, "uContent")
            .asComposeRenderEffect()
            .also { cached = it }
    }
}

/**
 * Full refractive pixelated iOS 27 Liquid Glass surface (used for the floating dock
 * circular buttons with sampleFullScene = true, and the search capsule).
 */
@Composable
fun PixelLiquidGlassSurface(
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    sampleFullScene: Boolean = false,
    customBackdropLayer: GraphicsLayer? = null,
    customBackdropRootOrigin: Offset? = null,
    pixelSizePxOverride: Float? = null,
    tintAmountOverride: Float? = null,
    maxLumaSdrOverride: Float? = null,
    backdropRevision: Long = 0L,
    isClear: Boolean = true,
    foldStrength: Float = 0.50f,
    dispersion: Float = 0.028f,
    pressProgress: Float = 0f,
    touchPos: Offset = Offset.Zero,
    /** How far the light of the touch has come. */
    touchReachPx: Float = 0f,
    /** Luminance of the lit glass that what lies on it can stand. By default it carries text. */
    litLuma: Float? = null,
    /** True if [content] shines with the glass, see [ContentShine]; then all of it goes above white in HDR. */
    contentShines: Boolean = false,
    visualOffset: Offset = Offset.Zero,
    customTint: Color = Color.Transparent,
    specularBoost: Float = 1.6f,
    blurScale: Float = 0.24f,
    isCompactPill: Boolean = true,
    /** Blurs the backdrop before it is refracted, for glass that carries text. Replaces [blurScale]. */
    frostRadius: Dp = 0.dp,
    /** [customBackdropLayer] has already been blurred by [frostRadius], once for several controls. */
    isBackdropFrosted: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val backdrop = LocalGlassBackdrop.current
    val density = LocalDensity.current.density
    val shader = remember { createPixelLiquidGlassShader() }
    var originInRoot by remember { mutableStateOf(Offset.Zero) }
    var sizePx by remember { mutableStateOf(Size.Zero) }

    val w = sizePx.width
    val h = sizePx.height
    val cornerRadiusPx = with(LocalDensity.current) { cornerRadius.toPx() }
    val tintAmount = (tintAmountOverride ?: backdrop?.tintAmount ?: 0.5f).coerceIn(0f, 1f)
    val pixelSizePx = pixelSizePxOverride ?: backdrop?.pixelSizePx ?: 2f
    val isDark = backdrop?.isDark ?: true
    val isFrosted = frostRadius > 0.dp
    // Clear glass that is not frosted by its caller goes from crystal to milk with the setting
    val hasRange = isClear && !isFrosted
    val givenLuma = maxLumaSdrOverride ?: if (isDark) 0.725f else 0.97f
    val maxLuma = if (hasRange) GlassClearStyle.maxLuma(givenLuma, tintAmount) else givenLuma
    val tintArgb = (if (hasRange) GlassClearStyle.tint(customTint, tintAmount) else customTint).toArgb()
    val frostPx = with(LocalDensity.current) {
        (if (hasRange) GlassClearStyle.frost(tintAmount) else frostRadius).toPx()
    }
    val accessibility = LocalAccessibilityStyle.current
    val plateShader = remember { createCardGlassOverlayShader() }
    val plateBrush = remember(plateShader) { ShaderBrush(plateShader) }
    fun DrawScope.drawPlate(fill: Boolean) {
        plateShader.setCardUniforms(
            size, density, pixelSizePx, cornerRadiusPx, isDark,
            tintAmount = 1f, specularBoost = 1f,
            // A strong tint has a meaning, such as chosen or delete, and stays
            tint = if (customTint.alpha > 0.7f) customTint.copy(alpha = 1f) else SOLID_GLASS_TINT,
            top = 0f, fill = fill, edge = accessibility.increaseContrast
        )
        drawRect(brush = plateBrush)
    }

    val isLit = pressProgress > 0f && !accessibility.reduceTransparency
    GlassTouchLight { isLit }
    val shinePeak = if (isLit) LocalHdrLight.current.touchHeadroom else 1f

    val cachedEffect = remember(
        shinePeak, touchReachPx, litLuma, contentShines, w, h, density, pixelSizePx, cornerRadiusPx,
        isClear, foldStrength, dispersion, isDark, maxLuma,
        tintAmount, pressProgress, touchPos, tintArgb, specularBoost, blurScale, isCompactPill, frostPx,
        isBackdropFrosted
    ) {
        if (w <= 2f || h <= 2f) {
            null
        } else {
            val heightDp = h / density
            val minSideDp = min(w, h) / density
            val maxRadiusPx = min(w, h) * 0.5f
            val radiusPx = cornerRadiusPx.coerceIn(0f, maxRadiusPx)
            val gradRadiusPx = min(radiusPx * (5f / 3f), maxRadiusPx)
            val ovalization = if (heightDp > 66f && !isCompactPill) 0.5f else 0f
            val rawBevelPx = radiusPx * 0.6f
            val bevelPx = if (heightDp < 44f) {
                min(rawBevelPx, minSideDp * 0.24f * density)
            } else {
                rawBevelPx
            }
            val resolvedTouch = if (touchPos == Offset.Zero) {
                Offset(w * 0.5f, h * 0.5f)
            } else {
                touchPos
            }

            shader.setFloatUniform("uSize", w, h)
            shader.setFloatUniform("uDensity", density)
            shader.setFloatUniform("uPixelSize", pixelSizePx)
            shader.setFloatUniform("uPreBlurred", if (isFrosted) 1f else 0f)
            shader.setFloatUniform("uRadiusPx", radiusPx)
            shader.setFloatUniform("uGradRadiusPx", gradRadiusPx)
            shader.setFloatUniform("uOvalization", ovalization)
            shader.setFloatUniform("uBevelPx", bevelPx.coerceAtLeast(1f))
            shader.setFloatUniform("uFoldStrength", foldStrength)
            shader.setFloatUniform("uDispersion", dispersion)
            shader.setFloatUniform("uIsDark", if (isDark) 1f else 0f)
            shader.setFloatUniform("uIsClear", if (isClear) 1f else 0f)
            shader.setFloatUniform("uTintAmount", tintAmount)
            shader.setFloatUniform("uMaxLumaSDR", maxLuma)
            shader.setFloatUniform("uBleedAmount", 0f)
            shader.setFloatUniform("uPressProgress", pressProgress)
            shader.setFloatUniform("uTouchPos", resolvedTouch.x, resolvedTouch.y)
            shader.setFloatUniform("uShinePeak", shinePeak)
            shader.setFloatUniform("uShineReach", if (touchReachPx > 0f) touchReachPx else 120f * density)
            shader.setFloatUniform("uShineMost", litLuma ?: GlassGlow.textFill(givenLuma))
            shader.setFloatUniform("uShineBody", if (contentShines) 1f else 0f)
            shader.setFloatUniform("uSpecularBoost", specularBoost)
            shader.setFloatUniform("uBlurScale", blurScale)
            shader.setFloatUniform("uSoftness", GlassClearStyle.softness(tintAmount, pixelSizePx / density))
            shader.setFloatUniform("uMilk", GlassClearStyle.milk(tintAmount))
            shader.setColorUniform("uCustomTint", tintArgb)

            val glass = RenderEffect.createRuntimeShaderEffect(shader, "uSharp")
            if (frostPx > 0.5f && !isBackdropFrosted) {
                val frost = RenderEffect.createBlurEffect(frostPx, frostPx, Shader.TileMode.CLAMP)
                RenderEffect.createChainEffect(glass, frost).asComposeRenderEffect()
            } else {
                glass.asComposeRenderEffect()
            }
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            val newPos = coords.positionInRoot()
            if (newPos != originInRoot) originInRoot = newPos
            val newSize = Size(coords.size.width.toFloat(), coords.size.height.toFloat())
            if (newSize != sizePx) sizePx = newSize
        }
    ) {
        val hasSource = customBackdropLayer != null || backdrop != null
        if (accessibility.reduceTransparency) {
            // Twice: one coat of the frosted fill still lets a little of the text behind through
            Spacer(
                modifier = Modifier.matchParentSize().drawBehind {
                    drawPlate(fill = true)
                    drawPlate(fill = true)
                }
            )
        } else if (hasSource && cachedEffect != null) {
            key(LocalHdrLight.current.layerEpoch) { Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        renderEffect = cachedEffect
                        clip = true
                    }
                    .drawBehind {
                        @Suppress("UNUSED_EXPRESSION")
                        backdropRevision
                        if (customBackdropLayer != null) {
                            val rootRef = customBackdropRootOrigin ?: Offset.Zero
                            val dx = -(originInRoot.x + visualOffset.x - rootRef.x)
                            val dy = -(originInRoot.y + visualOffset.y - rootRef.y)
                            translate(left = dx, top = dy) {
                                drawLayer(customBackdropLayer)
                            }
                        } else if (backdrop != null) {
                            val dx = -(originInRoot.x + visualOffset.x - backdrop.rootOrigin.x)
                            val dy = -(originInRoot.y + visualOffset.y - backdrop.rootOrigin.y)
                            translate(left = dx, top = dy) {
                                if (sampleFullScene) {
                                    // Draw full sky + scrollable foreground cards/text/bars at 1:1
                                    drawLayer(backdrop.sceneLayer)
                                } else {
                                    scale(
                                        scaleX = backdrop.lowResScale,
                                        scaleY = backdrop.lowResScale,
                                        pivot = Offset.Zero
                                    ) {
                                        drawLayer(backdrop.skyLowResLayer)
                                    }
                                }
                            }
                        }
                    }
            ) }
        }
        if (accessibility.increaseContrast && !accessibility.reduceTransparency) {
            Spacer(modifier = Modifier.matchParentSize().drawBehind { drawPlate(fill = false) })
        }
        content()
    }
}

/**
 * Shaders that every card or header has. Compiling one takes a phone some milliseconds, so they are
 * compiled once. Drawing takes a copy of the uniforms: set all of them right before each use, and
 * use them from the main thread only.
 */
private object SharedGlass {
    val cardOverlay by lazy(LazyThreadSafetyMode.NONE) { createCardGlassOverlayShader() }
    val cardOverlayBrush by lazy(LazyThreadSafetyMode.NONE) { ShaderBrush(cardOverlay) }
    val skyLight = LightThroughGlass()
    val textQuantize by lazy(LazyThreadSafetyMode.NONE) { createPixelTextQuantizeShader() }
}

/** Fill of glass that must not show what is behind it. */
private val SOLID_GLASS_TINT = Color(0xFF1C2836)

/** Fill of card glass under Increase Contrast: darker behind the text, the sky still showing. */
private val DENSE_GLASS_TINT = Color(0xC0101823)

private fun RuntimeShader.setCardUniforms(
    size: Size,
    density: Float,
    pixelSizePx: Float,
    cornerRadiusPx: Float,
    isDark: Boolean,
    tintAmount: Float,
    specularBoost: Float,
    tint: Color,
    top: Float,
    fill: Boolean,
    edge: Boolean
) {
    setFloatUniform("uSize", size.width, size.height)
    setFloatUniform("uDensity", density)
    setFloatUniform("uPixelSize", pixelSizePx)
    setFloatUniform("uRadiusPx", cornerRadiusPx.coerceAtMost(min(size.width, size.height) * 0.5f))
    setFloatUniform("uIsDark", if (isDark) 1f else 0f)
    setFloatUniform("uTintAmount", tintAmount)
    setFloatUniform("uSpecularBoost", specularBoost)
    setColorUniform("uCustomTint", tint.toArgb())
    setFloatUniform("uTopPx", top)
    setFloatUniform("uFill", if (fill) 1f else 0f)
    setFloatUniform("uEdge", if (edge) 1f else 0f)
}

/**
 * ZERO-FBO fast pixelated Liquid Glass platter card.
 * Draws the shared 180x360 blurred sky scaled directly, then composites CARD_GLASS_OVERLAY_AGSL
 * (pixelated rounded silhouette + opposing +45°/-135° specular rims)
 * with ZERO RenderEffect FBO allocations!
 *
 * All cards register their bounds so precipitation falls cleanly behind them. Only cards with
 * [participatesInWeatherPhysics] set to true collect rain splashes and snow caps.
 * [weatherPhysicsKey] optionally identifies the card in [WeatherCardBoundsRegistry].
 */
@Composable
fun PixelLiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 30.dp,
    customTint: Color = Color(0x281B2936),
    specularBoost: Float = 1.0f,
    weatherPhysicsKey: Any? = null,
    participatesInWeatherPhysics: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val backdrop = LocalGlassBackdrop.current
    val density = LocalDensity.current.density
    val cornerRadiusPx = with(LocalDensity.current) { cornerRadius.toPx() }
    val overlayShader = SharedGlass.cardOverlay
    val overlayBrush = SharedGlass.cardOverlayBrush
    val skyLight = SharedGlass.skyLight
    // Unspecified while the card is out of sight: nothing needs to follow then, and costs no frame
    var originInRoot by remember { mutableStateOf(Offset.Unspecified) }

    val weatherRegistry = LocalWeatherCardRegistry.current
    val autoPhysicsKey = remember { Any() }
    val physicsKey = weatherPhysicsKey ?: autoPhysicsKey
    val weatherBounds = remember {
        CardWeatherBounds(Rect.Zero, cornerRadiusPx, collidesWithWeather = participatesInWeatherPhysics)
    }
    DisposableEffect(weatherRegistry, physicsKey, participatesInWeatherPhysics, cornerRadiusPx) {
        weatherBounds.cornerRadiusPx = cornerRadiusPx
        weatherBounds.collidesWithWeather = participatesInWeatherPhysics
        weatherRegistry?.register(physicsKey, weatherBounds)
        onDispose { weatherRegistry?.unregister(physicsKey, weatherBounds) }
    }

    val accessibility = LocalAccessibilityStyle.current
    val isSolid = accessibility.reduceTransparency
    val isDense = accessibility.increaseContrast
    val tintAmount = if (isSolid || isDense) 1f else backdrop?.tintAmount ?: 0.5f
    val fillTint = if (isSolid) SOLID_GLASS_TINT else if (isDense) DENSE_GLASS_TINT else customTint
    val pixelSizePx = backdrop?.pixelSizePx ?: 2f
    val isDark = backdrop?.isDark ?: true

    val pinLine = LocalCardPinLine.current
    val pin = remember(pinLine) { CardPinState(pinLine) }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                pin.place(coords)
                val newPos = coords.positionInRoot()
                val newSize = Size(coords.size.width.toFloat(), coords.size.height.toFloat())
                // Rain lands on what is left of the card below a pinned header
                val cut = if (pinLine == null) 0f else CardPinMath.cut(newPos.y, newSize.height, pinLine.linePx)
                originInRoot = if (coords.isOnScreen(newPos)) newPos else Offset.Unspecified
                val rect = Rect(newPos.x, newPos.y + cut, newPos.x + newSize.width, newPos.y + newSize.height)
                if (rect != weatherBounds.rectInRoot) {
                    weatherBounds.rectInRoot = rect
                    weatherRegistry?.hasMoved()
                }
            }
            .cutAtPinLine(pin, cornerRadius)
    ) {
        if (backdrop != null) {
            // The sky stands still while the card moves over it. In a layer of its own it is only
            // shifted back, and nothing on the card is recorded again as a page is swiped.
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val origin = originInRoot
                        if (origin.isSpecified) {
                            translationX = backdrop.rootOrigin.x - origin.x
                            translationY = backdrop.rootOrigin.y - origin.y
                        }
                    }
                    .drawBehind {
                        if (size.width <= 2f || size.height <= 2f) return@drawBehind
                        scale(backdrop.blurScaleX, backdrop.blurScaleY, pivot = Offset.Zero) {
                            drawLayer(backdrop.skyBlurLayer)
                        }
                    }
            )
            Spacer(
                modifier = Modifier.matchParentSize().drawBehind {
                    if (size.width <= 2f || size.height <= 2f) return@drawBehind
                    overlayShader.setCardUniforms(
                        size, density, pixelSizePx, cornerRadiusPx, isDark,
                        tintAmount, specularBoost, fillTint,
                        top = pin.cut, fill = true, edge = isDense
                    )
                    drawFrost(
                        overlayBrush,
                        frostFill(isDark, tintAmount, fillTint),
                        cornerRadiusPx,
                        pixelSizePx,
                        top = pin.cut
                    )
                }
            )
            if (!isSolid) {
                // The light of the sky moves across the card, so this alone is drawn anew
                Spacer(
                    modifier = Modifier.matchParentSize().graphicsLayer { }.drawBehind {
                        val origin = originInRoot
                        if (size.width <= 2f || size.height <= 2f || origin.isUnspecified || !backdrop.lights.isAnyOn) return@drawBehind
                        skyLight.draw(this, backdrop, origin - backdrop.rootOrigin, cornerRadiusPx, pin.cut)
                    }
                )
            }
        }
        CompositionLocalProvider(LocalCardPin provides pin) { content() }
    }
}

/** Whether any of the element, whose corner is at [position] in the root, is inside the window. */
internal fun LayoutCoordinates.isOnScreen(position: Offset): Boolean {
    val window = findRootCoordinates().size
    return position.x < window.width && position.x + size.width > 0f &&
        position.y < window.height && position.y + size.height > 0f
}

/** What [FROSTED_GLASS_AGSL] gives everywhere further in than its rim. */
private fun frostFill(isDark: Boolean, tintAmount: Float, tint: Color): Color {
    val base = if (isDark) Color(0.10f, 0.14f, 0.19f) else Color(0.88f, 0.92f, 0.96f)
    val alpha = 0.20f + 0.38f * tintAmount.coerceIn(0f, 1f)
    if (tint.alpha <= 0.001f) return base.copy(alpha = alpha)
    val mix = tint.alpha * 0.82f
    return Color(
        red = base.red + (tint.red - base.red) * mix,
        green = base.green + (tint.green - base.green) * mix,
        blue = base.blue + (tint.blue - base.blue) * mix,
        alpha = (alpha + tint.alpha * 0.36f).coerceIn(0f, 0.92f)
    )
}

/**
 * The card overlay with its shader run only where it varies: the corners and a thin band along the
 * edges. The rest, some nine tenths of a card, is one flat colour.
 */
private fun DrawScope.drawFrost(shader: ShaderBrush, fill: Color, radiusPx: Float, pixelSizePx: Float, top: Float) {
    fun wholeCells(px: Float) = ceil(px / pixelSizePx) * pixelSizePx
    val edge = ceil(wholeCells(max(2.6f * density, 2.5f * pixelSizePx)) + pixelSizePx)
    val corner = ceil(max(wholeCells(radiusPx), edge))
    val w = size.width
    val h = size.height
    // [top] is where a pinned header cuts the card, so its upper corners are there
    if (w <= 2 * corner || h - top <= 2 * corner) {
        drawRect(shader)
        return
    }
    val innerW = w - 2 * corner
    val innerH = h - top - 2 * corner
    val cornerSize = Size(corner, corner)
    drawRect(shader, Offset(0f, top), cornerSize)
    drawRect(shader, Offset(w - corner, top), cornerSize)
    drawRect(shader, Offset(0f, h - corner), cornerSize)
    drawRect(shader, Offset(w - corner, h - corner), cornerSize)
    drawRect(shader, Offset(corner, top), Size(innerW, edge))
    drawRect(shader, Offset(corner, h - edge), Size(innerW, edge))
    drawRect(shader, Offset(0f, top + corner), Size(edge, innerH))
    drawRect(shader, Offset(w - edge, top + corner), Size(edge, innerH))
    drawRect(fill, Offset(corner, top + edge), Size(innerW, corner - edge))
    drawRect(fill, Offset(edge, top + corner), Size(w - 2 * edge, innerH))
    drawRect(fill, Offset(corner, h - corner), Size(innerW, corner - edge))
}

/**
 * Truly circular pixelated Liquid Glass dock button refracting the FULL scene (sky + scrolled
 * cards, text, icons, and bars!) with refined, dialed-down iOS 27 elastic hold-and-drag stretch.
 */
@Composable
fun PixelLiquidGlassCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 60.dp,
    /** More than [size] makes it a pill. */
    width: Dp = size,
    isClear: Boolean = true,
    customBackdropLayer: GraphicsLayer? = null,
    customBackdropRootOrigin: Offset? = null,
    backdropRevision: Long = 0L,
    pixelSizePxOverride: Float? = null,
    tintAmountOverride: Float? = null,
    customTint: Color = Color(0x1C263442),
    /** Pressed, it swells and lights up as a button that is about to turn into its menu. */
    opensMenu: Boolean = false,
    /** How much of a drag, in px, the glass gives way to: less of it is stiffer glass. Null is all of it. */
    yieldTo: ((drag: Offset) -> Offset)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val density = LocalDensity.current
    // Dialed-down refined iOS 27 elastic stretch parameters
    val maxPullPx = with(density) { 14.dp.toPx() }
    val dragThresholdPx = with(density) { 6.dp.toPx() }
    val clickReleaseMaxPx = with(density) { 44.dp.toPx() }

    var isPressed by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableStateOf(Offset.Zero) }
    var rawDrag by remember { mutableStateOf(Offset.Zero) }
    val drag = if (yieldTo == null) rawDrag else yieldTo(rawDrag)

    val targetPull = remember(drag, maxPullPx) {
        val dist = hypot(drag.x, drag.y)
        if (dist < 0.001f) {
            Offset.Zero
        } else {
            val damped = maxPullPx * (1f - exp(-dist / (maxPullPx * 2.1f)))
            Offset(drag.x / dist * damped, drag.y / dist * damped)
        }
    }

    val refinedSpring = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium)
    val animPullX by animateFloatAsState(
        targetValue = targetPull.x,
        animationSpec = refinedSpring,
        label = "glassBtnPullX"
    )
    val animPullY by animateFloatAsState(
        targetValue = targetPull.y,
        animationSpec = refinedSpring,
        label = "glassBtnPullY"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
        label = "glassBtnPressScale"
    )
    val pressProg by animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = tween(durationMillis = if (isPressed) 70 else 190),
        label = "glassBtnPressProg"
    )
    val glow = rememberGlassGlow(isPressed)
    val shine = rememberContentShine()
    // The icon dims for one frame when the finger lands, and is white again before the glass is lit
    val glyphAlpha = remember { Animatable(1f) }
    LaunchedEffect(isPressed) {
        if (isPressed) {
            glyphAlpha.animateTo(1f, keyframes {
                durationMillis = 67
                0.5f at 16
            })
        } else {
            glyphAlpha.snapTo(1f)
        }
    }

    val sx = (abs(animPullX) / maxPullPx).coerceIn(0f, 1.1f)
    val sy = (abs(animPullY) / maxPullPx).coerceIn(0f, 1.1f)
    val baseScale = 1f + (if (opensMenu) 0.15f else 0.06f) * pressScale
    val anisoX = (1f + 0.14f * sx - 0.05f * sy).coerceIn(0.92f, 1.18f)
    val anisoY = (1f + 0.14f * sy - 0.05f * sx).coerceIn(0.92f, 1.18f)
    val tPull = (hypot(animPullX, animPullY) / maxPullPx).coerceIn(0f, 1f)
    val transOffset = Offset(animPullX * 0.24f, animPullY * 0.24f)

    PixelLiquidGlassSurface(
        cornerRadius = size / 2,
        sampleFullScene = customBackdropLayer == null,
        customBackdropLayer = customBackdropLayer,
        customBackdropRootOrigin = customBackdropRootOrigin,
        backdropRevision = backdropRevision,
        pixelSizePxOverride = pixelSizePxOverride,
        tintAmountOverride = tintAmountOverride,
        maxLumaSdrOverride = 0.58f,
        isClear = isClear,
        isCompactPill = true,
        foldStrength = GlassClearStyle.FOLD + (0.75f - GlassClearStyle.FOLD) * pressProg + 0.10f * tPull,
        // The iPhone's button splits no light, neither pressed nor pulled
        dispersion = 0f,
        pressProgress = glow.amount,
        touchPos = lastTouch,
        touchReachPx = with(glow) { density.reach() },
        litLuma = GlassGlow.ICON_FILL,
        contentShines = true,
        visualOffset = transOffset,
        specularBoost = 1.0f + 0.45f * tPull,
        blurScale = GlassClearStyle.BLUR_SCALE,
        customTint = customTint,
        modifier = modifier
            .size(width, size)
            .semantics {
                role = Role.Button
                this.onClick {
                    onClick()
                    true
                }
            }
            .graphicsLayer {
                scaleX = baseScale * anisoX
                scaleY = baseScale * anisoY
                translationX = transOffset.x
                translationY = transOffset.y
            }
            .pointerInput(onClick) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val pointerId = down.id
                    isPressed = true
                    lastTouch = downPos
                    rawDrag = Offset.Zero

                    var lastPos = downPos
                    var cancelled = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                lastPos = change.position
                                break
                            }
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            lastPos = change.position
                            val delta = lastPos - downPos
                            lastTouch = Offset(
                                lastPos.x.coerceIn(0f, this.size.width.toFloat()),
                                lastPos.y.coerceIn(0f, this.size.height.toFloat())
                            )
                            rawDrag = delta
                            if (hypot(delta.x, delta.y) > dragThresholdPx) {
                                change.consume()
                            }
                        }

                        val releaseDist = hypot(lastPos.x - downPos.x, lastPos.y - downPos.y)
                        if (!cancelled && releaseDist < clickReleaseMaxPx) {
                            onClick()
                        }
                    } finally {
                        isPressed = false
                        rawDrag = Offset.Zero
                    }
                }
            }
    ) {
        // Keep the inner pixel icon un-stretched & un-sheared (PDF §4.4)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1f / anisoX
                    scaleY = 1f / anisoY
                    translationX = animPullX * 0.08f
                    translationY = animPullY * 0.08f
                    alpha = glyphAlpha.value
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    renderEffect = shine.effect(glow.amount, lastTouch, with(glow) { reach() })
                },
            content = content
        )
    }
}

/**
 * Interactive pixelated Liquid Glass capsule (used for the Locations search bar and pill inputs).
 * Tracks press & finger drag on [PointerEventPass.Initial] without consuming events so nested
 * text fields and icon buttons retain normal focus, cursor, and tap handling.
 */
@Composable
fun PixelLiquidGlassCapsule(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    customBackdropLayer: GraphicsLayer? = null,
    customBackdropRootOrigin: Offset? = null,
    backdropRevision: Long = 0L,
    pixelSizePxOverride: Float? = null,
    enablePull: Boolean = true,
    tintAmountOverride: Float? = null,
    maxLumaSdr: Float = 0.46f,
    isClear: Boolean = true,
    customTint: Color = Color(0x36151F2A),
    content: @Composable BoxScope.() -> Unit
) {
    val density = LocalDensity.current
    val maxPullPx = with(density) { 8.dp.toPx() }

    var isPressed by remember { mutableStateOf(false) }
    var pressHold by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableStateOf(Offset.Zero) }
    var rawDrag by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(isPressed) {
        if (isPressed) {
            pressHold = true
        } else if (pressHold) {
            delay(120L)
            pressHold = false
        }
    }

    val targetPull = remember(rawDrag, maxPullPx, enablePull) {
        if (!enablePull) {
            Offset.Zero
        } else {
            val dist = hypot(rawDrag.x, rawDrag.y)
            if (dist < 0.001f) {
                Offset.Zero
            } else {
                val damped = maxPullPx * (1f - exp(-dist / (maxPullPx * 2.2f)))
                Offset(rawDrag.x / dist * damped, rawDrag.y / dist * damped)
            }
        }
    }

    val pullSpring = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium)
    val animPullX by animateFloatAsState(
        targetValue = targetPull.x,
        animationSpec = pullSpring,
        label = "glassCapsulePullX"
    )
    val animPullY by animateFloatAsState(
        targetValue = targetPull.y,
        animationSpec = pullSpring,
        label = "glassCapsulePullY"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMedium),
        label = "glassCapsulePressScale"
    )
    val glowActive = isPressed || pressHold
    val glow = rememberGlassGlow(glowActive)
    val shine = rememberContentShine()
    val pressProg by animateFloatAsState(
        targetValue = if (glowActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (glowActive) 60 else 200),
        label = "glassCapsulePressProg"
    )

    val sx = (abs(animPullX) / maxPullPx).coerceIn(0f, 1f)
    val sy = (abs(animPullY) / maxPullPx).coerceIn(0f, 1f)
    val baseScale = 1f + 0.025f * pressScale
    val anisoX = (1f + 0.035f * sx - 0.015f * sy).coerceIn(0.96f, 1.05f)
    val anisoY = (1f + 0.035f * sy - 0.015f * sx).coerceIn(0.96f, 1.05f)
    val transOffset = Offset(animPullX * 0.22f, animPullY * 0.22f)

    PixelLiquidGlassSurface(
        cornerRadius = cornerRadius,
        sampleFullScene = customBackdropLayer == null,
        customBackdropLayer = customBackdropLayer,
        customBackdropRootOrigin = customBackdropRootOrigin,
        backdropRevision = backdropRevision,
        pixelSizePxOverride = pixelSizePxOverride,
        tintAmountOverride = tintAmountOverride,
        maxLumaSdrOverride = maxLumaSdr,
        isClear = isClear,
        isCompactPill = true,
        foldStrength = GlassClearStyle.FOLD + 0.25f * pressProg,
        dispersion = 0f,
        pressProgress = glow.amount,
        touchPos = lastTouch,
        touchReachPx = with(glow) { density.reach(GlassGlow.TextReach) },
        contentShines = true,
        visualOffset = transOffset,
        specularBoost = 1.0f + 0.45f * pressProg,
        blurScale = GlassClearStyle.BLUR_SCALE,
        customTint = customTint,
        modifier = modifier
            .graphicsLayer {
                scaleX = baseScale * anisoX
                scaleY = baseScale * anisoY
                translationX = transOffset.x
                translationY = transOffset.y
            }
            .pointerInput(enablePull) {
                awaitEachGesture {
                    val eventDown = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val first = eventDown.changes.firstOrNull { it.pressed } ?: return@awaitEachGesture
                    val downPos = first.position
                    val pointerId = first.id
                    isPressed = true
                    lastTouch = Offset(
                        downPos.x.coerceIn(0f, size.width.toFloat()),
                        downPos.y.coerceIn(0f, size.height.toFloat())
                    )
                    rawDrag = Offset.Zero

                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId }
                            if (change == null || !change.pressed) {
                                break
                            }
                            val pos = change.position
                            lastTouch = Offset(
                                pos.x.coerceIn(0f, size.width.toFloat()),
                                pos.y.coerceIn(0f, size.height.toFloat())
                            )
                            rawDrag = if (enablePull) pos - downPos else Offset.Zero
                        }
                    } finally {
                        isPressed = false
                        rawDrag = Offset.Zero
                    }
                }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1f / anisoX
                    scaleY = 1f / anisoY
                    translationX = animPullX * 0.08f
                    translationY = animPullY * 0.08f
                    renderEffect = shine.effect(glow.amount, lastTouch, with(glow) { reach(GlassGlow.TextReach) })
                },
            content = content
        )
    }
}

/**
 * 3-tab pixelated Liquid Glass capsule pill matching iOS 27 _UILiquidLensView.
 *
 * Only the icons are recorded, into one layer that overhangs the pill by [LENS_OVERHANG] so the
 * lifted lens has room to grow past the track. [PIXEL_SEGMENTED_LENS_AGSL] then draws the track,
 * the icons and the lens over that layer. Lens motion only updates the layer's RenderEffect: it
 * neither recomposes nor re-records anything.
 */
@Composable
fun PixelLiquidGlassSegmentedPill(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    itemCount: Int = 3,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
    /** Refract the sky behind the track. For a pill on a card inside [HoistedBackdropHost]. */
    refractsSky: Boolean = false,
    /** Let the lens reach a tapped segment before rebuilding expensive content. */
    selectOnArrival: Boolean = false,
    itemLabel: (index: Int) -> String = { "Option ${it + 1}" },
    content: @Composable (index: Int, isSelected: Boolean) -> Unit
) {
    val backdrop = LocalGlassBackdrop.current
    val pixelSizePx = backdrop?.pixelSizePx ?: 2f
    val accessibility = LocalAccessibilityStyle.current
    val isSolid = accessibility.reduceTransparency
    val isStill = accessibility.reduceMotion
    val tintAmount = if (isSolid) 1f else backdrop?.tintAmount ?: 0.5f
    val trackTint = if (isSolid) SOLID_TRACK_TINT else SEGMENTED_TRACK_TINT
    val lensShader = remember { createPixelSegmentedLensShader() }

    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val maxIdx = (itemCount - 1).coerceAtLeast(1)

    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var touch by remember { mutableStateOf(Offset.Zero) }
    var originInRoot by remember { mutableStateOf(Offset.Zero) }
    val sky = backdrop.takeIf { refractsSky }

    var pendingTap by remember { mutableStateOf<Int?>(null) }
    val lensTarget by rememberUpdatedState(pendingTap ?: selectedIndex)
    val lensFraction = animateFloatAsState(
        targetValue = if (isDragging) dragFraction else lensTarget.toFloat(),
        animationSpec = if (isStill) {
            snap()
        } else if (isDragging) {
            spring(dampingRatio = 0.88f, stiffness = 900f)
        } else {
            spring(dampingRatio = 0.82f, stiffness = 240f, visibilityThreshold = 0.001f)
        },
        label = "lensFraction"
    )
    LaunchedEffect(pendingTap, selectedIndex, isStill) {
        val target = pendingTap ?: return@LaunchedEffect
        if (!isStill) snapshotFlow { abs(lensFraction.value - target) }.first { it <= 0.14f }
        if (pendingTap == target) {
            pendingTap = null
            if (target != currentSelected) currentOnSelect(target)
        }
    }
    // Stays lifted while it travels to another tab, so a tap refracts the icons it passes over
    val isLifted by remember {
        derivedStateOf {
            isPressed || isDragging || abs(lensFraction.value - lensTarget) > 0.14f
        }
    }
    val lensLift = animateFloatAsState(
        targetValue = if (isLifted && !isStill) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 280f, visibilityThreshold = 0.001f),
        label = "lensLift"
    )
    val glow = animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = tween(durationMillis = if (isPressed) 70 else 220),
        label = "pillGlow"
    )
    val hdr = LocalHdrLight.current
    GlassTouchLight { glow.value > 0f }
    val activeDisplayIdx by remember(maxIdx) {
        derivedStateOf { lensFraction.value.roundToInt().coerceIn(0, maxIdx) }
    }

    // A whole number of cells, so the overhang does not move the pixel grid
    val overhangPx = with(LocalDensity.current) {
        (ceil(LENS_OVERHANG.toPx() / pixelSizePx) * pixelSizePx).roundToInt()
    }

    Box(
        modifier = modifier
            .height(height)
            .then(if (sky != null) Modifier.onGloballyPositioned { coords ->
                val position = coords.positionInRoot()
                originInRoot = if (coords.isOnScreen(position)) position else Offset.Unspecified
            } else Modifier)
            .pointerInput(itemCount) {
                val padPx = LENS_TRACK_INSET.toPx()
                val dragSlopPx = 4.dp.toPx()

                fun segWidth(): Float = ((size.width - 2f * padPx) / itemCount).coerceAtLeast(1f)

                fun rawFractionFromX(xPx: Float): Float = (xPx - padPx) / segWidth() - 0.5f

                fun dampOvershoot(raw: Float): Float {
                    val edgeMargin = padPx / segWidth()
                    return when {
                        raw < 0f -> -edgeMargin * (1f - exp(raw * 1.6f))
                        raw > maxIdx -> maxIdx + edgeMargin * (1f - exp(-(raw - maxIdx) * 1.6f))
                        else -> raw
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val pointerId = down.id
                    isPressed = true
                    touch = downPos
                    var hasDragged = false

                    val startRaw = rawFractionFromX(downPos.x).coerceIn(0f, maxIdx.toFloat())
                    val anchorFrac = lensTarget.toFloat()
                    val touchedActiveThumb = abs(startRaw - anchorFrac) < 0.65f
                    if (touchedActiveThumb) {
                        dragFraction = anchorFrac
                        isDragging = true
                    } else {
                        dragFraction = startRaw
                    }

                    var lastPos = downPos
                    var cancelled = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                lastPos = change.position
                                break
                            }
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            lastPos = change.position
                            touch = lastPos
                            val dx = lastPos.x - downPos.x
                            if (!hasDragged && abs(dx) > dragSlopPx) {
                                hasDragged = true
                                pendingTap = null
                                isDragging = true
                            }
                            if (isDragging) {
                                change.consume()
                                val raw = if (touchedActiveThumb) {
                                    anchorFrac + (lastPos.x - downPos.x) / segWidth()
                                } else {
                                    rawFractionFromX(lastPos.x)
                                }
                                dragFraction = dampOvershoot(raw)
                            }
                        }

                        if (!cancelled) {
                            val finalIdx = if (hasDragged || isDragging) {
                                dragFraction.roundToInt().coerceIn(0, maxIdx)
                            } else {
                                ((lastPos.x - padPx) / segWidth())
                                    .toInt()
                                    .coerceIn(0, maxIdx)
                            }
                            if (selectOnArrival && !hasDragged && finalIdx != currentSelected) {
                                pendingTap = finalIdx
                            } else {
                                pendingTap = null
                                currentOnSelect(finalIdx)
                            }
                        }
                    } finally {
                        isPressed = false
                        isDragging = false
                    }
                }
            }
    ) {
        key(hdr.layerEpoch) { Row(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val w = constraints.maxWidth
                    val h = constraints.maxHeight
                    // With a backdrop the layer is twice as tall: the shader has one input, so the
                    // sky it refracts is drawn below the icons, where nothing of it is shown.
                    val layerH = (h + 2 * overhangPx) * (if (sky != null) 2 else 1)
                    val placeable = measurable.measure(Constraints.fixed(w + 2 * overhangPx, layerH))
                    layout(w, h) { placeable.place(-overhangPx, -overhangPx) }
                }
                .graphicsLayer {
                    val trackW = size.width - 2f * overhangPx
                    val controlH = if (sky != null) size.height * 0.5f else size.height
                    val trackH = controlH - 2f * overhangPx
                    if (trackW <= 0f || trackH <= 0f) return@graphicsLayer
                    val padPx = LENS_TRACK_INSET.toPx()
                    val segW = (trackW - 2f * padPx) / itemCount
                    val lift = lensLift.value
                    val lensX = (padPx + segW * lensFraction.value).coerceIn(0f, trackW - segW)

                    lensShader.setFloatUniform("uTrackCenter", size.width * 0.5f, controlH * 0.5f)
                    lensShader.setFloatUniform("uTrackHalf", trackW * 0.5f, trackH * 0.5f)
                    lensShader.setFloatUniform(
                        "uLensCenter",
                        overhangPx + lensX + segW * 0.5f,
                        controlH * 0.5f
                    )
                    lensShader.setFloatUniform(
                        "uLensHalf",
                        segW * 0.5f + LENS_LIFT_GROW_X.toPx() * lift,
                        trackH * 0.5f - padPx + LENS_LIFT_GROW_Y.toPx() * lift
                    )
                    lensShader.setFloatUniform("uLift", lift.coerceIn(0f, 1f))
                    lensShader.setFloatUniform("uDensity", density)
                    lensShader.setFloatUniform("uPixelSize", pixelSizePx)
                    lensShader.setFloatUniform("uIsDark", 1f)
                    lensShader.setFloatUniform("uTintAmount", tintAmount)
                    lensShader.setFloatUniform("uSpecularBoost", 0.30f)
                    lensShader.setFloatUniform("uBackdropDrop", if (sky != null) controlH else 0f)
                    lensShader.setFloatUniform("uTouchPos", touch.x + overhangPx, touch.y + overhangPx)
                    lensShader.setFloatUniform("uPressProgress", glow.value)
                    lensShader.setFloatUniform("uShine", glow.value)
                    lensShader.setShinePeak(hdr, isLit = glow.value > 0f)
                    lensShader.setFloatUniform("uBody", 0f)
                    lensShader.setColorUniform("uCustomTint", trackTint)
                    // RenderEffect snapshots the uniforms, so a new one is needed per lens move
                    renderEffect = RenderEffect.createRuntimeShaderEffect(lensShader, "uIcons")
                        .asComposeRenderEffect()
                    clip = true
                }
                .drawBehind {
                    // On a page out of sight, not even the sky is drawn into this layer
                    if (sky == null || originInRoot == Offset.Unspecified) return@drawBehind
                    val controlH = size.height * 0.5f
                    clipRect(top = controlH) {
                        translate(
                            left = sky.rootOrigin.x - originInRoot.x + overhangPx,
                            top = sky.rootOrigin.y - originInRoot.y + overhangPx + controlH
                        ) {
                            scale(sky.blurScaleX, sky.blurScaleY, pivot = Offset.Zero) {
                                drawLayer(sky.skyBlurLayer)
                            }
                        }
                    }
                }
                .layout { measurable, constraints ->
                    val h = if (sky != null) constraints.maxHeight / 2 else constraints.maxHeight
                    val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, h))
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
                }
                .padding(with(LocalDensity.current) { overhangPx.toDp() })
                .padding(horizontal = LENS_TRACK_INSET),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in 0 until itemCount) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            role = Role.Tab
                            selected = i == currentSelected
                            contentDescription = itemLabel(i)
                            onClick {
                                pendingTap = null
                                currentOnSelect(i)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    content(i, i == activeDisplayIdx)
                }
            }
        } }
    }
}

private val LENS_TRACK_INSET = 3.dp
private val LENS_LIFT_GROW_X = 10.dp
private val LENS_LIFT_GROW_Y = 8.dp
private val LENS_OVERHANG = 12.dp
private val SEGMENTED_TRACK_TINT = Color(0x660D1620).toArgb()
private val SOLID_TRACK_TINT = Color(0xFF0D1620).toArgb()
