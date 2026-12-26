package com.sparkweather.app.detail

import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders a [ChartSpec] at virtual-pixel resolution: one bitmap pixel per grid cell. It runs once
 * per chart and size; afterwards a frame costs a single bitmap draw.
 *
 * [width] and [height] are the plot in cells and [perDp] is how many cells make a dp. The bitmap is
 * [bleed] cells wider on each side and taller at the bottom, so a stroke or marker on the edge of
 * the plot is drawn whole.
 */
internal class ChartRaster(private val spec: ChartSpec, val width: Int, val height: Int, private val perDp: Float) {
    private val ringRadius = cells(RING_RADIUS_DP)
    private val dotRadius = cells(DOT_RADIUS_DP)
    private val sunRadius = cells(SUN_RADIUS_DP)

    /** The dashes of an hour line, in cells. */
    val dotWidth: Int = cells(DOT_WIDTH_DP)
    val dotPitch: Int = cells(DOT_PITCH_DP)
    val dotLength: Int = (dotPitch + 1) / 2

    /** The width of the coloured rule on a day, in cells. */
    val dayRuleCells: Int = cells(DAY_RULE_DP)

    val bleed: Int = 1 + maxOf(
        ringRadius,
        if (spec.markers.any { it.kind == MarkerKind.SUN }) sunRadius else 0,
        spec.lines.maxOfOrNull { ceil(it.width * perDp / 2f).toInt() } ?: 0
    )

    /** Cells kept clear above the highest value, for markers. */
    val topPad: Int = ringRadius + 1

    val bitmapWidth: Int = width + 2 * bleed
    val bitmapHeight: Int = height + bleed

    private val pixels = IntArray(bitmapWidth * bitmapHeight)
    /** The column of the present, everything before which is dimmed. */
    val nowColumn: Int = spec.now?.let { (it / spec.slots * width).toInt() } ?: 0

    private fun cells(dp: Float): Int = (dp * perDp).roundToInt().coerceAtLeast(1)

