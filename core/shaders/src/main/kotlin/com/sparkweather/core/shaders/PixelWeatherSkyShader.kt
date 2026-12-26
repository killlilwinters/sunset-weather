package com.sparkweather.core.shaders

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.sparkweather.core.model.PixelScale
import com.sparkweather.core.model.WeatherSceneState
import kotlin.math.abs

private const val EMIT_AGSL = """// Turns up light without changing its hue. 1 leaves the colour exactly as it is
float3 emit(float3 c, float gain) {
    if (gain <= 1.0001) return c;
    float3 l = mix(c / 12.92, pow((max(c, float3(0.04045)) + 0.055) / 1.055, float3(2.4)), step(float3(0.04045), c));
    l *= gain;
    return mix(12.92 * l, 1.055 * pow(max(l, float3(0.0031308)), float3(1.0 / 2.4)) - 0.055, step(float3(0.0031308), l));
}
"""

/**
 * Procedural weather sky shader evaluated natively at VIRTUAL PIXEL GRID resolution
 * (e.g. 540x1080 at 2px on a 1080x2160 phone — 4x fewer fragments than physical res).
 *
 * Features:
 *  - Physically inspired 2-step volumetric cloud light march toward sun/moon position:
 *    Beer-Lambert optical depth attenuation + multi-scatter powder effect +
 *    Henyey-Greenstein forward-scattering silver lining (g = 0.68).
 *  - Unmistakable 6-stop curated tonal palette quantized strictly via 8x8 ordered Bayer
 *    dithering (exact dot-matrix "missing pixel" look matching twitter_2135593746108387464_0.mp4).
 *  - Detailed fbm3 moon craters (hidden on heavy overcast storm/snow), far diagonal rain mist,
 *    and drifting snowflakes. Lightning is in [withStrikes].
 *  - Every value of the weather is a number, so [SkyTransition] can give it one between two scenes:
 *    clouds thin out and gather by their density, never by fading.
 *  - A dark, dense [StarField] on clear nights, with [NightSkyEvents]: flares and falling stars.
 */
