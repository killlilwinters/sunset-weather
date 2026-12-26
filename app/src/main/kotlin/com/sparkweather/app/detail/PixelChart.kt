package com.sparkweather.app.detail

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelWeatherIcon
import com.sparkweather.core.shaders.cellUpTo
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Where the finger is on a chart, or -1. Read in draw and in the readout only. */
@Stable
internal class ScrubState {
    /** In slots, so an hourly chart can be read to the minute. */
    var position by mutableFloatStateOf(-1f)
        private set

    /** The same as a fraction of the plot's width, for placing the readout. */
    var fraction by mutableFloatStateOf(0f)
        private set

    val isActive: Boolean get() = position >= 0f

    fun move(newFraction: Float, slots: Int, view: View, bars: ChartBars? = null) {
        // Stops a hair short of the end, which belongs to the next day
        val moved = (newFraction * slots).coerceIn(0f, slots - 0.01f)
        fun slot(at: Float) = bars?.indexAt(at) ?: at.toInt()
        if (!isActive || slot(moved) != slot(position)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        fraction = newFraction
        position = moved
    }

    fun end() {
        position = -1f
    }
}

/** From the rule at the top down to the first gridline, less the plot's own headroom. */
private val TopStripHeight = 25.dp
private val AxisLabelHeight = 32.dp

/** How tall a chart is altogether, for a container that must reserve its room. */
internal fun chartHeight(plotHeight: Dp, hasTopStrip: Boolean): Dp =
    plotHeight + AxisLabelHeight + if (hasTopStrip) TopStripHeight else 0.dp

/** The chart shared by every detail screen. */
@Composable
internal fun PixelChart(
    spec: ChartSpec,
    scrub: ScrubState,
    modifier: Modifier = Modifier,
    plotHeight: Dp = 240.dp,
    /** What the chart shows, for screen readers. */
    description: String? = null
) {
    val cell = LocalPixelCell.current
    val measurer = rememberTextMeasurer(cacheSize = 48)
    val typo = PixelTheme.typography
    val labelStyle = remember(typo) { typo.caption.copy(color = DetailColors.Muted, fontSize = 12.5.sp) }
    val strongStyle = remember(typo) { typo.caption.copy(color = Color.White, fontSize = 12.5.sp) }
    val stripStyle = remember(typo) { typo.caption.copy(color = Color.White, fontSize = 13.5.sp) }
    val figureStyle = remember(typo) {
        typo.metricValueLarge.copy(color = Color.White, fontSize = 28.sp, lineHeight = 32.sp)
    }
    val view = LocalView.current
    val currentSpec by rememberUpdatedState(spec)
    val hasTopStrip = spec.top != null

    Box(modifier = modifier.fillMaxWidth()) {
        (spec.top as? ChartTop.Icons)?.let { IconStrip(it, spec.axisWidth) }
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight(plotHeight, hasTopStrip))
                .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
                .pointerInput(scrub) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val plotWidth = size.width - currentSpec.axisWidth.toPx()
                        if (down.position.x > plotWidth) return@awaitEachGesture
                        // A quick swipe belongs to the pager or the scroll; a resting finger scrubs
                        if (!awaitHold(down.id, down.position, viewConfiguration.touchSlop)) {
                            return@awaitEachGesture
                        }
                        fun moveTo(x: Float) = scrub.move((x / plotWidth).coerceIn(0f, 1f), currentSpec.slots, view, currentSpec.bars)
                        moveTo(down.position.x)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                                moveTo(change.position.x)
                            }
                        } finally {
                            scrub.end()
                        }
                    }
                }
                .drawWithCache {
                    val topPx = if (hasTopStrip) floor(TopStripHeight.toPx() / cell) * cell else 0f
                    val plotW = size.width - spec.axisWidth.toPx()
                    val plotH = size.height - topPx - AxisLabelHeight.toPx()
                    val columns = (plotW / cell).toInt().coerceAtLeast(1)
                    val perDp = 1.dp.toPx() / cell
                    val rows = (plotH / cell).toInt().coerceAtLeast((ChartRaster.RING_RADIUS_DP * perDp).toInt() + 4)
                    val raster = ChartRaster(spec, columns, rows, perDp)
                    val image = raster.render().asImageBitmap()
                    val plotSize = IntSize((columns * cell).roundToInt(), (rows * cell).roundToInt())
                    val bleedPx = raster.bleed * cell
                    val imageOffset = IntOffset((-bleedPx).roundToInt(), topPx.roundToInt())
                    val imageSize = IntSize(
                        (raster.bitmapWidth * cell).roundToInt(),
                        (raster.bitmapHeight * cell).roundToInt()
                    )
                    // A strip hangs from the rule at the top; without one the first gridline is that rule
                    val firstLine = topPx + raster.topPad * cell
                    val ruleTop = if (hasTopStrip || spec.framed) 0f else firstLine
                    val plotBottom = topPx + plotSize.height

                    fun measure(text: String, style: TextStyle = labelStyle) =
                        measurer.measure(withSmallPeriod(text), style, maxLines = 1)

                    fun rowPx(value: Float) = topPx + raster.rowOf(value) * cell
                    fun slotPx(slot: Float) = slot / spec.slots * plotSize.width
                    fun columnPx(slot: Float) = raster.columnOf(slot) * cell

                    val yLabels = spec.yTicks.filter { it.label.isNotEmpty() }.map { measure(it.label) to rowPx(it.at) }
                    val levelLabels = spec.levels.map { measure(it.label) to rowPx(it.at) }
                    val xLabels = spec.xTicks.filter { it.label.isNotEmpty() }
                        .map { measure(it.label, if (it.strong) strongStyle else labelStyle) to slotPx(it.at) }
                    val markerLabels = spec.markers.mapNotNull { marker ->
                        val text = marker.label ?: return@mapNotNull null
                        Triple(measure(text), slotPx(marker.slot), rowPx(marker.value))
                    }
                    val topLabels = (spec.top as? ChartTop.Labels)?.labels?.mapIndexedNotNull { i, text ->
                        text?.let { measure(it, stripStyle) to slotPx(i + 0.5f) }
                    }.orEmpty()
                    val glyphs = when (val top = spec.top) {
                        is ChartTop.Arrows -> everyOther(top.fromDeg) { ChartGlyphs.arrow(it) }
                        is ChartTop.Trends -> everyOther(top.trends) { ChartGlyphs.trend(it) }
                        else -> emptyList()
                    }.map { (slot, bitmap) -> bitmap.asImageBitmap() to slotPx(slot + 0.5f) }
                    val figures = spec.figures.map { figure ->
                        Triple(
                            figure,
                            figure.title?.let { measure(it, strongStyle) },
                            measurer.measure(
                                figure.value,
                                figureStyle.copy(color = if (figure.muted) DetailColors.Muted else Color.White),
                                maxLines = 1
                            )
                        )
                    }

                    val glyphCell = cellUpTo(cell, ChartGlyphs.CoarsestCell)

                    onDrawBehind {
                        drawImage(
                            image = image,
                            dstOffset = imageOffset,
                            dstSize = imageSize,
                            filterQuality = FilterQuality.None
                        )
                        yLabels.forEach { (text, y) ->
                            drawLabel(text, plotSize.width + 7.dp.toPx(), y - text.size.height / 2f)
                        }
                        // The reading over the finger takes their place
                        if (!scrub.isActive) figures.forEach { (figure, title, value) ->
                            fun left(text: TextLayoutResult) =
                                if (figure.atEnd) plotSize.width - 8.dp.toPx() - text.size.width else 14.dp.toPx()
                            val top = topPx + 10.dp.toPx()
                            title?.let { drawLabel(it, left(it), top) }
                            drawLabel(value, left(value), top + (title?.size?.height ?: 0))
                        }
                        xLabels.forEach { (text, x) ->
                            drawLabel(text, x + 4.dp.toPx(), (plotBottom + size.height - text.size.height) / 2f)
                        }
                        markerLabels.forEach { (text, x, y) ->
                            val left = (x - text.size.width / 2f).coerceIn(0f, plotW - text.size.width)
                            drawLabel(text, left, y - text.size.height - (ChartRaster.RING_RADIUS_DP + 2).dp.toPx())
                        }
                        topLabels.forEach { (text, x) ->
                            drawLabel(text, x - text.size.width / 2f, (firstLine - text.size.height) / 2f)
                        }
                        glyphs.forEach { (bitmap, x) ->
                            val side = (bitmap.width * glyphCell).roundToInt()
                            drawImage(
                                image = bitmap,
                                dstOffset = IntOffset((x - side / 2f).roundToInt(), ((firstLine - side) / 2f).roundToInt()),
                                dstSize = IntSize(side, side),
                                filterQuality = FilterQuality.None
                            )
                        }

                        // The hours already gone step back above and below the plot, as they do inside it
                        if (spec.now != null) {
                            val x = raster.nowColumn * cell
                            if (hasTopStrip) drawRect(PastVeil, Offset(0f, cell), Size(x, firstLine - cell))
                            drawRect(PastVeil, Offset(0f, plotBottom), Size(x, size.height - plotBottom - cell))
                            drawDown(ChartRaster.NOW_RULE, x, cell, ruleTop, firstLine)
                            drawDown(ChartRaster.NOW_RULE, x, cell, plotBottom, size.height)
                        }
                        spec.dayRule?.let {
                            drawDown(ChartRaster.DAY_RULE, columnPx(it), raster.dayRuleCells * cell, plotBottom, size.height - cell)
                        }
                        // The hour lines run on past their labels
                        spec.xTicks.forEach { tick ->
                            if (tick.at <= 0f || tick.at == spec.dayRule) return@forEach
                            var y = plotBottom
                            while (y < size.height - cell) {
                                drawRect(
                                    RuleColor,
                                    Offset(columnPx(tick.at), y),
                                    Size(cell * raster.dotWidth, cell * raster.dotLength)
                                )
                                y += cell * raster.dotPitch
                            }
                        }
                        if (!spec.framed) {
                            drawRect(RuleColor, Offset(0f, ruleTop), Size(size.width, cell))
                            drawRect(RuleColor, Offset(0f, size.height - cell), Size(size.width, cell))
                        }
                        if (spec.axisWidth > 0.dp) {
                            drawRect(
                                RuleColor,
                                Offset(plotSize.width.toFloat(), ruleTop),
                                Size(cell, size.height - ruleTop)
                            )
                        }
                        levelLabels.forEach { (text, y) ->
                            drawLabel(text, 6.dp.toPx(), y + 2.dp.toPx())
                        }

                        if (scrub.isActive) {
                            val bottom = if (spec.framed) size.height else plotBottom
                            drawCrosshair(spec, raster, scrub.position, cell, topPx, ruleTop..bottom)
                        }
                    }
                }
        )
    }
}

