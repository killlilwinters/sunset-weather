package com.sparkweather.app.detail

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkweather.app.AppStrings
import com.sparkweather.app.fullDate
import com.sparkweather.app.formatNarrowWeekday
import com.sparkweather.app.shortDate
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.core.designsystem.PixelWeatherPalette
import com.sparkweather.core.model.DetailDay
import java.time.LocalDate
import kotlin.math.roundToInt

/** One day's room. At this pitch an eighth day peeks in on a phone, showing that the strip scrolls. */
private val DayPitch = 52.dp
private val StripInset = 8.dp

/** Yesterday and the forecast days, with the selected one ringed. */
@Composable
internal fun DayStrip(days: List<DetailDay>, selected: Int, centered: Boolean = false, onSelect: (Int) -> Unit) {
    val scroll: ScrollState = rememberScrollState()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val itemPx = with(density) { DayPitch.toPx() }
        val insetPx = with(density) { StripInset.toPx() }
        val viewport = with(density) { maxWidth.toPx() }
        // Keep the selection on screen, without moving the strip while it already is
        LaunchedEffect(selected, itemPx, viewport) {
            val left = insetPx + selected * itemPx
            if (left - insetPx < scroll.value - 1f) {
                scroll.animateScrollTo((left - insetPx).roundToInt())
            } else if (left + itemPx > scroll.value + viewport + 1f) {
                scroll.animateScrollTo((left + itemPx + insetPx - viewport).roundToInt())
            }
        }
        val inset = if (centered) maxOf(StripInset, (maxWidth - DayPitch * days.size) / 2) else StripInset
        Row(modifier = Modifier.horizontalScroll(scroll).padding(horizontal = inset)) {
            days.forEachIndexed { index, day ->
                DayCell(day, index == selected, Modifier.width(DayPitch)) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun DayCell(day: DetailDay, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val locale = rememberAppStrings().locale
    val date = runCatching { LocalDate.parse(day.date) }.getOrNull()
    val isToday = day.dayOffset == 0
    val past = day.dayOffset < 0
    Column(
        modifier = modifier.clickable(interactionSource = null, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = date?.dayOfWeek?.let { formatNarrowWeekday(it, locale) } ?: "",
            style = SheetText.note.copy(color = PixelWeatherPalette.TextPrimary)
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .pixelBackground(
                    color = when {
                        !selected -> Color.Transparent
                        isToday -> DetailColors.Accent
                        else -> Color(0xFFF4F8FF)
                    },
                    radius = 18.dp
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = date?.dayOfMonth?.toString() ?: NO_VALUE,
                style = SheetText.row.copy(
                    fontSize = 19.sp,
                    color = when {
                        selected -> Color(0xFF12161C)
                        isToday -> DetailColors.Accent
                        past -> DetailColors.Muted
                        else -> PixelWeatherPalette.TextPrimary
                    }
                ),
                maxLines = 1
            )
        }
    }
}

/** "26 Dec", or "26 Dec 2026". */
internal fun shortDate(isoDate: String, strings: AppStrings, withYear: Boolean = false): String = runCatching {
    strings.shortDate(LocalDate.parse(isoDate), withYear)
}.getOrDefault(isoDate)

internal fun fullDate(isoDate: String, strings: AppStrings): String = runCatching {
    strings.fullDate(LocalDate.parse(isoDate))
}.getOrDefault(isoDate)
