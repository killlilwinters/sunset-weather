package com.sparkweather.app.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import com.sparkweather.core.data.ShownLanguage
import com.sparkweather.core.data.MapTileSource
import com.sparkweather.core.data.TileFeature
import com.sparkweather.core.data.TileLayer
import com.sparkweather.core.data.VectorTileDecoder
import com.sparkweather.core.model.WebMercator
import com.sparkweather.core.shaders.MapGround
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import com.sparkweather.core.designsystem.R as DesignR

internal data class TileKey(val z: Int, val x: Int, val y: Int)

internal enum class PlaceKind { COUNTRY, STATE, CITY, TOWN, VILLAGE }

internal class MapPlace(val x: Double, val y: Double, val name: String, val kind: PlaceKind, val rank: Int)

/** One vector tile as ready paths in tile units, plus its places. Immutable once built. */
internal class BasemapTile(val key: TileKey, val extent: Float, val paths: Map<MapGround, Path>, val places: List<MapPlace>)

private val TILE_LAYERS = setOf("water", "waterway", "boundary", "transportation", "landcover", "landuse", "place")
private val BASE_TILE_TAGS = setOf(
    "class", "admin_level", "maritime", "brunnel", "rank", "name:en", "name:latin", "name", "disputed"
)
private val URBAN = setOf("residential", "suburb", "neighbourhood", "quarter", "industrial", "commercial", "retail")

private fun tileTags(language: String): Set<String> =
    if (language.isBlank() || language == "en") BASE_TILE_TAGS else BASE_TILE_TAGS + "name:$language"

private fun buildTile(key: TileKey, layers: List<TileLayer>, language: String): BasemapTile {
    val paths = HashMap<MapGround, Path>()
    val places = ArrayList<MapPlace>()
    val world = 1.0 / (1 shl key.z)
    var extent = 4096f
    for (layer in layers) {
        extent = layer.extent.toFloat()
        for (feature in layer.features) {
            if (layer.name == "place") {
                feature.toPlace(key, world, layer.extent, language)?.let(places::add)
                continue
            }
            val ground = feature.ground(layer.name) ?: continue
            val path = paths.getOrPut(ground) { Path().apply { fillType = Path.FillType.WINDING } }
            for (part in feature.parts) {
                path.moveTo(part[0].toFloat(), part[1].toFloat())
                for (i in 2 until part.size step 2) path.lineTo(part[i].toFloat(), part[i + 1].toFloat())
            }
        }
    }
    return BasemapTile(key, extent, paths, places)
}

private fun TileFeature.ground(layer: String): MapGround? {
    val kind = string("class")
    return when (layer) {
        "water" -> MapGround.WATER.takeIf { type == TileFeature.POLYGON && string("brunnel") != "tunnel" }
        "waterway" -> MapGround.RIVER.takeIf { type == TileFeature.LINE && kind in setOf("river", "canal") }
        "landcover" -> MapGround.WOOD.takeIf { type == TileFeature.POLYGON && kind == "wood" }
        "landuse" -> MapGround.URBAN.takeIf { type == TileFeature.POLYGON && kind in URBAN }
        "boundary" -> when {
            type != TileFeature.LINE || long("maritime") == 1L -> null
            long("admin_level") == 2L -> MapGround.COUNTRY_BORDER
            long("admin_level") == 4L -> MapGround.STATE_BORDER
            else -> null
        }
        "transportation" -> when {
            type != TileFeature.LINE -> null
            kind == "motorway" || kind == "trunk" -> MapGround.MAJOR_ROAD
            kind == "primary" || kind == "secondary" -> MapGround.MINOR_ROAD
            else -> null
        }
        else -> null
    }
}

private fun TileFeature.toPlace(key: TileKey, world: Double, extent: Int, language: String): MapPlace? {
    val point = parts.firstOrNull() ?: return null
    // Buffered copies belong to the neighbouring tile
    if (type != TileFeature.POINT || point[0] !in 0 until extent || point[1] !in 0 until extent) return null
    val kind = when (string("class")) {
        "country" -> PlaceKind.COUNTRY
        "state", "province" -> PlaceKind.STATE
        "city" -> PlaceKind.CITY
        "town" -> PlaceKind.TOWN
        "village" -> PlaceKind.VILLAGE
        else -> return null
    }
    val name = string("name:$language") ?: string("name:en") ?: string("name:latin") ?: string("name") ?: return null
    return MapPlace(
        x = (key.x + point[0].toDouble() / extent) * world,
        y = (key.y + point[1].toDouble() / extent) * world,
        // Some villages are tagged with their whole address
        name = name.substringBefore(','),
        kind = kind,
        rank = long("rank")?.toInt() ?: 99
    )
}

