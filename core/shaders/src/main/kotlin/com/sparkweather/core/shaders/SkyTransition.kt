package com.sparkweather.core.shaders

import com.sparkweather.core.model.WeatherSceneState
import com.sparkweather.core.shaders.SkyMath.mix
import com.sparkweather.core.shaders.SkyMath.smoothstep
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The weather on the way from one scene to another. Not a fade between two pictures: each value of
 * the sky moves on its own part of the way, in the order weather really changes in.
 *
 * From the clearer of the two skies to the other one:
 *  1. Rain or snow that the clearer sky has more of stops.
 *  2. The light changes: the sun or moon moves, and the sky takes the colours of the other hour.
 *     This is where the sky is at its most open, so there it can be seen.
 *  3. The clouds gather, with haze, wind and the look of snow or a storm.
 *  4. Only under those clouds, rain or snow that the other sky has more of begins.
 * The other way round is the same film played backwards, so a finger that turns round never makes
 * the picture jump. Steps with nothing to do take no part of the way.
 *
 * One object does for all blends: [blend] keeps nothing between calls and allocates nothing.
 */
internal class SkyTransition {
    // Where each step begins and ends, from the clearer sky (0) to the other (1)
    private var dryBy = 0f
    private var lightFrom = 0f
    private var lightTo = 1f
    private var cloudsFrom = 0f
    private var cloudsTo = 1f
    private var wetFrom = 1f

    /** The sky [p] of the way from [a] to [b]. At 0 and 1 it is exactly theirs. */
    fun blend(a: WeatherSceneState, b: WeatherSceneState, p: Float, out: SkyFrame) {
        if (p <= 0f || a == b) return out.set(a)
        if (p >= 1f) return out.set(b)
        val aIsClearer = isClearer(a, b)
        val x = if (aIsClearer) a else b
        val y = if (aIsClearer) b else a
        val q = if (aIsClearer) p else 1f - p
        plan(x, y)

        val light = part(lightFrom, lightTo, q)
        val clouds = part(cloudsFrom, cloudsTo, q)

        val xSnow = flag(x.condition.isSnow)
        val ySnow = flag(y.condition.isSnow)
        // Rain into rain goes on falling; rain into snow stops first
        val shared = if (xSnow == ySnow) min(x.precipIntensity, y.precipIntensity) else 0f
        out.precip = shared +
            (x.precipIntensity - shared) * (1f - part(0f, dryBy, q)) +
            (y.precipIntensity - shared) * part(wetFrom, 1f, q)

        out.solarElevationDeg = elevationAt(x, y, light)
        out.moonPhase = mix(x.moonPhase, y.moonPhase, light)
        out.cloudCover = mix(x.cloudCover, y.cloudCover, clouds)
        out.wind = mix(x.windSpeed, y.windSpeed, clouds)
        out.snow = mix(xSnow, ySnow, clouds)
        out.storm = mix(flag(x.condition.isStorm), flag(y.condition.isStorm), clouds)
        out.fog = mix(flag(x.condition.isFog), flag(y.condition.isFog), clouds)
        out.lightningFlash = 0f
        out.hasLightning = false
        val canBeClear = mix(flag(SkyDisc.isCalledNight(x)), flag(SkyDisc.isCalledNight(y)), clouds)
        out.clarity = nightClarity(canBeClear, out.solarElevationDeg, out.cloudCover)
        placeDisc(x, y, light, out)
        // Clouds can fade a shared disc. At sunset the bodies trade while dark, so the
        // incoming moon must never inherit visibility from a sunny afternoon (or vice versa).
        out.discShown = if (SkyDisc.isMoon(x) == SkyDisc.isMoon(y)) {
            mix(flag(SkyDisc.isShown(x)), flag(SkyDisc.isShown(y)), clouds)
        } else {
            val source = if (out.discIsSun == SkyDisc.isMoon(x)) y else x
            flag(SkyDisc.isShown(source))
        }

        // Between the two: the clearer sky's weather in the other sky's light
        val xGlow = glowOf(x, x.solarElevationDeg)
        val midGlow = glowOf(x, y.solarElevationDeg)
        val yGlow = glowOf(y, y.solarElevationDeg)
        out.glowTop = mix(mix(SkyGlow.TOP[xGlow], SkyGlow.TOP[midGlow], light), SkyGlow.TOP[yGlow], clouds)
        out.glowBottom = mix(mix(SkyGlow.BOTTOM[xGlow], SkyGlow.BOTTOM[midGlow], light), SkyGlow.BOTTOM[yGlow], clouds)
        out.glowCurve = mix(mix(SkyGlow.CURVE[xGlow], SkyGlow.CURVE[midGlow], light), SkyGlow.CURVE[yGlow], clouds)
        val xRamp = SkyRamp.kindOf(x.condition)
        val midRamp = rampBetween(x, y)
        val yRamp = SkyRamp.kindOf(y.condition)
        for (i in 0 until SkyRamp.SIZE) {
            out.ramp[i] = mix(
                mix(SkyRamp.tone(xRamp, i, out.clarity), SkyRamp.tone(midRamp, i, out.clarity), light),
                SkyRamp.tone(yRamp, i, out.clarity),
                clouds
            )
            out.plainRamp[i] = mix(mix(SkyRamp.tone(xRamp, i, 0f), SkyRamp.tone(midRamp, i, 0f), light), SkyRamp.tone(yRamp, i, 0f), clouds)
        }
    }