    fun render(): Bitmap {
        drawSky()
        if (spec.hatched) drawPastHatch()
        spec.band?.let(::drawBand)
        spec.lines.forEach { line -> line.fill?.let { drawFill(line, it) } }
        drawGrid()
        spec.bars?.let(::drawBars)
        spec.lines.forEach(::drawLine)
        drawBaseline()
        drawMarkers()
        return Bitmap.createBitmap(pixels, bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
    }

    fun columnOf(slot: Float): Int = (slot / spec.slots * width).roundToInt().coerceIn(0, width - 1)

    /** Row of [value]; a flat range is centred rather than divided by zero. */
    fun rowOf(value: Float): Int = exactRow(value).roundToInt()

    private fun exactRow(value: Float): Float {
        val range = spec.max - spec.min
        val fraction = if (range <= 0f) 0.5f else (spec.max - value) / range
        return (topPad + fraction * (height - 1 - topPad)).coerceIn(0f, height - 1f)
    }

    private fun sample(values: FloatArray, column: Int, smooth: Boolean = true): Float =
        curveAt(values, (column + 0.5f) / width * spec.slots, smooth)

    /** [x] and [y] are cells of the plot; the bleed around it is addressed with values outside. */
    private fun blend(x: Int, y: Int, argb: Int, alphaScale: Float = 1f) {
        val column = x + bleed
        if (column < 0 || y < 0 || column >= bitmapWidth || y >= bitmapHeight) return
        val rawA = argb ushr 24
        val srcA = if (alphaScale == 1f) rawA else (rawA * alphaScale).roundToInt().coerceIn(0, 255)
        if (srcA == 0) return
        val index = y * bitmapWidth + column
        val dst = pixels[index]
        val dstA = dst ushr 24
        if (srcA == 255 || dstA == 0) {
            pixels[index] = (argb and 0xFFFFFF) or (srcA shl 24)
            return
        }
        val rest = dstA * (255 - srcA) / 255
        val outA = srcA + rest
        val outR = (((argb ushr 16) and 0xFF) * srcA + ((dst ushr 16) and 0xFF) * rest) / outA
        val outG = (((argb ushr 8) and 0xFF) * srcA + ((dst ushr 8) and 0xFF) * rest) / outA
        val outB = ((argb and 0xFF) * srcA + (dst and 0xFF) * rest) / outA
        pixels[index] = (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    private fun dim(x: Int): Float = if (x < nowColumn) PAST_ALPHA else 1f

    /** Stepped in at the top corners, to sit inside the frame around it. */
    private fun drawSky() {
        val horizon = spec.skyAbove?.let(::rowOf) ?: return
        val insets = cornerInsets(cells(FRAME_RADIUS_DP).toFloat(), 1f)
        for (y in 0 until horizon) {
            val inset = insets.getOrElse(y) { 0f }.toInt()
            for (x in inset until width - inset) blend(x, y, SKY)
        }
    }

    private fun drawPastHatch() {
        for (x in 0 until nowColumn.coerceAtMost(width)) {
            for (y in topPad until height) {
                if ((x + y) % 12 < 5) blend(x, y, HATCH)
            }
        }
    }

    private fun drawGrid() {
        for (tick in spec.yTicks + spec.levels) {
            val y = rowOf(tick.at)
            for (x in 0 until width) blend(x, y, GRID)
        }
        for (tick in spec.xTicks) {
            // The plot's own edge is not ruled
            if (tick.at <= 0f) continue
            val x = columnOf(tick.at)
            for (y in (if (spec.framed) 0 else topPad) until height) {
                if (y % dotPitch < dotLength) for (dx in 0 until dotWidth) blend(x + dx, y, GRID)
            }
        }
        spec.dayRule?.let {
            val x = columnOf(it)
            for (y in 0 until height) for (dx in 0 until dayRuleCells) blend(x + dx, y, DAY_RULE)
        }
        if (spec.now != null) for (y in topPad until height) blend(nowColumn, y, NOW_RULE)
    }

    private fun drawBaseline() {
        val thickness = cells(BASELINE_WIDTH_DP)
        val top = rowOf(spec.baseline ?: return) - thickness / 2
        for (y in top until top + thickness) for (x in 0 until width) blend(x, y, BASELINE)
    }

    /** Precomputed ordered-dither LUT matching [gradientAt] for every discrete step between stops. */
    private fun gradientLut(fill: ChartFill): IntArray {
        val stops = fill.stops
        if (stops.size <= 1) return intArrayOf(stops[0])
        val stepsPerSeg = DITHER_STEPS.toInt() + 1
        val lut = IntArray((stops.size - 1) * stepsPerSeg)
        for (i in 0 until stops.size - 1) {
            val a = stops[i]
            val b = stops[i + 1]
            val aA = a ushr 24
            val aR = (a ushr 16) and 0xFF
            val aG = (a ushr 8) and 0xFF
            val aB = a and 0xFF
            val dA = (b ushr 24) - aA
            val dR = ((b ushr 16) and 0xFF) - aR
            val dG = ((b ushr 8) and 0xFF) - aG
            val dB = (b and 0xFF) - aB
            val base = i * stepsPerSeg
            for (s in 0 until stepsPerSeg) {
                val between = s / DITHER_STEPS
                lut[base + s] = ((aA + dA * between).roundToInt() shl 24) or
                    ((aR + dR * between).roundToInt() shl 16) or
                    ((aG + dG * between).roundToInt() shl 8) or
                    (aB + dB * between).roundToInt()
            }
        }
        return lut
    }

    /** Ordered dithering between quantised steps of the gradient, so bands read as pixel art. */
    private fun gradientAt(lut: IntArray, segCount: Int, t: Float, x: Int, y: Int): Int {
        if (segCount == 0) return lut[0]
        val threshold = (Bayer[(y and 7) * 8 + (x and 7)] + 0.5f) / 64f
        val scaled = t.coerceIn(0f, 1f) * segCount
        val index = scaled.toInt().coerceAtMost(segCount - 1)
        val step = floor((scaled - index) * DITHER_STEPS + threshold).toInt().coerceIn(0, 6)
        return lut[index * 7 + step]
    }

    private fun drawFill(line: ChartLine, fill: ChartFill) {
        val topRows = IntArray(width)
        var highest = height
        for (x in 0 until width) {
            val value = sample(line.values, x, line.smooth)
            if (value.isNaN()) {
                topRows[x] = -1
            } else {
                val r = rowOf(value)
                topRows[x] = r
                if (r < highest) highest = r
            }
        }
        if (highest >= height) return
        if (fill.absolute) highest = topPad
        val lut = gradientLut(fill)
        val segCount = (fill.stops.size - 1).coerceAtLeast(0)
        val invSpan = 1f / (height - 1 - highest).coerceAtLeast(1).toFloat()
        for (x in 0 until width) {
            val startY = topRows[x]
            if (startY < 0) continue
            val alpha = dim(x)
            for (y in startY until height) {
                blend(x, y, gradientAt(lut, segCount, (y - highest) * invSpan, x, y), alpha)
            }
        }
    }

    private fun drawBand(band: ChartBand) {
        val lut = gradientLut(band.fill)
        val segCount = (band.fill.stops.size - 1).coerceAtLeast(0)
        for (x in 0 until width) {
            val low = sample(band.lower, x)
            val high = sample(band.upper, x)
            if (low.isNaN() || high.isNaN()) continue
            val from = rowOf(max(low, high))
            val to = rowOf(min(low, high))
            val top = if (band.fill.absolute) topPad else from
            val span = (if (band.fill.absolute) height - 1 - topPad else to - from).coerceAtLeast(1)
            for (y in from..to) blend(x, y, gradientAt(lut, segCount, (y - top) / span.toFloat(), x, y))
        }
    }

    private fun drawBars(bars: ChartBars) {
        val floorRow = rowOf(spec.min)
        for (i in 0 until min(spec.slots, bars.values.size)) {
            val value = bars.values[i]
            if (value.isNaN() || value <= spec.min) continue
            val left = (bars.edge(i) * width / spec.slots).toInt()
            val right = (bars.edge(i + 1) * width / spec.slots).toInt()
            val gap = max(1, (right - left) / 4)
            val top = min(rowOf(value), floorRow - 1)
            val color = bars.color(i)
            val alpha = if (spec.now != null && bars.edge(i + 1) <= spec.now) PAST_ALPHA else 1f
            for (x in left + gap until right) {
                for (y in top..floorRow) {
                    // Corners of the cap are left out, which rounds the bar in pixels
                    if (y == top && (x == left + gap || x == right - 1)) continue
                    blend(x, y, color, alpha)
                }
            }
        }
    }

    /**
     * A stroke of even width: each column covers what a round brush of that width, run along the
     * line, would cover there, so steep parts are no thinner than flat ones and stay stepped.
     */
    private fun drawLine(line: ChartLine) {
        val stroke = (line.width * perDp).roundToInt().coerceAtLeast(1)
        val radius = stroke / 2f
        val reach = radius.toInt()
        val centres = FloatArray(width) { x ->
            val value = sample(line.values, x, line.smooth)
            if (value.isNaN()) Float.NaN else exactRow(value).roundToInt() + 0.5f
        }
        var along = 0f
        for (x in 0 until width) {
            val y = centres[x]
            if (y.isNaN()) continue
            // Dashes are measured along the line, so a steep part has as many as a flat one
            val before = centres.getOrElse(x - 1) { y }.let { if (it.isNaN()) y else it }
            along += sqrt(1f + (y - before) * (y - before))
            val dash = stroke * 7 / 4f
            val intoDash = along % (stroke * 3f)
            if (line.dashed && intoDash >= dash) continue
            if (!line.dashed && x < nowColumn && along % (stroke * 2 + 1) >= stroke * 5 / 4) continue
            var low = y - radius
            var high = y + radius
            for (dx in -reach..reach) {
                if (dx == 0 || x + dx !in 0 until width) continue
                val other = centres[x + dx]
                if (other.isNaN()) continue
                val half = sqrt(radius * radius - dx * dx)
                low = min(low, other - half)
                high = max(high, other + half)
            }
            // Halfway to each neighbour, so a jump of more than the width stays joined
            for (next in intArrayOf(x - 1, x + 1)) {
                val other = centres.getOrElse(next) { Float.NaN }
                if (other.isNaN()) continue
                val middle = (y + other) / 2f
                low = min(low, middle - radius)
                high = max(high, middle + radius)
            }
            if (line.dashed) {
                // Round ends, like the round brush of an unbroken line
                val inset = (radius - min(intoDash, dash - intoDash)).coerceAtLeast(0f)
                val cut = radius - sqrt(radius * radius - inset * inset)
                low += cut
                high -= cut
            }
            val color = line.color(sample(line.values, x, line.smooth))
            val alpha = dim(x)
            for (row in floor(low + 0.5f).toInt() until floor(high + 0.5f).toInt()) blend(x, row, color, alpha)
        }
    }

    private fun drawMarkers() {
        for (marker in spec.markers) {
            val x = columnOf(marker.slot)
            val y = rowOf(marker.value)
            when (marker.kind) {
                MarkerKind.RING -> {
                    disc(x, y, ringRadius, MARKER_RING)
                    disc(x, y, dotRadius, marker.color)
                }
                MarkerKind.DOT -> disc(x, y, cells(PLAIN_DOT_RADIUS_DP), marker.color)
                MarkerKind.PIN -> {
                    disc(x, y, cells(PIN_RADIUS_DP) + 1, MARKER_RING)
                    disc(x, y, cells(PIN_RADIUS_DP), marker.color)
                }
                MarkerKind.SUN -> {
                    disc(x, y, sunRadius, WHITE)
                    val above = spec.baseline?.let { marker.value > it } ?: true
                    if (!above) disc(x, y, sunRadius - cells(SUN_RIM_DP), SUN_HOLLOW)
                }
            }
        }
        val now = spec.now ?: return
        val line = spec.lines.lastOrNull { it.tracked } ?: return
        val value = sample(line.values, nowColumn.coerceIn(0, width - 1), line.smooth)
        if (value.isNaN()) return
        disc(columnOf(now), rowOf(value), ringRadius, MARKER_RING)
        disc(columnOf(now), rowOf(value), dotRadius, WHITE)
    }

    private fun disc(cx: Int, cy: Int, radius: Int, argb: Int) {
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy <= radius * radius + 1) blend(cx + dx, cy + dy, argb)
            }
        }
    }

