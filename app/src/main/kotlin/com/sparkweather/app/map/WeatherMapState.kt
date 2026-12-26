package com.sparkweather.app.map

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import com.sparkweather.core.data.GridSource
import com.sparkweather.core.data.GridStatus
import com.sparkweather.core.data.GridWindow
import com.sparkweather.core.data.MapTileSource
import com.sparkweather.core.data.WeatherGridRepository
import com.sparkweather.core.model.PointSeries
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherGrid
import com.sparkweather.core.model.WeatherMapLayer
import com.sparkweather.core.model.WeatherSnapshot
import com.sparkweather.core.model.WebMercator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Process-wide caches shared by the full map and every card. */
internal class WeatherMapAssets private constructor(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val grids = WeatherGridRepository(context)
    val tiles = BasemapTiles(MapTileSource(context), scope)
    val labels = LabelPainter(context, context.resources.displayMetrics.density)
    val renderer = BasemapRenderer(tiles, labels)
    private class Stage(val ground: MapPlate, val hasCardLayout: Boolean)
    private val stages = LruCache<StageKey, Stage>(3)

    init {
        scope.launch { grids.pruneDisk() }
    }

    fun stage(key: StageKey, forCard: Boolean = false): MapPlate? =
        stages.get(key)?.takeIf { !forCard || it.hasCardLayout }?.ground

    /** The dock can open before the card ever scrolls into view. Keep that opening picture too,
     * but never replace a card's carefully placed labels with a full-screen layout. */
    fun keepOpening(key: StageKey, plate: MapPlate) {
        if (plate.missing.isEmpty() && stages.get(key) == null) stages.put(key, Stage(plate, hasCardLayout = false))
    }

    /**
     * The plate both the card and the full map around it start from, so one can turn into the other
     * without a new picture. [onPreview] gets it as soon as the ground in [card] is there. Not kept
     * while tiles are missing.
     */
    suspend fun prepareStage(
        key: StageKey,
        density: Float,
        card: CardWindow,
        onPreview: (MapPlate) -> Unit
    ): MapPlate = coroutineScope {
        val geometry = key.geometry(density)
        suspend fun render() = renderer.render(geometry, key.cellPx, density, key.pins, card)
        suspend fun load(wanted: List<TileKey>) = wanted.map { async { tiles.load(it) } }.awaitAll()

        val scale = geometry.cellsPerWorld * key.cellPx
        val halfX = card.widthPx / 2 / scale
        val halfY = card.heightPx / 2 / scale
        load(renderer.tilesUnder(geometry.zoom, card.x - halfX, card.y - halfY, card.x + halfX, card.y + halfY))
        var plate = render()
        onPreview(plate)
        if (plate.missing.isNotEmpty()) {
            load(plate.missing)
            plate = render()
        }
        if (plate.missing.isEmpty()) stages.put(key, Stage(plate, hasCardLayout = true))
        plate
    }

    fun trim() {
        tiles.trim()
        grids.trimMemory()
    }

    companion object {
        @Volatile private var instance: WeatherMapAssets? = null

        fun get(context: Context): WeatherMapAssets = instance ?: synchronized(this) {
            instance ?: WeatherMapAssets(context.applicationContext).also { instance = it }
        }
    }
}

/** One place, as the full map first shows it on this screen. */
internal data class StageKey(
    val latitude: Double,
    val longitude: Double,
    val viewport: IntSize,
    val cellPx: Int,
    /** Saved cities: names give way to their pins. */
    val pins: List<PinSpace>
) {
    val camera = MapCamera(WebMercator.x(longitude), WebMercator.y(latitude), REGIONAL_MAP_ZOOM)

    fun matches(view: MapCamera, size: Size, places: List<PinSpace>): Boolean =
        view == camera && size == viewport.toSize() && places == pins

    fun geometry(density: Float): PlateGeometry = PlateGeometry.around(
        camera, viewport.width.toFloat(), viewport.height.toFloat(), density, cellPx, PLATE_MARGIN
    )
}

internal fun stageKey(location: SavedLocation, pins: List<PinSpace>, viewport: IntSize, cellPx: Int) = StageKey(
    location.latitude, location.longitude, viewport, cellPx, pins
)

/** Reserve the badge for the whole playback, even when one forecast hour has a gap. */
internal fun pinSpaces(locations: List<SavedLocation>, snapshots: Map<String, WeatherSnapshot>): List<PinSpace> =
    locations.map {
        PinSpace(WebMercator.x(it.longitude), WebMercator.y(it.latitude), it.name, !snapshots[it.id]?.waves?.metres.isNullOrEmpty())
    }

