package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.util.Log
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveFolderMetadata
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.worker.DriveUploadWorker
import kotlinx.coroutines.CancellationException
import java.io.File
import java.security.MessageDigest

internal sealed interface DriveTokenResult {
    data class Token(val accessToken: String) : DriveTokenResult
    data class NeedsReconnect(val message: String) : DriveTokenResult
    data class RetryableError(val message: String) : DriveTokenResult
}

internal interface DriveUploadBackend {
    val isConnected: Boolean
    val accountEmail: String?
    val selectedFolderId: String
    val selectedFolderName: String
    var autoUploadOnComplete: Boolean
    val hasLegacyCredentials: Boolean

    suspend fun ensureAccessToken(): DriveTokenResult
    suspend fun reauthorizeAfter401(): DriveTokenResult
    suspend fun getFolderMetadata(accessToken: String, folderId: String): DriveFolderMetadata?
    suspend fun findUploadedFileByRevision(accessToken: String, folderId: String?, revisionKey: String): DriveUploadedFile?
    suspend fun uploadFile(
        accessToken: String,
        folderId: String?,
        fileName: String,
        mimeType: String,
        file: File,
        revisionKey: String,
    ): DriveUploadedFile
    suspend fun recreateAppFolder(): DriveFolder
    fun clearAuth()
    fun clearLegacyCredentials()
}

internal class GoogleDriveSettingsBackend(
    private val settings: GoogleDriveSettings,
    private val api: GoogleDriveApi = GoogleDriveApi(),
) : DriveUploadBackend {
    override val isConnected: Boolean get() = settings.isConnected
    override val accountEmail: String? get() = settings.accountEmail
    override val selectedFolderId: String get() = settings.selectedFolderId
    override val selectedFolderName: String get() = settings.selectedFolderName
    override var autoUploadOnComplete: Boolean
        get() = settings.autoUploadOnComplete
        set(value) {
            settings.autoUploadOnComplete = value
        }
    override val hasLegacyCredentials: Boolean get() = settings.hasLegacyCredentials

    override suspend fun ensureAccessToken(): DriveTokenResult {
        if (settings.authMode == DriveAuthMode.NATIVE_PLAY_SERVICES) return authorizeNative()
        val token = settings.validAccessToken()?.takeIf { it.isNotBlank() }
            ?: return DriveTokenResult.NeedsReconnect("Reconectar para enviar")
        return DriveTokenResult.Token(token)
    }

    override suspend fun reauthorizeAfter401(): DriveTokenResult {
        if (settings.authMode != DriveAuthMode.NATIVE_PLAY_SERVICES) {
            settings.clearAuth()
            return DriveTokenResult.NeedsReconnect("Reconectar para enviar")
        }
        settings.discardRejectedNativeToken()
        return authorizeNative()
    }

    private suspend fun authorizeNative(): DriveTokenResult = when (val result = settings.authorizeNative()) {
        is NativeDriveAuthResult.Authorized -> {
            settings.nativeAccessToken = result.accessToken
            DriveTokenResult.Token(result.accessToken)
        }
        is NativeDriveAuthResult.ResolutionRequired -> DriveTokenResult.NeedsReconnect("Reconectar para enviar")
        NativeDriveAuthResult.Cancelled -> DriveTokenResult.NeedsReconnect("Reconectar para enviar")
        is NativeDriveAuthResult.PlayServicesUnavailable -> DriveTokenResult.NeedsReconnect(result.message)
        is NativeDriveAuthResult.ConfigurationError -> DriveTokenResult.NeedsReconnect(result.message)
        is NativeDriveAuthResult.Failed -> DriveTokenResult.RetryableError(result.message)
    }

    override suspend fun getFolderMetadata(accessToken: String, folderId: String): DriveFolderMetadata? = api.getFolderMetadata(accessToken, folderId)

    override suspend fun findUploadedFileByRevision(
        accessToken: String,
        folderId: String?,
        revisionKey: String,
    ): DriveUploadedFile? = api.findUploadedFileByRevision(accessToken, folderId, revisionKey)

    override suspend fun uploadFile(
        accessToken: String,
        folderId: String?,
        fileName: String,
        mimeType: String,
        file: File,
        revisionKey: String,
    ): DriveUploadedFile = api.uploadFile(
        accessToken = accessToken,
        folderId = folderId,
        fileName = fileName,
        mimeType = mimeType,
        file = file,
        revisionKey = revisionKey,
    )

    override suspend fun recreateAppFolder(): DriveFolder = settings.recreateAppFolder()

    override fun clearAuth() = settings.clearAuth()

    override fun clearLegacyCredentials() = settings.clearLegacyCredentials()
}

