package com.sparkweather.core.shaders

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Composes the basemap and one weather layer in a single pass.
 *
 * Everything is evaluated per map cell and cells are anchored to the ground, so the dither pattern
 * travels with the map instead of crawling through it. The forecast lattice is regular in Web
 * Mercator, like the map, so reading it is one linear texture fetch per hour.
 */
internal const val WEATHER_MAP_AGSL = """
uniform shader uPlate;        // Ground class in red, one texel per cell
uniform shader uFieldA;       // Hour before: ramp position, snow share, data present
uniform shader uFieldB;       // Hour after
uniform shader uRamp;         // Row 0 rain or the only scale, row 1 snow
uniform shader uGround;       // Row 0 colour of a class, row 1 how it shades the weather above it
uniform float2 uPlateOrigin;  // Screen px of the plate's top left corner
uniform float2 uPlateSize;    // Cells
uniform float uCell;          // Screen px per cell
uniform float2 uFieldOffset;  // Field texel of cell 0, 0
uniform float2 uFieldScale;   // Field texels per cell
uniform float2 uFieldSize;    // Texels
uniform float uBare;          // The card-to-map transition shows just the ground, not missing data
uniform float uHourMix;
uniform float uRampLast;
uniform float uHasSnow;
uniform float2 uAnchor;       // Cell 0, 0 counted from a fixed spot on the ground: flakes stay with the map
uniform float uSnowOn;        // 0: nowhere in this forecast does it snow, so no flakes to look for
uniform float uCoverScale;    // Ramp position times this is 1 where precipitation is opaque
uniform float4 uSnowLife;     // Lives that flakes of each lifetime have lived, wrapped
uniform float4 uSnowAge;      // How far they are into the present one, 0..1
uniform float uSnowStill;     // 1: every block shows one flake and keeps it
uniform float uFlashOn;       // 0: no lightning to work out
uniform float4 uFlash[${MapFlash.MAX}];     // Centre and radius in cells from the plate's corner, light 0..1
uniform float uFlashPeak;     // Gain of a flash's spark: 1 unless the display has room above white
uniform float uSnowPeak;      // The same of a flake at its brightest

float bayer2(float2 a) {
    a = floor(a);
    return fract(a.x * 0.5 + a.y * a.y * 0.75);
}

float bayer8(float2 p) {
    return bayer2(p) + 0.25 * bayer2(0.5 * p) + 0.0625 * bayer2(0.25 * p);
}

// MapSnow in Kotlin does the same for the card: keep the two alike
float wrap(float x, float by) {
    return x - by * floor((x + 0.5) / by);
}

float shuffle(float x) {
    return wrap((34.0 * x + 1.0) * x, 289.0);
}

float flake(float seed, float slot, float2 at, float presence) {
    float character = shuffle(seed + 1.0 + 7.0 * slot);
    float4 kind = step(abs(float4(0.0, 1.0, 2.0, 3.0) - wrap(character, 4.0)), float4(0.5));
    float started = dot(uSnowAge, kind) + wrap(floor((character + 0.5) / 4.0), 64.0) / 64.0;
    float life = dot(uSnowLife, kind) + floor(started);
    float age = fract(started);
    float place = shuffle(shuffle(seed + 3.0 + 11.0 * slot) + wrap(life, 289.0));
    float2 spot = float2(wrap(place, ${MapSnow.SPOTS}.0), wrap(floor((place + 0.5) / ${MapSnow.SPOTS}.0), ${MapSnow.SPOTS}.0));
    float brightness = min(clamp(age / ${MapSnow.FADE}, 0.0, 1.0), clamp((${MapSnow.GONE} - age) / ${MapSnow.FADE}, 0.0, 1.0));
    brightness = mix(brightness, 1.0 - slot, uSnowStill);
    float2 d = abs(at - spot);
    float away = d.x + d.y;
    // The flake, and its glow on the four cells beside it
    float share = step(away, 0.5) + ${MapSnow.GLOW} * step(0.5, away) * step(away, 1.5);
    return share * floor(brightness * presence * ${MapSnow.TONES}.0 + 0.5) / ${MapSnow.TONES}.0;
}

// The brightest light on a cell from the flakes of one block
float flakes(float2 block, float2 at, float presence) {
    float seed = shuffle(shuffle(wrap(block.x, ${MapSnow.WRAP}.0)) + wrap(block.y, ${MapSnow.WRAP}.0));
    return max(flake(seed, 0.0, at, presence), flake(seed, 1.0, at, presence));
}

half4 main(float2 fragCoord) {
    float2 cell = floor((fragCoord - uPlateOrigin) / uCell);
    float2 inside = step(float2(0.0), cell) * step(cell, uPlateSize - 1.0);
    float ground = floor(float(uPlate.eval(cell + 0.5).r) * 15.0 + 0.5) * inside.x * inside.y;
    half3 base = uGround.eval(float2(ground + 0.5, 0.5)).rgb;
    half3 shade = uGround.eval(float2(ground + 0.5, 1.5)).rgb;
    float checker = mod(cell.x + cell.y, 2.0);
    // Blue holds a lift that applies to every other cell only: a dithered tint for built-up land
    half lift = shade.g + shade.b * half(checker);
    base += half3(0.55, 0.72, 0.9) * (shade.b * half(checker));
    if (uBare > 0.5) return half4(base, 1.0);

    float2 f = cell * uFieldScale + uFieldOffset;
    float2 onField = step(float2(0.5), f) * step(f, uFieldSize - 0.5);
    half4 v = mix(uFieldA.eval(f), uFieldB.eval(f), half(uHourMix));
    if (v.b * half(onField.x * onField.y) < 0.98) {
        // No data: thin diagonal hatching that no layer uses
        half hatch = half(step(mod(cell.x + cell.y, 8.0), 0.5));
        return half4(base + half3(0.075, 0.085, 0.10) * hatch, 1.0);
    }

    float threshold = bayer8(cell);
    float snow = uHasSnow * step(threshold + 0.004, float(v.g));
    float index = min(floor(float(v.r) * uRampLast + threshold), uRampLast);
    half4 w = uRamp.eval(float2(index + 0.5, snow + 0.5));

    // Sparse flakes, so snow is told from rain by more than colour. Each fades out in time and
    // another fades in on a different cell of its block: falling snow, with nothing moving
    float fleck = 0.0;
    float presence = uSnowOn * clamp(float(v.r) * uCoverScale, 0.0, 1.0) *
        smoothstep(${MapSnow.SHARE_FROM}, ${MapSnow.SHARE_TO}, float(v.g));
    if (presence > ${0.5f / MapSnow.TONES}) {
        float2 here = cell + uAnchor;
        float2 block = floor((here + 0.5) / ${MapSnow.BLOCK}.0);
        float2 at = here - block * ${MapSnow.BLOCK}.0;
        fleck = flakes(block, at, presence);
        // The last cells of a block have no flakes, but catch the glow of the next block's
        float2 edge = step(${MapSnow.SPOTS}.0 - 0.5, at);
        edge.y *= 1.0 - edge.x;
        if (edge.x + edge.y > 0.5) fleck = max(fleck, flakes(block + edge, at - edge * ${MapSnow.BLOCK}.0, presence));
    }

    half3 over = w.rgb * shade.r + half3(0.72, 0.86, 1.0) * (lift + ${MapSnow.LIFT} * half(fleck) * w.a) * w.a;
    half3 color = clamp(over + base * (1.0 - w.a), half3(0.0), half3(1.0));
    // A flake in its brighter tones shines, where the display has room above white; its glow a little
    color *= half(1.0 + (uSnowPeak - 1.0) * float(w.a) * max(fleck * 1.5 - 0.5, fleck * step(fleck, ${MapSnow.GLOW} + 0.01)));

    // Lightning is only ever its light in the precipitation around it: more where that is thick,
    // none on bare ground, in a few dithered tones
    if (uFlashOn > 0.5) {
        float glow = 0.0;
        for (int i = 0; i < ${MapFlash.MAX}; i++) {
            float2 away = (cell + 0.5 - uFlash[i].xy) / max(uFlash[i].z, 1.0);
            float reach = max(1.0 - dot(away, away), 0.0);
            glow += uFlash[i].w * reach * reach;
        }
        float scatter = mix(${MapFlash.THIN_CLOUD}, 1.0, smoothstep(0.0, ${MapFlash.THICK_FROM}, float(v.r)));
        float tone = min(floor(min(glow, 1.0) * float(w.a) * scatter * ${MapFlash.TONES}.0 + threshold), ${MapFlash.TONES}.0) / ${MapFlash.TONES}.0;
        color = mix(color, half3(${MapFlash.RED}, ${MapFlash.GREEN}, ${MapFlash.BLUE}), half(tone * ${MapFlash.MIX}));
        // Only the two brightest tones go above white, and only where there is room for it
        color *= half(1.0 + (uFlashPeak - 1.0) * ${MapFlash.CLOUD} * max(2.0 * tone - 1.0, 0.0));
        // And in the middle a small star with four thin rays, as bright as the display can
        if (float(w.a) * scatter > ${MapFlash.SPARK_CLOUD}) {
            for (int i = 0; i < ${MapFlash.MAX}; i++) {
                float light = (uFlash[i].w - ${MapFlash.SPARK_FROM}) / ${1f - MapFlash.SPARK_FROM};
                float2 off = abs(cell - floor(uFlash[i].xy));
                float arm = max(uFlash[i].z * ${MapFlash.SPARK} * light, 1.0);
                if (light >= 0.0 && sqrt(off.x) + sqrt(off.y) <= sqrt(arm) + 0.001) color = half3(half(uFlashPeak));
            }
        }
    }
    return half4(color, 1.0);
}
"""

