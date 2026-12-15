package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.translation.OcrServerStatus
import eu.kanade.tachiyomi.translation.PageTranslationController
import eu.kanade.tachiyomi.translation.TranslationPreferences
import eu.kanade.tachiyomi.translation.TranslationSecretStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsTranslationScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = KMR.strings.pref_category_translation

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<TranslationPreferences>() }
        val secrets = remember { Injekt.get<TranslationSecretStore>() }
        val controller = remember { Injekt.get<PageTranslationController>() }
        val context = LocalContext.current
        val ocrUrl by preferences.ocrServerUrl.collectAsState()
        val customPrompt by preferences.customPrompt.collectAsState()
        val status by controller.ocrStatus.collectAsState()
        val apiKeySet by secrets.apiKeySet.collectAsState()
        val ocrTokenSet by secrets.ocrTokenSet.collectAsState()
        LaunchedEffect(ocrUrl) { controller.refreshOcrStatus() }

        return listOf(
            Preference.PreferenceItem.InfoPreference(stringResource(KMR.strings.pref_translation_info)),
            Preference.PreferenceGroup(
                title = stringResource(KMR.strings.pref_category_translation),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.enabled,
                        title = stringResource(KMR.strings.pref_translation_enabled),
                        subtitle = stringResource(KMR.strings.pref_translation_enabled_summary),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.baseUrl,
                        title = stringResource(KMR.strings.pref_translation_base_url),
                        subtitle = "%s",
                    ),
                    secretPreference(
                        title = stringResource(KMR.strings.pref_translation_api_key),
                        subtitle = stringResource(
                            if (apiKeySet) {
                                KMR.strings.pref_translation_api_key_set
                            } else {
                                KMR.strings.pref_translation_api_key_missing
                            },
                        ),
                        dialogText = stringResource(KMR.strings.pref_translation_api_key_dialog),
                        initial = { secrets.apiKey() },
                        onSave = { value ->
                            runCatching { secrets.setApiKey(value) }
                                .onFailure { context.toast(KMR.strings.pref_translation_secret_failed) }
                                .isSuccess
                        },
                        password = true,
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.model,
                        title = stringResource(KMR.strings.pref_translation_model),
                        subtitle = "%s",
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = preferences.targetLanguage,
                        title = stringResource(KMR.strings.pref_translation_language),
                        subtitle = "%s",
                    ),
                    optionalTextPreference(
                        title = stringResource(KMR.strings.pref_translation_custom_prompt),
                        value = customPrompt,
                        emptyLabel = stringResource(KMR.strings.pref_translation_custom_prompt_empty),
                        dialogText = stringResource(KMR.strings.pref_translation_custom_prompt_summary),
                        singleLine = false,
                        onSave = { preferences.customPrompt.set(it.trim()) },
                    ),
                    optionalTextPreference(
                        title = stringResource(KMR.strings.pref_translation_ocr_url),
                        value = ocrUrl,
                        emptyLabel = stringResource(KMR.strings.pref_translation_ocr_not_set),
                        dialogText = stringResource(KMR.strings.pref_translation_ocr_url_summary),
                        onSave = { preferences.ocrServerUrl.set(it.trim()) },
                    ),
                    secretPreference(
                        title = stringResource(KMR.strings.pref_translation_ocr_token),
                        subtitle = stringResource(
                            if (ocrTokenSet) {
                                KMR.strings.pref_translation_api_key_set
                            } else {
                                KMR.strings.pref_translation_api_key_missing
                            },
                        ),
                        dialogText = stringResource(KMR.strings.pref_translation_ocr_token_dialog),
                        initial = { secrets.ocrToken() },
                        onSave = { value ->
                            runCatching { secrets.setOcrToken(value) }
                                .onFailure { context.toast(KMR.strings.pref_translation_secret_failed) }
                                .isSuccess
                        },
                        password = true,
                    ),
                    Preference.PreferenceItem.InfoPreference(ocrStatusText(status)),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_translation_ocr_check),
                        enabled = ocrUrl.isNotBlank(),
                        onClick = { controller.refreshOcrStatus() },
                    ),
                ),
            ),
        )
    }

    @Composable
    private fun ocrStatusText(status: OcrServerStatus): String {
        val res = when (status) {
            OcrServerStatus.NotSet -> KMR.strings.pref_translation_ocr_not_set
            OcrServerStatus.Checking -> KMR.strings.pref_translation_ocr_checking
            OcrServerStatus.Ready -> KMR.strings.pref_translation_ocr_ready
            OcrServerStatus.Unreachable -> KMR.strings.pref_translation_ocr_unreachable
        }
        return stringResource(res)
    }
}

@Composable
private fun secretPreference(
    title: String,
    subtitle: String,
    dialogText: String,
    initial: () -> String,
    onSave: (String) -> Boolean,
    password: Boolean,
): Preference.PreferenceItem.TextPreference {
    var open by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf("") }
    if (open) {
        ValueDialog(
            title = title,
            body = dialogText,
            value = value,
            password = password,
            singleLine = true,
            allowEmpty = true,
            onDismiss = { open = false },
            onConfirm = { next ->
                if (onSave(next)) open = false
            },
        )
    }
    return Preference.PreferenceItem.TextPreference(
        title = title,
        subtitle = subtitle,
        onClick = {
            value = initial()
            open = true
        },
    )
}

@Composable
private fun optionalTextPreference(
    title: String,
    value: String,
    emptyLabel: String,
    dialogText: String,
    singleLine: Boolean = true,
    onSave: (String) -> Unit,
): Preference.PreferenceItem.TextPreference {
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(value) }
    if (open) {
        ValueDialog(
            title = title,
            body = dialogText,
            value = draft,
            password = false,
            singleLine = singleLine,
            allowEmpty = true,
            onDismiss = { open = false },
            onConfirm = { next ->
                onSave(next)
                open = false
            },
        )
    }
    val shown = value.ifBlank { emptyLabel }.let { text ->
        if (text.length > 80) text.take(80) + "…" else text
    }
    return Preference.PreferenceItem.TextPreference(
        title = title,
        subtitle = shown,
        onClick = {
            draft = value
            open = true
        },
    )
}

@Composable
private fun ValueDialog(
    title: String,
    body: String,
    value: String,
    password: Boolean,
    singleLine: Boolean,
    allowEmpty: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                supportingText = { Text(body) },
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
                ),
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 4,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = allowEmpty || text.isNotBlank(),
                onClick = { onConfirm(text) },
            ) {
                Text(stringResource(tachiyomi.i18n.MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(tachiyomi.i18n.MR.strings.action_cancel))
            }
        },
    )
}
