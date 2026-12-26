package com.sparkweather.app.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import com.sparkweather.core.shaders.LocalHdrLight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor

/** Something on the page the full map grows out of and shrinks back into. */
@Stable
internal class MapOrigin(
    val cornerRadius: Dp,
    /** The middle of a map card, shown over the map while it is that size. Null for a button. */
    val badge: (@Composable () -> Unit)? = null,
    /** The card shows bare ground at that moment, so the map can be swapped for it unnoticed. */
    val matchesMap: Boolean = false
) {
    var bounds by mutableStateOf(Rect.Zero)
        private set
    /** What is left of it on screen, below a pinned header or above the edge. */
    var visible by mutableStateOf(Rect.Zero)
        private set

    fun follow(modifier: Modifier): Modifier = modifier.onGloballyPositioned {
        bounds = Rect(it.positionInRoot(), it.size.toSize())
        visible = it.boundsInRoot()
    }
}

/** All values of the box between its place on the page, 0, and the whole screen, 1. */
internal object MapMorphMath {
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    fun box(visible: Rect, screen: Size, t: Float): Rect = Rect(
        lerp(visible.left, 0f, t), lerp(visible.top, 0f, t),
        lerp(visible.right, screen.width, t), lerp(visible.bottom, screen.height, t)
    )

    /** What the screen shows of something at [at] in it, in whole pixels of that thing. */
    fun partOnScreen(at: Offset, size: Size, screen: Size): IntRect = Rect(
        maxOf(0f, -at.x), maxOf(0f, -at.y), minOf(size.width, screen.width - at.x), minOf(size.height, screen.height - at.y)
    ).let { IntRect(floor(it.left).toInt(), floor(it.top).toInt(), ceil(it.right).toInt(), ceil(it.bottom).toInt()) }

    /** Corners straighten in the first two thirds of the way. */
    fun corner(radius: Float, t: Float): Float = radius * (1f - t * 1.5f).coerceIn(0f, 1f)

    /**
     * How far the full map is moved so that its middle lies in the middle of the box. Both round
     * their ground to whole pixels, each from its own size, so at 0 the map covers the card's
     * picture cell for cell.
     */
    fun shift(origin: Rect, screen: Size, t: Float): Offset {
        fun whole(start: Float, length: Float, full: Float) = start + floor(length / 2 + 0.5f) - floor(full / 2 + 0.5f)
        return Offset(
            whole(origin.left, origin.width, screen.width) * (1f - t),
            whole(origin.top, origin.height, screen.height) * (1f - t)
        )
    }
}

/** The controls of the full map in the order they are set up: those that fade in first come first. */
internal object MapControlPart {
    const val CLOSE = 0
    const val LAYERS = 1
    const val LIST = 2
    const val PINS = 3
    const val LEGEND = 4
    const val TIMELINE = 5
    const val REST = 6
    const val COUNT = 7
}

/**
 * Opening and closing of the full map, timed from a recording of iOS 27 at 60 frames a second:
 * the box is a critically damped spring of 22 per second, everything else follows it.
 *
 * Every value is animated from wherever it is, the box with its speed too, so either direction can
 * be reversed at any moment.
 */
@Stable
internal class MapMorph(private val scope: CoroutineScope) {
    /** 0 is the card, 1 the full screen. */
    val box = Animatable(0f)
    /** Everything on the page but its header. */
    val page = Animatable(1f)
    /** 0 names of the card, 1 names of the full map. */
    val labels = Animatable(0f)
    /** 0 the card's small dot, 1 the pin. */
    val pin = Animatable(0f)
    val buttons = Animatable(0f)
    val panels = Animatable(0f)
    /** Reduce Motion replaces all of the above with this. */
    val fade = Animatable(1f)

    var origin by mutableStateOf<MapOrigin?>(null)
        private set
    /** The map is on screen in some size. */
    var isShown by mutableStateOf(false)
        private set
    var isClosing by mutableStateOf(false)
        private set
    /** Set once opening has come so far that the forecast may start to play. */
    var isWeatherDue by mutableStateOf(false)
        private set