internal const val WEATHER_SKY_AGSL = """
uniform float2 uResolution;
uniform float uTime;
uniform float uSolarElev;
uniform float uCloudCover;
uniform float uPrecip;
uniform float uIsSnow;
uniform float uIsStorm;
uniform float uIsFog;
uniform float uMoonPhase;
uniform float3 uRamp[6];      // SkyRamp: the six tones of this sky, dark to light
uniform float3 uPlainRamp[6]; // The same before a clear night darkens it
uniform float4 uDisc;         // SkyDisc: x, y, light, 1 = sun or 0 = moon
uniform shader uStars;        // StarField.map: r brightness, g star id, b clarity it appears at
uniform float uClarity;       // nightClarity(): 1 = dark, clear night
uniform float3 uFlareA;       // cell x, cell y, light
uniform float3 uFlareB;
uniform float4 uFallingStar;  // head cell x, y, unit direction x, y
uniform float2 uFallingTail;  // tail length in cells, light
uniform float4 uEmission;     // how far above white, linear: sun or moon, stars, flares, lightning
uniform float3 uSkyGlow;      // SkyGlow: empty sky at the top, at the bottom, and the curve between
uniform float uDiscShown;     // 0 under a closed sky, where the sun or moon only lights the clouds
//@strike:uniforms
uniform float uCloudFlow;     // SkyFlow: how far each has come
uniform float3 uRainFlow;     // Down, each column at its own pace; down, all together; across
uniform float3 uSnowFlow;     // Down, across, and with the wind
uniform float2 uRainLean;     // FallLean: which way it falls, 0, 1 for straight down
uniform float2 uSnowLean;
uniform float2 uRainTowards;  // DropTilt: the share of the fall that comes out of the picture, and how far it has come
uniform float uUnit;          // Size of a cell in the units rain and snow are measured in, see FALL_UNIT_PX

$EMIT_AGSL
float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise2(float2 p) {
    // Finish corner offsets in integer space. Mali can otherwise distribute the hash
    // multiply over (i + 1), rounding the same corner differently in adjacent cells.
    int2 i = int2(floor(p));
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = hash21(float2(i));
    float b = hash21(float2(i + int2(1, 0)));
    float c = hash21(float2(i + int2(0, 1)));
    float d = hash21(float2(i + int2(1, 1)));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm3(float2 p) {
    float val = 0.54 * noise2(p);
    val += 0.30 * noise2(p * 2.07 + float2(19.7, 37.3));
    val += 0.16 * noise2(p * 4.19 + float2(39.4, 74.6));
    return val;
}

float fbm2(float2 p) {
    return 0.65 * noise2(p) + 0.35 * noise2(p * 2.13 + float2(11.3, 27.1));
}

float bayer2(float2 a) {
    a = floor(a);
    return fract(a.x * 0.5 + a.y * a.y * 0.75);
}

float bayer8(float2 p) {
    return bayer2(p) + 0.25 * bayer2(0.5 * p) + 0.0625 * bayer2(0.25 * p);
}

// Fast cloud density evaluator shared between main sample and 2-step light march
float sampleCloudDens(float2 cp, float2 uv, float2 celPos, float aspect, float windShift, float cover) {
    float nBase = fbm3(cp * float2(0.86, 1.04) - float2(windShift, 0.0));
    float nDet = noise2(cp * 3.05 - float2(windShift * 2.1, 0.0) + float2(nBase * 1.15, -nBase * 0.55));
    float shape = nBase * 0.74 + nDet * 0.30;

    float verticalMask = smoothstep(1.02, 0.16, uv.y) * smoothstep(-0.08, 0.08, uv.y);
    float breakDist = length((uv - celPos) * float2(aspect * 1.12, 1.48));
    float breakHole = smoothstep(0.28, 0.04, breakDist) * uDisc.z * (1.0 - 0.30 * uIsStorm) * 0.26;

    float threshold = mix(0.73, 0.28, cover);
    return clamp(
        smoothstep(threshold - 0.13, threshold + 0.24, shape - breakHole) * (0.50 + 0.50 * verticalMask),
        0.0,
        1.0
    );
}

float sampleCloudDensCheap(float2 cp, float windShift, float cover) {
    float shape = fbm2(cp * float2(0.86, 1.04) - float2(windShift, 0.0)) * 0.96;
    float threshold = mix(0.73, 0.28, cover);
    return clamp(smoothstep(threshold - 0.12, threshold + 0.26, shape), 0.0, 1.0);
}

float sampleCloudDensCoarse(float2 cp, float windShift, float cover) {
    float shape = noise2(cp * float2(0.86, 1.04) - float2(windShift, 0.0)) * 0.96;
    float threshold = mix(0.73, 0.28, cover);
    return clamp(smoothstep(threshold - 0.12, threshold + 0.26, shape), 0.0, 1.0);
}

// Integer-stepped 6-stop palette lookup (branchless-safe for Adreno 630 API 33)
float3 selectRamp6(float band, float3 c0, float3 c1, float3 c2, float3 c3, float3 c4, float3 c5) {
    if (band < 0.5) return c0;
    if (band < 1.5) return c1;
    if (band < 2.5) return c2;
    if (band < 3.5) return c3;
    if (band < 4.5) return c4;
    return c5;
}

// [plain] picks the ramp without the clear night's darkness, for the lit side of the moon
float3 applyWeatherPalette(float lum, float2 cell, float plain) {
    // Pure 8x8 ordered Bayer threshold into 6 discrete tonal stops (zero smooth banding!)
    float band = floor(clamp(lum, 0.0, 0.9999) * 5.0 + bayer8(cell));
    float3 c = selectRamp6(band, uRamp[0], uRamp[1], uRamp[2], uRamp[3], uRamp[4], uRamp[5]);
    if (plain <= 0.0) return c;
    return mix(c, selectRamp6(band, uPlainRamp[0], uPlainRamp[1], uPlainRamp[2], uPlainRamp[3], uPlainRamp[4], uPlainRamp[5]), plain);
}

// The streak of column [colId] at p, whose x runs along the columns. It is one cell wide, a faint
// tail behind a bright tip, and lies the way the drop falls: [dir], 1 long downwards when upright
float rainStreak(
    float2 p,
    float colId,
    float2 dir,
    float speed,
    float2 scale,
    float density,
    float minLen,
    float maxLen,
    float layerSeed
) {
    // Independent per-column speed & phase so neighboring drops never march in sync
    float colHash = hash21(float2(colId, layerSeed + 3.1));
    float colPace = 0.72 + 0.56 * colHash;
    float colPhase = fract(colHash * 17.31) * scale.y * 6.0;

    // Subtract the way fallen in Y-down coordinates so drops fall DOWNWARD
    float yFlow = p.y - speed * (uRainFlow.x * colPace + uRainFlow.y) + colPhase;
    float rowId = floor(yFlow / scale.y);

    float2 id = float2(colId, rowId);
    float r = hash21(id + float2(layerSeed * 7.3, 13.1));
    if (r > density) return 0.0;

    // Coming towards the viewer a drop is seen ever more end on, and is gone when it arrives: the
    // next one of its place starts further back, and somewhere else. Upright nothing arrives and
    // every drop stays the one it is.
    float way = fract(r * 71.7) + uRainTowards.y * colPace;
    float near = fract(way);
    id += float2(0.0, 31.0 * floor(way));

    float xTarget = 0.14 + 0.72 * hash21(id * 1.9 + float2(layerSeed, 11.3));
    float segLen = mix(minLen, maxLen, hash21(id * 3.1 + float2(layerSeed, 5.7)));
    float segEnd = (1.0 - segLen) * hash21(id * 4.7 + float2(layerSeed, 9.3)) + segLen;

    // From here to the tip on the screen, and how far back along the streak that is
    float2 tip = float2(xTarget, segEnd) * scale - float2(p.x - colId * scale.x, yFlow - rowId * scale.y);
    bool isSteep = abs(dir.y) >= abs(dir.x);
    float back = isSteep ? tip.y / dir.y : tip.x / dir.x;
    float2 off = abs(tip - back * dir);
    float len = segLen * scale.y;
    if (uRainTowards.x > 0.0) len = max(len * sqrt(1.0 - uRainTowards.x * uRainTowards.x), uUnit);
    if (back < 0.0 || back > len || max(off.x, off.y) > 0.65 * uUnit) return 0.0;

    float headFade = pow(clamp(1.0 - back / len, 0.0, 1.0), 1.4);
    float dropBright = 0.50 + 0.50 * hash21(id * 5.3 + float2(layerSeed, 2.1));
    return dropBright * (0.10 + 0.90 * headFade) * mix(1.0, 0.25 + 0.75 * near, uRainTowards.x);
}

// Crisp rain streak layer: a grid of columns along the upright fall. When the phone leans, the grid
// is carried across and only the streaks turn, so that no drop is ever torn from its path.
// [at] and all sizes are in fall units
float rainLayer(
    float2 at,
    float speed,
    float2 scale,
    float density,
    float minLen,
    float maxLen,
    float layerSeed
) {
    float2 p = float2(at.x - speed * uRainFlow.z, at.y);
    float2 dir = uRainLean;
    float colId = floor(p.x / scale.x);
    float hit = rainStreak(p, colId, dir, speed, scale, density, minLen, maxLen, layerSeed);
    // A leaning streak reaches back into the next column, never further
    if (uRainLean.x != 0.0) {
        hit = max(hit, rainStreak(p, colId + sign(uRainLean.x), dir, speed, scale, density, minLen, maxLen, layerSeed));
    }
    return hit;
}

// A flaring star: its core and four stepped arms grow with the light
float starFlare(float2 cell, float3 flare) {
    if (flare.z <= 0.01) return 0.0;
    float2 d = abs(cell - flare.xy);
    float along = max(d.x, d.y);
    float across = min(d.x, d.y);
    float arm = 1.0 + floor(5.0 * flare.z);
    if (along > arm || across > 1.0) return 0.0;
    if (across > 0.5) return (along < 1.5) ? 0.45 * flare.z : 0.0;
    return flare.z * (1.0 - 0.82 * along / (arm + 1.0));
}

// One cell wide pixel line behind the head, thinning out through the Bayer matrix
float fallingStar(float2 cell) {
    if (uFallingTail.y <= 0.01) return 0.0;
    float2 rel = cell - floor(uFallingStar.xy);
    float2 dir = uFallingStar.zw;
    float back = -dot(rel, dir);
    if (back < -2.0 || back > uFallingTail.x) return 0.0;
    float off = (abs(dir.x) >= abs(dir.y))
        ? rel.y - floor(rel.x * dir.y / dir.x + 0.5)
        : rel.x - floor(rel.y * dir.x / dir.y + 0.5);
    float2 d = abs(rel);
    if (d.x + d.y < 1.5) return uFallingTail.y * ((d.x + d.y < 0.5) ? 1.0 : 0.72);
    if (abs(off) > 0.5 || back < 0.0) return 0.0;
    float left = 1.0 - back / max(uFallingTail.x, 1.0);
    float level = left * left;
    return uFallingTail.y * level * step(bayer8(cell) * 0.55, level + 0.10);
}

half4 main(float2 fragCoord) {
    float2 cell = floor(fragCoord);
    float2 gridSize = max(uResolution, float2(1.0));
    float2 uv = (cell + 0.5) / gridSize;
    float aspect = gridSize.x / max(gridSize.y, 1.0);

    float isDay = smoothstep(-6.0, 16.0, uSolarElev);
    float stormFactor = clamp(uIsStorm * 0.95 + uPrecip * 0.72 * uCloudCover * (1.0 - uIsSnow), 0.0, 1.0);

    // 1. Light source (sun / moon break) position
    float2 celPos = uDisc.xy;
    float discLight = uDisc.z;
    float2 dCel = (uv - celPos) * float2(aspect, 1.0);
    float distCel = length(dCel);

    // 2. Base scalar sky luminance gradient (0.0 shadow -> 1.0 highlight)
    float skyLum = mix(uSkyGlow.x, uSkyGlow.y, pow(clamp(uv.y, 0.0, 1.0), uSkyGlow.z));

    // Clear night: darkest overhead, and only a tight glow is left around the moon
    float clear = clamp(uClarity, 0.0, 1.0);
    skyLum = mix(skyLum, mix(0.02, 0.46, pow(clamp(uv.y * 1.15, 0.0, 1.0), 0.95)), clear);

    // Atmospheric forward-scattered glow halo around sun / moon break (softer so moon pops cleanly)
    // Tighter around a low sun, which stands beside the header's text
    float lowSun = uDisc.w * smoothstep(0.24, 0.42, celPos.y);
    float haloGlow = discLight * exp(-distCel * distCel * mix(mix(11.5, 26.0, clear), 19.0, lowSun))
        * mix(mix(0.46, 0.56, stormFactor), 0.27, lowSun);
    skyLum += haloGlow * (1.0 - uIsSnow * 0.35);

    // 3. Physically inspired volumetric clouds: 2-step light march toward celPos
    //    Beer-Lambert optical depth + multi-scatter powder + Henyey-Greenstein silver lining
    float windShift = uCloudFlow;
    float yWarp = mix(1.02, 1.60, clamp(uv.y, 0.0, 1.0));
    float2 cp = float2(uv.x * aspect * 2.35, uv.y * yWarp * 2.55);

    float dens = sampleCloudDens(cp, uv, celPos, aspect, windShift, uCloudCover);
    if (dens > 0.005) {
        float2 toLight = celPos - uv;
        float lenL = max(length(toLight), 0.001);
        float2 lightDir = (toLight / lenL) * float2(aspect * 1.3, 1.3);

        float d1 = sampleCloudDensCheap(cp + lightDir * 0.14, windShift, uCloudCover);
        float d2 = sampleCloudDensCoarse(cp + lightDir * 0.32, windShift, uCloudCover);

        // Optical depth tau -> Beer-Lambert attenuation & powder scattering
        float tau = dens * 1.05 + d1 * 1.45 + d2 * 1.10;
        float beer = exp(-tau * 1.95);
        float powder = 1.0 - exp(-dens * 3.8);
        // Henyey-Greenstein forward scattering phase function (g = 0.68)
        float cosTheta = clamp(1.0 - distCel * 1.85, -1.0, 1.0);
        float hg = (1.0 - 0.4624) / (12.566 * pow(max(1.4624 - 1.36 * cosTheta, 0.08), 1.5));

        float directLight = beer * (0.52 + 0.72 * powder) * (0.45 + clamp(hg * 0.95, 0.0, 1.35));
        float silverLining = discLight * exp(-distCel * 3.2) * (1.0 - dens * 0.58) * (0.45 + 0.55 * beer);
        float ambientLight = mix(0.11, 0.36, isDay * (1.0 - stormFactor * 0.68)) * (1.0 - dens * 0.38);

        float cloudLum = clamp(ambientLight + directLight * 0.68 + silverLining * 0.48, 0.04, 1.0);
        // Mist/fog keeps bright warm clouds softly veiled
        cloudLum = mix(cloudLum, 0.68 + 0.22 * beer, uIsFog * 0.45);
        skyLum = mix(skyLum, cloudLum, dens * (0.94 - 0.14 * smoothstep(0.68, 1.0, uv.y)));
    }

    // Distant horizon darkening behind bottom dock so cards & buttons pop
    skyLum *= mix(1.0, mix(0.64, 0.92, clear), smoothstep(0.56, 1.0, uv.y));

    // Lightning in the clouds. Only the sky that is drawn while something is lit has it, see SkyLightningShader.kt
    //@strike:clouds
    skyLum = clamp(skyLum, 0.0, 0.9999);

    // 4. Crisp 6-stop curated palette with 8x8 ordered Bayer dithering!
    float3 col = applyWeatherPalette(skyLum, cell, 0.0);
    //@strike:glow

    // 5. Crisp sun, or moon disc with real phase and near-side maria (hidden on heavy overcast storm/snow)
    if (uDiscShown > 0.0) {
        // Only the air right at the disc is above white too; its wide glow stays below
        col = emit(col, 1.0 + (uEmission.x - 1.0) * 0.35 * uDiscShown * discLight * exp(-max(distCel - 0.05, 0.0) * 42.0));
        // As clouds close in, they take the disc cell by cell. By the matrix alone: with the
        // drifting clouds in it, the pattern would crawl while a finger holds the sky half way
        float discMask = discLight * smoothstep(0.056, 0.048, distCel) * step(bayer8(cell), uDiscShown - 0.0001);
        if (discMask > 0.01) {
            float discLum = 0.98;
            float lit = 1.0;
            if (uDisc.w < 0.5) {
                float2 m = float2(dCel.x, -dCel.y) * 18.6;
                float mz = sqrt(max(1.0 - dot(m, m), 0.0));
                // Procellarum, Imbrium, Crisium, Nubium-Humorum + sheared Serenitatis-Tranquillitatis
                float2 w = m + 0.035 * sin(m.yx * 17.0 + float2(0.6, 1.3));
                float4 ex = (w.x - float4(-0.68, -0.25, 0.82, -0.40)) * float4(4.4, 3.4, 10.0, 3.7);
                float4 ey = (w.y - float4(0.24, 0.55, 0.29, -0.34)) * float4(2.6, 4.0, 7.5, 5.2);
                float4 e = ex * ex + ey * ey;
                float2 st = float2(w.x + 0.75 * w.y - 0.61, w.y - 0.28) * float2(5.0, 2.9);
                float mare = smoothstep(1.35, 0.65, min(min(min(e.x, e.y), min(e.z, e.w)), dot(st, st)));
                float ang = uMoonPhase * 6.2831853;
                lit = smoothstep(-0.04, 0.22, m.x * sin(ang) - mz * cos(ang));
                // Unlit side sinks just below the surrounding sky glow; maria stay faintly visible
                discLum = mix(skyLum * (0.80 - 0.16 * mare), 0.98 - 0.30 * mare, lit);
            }
            float3 discCol = applyWeatherPalette(discLum, cell, lit * step(0.001, clear));
            col = mix(col, discCol, discMask * (1.0 - dens * 0.25));
            // Haze in front dims it, and the unlit side stays dark
            col = emit(col, mix(1.0, uEmission.x, discMask * lit * (1.0 - dens)));
        }
    }

    // 6. Stars, behind the clouds, the haze and the glow of the moon
    float starVis = (1.0 - isDay)
        * smoothstep(0.55, 0.08, dens)
        * smoothstep(mix(0.08, 0.10, clear), mix(0.18, 0.20, clear), distCel);
    float starHigh = smoothstep(mix(0.62, 0.86, clear), mix(0.05, 0.42, clear), uv.y);
    if (starVis > 0.04) {
        half4 star = uStars.eval(cell + 0.5);
        float starAlpha = float(star.r);
        if (starAlpha > 0.01) {
            float id = float(star.g);
            float appears = float(star.b);
            starAlpha *= (appears < 0.002) ? 1.0 : clamp((clear - appears) * 7.0, 0.0, 1.0);
            // Calm: only a flare makes a star stand out for a moment
            float sway = mix(0.24, 0.07, clear);
            float tw = 1.0 - sway + sway * sin(uTime * (0.40 + 0.50 * fract(id * 31.0)) + id * 62.83);
            float tint = fract(id * 17.0);
            float3 starCol = mix(float3(0.86, 0.94, 1.0), float3(1.0, 0.96, 0.86), step(0.65, tint));
            starCol = mix(starCol, float3(0.72, 0.82, 1.0), step(tint, 0.18));
            starCol = mix(starCol, float3(1.0, 0.86, 0.72), step(0.93, tint));
            float seen = clamp(starAlpha * tw * starVis * starHigh, 0.0, 0.96);
            col = emit(mix(col, starCol, seen), mix(1.0, uEmission.y, smoothstep(0.0, 0.35, seen)));
        }
        if (uFlareA.z + uFlareB.z + uFallingTail.y > 0.0) {
            float flare = max(starFlare(cell, uFlareA), starFlare(cell, uFlareB)) * starHigh;
            float shine = clamp(max(flare, fallingStar(cell)) * starVis * clear, 0.0, 1.0);
            if (shine > 0.01) col = emit(mix(col, float3(0.94, 0.97, 1.0), shine), mix(1.0, uEmission.z, shine));
        }
    }

    // 7. The channel of a strike on top of the dithered clouds
    //@strike:bolt

    // What falls covers the same part of the screen in the same time, whatever the size of the cells
    float2 fallAt = cell * uUnit;

    // 8. Fast, sparse far-distance rain mist (foreground rain is PixelPrecipitationOverlay)
    if (uPrecip > 0.04 && uIsSnow < 0.5) {
        float rFar = rainLayer(fallAt, 0.85, float2(46.0, 120.0), 0.14 * uPrecip, 0.18, 0.34, 1.0);
        float rMid = rainLayer(fallAt, 1.10, float2(58.0, 148.0), 0.15 * uPrecip, 0.22, 0.40, 2.0);
        float3 rainTint = float3(0.86, 0.93, 0.98);
        col = mix(col, rainTint, clamp(rFar * 0.15 + rMid * 0.26, 0.0, 0.26));
    }

    // 9. Crisp drifting pixel snowflakes
    if (uIsSnow > 0.5 && uPrecip > 0.04) {
        float snowHit = 0.0;
        for (int i = 0; i < 3; i++) {
            float layer = float(i) + 1.0;
            float sz = mix(14.0, 30.0, float(i) * 0.5);
            // As slow as the near flakes' sway: faster, whole rows seem to dance
            float drift = sin(uTime * (0.28 + layer * 0.12) + fallAt.y * 0.008 + layer * 2.1) * (8.0 * layer) * uSnowLean.y;
            float2 sp = float2(fallAt.x + drift + uSnowFlow.z * layer, fallAt.y) - uSnowFlow.yx * (18.0 + 12.0 * layer);
            float2 id = floor(sp / sz);
            float2 f = fract(sp / sz);
            float rnd = hash21(id + layer * 17.3);
            if (rnd < 0.24 * uPrecip) {
                float2 pos = float2(0.25 + 0.5 * hash21(id * 2.1), 0.25 + 0.5 * hash21(id * 3.7));
                float d = length(f - pos);
                // Smaller than this in cells, a flake would flicker between one cell and four
                float rad = max((i == 2) ? 0.13 : 0.085, 1.19 * uUnit / sz);
                snowHit = max(snowHit, step(d, rad) * (0.55 + 0.22 * float(i)));
            }
        }
        col = mix(col, float3(0.96, 0.98, 1.0), clamp(snowHit, 0.0, 0.94));
    }

    return half4(half3(col), 1.0);
}
"""

