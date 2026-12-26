package com.sparkweather.core.shaders

import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherSceneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class SkyTransitionTest {
    private val transition = SkyTransition()
    private val scenes = WeatherCondition.entries.map { it.toSceneState() } +
        // A forecast that says night with the sun still up, rain at night, and a thin crescent
        WeatherCondition.CLEAR_NIGHT.toSceneState().copy(solarElevationDeg = 3f) +
        WeatherCondition.HEAVY_RAIN.toSceneState().copy(solarElevationDeg = -20f, precipIntensity = 0.4f) +
        WeatherCondition.CLEAR_DAY.toSceneState(moonPhase = 0.05f).copy(cloudCover = 0.6f, windSpeed = 1.2f)

    private fun at(a: WeatherSceneState, b: WeatherSceneState, p: Float) = SkyFrame().also { transition.blend(a, b, p, it) }
    private fun at(a: WeatherCondition, b: WeatherCondition, p: Float) = at(a.toSceneState(), b.toSceneState(), p)
    private fun steps(n: Int = 400) = (0..n).map { it / n.toFloat() }

    private fun SkyFrame.numbers(): FloatArray = floatArrayOf(
        solarElevationDeg / 90f, cloudCover, precip, wind, snow, storm, fog, lightningFlash, moonPhase, clarity,
        discX, discY, discLight, if (discIsSun) 1f else 0f, discShown, glowTop, glowBottom, glowCurve,
        if (hasLightning) 1f else 0f
    ) + ramp + plainRamp

    private fun assertSame(what: String, a: SkyFrame, b: SkyFrame, tolerance: Float) {
        val x = a.numbers()
        val y = b.numbers()
        for (i in x.indices) assertEquals("$what, number $i", x[i], y[i], tolerance)
    }

    @Test
    fun atBothEndsItIsExactlyTheSceneAtRest() {
        for (a in scenes) for (b in scenes) {
            assertSame("start", SkyFrame().apply { set(a) }, at(a, b, 0f), 0f)
            assertSame("end", SkyFrame().apply { set(b) }, at(a, b, 1f), 0f)
        }
    }

    @Test
    fun aSceneAtRestIsWhatTheSkyUsedToBeGiven() {
        for (scene in scenes) {
            val frame = SkyFrame().apply { set(scene) }
            val disc = SkyDisc.of(scene)
            assertEquals(disc.x, frame.discX, 0f)
            assertEquals(disc.y, frame.discY, 0f)
            assertEquals(disc.light, frame.discLight, 0f)
            assertEquals(disc.isSun, frame.discIsSun)
            assertEquals(disc.isShown, frame.discShown == 1f)
            assertEquals(nightClarity(scene), frame.clarity, 0f)
            assertTrue(frame.ramp.contentEquals(SkyRamp.of(scene.condition, frame.clarity)))
            assertTrue(frame.plainRamp.contentEquals(SkyRamp.of(scene.condition, 0f)))
        }
    }

    @Test
    fun theWayBackIsTheWayThereBackwards() {
        for (a in scenes) for (b in scenes) for (p in steps(40)) {
            assertSame("${a.condition} ${b.condition} $p", at(a, b, p), at(b, a, 1f - p), 1e-4f)
        }
    }

    @Test
    fun nothingJumpsOnTheWay() {
        for (a in scenes) for (b in scenes) {
            var before = at(a, b, 0f)
            for (p in steps().drop(1)) {
                val now = at(a, b, p)
                val x = before.numbers()
                val y = now.numbers()
                val what = "${a.condition} to ${b.condition} at $p"
                // The sun and the moon may trade places, but only while their light is out
                if (before.discIsSun != now.discIsSun) {
                    assertTrue("$what: ${before.discLight} ${now.discLight}", before.discLight < 0.02f && now.discLight < 0.02f)
                } else {
                    assertTrue(what, hypot(now.discX - before.discX, now.discY - before.discY) < 0.02f)
                }
                for (i in x.indices) {
                    // Position and visibility belong to the body, which only switches in darkness.
                    if (i == 13 || i == 18 || (i == 10 || i == 11 || i == 14) && before.discIsSun != now.discIsSun) continue
                    // The light of the sun or moon and the dark of a clear night come and go within
                    // a short part of the way: steep, but in many steps
                    assertTrue("$what, number $i: ${x[i]} ${y[i]}", abs(x[i] - y[i]) < if (i == 12 || i == 9) 0.08f else 0.03f)
                }
                before = now
            }
        }
    }

    @Test
    fun hiddenMoonNeverBorrowsTheSunsVisibility() {
        val sun = WeatherCondition.CLEAR_DAY.toSceneState()
        val night = WeatherCondition.CLEAR_NIGHT.toSceneState().copy(cloudCover = 0.95f)
        for ((a, b) in listOf(sun to night, night to sun)) {
            val start = at(a, b, 0f)
            val end = at(a, b, 1f)
            for (p in steps()) {
                val plain = SkyFrame().apply { setBetween(start, end, p) }
                for (frame in listOf(at(a, b, p), plain)) {
                    assertEquals("at $p", if (frame.discIsSun) 1f else 0f, frame.discShown, 0f)
                }
            }
        }
    }

    @Test
    fun rainAndSnowFallOnlyFromTheCloudsTheyCameWith() {
        for (a in scenes) for (b in scenes) for (p in steps()) {
            val frame = at(a, b, p)
            val sameKind = a.condition.isSnow == b.condition.isSnow
            val shared = if (sameKind) minOf(a.precipIntensity, b.precipIntensity) else 0f
            if (frame.precip <= shared + 0.03f) continue
            // More falls than both skies have in common: the clouds are those of the wetter one
            val wetter = if (a.precipIntensity - shared > 0.03f && b.precipIntensity - shared > 0.03f) {
                if (frame.isSnowing == a.condition.isSnow) a else b
            } else if (a.precipIntensity > b.precipIntensity) a else b
            val what = "${a.condition} to ${b.condition} at $p"
            assertEquals(what, wetter.cloudCover, frame.cloudCover, 1e-4f)
            assertEquals(what, wetter.condition.isSnow, frame.isSnowing)
        }
    }

    @Test
    fun fromSunsetToAStormAtNightEverythingComesInOrder() {
        val a = WeatherCondition.SUNSET
        val b = WeatherCondition.THUNDERSTORM
        fun first(isThere: (SkyFrame) -> Boolean) = steps().first { isThere(at(a, b, it)) }
        val sunGone = first { !it.discIsSun }
        val dark = first { it.solarElevationDeg < -8f }
        val cloudsHalfIn = first { it.cloudCover > 0.66f }
        val cloudsIn = first { it.cloudCover > 0.95f }
        val rain = first { it.precip > 0.05f }
        assertTrue("$sunGone $dark $cloudsHalfIn $cloudsIn $rain", sunGone < dark && dark < cloudsIn && sunGone < cloudsHalfIn && cloudsIn <= rain)
        assertTrue("each step has room: $sunGone $cloudsIn $rain", sunGone > 0.08f && cloudsIn - sunGone > 0.2f && rain < 0.92f)
        // And back: the rain stops, the clouds clear, and only then does the sun come up
        fun firstBack(isThere: (SkyFrame) -> Boolean) = steps().first { isThere(at(b, a, it)) }
        val dry = firstBack { it.precip < 0.05f }
        val clearing = firstBack { it.cloudCover < 0.95f }
        val sunUp = firstBack { it.discIsSun }
        assertTrue("$dry $clearing $sunUp", dry <= clearing && clearing < sunUp)
        for (p in steps()) assertFalse(at(a, b, p).hasLightning && p < 1f)
    }

    @Test
    fun highNoonSunClimbsOverSeveralFramesEvenOnAFastSwipe() {
        val day = WeatherCondition.CLEAR_DAY.toSceneState().copy(solarElevationDeg = 80f)
        val night = WeatherCondition.CLEAR_NIGHT.toSceneState().copy(solarElevationDeg = -25f)
        val frames = (0..30).map { at(night, day, it / 30f) }.filter { it.discIsSun }
        assertTrue(frames.size >= 12)
        for ((a, b) in frames.zipWithNext()) {
            assertTrue("${a.discY} to ${b.discY}", abs(a.discY - b.discY) < 0.09f)
        }
    }

    @Test
    fun theSunSetsAlongItsOwnPathAndNotStraightAcross() {
        val day = WeatherCondition.CLEAR_DAY.toSceneState()
        val night = WeatherCondition.CLEAR_NIGHT.toSceneState()
        var lowest = 0f
        for (p in steps()) {
            val frame = at(day, night, p)
            if (!frame.discIsSun) {
                assertEquals(SkyDisc.MOON_X, frame.discX, 0f)
                assertEquals(SkyDisc.MOON_Y, frame.discY, 0f)
                continue
            }
            // Where the sun is, is where it would be at rest at some height
            val same = (-40..2080).any {
                val rest = SkyDisc.of(day.copy(solarElevationDeg = it / 40f, cloudCover = frame.cloudCover))
                hypot(rest.x - frame.discX, rest.y - frame.discY) < 0.004f
            }
            assertTrue("at $p: ${frame.discX} ${frame.discY}", same)
            lowest = maxOf(lowest, frame.discY)
        }
        assertTrue("$lowest", lowest > SkyDisc.LOW_SUN_Y + 0.08f)
    }

    @Test
    fun cloudsThinOutAllTheWayWhenNothingElseChanges() {
        val cloudy = WeatherCondition.CLEAR_DAY.toSceneState().copy(cloudCover = 0.9f)
        val clear = WeatherCondition.CLEAR_DAY.toSceneState().copy(cloudCover = 0.1f)
        var before = 0.9f
        for (p in steps(50).drop(1)) {
            val cover = at(cloudy, clear, p).cloudCover
            assertTrue("$p: $cover after $before", cover < before)
            before = cover
        }
        assertTrue(at(cloudy, clear, 0.1f).cloudCover < 0.86f)
        assertEquals(0.5f, at(cloudy, clear, 0.5f).cloudCover, 1e-4f)
    }

    @Test
    fun rainTurnsToSnowWithADryMomentBetween() {
        val a = WeatherCondition.HEAVY_RAIN
        val b = WeatherCondition.SNOW
        val change = steps().filter { at(a, b, it).isSnowing != at(a, b, (it - 0.0025f).coerceAtLeast(0f)).isSnowing }
        assertEquals(1, change.size)
        assertEquals(0f, at(a, b, change[0]).precip, 0f)
        assertTrue(at(a, b, 0.05f).precip > 0.5f && at(a, b, 0.95f).precip > 0.4f)
    }

    @Test
    fun alikeSkiesStayAlike() {
        val a = WeatherCondition.HEAVY_RAIN.toSceneState()
        val b = a.copy(cloudCover = 0.91f, precipIntensity = 0.85f, windSpeed = 0.9f)
        for (p in steps(50)) {
            val frame = at(a, b, p)
            assertTrue(frame.cloudCover in 0.88f..0.91f && frame.precip in 0.85f..0.92f && frame.wind in 0.9f..1f)
            assertTrue(frame.ramp.contentEquals(SkyRamp.of(a.condition, 0f)))
        }
        assertTrue(SkyTransition.durationMs(a, b) < 1000f)
        assertTrue(SkyTransition.durationMs(WeatherCondition.SUNSET.toSceneState(), WeatherCondition.THUNDERSTORM.toSceneState()) > 2000f)
    }

    @Test
    fun aPlainChangeEndsWhereItShould() {
        for (a in scenes) for (b in scenes) {
            val from = SkyFrame().apply { set(a) }
            val to = SkyFrame().apply { set(b) }
            val to2 = SkyFrame().apply { set(b) }.apply { hasLightning = to.hasLightning }
            assertSame("start", from, SkyFrame().apply { setBetween(from, to, 0f) }, 0f)
            assertSame("end", to2, SkyFrame().apply { setBetween(from, to, 1f) }, 0f)
            val half = SkyFrame().apply { setBetween(from, to, 0.5f) }
            if (from.discIsSun != to.discIsSun) assertEquals(0f, half.discLight, 0f)
            if (from.isSnowing != to.isSnowing) assertEquals(0f, half.precip, 0f)
        }
    }
}
