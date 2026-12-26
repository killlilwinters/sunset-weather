package com.sparkweather.app.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkweather.app.R
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.app.titleRes
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelTinyIcon
import com.sparkweather.core.designsystem.PixelWeatherIcon
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.core.model.DetailDay
import com.sparkweather.core.model.DetailMetric
import com.sparkweather.core.shaders.ControlPanelGlass
import com.sparkweather.core.shaders.GlassClearStyle
import com.sparkweather.core.shaders.PixelGlassControlPanel
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val HeadlineHeight = 78.dp

// Each holds a few dp of headroom for markers above its top gridline
private fun plotHeight(metric: DetailMetric) = when (metric) {
    // The toggle and its explanation follow, so this one is shorter
    DetailMetric.CONDITIONS -> 183.dp
    DetailMetric.PRECIPITATION -> 215.dp
    else -> 247.dp
}

private fun hasTopStrip(metric: DetailMetric) =
    metric != DetailMetric.PRECIPITATION && metric != DetailMetric.AIR_QUALITY && metric != DetailMetric.WAVES

/** Metrics offered by the switcher, in menu order. */
internal val SwitchableMetrics = listOf(
    DetailMetric.CONDITIONS, DetailMetric.UV, DetailMetric.WIND, DetailMetric.PRECIPITATION,
    DetailMetric.HUMIDITY, DetailMetric.VISIBILITY, DetailMetric.PRESSURE, DetailMetric.AIR_QUALITY
)

internal val DetailMetric.icon: String
    get() = when (this) {
        DetailMetric.CONDITIONS -> "cloud"
        DetailMetric.UV -> "uv"
        DetailMetric.WIND -> "wind"
        DetailMetric.PRECIPITATION -> "drop"
        DetailMetric.HUMIDITY -> "humidity"
        DetailMetric.VISIBILITY -> "visibility"
        DetailMetric.PRESSURE -> "pressure"
        DetailMetric.AIR_QUALITY -> "aqi"
        DetailMetric.AVERAGES -> "chart"
        DetailMetric.SUN -> "sunrise"
        DetailMetric.MOON -> "moon"
        DetailMetric.WAVES -> "wave"
    }

/**
 * Day strip, the figure, the paged chart, then the sections. A swipe slides only the charts: the
 * figure and the sections stay in place and change with the day strip, halfway through it.
 */
@Composable
internal fun HourlyScreen(
    ctx: SheetContext,
    metric: DetailMetric,
    initialDayOffset: Int,
    windMap: @Composable () -> Unit,
    onMetric: (DetailMetric) -> Unit
) {
    val days = ctx.data.days
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(
        initialPage = days.indexOfFirst { it.dayOffset == initialDayOffset }
            .takeIf { it >= 0 } ?: days.indexOfFirst { it.dayOffset == 0 }.coerceAtLeast(0)
    ) { days.size }
    val scrub = remember { ScrubState() }
    var feelsLike by remember { mutableStateOf(false) }
    // The page, kept as a layer for the glass switcher over it to refract
    val pageLayer = rememberGraphicsLayer()
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }

    Spacer(Modifier.height(9.dp))
    DayStrip(days, pager.currentPage, centered = metric == DetailMetric.WAVES) {
        scope.launch { pager.animateScrollToPage(it) }
    }
    Text(
        text = fullDate(days.getOrNull(pager.currentPage)?.date ?: "", ctx.strings),
        style = SheetText.date.copy(color = PixelWeatherPalette.TextPrimary),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 9.dp)
    )
    Box(Modifier.padding(horizontal = SheetMargin)) { PixelDivider() }

    val day = days.getOrNull(pager.currentPage) ?: return
    val slide = remember(pager, days) { DaySlide(days, pager) }
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { pageOrigin = it.positionInRoot() }
                .drawWithContent {
                    pageLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(pageLayer)
                }
        ) {
            HeadlineBlock(
                rememberPage(ctx, metric, day, feelsLike),
                scrub,
                // The chart's swipe can start on the figure too
                Modifier.scrollable(
                    state = pager,
                    orientation = Orientation.Horizontal,
                    reverseDirection = true,
                    flingBehavior = PagerDefaults.flingBehavior(pager)
                )
            )
            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chartHeight(plotHeight(metric), hasTopStrip(metric))),
                beyondViewportPageCount = 1,
                key = { days.getOrNull(it)?.date ?: it },
                verticalAlignment = Alignment.Top
            ) { page ->
                val shown = days.getOrNull(page) ?: return@HorizontalPager
                DayChart(rememberPage(ctx, metric, shown, feelsLike), metric, scrub)
            }
        }
        if (metric in SwitchableMetrics) MetricSwitcher(
            metric = metric,
            backdrop = pageLayer,
            backdropOrigin = { pageOrigin },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 16.dp, end = SheetMargin)
                .visibleWhen { !scrub.isActive },
            menus = ctx.menus,
            onMetric = onMetric
        )
    }

    if (metric == DetailMetric.CONDITIONS) {
        Spacer(Modifier.height(8.dp))
        SegmentedToggle(
            listOf(
                stringResource(R.string.conditions_toggle_actual),
                stringResource(R.string.conditions_toggle_feels_like)
            ),
            if (feelsLike) 1 else 0,
            { feelsLike = it == 1 }
        )
        Footnote(
            stringResource(
                if (feelsLike) R.string.conditions_footnote_feels_like else R.string.conditions_footnote_actual
            )
        )
        Spacer(Modifier.height(24.dp))
    }

    when (metric) {
        DetailMetric.CONDITIONS -> ConditionsSections(ctx, day, slide)
        DetailMetric.UV -> UvSections(ctx, day, scrub)
        DetailMetric.WIND -> WindSections(ctx, day, windMap)
        DetailMetric.PRECIPITATION -> PrecipitationSections(ctx, day, slide)
        DetailMetric.HUMIDITY -> HumiditySections(ctx, day)
        DetailMetric.VISIBILITY -> VisibilitySections(ctx, day)
        DetailMetric.PRESSURE -> PressureSections(ctx, day)
        DetailMetric.AIR_QUALITY -> AirQualitySections(ctx, day)
        DetailMetric.WAVES -> WavePeriods(ctx, day)
        DetailMetric.AVERAGES, DetailMetric.SUN, DetailMetric.MOON -> Unit
    }
}

