package com.sparkweather.core.designsystem

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.sparkweather.core.model.HourlyIconKind
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

private data class IconKey(val rows: List<String>, val palette: Map<Char, Color>, val width: Int, val height: Int)

private val iconImages = LruCache<IconKey, ImageBitmap>(192)

/**
 * Draws a string grid centred in the canvas. Cell edges sit on whole pixels and neighbours share
 * them, so filled shapes have no anti-aliased seams and translucent colours never overlap.
 *
 * The cells are painted once into a shared bitmap. An icon has over a hundred of them, and as
 * separate rectangles they took the renderer most of a frame on a screen full of icons.
 */
private fun Modifier.pixelMatrix(rows: List<String>, palette: Map<Char, Color>): Modifier = drawWithCache {
    val h = rows.size
    val w = rows.firstOrNull()?.length ?: 0
    val fit = if (w == 0) 0f else minOf(size.width / w, size.height / h)
    // Use whole-pixel cells, which all come out equal, when that barely changes the icon size.
    val whole = fit.roundToInt()
    val cell = if (whole > 0 && abs(whole - fit) <= fit * 0.05f) whole.toFloat() else fit
    val spanX = (cell * w * 0.5f).roundToInt() * 2
    val spanY = (cell * h * 0.5f).roundToInt() * 2
    if (spanX <= 0 || spanY <= 0) return@drawWithCache onDrawBehind { }
    val image = iconImages[IconKey(rows, palette, spanX, spanY)]
        ?: paintMatrix(rows, palette, spanX, spanY).also { iconImages.put(IconKey(rows, palette, spanX, spanY), it) }
    val start = Offset(floor((size.width - spanX) * 0.5f), floor((size.height - spanY) * 0.5f))
    onDrawBehind { drawImage(image, topLeft = start) }
}

