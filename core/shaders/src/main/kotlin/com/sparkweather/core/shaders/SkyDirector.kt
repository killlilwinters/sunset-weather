package com.sparkweather.core.shaders

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.sparkweather.core.model.WeatherSceneState
import kotlin.math.abs

/**
 * Which sky is asked for right now. Whoever knows where the pages are fills it on every tick of the
 * sky, outside composition: reading the pager there would compose the whole screen on every frame.
 */
class SkyAim internal constructor() {
    internal var from: WeatherSceneState? = null
    internal var to: WeatherSceneState? = null
    internal var progress = 1f
    internal var isBetween = false
    internal var place: Any? = null
    internal var mayPlay = true

    /**
     * The sky of [scene] alone. [place] names where that is, such as a city. If the weather of the
     * same place has changed, or [arrivesByMoving] (pages are on their way there), the sky changes
     * to it in its own time. Another place without movement is a jump, and is shown at once.
     */
    fun rest(scene: WeatherSceneState, place: Any? = null, arrivesByMoving: Boolean = false) {
        from = scene
        to = scene
        progress = 1f
        isBetween = false
        this.place = place
        mayPlay = arrivesByMoving
    }

    /** Two pages side by side, [fraction] of the way from the [left] one to the [right] one. */
    fun between(left: WeatherSceneState, right: WeatherSceneState, fraction: Float) {
        from = left
        to = right
        progress = fraction.coerceIn(0f, 1f)
        isBetween = true
        place = null
        mayPlay = true
    }
}

/**
 * Decides what the sky shows at each tick: the weather [SkyTransition] makes of where the pages
 * are, or, when the weather changes with nothing moving, the same change on a clock.
 */
internal class SkyDirector {
    /** The sky to draw. */
    val frame = SkyFrame()

    private val transition = SkyTransition()
    private var from: WeatherSceneState? = null
    private var to: WeatherSceneState? = null
    private var progress = 1f
    private var place: Any? = null

    // A change that runs by itself: [progress] goes from clockFrom to clockGoal
    private var clockGoal = Float.NaN
    private var clockFrom = 0f
    private var clockStart = 0f
    private var clockLength = 0f

    // A change that began in the middle of another: from the sky as it was then to the one asked for
    private val frozen = SkyFrame()
    private val wanted = SkyFrame()
    private var settleStart = Float.NaN

    /** Where the right-hand page begins, as a fraction of the width; 1 and more while there is none. */
    var rightPageFrom = 2f
        private set

    /** Whether it snows in the scenes of the page on the left, or the only one, and on the right. */
    var snowsOnLeft = false
        private set
    var snowsOnRight = false
        private set

    /** Moves when rain or snow starts, for whoever sleeps while the sky is dry. */
    var precipStarts by mutableIntStateOf(0)
        private set
    private var wasFalling = false

    /** True while the sky is not simply that of one scene. */
    val isChanging: Boolean get() = from != to || !settleStart.isNaN()

    /** A fast-moving disc needs a fresh picture on every display frame, including after release. */
    val crossesHorizon: Boolean get() {
        val a = from ?: return false
        val b = to ?: return false
        return SkyDisc.isMoon(a) != SkyDisc.isMoon(b)
    }

    /** True if the sky at rest is [scene]'s. */
    fun isAt(scene: WeatherSceneState): Boolean = !isChanging && to == scene

    /** [scene] at once, with no change to see. */
    fun snapTo(scene: WeatherSceneState, place: Any? = this.place) {
        from = scene
        to = scene
        progress = 1f
        this.place = place
        clockGoal = Float.NaN
        settleStart = Float.NaN
        frame.set(scene)
        noteWeather(scene, scene, 2f)
    }

    fun snapTo(aim: SkyAim) {
        val scene = (if (aim.isBetween && aim.progress < 0.5f) aim.from else aim.to) ?: return
        snapTo(scene, aim.place)
    }

    /** Starts a plain change to [scene], see [SkyFrame.setBetween]. For Reduce Motion. */
    fun changePlainlyTo(scene: WeatherSceneState, now: Float) {
        frozen.copyFrom(frame)
        from = scene
        to = scene
        progress = 1f
        clockGoal = Float.NaN
        settleStart = now
    }

