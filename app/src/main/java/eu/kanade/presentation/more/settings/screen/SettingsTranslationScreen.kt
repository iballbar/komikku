package eu.kanade.presentation.more.settings.screen

import android.text.format.Formatter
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.translation.ConnectionCheck
import eu.kanade.tachiyomi.translation.ConnectionProblem
import eu.kanade.tachiyomi.translation.OcrServerStatus
import eu.kanade.tachiyomi.translation.PageTranslationController
import eu.kanade.tachiyomi.translation.TranslationCache
import eu.kanade.tachiyomi.translation.TranslationCacheUsage
import eu.kanade.tachiyomi.translation.TranslationPreferences
import eu.kanade.tachiyomi.translation.TranslationSecretStore
import eu.kanade.tachiyomi.translation.TtsServerClient
import eu.kanade.tachiyomi.translation.ttsServerBase
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.pluralStringResource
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
        val cache = remember { Injekt.get<TranslationCache>() }
        val context = LocalContext.current
        // KMK -->
        val speechRate by preferences.speechRate.collectAsState()
        val readingSpeed by preferences.readingSpeed.collectAsState()
        // KMK <--
        val ocrUrl by preferences.ocrServerUrl.collectAsState()
        val customPrompt by preferences.customPrompt.collectAsState()
        val status by controller.ocrStatus.collectAsState()
        val apiKeySet by secrets.apiKeySet.collectAsState()
        val ocrTokenSet by secrets.ocrTokenSet.collectAsState()
        val scope = rememberCoroutineScope()
        var test by remember { mutableStateOf<ConnectionTest>(ConnectionTest.Idle) }
        var cacheUsage by remember { mutableStateOf<TranslationCacheUsage?>(null) }
        LaunchedEffect(ocrUrl) { controller.refreshOcrStatus() }
        // KMK -->
        val ttsClient = remember { Injekt.get<TtsServerClient>() }
        val ttsUrl by preferences.ttsServerUrl.collectAsState()
        val ttsModel by preferences.ttsModel.collectAsState()
        val ttsTokenSet by secrets.ttsTokenSet.collectAsState()
        var ttsStatus by remember { mutableStateOf(OcrServerStatus.NotSet) }
        var ttsCheck by remember { mutableIntStateOf(0) }
        LaunchedEffect(ttsUrl, ttsCheck) {
            val base = ttsServerBase(ttsUrl)
            if (base.isEmpty()) {
                ttsStatus = OcrServerStatus.NotSet
            } else {
                ttsStatus = OcrServerStatus.Checking
                val ready = ttsClient.healthy(base, secrets.ttsToken(), force = ttsCheck > 0)
                ttsStatus = if (ready) OcrServerStatus.Ready else OcrServerStatus.Unreachable
            }
        }
        // KMK <--
        LaunchedEffect(Unit) { cacheUsage = withIOContext { cache.usage() } }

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
                    // KMK -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.readEnglish,
                        title = stringResource(KMR.strings.pref_translation_read_english),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.readRecognized,
                        title = stringResource(KMR.strings.pref_translation_read_recognized),
                        subtitle = stringResource(KMR.strings.pref_translation_read_recognized_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.textAwareScroll,
                        title = stringResource(KMR.strings.translation_text_aware_scroll),
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = speechRate,
                        valueRange = 5..20,
                        title = stringResource(KMR.strings.translation_speech_rate),
                        valueString = "${speechRate / 10f}×",
                        onValueChanged = { preferences.speechRate.set(it) },
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = readingSpeed,
                        valueRange = 5..40,
                        title = stringResource(KMR.strings.translation_reading_speed),
                        onValueChanged = { preferences.readingSpeed.set(it) },
                    ),
                    // KMK <--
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
                    // KMK -->
                    optionalTextPreference(
                        title = stringResource(KMR.strings.pref_translation_tts_url),
                        value = ttsUrl,
                        emptyLabel = stringResource(KMR.strings.pref_translation_tts_not_set),
                        dialogText = stringResource(KMR.strings.pref_translation_tts_url_summary),
                        onSave = { preferences.ttsServerUrl.set(it.trim()) },
                    ),
                    optionalTextPreference(
                        title = stringResource(KMR.strings.pref_translation_tts_model),
                        value = ttsModel,
                        emptyLabel = stringResource(KMR.strings.pref_translation_tts_model_not_set),
                        dialogText = stringResource(KMR.strings.pref_translation_tts_model_summary),
                        onSave = { preferences.ttsModel.set(it.trim()) },
                    ),
                    secretPreference(
                        title = stringResource(KMR.strings.pref_translation_tts_token),
                        subtitle = stringResource(
                            if (ttsTokenSet) {
                                KMR.strings.pref_translation_api_key_set
                            } else {
                                KMR.strings.pref_translation_api_key_missing
                            },
                        ),
                        dialogText = stringResource(KMR.strings.pref_translation_tts_token_dialog),
                        initial = { secrets.ttsToken() },
                        onSave = { value ->
                            runCatching { secrets.setTtsToken(value) }
                                .onSuccess { ttsCheck++ }
                                .onFailure { context.toast(KMR.strings.pref_translation_secret_failed) }
                                .isSuccess
                        },
                        password = true,
                    ),
                    Preference.PreferenceItem.InfoPreference(ttsStatusText(ttsStatus)),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_translation_tts_check),
                        enabled = ttsUrl.isNotBlank(),
                        onClick = { ttsCheck++ },
                    ),
                    // KMK <--
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_translation_check_connection),
                        subtitle = connectionTestText(test, ocrStatus = status.takeIf { ocrUrl.isNotBlank() }),
                        enabled = test != ConnectionTest.Running,
                        onClick = {
                            test = ConnectionTest.Running
                            scope.launch { test = ConnectionTest.Done(controller.checkConnection()) }
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(KMR.strings.pref_translation_clear_cache),
                        subtitle = cacheUsage?.let { usage ->
                            pluralStringResource(
                                KMR.plurals.pref_translation_cache_usage,
                                usage.chapters,
                                usage.chapters,
                                Formatter.formatFileSize(context, usage.bytes),
                            )
                        },
                        enabled = (cacheUsage?.chapters ?: 0) > 0,
                        onClick = {
                            scope.launch {
                                cacheUsage = withIOContext {
                                    cache.clear()
                                    cache.usage()
                                }
                            }
                        },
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

    // KMK -->
    @Composable
    private fun ttsStatusText(status: OcrServerStatus): String {
        val res = when (status) {
            OcrServerStatus.NotSet -> KMR.strings.pref_translation_tts_not_set
            OcrServerStatus.Checking -> KMR.strings.pref_translation_tts_checking
            OcrServerStatus.Ready -> KMR.strings.pref_translation_tts_ready
            OcrServerStatus.Unreachable -> KMR.strings.pref_translation_tts_unreachable
        }
        return stringResource(res)
    }
    // KMK <--

    @Composable
    private fun connectionTestText(test: ConnectionTest, ocrStatus: OcrServerStatus?): String {
        return when (test) {
            ConnectionTest.Idle -> stringResource(KMR.strings.pref_translation_check_connection_summary)
            ConnectionTest.Running -> stringResource(KMR.strings.pref_translation_check_running)
            is ConnectionTest.Done -> listOfNotNull(
                connectionCheckText(test.check),
                ocrStatus?.let { ocrStatusText(it) },
            ).joinToString("\n")
        }
    }

    @Composable
    private fun connectionCheckText(check: ConnectionCheck): String {
        val problem = when (check) {
            is ConnectionCheck.Works -> {
                val seconds = "%.1f".format(check.millis / 1000.0)
                return stringResource(KMR.strings.pref_translation_check_works, check.model, seconds)
            }
            is ConnectionCheck.Broken -> check.problem
        }
        return when (problem) {
            ConnectionProblem.InvalidUrl -> stringResource(KMR.strings.pref_translation_check_invalid_url)
            ConnectionProblem.MissingModel -> stringResource(KMR.strings.pref_translation_check_missing_model)
            ConnectionProblem.UnknownHost -> stringResource(KMR.strings.pref_translation_check_unknown_host)
            ConnectionProblem.CantConnect -> stringResource(KMR.strings.pref_translation_check_cant_connect)
            ConnectionProblem.TimedOut -> stringResource(KMR.strings.pref_translation_check_timed_out)
            ConnectionProblem.SecureConnectionFailed -> stringResource(KMR.strings.pref_translation_check_tls)
            is ConnectionProblem.Unreachable -> stringResource(
                KMR.strings.pref_translation_check_unreachable,
                problem.detail,
            )
            ConnectionProblem.NotChatApi -> stringResource(KMR.strings.pref_translation_check_not_api)
            ConnectionProblem.MissingKey -> stringResource(KMR.strings.pref_translation_check_missing_key)
            ConnectionProblem.RejectedKey -> stringResource(KMR.strings.pref_translation_check_rejected_key)
            is ConnectionProblem.UnknownModel -> stringResource(
                KMR.strings.pref_translation_check_unknown_model,
                problem.model,
            )
            is ConnectionProblem.NoVision -> stringResource(KMR.strings.pref_translation_check_no_vision, problem.model)
            is ConnectionProblem.ServerError -> stringResource(
                KMR.strings.pref_translation_check_server_error,
                problem.status,
                problem.detail,
            ).trim()
        }
    }
}

private sealed interface ConnectionTest {
    data object Idle : ConnectionTest
    data object Running : ConnectionTest
    data class Done(val check: ConnectionCheck) : ConnectionTest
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