private val RuleColor = Color(ChartRaster.GRID)

/** The sheet's own colour, laid over what is in the past. */
private val PastVeil = DetailColors.Sheet.copy(alpha = 0.58f)

private fun DrawScope.drawDown(argb: Int, x: Float, width: Float, from: Float, to: Float) {
    if (to > from) drawRect(Color(argb), Offset(x, from), Size(width, to - from))
}

private fun DrawScope.drawLabel(text: TextLayoutResult, x: Float, y: Float) {
    drawText(text, topLeft = Offset(x.roundToInt().toFloat(), y.roundToInt().toFloat()))
}

/** A vertical rule under the finger, with a white dot on the line there. */
private fun DrawScope.drawCrosshair(
    spec: ChartSpec,
    raster: ChartRaster,
    position: Float,
    cell: Float,
    top: Float,
    rule: ClosedFloatingPointRange<Float>
) {
    // A bar stands for its whole hour
    val at = spec.bars?.centreAt(position) ?: position
    val x = raster.columnOf(at) * cell
    drawRect(Color.White, Offset(x, rule.start), Size(cell, rule.endInclusive - rule.start))
    val main = spec.lines.lastOrNull { it.tracked }
    val ring = (RING_WIDTH_DP.dp.toPx() / cell).roundToInt().coerceAtLeast(1)
    spec.lines.forEach { line ->
        val value = curveAt(line.values, position, line.smooth)
        if (!line.tracked || value.isNaN()) return@forEach
        val y = top + raster.rowOf(value) * cell
        val radius = ((if (line === main) 7.5f else 4.5f).dp.toPx() / cell).roundToInt()
        pixelDot(x, y, radius + ring, cell, DetailColors.Sheet)
        pixelDot(x, y, radius, cell, Color.White)
    }
}