internal enum class DriveProcessOutcome {
    DONE,
    RETRY,
}

internal data class DriveTaskRunOutcome(
    val taskId: Long,
    val bookTitle: String,
    val fileName: String,
    val status: String,
    val lastError: String?,
)

internal data class DriveProcessReport(
    val outcome: DriveProcessOutcome,
    val completed: List<DriveTaskRunOutcome> = emptyList(),
    val needsReconnect: List<DriveTaskRunOutcome> = emptyList(),
    val folderInaccessible: List<DriveTaskRunOutcome> = emptyList(),
    val failedPermanent: List<DriveTaskRunOutcome> = emptyList(),
    val retriesExhausted: List<DriveTaskRunOutcome> = emptyList(),
) {
    val attentionItems: List<DriveTaskRunOutcome>
        get() = needsReconnect + folderInaccessible + failedPermanent + retriesExhausted
}

class DriveUploadCoordinator internal constructor(
    private val driveUploads: DriveUploadDao,
    private val findBook: suspend (Long) -> Book?,
    private val findJob: suspend (Long) -> TranslationJob?,
    private val findChunks: suspend (Long) -> List<TranslationChunk>,
    private val backend: DriveUploadBackend,
    private val exportsDir: File,
    private val scheduleWorker: (newTask: Boolean) -> Unit,
    private val cancelWorker: () -> Unit,
    private val isWorkerRunning: suspend () -> Boolean = { false },
    private val clearAttentionNotification: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context,
        db: AppDatabase = AppDatabase.get(context.applicationContext),
        settings: GoogleDriveSettings = GoogleDriveSettings(context.applicationContext),
    ) : this(
        driveUploads = db.driveUploads(),
        findBook = db.books()::byId,
        findJob = db.translations()::jobById,
        findChunks = db.translations()::chunksForJob,
        backend = GoogleDriveSettingsBackend(settings),
        exportsDir = ExportCacheDirs.driveUploads(context.applicationContext.cacheDir),
        scheduleWorker = { newTask -> DriveUploadWorker.enqueue(context.applicationContext, newTask) },
        cancelWorker = { DriveUploadWorker.cancel(context.applicationContext) },
        isWorkerRunning = { DriveUploadWorker.isRunning(context.applicationContext) },
        clearAttentionNotification = { DriveUploadWorker.clearAttentionNotification(context.applicationContext) },
    )

    suspend fun enqueueUploadForCompletedJob(jobId: Long): Boolean {
        if (!backend.autoUploadOnComplete || !backend.isConnected) return false
        val accountEmail = backend.accountEmail ?: return false
        val job = findJob(jobId) ?: return false
        val book = findBook(job.bookId) ?: return false
        val chunks = findChunks(job.id)
        val revisionKey = computeOutputRevisionKey(job, chunks)
        val safeTitle = EpubExportPipeline.sanitizeTitle(book.title)
        val fileName = EpubExportPipeline.epubFileName(safeTitle, EpubExportMode.MONOLINGUAL)
        val timestamp = now()

        val insertedId = driveUploads.insertOrIgnore(
            DriveUploadTask(
                jobId = job.id,
                bookId = book.id,
                bookTitle = book.title,
                fileName = fileName,
                outputRevisionKey = revisionKey,
                accountEmail = accountEmail,
                targetFolderId = backend.selectedFolderId,
                targetFolderName = backend.selectedFolderName,
                status = DriveUploadStatus.PENDING,
                attemptCount = 0,
                createdAt = timestamp,
                updatedAt = timestamp,
            ),
        )
        scheduleWorker(insertedId > 0L)
        return insertedId > 0L
    }

    internal suspend fun processPendingUploads(): DriveProcessOutcome = processPendingUploadsWithReport().outcome

    internal suspend fun processPendingUploadsWithReport(): DriveProcessReport {
        if (!backend.isConnected) return DriveProcessReport(DriveProcessOutcome.DONE)
        val accountEmail = backend.accountEmail ?: return DriveProcessReport(DriveProcessOutcome.DONE)
        // The worker is unique, so an UPLOADING row here was left by a run that was killed or stopped.
        driveUploads.resetStaleUploading(now())
        val tasks = driveUploads.pendingForAccount(accountEmail)
        if (tasks.isEmpty()) return DriveProcessReport(DriveProcessOutcome.DONE)

        var shouldRetry = false
        val completed = mutableListOf<DriveTaskRunOutcome>()
        val needsReconnect = mutableListOf<DriveTaskRunOutcome>()
        val folderInaccessible = mutableListOf<DriveTaskRunOutcome>()
        val failedPermanent = mutableListOf<DriveTaskRunOutcome>()
        val retriesExhausted = mutableListOf<DriveTaskRunOutcome>()
        for (task in tasks) {
            val outcome = processSingleTask(task)
            if (outcome == DriveProcessOutcome.RETRY) {
                shouldRetry = true
            }
            val updated = driveUploads.byId(task.id) ?: continue
            val item = DriveTaskRunOutcome(
                taskId = updated.id,
                bookTitle = updated.bookTitle,
                fileName = updated.fileName,
                status = updated.status,
                lastError = updated.lastError,
            )
            when (updated.status) {
                DriveUploadStatus.COMPLETED -> completed += item
                DriveUploadStatus.NEEDS_RECONNECT -> needsReconnect += item
                DriveUploadStatus.FOLDER_INACCESSIBLE -> folderInaccessible += item
                DriveUploadStatus.FAILED_PERMANENT -> failedPermanent += item
                DriveUploadStatus.FAILED_RETRYABLE -> retriesExhausted += item
            }
        }
        return DriveProcessReport(
            outcome = if (shouldRetry) DriveProcessOutcome.RETRY else DriveProcessOutcome.DONE,
            completed = completed,
            needsReconnect = needsReconnect,
            folderInaccessible = folderInaccessible,
            failedPermanent = failedPermanent,
            retriesExhausted = retriesExhausted,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun processSingleTask(task: DriveUploadTask): DriveProcessOutcome {
        if (driveUploads.claimForUpload(task.id, now()) == 0) return DriveProcessOutcome.DONE

        val token = when (val tokenResult = backend.ensureAccessToken()) {
            is DriveTokenResult.Token -> tokenResult.accessToken
            is DriveTokenResult.NeedsReconnect -> {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.NEEDS_RECONNECT,
                    attemptCount = task.attemptCount,
                    lastError = tokenResult.message,
                    updatedAt = now(),
                )
                return DriveProcessOutcome.DONE
            }
            is DriveTokenResult.RetryableError -> {
                return handleRetryableFailure(task, tokenResult.message)
            }
        }

        val folderId = task.targetFolderId.takeIf { it.isNotBlank() && it != "root" }
        return try {
            executeUploadWithToken(task, token, folderId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderError) {
            if (e.status == 401) {
                when (val reauth = backend.reauthorizeAfter401()) {
                    is DriveTokenResult.Token -> {
                        try {
                            executeUploadWithToken(task, reauth.accessToken, folderId)
                        } catch (retryCe: CancellationException) {
                            throw retryCe
                        } catch (retryErr: ProviderError) {
                            handleProviderError(task, retryErr)
                        } catch (retryEx: Exception) {
                            handleRetryableFailure(task, retryEx.message ?: "Falha no envio ao Drive")
                        }
                    }
                    is DriveTokenResult.NeedsReconnect -> {
                        driveUploads.markStatus(
                            id = task.id,
                            status = DriveUploadStatus.NEEDS_RECONNECT,
                            attemptCount = task.attemptCount,
                            lastError = reauth.message,
                            updatedAt = now(),
                        )
                        DriveProcessOutcome.DONE
                    }
                    is DriveTokenResult.RetryableError -> handleRetryableFailure(task, reauth.message)
                }
            } else {
                handleProviderError(task, e)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erro inesperado no envio ao Drive: ${e.message}")
            handleRetryableFailure(task, e.message ?: "Erro inesperado no envio ao Drive")
        }
    }

    private suspend fun executeUploadWithToken(
        task: DriveUploadTask,
        accessToken: String,
        folderId: String?,
    ): DriveProcessOutcome {
        if (folderId != null) {
            val meta = backend.getFolderMetadata(accessToken, folderId)
            if (meta == null || meta.trashed) {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.FOLDER_INACCESSIBLE,
                    attemptCount = task.attemptCount,
                    lastError = "Pasta \"${task.targetFolderName}\" inacessível no Google Drive.",
                    updatedAt = now(),
                )
                return DriveProcessOutcome.DONE
            }
        }

        val existing = backend.findUploadedFileByRevision(accessToken, folderId, task.outputRevisionKey)
        if (existing != null) {
            driveUploads.markCompleted(task.id, existing.id, now())
            return DriveProcessOutcome.DONE
        }

        val book = findBook(task.bookId)
        val originalFile = book?.privatePath?.let(::File)
        if (book == null || originalFile == null || !originalFile.exists()) {
            driveUploads.markStatus(
                id = task.id,
                status = DriveUploadStatus.FAILED_PERMANENT,
                attemptCount = task.attemptCount,
                lastError = "Arquivo original do livro não encontrado no aparelho.",
                updatedAt = now(),
            )
            return DriveProcessOutcome.DONE
        }

        val chunks = findChunks(task.jobId)
        val tempFileName = "tmp_drive_${task.jobId}_${task.id}_${now()}.epub"
        val uploaded = EpubExportPipeline.withTempExport(
            originalFile = originalFile,
            exportsDir = exportsDir,
            tempFileName = tempFileName,
            chunks = chunks,
            mode = EpubExportMode.MONOLINGUAL,
        ) { tempOut, _ ->
            backend.uploadFile(
                accessToken = accessToken,
                folderId = folderId,
                fileName = task.fileName,
                mimeType = "application/epub+zip",
                file = tempOut,
                revisionKey = task.outputRevisionKey,
            )
        }
        driveUploads.markCompleted(task.id, uploaded.id, now())
        return DriveProcessOutcome.DONE
    }

    private suspend fun handleProviderError(task: DriveUploadTask, error: ProviderError): DriveProcessOutcome {
        val status = error.status
        return when {
            status == 401 -> {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.NEEDS_RECONNECT,
                    attemptCount = task.attemptCount,
                    lastError = "Reconectar para enviar",
                    updatedAt = now(),
                )
                DriveProcessOutcome.DONE
            }
            status == 403 && error.kind != ErrorKind.RATE_LIMIT -> {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.NEEDS_RECONNECT,
                    attemptCount = task.attemptCount,
                    lastError = "Permissão do Google Drive negada. Reconectar para enviar.",
                    updatedAt = now(),
                )
                DriveProcessOutcome.DONE
            }
            status == 404 -> {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.FOLDER_INACCESSIBLE,
                    attemptCount = task.attemptCount,
                    lastError = "Pasta \"${task.targetFolderName}\" inacessível no Google Drive.",
                    updatedAt = now(),
                )
                DriveProcessOutcome.DONE
            }
            status == 429 ||
                (status != null && status >= 500) ||
                error.kind == ErrorKind.RATE_LIMIT ||
                error.kind == ErrorKind.SERVER ||
                error.kind == ErrorKind.NETWORK -> {
                handleRetryableFailure(task, error.userMessage)
            }
            else -> {
                driveUploads.markStatus(
                    id = task.id,
                    status = DriveUploadStatus.FAILED_PERMANENT,
                    attemptCount = task.attemptCount + 1,
                    lastError = error.userMessage,
                    updatedAt = now(),
                )
                DriveProcessOutcome.DONE
            }
        }
    }

    private suspend fun handleRetryableFailure(task: DriveUploadTask, message: String): DriveProcessOutcome {
        val nextAttempt = task.attemptCount + 1
        return if (nextAttempt >= MAX_RETRY_ATTEMPTS) {
            driveUploads.markStatus(
                id = task.id,
                status = DriveUploadStatus.FAILED_RETRYABLE,
                attemptCount = nextAttempt,
                lastError = message,
                updatedAt = now(),
            )
            DriveProcessOutcome.DONE
        } else {
            driveUploads.markStatus(
                id = task.id,
                status = DriveUploadStatus.PENDING,
                attemptCount = nextAttempt,
                lastError = message,
                updatedAt = now(),
            )
            DriveProcessOutcome.RETRY
        }
    }

    suspend fun reconcilePendingUploads() {
        if (!isWorkerRunning()) {
            driveUploads.resetStaleUploading(now())
        }
        if (!backend.isConnected) return
        val email = backend.accountEmail ?: return
        if (driveUploads.pendingForAccount(email).isNotEmpty()) {
            scheduleWorker(false)
        }
    }

    suspend fun requeueAndSchedulePending() {
        val email = backend.accountEmail ?: return
        driveUploads.requeueRecoverableForAccount(email, now())
        clearAttentionNotification()
        if (driveUploads.pendingForAccount(email).isNotEmpty()) {
            scheduleWorker(true)
        }
    }

    suspend fun recreateFolderAndResume(): DriveFolder {
        val email = backend.accountEmail
            ?: throw ProviderError(401, "Google Drive não conectado", ErrorKind.SIGNED_OUT)
        val folder = backend.recreateAppFolder()
        driveUploads.updateFolderForAccount(email, folder.id, folder.name, now())
        clearAttentionNotification()
        if (driveUploads.pendingForAccount(email).isNotEmpty()) {
            scheduleWorker(true)
        }
        return folder
    }

    /** Fails instead of requeuing when the connected account could never process the task. */
    suspend fun retryTask(taskId: Long): Boolean {
        val task = driveUploads.byId(taskId) ?: return false
        check(backend.isConnected && backend.accountEmail != null) {
            "O Google Drive está desconectado. Conecte a conta em Ajustes."
        }
        check(backend.accountEmail == task.accountEmail) {
            "Este envio é da conta ${task.accountEmail}. Conecte essa conta em Ajustes."
        }
        val updated = driveUploads.requeueTask(taskId, now()) > 0
        if (updated) {
            clearAttentionNotification()
            scheduleWorker(true)
        }
        return updated
    }

    suspend fun dismissTask(taskId: Long): Boolean {
        val dismissed = driveUploads.dismissTask(taskId, now()) > 0
        if (dismissed) clearAttentionNotification()
        return dismissed
    }

    suspend fun disconnectAndCancelPending() {
        val email = backend.accountEmail
        if (email != null) {
            driveUploads.cancelPendingForAccount(email, now())
        }
        backend.clearAuth()
        cancelWorker()
        clearAttentionNotification()
    }

    companion object {
        private const val TAG = "DriveUploadCoordinator"
        const val MAX_RETRY_ATTEMPTS = 3

        suspend fun reconcilePendingUploads(context: Context) {
            DriveUploadCoordinator(context.applicationContext).reconcilePendingUploads()
        }

        internal fun computeOutputRevisionKey(
            job: TranslationJob,
            chunks: List<TranslationChunk>,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("${job.id}:${job.bookId}:${job.updatedAt}:${job.blockDone}:${chunks.size}".toByteArray(Charsets.UTF_8))
            chunks.sortedBy { it.chunkIndex }.forEach { chunk ->
                digest.update("|${chunk.id}:${chunk.chunkIndex}:${chunk.updatedAt}:${chunk.status}".toByteArray(Charsets.UTF_8))
            }
            return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}
