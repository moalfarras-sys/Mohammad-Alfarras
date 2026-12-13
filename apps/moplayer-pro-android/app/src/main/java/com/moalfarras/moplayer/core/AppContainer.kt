package com.moalfarras.moplayer.core

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.moalfarras.moplayer.data.db.MoPlayerDatabase
import com.moalfarras.moplayer.data.network.NetworkModule
import com.moalfarras.moplayer.data.parser.M3uParser
import com.moalfarras.moplayer.data.repository.AppSettingsRepository
import com.moalfarras.moplayer.data.repository.AppRemoteConfigService
import com.moalfarras.moplayer.data.repository.IptvRepository
import com.moalfarras.moplayer.data.repository.WidgetRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val database = MoPlayerDatabase.get(appContext)

    /** Process-lifetime scope for writes that must outlive a screen (debounced navigation state). */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsRepository = AppSettingsRepository(appContext, applicationScope)

    init {
        // The codec/display probe takes tens to hundreds of ms on old boxes; start it before the
        // first frame asks for the performance policy.
        Adaptive.prewarmPerformanceInfo(appContext)
        applicationScope.launch { settingsRepository.restoreEndpointOverrides() }
        scheduleEpgRefresh(appContext)
        scheduleLibraryRefresh(appContext)
    }

    val remoteConfigService = AppRemoteConfigService()

    /** In-app updates: app-scoped so a download survives leaving Settings. */
    val updateManager: UpdateManager by lazy { UpdateManager(appContext, remoteConfigService) }
    val iptvRepository = IptvRepository(
        database = database,
        playlistService = NetworkModule.playlistService,
        xtreamFactory = NetworkModule::xtream,
        supabaseService = NetworkModule.supabaseService,
        webApiService = NetworkModule.webApiService,
        parser = M3uParser(),
    )
    val widgetRepository = WidgetRepository(
        webWeatherService = NetworkModule.webWeatherService,
        freeWeatherService = NetworkModule.freeWeatherService,
        sportsDbService = NetworkModule.sportsDbService,
        webFootballService = NetworkModule.webFootballService,
    )
}

object AppGraph {
    @Volatile private var container: AppContainer? = null

    fun get(context: Context): AppContainer =
        container ?: synchronized(this) {
            container ?: AppContainer(context).also { container = it }
        }
}

private fun scheduleEpgRefresh(context: Context) {
    val request = PeriodicWorkRequestBuilder<EpgRefreshWorker>(1, TimeUnit.HOURS, 20, TimeUnit.MINUTES)
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build(),
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
        .build()

    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "epg-refresh",
        ExistingPeriodicWorkPolicy.KEEP,
        request,
    )
}

private fun scheduleLibraryRefresh(context: Context) {
    val request = PeriodicWorkRequestBuilder<LibraryRefreshWorker>(1, TimeUnit.HOURS, 25, TimeUnit.MINUTES)
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build(),
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
        .build()

    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "library-refresh",
        ExistingPeriodicWorkPolicy.KEEP,
        request,
    )
}
