package com.sparkweather.app.map

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MapMorphTest {
    private val clock = BroadcastFrameClock()
    private val morph = MapMorph(CoroutineScope(Dispatchers.Unconfined + clock))
    private var ms = 0L

    /** Runs [until] ms further, one frame of 60 a second at a time. */
    private fun run(until: Long, onFrame: () -> Unit = {}) {
        val end = ms + until
        while (ms < end) {
            ms += 16
            clock.sendFrame(ms * 1_000_000)
            // What Android does once a frame, and snapshotFlow waits for
            Snapshot.sendApplyNotifications()
            onFrame()
        }
    }

    @Test
    fun opensInTheOrderOfTheRecording() {
        morph.from(MapOrigin(12.dp))
        morph.open(reduceMotion = false)
        assertTrue(morph.isShown)
        run(190)
        assertTrue("box ${morph.box.value}", morph.box.value in 0.86f..0.96f)
        assertEquals("no controls are set up while the box moves", 0, morph.controlParts)
        assertEquals(0f, morph.page.value, 0f)
        assertEquals(0f, morph.pin.value, 0f)
        assertFalse(morph.isWeatherDue)
        run(320)
        assertEquals(1f, morph.box.value, 0f)
        assertEquals(1f, morph.labels.value, 0.05f)
        assertEquals(0f, morph.panels.value, 0f)
        assertTrue(morph.isCovering)
        run(100)
        assertEquals("all controls are there before the panels fade in", MapControlPart.COUNT, morph.controlParts)
        assertEquals(0f, morph.panels.value, 0f)
        run(500)
        assertEquals(1f, morph.panels.value, 0f)
        assertTrue(morph.isWeatherDue)
    }

    @Test
    fun buildsHiddenPartsOnSeparateFramesBeforeTheyFadeIn() {
        morph.open(false)
        var previous = 0
        run(700) {
            val parts = morph.controlParts
            assertTrue(parts in previous..previous + 1)
            assertEquals(parts > MapControlPart.PINS, morph.hasPins)
            if (parts > previous) {
                assertEquals(1f, morph.box.value, 0f)
                assertEquals(0f, morph.pin.value, 0f)
                assertEquals(0f, morph.panels.value, 0f)
            }
            previous = parts
        }
        assertEquals(MapControlPart.COUNT, previous)
        morph.close(false)
        run(1200) {
            val parts = morph.controlParts
            assertTrue(parts in previous - 1..previous)
            if (parts < previous) assertEquals(0f, morph.box.value, 0f)
            previous = parts
        }
        assertEquals(0, previous)
    }

    @Test
    fun onlyTheOriginalViewCanSeedTheNextOpening() {
        val pin = PinSpace(0.17, 0.4, "Los Angeles")
        val key = StageKey(34.05, -118.24, IntSize(1080, 2160), 8, listOf(pin))
        val screen = Size(1080f, 2160f)
        assertTrue(key.matches(key.camera, screen, listOf(pin.copy())))
        assertFalse(key.matches(key.camera.copy(x = 0.2), screen, key.pins))
        assertFalse(key.matches(key.camera.copy(zoom = 8.0), screen, key.pins))
        assertFalse(key.matches(key.camera, Size(1080f, 1920f), key.pins))
        assertFalse(key.matches(key.camera, screen, listOf(pin.copy(y = 0.5))))
    }

    @Test
    fun coastalLabelsLeaveRoomForBadgesAndInvalidateTheOldLayout() {
        val inland = PinSpace(0.17, 0.4, "Los Angeles")
        val coast = inland.copy(hasWaves = true)
        val key = StageKey(34.05, -118.24, IntSize(1080, 2160), 8, listOf(inland))
        assertFalse(key.matches(key.camera, Size(1080f, 2160f), listOf(coast)))
        assertTrue(coast.bounds(onCard = true)[3] >= 45f + 10f)
        assertTrue(coast.bounds(onCard = false)[3] >= 24f + 20f)
        for (card in listOf(true, false)) {
            assertTrue(coast.bounds(card)[2] > inland.bounds(card)[2])
        }
    }

    @Test
    fun onlyNearbyPinsNeedCompositionEvenAcrossTheDateLine() {
        fun near(x: Double, y: Double = 0.5) = nearMap(x, y, 0.999, 0.5, 40000.0, 1080f, 2160f, 3f)
        assertTrue(near(0.001))
        assertTrue(near(0.98)) // just past the left edge
        assertFalse(near(0.999, 0.65))
        assertEquals(1, (0 until 24).count { near(it / 24.0) })
    }

    @Test
    fun closingStopsTheWeatherAtOnceAndEndsOnTheCard() {
        morph.open(false)
        run(1200)
        morph.close(false)
        assertFalse(morph.isWeatherDue)
        assertFalse(morph.isCovering)
        run(200)
        assertEquals("controls are kept while the box moves", MapControlPart.COUNT, morph.controlParts)
        assertEquals("the box waits for the controls", 1f, morph.box.value, 0f)
        run(1000)
        assertFalse(morph.isShown)
        for (value in listOf(morph.box, morph.labels, morph.pin, morph.buttons, morph.panels)) assertEquals(0f, value.value, 0f)
        assertEquals(1f, morph.page.value, 0f)
    }

    @Test
    fun turningRoundNeverJumps() {
        for (turnAt in listOf(40L, 100L, 160L, 240L, 400L, 700L)) {
            var last = 0f
            var fastest = 0f
            val watch = {
                fastest = maxOf(fastest, abs(morph.box.value - last))
                last = morph.box.value
            }
            morph.open(false)
            run(turnAt, watch)
            morph.close(false)
            run(100, watch)
            morph.open(false)
            run(1400, watch)
            assertEquals(1f, morph.box.value, 0f)
            morph.close(false)
            run(1400, watch)
            assertFalse(morph.isShown)
            assertTrue("turned at $turnAt: $fastest in one frame", fastest < 0.16f)
        }
    }

    @Test
    fun reduceMotionOnlyFades() {
        morph.open(true)
        run(32)
        assertEquals(1f, morph.box.value, 0f)
        assertTrue(morph.fade.value < 0.5f)
        assertEquals(MapControlPart.COUNT, morph.controlParts)
        assertTrue(morph.hasPins)
        run(300)
        assertTrue(morph.isCovering && morph.isWeatherDue)
        morph.close(true)
        run(300)
        assertFalse(morph.isShown)
        assertEquals(1f, morph.fade.value, 0f)
    }

    @Test
    fun boxRunsFromTheCardToTheScreen() {
        val card = Rect(102f, 900f, 978f, 1776f)
        val screen = Size(1080f, 2160f)
        assertEquals(card, MapMorphMath.box(card, screen, 0f))
        assertEquals(Rect(0f, 0f, 1080f, 2160f), MapMorphMath.box(card, screen, 1f))
        assertEquals(0f, MapMorphMath.corner(33f, 0.7f), 0f)
        assertEquals(Offset.Zero, MapMorphMath.shift(card, screen, 1f))
        // The middle of the full map lies on the middle of the card
        assertEquals(Offset(0f, 900f + 438f - 1080f), MapMorphMath.shift(card, screen, 0f))
    }
}