/**
 * Enlarges a map painted at one pixel per cell. The cell of a screen pixel is worked out exactly as in
 * [WEATHER_MAP_AGSL], so the picture is the same as if that had run for every pixel of the screen, at
 * any zoom, for a small part of the cost.
 */
private const val MAP_ENLARGE_AGSL = """
uniform shader uCells;        // One pixel per cell, uFirst at the top left
uniform float2 uPlateOrigin;
uniform float uCell;
uniform float2 uFirst;
uniform float2 uCount;
half4 main(float2 fragCoord) {
    float2 cell = floor((fragCoord - uPlateOrigin) / uCell) - uFirst;
    return uCells.eval(clamp(cell, float2(0.0), uCount - 1.0) + 0.5);
}
"""

/** The cells of a plate that a window shows, painted at one pixel each and enlarged by [effect]. */
class MapCells(private val origin: Offset, private val cellPx: Float, window: Size) {
    private val firstX = floor(-origin.x / cellPx)
    private val firstY = floor(-origin.y / cellPx)
    /** One more than fits, for the parts of cells at both edges. */
    val count = Size(ceil(window.width / cellPx) + 1f, ceil(window.height / cellPx) + 1f)
    /** Where the plate's corner lies in the small picture. */
    val plateOrigin = Offset(-firstX, -firstY)