    companion object {
        const val RING_RADIUS_DP = 6f
        private const val DOT_RADIUS_DP = 2.4f
        private const val SUN_RADIUS_DP = 9f
        private const val SUN_RIM_DP = 1.2f
        private const val BASELINE_WIDTH_DP = 2.7f
        const val FRAME_RADIUS_DP = 10f
        private const val PAST_ALPHA = 0.42f
        private const val DITHER_STEPS = 6f
        const val GRID = 0x1CFFFFFF
        private const val BASELINE = 0xFF474458.toInt()
        private const val SKY = 0x123A62C8
        private const val HATCH = 0x0AFFFFFF
        const val NOW_RULE = 0x38FFFFFF
        const val DAY_RULE = 0xFF17375A.toInt()
        private const val DAY_RULE_DP = 1.4f
        private const val DOT_WIDTH_DP = 1f
        private const val DOT_PITCH_DP = 4f
        private const val PLAIN_DOT_RADIUS_DP = 2.3f
        private const val PIN_RADIUS_DP = 4.4f
        private const val MARKER_RING = 0xFF1A1A1C.toInt()
        private const val SUN_HOLLOW = 0xFF2C2C30.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        private val Bayer = intArrayOf(
            0, 32, 8, 40, 2, 34, 10, 42,
            48, 16, 56, 24, 50, 18, 58, 26,
            12, 44, 4, 36, 14, 46, 6, 38,
            60, 28, 52, 20, 62, 30, 54, 22,
            3, 35, 11, 43, 1, 33, 9, 41,
            51, 19, 59, 27, 49, 17, 57, 25,
            15, 47, 7, 39, 13, 45, 5, 37,
            63, 31, 55, 23, 61, 29, 53, 21
        )
    }
}

