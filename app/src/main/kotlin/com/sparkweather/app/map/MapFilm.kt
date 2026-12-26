package com.sparkweather.app.map

import android.graphics.Bitmap
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.shaders.MapEffects
import com.sparkweather.core.shaders.MapFlash
import com.sparkweather.core.shaders.MapGround
import com.sparkweather.core.shaders.MapSnow
import com.sparkweather.core.shaders.SnowClock
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Order of the 8 x 8 Bayer pattern, as WeatherMapShader computes it. */
internal fun mapBayer(x: Int, y: Int): Float {
    fun bayer2(a: Int, b: Int): Float = (a * 0.5f + b * b * 0.75f).let { it - floor(it) }
    return bayer2(x, y) + 0.25f * bayer2(x shr 1, y shr 1) + 0.0625f * bayer2(x shr 2, y shr 2)
}

/** Every colour a cell can have: by ground class, checker, scale row, scale step and how much light of a snowflake is on it. */
internal class MapColorTable(private val ramp: IntArray, private val rampRows: Int, strength: Float) {
    val steps = ramp.size / rampRows
    private val colors = IntArray(MapGround.entries.size * 2 * rampRows * steps * FLECKS)

    init {
        for (ground in MapGround.entries) for (checker in 0..1) for (row in 0 until rampRows) for (step in 0 until steps) {
            for (fleck in 0 until FLECKS) {
                colors[index(ground.ordinal * 2 + checker, row, step) + fleck] =
                    mix(ground, checker, ramp[row * steps + step], MapSnow.lightOf(fleck), strength)
            }
        }
    }

    private fun index(ground: Int, row: Int, step: Int): Int = ((ground * rampRows + row) * steps + step) * FLECKS

    /** [fleck] is a step of [MapSnow.lightOf]: none, a flake's glow, or the flake itself. */
    fun color(ground: Int, row: Int, step: Int, fleck: Int): Int = colors[index(ground, row, step) + fleck]