/** Spare ground on every side, as a share of the screen. */
private const val PLATE_MARGIN = 0.28f

internal val WeatherMapLayer.source: GridSource
    get() = if (this == WeatherMapLayer.AIR_QUALITY) GridSource.AIR_QUALITY else GridSource.WEATHER

internal sealed interface MapDataStatus {
    data object Loading : MapDataStatus
    data object Ready : MapDataStatus
    /** Shown, but some places have no value from the source. */
    data object Partial : MapDataStatus
    data class Offline(val savedAtMs: Long) : MapDataStatus
    data class RateLimited(val retryAtMs: Long) : MapDataStatus
    data object Failed : MapDataStatus
}

/** Where the plate sits on the screen this frame. Everything on the map is positioned through it. */
internal class MapFrame(val plate: PlateGeometry, val originX: Float, val originY: Float, val cellPx: Float) {
    fun x(world: Double): Float = originX + ((world - plate.left) * plate.cellsPerWorld * cellPx).toFloat()
    fun y(world: Double): Float = originY + ((world - plate.top) * plate.cellsPerWorld * cellPx).toFloat()
}

@Stable
internal class WeatherMapState(
    private val assets: WeatherMapAssets,
    private val density: Float,
    val cellPx: Int,
    start: SavedLocation,
    /** The screen and saved places at the instant the map opened. */
    private val opening: StageKey
) {
    private val stage = assets.stage(opening)
    var centerX by mutableDoubleStateOf(WebMercator.x(start.longitude))
        private set
    var centerY by mutableDoubleStateOf(WebMercator.y(start.latitude))
        private set
    var zoom by mutableDoubleStateOf(REGIONAL_MAP_ZOOM)
        private set
    var viewport by mutableStateOf(opening.viewport.toSize())
    /** While true the plate is only stretched, not redrawn for every zoom step. */
    var isMoving by mutableStateOf(false)
    /** While a finger is on the map, the forecast on it stays as it is, see [maintainForecast]. */
    var isTouched by mutableStateOf(false)

    var layer by mutableStateOf(WeatherMapLayer.PRECIPITATION)
    var selectedId by mutableStateOf(start.id)
    var hourOffset by mutableFloatStateOf(0f)
    var span by mutableStateOf(MapSpan.TWELVE_HOURS)
    /** 0 leaves the ground bare, 1 is the weather in full. */
    var weatherStrength by mutableFloatStateOf(0f)
    var nowSec by mutableDoubleStateOf(System.currentTimeMillis() / 1000.0)

    var plate by mutableStateOf(stage)
        private set
    var isBasemapMissing by mutableStateOf(false)
        private set
    var field by mutableStateOf<MapField?>(null)
        private set
    /** Where the forecast on screen has thunderstorms. Null if it has none, or on another layer. */
    var storms by mutableStateOf<Thunderstorms?>(null)
        private set
    var places by mutableStateOf<Map<String, PointSeries>>(emptyMap())
        private set
    var status by mutableStateOf<MapDataStatus>(MapDataStatus.Loading)
        private set
    /** The forecast that took the place of one already on screen, gaps or not: it must not vanish. */
    private var successor by mutableStateOf<MapField?>(null)
    private var tileRevision by mutableIntStateOf(0)
    /** Cities whose forecast is really computed every 15 minutes, as far as is known. */
    var quarterHourPlaces by mutableStateOf<Set<String>>(emptySet())
        private set

    private val source: GridSource
        get() = if (layer == WeatherMapLayer.PRECIPITATION && span == MapSpan.ONE_HOUR) {
            GridSource.PRECIPITATION_15MIN
        } else {
            layer.source
        }

    /** False only until the first forecast is in: half of it would show as gaps in the data. */
    val isWeatherReady: Boolean
        get() = this.field?.let { it.layer == layer && (it.isComplete || it === successor) } == true ||
            status != MapDataStatus.Loading

    val labelBlend by derivedStateOf {
        plate?.let { LabelBlend(it.labels, stage?.cardLabels.orEmpty()) }
    }

    val timeSec: Double get() = nowSec + hourOffset * 3600.0
    val pixelsPerDp: Float get() = density
    val camera: MapCamera get() = MapCamera(centerX, centerY, zoom)
    val pixelsPerWorld: Double get() = pixelsPerWorld(zoom, density)

    fun moveTo(x: Double, y: Double, toZoom: Double) {
        zoom = toZoom.coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM)
        val halfHeight = viewport.height / 2 / pixelsPerWorld
        centerX = x
        centerY = if (halfHeight >= 0.5) 0.5 else y.coerceIn(halfHeight, 1.0 - halfHeight)
    }

    /** The view a share [t] of the way from [home] to [away], each time from the same two ends. */
    fun glide(home: MapCamera, away: MapCamera, t: Float) {
        moveTo(
            home.x + (away.x - home.x) * t, home.y + (away.y - home.y) * t, home.zoom + (away.zoom - home.zoom) * t
        )
    }

    fun panBy(delta: Offset) {
        val scale = pixelsPerWorld
        moveTo(centerX - delta.x / scale, centerY - delta.y / scale, zoom)
    }

    /** Zooms so that the ground under [focus] (screen px) stays there. */
    fun zoomBy(levels: Double, focus: Offset) {
        val target = (zoom + levels).coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM)
        val dx = focus.x - viewport.width / 2
        val dy = focus.y - viewport.height / 2
        val before = pixelsPerWorld
        val after = before * 2.0.pow(target - zoom)
        moveTo(centerX + dx / before - dx / after, centerY + dy / before - dy / after, target)
    }

    fun frame(): MapFrame? {
        val geometry = plate?.geometry ?: return null
        val scale = pixelsPerWorld
        val exact = scale / geometry.cellsPerWorld
        val isNative = abs(exact - cellPx) < 1e-3
        val cell = if (isNative) cellPx.toFloat() else exact.toFloat()
        return MapFrame(
            geometry,
            plateOrigin(geometry.left, centerX, scale, viewport.width),
            plateOrigin(geometry.top, centerY, scale, viewport.height),
            cell
        )
    }

    /** Asks whether [place] has a forecast in 15 minute steps. One call, answered from memory afterwards. */
    suspend fun checkQuarterHours(place: SavedLocation) {
        val source = GridSource.PRECIPITATION_15MIN
        assets.grids.refresh(source, null, listOf(place))
        val series = assets.grids.cachedPlaces(source, listOf(place))[place.id]
        if (series?.hasValues == true) quarterHourPlaces += place.id else quarterHourPlaces -= place.id
    }

    /** Keeps the plate under the camera. Conflated: while one is drawn, only the newest view waits. */
    suspend fun maintainBasemap(pins: () -> List<PinSpace>): Unit = coroutineScope {
        data class View(val camera: MapCamera, val viewport: Size, val moving: Boolean, val revision: Int, val pins: List<PinSpace>)

        val pending = HashSet<TileKey>()
        val isStaged = plate != null
        var drawnRevision = if (isStaged) tileRevision else -1
        var drawnPins = if (isStaged) opening.pins else emptyList()
        snapshotFlow { View(camera, viewport, isMoving, tileRevision, pins()) }.conflate().collect { view ->
            if (view.viewport.width <= 0f) return@collect
            val current = plate
            val isCurrent = current != null && view.revision == drawnRevision &&
                view.pins == drawnPins &&
                !needsNewPlate(current.geometry, view.camera, view.viewport, view.moving)
            if (isCurrent) return@collect
            val geometry = PlateGeometry.around(
                view.camera, view.viewport.width, view.viewport.height, density, cellPx, PLATE_MARGIN
            )
            val next = assets.renderer.render(geometry, cellPx, density, view.pins)
            plate = next
            drawnRevision = view.revision
            drawnPins = view.pins
            if (next.missing.isEmpty()) {
                if (!isStaged && opening.matches(view.camera, view.viewport, view.pins)) {
                    assets.keepOpening(opening, next)
                }
                isBasemapMissing = false
            } else {
                next.missing.filter(pending::add).forEach { key ->
                    launch {
                        val isNew = assets.tiles.peek(key) == null
                        if (assets.tiles.load(key) != null) {
                            pending.remove(key)
                            if (isNew) tileRevision++
                        } else {
                            isBasemapMissing = true
                            delay(TILE_RETRY_MS)
                            pending.remove(key)
                            tileRevision++
                        }
                    }
                }
            }
        }
    }

    private fun needsNewPlate(plate: PlateGeometry, camera: MapCamera, size: Size, moving: Boolean): Boolean {
        val stretch = 2.0.pow(camera.zoom - plate.zoom)
        if (stretch !in 0.72..1.45) return true
        if (!moving && abs(stretch - 1.0) > 1e-9) return true
        val scale = pixelsPerWorld(camera.zoom, density)
        val halfX = size.width * 0.58 / scale
        val halfY = size.height * 0.56 / scale
        return camera.x - halfX < plate.left || camera.x + halfX > plate.right ||
            (camera.y - halfY < plate.top && plate.top > 0) || (camera.y + halfY > plate.bottom && plate.bottom < 1)
    }

    /**
     * Loads the forecast for what is on screen: cache first, then the network once the map rests.
     * While a finger or its fling moves the map, the forecast on it stays and moves along.
     */
    suspend fun maintainForecast(locations: () -> List<SavedLocation>) {
        data class Need(
            val layer: WeatherMapLayer,
            val source: GridSource,
            val window: GridWindow,
            val places: List<SavedLocation>,
            val step: Long
        )

        var held: GridWindow? = null
        var isFirst = true
        snapshotFlow {
            if (viewport.width <= 0f) return@snapshotFlow null
            val source = source
            // The short span is a second download on top of the first, so it goes without spare points
            val spare = if (source == GridSource.PRECIPITATION_15MIN) 0 else 1
            val exact = gridWindow(camera, viewport.width, viewport.height, density, spare)
            val window = held?.takeIf { isTouched || isMoving || it.stillServes(exact, spare) } ?: exact
            Need(layer, source, window, locations(), floor(nowSec / source.stepSec).toLong())
        }.distinctUntilChanged().collectLatest { need ->
            if (need == null) return@collectLatest
            held = need.window
            val source = need.source
            places = assets.grids.cachedPlaces(source, need.places)
            showCached(need.layer, source, need.window, isFinal = false)
            if (field?.let { it.layer == need.layer && it.isComplete && it.grid.matches(need.window) } != true) {
                status = MapDataStatus.Loading
            }
            if (!isFirst) delay(SETTLE_MS)
            isFirst = false
            while (true) {
                val result = assets.grids.refresh(source, need.window, need.places)
                places = assets.grids.cachedPlaces(source, need.places)
                showCached(need.layer, source, need.window, isFinal = true)
                val shown = field?.takeIf { it.layer == need.layer }
                status = when (result) {
                    GridStatus.Complete -> if (shown?.isComplete == false) MapDataStatus.Partial else MapDataStatus.Ready
                    GridStatus.Offline ->
                        MapDataStatus.Offline(shown?.grid?.takeIf { it.touches(need.window) }?.fetchedAtMs ?: 0L)
                    is GridStatus.RateLimited -> MapDataStatus.RateLimited(result.retryAtMs)
                    is GridStatus.Failed -> MapDataStatus.Failed
                }
                when (result) {
                    GridStatus.Complete -> break
                    is GridStatus.RateLimited ->
                        delay((result.retryAtMs - System.currentTimeMillis()).coerceAtLeast(5_000L))
                    GridStatus.Offline -> delay(15_000L)
                    is GridStatus.Failed -> delay(60_000L)
                }
            }
        }
    }

    /** [isFinal] says that no more of it is on its way right now. */
    private suspend fun showCached(layer: WeatherMapLayer, source: GridSource, window: GridWindow, isFinal: Boolean) {
        val grid = assets.grids.cached(source, window)
        val old = field?.takeIf { it.layer == layer && it.grid.stepSec == source.stepSec }
        if (old != null && !(grid.covers && grid.mayReplace(old.grid, layer.mainVariable, isFinal))) return
        // Thunder is only in the hourly forecast; the short span reads it from what is saved of that
        val hourly = when {
            layer != WeatherMapLayer.PRECIPITATION -> null
            source == GridSource.WEATHER -> grid
            else -> assets.grids.cached(GridSource.WEATHER, window)
        }
        storms = hourly?.let(::Thunderstorms)?.takeIf { it.isForecast }
        if (grid.covers) {
            val next = MapField.build(layer, grid)
            if (old != null && isWeatherReady) successor = next
            field = next
        } else {
            // Another layer's colours would be read with the wrong legend, and another span's times
            // with the wrong clock
            field = null
        }
    }

    /** Whether any of the saved forecast lies in [window]: the camera may have left it behind. */
    private fun WeatherGrid.touches(window: GridWindow): Boolean {
        val step = 1.0 / WeatherGrid.pointsPerWorld(window.level)
        return firstColumn * spacing < (window.firstColumn + window.columns - 1) * step &&
            (firstColumn + columns - 1) * spacing > window.firstColumn * step &&
            firstRow * spacing < (window.firstRow + window.rows - 1) * step &&
            (firstRow + rows - 1) * spacing > window.firstRow * step
    }

    private fun WeatherGrid.matches(window: GridWindow): Boolean =
        level == window.level && firstColumn == window.firstColumn && firstRow == window.firstRow &&
            columns == window.columns && rows == window.rows

    private companion object {
        const val SETTLE_MS = 380L
        const val TILE_RETRY_MS = 12_000L
    }
}