private const val RING_WIDTH_DP = 1.6f

private fun DrawScope.pixelDot(x: Float, y: Float, radius: Int, cell: Float, color: Color) {
    for (row in -radius..radius) {
        var half = 0
        while ((half + 1) * (half + 1) + row * row <= radius * radius + 1) half++
        if (abs(row) > radius) continue
        drawRect(color, Offset(x - half * cell, y + row * cell), Size((half * 2 + 1) * cell, cell))
    }
}

private inline fun <T, R> everyOther(values: List<T?>, make: (T) -> R): List<Pair<Int, R>> = buildList {
    for (i in 1 until values.size step 2) values[i]?.let { add(i to make(it)) }
}

/** Condition icons over every second hour, lined up with the plot. */
@Composable
private fun IconStrip(top: ChartTop.Icons, axisWidth: Dp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = axisWidth)
            // The strip and the headroom of the plot under it
            .height(TopStripHeight + (ChartRaster.RING_RADIUS_DP + 1).dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until top.icons.size step 2) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                // The hour in the middle of the pair stands for it
                (top.icons.getOrNull(i + 1) ?: top.icons[i])?.let {
                    PixelWeatherIcon(kind = it, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/**
 * True once the finger has stayed put long enough to mean "scrub". Returns false as soon as it
 * lifts, travels past [slop] or another detector takes the gesture.
 */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.awaitHold(
    id: PointerId,
    start: Offset,
    slop: Float
): Boolean = withTimeoutOrNull(HOLD_MILLIS) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id }
        if (change == null || !change.pressed || change.isConsumed) break
        if ((change.position - start).getDistance() > slop) break
    }
    false
} ?: true

private const val HOLD_MILLIS = 130L