/** Decoded tiles, shared by the full map and the cards. */
internal class BasemapTiles(private val source: MapTileSource, private val scope: CoroutineScope) {
    private val tiles = LruCache<TileKey, BasemapTile>(28)
    private val loading = HashMap<TileKey, Deferred<BasemapTile?>>()
    private var cachedLanguage = currentLanguage()

    private fun currentLanguage(): String = ShownLanguage.ofPlaceNames

    private fun syncLanguage(): String {
        val language = currentLanguage()
        if (language != cachedLanguage) {
            cachedLanguage = language
            tiles.evictAll()
        }
        return language
    }

    fun peek(key: TileKey): BasemapTile? {
        syncLanguage()
        return tiles.get(key)
    }

    suspend fun load(key: TileKey): BasemapTile? {
        val language = syncLanguage()
        tiles.get(key)?.let { return it }
        val job = synchronized(loading) {
            loading.getOrPut(key) {
                scope.async(Dispatchers.Default) {
                    try {
                        source.load(key.z, key.x, key.y)?.let { bytes ->
                            runCatching {
                                buildTile(key, VectorTileDecoder.decode(bytes, TILE_LAYERS, tileTags(language)), language)
                            }
                                .getOrNull()
                                ?.also { tiles.put(key, it) }
                        }
                    } finally {
                        synchronized(loading) { loading.remove(key) }
                    }
                }
            }
        }
        return job.await()
    }

    fun trim() = tiles.trimToSize(9)
}

/** A label placed for one plate. Offsets are screen px from the place itself. */
internal class PlacedLabel(val place: MapPlace, val x: Double, val art: LabelArt, val dx: Int, val dy: Int)

/** Pixel lettering with a dark outline, drawn once and reused. */
internal class LabelArt(val bitmap: Bitmap, val dot: Int)

internal class LabelPainter(context: Context, density: Float) {
    private val regular: Typeface = checkNotNull(ResourcesCompat.getFont(context, DesignR.font.dotgothic16_regular))
    private val caps: Typeface = checkNotNull(ResourcesCompat.getFont(context, DesignR.font.silkscreen_regular))
    private val capsProbe = Paint().apply { typeface = caps }
    /** Screen px per font pixel: DotGothic16 is drawn on 16 rows, Silkscreen on 8. */
    val dot = max(1, (density * 11.6f / 16f).roundToInt())
    private val cache = LruCache<String, LabelArt>(160)

    private fun hasAllCapsGlyphs(text: String): Boolean =
        text.all { ch -> ch.isWhitespace() || capsProbe.hasGlyph(ch.toString()) }

    fun art(place: MapPlace): LabelArt {
        val isBig = place.kind == PlaceKind.CITY && place.rank <= 5
        val key = "${place.kind}|$isBig|${place.name}"
        return cache.get(key) ?: paint(place, isBig).also { cache.put(key, it) }
    }

