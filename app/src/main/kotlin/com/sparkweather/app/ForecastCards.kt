package com.sparkweather.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.sparkweather.app.detail.UnitFormat
import com.sparkweather.app.detail.temperatureColor
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelTinyIcon
import com.sparkweather.core.designsystem.PixelWeatherIcon
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.core.model.DailyForecastItem
import com.sparkweather.core.model.ForecastTab
import com.sparkweather.core.model.HourlyForecastItem
import com.sparkweather.core.model.HourlyIconKind
import com.sparkweather.core.model.SunEvent
import com.sparkweather.core.model.WindUnit
import com.sparkweather.core.model.formatTemp
import com.sparkweather.core.shaders.LocalAccessibilityStyle
import com.sparkweather.core.shaders.LocalGlassBackdrop
import com.sparkweather.core.shaders.PinnedCardColumn
import com.sparkweather.core.shaders.PixelLiquidGlassCard
import com.sparkweather.core.shaders.PixelLiquidGlassSegmentedPill
import com.sparkweather.core.shaders.rememberIsCardPinned
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

private val CardPadding = 16.dp
private val HourlyBodyHeight = 131.dp

/** One fade per card. Swap at zero opacity instead of laying out two forecasts during the fade. */
private class ForecastFade(initial: ForecastTab) {
    var shown by mutableStateOf(initial)
    val alpha = Animatable(1f)
    val layer = Modifier.graphicsLayer { alpha = this@ForecastFade.alpha.value }
}

@Composable
private fun rememberForecastFade(target: ForecastTab, daily: Boolean = false): ForecastFade {
    val fade = remember { ForecastFade(target) }
    val still = LocalAccessibilityStyle.current.reduceMotion
    LaunchedEffect(target, still) {
        if (still) {
            fade.shown = target
            fade.alpha.snapTo(1f)
        } else {
            if (fade.shown != target) {
                fade.alpha.animateTo(0f, tween(130, easing = FastOutSlowInEasing))
                // Don't compose the new strip and all ten daily charts on the same frame.
                if (daily) withFrameNanos { }
                fade.shown = target
            }
            if (fade.alpha.value < 1f) fade.alpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
        }
    }
    return fade
}

/** An hour of the strip, or the sunrise or sunset between two of them. */
internal sealed interface StripItem {
    class Hour(val item: HourlyForecastItem) : StripItem
    class Sun(val event: SunEvent) : StripItem
}

/** Sets the sun [events] still to come among the [hours] they fall in. */
internal fun stripOf(hours: List<HourlyForecastItem>, events: List<SunEvent>, nowSec: Long): List<StripItem> =
    buildList {
        for (hour in hours) {
            add(StripItem.Hour(hour))
            if (hour.epochSec <= 0L) continue
            events.filter { it.epochSec > nowSec && it.epochSec - hour.epochSec in 0 until 3600 }
                .forEach { add(StripItem.Sun(it)) }
        }
    }

/** The number at full size and the unit after it smaller, as on the iPhone. */
private fun withSmallUnit(text: String, unit: String): AnnotatedString =
    buildAnnotatedString {
        append(text.removeSuffix(unit))
        if (text.endsWith(unit)) withStyle(SpanStyle(fontSize = 0.8.em)) { append(unit) }
    }

private fun hourLabel(time: String): AnnotatedString =
    withSmallUnit(time, if (time.endsWith("AM")) "AM" else if (time.endsWith("PM")) "PM" else "")

/** The same hours for a phone set to 24 hours: "15" instead of "3PM". */
internal fun List<HourlyForecastItem>.on24HourClock(zone: ZoneId): List<HourlyForecastItem> = map {
    val isClock = it.time.endsWith("AM") || it.time.endsWith("PM")
    if (!isClock || it.epochSec <= 0L) it else it.copy(time = "%02d".format(Locale.ROOT, Instant.ofEpochSecond(it.epochSec).atZone(zone).hour))
}

/** Unrounded where the forecast has it. */
internal val DailyForecastItem.amountMm: Float get() = precipExactMm ?: precipMm.toFloat()

internal fun zoneOf(timezoneId: String): ZoneId = runCatching { ZoneId.of(timezoneId) }.getOrDefault(ZoneOffset.UTC)

