package eu.kanade.tachiyomi.translation

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Keeps the app in the foreground while [ChapterPreTranslator] has chapters queued, the way
 * DownloadJob keeps the downloader alive, and shows the chapter being translated. The work itself
 * runs in the pre-translator, so it goes on if the system stops this job.
 */
internal class ChapterTranslationJob(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val preTranslator: ChapterPreTranslator = Injekt.get()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification(running = null, state = null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
    }

    override suspend fun doWork(): Result {
        setForegroundSafely()
        combine(preTranslator.queue, preTranslator.states()) { queue, states -> queue to states }
            .takeWhile { (queue) -> queue.isNotEmpty() }
            .collect { (queue, states) ->
                val running = queue.values.firstOrNull { it.phase == PreTranslationPhase.Running }
                val state = running?.let { states[it.chapter.id] } as? ChapterTranslationState.Running
                applicationContext.notify(NOTIFICATION_ID, notification(running, state))
            }
        return Result.success()
    }

    private fun notification(running: PreTranslation?, state: ChapterTranslationState.Running?): Notification {
        val context = applicationContext
        return context.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(context.stringResource(KMR.strings.translation_notification_title))
            setContentText(running?.chapter?.name ?: context.stringResource(KMR.strings.chapter_translation_queued))
            setSmallIcon(R.drawable.ic_komikku)
            setOngoing(true)
            setOnlyAlertOnce(true)
            val total = state?.total ?: 0
            setProgress(total, state?.done ?: 0, total == 0)
        }.build()
    }

    companion object {
        private const val TAG = "ChapterTranslation"
        private const val NOTIFICATION_ID = -1801

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<ChapterTranslationJob>()
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