    private fun paint(place: MapPlace, isBig: Boolean): LabelArt {
        val isArea = place.kind == PlaceKind.STATE || place.kind == PlaceKind.COUNTRY
        val display = if (isArea) place.name.uppercase(ShownLanguage.locale) else place.name
        // Silkscreen has Latin only; fall back to DotGothic16 when a label uses characters it lacks
        val useCaps = isArea && hasAllCapsGlyphs(display)
        val paint = Paint().apply {
            isAntiAlias = false
            isSubpixelText = false
            hinting = Paint.HINTING_OFF
            typeface = if (useCaps) caps else regular
            textSize = (if (useCaps) 8f else 16f) * dot
            letterSpacing = if (place.kind == PlaceKind.COUNTRY) (if (useCaps) 0.18f else 0.10f) else 0f
        }
        val lines = if (isArea) wrap(display) else listOf(display)
        val metrics = paint.fontMetricsInt
        val lineHeight = if (useCaps) 9 * dot else metrics.descent - metrics.ascent
        val width = ceil(lines.maxOf { paint.measureText(it) }).toInt() + 3 * dot
        val height = lineHeight * lines.size + 2 * dot
        val bitmap = Bitmap.createBitmap(max(width, 1), max(height, 1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val color = when (place.kind) {
            PlaceKind.COUNTRY -> 0xFFB9CBDC
            PlaceKind.STATE -> 0xFF93A9BD
            PlaceKind.VILLAGE -> 0xFFC4D2E0
            else -> 0xFFF6FAFF
        }.toInt()

        fun draw(dx: Int, dy: Int) = lines.forEachIndexed { i, line ->
            val x = dot + dx + if (isArea) ((width - 2 * dot - paint.measureText(line)) / 2).toInt() else 0
            val baseline = dot + dy + lineHeight * i + if (useCaps) 7 * dot else -metrics.ascent
            canvas.drawText(line, x.toFloat(), baseline.toFloat(), paint)
        }
        paint.color = if (isArea) 0xB00A121B.toInt() else 0xFF0A121B.toInt()
        for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) draw(dx * dot, dy * dot)
        paint.color = color
        draw(0, 0)
        if (isBig) draw(dot, 0)
        return LabelArt(bitmap, dot)
    }

    private fun wrap(text: String): List<String> {
        val words = text.split(' ')
        if (words.size < 2 || text.length < 12) return listOf(text)
        val lines = arrayListOf(words[0])
        for (word in words.drop(1)) {
            if (lines.last().length + word.length < 12) lines[lines.lastIndex] += " $word" else lines.add(word)
        }
        return lines
    }
}

/** The ground around the camera, rasterised without smoothing at one texel per map cell. */
internal class MapPlate(
    val geometry: PlateGeometry,
    /** To be read. */
    val bitmap: Bitmap,
    /**
     * The same to be drawn, in a buffer that stays with the GPU: short of room, the renderer lets go of
     * the pictures it uploaded and had to upload this one again in every frame of a playing map.
     */
    val texture: Bitmap,
    val labels: List<PlacedLabel>,
    val missing: List<TileKey>,
    /** The names the card shows, placed so that none is cut by its edge. Empty without a card. */
    val cardLabels: List<PlacedLabel> = emptyList()
)

/** Where the card's window lies on the plate: around [x], [y], in screen px. */
internal class CardWindow(val x: Double, val y: Double, val widthPx: Float, val heightPx: Float)

/** Screen space that labels must leave free around a pin. */
internal data class PinSpace(val x: Double, val y: Double, val name: String, val hasWaves: Boolean = false) {
    /** In dp from the marked spot. The card badge is centred 45 dp below the dot; a pin's
     * badge sits below its name. Leave room for both the icon and the localised reading. */
    fun bounds(onCard: Boolean): FloatArray = when {
        onCard && hasWaves -> CARD_WITH_WAVES
        onCard -> CARD_DOT
        hasWaves -> PIN_WITH_WAVES
        else -> MAP_PIN
    }

    private companion object {
        val MAP_PIN = floatArrayOf(-34f, -66f, 34f, 24f)
        val PIN_WITH_WAVES = floatArrayOf(-49f, -80f, 49f, 51f)
        val CARD_DOT = floatArrayOf(-26f, -15f, 26f, 30f)
        val CARD_WITH_WAVES = floatArrayOf(-49f, -15f, 49f, 59f)
    }
}

internal class BasemapRenderer(private val tiles: BasemapTiles, private val labels: LabelPainter) {
    private val fill = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private val line = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    /** Coarser tiles would do for the lines, but carry too few towns. */
    private fun tileZoom(zoom: Double): Int = floor(zoom + 0.1).toInt().coerceIn(0, 14)

    fun tilesUnder(zoom: Double, left: Double, top: Double, right: Double, bottom: Double): List<TileKey> {
        val z = tileZoom(zoom)
        val n = 1 shl z
        val rows = floor(top * n).toInt().coerceAtLeast(0)..floor(bottom * n).toInt().coerceAtMost(n - 1)
        val columns = floor(left * n).toInt()..floor(right * n).toInt()
        return rows.flatMap { y -> columns.map { x -> TileKey(z, Math.floorMod(x, n), y) } }.distinct()
    }

