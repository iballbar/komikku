package eu.kanade.tachiyomi.di

import android.app.Application
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.translation.ChapterPreTranslator
import eu.kanade.tachiyomi.translation.ChapterTranslationJob
import eu.kanade.tachiyomi.translation.DownloadedChapterImages
import eu.kanade.tachiyomi.translation.PageTranslationController
import eu.kanade.tachiyomi.translation.TranslationCache
import eu.kanade.tachiyomi.translation.TranslationPreferences
import eu.kanade.tachiyomi.translation.TranslationSecretStore
import eu.kanade.tachiyomi.translation.TtsServerClient
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get

class PreferenceModule(val app: Application) : InjektModule {

    override fun InjektRegistrar.registerInjectables() {
        addSingletonFactory<PreferenceStore> {
            AndroidPreferenceStore(app)
        }
        addSingletonFactory {
            NetworkPreferences(
                preferenceStore = get(),
            )
        }
        addSingletonFactory {
            SourcePreferences(get())
        }
        addSingletonFactory {
            SecurityPreferences(get())
        }
        addSingletonFactory {
            PrivacyPreferences(get())
        }
        addSingletonFactory {
            LibraryPreferences(get())
        }
        addSingletonFactory {
            UpdatesPreferences(get())
        }
        // KMK -->
        addSingletonFactory {
            HistoryPreferences(get())
        }
        // KMK <--
        addSingletonFactory {
            ReaderPreferences(get())
        }
        addSingletonFactory {
            TrackPreferences(get())
        }
        addSingletonFactory {
            DownloadPreferences(get())
        }
        addSingletonFactory {
            BackupPreferences(get())
        }
        addSingletonFactory {
            StoragePreferences(
                folderProvider = get<AndroidStorageFolderProvider>(),
                preferenceStore = get(),
            )
        }
        addSingletonFactory {
            UiPreferences(get())
        }
        addSingletonFactory {
            BasePreferences(app, get())
        }
        // AM (CONNECTIONS) -->
        addSingletonFactory { ConnectionsPreferences(get()) }
        // <-- AM (CONNECTIONS)

        addSingletonFactory {
            SyncPreferences(get())
        }
        // KMK -->
        addSingletonFactory { TranslationPreferences(get()) }
        addSingletonFactory { TranslationSecretStore(app) }
        addSingletonFactory {
            // Earlier builds kept page translations in cacheDir, where Android can purge them.
            launchIO { java.io.File(app.cacheDir, "kmk-page-translation").deleteRecursively() }
            TranslationCache(java.io.File(app.filesDir, "kmk-page-translation"))
        }
        addSingletonFactory {
            PageTranslationController(
                preferences = get(),
                secrets = get(),
                cache = get(),
            )
        }
        addSingletonFactory {
            ChapterPreTranslator(
                controller = get(),
                cache = get(),
                preferences = get(),
                images = DownloadedChapterImages(),
                onQueued = { ChapterTranslationJob.start(app) },
            )
        }
        addSingletonFactory { TtsServerClient(PageTranslationController.defaultClient()) }
        // KMK <--
    }
}
