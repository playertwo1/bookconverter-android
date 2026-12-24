package io.github.playertwo1.bookconverter.ui.library

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import io.github.playertwo1.bookconverter.data.ScannedPageStatus

enum class ScannedPdfStep {
    SELECT_PDF,
    CONFIGURE,
    TRANSCRIBING,
    REVIEW,
    EXPORTED,
}

enum class ScannedTranscriptionPhase {
    RENDERING,
    TRANSCRIBING,
}

@Immutable
sealed interface ScannedPreviewState {
    data object Idle : ScannedPreviewState
    data class Loading(val pageNumber: Int) : ScannedPreviewState
    data class Ready(val pageNumber: Int, val bitmap: Bitmap) : ScannedPreviewState
    data class Failed(val pageNumber: Int, val message: String) : ScannedPreviewState
}

@Immutable
data class ScannedPageUi(
    val pageNumber: Int,
    val stableId: String,
    val selected: Boolean = true,
    val status: ScannedPageStatus = ScannedPageStatus.PENDING,
    val text: String = "",
    val unreadableMarker: String = "",
    val error: String? = null,
)

@Immutable
sealed interface ScannedPdfModelsState {
    data object Disconnected : ScannedPdfModelsState
    data object Loading : ScannedPdfModelsState
    data class Ready(val models: List<String>) : ScannedPdfModelsState
    data class Failed(val message: String) : ScannedPdfModelsState
}

@Immutable
data class ScannedPdfUiState(
    val step: ScannedPdfStep = ScannedPdfStep.SELECT_PDF,
    val isBusy: Boolean = false,
    val statusText: String? = null,
    val errorMessage: String? = null,
    val displayName: String = "",
    val title: String = "",
    val pageCount: Int = 0,
    val pageRangeError: String? = null,
    val codexConnected: Boolean = false,
    val codexAccount: String? = null,
    val modelsState: ScannedPdfModelsState = ScannedPdfModelsState.Disconnected,
    val selectedModel: String? = null,
    val externalConsentChecked: Boolean = false,
    val quotaConsentChecked: Boolean = false,
    val previewCompleted: Boolean = false,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val transcriptionPhase: ScannedTranscriptionPhase = ScannedTranscriptionPhase.RENDERING,
    val currentBatch: Int = 0,
    val totalBatches: Int = 0,
    val pages: List<ScannedPageUi> = emptyList(),
    val activeReviewPage: Int = 1,
    val partialExportConfirmed: Boolean = false,
    val exportedReportSummary: String? = null,
    val canShareOrSave: Boolean = false,
    val textLayerVerificationSupported: Boolean = true,
)

sealed interface ScannedPdfEvent {
    data object OpenProviders : ScannedPdfEvent
    data object RetryModels : ScannedPdfEvent
    data class SelectModel(val model: String) : ScannedPdfEvent
    data class TogglePage(val pageNumber: Int) : ScannedPdfEvent
    data object SelectAllPages : ScannedPdfEvent
    data object DeselectAllPages : ScannedPdfEvent
    data object SelectPreviewPages : ScannedPdfEvent
    data class ApplyPageRange(val input: String) : ScannedPdfEvent
    data class SetTitle(val title: String) : ScannedPdfEvent
    data class SetExternalConsent(val checked: Boolean) : ScannedPdfEvent
    data class SetQuotaConsent(val checked: Boolean) : ScannedPdfEvent
    data object RunPreview : ScannedPdfEvent
    data object RunRemaining : ScannedPdfEvent
    data object CancelProcessing : ScannedPdfEvent
    data class SelectReviewPage(val pageNumber: Int) : ScannedPdfEvent
    data object RetryPreview : ScannedPdfEvent
    data class UpdatePageText(val pageNumber: Int, val text: String) : ScannedPdfEvent
    data class UpdateUnreadableMarker(val pageNumber: Int, val marker: String) : ScannedPdfEvent
    data class ApprovePage(val pageNumber: Int) : ScannedPdfEvent
    data class RedoPage(val pageNumber: Int) : ScannedPdfEvent
    data class SetPartialExportConfirmed(val checked: Boolean) : ScannedPdfEvent
    data object BackToConfigure : ScannedPdfEvent
    data object DiscardSession : ScannedPdfEvent
    data object ClearError : ScannedPdfEvent
}