    /** Divides the way among the steps that have something to do, by how much each has to do. */
    private fun plan(x: WeatherSceneState, y: WeatherSceneState) {
        val sameKind = x.condition.isSnow == y.condition.isSnow
        val shared = if (sameKind) min(x.precipIntensity, y.precipIntensity) else 0f
        val dry = share(x.precipIntensity - shared, PRECIP_SHARE)
        val wet = share(y.precipIntensity - shared, PRECIP_SHARE)
        val light = share(lightChange(x, y), 1f)
        val clouds = share(cloudChange(x, y), 1f)
        val all = dry + light + clouds + wet
        if (all <= 0f) {
            dryBy = 1f; lightFrom = 0f; lightTo = 1f; cloudsFrom = 0f; cloudsTo = 1f; wetFrom = 0f
            return
        }
        dryBy = dry / all
        val lightEnd = dryBy + light / all
        wetFrom = 1f - wet / all
        // The clouds start to gather while the light still changes, or the weather would stop and
        // go between the two. Rain never shares its part with either.
        val overlap = OVERLAP * min(lightEnd - dryBy, wetFrom - lightEnd)
        lightFrom = dryBy
        lightTo = lightEnd + overlap
        cloudsFrom = lightEnd - overlap
        cloudsTo = wetFrom
        // A step with nothing to do: what little differs goes along with all the rest
        if (light == 0f) { lightFrom = if (clouds > 0f) cloudsFrom else 0f; lightTo = if (clouds > 0f) cloudsTo else 1f }
        if (clouds == 0f) { cloudsFrom = dryBy; cloudsTo = wetFrom }
        if (dry == 0f) dryBy = 1f
        if (wet == 0f) wetFrom = 0f
    }

    /**
     * The sun follows its own path down to the horizon, and the moon takes its place only once the
     * sun is gone: at the change the light is out, so nothing is seen to jump.
     */
    private fun placeDisc(x: WeatherSceneState, y: WeatherSceneState, light: Float, out: SkyFrame) {
        val elevation = out.solarElevationDeg
        val open = SkyDisc.openness(out.cloudCover)
        val xIsMoon = SkyDisc.isMoon(x)
        val yIsMoon = SkyDisc.isMoon(y)
        if (!xIsMoon && !yIsMoon) {
            val height = mix(SkyDisc.visibleHeight(x.solarElevationDeg), SkyDisc.visibleHeight(y.solarElevationDeg), light)
            return placeSun(height, open, mix(x.dayProgress, y.dayProgress, light), 1f, out)
        }
        if (xIsMoon && yIsMoon) {
            val asX = SkyDisc.moonLight(elevation, open, SkyDisc.isCalledNight(x))
            val asY = SkyDisc.moonLight(elevation, open, SkyDisc.isCalledNight(y))
            return placeMoon(mix(asX, asY, light), out)
        }
        val day = if (xIsMoon) y else x
        val night = if (xIsMoon) x else y
        val u = if (xIsMoon) 1f - light else light
        val setAt = sunsetAt(day, night)
        if (u < setAt) {
            val sinking = mix(SkyDisc.visibleHeight(day.solarElevationDeg), SkyDisc.HORIZON, u / setAt)
            placeSun(sinking, open, day.dayProgress, 1f - smoothstep(setAt - DARK_SPAN, setAt, u), out)
        } else {
            val risen = SkyDisc.moonLight(night.solarElevationDeg, open, SkyDisc.isCalledNight(night))
            placeMoon(risen * smoothstep(setAt, setAt + MOONRISE_SPAN, u), out)
        }
    }

