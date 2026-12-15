package eu.kanade.tachiyomi.translation

import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal fun CoroutineScope.watchPageTranslation(
    page: ReaderPage,
    boxesMatchImage: Boolean,
    apply: (TranslationOverlayState) -> Unit,
): Job {
    val controller = Injekt.get<PageTranslationController>()
    val preferences = Injekt.get<TranslationPreferences>()
    return launch {
        combine(
            controller.state(page),
            preferences.showOverlay.changes(),
            preferences.enabled.changes(),
        ) { translation, show, enabled ->
            translation.toOverlay(
                showText = show && enabled && boxesMatchImage,
                enabled = enabled,
                onRetry = { controller.retry(page) },
            )
        }.collect { apply(it) }
    }
}