    fun effect(enlarger: MapEnlarger): RenderEffect = enlarger.shader.run {
        setFloatUniform("uPlateOrigin", origin.x, origin.y)
        setFloatUniform("uCell", cellPx)
        setFloatUniform("uFirst", firstX, firstY)
        setFloatUniform("uCount", count.width, count.height)
        android.graphics.RenderEffect.createRuntimeShaderEffect(this, "uCells").asComposeRenderEffect()
    }
}

class MapEnlarger {
    internal val shader = RuntimeShader(MAP_ENLARGE_AGSL)
}

/** Cells after which the snow pattern repeats, so an anchor wrapped to it loses nothing. */
const val MAP_ANCHOR_WRAP = MapSnow.BLOCK * MapSnow.WRAP

/** What the basemap plate stores for a cell. Later entries are drawn over earlier ones. */
enum class MapGround(val color: Long, val shade: Float, val lift: Float, val dither: Float) {
    LAND(0xFF17232F, 1f, 0f, 0f),
    WOOD(0xFF16272D, 0.96f, 0f, 0f),
    URBAN(0xFF1A2733, 1f, 0.01f, 0.05f),
    WATER(0xFF0C1520, 0.66f, 0f, 0f),
    RIVER(0xFF0F1B28, 0.76f, 0f, 0f),
    MINOR_ROAD(0xFF22313F, 1f, 0.05f, 0f),
    MAJOR_ROAD(0xFF2A3B4B, 1f, 0.10f, 0f),
    COAST(0xFF34495C, 1f, 0.14f, 0f),
    STATE_BORDER(0xFF3C5367, 1f, 0.20f, 0f),
    COUNTRY_BORDER(0xFF7390AA, 1f, 0.42f, 0f);

    /** ARGB to paint into the plate. */
    val plateColor: Int get() = (0xFF shl 24) or (ordinal * 17 shl 16)
}

/** Two neighbouring hours of a layer as textures, and where cell 0, 0 of the plate falls on them. */
class MapFieldSlice(
    val before: Bitmap,
    val after: Bitmap,
    val hourMix: Float,
    val offset: Offset,
    val texelsPerCell: Float,
    /** False when no hour of the forecast has snow anywhere, so flakes need not be looked for. */
    val hasSnow: Boolean = false,
    /** See [MapSnow.presence]: what turns the ramp position into how much of the colour shows. */
    val coverScale: Float = 1f
)

/** Rows of colour steps: one scale, or rain and snow. */
class MapPalette(val bitmap: Bitmap) {
    val hasSnow: Boolean get() = bitmap.height > 1
}

