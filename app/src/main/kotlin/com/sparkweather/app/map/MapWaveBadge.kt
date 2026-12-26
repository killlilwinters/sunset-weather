package com.sparkweather.app.map

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sparkweather.app.R
import com.sparkweather.app.detail.WaveFormat
import com.sparkweather.app.detail.pixelBackground
import com.sparkweather.app.rememberAppStrings
import com.sparkweather.app.rememberEpochMinute
import com.sparkweather.core.designsystem.PixelTheme
import com.sparkweather.core.designsystem.PixelTinyIcon
import com.sparkweather.core.model.WeatherSnapshot

/** Same cached marine hour as the forecast sheet. Map playback supplies its own clock. */
@Composable
internal fun currentWaveLabel(snapshot: WeatherSnapshot?): String? {
    val waves = snapshot?.waves?.takeIf { it.metres.isNotEmpty() } ?: return null
    val minute by rememberEpochMinute()
    return waveLabel(waves.heightAt(minute * 60L))
}

@Composable
internal fun waveLabel(height: Float?): String? {
    if (height == null) return null
    val locale = rememberAppStrings().locale
    val format = remember(locale) { WaveFormat(locale) }
    return remember(format, height) { format.height(height) }
}

@Composable
internal fun String.withWaveReading(wave: String?): String {
    if (wave == null) return this
    val reading = stringResource(R.string.sentence_after_sentence, stringResource(R.string.card_wave_height), wave)
    return stringResource(R.string.sentence_after_sentence, this, reading)
}

@Composable
internal fun MapWaveBadge(value: String, modifier: Modifier = Modifier) {
    Row(
        modifier.pixelBackground(Color(0xE0102E45), 9.dp).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PixelTinyIcon(type = "wave", modifier = Modifier.size(15.dp))
        Text(value, modifier = Modifier.padding(start = 4.dp), style = PixelTheme.typography.caption.copy(color = Color.White), maxLines = 1)
    }
}
