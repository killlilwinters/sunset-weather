package com.sparkweather.app

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkweather.app.detail.WaveFormat
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.model.WaveForecast
import com.sparkweather.core.shaders.LocalGlassBackdrop
import com.sparkweather.core.shaders.PinnedCardColumn
import com.sparkweather.core.shaders.PixelLiquidGlassCard

@Composable
internal fun WaveHeightCard(waves: WaveForecast, onOpen: () -> Unit) {
    val minute by rememberEpochMinute()
    val height = waves.heightAt(minute * 60) ?: return
    val locale = rememberAppStrings().locale
    val value = remember(locale, height) {
        WaveFormat(locale).height(height)
    }
    val typo = PixelTheme.typography
    val cell = LocalGlassBackdrop.current?.pixelSizePx ?: 2f
    Spacer(Modifier.height(CardGap))
    PixelLiquidGlassCard(cornerRadius = 30.dp, modifier = Modifier.fillMaxWidth().quietClickable(onOpen)) {
        PinnedCardColumn(
            header = { BentoHeader("wave", stringResource(R.string.card_wave_height)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(value, style = typo.metricValueLarge.copy(fontSize = 26.sp))
                Spacer(Modifier.weight(1f).padding(horizontal = 16.dp).height(28.dp).drawBehind {
                    // A repeating pixel crest, not a time series. Only its amplitude changes.
                    val amplitude = (height / 3f).coerceIn(0f, 1f) * size.height * 0.35f
                    val columns = (size.width / cell).toInt()
                    for (i in 0 until columns) {
                        val offset = kotlin.math.sin(i * cell / 36.dp.toPx() * 2 * Math.PI)
                        val y = kotlin.math.round((size.height * 0.5f + offset * amplitude) / cell).toFloat() * cell
                        drawRect(Color(0xFFA3EDFF), Offset(i * cell, y), Size(cell, cell))
                        drawRect(Color(0xFF38B9EC), Offset(i * cell, y + cell), Size(cell, cell))
                    }
                })
                Text(stringResource(R.string.time_now), style = typo.caption)
            }
        }
    }
}