    companion object {
        private const val FLECKS = 2 * MapSnow.TONES + 1
        private val DITHER = floatArrayOf(0.55f, 0.72f, 0.9f)
        private val LIGHT = floatArrayOf(0.72f, 0.86f, 1f)

        /** Ground without weather. */
        fun bare(ground: MapGround, checker: Int, hatched: Boolean): Int =
            mix(ground, checker, 0, 0f, 0f, if (hatched) floatArrayOf(0.075f, 0.085f, 0.10f) else null)

        private fun mix(ground: MapGround, checker: Int, weather: Int, fleck: Float, strength: Float, add: FloatArray? = null): Int {
            val alpha = (weather ushr 24) / 255f * strength
            var argb = 0xFF
            for (c in 0..2) {
                val shift = 16 - 8 * c
                val dither = ground.dither * checker
                val base = (ground.color shr shift and 0xFF) / 255f + DITHER[c] * dither + (add?.get(c) ?: 0f)
                val over = (weather ushr shift and 0xFF) / 255f * alpha * ground.shade +
                    LIGHT[c] * (ground.lift + dither + MapSnow.LIFT * fleck * alpha) * alpha
                argb = (argb shl 8) or ((over + base * (1f - alpha)).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            }
            return argb
        }
    }
}

/**
 * The weather card's moving picture. It gives each map cell the colour WeatherMapShader would, but
 * works it out once per cell instead of once per pixel and away from the GPU: the card scrolls with
 * the page and is refracted by the dock, so on screen it must stay as cheap as a still image.
 * Snowflakes and lightning are worked out here too, the way the shader does, from [MapEffects].
 *
 * Not thread safe: one [paint] at a time.
 */
internal class MapFilm(
    plate: MapPlate,
    private val field: MapField,
    /** Where the plate's corner is in the card, in whole px. */
    originX: Int,
    originY: Int,
    val cellPx: Int,
    widthPx: Int,
    heightPx: Int
) {
    val isComplete: Boolean = field.isComplete
    /** Whether any hour of the forecast has snow, and so flakes to move. */
    val hasSnow: Boolean = field.hasSnow
    private val geometry = plate.geometry
    private val firstColumn = floor(-originX / cellPx.toFloat()).toInt()
    private val firstRow = floor(-originY / cellPx.toFloat()).toInt()
    val columns = ceil((widthPx - originX) / cellPx.toFloat()).toInt() - firstColumn
    val rows = ceil((heightPx - originY) / cellPx.toFloat()).toInt() - firstRow
    /** Place of the film's corner in the card. */
    val left = originX + firstColumn * cellPx
    val top = originY + firstRow * cellPx

    /** The cell of the ground in the film's corner: snowflakes are placed by it, as on the full map. */
    private val groundX = geometry.firstCellX + firstColumn
    private val groundY = geometry.firstCellY + firstRow
    // One block more than the film holds: the glow of its flakes may still reach in
    private val blockColumns = (Math.floorDiv(groundX + columns - 1, BLOCK) - Math.floorDiv(groundX, BLOCK)).toInt() + 2
    private val blockRows = (Math.floorDiv(groundY + rows - 1, BLOCK) - Math.floorDiv(groundY, BLOCK)).toInt() + 2
    /** Per block and slot: the flake's cell in the block as x + 6 y, and its brightness. */
    private val flakeSpot = IntArray(blockColumns * blockRows * MapSnow.SLOTS)
    private val flakeLight = FloatArray(blockColumns * blockRows * MapSnow.SLOTS)
    private val stillSnow = SnowClock()

    private val size = columns * rows
    /** Per cell while lightning flashes: how much of its light the precipitation there shows, and the light. */
    private val scatter = FloatArray(size)
    private val glow = FloatArray(size)
    private val pixels = IntArray(size)
    private val bare = IntArray(size)
    private val hatched = IntArray(size)
    private val ground = ByteArray(size)
    private val threshold = FloatArray(64) { mapBayer(it % 8, it / 8) }
    private val palette = paletteOf(field.layer).bitmap
    private val ramp = IntArray(palette.width * palette.height).also {
        palette.getPixels(it, 0, palette.width, 0, 0, palette.width, palette.height)
    }
    private val rampAlpha = FloatArray(ramp.size) { (ramp[it] ushr 24) / 255f }
    private var table = MapColorTable(ramp, palette.height, 1f)
    private var tableStrength = 1f
    private var before = Moment()
    private var after = Moment()

    init {
        val classes = IntArray(size)
        val x0 = firstColumn.coerceIn(0, geometry.columns - 1)
        val y0 = firstRow.coerceIn(0, geometry.rows - 1)
        val w = minOf(columns, geometry.columns - x0)
        val h = minOf(rows, geometry.rows - y0)
        plate.bitmap.getPixels(classes, 0, columns, x0, y0, w, h)
        for (r in 0 until rows) for (c in 0 until columns) {
            val i = r * columns + c
            val kind = (classes[i] shr 16 and 0xFF) / 17
            val x = firstColumn + c
            val y = firstRow + r
            val checker = (x + y) and 1
            ground[i] = (kind * 2 + checker).toByte()
            val entry = MapGround.entries[kind]
            bare[i] = MapColorTable.bare(entry, checker, hatched = false)
            hatched[i] = MapColorTable.bare(entry, checker, hatched = Math.floorMod(x + y, 8) == 0)
        }
    }

    /** One forecast step read at the middle of every cell. Main value 0..1, or negative if missing. */
    private inner class Moment {
        var source: Bitmap? = null
        val main = FloatArray(size)
        val snow = FloatArray(size)

        fun read(slice: Bitmap, offsetX: Float, offsetY: Float, texelsPerCell: Float) {
            if (source === slice) return
            source = slice
            val w = slice.width
            val h = slice.height
            val texels = IntArray(w * h)
            slice.getPixels(texels, 0, w, 0, 0, w, h)
            for (r in 0 until rows) {
                val fy = (firstRow + r) * texelsPerCell + offsetY - 0.5f
                for (c in 0 until columns) {
                    val i = r * columns + c
                    val fx = (firstColumn + c) * texelsPerCell + offsetX - 0.5f
                    if (fx < 0f || fy < 0f || fx > w - 1f || fy > h - 1f) {
                        main[i] = -1f
                        continue
                    }
                    val x = minOf(fx.toInt(), w - 2)
                    val y = minOf(fy.toInt(), h - 2)
                    val tx = fx - x
                    val ty = fy - y
                    val a = texels[y * w + x]
                    val b = texels[y * w + x + 1]
                    val d = texels[(y + 1) * w + x]
                    val e = texels[(y + 1) * w + x + 1]
                    fun blend(shift: Int): Float {
                        val north = (a shr shift and 0xFF) + ((b shr shift and 0xFF) - (a shr shift and 0xFF)) * tx
                        val south = (d shr shift and 0xFF) + ((e shr shift and 0xFF) - (d shr shift and 0xFF)) * tx
                        return (north + (south - north) * ty) / 255f
                    }
                    main[i] = if (blend(0) < 0.98f) -1f else blend(16)
                    snow[i] = blend(8)
                }
            }
        }
    }

    /**
     * Draws the forecast for [epochSec] into [out], which is [columns] x [rows]. Without [effects]
     * snowflakes are still and nothing flashes.
     */
    fun paint(epochSec: Double, strength: Float, out: Bitmap, effects: MapEffects? = null) {
        // The card underneath the opening map needs the same bare ground as the shader,
        // not another interpolation and colour table for an invisible forecast.
        if (strength <= 0f) {
            out.setPixels(bare, 0, columns, 0, 0, columns, rows)
            return
        }
        val slice = field.slice(epochSec, geometry)
        if (slice == null) {
            out.setPixels(hatched, 0, columns, 0, 0, columns, rows)
            return
        }
        if (strength != tableStrength) {
            table = MapColorTable(ramp, palette.height, strength)
            tableStrength = strength
        }
        if (after.source === slice.before) before = after.also { after = before }
        before.read(slice.before, slice.offset.x, slice.offset.y, slice.texelsPerCell)
        after.read(slice.after, slice.offset.x, slice.offset.y, slice.texelsPerCell)
        val a = before
        val b = after
        val mix = slice.hourMix
        val last = palette.width - 1
        val snowScale = field.layer == WeatherMapLayer.PRECIPITATION
        val hasFlakes = hasSnow
        if (hasFlakes) placeFlakes(effects?.snow ?: stillSnow)
        val isFlashing = effects != null && effects.flashCount > 0
        val steps = palette.width
        for (r in 0 until rows) {
            val y = firstRow + r
            val blockRow = (Math.floorDiv(groundY + r, BLOCK) - Math.floorDiv(groundY, BLOCK)).toInt()
            val inBlockY = Math.floorMod(groundY + r, BLOCK).toInt()
            for (c in 0 until columns) {
                val i = r * columns + c
                val from = a.main[i]
                val to = b.main[i]
                if (isFlashing) scatter[i] = 0f
                if (from < 0f || to < 0f) {
                    pixels[i] = hatched[i]
                    continue
                }
                if (snowScale && from == 0f && to == 0f) {
                    pixels[i] = bare[i]
                    continue
                }
                val x = firstColumn + c
                val order = threshold[(y and 7) * 8 + (x and 7)]
                val position = from + (to - from) * mix
                val step = minOf((position * last + order).toInt(), last)
                val share = a.snow[i] + (b.snow[i] - a.snow[i]) * mix
                val row = if (snowScale && share >= order + 0.004f) 1 else 0
                var fleck = 0
                if (hasFlakes) {
                    val blockColumn = (Math.floorDiv(groundX + c, BLOCK) - Math.floorDiv(groundX, BLOCK)).toInt()
                    val inBlockX = Math.floorMod(groundX + c, BLOCK).toInt()
                    val presence = MapSnow.presence(position * COVER_SCALE, share)
                    fleck = fleckAt(blockColumn, blockRow, inBlockX, inBlockY, presence)
                    // The last cells of a block have no flakes, but catch the glow of the next block's
                    if (inBlockX == MapSnow.SPOTS) {
                        fleck = maxOf(fleck, fleckAt(blockColumn + 1, blockRow, -1, inBlockY, presence))
                    } else if (inBlockY == MapSnow.SPOTS) {
                        fleck = maxOf(fleck, fleckAt(blockColumn, blockRow + 1, inBlockX, -1, presence))
                    }
                }
                pixels[i] = table.color(ground[i].toInt(), row, step, fleck)
                if (isFlashing) scatter[i] = rampAlpha[row * steps + step] * strength * MapFlash.scatter(position)
            }
        }
        if (effects != null && isFlashing) flash(effects)
        out.setPixels(pixels, 0, columns, 0, 0, columns, rows)
    }

    /** The most light, as a step of [MapSnow.lightOf], that flakes of one block throw on a cell. */
    private fun fleckAt(blockColumn: Int, blockRow: Int, x: Int, y: Int, presence: Float): Int {
        val block = (blockRow * blockColumns + blockColumn) * MapSnow.SLOTS
        var most = 0
        for (slot in 0 until MapSnow.SLOTS) {
            val spot = flakeSpot[block + slot]
            val away = abs(spot % MapSnow.BLOCK - x) + abs(spot / MapSnow.BLOCK - y)
            if (away <= 1) most = maxOf(most, MapSnow.fleck(MapSnow.tone(flakeLight[block + slot], presence), away))
        }
        return most
    }

    /** Where each block's flakes are at the time of [clock]. */
    private fun placeFlakes(clock: SnowClock) {
        val firstBlockX = Math.floorDiv(groundX, BLOCK).toInt()
        val firstBlockY = Math.floorDiv(groundY, BLOCK).toInt()
        val flake = FloatArray(3)
        for (by in 0 until blockRows) for (bx in 0 until blockColumns) for (slot in 0 until MapSnow.SLOTS) {
            MapSnow.flake(firstBlockX + bx, firstBlockY + by, slot, clock, flake)
            val at = (by * blockColumns + bx) * MapSnow.SLOTS + slot
            flakeSpot[at] = flake[0].toInt() + flake[1].toInt() * MapSnow.BLOCK
            flakeLight[at] = flake[2]
        }
    }

    /** Lights up the precipitation around every flash, in the tones the shader would give it. */
    private fun flash(effects: MapEffects) {
        fun each(k: Int, action: (i: Int, reach: Float) -> Unit) {
            val x = effects.flashes[k * 4] - firstColumn
            val y = effects.flashes[k * 4 + 1] - firstRow
            val radius = effects.flashes[k * 4 + 2]
            for (r in maxOf(floor(y - radius).toInt(), 0)..minOf(ceil(y + radius).toInt(), rows - 1)) {
                for (c in maxOf(floor(x - radius).toInt(), 0)..minOf(ceil(x + radius).toInt(), columns - 1)) {
                    val dx = (c + 0.5f - x) / radius
                    val dy = (r + 0.5f - y) / radius
                    action(r * columns + c, MapFlash.falloff(dx * dx + dy * dy))
                }
            }
        }
        for (k in 0 until effects.flashCount) each(k) { i, reach -> glow[i] += effects.flashes[k * 4 + 3] * reach }
        // Each lit cell once, however many flashes reach it; and the light is used up for the next picture
        for (k in 0 until effects.flashCount) each(k) { i, _ ->
            val light = glow[i]
            if (light > 0f) {
                glow[i] = 0f
                val x = firstColumn + i % columns
                val y = firstRow + i / columns
                val tone = MapFlash.tone(light, scatter[i], threshold[(y and 7) * 8 + (x and 7)])
                if (tone > 0) pixels[i] = MapFlash.lit(pixels[i], tone)
            }
        }
        for (k in 0 until effects.flashCount) spark(effects, k)
    }

    /** The hot point in the middle of a flash, over its light. */
    private fun spark(effects: MapEffects, k: Int) {
        val x = floor(effects.flashes[k * 4]).toInt() - firstColumn
        val y = floor(effects.flashes[k * 4 + 1]).toInt() - firstRow
        val arm = MapFlash.sparkArm(effects.flashes[k * 4 + 2], effects.flashes[k * 4 + 3])
        val reach = arm.toInt()
        for (r in maxOf(y - reach, 0)..minOf(y + reach, rows - 1)) for (c in maxOf(x - reach, 0)..minOf(x + reach, columns - 1)) {
            val i = r * columns + c
            if (MapFlash.isSpark(abs(c - x), abs(r - y), arm, scatter[i])) pixels[i] = -1
        }
    }

    private companion object {
        const val BLOCK = MapSnow.BLOCK.toLong()
    }
}
