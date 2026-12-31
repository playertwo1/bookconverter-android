package io.github.playertwo1.bookconverter.ui.library

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun ScannedPdfRoute(
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenBook: (Long) -> Unit = {},
    initialUri: Uri? = null,
    onInitialUriConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: ScannedPdfViewModel = viewModel { ScannedPdfViewModel(app) }
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val previewState by vm.previewState.collectAsStateWithLifecycle()

    LaunchedEffect(initialUri) {
        if (initialUri != null) {
            vm.importPdf(initialUri)
            onInitialUriConsumed()
        }
    }

    LifecycleResumeEffect(Unit) {
        vm.refreshProviders()
        onPauseOrDispose { }
    }

    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) vm.importPdf(uri)
    }

    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        if (uri != null) vm.exportToSaf(uri)
    }

    ScannedPdfScreen(
        uiState = uiState,
        previewState = previewState,
        onBack = onBack,
        onPickPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
        onExportToSaf = {
            val base = uiState.title.trim().ifBlank { "pdf_editavel" }
            val suggested = if (base.endsWith(".pdf", ignoreCase = true)) base else "$base.pdf"
            safExportLauncher.launch(suggested)
        },
        onSharePdf = {
            vm.prepareShareIntent { chooser ->
                context.startActivity(chooser)
            }
        },
        onImportAsEpub = {
            vm.importAsEpubToLibrary(onImported = onOpenBook)
        },
        onEvent = { event ->
            if (event == ScannedPdfEvent.OpenProviders) {
                onOpenProviders()
            } else {
                vm.onEvent(event)
            }
        },
    )
}