    /** The sky at [now], in seconds of any clock that only runs forward. */
    fun advance(aim: SkyAim, now: Float, settleSeconds: Float = SETTLE_S) {
        val a = aim.from ?: return
        val b = aim.to ?: return
        val from = this.from
        val to = this.to
        if (from == null || to == null) return snapTo(aim)

        if (aim.isBetween) {
            val isSamePair = from == a && to == b || from == b && to == a
            // At rest, or passing a page between two ticks of a fast swipe
            val isNextTo = from == to && (to == a || to == b) || isAtEnd() && (resting() == a || resting() == b)
            val sharesScene = from == a || from == b || to == a || to == b
            if (!isSamePair && !isNextTo && !sharesScene || !settleStart.isNaN() && !isSamePair) freeze(now)
            this.from = a
            this.to = b
            progress = aim.progress
            clockGoal = Float.NaN
            place = null
        } else if (!(from == to && to == b)) {
            val isSamePlace = place != null && place == aim.place
            when {
                // Not by moving there, and not the weather of this place: a jump
                from == to && !aim.mayPlay && !isSamePlace -> return snapTo(b, aim.place)
                from == b || to == b -> runTo(if (to == b) 1f else 0f, now)
                isAtEnd() -> {
                    this.from = resting()
                    this.to = b
                    progress = 0f
                    clockGoal = Float.NaN
                    runTo(1f, now)
                }
                else -> {
                    freeze(now)
                    this.from = b
                    this.to = b
                    progress = 1f
                    clockGoal = Float.NaN
                }
            }
        }
        if (!aim.isBetween) place = aim.place

        if (!clockGoal.isNaN()) {
            val done = if (clockLength <= 0f) 1f else ((now - clockStart) / clockLength).coerceIn(0f, 1f)
            progress = clockFrom + (clockGoal - clockFrom) * done
            if (done >= 1f) clockGoal = Float.NaN
        }
        // At rest again
        if (clockGoal.isNaN() && !aim.isBetween && this.from != this.to && isAtEnd()) {
            val scene = resting()
            this.from = scene
            this.to = scene
            progress = 1f
        }

        val left = this.from ?: return
        val right = this.to ?: return
        if (settleStart.isNaN()) {
            transition.blend(left, right, progress, frame)
        } else {
            val k = (now - settleStart) / settleSeconds
            transition.blend(left, right, progress, wanted)
            if (k >= 1f) {
                settleStart = Float.NaN
                frame.copyFrom(wanted)
            } else {
                frame.setBetween(frozen, wanted, k.coerceAtLeast(0f))
            }
        }
        noteWeather(left, right, if (aim.isBetween) 1f - aim.progress else 2f)
    }

    private fun isAtEnd(): Boolean = progress <= 0f || progress >= 1f

    private fun resting(): WeatherSceneState? = if (progress <= 0f) from else to

    private fun runTo(goal: Float, now: Float) {
        if (clockGoal == goal) return
        val left = from ?: return
        val right = to ?: return
        clockGoal = goal
        clockFrom = progress
        clockStart = now
        clockLength = abs(goal - progress) * SkyTransition.durationMs(left, right) / 1000f
    }

    private fun freeze(now: Float) {
        frozen.copyFrom(frame)
        settleStart = now
    }

    private fun noteWeather(left: WeatherSceneState, right: WeatherSceneState, rightFrom: Float) {
        rightPageFrom = rightFrom
        // With one page only, what counts is the weather it is on its way to
        snowsOnLeft = snows(if (rightFrom >= 1f && clockGoal != 0f) right else left)
        snowsOnRight = snows(right)
        val isFalling = frame.precip > PRECIP_SEEN
        if (isFalling && !wasFalling) precipStarts++
        wasFalling = isFalling
    }

    private fun snows(scene: WeatherSceneState): Boolean = scene.condition.isSnow && scene.precipIntensity > PRECIP_SEEN

    companion object {
        /** Less than this does not fall, as in [PrecipitationSimulation]. */
        const val PRECIP_SEEN = 0.05f

        /** Time for a change that began in the middle of another, and for one under Reduce Motion. */
        const val SETTLE_S = 0.6f
        const val PLAIN_S = 0.32f
    }
}
