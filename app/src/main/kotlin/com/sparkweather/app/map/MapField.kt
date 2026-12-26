package com.sparkweather.app.map

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import com.sparkweather.core.model.GridVariable
import com.sparkweather.core.model.MapRamp
import com.sparkweather.core.model.MapRamps
import com.sparkweather.core.model.WeatherGrid
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.bilinear
import com.sparkweather.core.model.refineGrid
import com.sparkweather.core.model.sampleTime
import com.sparkweather.core.model.windSpeed
import com.sparkweather.core.shaders.MapFieldSlice
import com.sparkweather.core.shaders.MapPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val REFINE = 4

/** Precipitation is drawn in full from the second stop of its scale: this times a ramp position is 1 there. */
internal val COVER_SCALE: Float = MapRamps.rainMm.values.size - 1f

/** The colours a scale is drawn with, on the map and in the legend: a few dithered steps from stop to stop. */
internal fun MapRamp.mapSteps(): IntArray = steps((values.size - 1) * stepsPerStop + 1)

/** Two, or more where a scale has few stops far apart. */
internal val MapRamp.stepsPerStop: Int get() = if (values.size < 6) 4 else 2

internal val WeatherMapLayer.mainVariable: GridVariable
    get() = when (this) {
        WeatherMapLayer.PRECIPITATION -> GridVariable.PRECIPITATION_MM
        WeatherMapLayer.TEMPERATURE -> GridVariable.TEMPERATURE_C
        WeatherMapLayer.WIND -> GridVariable.WIND_U
        WeatherMapLayer.AIR_QUALITY -> GridVariable.EUROPEAN_AQI
    }

private val palettes = HashMap<WeatherMapLayer, MapPalette>()

internal fun paletteOf(layer: WeatherMapLayer): MapPalette = synchronized(palettes) {
    palettes.getOrPut(layer) {
        val main = MapRamps.of(layer).mapSteps()
        val rows = if (layer == WeatherMapLayer.PRECIPITATION) main + MapRamps.snowMm.mapSteps() else main
        MapPalette(Bitmap.createBitmap(rows, main.size, rows.size / main.size, Bitmap.Config.ARGB_8888))
    }
}

private val fadedPalettes = HashMap<Pair<WeatherMapLayer, Int>, MapPalette>()

/** The palette with all its colours let through less, for weather that is only fading in. */
internal fun paletteOf(layer: WeatherMapLayer, strength: Float): MapPalette {
    val step = (strength * FADE_STEPS).roundToInt()
    if (step >= FADE_STEPS) return paletteOf(layer)
    val full = paletteOf(layer).bitmap
    return synchronized(fadedPalettes) {
        fadedPalettes.getOrPut(layer to step) {
            val colors = IntArray(full.width * full.height)
            full.getPixels(colors, 0, full.width, 0, 0, full.width, full.height)
            for (i in colors.indices) {
                val alpha = (colors[i] ushr 24) * step / FADE_STEPS
                colors[i] = (alpha shl 24) or (colors[i] and 0xFFFFFF)
            }
            MapPalette(Bitmap.createBitmap(colors, full.width, full.height, Bitmap.Config.ARGB_8888))
        }
    }
}

private const val FADE_STEPS = 8

/** Every step of one layer as small textures: ramp position, snow share, data present. */
internal class MapField(val layer: WeatherMapLayer, val grid: WeatherGrid, private val hours: List<Bitmap>) {
    /** Whether any of it falls as snow, which has colours of its own. */
    val hasSnow: Boolean = layer == WeatherMapLayer.PRECIPITATION && (0 until grid.steps).any { step ->
        val mm = grid.slice(GridVariable.PRECIPITATION_MM, step)
        val share = grid.slice(GridVariable.SNOW_FRACTION, step)
        mm != null && share != null && mm.indices.any { mm[it] >= 0.05f && share[it] > 0.05f }
    }
    val isComplete: Boolean = (0 until grid.steps).none { grid.hasGaps(layer.mainVariable, it) }