    /**
     * The height of the sun, which the sky takes its darkness from. Between a day and a night it
     * is at the horizon just when the sun is seen to go down.
     */
    private fun elevationAt(x: WeatherSceneState, y: WeatherSceneState, light: Float): Float {
        val xIsMoon = SkyDisc.isMoon(x)
        if (xIsMoon == SkyDisc.isMoon(y)) return mix(x.solarElevationDeg, y.solarElevationDeg, light)
        val day = if (xIsMoon) y else x
        val night = if (xIsMoon) x else y
        // A forecast may say night with the sun still up: nothing to cross then
        if (night.solarElevationDeg >= SkyDisc.HORIZON) return mix(x.solarElevationDeg, y.solarElevationDeg, light)
        val u = if (xIsMoon) 1f - light else light
        val setAt = sunsetAt(day, night)
        return if (u < setAt) {
            mix(day.solarElevationDeg, SkyDisc.HORIZON, u / setAt)
        } else {
            mix(SkyDisc.HORIZON, night.solarElevationDeg, (u - setAt) / (1f - setAt))
        }
    }

    /** Where the sun's height crosses the horizon by itself, if that is not too near either end. */
    private fun sunsetAt(day: WeatherSceneState, night: WeatherSceneState): Float {
        val fall = day.solarElevationDeg - night.solarElevationDeg
        return (if (fall > 0.001f) (day.solarElevationDeg - SkyDisc.HORIZON) / fall else 0.5f).coerceIn(SET_EARLIEST, SET_LATEST)
    }

    private fun placeSun(elevation: Float, open: Float, dayProgress: Float, lit: Float, out: SkyFrame) {
        val asDay = SkyDisc.asDay(elevation, SkyDisc.storminess(out.storm, out.precip, out.cloudCover, out.snow), out.fog)
        out.discIsSun = true
        out.discX = SkyDisc.sunX(elevation, open, asDay, dayProgress)
        out.discY = SkyDisc.sunY(elevation, open, asDay, dayProgress)
        out.discLight = SkyDisc.sunLight(elevation, open) * lit
    }

    private fun placeMoon(light: Float, out: SkyFrame) {
        out.discIsSun = false
        out.discX = SkyDisc.MOON_X
        out.discY = SkyDisc.MOON_Y
        out.discLight = light
    }

    private fun glowOf(weather: WeatherSceneState, elevation: Float): Int = SkyGlow.of(
        elevation, weather.cloudCover, weather.precipIntensity,
        flag(weather.condition.isSnow), flag(weather.condition.isStorm), flag(weather.condition.isFog)
    )

