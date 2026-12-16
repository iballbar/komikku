package eu.kanade.presentation.manga.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.translation.ChapterTranslationState
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.IconButtonTokens
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.stringResource

/**
 * A small translate icon beside the download indicator: a ring while the chapter waits or
 * translates, the page count while it is partly done, and the icon alone once every page is
 * translated under the current settings. With [onClick], a chapter with nothing translated shows
 * a faded icon, and tapping starts or stops its translation.
 */
@Composable
fun ChapterTranslationIndicator(
    state: ChapterTranslationState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val (done, total) = when (state) {
        ChapterTranslationState.None -> if (onClick == null) return else 0 to 0
        is ChapterTranslationState.Running -> state.done to state.total
        is ChapterTranslationState.Partial -> state.done to state.total
        ChapterTranslationState.Queued, ChapterTranslationState.Translated -> 0 to 0
    }
    val description = when (state) {
        ChapterTranslationState.Translated -> stringResource(KMR.strings.chapter_translated)
        ChapterTranslationState.Queued -> stringResource(KMR.strings.chapter_translation_queued)
        ChapterTranslationState.None -> stringResource(KMR.strings.action_translate_chapters)
        else -> stringResource(KMR.strings.chapter_translation_progress, done, total)
    }
    val clickLabel = if (state.canStop()) {
        stringResource(KMR.strings.action_stop_translating)
    } else {
        stringResource(KMR.strings.action_translate_chapters)
    }
    val color = MaterialTheme.colorScheme.primary
    Row(
        modifier = modifier
            .then(
                if (onClick != null) {
                    Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .height(IconButtonTokens.StateLayerSize)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (total > 0 && state !is ChapterTranslationState.Translated) {
            Text(
                text = "$done/$total",
                style = MaterialTheme.typography.labelSmall,
                color = LocalContentColor.current.copy(alpha = SECONDARY_ALPHA),
                modifier = Modifier.padding(end = 2.dp),
            )
        }
        Box(modifier = Modifier.size(IndicatorSize), contentAlignment = Alignment.Center) {
            val ring = Modifier
                .size(IndicatorSize)
                .padding(2.dp)
            when {
                state is ChapterTranslationState.Running && total > 0 -> {
                    val progress by animateFloatAsState(
                        targetValue = done.toFloat() / total,
                        animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
                        label = "translation",
                    )
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = ring,
                        color = color,
                        strokeWidth = 2.dp,
                        trackColor = color.copy(alpha = 0.2f),
                        strokeCap = StrokeCap.Butt,
                        gapSize = 0.dp,
                    )
                }
                state is ChapterTranslationState.Running || state is ChapterTranslationState.Queued -> {
                    CircularProgressIndicator(
                        modifier = ring,
                        color = color,
                        strokeWidth = 2.dp,
                        trackColor = Color.Transparent,
                        strokeCap = StrokeCap.Butt,
                    )
                }
            }
            val inRing = state is ChapterTranslationState.Running || state is ChapterTranslationState.Queued
            Icon(
                imageVector = Icons.Outlined.Translate,
                contentDescription = null,
                modifier = Modifier.size(if (inRing) 14.dp else 20.dp),
                tint = when (state) {
                    ChapterTranslationState.None -> LocalContentColor.current.copy(alpha = SECONDARY_ALPHA)
                    is ChapterTranslationState.Partial -> color.copy(alpha = SECONDARY_ALPHA)
                    else -> color
                },
            )
        }
    }
}