@Composable
internal fun HourlyForecastCard(
    selectedTab: ForecastTab,
    onSelectTab: (ForecastTab) -> Unit,
    onOpenDetail: () -> Unit,
    hours: List<HourlyForecastItem>,
    sunEvents: List<SunEvent>,
    timezoneId: String,
    useFahrenheit: Boolean,
    windUnit: WindUnit,
    /** Once assembled, keep a few extra hours ready ahead of a horizontal scroll. */
    isWhole: Boolean = true
) {
    val scroll = rememberScrollState()
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val fade = rememberForecastFade(selectedTab)
    val firstHours = FirstPicture.hours(windowWidth.value)
    // HourStrip reserves the full width. Only extend its columns when this strip moves, not
    // on successive frames in every neighbouring city while the user is paging between them.
    val columnPx = with(LocalDensity.current) { ForecastChartStyle.COLUMN.dp.roundToPx().coerceAtLeast(1) }
    val passedHours by remember(scroll, columnPx) { derivedStateOf { scroll.value / columnPx } }
    val shownHours = firstHours + passedHours + if (isWhole) 3 else 1
    val zone = remember(timezoneId) { zoneOf(timezoneId) }
    val is24Hour = rememberIs24Hour()
    val items = remember(hours, zone, is24Hour) { if (is24Hour) hours.on24HourClock(zone) else hours }
    val epochMinute by rememberEpochMinute()
    PixelLiquidGlassCard(
        cornerRadius = 30.dp,
        participatesInWeatherPhysics = true,
        modifier = Modifier.fillMaxWidth()
    ) {
        PinnedCardColumn(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            header = { HourlyHeader(selectedTab, onSelectTab, useFahrenheit, windUnit) }
        ) {
            val body = Modifier
                .fillMaxWidth()
                .height(HourlyBodyHeight)
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = stringResource(R.string.hourly_open_details_action),
                    onClick = onOpenDetail
                )
            if (items.isEmpty()) NoHours(body) else Box(modifier = body.then(fade.layer).horizontalScroll(scroll)) {
                when (fade.shown) {
                    ForecastTab.CONDITIONS -> ConditionsStrip(
                        strip = remember(items, sunEvents, epochMinute) { stripOf(items, sunEvents, epochMinute * 60) },
                        zone = zone,
                        useFahrenheit = useFahrenheit,
                        shown = shownHours
                    )
                    ForecastTab.PRECIPITATION -> PrecipitationStrip(items, shownHours)
                    ForecastTab.WIND -> WindStrip(items, windUnit, epochMinute * 60, shownHours)
                }
            }
        }
    }
}

