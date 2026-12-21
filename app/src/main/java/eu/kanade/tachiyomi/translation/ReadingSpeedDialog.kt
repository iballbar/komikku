package eu.kanade.tachiyomi.translation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
internal fun ReadingSpeedDialog(
    preferences: TranslationPreferences,
    mangaId: Long?,
    onDismiss: () -> Unit,
) {
    val rate by preferences.speechRate.collectAsState()
    val speed by preferences.readingSpeed.collectAsState()
    // KMK -->
    val recognized by preferences.readRecognized.collectAsState()
    val directionPreference = remember(mangaId) {
        preferences.readingDirection(mangaId ?: 0L)
    }
    val directionStored by directionPreference.collectAsState()
    val direction = ReadingDirection.fromStored(directionStored)
    // KMK <--
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(KMR.strings.translation_reading_controls)) },
        text = {
            Column {
                // KMK -->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(recognized, role = Role.Switch) { preferences.readRecognized.set(it) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(KMR.strings.pref_translation_read_recognized),
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = recognized, onCheckedChange = null)
                }
                Text(stringResource(KMR.strings.pref_translation_reading_direction))
                Text(stringResource(KMR.strings.pref_translation_reading_direction_summary))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReadingDirection.entries.forEach { option ->
                        FilterChip(
                            selected = direction == option,
                            onClick = {
                                if (mangaId != null) preferences.readingDirection(mangaId).set(option.stored)
                            },
                            label = { Text(stringResource(option.label())) },
                        )
                    }
                }
                // KMK <--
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

private fun ReadingDirection.label() = when (this) {
    ReadingDirection.LeftToRight -> KMR.strings.pref_translation_reading_direction_ltr
    ReadingDirection.RightToLeft -> KMR.strings.pref_translation_reading_direction_rtl
}