private fun SheetContext.page(metric: DetailMetric, day: DetailDay, feelsLike: Boolean): HourlyPage =
    when (metric) {
        DetailMetric.WAVES -> wavePage(day)
        DetailMetric.UV -> uvPage(day)
        DetailMetric.WIND -> windPage(day)
        DetailMetric.PRECIPITATION -> precipitationPage(day)
        DetailMetric.HUMIDITY -> humidityPage(day)
        DetailMetric.VISIBILITY -> visibilityPage(day)
        DetailMetric.PRESSURE -> pressurePage(day)
        DetailMetric.AIR_QUALITY -> airQualityPage(day)
        else -> conditionsPage(day, feelsLike)
    }

@Composable
private fun rememberPage(ctx: SheetContext, metric: DetailMetric, day: DetailDay, feelsLike: Boolean) =
    remember(ctx.data, ctx.snapshot, ctx.units, ctx.nowSec, ctx.is24Hour, metric, day.date, feelsLike) {
        ctx.page(metric, day, feelsLike)
    }

@Composable
private fun DayChart(page: HourlyPage, metric: DetailMetric, scrub: ScrubState) {
    val windDescription = stringResource(R.string.wind_chart_cd)
    Box(Modifier.fillMaxWidth().padding(horizontal = SheetMargin), contentAlignment = Alignment.Center) {
        PixelChart(
            spec = page.chart,
            scrub = scrub,
            plotHeight = plotHeight(metric),
            description = windDescription.takeIf { metric == DetailMetric.WIND }
        )
        if (page.emptyMessage != null) {
            Text(
                text = page.emptyMessage,
                style = PixelTheme.typography.body.copy(color = DetailColors.Muted),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(24.dp)
            )
        }
    }
}

/** Lets a chart further down the sheet slide between days together with the paged one. */
@Stable
internal class DaySlide(private val days: List<DetailDay>, private val pager: PagerState) {

    /** Draws [chart] for the chosen day and the days beside it, the way the pager places its pages. */
    @Composable
    fun Charts(chart: @Composable (DetailDay) -> Unit) {
        val current = pager.currentPage
        Box(Modifier.fillMaxWidth().clipToBounds()) {
            for (index in current - 1..current + 1) {
                val day = days.getOrNull(index) ?: continue
                key(day.date) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                translationX = (index - pager.currentPage - pager.currentPageOffsetFraction) * size.width
                            }
                            .then(if (index == current) Modifier else Modifier.clearAndSetSemantics {})
                    ) { chart(day) }
                }
            }
        }
    }
}

/** The large figure, which gives way to the reading under the finger while there is one. */
@Composable
private fun HeadlineBlock(page: HourlyPage, scrub: ScrubState, modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(HeadlineHeight)) {
        if (scrub.isActive) {
            ScrubReadout(page.scrubbed(scrub.position), scrub, page.chart.axisWidth)
            return@Box
        }
        val shown = page.headline
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FigureText(shown, HeadlineStyle, rolls = false)
                if (shown.icon != null) {
                    Spacer(Modifier.width(6.dp))
                    PixelWeatherIcon(kind = shown.icon, modifier = Modifier.size(35.dp))
                }
            }
            Text(shown.caption, style = SheetText.subtitle, maxLines = 1)
        }
    }
}