internal const val NEAREST_UPSCALE_AGSL = """
uniform shader uLowRes;
uniform float uPixelSize;
uniform float2 uGridSize;
half4 main(float2 fragCoord) {
    float2 cell = floor(fragCoord / max(uPixelSize, 1.0)) + 0.5;
    float2 maxCoord = max(uGridSize - float2(0.5), float2(0.5));
    return uLowRes.eval(clamp(cell, float2(0.5), maxCoord));
}
"""

/**
 * The same sky with nothing above white, which is every sky in SDR. There [EMIT_AGSL] leaves each
 * colour as it is, but the GPU still pays for asking: about 4 ms a frame on an Adreno 630.
 */
internal val SDR_SKY_AGSL = WEATHER_SKY_AGSL.replace(EMIT_AGSL, "float3 emit(float3 c, float gain) { return c; }\n")

/**
 * The size in screen pixels of the unit that far rain and snow are measured in: a cell at
 * 2.5x, where their look is approved. Measured in cells, everything that falls moved, swayed and
 * spread four times as far across the screen at 4x as at 1x.
 */
internal const val FALL_UNIT_PX = 5f

/** One compiled sky. [hasStrikes] if it was made [withStrikes]. */
internal class SkyProgram(agsl: String, val hasStrikes: Boolean = false) {
    val shader = hdrAwareShader(agsl, rawInputs = setOf("uStars", "uStrikeLight", "uBoltCells"))
    val brush = ShaderBrush(shader)
    private var stars: BitmapShader? = null