/** In place of the strip once the stored forecast has no hour left. The card stays for its selector. */
@Composable
private fun NoHours(modifier: Modifier) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.padding(horizontal = CardPadding)) {
        Text(
            text = stringResource(R.string.hourly_empty),
            style = PixelTheme.typography.body.copy(color = PixelWeatherPalette.TextMuted),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun HourlyHeader(
    selectedTab: ForecastTab,
    onSelectTab: (ForecastTab) -> Unit,
    useFahrenheit: Boolean,
    windUnit: WindUnit
) {
    val typo = PixelTheme.typography
    val isPinned by rememberIsCardPinned()
    val windUnitLabel = stringResource(windUnit.labelRes())
    val tabTitle = stringResource(selectedTab.shortTitleRes())
    val subtitle = when (selectedTab) {
        ForecastTab.CONDITIONS -> stringResource(R.string.hourly_subtitle_temp, if (useFahrenheit) "F" else "C")
        ForecastTab.PRECIPITATION -> stringResource(R.string.hourly_subtitle_precip)
        ForecastTab.WIND -> stringResource(R.string.hourly_subtitle_wind, windUnitLabel)
    }
    val headerDescription = stringResource(R.string.hourly_header_cd, tabTitle, subtitle)
    val pinnedTitle = stringResource(R.string.hourly_title_pinned)
    val tabSpoken = ForecastTab.entries.map { stringResource(it.spokenTitleRes()) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = CardPadding)
    ) {
        Crossfade(
            targetState = isPinned,
            animationSpec = tween(180),
            label = "hourlyTitle",
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
                .clearAndSetSemantics {
                    heading()
                    contentDescription = headerDescription
                }
        ) { pinned ->
            Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.fillMaxSize()) {
                if (pinned) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PixelTinyIcon(
                            type = "clock",
                            tint = PixelWeatherPalette.TextFaint,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = pinnedTitle, style = typo.cardHeader, maxLines = 1)
                    }
                } else {
                    Column {
                        Text(
                            text = tabTitle,
                            style = typo.heading.copy(fontSize = 18.sp, lineHeight = 24.sp),
                            maxLines = 1
                        )
                        Text(
                            text = subtitle,
                            style = typo.heading.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                color = PixelWeatherPalette.TextMuted
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
        PixelLiquidGlassSegmentedPill(
            selectedIndex = selectedTab.ordinal,
            onSelect = { onSelectTab(ForecastTab.entries[it]) },
            height = 34.dp,
            refractsSky = true,
            selectOnArrival = true,
            modifier = Modifier.width(127.dp),
            itemLabel = { tabSpoken[it] }
        ) { index, isSelected ->
            val type = when (index) {
                0 -> if (isSelected) "cloud_sun" else "cloud"
                1 -> if (isSelected) "drop_blue" else "drop"
                else -> "wind"
            }
            PixelTinyIcon(
                type = type,
                tint = if (isSelected) Color.White else PixelWeatherPalette.TextMuted,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

private val ForecastTab.shortTitle: String get() = title.substringBefore(" ·")

/** The columns of one tab over [chart], which scrolls with them. Only the first [shown] have content. */
@Composable
private fun HourStrip(
    count: Int,
    shown: Int,
    chart: @Composable BoxScope.() -> Unit = {},
    column: @Composable BoxScope.(Int) -> Unit
) {
    val s = ForecastChartStyle
    Box(modifier = Modifier.width((2 * s.LEAD + s.COLUMN * count).dp).height(HourlyBodyHeight)) {
        chart()
        Row(modifier = Modifier.padding(start = s.LEAD.dp)) {
            repeat(minOf(count, shown)) { i ->
                Box(modifier = Modifier.width(s.COLUMN.dp).fillMaxHeight()) { column(i) }
            }
        }
    }
}

/** Sets something with its middle [centre] below the top of the strip. */
private fun BoxScope.at(centre: Dp): Modifier = Modifier
    .align(Alignment.TopCenter)
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(placeable.width, constraints.maxHeight) {
            placeable.place(0, centre.roundToPx() - placeable.height / 2)
        }
    }

private val LabelCentre = 21.dp

@Composable
private fun BoxScope.HourLabel(time: String) {
    Text(text = hourLabel(time), style = PixelTheme.typography.metricValue, maxLines = 1, softWrap = false, modifier = at(LabelCentre))
}

/** Its own stop for a screen reader, not one run-on line with the whole row. */
private fun Modifier.spoken(text: String): Modifier =
    semantics(mergeDescendants = true) {}.clearAndSetSemantics { contentDescription = text }

@Composable
private fun ConditionsStrip(strip: List<StripItem>, zone: ZoneId, useFahrenheit: Boolean, shown: Int) {
    val typo = PixelTheme.typography
    val strings = rememberAppStrings()
    HourStrip(strip.size, shown) { i ->
        when (val entry = strip[i]) {
            is StripItem.Hour -> {
                val item = entry.item
                val timeLabel = strings.displayHourLabel(item.time)
                val temperature = formatTemp(item.tempC, useFahrenheit)
                val iconSpoken = stringResource(item.icon.spokenRes())
                Box(
                    Modifier.fillMaxSize().spoken(
                        stringResource(
                            R.string.hourly_hour_conditions_cd,
                            timeLabel,
                            iconSpoken,
                            spokenTemp(temperature, strings)
                        )
                    )
                ) {
                    HourLabel(timeLabel)
                    PixelWeatherIcon(kind = item.icon, modifier = at(62.dp).size(30.dp))
                    Text(text = temperature, style = typo.metricValue.copy(fontSize = 18.sp), modifier = at(105.dp))
                }
            }
            is StripItem.Sun -> {
                val name = stringResource(
                    if (entry.event.isSunrise) R.string.hourly_strip_sunrise else R.string.hourly_strip_sunset
                )
                val time = clockLabel(entry.event.epochSec, zone, rememberIs24Hour())
                Box(Modifier.fillMaxSize().spoken(stringResource(R.string.hourly_hour_sun_cd, time, name))) {
                    HourLabel(time)
                    PixelTinyIcon(
                        type = if (entry.event.isSunrise) "sunrise" else "sunset",
                        tint = SunGold,
                        modifier = at(62.dp).size(26.dp)
                    )
                    // It may stand out a little to both sides, where the hours have nothing at this height
                    Text(
                        text = name,
                        style = typo.metricValue.fittedTo(name, 64.dp),
                        maxLines = 1,
                        softWrap = false,
                        modifier = at(105.dp)
                    )
                }
            }
        }
    }
}

private val SunGold = Color(0xFFFFD54F)

@Composable
private fun PrecipitationStrip(items: List<HourlyForecastItem>, shown: Int) {
    val typo = PixelTheme.typography
    val strings = rememberAppStrings()
    val s = ForecastChartStyle
    HourStrip(
        count = items.size,
        shown = shown,
        chart = {
            CellPicture(Modifier.offset(y = 34.dp).fillMaxWidth().height((s.BASELINE + 2f).dp), items) {
                precipSlots(items.map { it.precipMm }, items.map { it.isSnow })
            }
        }
    ) { i ->
        val item = items[i]
        val timeLabel = strings.displayHourLabel(item.time)
        val intensity = strings.displayPrecipIntensity(item.intensityLabel)
        Box(
            Modifier.fillMaxSize().spoken(
                stringResource(
                    if (item.isSnow) R.string.hourly_hour_precip_snow_cd else R.string.hourly_hour_precip_rain_cd,
                    timeLabel,
                    intensity,
                    item.precipChancePct
                )
            )
        ) {
            HourLabel(timeLabel)
            Text(
                text = stringResource(R.string.percent, item.precipChancePct),
                style = if (item.precipChancePct > 0) {
                    typo.precipAccent
                } else {
                    typo.precipAccent.copy(color = PixelWeatherPalette.TextFaint)
                },
                modifier = at(109.dp)
            )
        }
    }
}

@Composable
private fun WindStrip(items: List<HourlyForecastItem>, windUnit: WindUnit, nowSec: Long, shown: Int) {
    val typo = PixelTheme.typography
    val strings = rememberAppStrings()
    val windLabel = stringResource(windUnit.labelRes())
    val s = ForecastChartStyle
    // The line runs from the hour's start to its end, so "now" lies a little past the first column's middle
    val start = items.firstOrNull()?.epochSec ?: 0L
    val now = if (start > 0L) ((nowSec - start) / 3600f).coerceIn(0f, (items.size - 1).coerceAtLeast(0).toFloat()) else 0f
    HourStrip(
        count = items.size,
        shown = shown,
        chart = {
            CellPicture(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(37.dp), items, now) {
                windStrip(
                    wind = items.map { it.windExactMs ?: it.windMs.toFloat() },
                    gusts = items.map { it.gustExactMs ?: it.gustMs.toFloat() },
                    now = now
                )
            }
            HourDividers(items.size)
        }
    ) { i ->
        val item = items[i]
        val timeLabel = strings.displayHourLabel(item.time)
        val wind = item.windExactMs ?: item.windMs.toFloat()
        val gust = item.gustExactMs ?: item.gustMs.toFloat()
        val windText = "${windUnit.formatSpeedValue(wind)} $windLabel"
        val gustText = "${windUnit.formatSpeedValue(gust)} $windLabel"
        Box(
            Modifier.fillMaxSize()
                .spoken(stringResource(R.string.hourly_hour_wind_cd, timeLabel, windText, gustText))
        ) {
            HourLabel(timeLabel)
            Text(text = windUnit.formatSpeedValue(wind), style = typo.metricValue.copy(fontSize = 18.sp), modifier = at(60.dp))
            Text(text = windLabel, style = typo.caption, maxLines = 1, softWrap = false, modifier = at(79.dp))
        }
    }
}

/** Dashed lines between the hours, from under the title down to the card's edge. */
@Composable
private fun BoxScope.HourDividers(count: Int) {
    val cell = LocalGlassBackdrop.current?.pixelSizePx ?: 2f
    val s = ForecastChartStyle
    Spacer(
        modifier = Modifier.matchParentSize().drawBehind {
            val wide = cell * (1.dp.toPx() / cell).roundToInt().coerceAtLeast(1)
            val dash = cell * (4.dp.toPx() / cell).roundToInt().coerceAtLeast(1)
            for (i in 1..count) {
                val x = cell * ((s.LEAD + s.COLUMN * i).dp.toPx() / cell).roundToInt()
                var y = cell * (10.dp.toPx() / cell).roundToInt()
                while (y < size.height) {
                    drawRect(DividerColour, Offset(x, y), Size(wide, dash))
                    y += 2 * dash
                }
            }
        }
    )
}

private val DividerColour = Color(0x4DDDE7F2)

/**
 * What the hours and days must show on the first frame. The daily rows are completed later;
 * the hourly strip reserves its full width and builds more columns as the user scrolls.
 */
internal object FirstPicture {
    /** The strip runs from one side of the window to the other at the most. */
    fun hours(windowWidthDp: Float): Int = ceil(windowWidthDp / ForecastChartStyle.COLUMN).toInt()

    /** The cards start no higher than [HeroGeometry.CardTop], and the hours come before the days. */
    fun days(windowHeightDp: Float): Int {
        val room = windowHeightDp * (1f - HeroGeometry.CardTop) - HourlyBodyHeight.value
        return ceil(room / LowRow.value).toInt().coerceAtLeast(1)
    }
}

/** What the narrowest tab, the one with the bars, leaves for the name of a day. */
private val DayNameRoom = 68.dp

private val TallRow = 58.dp
private val LowRow = 50.dp

@Composable
internal fun TenDayForecastCard(
    selectedTab: ForecastTab,
    onOpenDay: (dayOffset: Int) -> Unit,
    items: List<DailyForecastItem>,
    /** Null leaves the bar without its mark for now. */
    nowC: Int?,
    timezoneId: String,
    useFahrenheit: Boolean,
    windUnit: WindUnit,
    units: UnitFormat,
    /** False leaves the days below the window's edge empty, see [CityPagePart.DAYS]. Their room is there. */
    isWhole: Boolean = true
) {
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val fade = rememberForecastFade(selectedTab, daily = true)
    val shownDays = if (isWhole) Int.MAX_VALUE else FirstPicture.days(windowHeight.value)
    val isStill = LocalAccessibilityStyle.current.reduceMotion
    // Rows with an icon over its percentage are taller. Read in layout only
    val rowHeight = animateDpAsState(
        targetValue = if (selectedTab == ForecastTab.CONDITIONS) TallRow else LowRow,
        animationSpec = if (isStill) snap() else tween(330, easing = FastOutSlowInEasing),
        label = "dayRowHeight"
    )
    val epochMinute by rememberEpochMinute()
    val dayShare = remember(epochMinute, timezoneId) {
        Instant.ofEpochSecond(epochMinute * 60).atZone(zoneOf(timezoneId)).toLocalTime().toSecondOfDay() / 86_400f
    }
    val scale = remember(items, nowC) { TemperatureScale.of(items, nowC) }
    val windScale = remember(items) { ForecastChartMath.windScale(items.flatMap { it.hours.gustMs }) }
    val labels = remember(items, useFahrenheit) {
        // Room for the longest figure, so the bars line up and take what is left
        items.maxOfOrNull { formatTemp(it.highC, useFahrenheit).length }?.coerceAtLeast(2) ?: 2
    }

    val strings = rememberAppStrings()
    val tenDayHeading = stringResource(R.string.ten_day_heading_cd)
    val openDetailsLabel = stringResource(R.string.hourly_open_details_action)
    PixelLiquidGlassCard(cornerRadius = 30.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // The iPhone shows no title here; a screen reader still gets one to jump to
            Spacer(Modifier.fillMaxWidth().height(1.dp).semantics { heading(); contentDescription = tenDayHeading })
            items.forEachIndexed { index, day ->
                if (index > 0) {
                    HorizontalDivider(
                        color = PixelWeatherPalette.Divider,
                        thickness = 1.dp,
                        modifier = Modifier.padding(horizontal = CardPadding).requiredHeight(0.dp)
                    )
                }
                val dayLabel = strings.displayDayShort(day.day)
                val spoken = day.spoken(dayLabel, selectedTab, useFahrenheit, windUnit, units, strings)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val h = rowHeight.value.roundToPx()
                            val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, h))
                            layout(placeable.width, h) { placeable.place(0, 0) }
                        }
                        .quietClickable { onOpenDay(index) }
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = spoken
                            onClick(openDetailsLabel) {
                                onOpenDay(index)
                                true
                            }
                        }
                        .padding(horizontal = CardPadding)
                        // Centre the content at a fixed size while the touch area changes height.
                        .requiredHeight(if (fade.shown == ForecastTab.CONDITIONS) TallRow else LowRow)
                ) {
                    if (index >= shownDays) return@Box
                    val typo = PixelTheme.typography
                    Text(
                        text = dayLabel,
                        style = typo.metricValueLarge.fittedTo(dayLabel, DayNameRoom),
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.CenterStart).liftPixelText(typo.metricValueLarge)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize().then(fade.layer)) {
                        when (fade.shown) {
                            ForecastTab.CONDITIONS -> ConditionsDay(
                                day, scale, if (index == 0) nowC else null, useFahrenheit, labels
                            )
                            ForecastTab.PRECIPITATION -> PrecipitationDay(
                                day, units, if (index == 0) (dayShare * 12).toInt() else -1
                            )
                            ForecastTab.WIND -> WindDay(day, windUnit, windScale, if (index == 0) dayShare else null)
                        }
                    }
                }
            }
        }
    }
}

