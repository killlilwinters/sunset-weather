package com.sparkweather.app.map

import com.sparkweather.core.data.GridWindow
import com.sparkweather.core.model.GridVariable
import com.sparkweather.core.model.WeatherGrid
import com.sparkweather.core.model.WebMercator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val MIN_MAP_ZOOM = 2.6
internal const val MAX_MAP_ZOOM = 10.0
internal const val REGIONAL_MAP_ZOOM = 5.15

/** Lattice levels worth asking for: beyond 7 the points would be closer than the models resolve. */
private const val MIN_GRID_LEVEL = 2
private const val MAX_GRID_LEVEL = 7

internal data class MapCamera(val x: Double, val y: Double, val zoom: Double)

internal fun pixelsPerWorld(zoom: Double, density: Float): Double =
    WebMercator.WORLD_DP * density * 2.0.pow(zoom)

/** Precompose pins just outside the viewport so a pan can bring them in without a blank frame.
 * Allow for the tall selected bubble, name and wave badge, including across the date line. */
internal fun nearMap(
    x: Double, y: Double, centreX: Double, centreY: Double, scale: Double,
    width: Float, height: Float, density: Float
): Boolean {
    val padding = 160f * density
    return abs(y - centreY) * scale <= height / 2 + padding &&
        abs(WebMercator.nearestCopy(x, centreX) - centreX) * scale <= width / 2 + padding
}

/** Map pixels are two app pixels wide: lines one cell thick stay visible on a dense screen. */
internal fun mapCellPx(pixelSizePx: Float): Int = (pixelSizePx * 2f).roundToInt().coerceIn(2, 8)

/** A rectangle of map cells. The corner sits on a multiple of 8 so the Bayer pattern never jumps. */
internal class PlateGeometry private constructor(
    val firstCellX: Long,
    val firstCellY: Long,
    val columns: Int,
    val rows: Int,
    val cellsPerWorld: Double,
    val zoom: Double
) {
    val left: Double get() = firstCellX / cellsPerWorld
    val top: Double get() = firstCellY / cellsPerWorld
    val right: Double get() = (firstCellX + columns) / cellsPerWorld
    val bottom: Double get() = (firstCellY + rows) / cellsPerWorld

    companion object {
        fun around(camera: MapCamera, widthPx: Float, heightPx: Float, density: Float, cellPx: Int, margin: Float): PlateGeometry {
            val cellsPerWorld = pixelsPerWorld(camera.zoom, density) / cellPx
            val halfColumns = widthPx / cellPx * (0.5 + margin)
            val halfRows = heightPx / cellPx * (0.5 + margin)
            val x0 = floor((camera.x * cellsPerWorld - halfColumns) / 8).toLong() * 8
            val y0 = floor((camera.y * cellsPerWorld - halfRows) / 8).toLong() * 8
            val x1 = ceil(camera.x * cellsPerWorld + halfColumns).toLong()
            val y1 = ceil(camera.y * cellsPerWorld + halfRows).toLong()
            return PlateGeometry(x0, y0, (x1 - x0).toInt(), (y1 - y0).toInt(), cellsPerWorld, camera.zoom)
        }
    }
}

/** Screen px from the plate's corner to the left or top edge, whole so that all cells come out even. */
internal fun plateOrigin(plateEdge: Double, centre: Double, pixelsPerWorld: Double, viewportPx: Float): Float =
    floor((plateEdge - centre) * pixelsPerWorld + viewportPx / 2 + 0.5).toFloat()

/** The lattice points the screen needs, with [spare] points all round for smooth interpolation. */
internal fun gridWindow(
    camera: MapCamera,
    widthPx: Float,
    heightPx: Float,
    density: Float,
    spare: Int = 1
): GridWindow {
    val level = floor(camera.zoom).toInt().coerceIn(MIN_GRID_LEVEL, MAX_GRID_LEVEL)
    val perWorld = WeatherGrid.pointsPerWorld(level)
    val scale = pixelsPerWorld(camera.zoom, density)
    val c0 = floor((camera.x - widthPx / 2 / scale) * perWorld).toInt() - spare
    val c1 = ceil((camera.x + widthPx / 2 / scale) * perWorld).toInt() + spare
    val r0 = (floor((camera.y - heightPx / 2 / scale) * perWorld).toInt() - spare).coerceAtLeast(0)
    val r1 = (ceil((camera.y + heightPx / 2 / scale) * perWorld).toInt() + spare).coerceAtMost(perWorld)
    return GridWindow(level, c0, r0, c1 - c0 + 1, r1 - r0 + 1)
}

/** Share of this grid's points that [other] has a value of [variable] for in its first step. */
private fun WeatherGrid.shareKnownBy(other: WeatherGrid, variable: GridVariable): Float {
    val values = other.slice(variable, 0) ?: return 0f
    var known = 0
    for (row in 0 until rows) for (column in 0 until columns) {
        // The nearest point will do: this only weighs one forecast against another
        val c = ((left + column * spacing - other.left) / other.spacing).roundToInt()
        val r = ((top + row * spacing - other.top) / other.spacing).roundToInt()
        if (c in 0 until other.columns && r in 0 until other.rows && !values[r * other.columns + c].isNaN()) known++
    }
    return known.toFloat() / (columns * rows)
}

/**
 * Whether this forecast for a new view may take the place of [shown]. One with gaps must not wipe
 * out one without: at the same level it has all that is known of the other, but at another level its
 * points are others, so while they load ([isFinal] is false) the old picture stays, and after that
 * whichever fills more of the view.
 */
internal fun WeatherGrid.mayReplace(shown: WeatherGrid, variable: GridVariable, isFinal: Boolean): Boolean {
    if (level == shown.level) return true
    val own = shareKnownBy(this, variable)
    val theirs = shareKnownBy(shown, variable)
    return own >= 1f || theirs == 0f || (isFinal && own >= theirs)
}

/** True when [this] holds everything the screen shows, its [spare] points aside. */
internal fun GridWindow.stillServes(needed: GridWindow, spare: Int = 1): Boolean =
    level == needed.level &&
        firstColumn <= needed.firstColumn + spare && firstRow <= needed.firstRow + spare &&
        firstColumn + columns >= needed.firstColumn + needed.columns - spare &&
        firstRow + rows >= needed.firstRow + needed.rows - spare