    /** What of a strike is bound here, so that nothing is set twice. */
    val strikeInputs = StrikeInputs()

    fun setStars(map: BitmapShader) {
        if (stars === map) return
        stars = map
        shader.setInputBuffer("uStars", map)
    }
}

/**
 * The compiled skies: SDR and HDR, each with and without lightning, made when first needed. Skies
 * that come in numbers share one, see [CitySkies]: each sets all it has right before it draws.
 */
internal class SkyPrograms(change: (String) -> String = { it }) {
    private val sdr by lazy(LazyThreadSafetyMode.NONE) { SkyProgram(change(SDR_SKY_AGSL)) }
    private val hdr by lazy(LazyThreadSafetyMode.NONE) { SkyProgram(change(WEATHER_SKY_AGSL)) }

    // The same skies with lightning in them, drawn only while something is lit
    private val sdrStrikes by lazy(LazyThreadSafetyMode.NONE) { SkyProgram(withStrikes(change(SDR_SKY_AGSL)), hasStrikes = true) }
    private val hdrStrikes by lazy(LazyThreadSafetyMode.NONE) { SkyProgram(withStrikes(change(WEATHER_SKY_AGSL)), hasStrikes = true) }
    private val areStrikesWarm = BooleanArray(2)

    /**
     * The sky to draw: the one with lightning only while something is lit, since the GPU pays for
     * its length even where it has nothing to do.
     */
    fun of(isHdr: Boolean, withStrikes: Boolean): SkyProgram =
        if (isHdr) { if (withStrikes) hdrStrikes else hdr } else { if (withStrikes) sdrStrikes else sdr }