    companion object {
        /** Rain starting or stopping takes less of the way than a whole change of light or cloud. */
        private const val PRECIP_SHARE = 0.55f

        /** A step with little to do still takes this much of a full step's part of the way. */
        private const val LEAST_SHARE = 0.45f

        /** Below this a difference is not a step of its own. */
        private const val NOTHING = 0.03f

        /** How far the changes of light and of cloud run into each other, of the shorter of the two. */
        private const val OVERLAP = 0.3f

        /** The sun is down no earlier and no later than this in the change of light, so both it and the moon have time. */
        private const val SET_EARLIEST = 0.3f
        private const val SET_LATEST = 0.7f

        /** How long before sunset the sun's light fades out, and how long after it the moon's comes in. */
        private const val DARK_SPAN = 0.2f
        private const val MOONRISE_SPAN = 0.3f

        /** Degrees of sun height that count as a whole change of light. */
        private const val FULL_LIGHT_CHANGE_DEG = 30f

        /** This much of the day between two suns is a whole change of light too. */
        private const val FULL_SUN_WAY = 0.5f

        /** Below the first and above the second, the sun's height changes nothing that can be seen. */
        private const val DARKEST_DEG = -14f
        private const val HIGHEST_DEG = 60f

        private fun flag(isOn: Boolean): Float = if (isOn) 1f else 0f

        private fun share(change: Float, full: Float): Float =
            if (change < NOTHING) 0f else full * mix(LEAST_SHARE, 1f, change.coerceAtMost(1f))

        /** Half linear, so that the sky answers the finger at once, and the same from both ends. */
        private fun part(from: Float, to: Float, q: Float): Float {
            if (to <= from) return if (q >= to) 1f else 0f
            val t = ((q - from) / (to - from)).coerceIn(0f, 1f)
            return 0.5f * t + 0.5f * t * t * (3f - 2f * t)
        }

        private fun lightChange(x: WeatherSceneState, y: WeatherSceneState): Float {
            val height = abs(
                x.solarElevationDeg.coerceIn(DARKEST_DEG, HIGHEST_DEG) - y.solarElevationDeg.coerceIn(DARKEST_DEG, HIGHEST_DEG)
            ) / FULL_LIGHT_CHANGE_DEG
            val trade = if (SkyDisc.isMoon(x) != SkyDisc.isMoon(y)) 0.6f else 0f
            val way = if (SkyDisc.isMoon(x) || SkyDisc.isMoon(y)) 0f else abs(x.dayProgress - y.dayProgress) / FULL_SUN_WAY
            return max(max(height, way), trade).coerceAtMost(1f)
        }

        private fun cloudChange(x: WeatherSceneState, y: WeatherSceneState): Float {
            val a = x.condition
            val b = y.condition
            var change = abs(x.cloudCover - y.cloudCover) / 0.5f
            if (a.isSnow != b.isSnow || a.isFog != b.isFog) change = 1f
            if (a.isStorm != b.isStorm) change = max(change, 0.6f)
            if (rampBetween(x, y) != SkyRamp.kindOf(b)) change = max(change, 0.5f)
            return change.coerceAtMost(1f)
        }

        /** The tones of [x]'s weather once the light is [y]'s. Rain, snow and fog keep theirs in any light. */
        fun rampBetween(x: WeatherSceneState, y: WeatherSceneState): Int {
            val own = SkyRamp.kindOf(x.condition)
            val other = SkyRamp.kindOf(y.condition)
            return when {
                !SkyRamp.followsLight(own) -> own
                SkyRamp.followsLight(other) -> other
                SkyDisc.isMoon(y) -> SkyRamp.NIGHT
                own != SkyRamp.NIGHT -> own
                // Morning comes before the weather does
                y.solarElevationDeg > 12f -> SkyRamp.SUNNY
                else -> SkyRamp.SUNSET
            }
        }

        /**
         * Which of two skies the change of light is seen in. It must not depend on which one is
         * called first, or the way there and the way back would differ.
         */
        fun isClearer(a: WeatherSceneState, b: WeatherSceneState): Boolean {
            if (a.cloudCover != b.cloudCover) return a.cloudCover < b.cloudCover
            if (a.precipIntensity != b.precipIntensity) return a.precipIntensity < b.precipIntensity
            if (a.solarElevationDeg != b.solarElevationDeg) return a.solarElevationDeg > b.solarElevationDeg
            if (a.condition != b.condition) return a.condition.ordinal < b.condition.ordinal
            if (a.windSpeed != b.windSpeed) return a.windSpeed < b.windSpeed
            if (a.moonPhase != b.moonPhase) return a.moonPhase < b.moonPhase
            if (a.dayProgress != b.dayProgress) return a.dayProgress < b.dayProgress
            return a.lightningFlash <= b.lightningFlash
        }

        /** How long the change takes when no finger sets its pace, by how much there is to change. */
        fun durationMs(a: WeatherSceneState, b: WeatherSceneState): Float {
            val x = if (isClearer(a, b)) a else b
            val y = if (x === a) b else a
            val sameKind = x.condition.isSnow == y.condition.isSnow
            val precip = if (sameKind) abs(x.precipIntensity - y.precipIntensity) else x.precipIntensity + y.precipIntensity
            val steps = PRECIP_SHARE * precip.coerceAtMost(1f) + lightChange(x, y) + cloudChange(x, y)
            return SHORTEST_MS + PER_STEP_MS * steps
        }

        /** A change of a few per cent glides in this time; a whole change of weather takes two seconds and more. */
        private const val SHORTEST_MS = 500f
        private const val PER_STEP_MS = 900f
    }
}