private fun paintMatrix(rows: List<String>, palette: Map<Char, Color>, spanX: Int, spanY: Int): ImageBitmap {
    val pixels = IntArray(spanX * spanY)
    val h = rows.size
    val w = rows.first().length
    for (y in 0 until h) {
        for (x in 0 until minOf(w, rows[y].length)) {
            val argb = palette[rows[y][x]]?.toArgb() ?: continue
            for (py in pixelEdge(y, h, spanY) until pixelEdge(y + 1, h, spanY)) {
                val at = py * spanX
                pixels.fill(argb, at + pixelEdge(x, w, spanX), at + pixelEdge(x + 1, w, spanX))
            }
        }
    }
    return Bitmap.createBitmap(pixels, spanX, spanY, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Pixel position of edge [i] of [n] cells across [span], mirrored so symmetric art stays symmetric. */
private fun pixelEdge(i: Int, n: Int, span: Int): Int =
    if (2 * i <= n) (2 * i * span + n) / (2 * n) else span - (2 * (n - i) * span + n) / (2 * n)

/** Colours of the [pixelWeatherIconGrid] cells, shared with renderers outside Compose. */
val PixelWeatherIconPalette = mapOf(
    'W' to Color(0xFFF6FAFF),
    'L' to Color(0xFFD2DFEC),
    'M' to Color(0xFF93A8BD),
    'D' to Color(0xFF566B7F),
    'S' to Color(0xFF3A4C5D),
    'B' to Color(0xFF64CBFF),
    'C' to Color(0xFFBDEEFF),
    'Y' to Color(0xFFFFDE6B),
    'O' to Color(0xFFF2AA4C)
)

/**
 * Upgraded high-DPI 20x18 pixel-art weather icons matching 32352.png / t6346346.png.
 *
 * The renderer centres the whole grid, so keep the empty rows above and below the art balanced.
 * Rain and storm clouds all start on row 1 so they stay level across the hourly strip. Grids are
 * 20 wide and at most 20 tall, which keeps the cell size identical between icons.
 */
@Composable
fun PixelWeatherIcon(
    kind: HourlyIconKind,
    modifier: Modifier = Modifier
) {
    val grid = pixelWeatherIconGrid(kind)
    Spacer(modifier.pixelMatrix(grid, PixelWeatherIconPalette))
}

/** The art behind [PixelWeatherIcon], one string per row. */
fun pixelWeatherIconGrid(kind: HourlyIconKind): List<String> {
    val grid = when (kind) {
        HourlyIconKind.SUN -> listOf(
            "....................",
            ".........Y..........",
            ".........Y..........",
            "....Y....O....Y.....",
            ".....O.......O......",
            ".......OYYYO........",
            "......OYYYYYO.......",
            "......YYYYYYY.......",
            "..YYO.YYYYYYY.OYY...",
            "......YYYYYYY.......",
            "......OYYYYYO.......",
            ".......OYYYO........",
            ".....O.......O......",
            "....Y....O....Y.....",
            ".........Y..........",
            ".........Y..........",
            "...................."
        )
        HourlyIconKind.CLEAR_NIGHT -> listOf(
            "....................",
            "....................",
            ".......OY...........",
            ".....OYY.......W....",
            "....OYYY......WWW...",
            "...OYYY........W....",
            "...YYYY.............",
            "..OYYYYY............",
            "..YYYYYY..........W.",
            "..YYYYYYY......Y....",
            "..OYYYYYYYY..YYO....",
            "...YYYYYYYYYYYY.....",
            "...OYYYYYYYYYYO.....",
            "....OYYYYYYYYO......",
            ".....OYYYYYYO.......",
            ".......OYYO.........",
            "....................",
            "...................."
        )
        HourlyIconKind.PARTLY_CLOUDY_NIGHT -> listOf(
            "....................",
            "...........OY.......",
            ".........OYY........",
            "........OYYY........",
            "........YYYY........",
            ".......OYYYY........",
            ".........YYY........",
            "....LLLL..YYY.....Y.",
            "...LWWWWL..YYYYYYYO.",
            "..LWWWWWWL.....YYY..",
            "..WWWWWWWWLLLL..YO..",
            ".LWWWWWWWWWWWWL.....",
            ".WWWWWWWWWWWWWWL....",
            ".WWWWWWWWWWWWWWW....",
            ".LWWWWWWWWWWWWWL....",
            "..LLLLLLLLLLLLL.....",
            "...MMMMMMMMMMM......",
            "...................."
        )
        HourlyIconKind.CLOUDY -> listOf(
            "....................",
            "....................",
            "....................",
            ".......LLLLLL.......",
            ".....LLWWWWWWL......",
            "....LWWWWWWWWWL.....",
            "...LWWWWWWWWWWWL....",
            "..LWWWWWWWWWWWWLL...",
            ".WWWWWWWWWWWWWWWWL..",
            ".WWWWWWWWWWWWWWWWW..",
            "WWWWWWWWWWWWWWWWWWW.",
            "LWWWWWWWWWWWWWWWWWL.",
            ".LLLLLLLLLLLLLLLLL..",
            "..MMMMMMMMMMMMMMM...",
            "....................",
            "....................",
            "...................."
        )
        HourlyIconKind.LIGHT_RAIN -> listOf(
            "....................",
            "......LLLLL.........",
            "....LLWWWWWWL.......",
            "...LWWWWWWWWWL......",
            "...WWWWWWWWWWLLL....",
            "..LWWWWWWWWWWWWWL...",
            ".LWWWWWWWWWWWWWWWL..",
            ".WWWWWWWWWWWWWWWWW..",
            ".LWWWWWWWWWWWWWWWL..",
            "..LLLLLLLLLLLLLLL...",
            "...MMMMMMMMMMMMM....",
            "....................",
            ".....B.........B....",
            "....C.........C.....",
            "....................",
            "..........B.........",
            ".........C..........",
            "...................."
        )
        HourlyIconKind.MOD_RAIN -> listOf(
            "....................",
            "......LLLLL.........",
            "....LLWWWWLL........",
            "...LWWWWLLLLL.......",
            "...LWWWWLLLLLLLL....",
            "..MLLLLLLLLLLLLLL...",
            ".MLLLLLLLLLLLLLLLM..",
            ".LLLLLLMMMMMMMMMMM..",
            ".MMMMMMMMMMMMMMMMM..",
            "..DDDDDDDDDDDDDDD...",
            "...DDDDDDDDDDDDD....",
            "....................",
            ".....B.......B......",
            "....B.......B.......",
            "...C.....B.C...B....",
            "........B......B....",
            ".......C......C.....",
            "...................."
        )
        HourlyIconKind.HEAVY_RAIN -> listOf(
            "....................",
            "......LLLLL.........",
            "....LLMMMMMM........",
            "...LMMMMMMMMM.......",
            "...LMMMMMMMMMLLL....",
            "..DMMMMMMMMMMMMMM...",
            ".DMMMMMMDDDDDDDDDM..",
            ".DDDDDDDDDDDDDDDDD..",
            ".DDDDDDDDDDDDDDDDD..",
            "..SSSSSSSSSSSSSSS...",
            "...SSSSSSSSSSSSS....",
            "....................",
            ".....B....B....B....",
            "....B....B....B.....",
            "...C....C....C......",
            "........B....B......",
            ".......C....C.......",
            "...................."
        )
        HourlyIconKind.THUNDERSTORM -> listOf(
            "....................",
            "......LLLLL.........",
            "....LLMMMMMM........",
            "...LMMMMMMMMM.......",
            "...LMMMMMMMMMLLL....",
            "..DMMMMMMMMMMMMMM...",
            ".DMMMMMMDDDDDDDDDM..",
            ".DDDDDDDDDDDDDDDDD..",
            "..SSSSSSSSSSSSSSS...",
            ".........YYY........",
            "........YYW.........",
            "....B..YYW..........",
            "...B..YYYYYY....B...",
            "..C......WY....B....",
            "........YY....C.....",
            ".......OY...........",
            "......OO............",
            "...................."
        )
        HourlyIconKind.SNOW -> listOf(
            "....................",
            ".........WW.........",
            "......W..WW..W......",
            ".......W.WW.W.......",
            "........WWWW........",
            "...W.....WW.....W...",
            "....W..C.WW.C..W....",
            ".....W..CWWC..W.....",
            "..WWWWWWWBBWWWWWWW..",
            "..LLLLLLLBBLLLLLLL..",
            ".....L..CLLC..L.....",
            "....L..C.LL.C..L....",
            "...L.....LL.....L...",
            "........LLLL........",
            ".......L.LL.L.......",
            "......L..LL..L......",
            ".........LL.........",
            "...................."
        )
        HourlyIconKind.FOG -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "...LLLLLLLLLLLLLL...",
            "..WWWWWWWWWWWWWWWW..",
            "....................",
            ".WWWWWWWWWWWWWWWWWW.",
            "....................",
            "...LLLLLLLLLLLLLL...",
            "....................",
            "..MMMMMMMMMMMMMMMM..",
            "....................",
            "....LLLLLLLLLLLL....",
            "....................",
            "....................",
            "....................",
            "...................."
        )
    }

    return grid
}

/** Shared with the bitmap renderer used by home screen widgets. */
val WaveIconGrid = listOf(
    "................",
    "................",
    "........CCCC....",
    "......CCWWWWCC..",
    ".....CWWWWWWWWC.",
    "....CWWWBB..CWC.",
    "....CWWBB....C..",
    "...CWWWBB.......",
    "..CWWWWBBB......",
    ".CWWWWWWBBB..CC.",
    "CWWWCCWWWBBCCWWC",
    "WWCCWWCCCCCWWWWW",
    "WWWWWWWWWWWWWWBB",
    "BBBBBBBBBBBBBBBB",
    "................",
    "................"
)
val WaveIconPalette = mapOf('C' to Color(0xFFE2FAFF), 'W' to Color(0xFF5DCFFF), 'B' to Color(0xFF2688DA))

/**
 * Upgraded high-DPI 20x20 outline UI & dock icons matching 32352.png cleanly.
 */
@Composable
fun PixelTinyIcon(
    type: String,
    tint: Color = PixelWeatherPalette.TextPrimary,
    modifier: Modifier = Modifier
) {
    val grid = when (type) {
        "map" -> listOf(
            "....................",
            "....................",
            "....................",
            ".....WWWW........WW.",
            "...WWWWWWWW....WWWW.",
            ".WWWW.WW.WWWWWWWWWW.",
            ".WW...WW...WWWW..WW.",
            ".WW...WW....WW...WW.",
            ".WW...WW....WW...WW.",
            ".WW...WW....WW...WW.",
            ".WW...WW....WW...WW.",
            ".WW...WW....WW...WW.",
            ".WW...WW....WW...WW.",
            ".WW..WWWW...WW...WW.",
            ".WWWWWWWWWW.WW.WWWW.",
            ".WWWW....WWWWWWWW...",
            ".WW........WWWW.....",
            "....................",
            "....................",
            "...................."
        )
        "nav" -> listOf(
            "....................",
            "....................",
            "....................",
            "..............WWW...",
            "............WWWWW...",
            "..........WWW..WW...",
            "........WWW....WW...",
            "......WWW.....WW....",
            "....WWW.......WW....",
            "..WWW........WW.....",
            "..WWWWWWWW...WW.....",
            "........WW..WW......",
            "........WW..WW......",
            "........WW.WW.......",
            "........WW.WW.......",
            ".........WWW........",
            ".........WWW........",
            "..........W.........",
            "....................",
            "...................."
        )
        "list" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            ".WW...WWWWWWWWWWWWW.",
            ".WW...WWWWWWWWWWWWW.",
            "....................",
            "....................",
            "....................",
            ".WW...WWWWWWWWWWWWW.",
            ".WW...WWWWWWWWWWWWW.",
            "....................",
            "....................",
            "....................",
            ".WW...WWWWWWWWWWWWW.",
            ".WW...WWWWWWWWWWWWW.",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        // The sun stands clear of the cloud, so the pair still reads in one colour
        "cloud", "cloud_sun" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            ".............YYYY...",
            "............YYYYYY..",
            "...........YYYYYYYY.",
            ".....WWWWW..YYYYYYY.",
            "....WWWWWWW..YYYYYY.",
            "...WWWWWWWWW.YYYYYY.",
            "..WWWWWWWWWW...YYY..",
            ".WWWWWWWWWWWWW..Y...",
            "WWWWWWWWWWWWWWW.....",
            "WWWWWWWWWWWWWWWW....",
            "WWWWWWWWWWWWWWWW....",
            ".WWWWWWWWWWWWWW.....",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "wave" -> WaveIconGrid
        "drop", "drop_blue" -> listOf(
            "....................",
            ".........WW.........",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WWWWWWWW......",
            ".....WWWCWWWWWW.....",
            "....WWWCWWWWWWWW....",
            "...WWWCCWWWWWWWWW...",
            "...WWCCWWWWWWWWWW...",
            "..WWWCCWWWWWWWWWWW..",
            "..WWWCCWWWWWWWWWWW..",
            "..WWWWWWWWWWWWWWWW..",
            "..WWWWWWWWWWWWWWWW..",
            "...WWWWWWWWWWWWWW...",
            "...WWWWWWWWWWWWWW...",
            "....WWWWWWWWWWWW....",
            ".....WWWWWWWWWW.....",
            ".......WWWWWW.......",
            "....................",
            "...................."
        )
        "wind" -> listOf(
            "....................",
            "....................",
            "....................",
            "...........WWW......",
            "..........WW.WW.....",
            "............WW......",
            ".WWWWWWWWWWWW.......",
            "....................",
            "....................",
            ".WWWWWWWWWWWWWWWW...",
            "................WW..",
            "...............WW...",
            "....................",
            ".WWWWWWWWWWWWW......",
            ".............WW.....",
            ".............WW.....",
            "...........WWW......",
            "....................",
            "....................",
            "...................."
        )
        "calendar" -> listOf(
            "....................",
            "....................",
            "....WW........WW....",
            "..WWWWWWWWWWWWWWWW..",
            ".WW..WW......WW..WW.",
            ".WWWWWWWWWWWWWWWWWW.",
            ".WW..............WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..............WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..............WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..WW..WW..WW..WW.",
            ".WW..............WW.",
            ".WWWWWWWWWWWWWWWWWW.",
            "..WWWWWWWWWWWWWWWW..",
            "....................",
            "...................."
        )
        "snow" -> listOf(
            "............",
            ".....WW.....",
            "..W..WW..W..",
            "...W.WW.W...",
            "....CCCC....",
            ".WWWCBBCWWW.",
            ".WWWCBBCWWW.",
            "....CCCC....",
            "...W.WW.W...",
            "..W..WW..W..",
            ".....WW.....",
            "............"
        )
        "aqi" -> listOf(
            "....................",
            "....................",
            "....................",
            "..WW....WW....WW....",
            "..WW....WW....WW....",
            "....................",
            "....................",
            ".....WW....WW....WW.",
            ".....WW....WW....WW.",
            "....................",
            "....................",
            "..WW....WW....WW....",
            "..WW....WW....WW....",
            "....................",
            "....................",
            ".....WW....WW....WW.",
            ".....WW....WW....WW.",
            "....................",
            "....................",
            "...................."
        )
        "uv" -> listOf(
            "....................",
            ".........WW.........",
            ".........WW.........",
            "...WW..........WW...",
            "...W............W...",
            ".......WWWWWW.......",
            "......WWWWWWWW......",
            ".....WWWWWWWWWW.....",
            ".....WWWWWWWWWW.....",
            ".WW..WWWWWWWWWW..WW.",
            ".WW..WWWWWWWWWW..WW.",
            ".....WWWWWWWWWW.....",
            ".....WWWWWWWWWW.....",
            "......WWWWWWWW......",
            ".......WWWWWW.......",
            "...W............W...",
            "...WW..........WW...",
            ".........WW.........",
            ".........WW.........",
            "...................."
        )
        "sunrise" -> listOf(
            "....................",
            "....................",
            ".........WW.........",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WWWWWWWW......",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            "....................",
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            ".WW.WWWWWWWWWWWW.WW.",
            "....WWWWWWWWWWWW....",
            "....................",
            ".WWWWWWWWWWWWWWWWWW.",
            ".WWWWWWWWWWWWWWWWWW.",
            "....................",
            "...................."
        )
        "sunset" -> listOf(
            "....................",
            "....................",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            "......WWWWWWWW......",
            ".......WWWWWW.......",
            "........WWWW........",
            ".........WW.........",
            "....................",
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            ".WW.WWWWWWWWWWWW.WW.",
            "....WWWWWWWWWWWW....",
            "....................",
            ".WWWWWWWWWWWWWWWWWW.",
            ".WWWWWWWWWWWWWWWWWW.",
            "....................",
            "...................."
        )
        "thermo" -> listOf(
            "....................",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WW....WW......",
            "......WW....WW......",
            "......WW....WW......",
            "......WW.WW.WW......",
            "......WW.WW.WW......",
            "......WW.WW.WW......",
            "......WW.WW.WW......",
            "......WW.WW.WW......",
            "......WW.WW.WW......",
            ".....WW..WW..WW.....",
            "....WW..WWWW..WW....",
            "....WW.WWWWWW.WW....",
            "....WW.WWWWWW.WW....",
            "....WW..WWWW..WW....",
            ".....WW......WW.....",
            "......WWWWWWWW......",
            "...................."
        )
        "humidity" -> listOf(
            "....................",
            "....................",
            ".........WW.........",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WW....WW......",
            ".....WW......WW.....",
            "....WW...CC...WW....",
            "....WW..CC....WW....",
            "...WW..CC......WW...",
            "...WW..CC......WW...",
            "...WW..........WW...",
            "...WW..........WW...",
            "....WW........WW....",
            "....WW........WW....",
            ".....WWWWWWWWWW.....",
            "......WWWWWWWW......",
            ".......WWWWWW.......",
            "....................",
            "...................."
        )
        "visibility" -> listOf(
            "....................",
            "....................",
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            "...WWWWWWWWWWWWWW...",
            "..WWWWWW....WWWWWW..",
            ".WWWWWW......WWWWWW.",
            "WWWWWW...WW...WWWWWW",
            "WWWWWW..WWWW..WWWWWW",
            "WWWWWW..WWWW..WWWWWW",
            "WWWWWW...WW...WWWWWW",
            ".WWWWWW......WWWWWW.",
            "..WWWWWW....WWWWWW..",
            "...WWWWWWWWWWWWWW...",
            ".....WWWWWWWWWW.....",
            ".......WWWWWW.......",
            "....................",
            "....................",
            "...................."
        )
        "pressure" -> listOf(
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            "....WWW......WWW....",
            "...WWW........WWW...",
            "..WWW..........WWW..",
            "..WW........WW..WW..",
            ".WW........WW....WW.",
            ".WW......WWW.....WW.",
            ".WW.....WWWW.....WW.",
            ".WW.....WWWW.....WW.",
            ".WW......WW......WW.",
            ".WW..............WW.",
            "..WW............WW..",
            "..WWW..........WWW..",
            "...WWW........WWW...",
            "....WWW......WWW....",
            ".....WWWWWWWWWW.....",
            ".......WWWWWW.......",
            "...................."
        )
        "moon" -> listOf(
            "....................",
            "....................",
            "........W...........",
            "......WWW...........",
            "....WWWW............",
            "....WWWW............",
            "...WWWWW............",
            "...WWWWW............",
            "..WWWWWW............",
            "..WWWWWWW...........",
            "..WWWWWWWW..........",
            "..WWWWWWWWW.....WW..",
            "...WWWWWWWWWWWWWW...",
            "...WWWWWWWWWWWWWW...",
            "....WWWWWWWWWWWW....",
            "....WWWWWWWWWWWW....",
            "......WWWWWWWW......",
            "........WWWW........",
            "....................",
            "...................."
        )
        "search" -> listOf(
            "....................",
            "....................",
            "......WWWW..........",
            "....WWWWWWWW........",
            "...WWW....WWW.......",
            "...WW......WW.......",
            "..WW........WW......",
            "..WW........WW......",
            "..WW........WW......",
            "..WW........WW......",
            "...WW......WW.......",
            "...WWW....WWW.......",
            "....WWWWWWWWWW......",
            "......WWWW..WWW.....",
            ".............WWW....",
            "..............WWW...",
            "...............WWW..",
            "................WW..",
            "....................",
            "...................."
        )
        "pencil" -> listOf(
            "....................",
            "....................",
            "....................",
            ".............WW.....",
            "............WWWW....",
            "...........W.WWW....",
            "..........WWW.W.....",
            ".........WWWWW......",
            "........WWWWW.......",
            ".......WWWWW........",
            "......WWWWW.........",
            ".....WWWWW..........",
            "....WWWWW...........",
            "...WWWWW............",
            "...WWWW.............",
            "...WWW..............",
            "...WW...............",
            "....................",
            "....................",
            "...................."
        )
        "units" -> listOf(
            "....................",
            "....................",
            "....................",
            "..............WWWW..",
            "..............W..W..",
            "..............W..W..",
            "........WWWW..W..W..",
            "........W..W..W..W..",
            "........W..W..W..W..",
            "..WWWW..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..W..W..W..W..W..W..",
            "..WWWW..WWWW..WWWW..",
            "....................",
            "....................",
            "...................."
        )
        "settings" -> listOf(
            "....................",
            "........WWWW........",
            "........W..W........",
            "....WW..W..W..WW....",
            "...W..WW....WW..W...",
            "...W............W...",
            "....W..........W....",
            "....W...WWWW...W....",
            ".WWW...WW..WW...WWW.",
            ".W.....W....W.....W.",
            ".W.....W....W.....W.",
            ".WWW...WW..WW...WWW.",
            "....W...WWWW...W....",
            "....W..........W....",
            "...W............W...",
            "...W..WW....WW..W...",
            "....WW..W..W..WW....",
            "........W..W........",
            "........WWWW........",
            "...................."
        )
        "sliders" -> listOf(
            "....................",
            "....................",
            "....................",
            ".....WWW............",
            "..WWWW.WWWWWWWWWWW..",
            ".....WWW............",
            "....................",
            "....................",
            "............WWW.....",
            "..WWWWWWWWWW.WWWWW..",
            "............WWW.....",
            "....................",
            "....................",
            ".......WWW..........",
            "..WWWWWW.WWWWWWWWW..",
            ".......WWW..........",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "plane" -> listOf(
            "....................",
            "....................",
            "....................",
            ".........WW.........",
            "........WWWW........",
            "........WWWW........",
            "........WWWW........",
            "......WWWWWWWW......",
            "....WWWWWWWWWWWW....",
            "..WWWWWWWWWWWWWWWW..",
            ".WWWWW..WWWW..WWWWW.",
            "........WWWW........",
            "........WWWW........",
            ".........WW.........",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            ".....WW..WW..WW.....",
            "....................",
            "....................",
            "...................."
        )
        "minus" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....WWWWWWWWWWWW....",
            "....WWWWWWWWWWWW....",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "drag" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "..WWWWWWWWWWWWWWWW..",
            "..WWWWWWWWWWWWWWWW..",
            "....................",
            "....................",
            "..WWWWWWWWWWWWWWWW..",
            "..WWWWWWWWWWWWWWWW..",
            "....................",
            "....................",
            "..WWWWWWWWWWWWWWWW..",
            "..WWWWWWWWWWWWWWWW..",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "more" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...WW....WW....WW...",
            "..WWWW..WWWW..WWWW..",
            "..WWWW..WWWW..WWWW..",
            "...WW....WW....WW...",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "close" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....WW........WW....",
            "....WWW......WWW....",
            ".....WWW....WWW.....",
            "......WWW..WWW......",
            ".......WWWWWW.......",
            "........WWWW........",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WWW..WWW......",
            ".....WWW....WWW.....",
            "....WWW......WWW....",
            "....WW........WW....",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "plus" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            "....WWWWWWWWWWWW....",
            "....WWWWWWWWWWWW....",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "trash" -> listOf(
            "....................",
            "....................",
            "....................",
            ".......WWWWWW.......",
            "....WWWWWWWWWWWW....",
            "....WWWWWWWWWWWW....",
            ".....WW......WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW..WW..WW.....",
            ".....WW......WW.....",
            "......WWWWWWWW......",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "layers" -> listOf(
            "....................",
            "....................",
            "........WWWW........",
            "......WWWWWWWW......",
            "....WWWWWWWWWWWW....",
            "..WWWWWWWWWWWWWWWW..",
            "....WWWWWWWWWWWW....",
            "......WWWWWWWW......",
            "..WW....WWWW....WW..",
            "....WW........WW....",
            "......WW....WW......",
            "........WWWW........",
            "..WW............WW..",
            "....WW........WW....",
            "......WW....WW......",
            "........WWWW........",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "play" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "......WW............",
            "......WWWW..........",
            "......WWWWWW........",
            "......WWWWWWWW......",
            "......WWWWWWWWWW....",
            "......WWWWWWWWWWWW..",
            "......WWWWWWWWWW....",
            "......WWWWWWWW......",
            "......WWWWWW........",
            "......WWWW..........",
            "......WW............",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "pause" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            ".....WWW....WWW.....",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "check" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...............WW...",
            "..............WWW...",
            ".............WWW....",
            "............WWW.....",
            "...WW......WWW......",
            "...WWW....WWW.......",
            "....WWW..WWW........",
            ".....WWWWWW.........",
            "......WWWW..........",
            ".......WW...........",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "clock" -> listOf(
            "....................",
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            "....WWW......WWW....",
            "...WW....WW....WW...",
            "...WW....WW....WW...",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW.....WWWWW..WW..",
            "..WW.....WWWWW..WW..",
            "..WW............WW..",
            "...WW..........WW...",
            "...WW..........WW...",
            "....WWW......WWW....",
            ".....WWWWWWWWWW.....",
            ".......WWWWWW.......",
            "....................",
            "...................."
        )
        "chart" -> listOf(
            "....................",
            "....................",
            ".WW.................",
            ".WW.................",
            ".WW.........WWWWWWW.",
            ".WW............WWWW.",
            ".WW...........WWWWW.",
            ".WW...WW.....WWW.WW.",
            ".WW..WWWW...WWW..WW.",
            ".WW.WWWWWW.WWW......",
            ".WWWWW..WWWWW.......",
            ".WWWW....WWW........",
            ".WWW................",
            ".WW.................",
            ".WW.................",
            ".WWWWWWWWWWWWWWWWWW.",
            ".WWWWWWWWWWWWWWWWWW.",
            "....................",
            "....................",
            "...................."
        )
        "updown" -> listOf(
            "....................",
            ".........WW.........",
            "........WWWW........",
            ".......WWWWWW.......",
            "......WWW..WWW......",
            ".....WWW....WWW.....",
            "....WWW......WWW....",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....WWW......WWW....",
            ".....WWW....WWW.....",
            "......WWW..WWW......",
            ".......WWWWWW.......",
            "........WWWW........",
            ".........WW.........",
            "....................",
            "...................."
        )
        "chevron_down" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            ".WWW............WWW.",
            "..WWW..........WWW..",
            "...WWW........WWW...",
            "....WWW......WWW....",
            ".....WWW....WWW.....",
            "......WWW..WWW......",
            ".......WWWWWW.......",
            "........WWWW........",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "mic" -> listOf(
            "....................",
            "....................",
            "........WWWW........",
            ".......WWWWWW.......",
            ".......WWWWWW.......",
            ".......WWWWWW.......",
            ".......WWWWWW.......",
            ".......WWWWWW.......",
            "....WW.WWWWWW.WW....",
            "....WW.WWWWWW.WW....",
            "....WW..WWWW..WW....",
            "....WW........WW....",
            ".....WWW....WWW.....",
            "......WWWWWWWW......",
            ".........WW.........",
            ".........WW.........",
            "......WWWWWWWW......",
            "......WWWWWWWW......",
            "....................",
            "...................."
        )
        "bubble" -> listOf(
            "....................",
            "..WWWWWWWWWWWWWWWW..",
            ".WWWWWWWWWWWWWWWWWW.",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            ".WWWWWWWWWWWWWWWWWW.",
            "..WWWWWWWWWWWWWWWW..",
            "....WWWWWW..........",
            "....WWWW............",
            "....WW..............",
            "...................."
        )
        "bubble_mark" -> listOf(
            "....................",
            "....................",
            "....................",
            "....................",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            ".........WW.........",
            "....................",
            "....................",
            ".........WW.........",
            ".........WW.........",
            "....................",
            "....................",
            "....................",
            "....................",
            "....................",
            "...................."
        )
        "open_out" -> listOf(
            "..WWWWWWWWWWWWWWWW..",
            ".WWWWWWWWWWWWWWWWWW.",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWW........WWWWW",
            "WWWWWWW........WWWWW",
            "WWWWWWWWWWW....WWWWW",
            "WWWWWWWWWW.....WWWWW",
            "WWWWWWWWW...W..WWWWW",
            "WWWWWWWW...WW..WWWWW",
            "WWWWWWW...WWW..WWWWW",
            "WWWWWW...WWWW..WWWWW",
            "WWWWW...WWWWWWWWWWWW",
            "WWWWW..WWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            "WWWWWWWWWWWWWWWWWWWW",
            ".WWWWWWWWWWWWWWWWWW.",
            "..WWWWWWWWWWWWWWWW.."
        )
        "issue" -> listOf(
            "....................",
            "....................",
            ".......WWWWWW.......",
            ".....WWWWWWWWWW.....",
            "....WWW......WWW....",
            "...WW..........WW...",
            "...WW....WW....WW...",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW.....WW.....WW..",
            "..WW............WW..",
            "...WW....WW....WW...",
            "...WW....WW....WW...",
            "....WWW......WWW....",
            ".....WWWWWWWWWW.....",
            ".......WWWWWW.......",
            "....................",
            "...................."
        )
        else -> listOf(
            "....WWWW....",
            "..WW....WW..",
            ".W..WWWW..W.",
            ".W.W....W.W.",
            ".W.W....W.W.",
            ".W..WWWW..W.",
            "..WW....WW..",
            "....WWWW...."
        )
    }

    val palette = if (type == "wave") {
        WaveIconPalette
    } else if (type == "drop_blue") {
        mapOf(
            'W' to Color(0xFF5DC4FF),
            'C' to Color(0xFFD8F5FF)
        )
    } else if (type == "snow") {
        mapOf(
            'W' to tint,
            'C' to Color(0xFFBDEEFF),
            'B' to Color(0xFF64CBFF)
        )
    } else {
        mapOf(
            'W' to tint,
            'Y' to if (type == "cloud_sun") Color(0xFFFFCC2E) else tint,
            'C' to tint.copy(alpha = 0.72f)
        )
    }

    Spacer(modifier.pixelMatrix(grid, palette))
}