/** The lowest and highest temperature of all the days, and of now. */
internal class TemperatureScale(private val low: Int, private val high: Int) {
    fun share(tempC: Int): Float = ((tempC - low).toFloat() / (high - low)).coerceIn(0f, 1f)

    companion object {
        fun of(days: List<DailyForecastItem>, nowC: Int?): TemperatureScale {
            val low = listOfNotNull(days.minOfOrNull { it.lowC }, nowC).minOrNull() ?: 0
            val high = listOfNotNull(days.maxOfOrNull { it.highC }, nowC).maxOrNull() ?: low
            return TemperatureScale(low, maxOf(high, low + 1))
        }
    }
}

@Composable
private fun RowScope.ConditionsDay(
    day: DailyForecastItem,
    scale: TemperatureScale,
    nowC: Int?,
    useFahrenheit: Boolean,
    labelLength: Int
) {
    val typo = PixelTheme.typography
    val figure = typo.metricValueLarge
    Spacer(Modifier.width(80.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(48.dp)) {
        PixelWeatherIcon(kind = day.icon, modifier = Modifier.size(28.dp))
        if (day.precipChancePct > 0) {
            Text(text = stringResource(R.string.percent, day.precipChancePct), style = typo.precipAccent, maxLines = 1)
        }
    }
    Text(
        text = formatTemp(day.lowC, useFahrenheit),
        style = figure.copy(color = PixelWeatherPalette.TextFaint),
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = Modifier.width(52.dp).liftPixelText(figure)
    )
    Spacer(Modifier.width(12.dp))
    val from = scale.share(day.lowC)
    val to = scale.share(day.highC)
    val now = nowC?.let(scale::share)
    CellPicture(Modifier.weight(1f).height(6.dp), from, to, now, day.lowC, day.highC) {
        temperatureBar(from, to, now, track = PixelWeatherPalette.TrackBg.toArgb()) { share ->
            temperatureColor(day.lowC + (day.highC - day.lowC) * share)
        }
    }
    Text(
        text = formatTemp(day.highC, useFahrenheit),
        style = figure,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = Modifier.width((10 * labelLength + 8).dp).liftPixelText(figure)
    )
}

@Composable
private fun RowScope.PrecipitationDay(day: DailyForecastItem, units: UnitFormat, nowBin: Int) {
    val typo = PixelTheme.typography
    val s = ForecastChartStyle
    val figure = typo.metricValue.copy(fontSize = 18.sp)
    val amount = day.amountMm
    Spacer(Modifier.width(70.dp))
    CellPicture(
        Modifier.width((11 * s.BAR_PITCH + s.BAR_WIDTH).dp).height(s.DAY_CHART_HEIGHT.dp),
        day.hours, nowBin
    ) { dayBars(day.hours, nowBin) }
    Text(
        text = units.precipAmount(amount),
        style = figure.copy(color = if (amount > 0f) PixelWeatherPalette.TextMuted else PixelWeatherPalette.TextFaint),
        textAlign = TextAlign.End,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.weight(1f).liftPixelText(figure)
    )
    Row(
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.width(75.dp)
    ) {
        if (day.precipChancePct > 0) {
            PixelTinyIcon(type = if (day.isSnow) "snow" else "drop_blue", modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(3.dp))
        }
        Text(
            text = stringResource(R.string.percent, day.precipChancePct),
            style = figure.copy(
                color = if (day.precipChancePct > 0) {
                    PixelWeatherPalette.TextPrimary
                } else {
                    PixelWeatherPalette.TextFaint.let { it.copy(alpha = it.alpha * 0.7f) }
                }
            ),
            maxLines = 1,
            modifier = Modifier.liftPixelText(figure)
        )
    }
}

@Composable
private fun RowScope.WindDay(day: DailyForecastItem, windUnit: WindUnit, scale: Float, now: Float?) {
    val typo = PixelTheme.typography
    val windLabel = stringResource(windUnit.labelRes())
    val s = ForecastChartStyle
    val figure = typo.metricValue.copy(fontSize = 18.sp)
    Spacer(Modifier.width((103 - s.DAY_WIND_MARGIN).dp))
    CellPicture(
        Modifier.width((100 + 2 * s.DAY_WIND_MARGIN).dp).height(s.DAY_CHART_HEIGHT.dp),
        day.hours, scale, now
    ) { dayWind(day.hours, scale, now) }
    val low = windUnit.formatSpeedValue(day.windMinMs.toFloat())
    val high = windUnit.formatSpeedValue(day.windMaxMs.toFloat())
    val range = "$low - $high $windLabel"
    val unitColour = PixelWeatherPalette.TextFaint
    BoxWithConstraints(contentAlignment = Alignment.CenterEnd, modifier = Modifier.weight(1f)) {
        Text(
            text = remember(range, windLabel, unitColour) {
                buildAnnotatedString {
                    append(range.removeSuffix(windLabel))
                    withStyle(SpanStyle(color = unitColour)) { append(windLabel) }
                }
            },
            style = figure.fittedTo(range, maxWidth),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.liftPixelText(figure)
        )
    }
}

/** DotGothic16 draws its glyphs 0.056em below the middle of the line box; Inter is centred. */
@Composable
private fun Modifier.liftPixelText(style: TextStyle): Modifier {
    val typo = PixelTheme.typography
    if (typo.metricValue.fontFamily == typo.kicker.fontFamily) return this
    return offset { IntOffset(0, (style.fontSize.toPx() * -0.056f).roundToInt()) }
}

private fun DailyForecastItem.spoken(
    dayLabel: String,
    tab: ForecastTab,
    useFahrenheit: Boolean,
    windUnit: WindUnit,
    units: UnitFormat,
    strings: AppStrings
): String {
    val reading = when (tab) {
        ForecastTab.CONDITIONS -> strings.get(
            R.string.ten_day_reading_conditions_cd,
            spokenTemp(formatTemp(lowC, useFahrenheit), strings),
            spokenTemp(formatTemp(highC, useFahrenheit), strings)
        )
        ForecastTab.PRECIPITATION -> units.precipAmount(amountMm)
        ForecastTab.WIND -> strings.get(
            R.string.ten_day_reading_wind_cd,
            windUnit.formatSpeedValue(windMinMs.toFloat()),
            "${windUnit.formatSpeedValue(windMaxMs.toFloat())} ${strings.get(windUnit.labelRes())}"
        )
    }
    return strings.get(
        if (isSnow) R.string.ten_day_row_snow_cd else R.string.ten_day_row_rain_cd,
        dayLabel,
        strings.get(icon.spokenRes()),
        precipChancePct,
        reading
    )
}