    /** Nothing of the page can be seen, so it need not be drawn. */
    val isCovering by derivedStateOf { isShown && !isClosing && box.value >= 1f && fade.value >= 1f }
    /** The window moves over the page, whose sky must not hold up a frame meanwhile. */
    val isOnItsWay by derivedStateOf { isShown && !isCovering }
    /** The page is a picture for now, see [fadesBehindMap], which nothing in it should change. */
    val isPageFaded by derivedStateOf { page.value < 1f }
    /** The full map fills the screen but for a hair, and takes touches. */
    val isSettled by derivedStateOf { isShown && !isClosing && box.value > 0.97f }
    /**
     * How many of the [MapControlPart]s exist, seen or not. They are set up one per frame once the box
     * is at rest and before they fade in, and go the same way when it is at rest on the card: all at
     * once they cost several frames' time, and a moving box would show even one.
     */
    var controlParts by mutableIntStateOf(0)
        private set
    val hasPins by derivedStateOf { controlParts > MapControlPart.PINS }

    /** Called with every value of the box, in the frame that shows it. */
    var onBox: (Float) -> Unit = {}
    private var job: Job? = null

    /** Where the next opening grows from. Ignored while the map is still on its way. */
    fun from(source: MapOrigin) {
        if (!isShown) origin = source
    }

    fun open(reduceMotion: Boolean) {
        val speed = box.velocity
        isShown = true
        isClosing = false
        run {
            if (reduceMotion) {
                if (box.value < 1f) fade.snapTo(0f)
                listOf(box, labels, pin, buttons, panels).forEach { it.snapTo(1f) }
                controlParts = MapControlPart.COUNT
                fade.animateTo(1f, tween(REDUCED_MS))
                isWeatherDue = true
                return@run
            }
            // Reversed half-way, the rest of the sequence is as much shorter
            val left = 1f - box.value
            fun after(ms: Int) = (ms * left).toInt()
            launch {
                box.animateTo(1f, BoxSpring, speed) { onBox(value) }
                while (controlParts < MapControlPart.COUNT) withFrameNanos { controlParts++ }
            }
            launch { page.animateTo(0f, tween(70, after(20), LinearEasing)) }
            launch { labels.animateTo(1f, tween(350, after(150), LinearEasing)) }
            launch { buttons.animateTo(1f, tween(200, after(530))) }
            launch { panels.animateTo(1f, tween(200, after(830))) }
            pin.animateTo(1f, tween(80, after(780), LinearEasing))
            isWeatherDue = true
        }
    }

    fun close(reduceMotion: Boolean) {
        if (!isShown) return
        val speed = box.velocity
        isClosing = true
        isWeatherDue = false
        run {
            if (reduceMotion) {
                page.snapTo(1f)
                fade.animateTo(0f, tween(REDUCED_MS))
                listOf(box, labels, pin, buttons, panels).forEach { it.snapTo(0f) }
                fade.snapTo(1f)
            } else {
                val controls = maxOf(buttons.value, panels.value)
                val wait = (CONTROLS_OUT_MS * controls).toInt()
                coroutineScope {
                    val controlsOut = launch { buttons.animateTo(0f, tween(wait)) }
                    launch { panels.animateTo(0f, tween(wait)) }
                    launch { page.animateTo(1f, tween(160, wait + 80, LinearEasing)) }
                    launch { labels.animateTo(0f, tween(300, wait + 50, LinearEasing)) }
                    launch { pin.animateTo(0f, tween(320, wait + 75, LinearEasing)) }
                    // Turns round at once when reversed half-way, after the controls when it was open
                    controlsOut.join()
                    box.animateTo(0f, BoxSpring, if (wait > 0) 0f else speed) { onBox(value) }
                }
                while (controlParts > 0) withFrameNanos { controlParts-- }
            }
            isShown = false
            isClosing = false
            controlParts = 0
        }
    }