    suspend fun render(
        geometry: PlateGeometry,
        cellPx: Int,
        density: Float,
        pins: List<PinSpace>,
        card: CardWindow? = null
    ): MapPlate =
        withContext(Dispatchers.Default) {
            val z = tileZoom(geometry.zoom)
            val n = 1 shl z
            val placed = ArrayList<Pair<BasemapTile, TileKey>>()
            val missing = ArrayList<TileKey>()
            for (ty in floor(geometry.top * n).toInt().coerceAtLeast(0)..floor(geometry.bottom * n).toInt().coerceAtMost(n - 1)) {
                for (tx in floor(geometry.left * n).toInt()..floor(geometry.right * n).toInt()) {
                    val key = TileKey(z, Math.floorMod(tx, n), ty)
                    val tile = tiles.peek(key)
                    if (tile == null) missing.add(key)
                    (tile ?: ancestor(key))?.let { placed.add(it to TileKey(z, tx, ty)) }
                }
            }
            val bitmap = Bitmap.createBitmap(geometry.columns, geometry.rows, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(MapGround.LAND.plateColor)
            val canvas = Canvas(bitmap)
            for (ground in MapGround.entries) {
                if (ground == MapGround.LAND) continue
                for ((tile, at) in placed) draw(canvas, geometry, tile, at, ground)
            }
            MapPlate(
                geometry = geometry,
                bitmap = bitmap,
                texture = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: bitmap,
                labels = place(geometry, placed, cellPx, density, pins, pins.map { it.name }),
                missing = missing.distinct(),
                cardLabels = card?.let {
                    val centre = pins.firstOrNull { pin -> pin.x == it.x && pin.y == it.y } ?: PinSpace(it.x, it.y, "")
                    place(geometry, placed, cellPx, density, listOf(centre), emptyList(), it)
                }.orEmpty()
            )
        }

    private fun ancestor(key: TileKey): BasemapTile? {
        for (up in 1..key.z) tiles.peek(TileKey(key.z - up, key.x shr up, key.y shr up))?.let { return it }
        return null
    }

    private fun draw(canvas: Canvas, geometry: PlateGeometry, tile: BasemapTile, at: TileKey, ground: MapGround) {
        val path = tile.paths[if (ground == MapGround.COAST) MapGround.WATER else ground] ?: return
        val cellsPerTile = geometry.cellsPerWorld / (1 shl at.z)
        val left = at.x * cellsPerTile - geometry.firstCellX
        val top = at.y * cellsPerTile - geometry.firstCellY
        canvas.save()
        canvas.clipRect(
            floor(left).toInt(), floor(top).toInt(),
            floor(left + cellsPerTile).toInt(), floor(top + cellsPerTile).toInt()
        )
        // The tile itself may be an ancestor of the slot it stands in for
        val up = at.z - tile.key.z
        val span = 1 shl up
        val scale = (cellsPerTile * span / tile.extent).toFloat()
        canvas.translate(
            (left - Math.floorMod(at.x, span) * cellsPerTile).toFloat(),
            (top - Math.floorMod(at.y, span) * cellsPerTile).toFloat()
        )
        canvas.scale(scale, scale)
        val isArea = ground == MapGround.WATER || ground == MapGround.WOOD || ground == MapGround.URBAN
        val paint = if (isArea) fill else line
        paint.color = ground.plateColor
        // Zero is a hairline: exactly one cell whatever the scale
        line.strokeWidth = when {
            ground == MapGround.COUNTRY_BORDER -> 2f / scale
            ground == MapGround.MAJOR_ROAD && geometry.zoom > 8.5 -> 2f / scale
            else -> 0f
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    /** Greedy placement, most important first. Whatever would overlap is left out. */
    private fun place(
        geometry: PlateGeometry,
        tiles: List<Pair<BasemapTile, TileKey>>,
        cellPx: Int,
        density: Float,
        pins: List<PinSpace>,
        hidden: List<String>,
        card: CardWindow? = null
    ): List<PlacedLabel> {
        class Candidate(val place: MapPlace, val x: Double)

        val candidates = ArrayList<Candidate>()
        for ((tile, at) in tiles) {
            val n = (1 shl at.z).toDouble()
            for (place in tile.places) {
                if (!place.isWanted(geometry.zoom)) continue
                val x = place.x + floor(at.x / n)
                if (floor(x * n).toInt() == at.x && floor(place.y * n).toInt() == at.y) candidates.add(Candidate(place, x))
            }
        }
        candidates.sortWith(compareBy({ it.place.priority }, { it.place.rank }, { it.place.name.length }))

        val scale = geometry.cellsPerWorld * cellPx
        fun px(world: Double, origin: Double) = ((world - origin) * scale).toFloat()
        val taken = ArrayList<FloatArray>()
        fun box(x: Float, y: Float, dp: FloatArray) = floatArrayOf(
            x + dp[0] * density, y + dp[1] * density, x + dp[2] * density, y + dp[3] * density
        )
        pins.forEach { pin ->
            val x = px(WebMercator.nearestCopy(pin.x, (geometry.left + geometry.right) / 2), geometry.left)
            taken.add(box(x, px(pin.y, geometry.top), pin.bounds(onCard = card != null)))
        }
        val window = card?.let {
            val x = px(it.x, geometry.left)
            val y = px(it.y, geometry.top)
            floatArrayOf(x - it.widthPx / 2, y - it.heightPx / 2, x + it.widthPx / 2, y + it.heightPx / 2)
        }
        if (window != null) taken.add(box(window[0], window[3], CARD_TIME))
        fun isInWindow(left: Float, top: Float, right: Float, bottom: Float) = window == null ||
            left > window[0] + 3 * density && top > window[1] && right < window[2] - 3 * density && bottom < window[3]
        val out = ArrayList<PlacedLabel>()
        val gapX = 9 * density
        val gapY = 7 * density
        for (candidate in candidates) {
            val place = candidate.place
            if (place.name in hidden) continue
            val art = labels.art(place)
            val x = px(candidate.x, geometry.left)
            val y = px(place.y, geometry.top)
            val w = art.bitmap.width
            val h = art.bitmap.height
            val isArea = place.kind == PlaceKind.COUNTRY || place.kind == PlaceKind.STATE
            val sides = if (isArea) intArrayOf(-w / 2) else intArrayOf(3 * art.dot, -3 * art.dot - w)
            for (dx in sides) {
                val dy = -h / 2
                val box = floatArrayOf(x + dx - gapX, y + dy - gapY, x + dx + w + gapX, y + dy + h + gapY)
                if (!isInWindow(x + dx, y + dy, x + dx + w, y + dy + h)) continue
                if (taken.any { it[0] < box[2] && box[0] < it[2] && it[1] < box[3] && box[1] < it[3] }) continue
                taken.add(floatArrayOf(x + dx, y + dy, x + dx + w, y + dy + h))
                out.add(PlacedLabel(place, candidate.x, art, dx, dy))
                break
            }
        }
        return out
    }

    private val MapPlace.priority: Int
        get() = when (kind) {
            PlaceKind.COUNTRY -> 1
            PlaceKind.CITY -> if (rank <= 4) 0 else 2
            PlaceKind.STATE -> 3
            PlaceKind.TOWN -> 4
            PlaceKind.VILLAGE -> 5
        }

    private fun MapPlace.isWanted(zoom: Double): Boolean = when (kind) {
        PlaceKind.COUNTRY -> zoom < 5.6
        PlaceKind.STATE -> zoom in 4.6..7.2
        PlaceKind.CITY -> true
        PlaceKind.TOWN -> zoom >= 6.0
        PlaceKind.VILLAGE -> zoom >= 8.0
    }

    private companion object {
        /** From the card's lower left corner: where it says which hour it shows. */
        val CARD_TIME = floatArrayOf(0f, -26f, 86f, 0f)
    }
}

/** The names of two label sets: what both have in the same place, and what only one of them has. */
internal class LabelBlend(mapLabels: List<PlacedLabel>, cardLabels: List<PlacedLabel>) {
    private fun key(it: PlacedLabel) = listOf(it.place.name, it.place.kind, it.x, it.place.y, it.dx, it.dy)
    private val inCard = cardLabels.mapTo(HashSet(), ::key)
    val shared = mapLabels.filter { key(it) in inCard }
    private val sharedKeys = shared.mapTo(HashSet(), ::key)
    val onlyMap = mapLabels.filter { key(it) !in sharedKeys }
    val onlyCard = cardLabels.filter { key(it) !in sharedKeys }
}
