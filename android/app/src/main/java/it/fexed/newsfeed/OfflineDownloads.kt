package it.fexed.newsfeed

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await

internal const val OFFLINE_WORK_TAG = "offline-article"
internal const val OFFLINE_ERROR_KEY = "error"
private const val ID_KEY = "id"
private const val GENERATION_KEY = "generation"

internal fun offlineWorkName(id: String, generation: String) = "offline-${offlineIdHash(id)}-$generation"

internal class OfflineDownloads(context: Context, private val saved: SavedItemsRepository) {
    private val work = WorkManager.getInstance(context)
    val workInfos = work.getWorkInfosByTagFlow(OFFLINE_WORK_TAG)

    suspend fun schedule(id: String, retry: Boolean = false) {
        val previous = saved.generation(id) ?: return
        val generation = if (retry) saved.generation(id, renew = true) ?: return else previous
        if (retry) cancel(id, previous)
        val name = offlineWorkName(id, generation)
        if (!retry) {
            if (saved.offlineFailure(id) != null) return
            try {
                if (saved.readOffline(id) != null) return
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.w("OfflineDownload", "Could not read offline copy", e)
                saved.recordOfflineFailure(id, generation, "Could not read the offline copy. Try downloading it again.")
                return
            }
            if (work.getWorkInfosForUniqueWork(name).await().any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING ||
                        it.state == WorkInfo.State.BLOCKED || it.state == WorkInfo.State.FAILED
                }) return
        }
        val request = OneTimeWorkRequestBuilder<OfflineDownloadWorker>()
            .setInputData(workDataOf(ID_KEY to id, GENERATION_KEY to generation))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(OFFLINE_WORK_TAG)
            .addTag(name)
            .build()
        work.enqueueUniqueWork(name, if (retry) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
            .result.await()
    }

    suspend fun cancel(id: String, generation: String) {
        work.cancelUniqueWork(offlineWorkName(id, generation)).result.await()
    }
}

class OfflineDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(ID_KEY) ?: return Result.failure(workDataOf(OFFLINE_ERROR_KEY to "Missing article ID."))
        val generation = inputData.getString(GENERATION_KEY)
            ?: return Result.failure(workDataOf(OFFLINE_ERROR_KEY to "Missing download generation."))
        val saved = SavedItemsRepository(applicationContext)
        return try {
            val item = saved.itemForGeneration(id, generation) ?: return Result.success()
            val article = ArticleTextRepository(applicationContext).loadOffline(item)
            currentCoroutineContext().ensureActive()
            saved.storeOffline(id, generation, article)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("OfflineDownload", "Could not download an offline article", e)
            val error = (e.message ?: "Could not download this article.").take(500)
            try {
                saved.recordOfflineFailure(id, generation, error)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (statusError: Exception) {
                android.util.Log.e("OfflineDownload", "Could not persist download failure", statusError)
                return Result.failure(workDataOf(OFFLINE_ERROR_KEY to "Could not save offline download status."))
            }
            Result.failure(workDataOf(OFFLINE_ERROR_KEY to error))
        }
    }
}

internal fun offlineWorkNameFor(info: WorkInfo): String? =
    info.tags.firstOrNull { it.startsWith("offline-") && it != OFFLINE_WORK_TAG }