    private fun run(block: suspend CoroutineScope.() -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancel()
            block()
        }
    }

    private companion object {
        const val CONTROLS_OUT_MS = 280
        const val REDUCED_MS = 180
        /** Ends within a pixel of the target; the usual threshold would leave a visible jump. */
        val BoxSpring: AnimationSpec<Float> = spring(Spring.DampingRatioNoBouncy, stiffness = 484f, visibilityThreshold = 0.0004f)
    }
}

@Composable
internal fun rememberMapMorph(): MapMorph {
    val scope = rememberCoroutineScope()
    return remember { MapMorph(scope) }
}

/** The map's window on the page. Outside of it touches go to the page below. */
internal fun Modifier.mapWindow(morph: MapMorph, fadesIntoOrigin: () -> Boolean): Modifier = graphicsLayer {
    val t = morph.box.value
    val origin = morph.origin
    alpha = morph.fade.value * if (fadesIntoOrigin()) (t / 0.3f).coerceIn(0f, 1f) else 1f
    if (t < 1f && origin != null) {
        clip = true
        shape = WindowShape(
            MapMorphMath.box(origin.visible, size, t),
            MapMorphMath.corner(origin.cornerRadius.toPx(), t)
        )
    } else {
        clip = false
    }
}

/** Keeps the ground in the middle of the card in the middle of the growing window. */
internal fun Modifier.mapShift(morph: MapMorph): Modifier = graphicsLayer {
    val origin = morph.origin ?: return@graphicsLayer
    val shift = MapMorphMath.shift(origin.bounds, size, morph.box.value)
    translationX = floor(shift.x + 0.5f)
    translationY = floor(shift.y + 0.5f)
}

/**
 * Everything on the page that makes way for the map.
 *
 * The page is many screens long, and a layer with an alpha gets a picture of all of it: far too much for
 * one frame. This one has a picture of what the screen shows of it, taken when the fade begins and
 * then only drawn paler or stronger, on the way back as well. A page beside the screen needs none.
 */
@Composable
internal fun Modifier.fadesBehindMap(morph: MapMorph): Modifier {
    val epoch = LocalHdrLight.current.layerEpoch
    val picture = key(epoch) { rememberGraphicsLayer() }
    val fade = remember(picture) { PageFade(picture) }
    // The layers around it keep the fade from recording anything but itself
    return onPlaced { fade.page = it }
        .graphicsLayer {}
        .drawWithContent { fade.run { draw(morph.page.value, isWanted = morph.isClosing) } }
        .graphicsLayer {}
}

private class PageFade(private val picture: GraphicsLayer) {
    var page: LayoutCoordinates? = null
    /** The part of the page in the picture. Null while there is none. */
    private var shown: IntRect? = null

    /** [isWanted] is whether the page is about to come back. */
    fun ContentDrawScope.draw(alpha: Float, isWanted: Boolean) {
        val page = page?.takeIf { it.isAttached }
        // Asked for in every frame: a page can still be scrolled beside the window
        val part = page?.let { MapMorphMath.partOnScreen(it.positionInRoot(), size, it.findRootCoordinates().size.toSize()) }
        // Beside the screen it is drawn all the same, for nothing: whatever nobody draws the renderer
        // forgets, and it would all have to be recorded anew when the fade ends
        if (alpha >= 1f || part == null || part.isEmpty) {
            shown = null
            drawContent()
            return
        }
        if (part != shown) {
            shown = part
            picture.record(size = part.size) {
                translate(-part.left.toFloat(), -part.top.toFloat()) { this@draw.drawContent() }
            }
            picture.topLeft = part.topLeft
        }
        // A texture, which a new alpha does not paint again. Out of sight there is none: the map needs the
        // room. It is painted anew under the map, before the way back begins
        picture.compositingStrategy = if (alpha > 0f || isWanted) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        picture.alpha = alpha
        drawLayer(picture)
    }
}

private data class WindowShape(val rect: Rect, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        if (radius <= 0f) Outline.Rectangle(rect) else Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}
