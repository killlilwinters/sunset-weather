package com.sparkweather.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import com.sparkweather.app.ContextStrings
import com.sparkweather.app.PixelSkyPainter
import com.sparkweather.app.R
import com.sparkweather.core.designsystem.PixelWeatherIconPalette
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.app.detail.WaveFormat
import com.sparkweather.core.designsystem.WaveIconGrid
import com.sparkweather.core.designsystem.WaveIconPalette
import com.sparkweather.core.designsystem.pixelWeatherIconGrid
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.formatTemp
import java.io.ByteArrayOutputStream
import kotlin.math.floor
import kotlin.math.roundToInt
import com.sparkweather.core.designsystem.R as DesignR
import java.text.BreakIterator

/** Everything a widget can show: a forecast, or an honest reason why there is none. */
internal sealed interface WidgetContent {
    data class Weather(val city: String, val forecast: WidgetForecast, val note: String?) : WidgetContent
    data class Message(val title: String, val detail: String) : WidgetContent
}

/** Font size in art pixels; DotGothic16 is drawn on a 16 px grid, so use multiples of it. */
private const val Small = 16
private const val Big = 48
private const val Pad = 12
private const val CornerRadius = 20
private const val IconW = 20

/** Includes the gap between the badge and neighbouring text. */
internal fun waveBadgeSpace(width: Int, room: Int): Int = if (width + 4 <= room) width + 4 else 0

/**
 * Draws a widget at art resolution, then enlarges it by a whole factor with no filtering. The result
 * is sent as lossless WebP, which keeps the hard edges and is far smaller than the pixels.
 */
internal class WidgetRenderer(context: Context) {
    private val strings = ContextStrings(context)
    private val waves by lazy { WaveFormat(strings.locale) }
    private val noHourlyText = strings.get(R.string.widget_no_hourly)
    private val todayLabel = strings.get(R.string.today_short)
    private val font = context.resources.getFont(DesignR.font.dotgothic16_regular)
    private val textPaint = Paint().apply {
        typeface = font
        isAntiAlias = false
        isLinearText = true
        hinting = Paint.HINTING_OFF
    }
    private val fill = Paint()