    fun slice(epochSec: Double, plate: PlateGeometry): MapFieldSlice? {
        val time = grid.timeAt(layer.sampleTime(epochSec, grid.stepSec)) ?: return null
        val texelsPerWorld = REFINE / grid.spacing
        val texelsPerCell = texelsPerWorld / plate.cellsPerWorld
        return MapFieldSlice(
            before = hours[time.index],
            after = hours[time.next],
            hourMix = time.fraction,
            offset = Offset(
                ((plate.left - grid.left) * texelsPerWorld + texelsPerCell / 2 + 0.5).toFloat(),
                ((plate.top - grid.top) * texelsPerWorld + texelsPerCell / 2 + 0.5).toFloat()
            ),
            texelsPerCell = texelsPerCell.toFloat(),
            hasSnow = hasSnow,
            coverScale = COVER_SCALE
        )
    }

    companion object {
        suspend fun build(layer: WeatherMapLayer, grid: WeatherGrid): MapField = withContext(Dispatchers.Default) {
            MapField(layer, grid, List(grid.steps) { texture(layer, grid, it) })
        }

        private fun texture(layer: WeatherMapLayer, grid: WeatherGrid, hour: Int): Bitmap {
            val width = (grid.columns - 1) * REFINE + 1
            val height = (grid.rows - 1) * REFINE + 1
            fun fine(variable: GridVariable): FloatArray? =
                grid.slice(variable, hour)?.let { refineGrid(it, grid.columns, grid.rows, REFINE) }

            val main = fine(layer.mainVariable)
            val north = if (layer == WeatherMapLayer.WIND) fine(GridVariable.WIND_V) else null
            val snow = if (layer == WeatherMapLayer.PRECIPITATION) fine(GridVariable.SNOW_FRACTION) else null
            val ramp = MapRamps.of(layer)
            val pixels = IntArray(width * height) { i ->
                val value = when {
                    main == null -> Float.NaN
                    north != null -> windSpeed(main[i], north[i])
                    else -> main[i]
                }
                if (value.isNaN()) {
                    0xFF shl 24
                } else {
                    val position = (ramp.position(value) * 255f + 0.5f).toInt()
                    val share = ((snow?.get(i)?.takeIf { !it.isNaN() } ?: 0f) * 255f + 0.5f).toInt()
                    (0xFF shl 24) or (position shl 16) or (share shl 8) or 0xFF
                }
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }
    }
}

/** The wind lattice frozen at one moment, for cheap lookups by hundreds of streaks. */
internal class WindMoment(private val grid: WeatherGrid) {
    private val size = grid.columns * grid.rows
    private val u = FloatArray(size)
    private val v = FloatArray(size)
    private var time = Double.NaN
    private var hour = -1
    private var u0 = FloatArray(0)
    private var u1 = FloatArray(0)
    private var v0 = FloatArray(0)
    private var v1 = FloatArray(0)

    fun moveTo(epochSec: Double): Boolean {
        if (epochSec == time) return true
        val sample = grid.timeAt(epochSec) ?: return false
        if (sample.index != hour) {
            u0 = grid.slice(GridVariable.WIND_U, sample.index) ?: return false
            u1 = grid.slice(GridVariable.WIND_U, sample.next) ?: return false
            v0 = grid.slice(GridVariable.WIND_V, sample.index) ?: return false
            v1 = grid.slice(GridVariable.WIND_V, sample.next) ?: return false
            hour = sample.index
        }
        for (i in 0 until size) {
            u[i] = u0[i] + (u1[i] - u0[i]) * sample.fraction
            v[i] = v0[i] + (v1[i] - v0[i]) * sample.fraction
        }
        time = epochSec
        return true
    }

    fun east(x: Double, y: Double): Float =
        bilinear(u, 0, grid.columns, grid.rows, (x - grid.left) / grid.spacing, (y - grid.top) / grid.spacing)

    fun north(x: Double, y: Double): Float =
        bilinear(v, 0, grid.columns, grid.rows, (x - grid.left) / grid.spacing, (y - grid.top) / grid.spacing)
}
