package com.moalfarras.moplayer.core

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.moalfarras.moplayer.data.repository.SyncMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

class LibraryRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val graph = AppGraph.get(applicationContext)
        PlaybackActivity.attach(applicationContext)
        if (PlaybackActivity.isLikelyActive()) return Result.success()
        val server = graph.iptvRepository.activeServer.first() ?: return Result.success()
        if (!graph.iptvRepository.needsLibraryRefresh(server)) return Result.success()

        return try {
            // Joins a refresh the app is already running instead of starting a second download.
            graph.iptvRepository.refreshServerFast(server, SyncMode.BACKGROUND).collect {}
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The repository records the failure and backs off (30 min .. 6 h); the periodic
            // request wakes up hourly, so WorkManager's own backoff is not needed on top.
            Result.success()
        }
    }
}