    fun encode(content: WidgetContent, widthPx: Int, heightPx: Int, cellPx: Int, useFahrenheit: Boolean): ByteArray {
        val art = render(content, widthPx / cellPx, heightPx / cellPx, useFahrenheit)
        val scaled = createBitmap(widthPx, heightPx)
        Canvas(scaled).drawBitmap(art, null, Rect(0, 0, widthPx, heightPx), Paint())
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 75, out)
        art.recycle()
        scaled.recycle()
        return out.toByteArray()
    }

    private fun render(content: WidgetContent, width: Int, height: Int, useFahrenheit: Boolean): Bitmap {
        val forecast = (content as? WidgetContent.Weather)?.forecast
        val pixels = PixelSkyPainter.miniSky(
            condition = forecast?.sky ?: WeatherCondition.PARTLY_CLOUDY_NIGHT,
            isDaylight = forecast?.isDaylight ?: false,
            citySeed = (content as? WidgetContent.Weather)?.city?.hashCode() ?: 0,
            width = width,
            height = height
        )
        shade(pixels, width, height, veil = if (forecast?.isDaylight == true) 0.30f else 0.22f)
        val bitmap = createBitmap(width, height)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val canvas = Canvas(bitmap)
        when (content) {
            is WidgetContent.Message -> message(canvas, content, width, height)
            is WidgetContent.Weather -> {
                val wide = width >= 230
                if (!wide) {
                    compact(canvas, content, width, height, useFahrenheit)
                } else {
                    wideLayout(canvas, content, width, height, useFahrenheit)
                }
            }
        }
        return bitmap
    }

    /** Darkens the sky for contrast, lights the rim and cuts stepped corners. */
    private fun shade(pixels: IntArray, width: Int, height: Int, veil: Float) {
        val radius = minOf(CornerRadius, width / 4, height / 4)
        fun inside(x: Int, y: Int): Boolean {
            if (x !in 0 until width || y !in 0 until height) return false
            val dx = maxOf(radius - x - 0.5f, x + 0.5f - (width - radius), 0f)
            val dy = maxOf(radius - y - 0.5f, y + 0.5f - (height - radius), 0f)
            return dx * dx + dy * dy <= radius * radius
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                pixels[i] = when {
                    !inside(x, y) -> 0
                    !inside(x - 1, y) || !inside(x + 1, y) || !inside(x, y - 1) || !inside(x, y + 1) ->
                        mix(pixels[i], 0xFFFFFFFF.toInt(), 0.24f)
                    else -> mix(pixels[i], 0xFF060C14.toInt(), veil)
                }
            }
        }
    }

    private fun compact(canvas: Canvas, content: WidgetContent.Weather, width: Int, height: Int, useF: Boolean) {
        val forecast = content.forecast
        val inner = width - 2 * Pad
        text(canvas, content.city, Pad, Pad, inner)
        val temp = temperature(forecast.tempC, useF)
        val free = height - 2 * Pad - 3 * Small - 6
        val bigSize = if (free >= Big && measure(temp, Big) <= inner) Big else 2 * Small
        val tempTop = Pad + Small + 2
        text(canvas, temp, Pad, tempTop, inner, size = bigSize)
        val bottom = height - Pad - Small
        forecast.icon?.let { icon ->
            val room = inner - measure(temp, bigSize) - 2
            val under = tempTop + bigSize + 4
            when {
                bigSize == Big && room >= 2 * IconW ->
                    icon(canvas, icon, width - Pad - 2 * IconW, tempTop + (bigSize - 36) / 2, 2)
                // A wide temperature leaves no room beside it, so the large icon moves underneath.
                under + 36 <= bottom - Small - 4 -> icon(canvas, icon, width - Pad - 2 * IconW, under, 2)
                room >= IconW -> icon(canvas, icon, width - Pad - IconW, tempTop + (bigSize - 18) / 2, 1)
            }
        }
        val waveWidth = waveBadge(canvas, forecast, width - Pad, bottom, inner)
        val room = inner - waveWidth
        val range = highLow(forecast, useF)
        if (waveWidth == 0 || measure(range, Small) <= room) text(canvas, range, Pad, bottom, room)
        text(canvas, content.note ?: forecast.updatedLabel ?: forecast.conditionLabel, Pad, bottom - Small - 2, inner, MutedColor)
    }

    private fun wideLayout(canvas: Canvas, content: WidgetContent.Weather, width: Int, height: Int, useF: Boolean) {
        val forecast = content.forecast
        val inner = width - 2 * Pad
        val tall = height >= 240
        val tight = height < 2 * Pad + 3 * Small + 6 + 54

        // Header: city and temperature on the left, condition on the right
        val temp = temperature(forecast.tempC, useF)
        val tempSize = if (tight) Small else 2 * Small
        val right = width - Pad
        val rightLines = if (tight) 1 else 2
        var rightTop = Pad
        forecast.icon?.let { icon ->
            if (!tight) {
                icon(canvas, icon, right - IconW, Pad - 2, 1)
                rightTop = Pad + 17
            }
        }
        val note = content.note ?: forecast.updatedLabel
        val condition = note ?: forecast.conditionLabel
        val rightWidth = inner * 3 / 5
        // The badge can use the icon row, or spare space after the complete status. It never
        // displaces a location warning, the time of a saved forecast, or the condition itself.
        val sharedRow = rightTop == Pad
        val reserved = if (sharedRow) measure(condition, Small) else IconW + 4
        val waveWidth = waveBadge(canvas, forecast, if (sharedRow) right else right - reserved,
            if (sharedRow) Pad else Pad - 2, rightWidth - reserved)
        val offset = if (sharedRow) waveWidth else 0
        textRight(canvas, condition, right - offset, rightTop, rightWidth - offset, if (note != null) MutedColor else TextColor)
        if (rightLines == 2) textRight(canvas, highLow(forecast, useF), right, rightTop + Small + 1, inner * 3 / 5)
        if (tight) {
            text(canvas, "${content.city}  $temp", Pad, Pad, inner * 2 / 5)
        } else {
            text(canvas, content.city, Pad, Pad - 2, inner * 2 / 5)
            text(canvas, temp, Pad, Pad + Small - 2, inner * 2 / 5, size = tempSize)
        }

        val headerBottom = if (tight) Pad + Small + 2 else Pad + 3 * Small + 4
        val hourBlock = Small + 20 + Small
        val hourTop = if (tall) headerBottom + 6 else height - Pad - hourBlock + 2
        hours(canvas, forecast, hourTop, width, useF)

        if (tall) {
            val ruleY = hourTop + hourBlock + 6
            rect(canvas, Pad, ruleY, inner, 1, 0x40FFFFFF)
            days(canvas, forecast, ruleY + 5, height - Pad + 4, width, useF)
        }
    }

    private fun hours(canvas: Canvas, forecast: WidgetForecast, top: Int, width: Int, useF: Boolean) {
        val inner = width - 2 * Pad
        val count = (inner / 44).coerceIn(1, 6)
        val column = inner / count
        if (forecast.hours.isEmpty()) {
            textCentered(canvas, noHourlyText, width / 2, top + Small + 2, inner, MutedColor)
            return
        }
        forecast.hours.take(count).forEachIndexed { index, slot ->
            val center = Pad + column * index + column / 2
            textCentered(canvas, slot.label, center, top, column)
            icon(canvas, slot.icon, center - IconW / 2, top + Small + 1, 1)
            textCentered(canvas, formatTemp(slot.tempC, useF), center, top + Small + 20, column)
        }
    }

    private fun days(canvas: Canvas, forecast: WidgetForecast, top: Int, bottom: Int, width: Int, useF: Boolean) {
        val rowHeight = 20
        val count = minOf((bottom - top) / rowHeight, forecast.days.size)
        if (count <= 0) return
        val shown = forecast.days.take(count)
        val min = shown.minOf { it.lowC }
        val span = (shown.maxOf { it.highC } - min).coerceAtLeast(1)
        val spacing = minOf((bottom - top) / count, 26)
        val tempWidth = measure("-88°", Small)
        val labelWidth = maxOf(measure(todayLabel, Small), shown.maxOf { measure(it.label, Small) })
        val lowRight = Pad + labelWidth + 8 + IconW + 6 + tempWidth
        val barLeft = lowRight + 6
        val barWidth = width - Pad - tempWidth - 6 - barLeft
        shown.forEachIndexed { index, day ->
            val y = top + spacing * index + (spacing - Small) / 2
            text(canvas, day.label, Pad, y, labelWidth + 4)
            icon(canvas, day.icon, Pad + labelWidth + 8, y - 1, 1)
            textRight(canvas, formatTemp(day.lowC, useF), lowRight, y, tempWidth + 4, MutedColor)
            textRight(canvas, formatTemp(day.highC, useF), width - Pad, y, tempWidth + 4)
            if (barWidth > 8) {
                val barTop = y + 6
                bar(canvas, barLeft, barTop, barWidth, 0f, 1f, track = true)
                bar(canvas, barLeft, barTop, barWidth, (day.lowC - min) / span.toFloat(), (day.highC - min) / span.toFloat(), track = false)
                val temp = forecast.tempC
                if (index == 0 && temp != null) {
                    val x = barLeft + ((barWidth - 4) * ((temp - min) / span.toFloat()).coerceIn(0f, 1f)).roundToInt()
                    rect(canvas, x, barTop - 1, 4, 7, 0xFF0A1420.toInt())
                    rect(canvas, x + 1, barTop, 2, 5, 0xFFFFFFFF.toInt())
                }
            }
        }
    }

    /** A temperature range bar with one-cell stepped ends and a Bayer blend between its colours. */
    private fun bar(canvas: Canvas, left: Int, top: Int, width: Int, from: Float, to: Float, track: Boolean) {
        val start = floor(from * width).toInt()
        val end = (to * width).roundToInt().coerceIn(start + 4, width.coerceAtLeast(start + 4))
        for (x in start until end) {
            val edge = x == start || x == end - 1
            for (y in 0 until 5) {
                if (edge && (y == 0 || y == 4)) continue
                val color = if (track) {
                    0x99101822.toInt()
                } else {
                    val threshold = (((x and 1) * 2 + (y and 1) * 3) % 4 + 0.5f) / 4f
                    if (x / width.toFloat() > threshold) {
                        PixelWeatherPalette.TempBarEnd.toArgb()
                    } else {
                        PixelWeatherPalette.TempBarStart.toArgb()
                    }
                }
                rect(canvas, left + x, top + y, 1, 1, color)
            }
        }
    }

    private fun message(canvas: Canvas, content: WidgetContent.Message, width: Int, height: Int) {
        val inner = width - 2 * Pad
        val lines = wrap(content.detail, inner)
        var y = (height - (Small + 6 + lines.size * (Small + 2))) / 2
        textCentered(canvas, content.title, width / 2, y, inner)
        y += Small + 6
        lines.forEach {
            textCentered(canvas, it, width / 2, y, inner, MutedColor)
            y += Small + 2
        }
    }

    private fun wrap(value: String, maxWidth: Int): List<String> {
        // Not at spaces alone: Chinese and Japanese have none
        val breaks = BreakIterator.getLineInstance(strings.locale).apply { setText(value) }
        val lines = mutableListOf<String>()
        var from = breaks.first()
        var to = breaks.next()
        while (to != BreakIterator.DONE) {
            val word = value.substring(from, to)
            val joined = lines.lastOrNull()?.plus(word)
            if (joined != null && measure(joined.trimEnd(), Small) <= maxWidth) lines[lines.lastIndex] = joined else lines += word
            from = to
            to = breaks.next()
        }
        return lines.map { it.trimEnd() }
    }

    private fun temperature(tempC: Int?, useF: Boolean) = tempC?.let { formatTemp(it, useF) } ?: "--°"

    private fun highLow(forecast: WidgetForecast, useF: Boolean) =
        strings.get(R.string.widget_high_low, temperature(forecast.highC, useF), temperature(forecast.lowC, useF))

    private fun measure(value: String, size: Int): Int {
        textPaint.textSize = size.toFloat()
        return textPaint.measureText(value).roundToInt()
    }

    private fun fit(value: String, maxWidth: Int, size: Int): String {
        if (measure(value, size) <= maxWidth) return value
        var cut = value.length
        while (cut > 1 && measure(value.take(cut).trimEnd() + "…", size) > maxWidth) cut--
        return value.take(cut).trimEnd() + "…"
    }

    /** [top] is the top of the text's square em box. */
    private fun text(canvas: Canvas, value: String, x: Int, top: Int, maxWidth: Int, color: Int = TextColor, size: Int = Small) {
        val shown = fit(value, maxWidth, size)
        textPaint.textSize = size.toFloat()
        val baseline = top + (size * 0.88f).roundToInt()
        val shadow = size / Small
        // Filling the outline without anti-aliasing is exact, unlike hinted glyph rasterisation.
        // The font's dots sit 28 units (of 1000) off the grid both ways, which this takes back.
        val path = Path()
        val nudge = size * 0.028f
        textPaint.getTextPath(shown, 0, shown.length, x - nudge, baseline - nudge, path)
        fill.color = PixelWeatherPalette.TextShadow.toArgb()
        canvas.withTranslation(shadow.toFloat(), shadow.toFloat()) { drawPath(path, fill) }
        fill.color = color
        canvas.drawPath(path, fill)
    }

    private fun textRight(canvas: Canvas, value: String, right: Int, top: Int, maxWidth: Int, color: Int = TextColor) {
        val shown = fit(value, maxWidth, Small)
        text(canvas, shown, right - measure(shown, Small), top, maxWidth, color)
    }

    private fun textCentered(canvas: Canvas, value: String, center: Int, top: Int, maxWidth: Int, color: Int = TextColor) {
        val shown = fit(value, maxWidth, Small)
        text(canvas, shown, center - measure(shown, Small) / 2, top, maxWidth, color)
    }

    /** Reserve only what fits; never truncate a measurement or its unit. */
    private fun waveBadge(canvas: Canvas, forecast: WidgetForecast, right: Int, top: Int, room: Int): Int {
        val height = forecast.waveHeightM ?: return 0
        val value = waves.height(height)
        val width = measure(value, Small) + 20
        val reserved = waveBadgeSpace(width, room)
        if (reserved == 0) return 0
        val left = right - width
        WaveIconGrid.forEachIndexed { y, row ->
            row.forEachIndexed { x, cell ->
                WaveIconPalette[cell]?.let { rect(canvas, left + x, top + y, 1, 1, it.toArgb()) }
            }
        }
        text(canvas, value, left + 20, top, width - 20)
        return reserved
    }

    private fun icon(canvas: Canvas, kind: HourlyIconKind, left: Int, top: Int, scale: Int) {
        pixelWeatherIconGrid(kind).forEachIndexed { y, row ->
            row.forEachIndexed { x, cell ->
                PixelWeatherIconPalette[cell]?.let {
                    rect(canvas, left + x * scale, top + y * scale, scale, scale, it.toArgb())
                }
            }
        }
    }

    private fun rect(canvas: Canvas, x: Int, y: Int, w: Int, h: Int, color: Int) {
        fill.color = color
        canvas.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), fill)
    }

    private fun mix(base: Int, over: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val from = (base shr shift) and 0xFF
            val to = (over shr shift) and 0xFF
            return (from + (to - from) * amount).roundToInt()
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private companion object {
        val TextColor = PixelWeatherPalette.TextPrimary.toArgb()
        val MutedColor = PixelWeatherPalette.StandardTextSecondary.toArgb()
    }
}