@Composable
private fun RowScope.FigureText(figure: Headline, style: TextStyle, rolls: Boolean) {
    val rules = rememberUnitTextRules()
    if (rolls) {
        val baseline = lineBaseline(style)
        RollingText(rules.withSmallUnit(figure.value), style, Modifier.alignBy { baseline })
    } else {
        Text(rules.withSmallUnit(figure.value), style = style, maxLines = 1, modifier = Modifier.alignByBaseline())
    }
    if (figure.secondary.isNullOrEmpty()) return
    Spacer(Modifier.width(9.dp))
    val beside = if (figure.secondaryIsLevel) style.copy(fontSize = 22.sp) else style.copy(color = DetailColors.Muted)
    if (rolls) {
        val baseline = lineBaseline(beside)
        FadingText(figure.secondary, beside, Modifier.alignBy { baseline })
    } else {
        Text(figure.secondary, style = beside, maxLines = 1, modifier = Modifier.alignByBaseline())
    }
}

/**
 * The time, the figure there and at most one line more, over the finger that asks for them. It stops
 * at the sheet's margins instead of leaving with the finger.
 */
@Composable
internal fun ScrubReadout(reading: Headline, scrub: ScrubState, axisWidth: Dp) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxHeight().layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0))
            val margin = SheetMargin.toPx()
            layout(constraints.maxWidth, placeable.height) {
                val plot = constraints.maxWidth - 2 * margin - axisWidth.toPx()
                val last = (constraints.maxWidth - margin - placeable.width).coerceAtLeast(margin)
                val x = (margin + scrub.fraction * plot - placeable.width / 2f).coerceIn(margin, last)
                placeable.place(x.roundToInt(), 0)
            }
        }
    ) {
        Text(reading.time.orEmpty(), style = SheetText.note, maxLines = 1)
        // The font's own line is taller than its digits; only their room is taken, so the caption fits
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.height(34.5.dp).wrapContentHeight(unbounded = true)
        ) {
            FigureText(reading, HeadlineStyle.copy(fontSize = 34.sp, lineHeight = 36.sp), rolls = true)
        }
        if (reading.caption.isNotEmpty()) {
            Text(reading.caption, style = SheetText.note, maxLines = 1)
            Spacer(Modifier.height(4.5.dp))
        } else {
            Spacer(Modifier.height(18.5.dp))
        }
    }
}

/** Glass pill that names the metric and opens the list of the others. */
@Composable
private fun MetricSwitcher(
    metric: DetailMetric,
    backdrop: GraphicsLayer,
    backdropOrigin: () -> Offset,
    modifier: Modifier,
    menus: MenuHost,
    onMetric: (DetailMetric) -> Unit
) {
    val tintAmount = LocalGlassTint.current
    val strings = rememberAppStrings()
    val style = remember(tintAmount) { switcherGlass(tintAmount) }
    val label: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            PixelTinyIcon(type = metric.icon, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            PixelTinyIcon(type = "chevron_down", tint = DetailColors.Muted, modifier = Modifier.size(12.dp))
        }
    }
    val trigger = rememberMenuTrigger(menus, TriggerGlass(18.dp, style.tint, tintAmount, style.maxLuma), { label() }) {
        val items = SwitchableMetrics.map {
            MenuItem(
                label = strings.get(it.titleRes()),
                subtitle = strings.get(R.string.detail_switcher_conditions_subtitle).takeIf { _ -> it == DetailMetric.CONDITIONS },
                icon = it.icon
            )
        }
        MenuSpec(items, SwitchableMetrics.indexOf(metric)) { onMetric(SwitchableMetrics[it]) }
    }
    val switcherCd = stringResource(R.string.detail_switcher_cd, stringResource(metric.titleRes()))
    PixelGlassControlPanel(
        cornerRadius = 18.dp,
        backdropLayer = backdrop,
        backdropOrigin = backdropOrigin,
        backdropFill = DetailColors.Sheet,
        pixelSizePx = LocalPixelCell.current,
        tintAmount = tintAmount,
        style = style,
        modifier = modifier.turnsIntoMenu(trigger).opensMenu(trigger)
    ) {
        Box(
            Modifier
                .clickable(interactionSource = null, indication = null, role = Role.Button) { trigger.open() }
                .semantics { contentDescription = switcherCd }
        ) { label() }
    }
}

/** Lifted a little off the dark sheet, or only its rim would show. */
private fun switcherGlass(tintAmount: Float) = ControlPanelGlass(
    isFrosted = false,
    tint = Color(0xFF5A6675).copy(alpha = 0.14f + 0.32f * tintAmount),
    maxLuma = 0.58f,
    foldStrength = GlassClearStyle.FOLD,
    glow = 1f
)