    /** True once for each kind: its sky with lightning has not been drawn yet. */
    fun needsWarmStrikes(isHdr: Boolean): Boolean {
        val i = if (isHdr) 1 else 0
        return !areStrikesWarm[i].also { areStrikesWarm[i] = true }
    }
}

/**
 * How far everything that drifts has come; rain and snow in units of [FALL_UNIT_PX]. The shader
 * used to multiply the time by a speed, which is the same as long as the speed stays as it is. When
 * the wind or the rain changes, time times the new speed would be another place altogether: the
 * clouds would leap.
 */
internal class SkyFlow {
    var clouds = 0f
        private set

    /** Far rain on its way down, times each column's own pace. */
    var rainDown = 0f
        private set

    /** What it came down with all columns at one pace, as it does when the phone leans. */
    var rainTogether = 0f
        private set

    /** What it came across the columns, to the right. */
    var rainAcross = 0f
        private set

    /** Snow on its way down and across, as seconds of falling, and what the wind did to it. */
    var snowDown = 0f
        private set
    var snowAcross = 0f
        private set
    var snowWind = 0f
        private set

    /** How far rain has come out of the picture towards the glass; 1 is all the way. See [DropTilt]. */
    var rainNearer = 0f
        private set
    private var at = Float.NaN

    /**
     * The sky at [t] seconds. Rain and snow fall along ([rainX], [rainY]) and ([snowX], [snowY]), see
     * [FallLean], and [towards] of their fall goes out of the picture, see [DropTilt].
     */
    fun advance(
        t: Float,
        wind: Float,
        precip: Float,
        rainX: Float = 0f,
        rainY: Float = 1f,
        snowX: Float = 0f,
        snowY: Float = 1f,
        towards: Float = 0f
    ) {
        val cloudSpeed = 0.025f + 0.048f * wind
        // What goes out of the picture is missing along it
        val along = DropTilt.foreshortening(towards)
        val rainSpeed = (510f + 315f * precip) * along
        val snowWindSpeed = 8f * wind
        val dt = t - at
        // First picture, the clock went back, or a long pause: as if this weather had always been
        if (at.isNaN() || dt < 0f || dt > LONGEST_STEP_S) {
            clouds = t * cloudSpeed
            rainDown = t * rainSpeed
            rainTogether = 0f
            rainAcross = 0f
            snowDown = t
            snowAcross = 0f
            snowWind = t * snowWindSpeed
        } else {
            clouds += dt * cloudSpeed
            // Falling askew to their columns, drops of different pace would take different ways
            val alone = 1f - SkyMath.smoothstep(LEANS_FROM, LEANS_TO, abs(rainX))
            rainDown += dt * rainSpeed * rainY * alone
            rainTogether += dt * rainSpeed * rainY * (1f - alone)
            rainAcross += dt * rainSpeed * rainX
            snowDown += dt * snowY * along
            snowAcross += dt * snowX * along
            snowWind += dt * snowWindSpeed
            rainNearer += dt * towards * RAIN_ARRIVES_PER_S
        }
        at = t
    }