class WeatherMapShader {
    private val shader = hdrAwareShader(
        WEATHER_MAP_AGSL,
        // Bound as buffers: plain sRGB numbers and data on every kind of display
        rawInputs = setOf("uPlate", "uFieldA", "uFieldB", "uRamp", "uGround")
    )
    private val brush = ShaderBrush(shader)
    private val bound = HashMap<String, Bitmap>()
    private val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private val stillSnow = SnowClock()

    init {
        val classes = MapGround.entries
        val pixels = IntArray(classes.size * 2)
        classes.forEach {
            pixels[it.ordinal] = it.color.toInt()
            pixels[classes.size + it.ordinal] = (0xFF shl 24) or
                (channel(it.shade) shl 16) or (channel(it.lift) shl 8) or channel(it.dither)
        }
        bind("uGround", Bitmap.createBitmap(pixels, classes.size, 2, Bitmap.Config.ARGB_8888), linear = false)
    }

    private fun channel(v: Float): Int = (v * 255f + 0.5f).toInt().coerceIn(0, 255)

    /**
     * [anchorX] and [anchorY] say which cell of the ground the plate's corner is, wrapped to
     * [MAP_ANCHOR_WRAP]: snowflakes are placed by it, so they stay put when the plate is renewed.
     * Without [effects] flakes are still and nothing flashes.
     */
    fun DrawScope.drawMap(
        plate: Bitmap?,
        origin: Offset,
        cellPx: Float,
        field: MapFieldSlice?,
        palette: MapPalette,
        anchorX: Float = 0f,
        anchorY: Float = 0f,
        effects: MapEffects? = null,
        area: Size = size,
        bare: Boolean = false
    ) {
        bind("uPlate", plate ?: empty, linear = false)
        bind("uRamp", palette.bitmap, linear = false)
        bind("uFieldA", field?.before ?: empty, linear = true)
        bind("uFieldB", field?.after ?: empty, linear = true)
        shader.setFloatUniform("uPlateOrigin", origin.x, origin.y)
        shader.setFloatUniform("uPlateSize", plate?.width?.toFloat() ?: 0f, plate?.height?.toFloat() ?: 0f)
        shader.setFloatUniform("uCell", cellPx)
        shader.setFloatUniform("uFieldOffset", field?.offset?.x ?: 0f, field?.offset?.y ?: 0f)
        shader.setFloatUniform("uFieldScale", field?.texelsPerCell ?: 0f, field?.texelsPerCell ?: 0f)
        shader.setFloatUniform("uFieldSize", field?.before?.width?.toFloat() ?: 0f, field?.before?.height?.toFloat() ?: 0f)
        shader.setFloatUniform("uBare", if (bare) 1f else 0f)
        shader.setFloatUniform("uHourMix", field?.hourMix ?: 0f)
        shader.setFloatUniform("uRampLast", palette.bitmap.width - 1f)
        shader.setFloatUniform("uHasSnow", if (palette.hasSnow) 1f else 0f)
        shader.setFloatUniform("uAnchor", anchorX, anchorY)
        shader.setFloatUniform("uSnowOn", if (palette.hasSnow && field?.hasSnow == true) 1f else 0f)
        shader.setFloatUniform("uCoverScale", field?.coverScale ?: 1f)
        val snow = effects?.snow ?: stillSnow
        shader.setFloatUniform("uSnowLife", snow.life)
        shader.setFloatUniform("uSnowAge", snow.age)
        shader.setFloatUniform("uSnowStill", if (snow.isStill) 1f else 0f)
        shader.setFloatUniform("uSnowPeak", effects?.snowPeak ?: 1f)
        val isFlashing = effects != null && effects.flashCount > 0
        shader.setFloatUniform("uFlashOn", if (isFlashing) 1f else 0f)
        // Left as they were while nothing flashes: the shader does not read them then
        if (effects != null && isFlashing) {
            shader.setFloatUniform("uFlash", effects.flashes)
            shader.setFloatUniform("uFlashPeak", effects.flashPeak)
        }
        drawRect(brush, size = area)
    }

    /** Input buffers are read as raw values, without colour management. */
    private fun bind(name: String, bitmap: Bitmap, linear: Boolean) {
        if (bound[name] === bitmap) return
        bound[name] = bitmap
        shader.setInputBuffer(
            name,
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = if (linear) BitmapShader.FILTER_MODE_LINEAR else BitmapShader.FILTER_MODE_NEAREST
            }
        )
    }
}
