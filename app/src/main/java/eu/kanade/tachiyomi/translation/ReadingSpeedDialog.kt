package eu.kanade.tachiyomi.translation

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
internal fun ReadingSpeedDialog(preferences: TranslationPreferences, onDismiss: () -> Unit) {
    val rate by preferences.speechRate.collectAsState()
    val speed by preferences.readingSpeed.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(KMR.strings.translation_reading_controls)) },
        text = {
            Column {
                Text("${stringResource(KMR.strings.translation_speech_rate)}: ${rate / 10f}×")
                Slider(
                    value = rate.toFloat(),
                    onValueChange = { preferences.speechRate.set(it.toInt()) },
                    valueRange = 5f..20f,
                    steps = 14,
                )
                Text("${stringResource(KMR.strings.translation_reading_speed)}: $speed")
                Slider(
                    value = speed.toFloat(),
                    onValueChange = { preferences.readingSpeed.set(it.toInt()) },
                    valueRange = 5f..40f,
                    steps = 34,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_ok)) }
        },
    )
}