    companion object {
        private const val LONGEST_STEP_S = 1f

        /** Sines of the leans, about 5 and 30 degrees, between which columns lose their own pace. */
        private const val LEANS_FROM = 0.09f
        private const val LEANS_TO = 0.5f

        /** How many times a second far rain gets from the back of the picture to the glass, straight on. */
        private const val RAIN_ARRIVES_PER_S = 1.1f
    }
}

class WeatherSkyShaderHolder internal constructor(
    hasLightning: Boolean,
    private val programs: SkyPrograms,
    /** Another sky, other stars. */
    private val starSeed: Int = StarField.SEED,
    hasBolts: Boolean = true
) {
    constructor(
        /** False for a sky that only ever shows one moment, such as a preview: nothing is made ready for lightning. */
        hasLightning: Boolean = true
    ) : this(hasLightning, SkyPrograms())

    val upscaleShader = RuntimeShader(NEAREST_UPSCALE_AGSL)
    private val events = NightSkyEvents()

    /** The brightest things in the sky, for the glass in front of it. */
    val lights = SkyLights()
    private var stars: StarField? = null
    private var starMap: BitmapShader? = null
    private val lightning = if (hasLightning) SkyLightning(hasBolts) else null

    /** What the screen has to say about lightning, see [LightningControl]. */
    var lightningControl: LightningControl?
        get() = lightning?.control
        set(value) { lightning?.control = value }
    private val flow = SkyFlow()
    private val ofScene = SkyFrame()

    /** Scattered once per grid size. */
    private fun starField(width: Int, height: Int): StarField =
        stars?.takeIf { it.width == width && it.height == height } ?: StarField(width, height, starSeed).also {
            stars = it
            val bitmap = Bitmap.createBitmap(it.map, width, height, Bitmap.Config.ARGB_8888).let { map ->
                // The renderer lets go of the pictures it uploaded when it runs short of room, and a
                // whole screen of stars uploaded again is a late frame. This one stays with the GPU
                if (width * height < KEPT_WITH_GPU_FROM) map else map.copy(Bitmap.Config.HARDWARE, false) ?: map
            }
            // A buffer, not a picture: raw values, one per cell
            starMap = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }

    private companion object {
        /** Cells of a star map from which on it is worth a buffer of its own. A card in the city list is not. */
        const val KEPT_WITH_GPU_FROM = 100_000
    }

    private var prepared: SkyProgram? = null

    // What the lights of the prepared sky are made from, kept until that sky is shown
    private val preparedFrame = SkyFrame()
    private var preparedW = 1f
    private var preparedH = 1f
    private var preparedHeadroom = 1f
    private var preparedIntensity = 1f

    /** See [HdrLight.intensity]. Counts from the next [prepare] on. */
    var intensity = 1f

    fun drawLowRes(
        drawScope: DrawScope,
        gridW: Float,
        gridH: Float,
        scene: WeatherSceneState,
        timeSeconds: Float,
        pixelSizePx: Float = PixelScale.DEFAULT,
        isStill: Boolean = false,
        headroom: Float = 1f
    ) {
        ofScene.set(scene)
        prepare(gridW, gridH, ofScene, timeSeconds, pixelSizePx, isStill, headroom)
        drawPrepared(drawScope)
        showPreparedLights()
    }

    /** Draws the sky as last [prepare]d, or only a part of it. */
    fun drawPrepared(drawScope: DrawScope, topLeft: Offset = Offset.Zero, size: Size = drawScope.size) {
        val sky = prepared ?: return
        toWarm?.let {
            toWarm = null
            drawScope.drawRect(brush = it.brush, topLeft = topLeft, size = size)
        }
        drawScope.drawRect(brush = sky.brush, topLeft = topLeft, size = size)
    }

    /** Lets the glass know of the lights in the sky as last [prepare]d. Call it as that sky is shown. */
    fun showPreparedLights() {
        lights.update(preparedFrame, events.fallingStar, preparedW, preparedH, preparedHeadroom, lightning?.glint, preparedIntensity)
        lightning?.shown()
    }

    /**
     * The sky with lightning, once: drawn right behind the very first sky, with no light in it. Both
     * are then compiled under the splash screen, this one not in the frame a bolt strikes in, and the
     * plain one not in the second frame, which stood still for as long as that took.
     */
    private var toWarm: SkyProgram? = null

    /** Sets everything for the sky [frame] at [timeSeconds], and draws nothing yet. */
    internal fun prepare(
        gridW: Float,
        gridH: Float,
        frame: SkyFrame,
        timeSeconds: Float,
        pixelSizePx: Float,
        isStill: Boolean = false,
        headroom: Float = 1f,
        /** Straight down without it. */
        lean: FallLean? = null,
        /** The share of the fall that comes out of the picture, see [DropTilt]. */
        towards: Float = 0f
    ) {
        val field = starField(gridW.toInt(), gridH.toInt())
        events.advance(timeSeconds, field, isStill)
        flow.advance(
            timeSeconds, frame.wind, frame.precip,
            lean?.rainX ?: 0f, lean?.rainY ?: 1f, lean?.snowX ?: 0f, lean?.snowY ?: 1f, towards
        )

        lightning?.advance(timeSeconds, frame, gridW.toInt(), gridH.toInt(), flow.clouds, isStill)
        val isHdr = headroom > 1f
        val sky = programs.of(isHdr, withStrikes = lightning?.isLit == true)
        preparedFrame.copyFrom(frame)
        preparedW = gridW
        preparedH = gridH
        preparedHeadroom = headroom
        preparedIntensity = intensity

        // A storm has more room than other weather, and it is lightning's alone
        val calm = if (!frame.hasLightning) headroom
            else minOf(
                headroom,
                LightLevel.atIntensity(if (frame.discIsSun) LightLevel.BRIGHT_HEADROOM else LightLevel.NIGHT_HEADROOM, intensity)
            )
        fill(sky, gridW, gridH, timeSeconds, calm, headroom, pixelSizePx, lean, towards)
        if (lightning != null && programs.needsWarmStrikes(isHdr)) {
            toWarm = programs.of(isHdr, withStrikes = true).takeIf { it !== sky }
                ?.also { fill(it, gridW, gridH, timeSeconds, calm, headroom, pixelSizePx, lean, towards) }
        }
        prepared = sky
    }

    /** Hands [sky] everything there is to know of [preparedFrame]. */
    private fun fill(
        sky: SkyProgram,
        gridW: Float,
        gridH: Float,
        timeSeconds: Float,
        calm: Float,
        headroom: Float,
        pixelSizePx: Float,
        lean: FallLean?,
        towards: Float
    ) {
        val frame = preparedFrame
        val (flareA, flareB) = events.flares
        val fall = events.fallingStar
        val shader = sky.shader
        starMap?.let(sky::setStars)
        shader.setFloatUniform(
            "uEmission",
            LightLevel.shown(if (frame.discIsSun) LightLevel.SUN else LightLevel.MOON, calm, preparedIntensity),
            LightLevel.shown(LightLevel.STAR, calm, preparedIntensity),
            LightLevel.shown(LightLevel.FLARE, calm, preparedIntensity),
            LightLevel.shown(LightLevel.LIGHTNING, headroom, preparedIntensity)
        )
        shader.setFloatUniform("uDisc", frame.discX, frame.discY, frame.discLight, if (frame.discIsSun) 1f else 0f)
        shader.setFloatUniform("uDiscShown", frame.discShown)
        shader.setFloatUniform("uClarity", frame.clarity)
        shader.setFloatUniform("uFlareA", flareA.x, flareA.y, flareA.light)
        shader.setFloatUniform("uFlareB", flareB.x, flareB.y, flareB.light)
        shader.setFloatUniform("uFallingStar", fall.x, fall.y, fall.dirX, fall.dirY)
        shader.setFloatUniform("uFallingTail", fall.tail, fall.light)
        shader.setFloatUniform("uResolution", gridW, gridH)
        shader.setFloatUniform("uTime", timeSeconds)
        shader.setFloatUniform("uUnit", pixelSizePx / FALL_UNIT_PX)
        shader.setFloatUniform("uCloudFlow", flow.clouds)
        shader.setFloatUniform("uRainFlow", flow.rainDown, flow.rainTogether, flow.rainAcross)
        shader.setFloatUniform("uSnowFlow", flow.snowDown, flow.snowAcross, flow.snowWind)
        shader.setFloatUniform("uRainLean", lean?.rainX ?: 0f, lean?.rainY ?: 1f)
        shader.setFloatUniform("uSnowLean", lean?.snowX ?: 0f, lean?.snowY ?: 1f)
        shader.setFloatUniform("uRainTowards", towards, flow.rainNearer)
        shader.setFloatUniform("uSolarElev", frame.solarElevationDeg)
        shader.setFloatUniform("uCloudCover", frame.cloudCover)
        shader.setFloatUniform("uPrecip", frame.precip)
        shader.setFloatUniform("uIsSnow", frame.snow)
        shader.setFloatUniform("uIsStorm", frame.storm)
        shader.setFloatUniform("uIsFog", frame.fog)
        if (sky.hasStrikes) lightning?.applyTo(shader, sky.strikeInputs)
        shader.setFloatUniform("uMoonPhase", frame.moonPhase)
        shader.setFloatUniform("uSkyGlow", frame.glowTop, frame.glowBottom, frame.glowCurve)
        shader.setFloatUniform("uRamp", frame.ramp)
        shader.setFloatUniform("uPlainRamp", frame.plainRamp)
    }
}