/** Arrows and trend signs for the strip above a chart, on the same pixel grid. */
internal object ChartGlyphs {
    /** Glyph side in cells. */
    private const val SIZE = 18

    /** So a glyph is about 12 dp at every Pixel Size, as on the iPhone, and leaves room for its neighbours. */
    val CoarsestCell = 0.75.dp

    /**
     * An arrow pointing the way the wind blows, given where it comes from. It has eight directions,
     * like the iPhone's: at this size those between them are only crooked.
     */
    fun arrow(fromDeg: Float): Bitmap {
        val pixels = IntArray(SIZE * SIZE)
        val rad = Math.toRadians(eighth(fromDeg) * 45.0 + 180.0 - 90.0)
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val c = SIZE / 2f - 1f
        val tipX = c + dx * ARROW_HALF
        val tipY = c + dy * ARROW_HALF
        line(pixels, c - dx * ARROW_HALF, c - dy * ARROW_HALF, tipX, tipY, ARROW_STROKE)
        for (side in intArrayOf(-1, 1)) {
            val head = rad + side * Math.toRadians(135.0)
            line(pixels, tipX, tipY, tipX + cos(head).toFloat() * ARROW_HEAD, tipY + sin(head).toFloat() * ARROW_HEAD, ARROW_STROKE)
        }
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    /** The nearest of eight directions, 0 for north and on clockwise. */
    fun eighth(deg: Float): Int = Math.floorMod((deg / 45f).roundToInt(), 8)

    private const val ARROW_HALF = 7f
    private const val ARROW_HEAD = 7f
    private const val ARROW_STROKE = 3

    fun trend(trend: Trend): Bitmap {
        val pixels = IntArray(SIZE * SIZE)
        when (trend) {
            Trend.STEADY -> {
                line(pixels, 2f, 5f, 14f, 5f)
                line(pixels, 2f, 10f, 14f, 10f)
            }
            Trend.RISING -> {
                line(pixels, 8f, 1f, 8f, 15f)
                line(pixels, 8f, 1f, 3f, 6f)
                line(pixels, 8f, 1f, 13f, 6f)
            }
            Trend.FALLING -> {
                line(pixels, 8f, 1f, 8f, 15f)
                line(pixels, 8f, 15f, 3f, 10f)
                line(pixels, 8f, 15f, 13f, 10f)
            }
        }
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    private fun line(pixels: IntArray, x0: Float, y0: Float, x1: Float, y1: Float, stroke: Int = 2) {
        val steps = max(abs(x1 - x0), abs(y1 - y0)).roundToInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val x = (x0 + (x1 - x0) * i / steps).roundToInt()
            val y = (y0 + (y1 - y0) * i / steps).roundToInt()
            // A block per step, around the point if it has a middle
            val from = -((stroke - 1) / 2)
            for (dy in from until from + stroke) for (dx in from until from + stroke) {
                val px = x + dx
                val py = y + dy
                if (px in 0 until SIZE && py in 0 until SIZE) pixels[py * SIZE + px] = 0xFFEAF2FC.toInt()
            }
        }
    }
}
