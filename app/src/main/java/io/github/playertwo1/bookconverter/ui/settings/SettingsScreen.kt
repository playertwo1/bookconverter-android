package io.github.playertwo1.bookconverter.ui.settings

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.update.UpdateCheckResult
import io.github.playertwo1.bookconverter.data.CachedBookSummary
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentMode
import io.github.playertwo1.bookconverter.data.PlayServicesDriveAuthClient
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSelectableOptionRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveSwitchRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.components.SecretTextField
import io.github.playertwo1.bookconverter.ui.theme.AppThemeMode
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.EditorialDivider
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.EditorialStatusPill
import io.github.playertwo1.bookconverter.ui.theme.EditorialTone
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.ThemePreferences
import io.github.playertwo1.bookconverter.ui.theme.bookconverterSwitchColors
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled

@Composable
fun SettingsScreen(
    onOpenProviders: () -> Unit,
    onOpenActivity: () -> Unit = {},
    onRestoreCompleted: (String) -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: SettingsViewModel = viewModel { SettingsViewModel(app) }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val currentThemeMode by ThemePreferences.themeMode.collectAsStateWithLifecycle()
    val latestOnRestoreCompleted by rememberUpdatedState(onRestoreCompleted)

    LaunchedEffect(vm) {
        vm.restoreCompletedEvents.collect { summaryMessage ->
            latestOnRestoreCompleted(summaryMessage)
        }
    }

    var pendingRestoreUriString by rememberSaveable { mutableStateOf<String?>(null) }
    var showRemoveHardcoverTokenDialog by rememberSaveable { mutableStateOf(false) }
    var showDisconnectDriveDialog by rememberSaveable { mutableStateOf(false) }
    var showClearAllCacheDialog by rememberSaveable { mutableStateOf(false) }
    var bookCacheToClearId by rememberSaveable { mutableStateOf<Long?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            vm.exportBackup(uri)
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            pendingRestoreUriString = uri.toString()
        }
    }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        vm.onDriveAuthorizationResult(result.resultCode, result.data)
    }

    // Play Services silently reuses the last account, so switching needs an explicit choice first.
    val driveAccountLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let { vm.connectGoogleDriveNative(it) }
    }
    val connectDrive = {
        if (vm.isPlayServicesAvailable()) {
            val accountType = PlayServicesDriveAuthClient.GOOGLE_ACCOUNT_TYPE
            val current = state.driveEmail.takeIf { '@' in it }?.let { Account(it, accountType) }
            driveAccountLauncher.launch(
                AccountManager.newChooseAccountIntent(current, null, arrayOf(accountType), null, null, null, null),
            )
        } else {
            vm.connectGoogleDriveNative()
        }
    }

    LaunchedEffect(vm) {
        vm.driveResolutionEvents.collect { pendingIntent ->
            driveAuthLauncher.launch(
                IntentSenderRequest.Builder(pendingIntent).build(),
            )
        }
    }

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            Text(
                "Ajustes",
                style = BookconverterTheme.typography.editorialDisplay,
                color = BookconverterTheme.colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(BookconverterTheme.spacing.xxs))
            Text(
                "Conecte serviços e configure o comportamento do Bookconverter.",
                style = BookconverterTheme.typography.authorText,
                color = BookconverterTheme.colors.textSecondary,
            )

            ProvidersEntryCard(onOpenProviders = onOpenProviders)

            MetadataEnrichmentSettingsCard(
                mode = state.metadataEnrichmentMode,
                onSelectMode = vm::setMetadataEnrichmentMode,
            )

            HardcoverSettingsCard(
                hasHardcoverToken = state.hasHardcoverToken,
                statusMessage = state.hardcoverStatusMessage,
                onSaveToken = vm::saveHardcoverToken,
                onClearStatus = vm::clearHardcoverStatus,
                onRequestRemoveToken = { showRemoveHardcoverTokenDialog = true },
            )

            AppearanceSettingsCard(
                currentThemeMode = currentThemeMode,
                onSelectTheme = vm::setThemeMode,
            )

            GoogleDriveSettingsCard(
                state = state,
                onConnect = connectDrive,
                onSendTestFile = vm::sendDriveTestFile,
                onRetryPendingUploads = vm::retryPendingDriveUploads,
                onRecreateFolder = vm::recreateDriveFolder,
                onOpenActivity = onOpenActivity,
                onRequestDisconnect = { showDisconnectDriveDialog = true },
                onAutoUploadChange = vm::setDriveAutoUpload,
            )

            TranslationCacheSettingsCard(
                useByDefault = state.useTranslationCacheByDefault,
                totalEntries = state.cachedEntriesCount,
                cachedBooks = state.cachedBooks,
                isClearing = state.isClearingCache,
                statusMessage = state.cacheStatusMessage,
                onToggleDefault = vm::setUseTranslationCacheByDefault,
                onRequestClearBook = { bookCacheToClearId = it },
                onRequestClearAll = { showClearAllCacheDialog = true },
            )

            SlidingWindowSettingsCard(
                useByDefault = state.useSlidingWindowContextByDefault,
                paragraphLimit = state.slidingWindowParagraphLimit,
                onToggleDefault = vm::setUseSlidingWindowContextByDefault,
                onSelectParagraphLimit = vm::setSlidingWindowParagraphLimit,
            )

            BackupSettingsCard(
                isLoading = state.isBackupLoading,
                loadingMessage = state.backupLoadingMessage,
                statusMessage = state.backupStatusMessage,
                errorMessage = state.backupErrorMessage,
                onExportClick = {
                    vm.clearBackupMessages()
                    exportLauncher.launch("bookconverter-backup.zip")
                },
                onRestoreClick = {
                    vm.clearBackupMessages()
                    restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                },
            )

            UpdatesSettingsCard(
                version = state.appVersion,
                isCheckingUpdate = state.isCheckingUpdate,
                updateResult = state.updateResult,
                onCheckForUpdate = vm::checkForUpdate,
                onOpenExternalUrl = vm::openExternalUrl,
            )

            Text(
                "Bookconverter ${state.appVersion}",
                color = BookconverterTheme.colors.textTertiary,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 24.dp),
            )
            Spacer(Modifier.height(80.dp))
        }
    }

    if (showRemoveHardcoverTokenDialog && state.hasHardcoverToken) {
        DestructiveConfirmDialog(
            title = "Remover token da Hardcover?",
            message = "Deseja remover o token da API Hardcover salvo neste aparelho?",
            secondaryMessage = "A busca de metadados na Hardcover será desativada até que você salve um novo token.",
            confirmLabel = "Remover",
            onConfirm = {
                showRemoveHardcoverTokenDialog = false
                vm.removeHardcoverToken()
            },
            onDismiss = { showRemoveHardcoverTokenDialog = false },
        )
    }

    if (showDisconnectDriveDialog && state.isDriveConnected) {
        val accountLabel = state.driveEmail.takeIf { it.isNotBlank() && it != "Conectado" }
        DestructiveConfirmDialog(
            title = "Desconectar Google Drive?",
            message = if (accountLabel != null) {
                "Deseja desconectar a conta \"$accountLabel\" do Google Drive?"
            } else {
                "Deseja desconectar sua conta do Google Drive?"
            },
            secondaryMessage = "O envio automático para a nuvem será interrompido até que você faça login novamente.",
            confirmLabel = "Desconectar",
            onConfirm = {
                showDisconnectDriveDialog = false
                vm.disconnectDrive()
            },
            onDismiss = { showDisconnectDriveDialog = false },
        )
    }

    if (showClearAllCacheDialog && state.cachedEntriesCount > 0) {
        DestructiveConfirmDialog(
            title = "Limpar todo o cache de traduções?",
            message = "Isso removerá ${state.cachedEntriesCount} bloco(s) salvos no cache local.",
            secondaryMessage = "Os livros e traduções já concluídas na biblioteca não serão removidos, mas novas traduções precisarão chamar a IA novamente.",
            confirmLabel = "Limpar tudo",
            onConfirm = {
                showClearAllCacheDialog = false
                vm.clearAllTranslationCache()
            },
            onDismiss = { showClearAllCacheDialog = false },
        )
    }

    val pendingClearBook = bookCacheToClearId?.let { id ->
        state.cachedBooks.firstOrNull { it.bookId == id }
    }
    if (pendingClearBook != null) {
        DestructiveConfirmDialog(
            title = "Limpar cache do livro?",
            message = "Isso removerá ${pendingClearBook.entryCount} bloco(s) em cache de \"${pendingClearBook.bookTitle}\".",
            secondaryMessage = "As traduções já concluídas na biblioteca não serão removidas, mas novas traduções deste livro precisarão chamar a IA novamente.",
            confirmLabel = "Limpar",
            onConfirm = {
                bookCacheToClearId = null
                vm.clearTranslationCacheForBook(pendingClearBook.bookId, pendingClearBook.bookTitle)
            },
            onDismiss = { bookCacheToClearId = null },
        )
    }

    pendingRestoreUriString?.let { uriStr ->
        RestoreBackupConfirmDialog(
            isLoading = state.isBackupLoading,
            onConfirm = {
                pendingRestoreUriString = null
                vm.restoreBackup(uriStr.toUri())
            },
            onDismiss = {
                if (!state.isBackupLoading) pendingRestoreUriString = null
            },
        )
    }

    if (state.showFolderDialog) {
        DriveFolderPickerDialog(
            currentBrowseId = state.currentBrowseId,
            currentBrowseName = state.currentBrowseName,
            isFoldersLoading = state.isFoldersLoading,
            isCreatingFolder = state.isCreatingFolder,
            foldersError = state.foldersError,
            foldersList = state.foldersList,
            onNavigateBack = vm::navigateFolderBack,
            onNavigateRoot = vm::navigateFolderToRoot,
            onOpenFolder = vm::navigateToFolder,
            onRetryLoad = vm::retryLoadFolders,
            onCreateFolder = vm::createDriveFolder,
            onConfirmFolder = vm::confirmSelectedFolder,
            onDismiss = vm::dismissFolderPicker,
        )
    }
}

@Composable
private fun ProvidersEntryCard(onOpenProviders: () -> Unit) {
    Row(
        Modifier
            .padding(top = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onOpenProviders)
            .defaultMinSize(minHeight = 64.dp)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "Provedores de IA",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Chaves, URL base e conexão",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 13.sp,
            )
        }
        Icon(
            imageVector = EditorialIcons.ChevronRight,
            contentDescription = null,
            tint = BookconverterTheme.colors.textSecondary,
            modifier = Modifier
                .size(18.dp)
                .clearAndSetSemantics {},
        )
    }
}

@Composable
private fun MetadataEnrichmentSettingsCard(
    mode: MetadataEnrichmentMode,
    onSelectMode: (MetadataEnrichmentMode) -> Unit,
) {
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Metadados automáticos dos livros",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Escolha se o app pode completar lacunas (sinopse, série, edição) em segundo plano após importar. Enviar ISBN, título e autor pode revelar hábitos de leitura; arquivos, trechos, caminhos, conta Drive ou tokens de outros provedores nunca são enviados.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        val statusText = when (mode) {
            MetadataEnrichmentMode.UNDECIDED -> "Status: aguardando sua escolha (nenhuma consulta automática)."
            MetadataEnrichmentMode.ONLINE_AUTO -> "Status: completar online ativado para novos livros."
            MetadataEnrichmentMode.LOCAL_ONLY -> "Status: só neste aparelho (consultas automáticas desativadas)."
        }
        Text(
            text = statusText,
            color = if (mode == MetadataEnrichmentMode.ONLINE_AUTO) {
                BookconverterTheme.colors.positive
            } else {
                BookconverterTheme.colors.textTertiary
            },
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        val options = listOf(
            MetadataEnrichmentMode.ONLINE_AUTO to ("Completar online" to "Consulta fontes públicas (Open Library, Wikidata, Hardcover) ao importar"),
            MetadataEnrichmentMode.LOCAL_ONLY to ("Só neste aparelho" to "Usa apenas dados locais do arquivo; busca manual continua disponível"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (optionMode, labels) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    AdaptiveSelectableOptionRow(
                        label = labels.first,
                        selected = mode == optionMode,
                        onClick = { onSelectMode(optionMode) },
                    )
                    Text(
                        text = labels.second,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HardcoverSettingsCard(
    hasHardcoverToken: Boolean,
    statusMessage: String?,
    onSaveToken: (String) -> Boolean,
    onClearStatus: () -> Unit,
    onRequestRemoveToken: () -> Unit,
) {
    // Plain remember (never rememberSaveable) so typed tokens never enter savedInstanceState.
    var hardcoverTokenInput by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current

    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Fontes de livros (Hardcover)",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Open Library e Wikidata funcionam sem chave. Para usar a Hardcover, crie um token só de leitura do catálogo e escolha uma expiração curta.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        Text(
            text = if (hasHardcoverToken) {
                "Status: token salvo com proteção no aparelho."
            } else {
                "Status: sem token configurado (Hardcover pulada na busca)."
            },
            color = if (hasHardcoverToken) BookconverterTheme.colors.positive else BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        SecretTextField(
            value = hardcoverTokenInput,
            onValueChange = {
                hardcoverTokenInput = it
                onClearStatus()
            },
            label = "Token da API Hardcover (opcional)",
            placeholder = "Cole o token de hardcover.app/account/api",
            imeAction = ImeAction.Done,
            keyboardActions = KeyboardActions(
                onDone = {
                    focusManager.clearFocus()
                    if (hardcoverTokenInput.isNotBlank() && onSaveToken(hardcoverTokenInput)) {
                        hardcoverTokenInput = ""
                    }
                },
            ),
        )
        Spacer(Modifier.height(10.dp))
        if (hasHardcoverToken) {
            AdaptiveTwoColumnRow(
                spacing = 8.dp,
                first = { itemModifier ->
                    PrimaryButton(
                        onClick = {
                            if (onSaveToken(hardcoverTokenInput)) {
                                hardcoverTokenInput = ""
                            }
                        },
                        enabled = hardcoverTokenInput.isNotBlank(),
                        modifier = itemModifier,
                    ) {
                        Text("Salvar token", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                },
                second = { itemModifier ->
                    Button(
                        onClick = onRequestRemoveToken,
                        modifier = itemModifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BookconverterTheme.colors.field,
                            contentColor = BookconverterTheme.colors.danger,
                        ),
                    ) {
                        Text("Remover", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        } else {
            PrimaryButton(
                onClick = {
                    if (onSaveToken(hardcoverTokenInput)) {
                        hardcoverTokenInput = ""
                    }
                },
                enabled = hardcoverTokenInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Salvar token", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        statusMessage?.let { msg ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = msg,
                color = BookconverterTheme.colors.positive,
                fontSize = 12.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun AppearanceSettingsCard(
    currentThemeMode: AppThemeMode,
    onSelectTheme: (AppThemeMode) -> Unit,
) {
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Aparência",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Escolha o tema visual do aplicativo.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppThemeMode.entries.forEach { mode ->
                AdaptiveSelectableOptionRow(
                    label = mode.label,
                    selected = currentThemeMode == mode,
                    onClick = { onSelectTheme(mode) },
                )
            }
        }
    }
}

private enum class DriveConnectionStep {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

internal enum class DriveHealthStatus {
    HEALTHY,
    ATTENTION_REQUIRED,
    PERMANENT_FAILURE,
    RETRYING,
}

internal data class DriveHealthBadge(
    val status: DriveHealthStatus,
    val label: String,
    val tone: EditorialTone,
    val isHealthy: Boolean,
)

internal fun resolveDriveHealthBadge(state: SettingsUiState): DriveHealthBadge = when {
    state.driveNeedsReconnectCount > 0 || state.driveFolderInaccessibleCount > 0 -> DriveHealthBadge(
        status = DriveHealthStatus.ATTENTION_REQUIRED,
        label = "Atenção",
        tone = EditorialTone.Danger,
        isHealthy = false,
    )
    state.drivePermanentFailuresCount > 0 -> DriveHealthBadge(
        status = DriveHealthStatus.PERMANENT_FAILURE,
        label = "Atenção",
        tone = EditorialTone.Danger,
        isHealthy = false,
    )
    state.driveFailedUploadsCount > 0 -> DriveHealthBadge(
        status = DriveHealthStatus.RETRYING,
        label = "Atenção",
        tone = EditorialTone.Warning,
        isHealthy = false,
    )
    else -> DriveHealthBadge(
        status = DriveHealthStatus.HEALTHY,
        label = "Conectado",
        tone = EditorialTone.Positive,
        isHealthy = true,
    )
}

internal fun formatAffectedBooksSummary(titles: List<String>, maxPreview: Int = 2): String {
    if (titles.isEmpty()) return ""
    val preview = titles.take(maxPreview).joinToString(", ")
    val remaining = titles.size - maxPreview
    return if (remaining > 0) "$preview e mais $remaining" else preview
}

@Composable
private fun GoogleDriveSettingsCard(
    state: SettingsUiState,
    onConnect: () -> Unit,
    onSendTestFile: () -> Unit,
    onRetryPendingUploads: () -> Unit,
    onRecreateFolder: () -> Unit,
    onOpenActivity: () -> Unit,
    onRequestDisconnect: () -> Unit,
    onAutoUploadChange: (Boolean) -> Unit,
) {
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val stateDurationMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
    val connectionStep = when {
        state.isDriveConnected -> DriveConnectionStep.CONNECTED
        state.isDriveLoading -> DriveConnectionStep.CONNECTING
        else -> DriveConnectionStep.DISCONNECTED
    }
    val healthBadge = resolveDriveHealthBadge(state)
    val healthIcon = if (healthBadge.isHealthy) EditorialIcons.CheckCircle else EditorialIcons.WarningCircle
    val healthIconTint = when (healthBadge.tone) {
        EditorialTone.Positive -> BookconverterTheme.colors.positive
        EditorialTone.Warning -> BookconverterTheme.colors.warning
        EditorialTone.Danger -> BookconverterTheme.colors.danger
        else -> BookconverterTheme.colors.textSecondary
    }
    val hasAnyDriveQueueItems = state.driveNeedsReconnectCount > 0 ||
        state.driveFolderInaccessibleCount > 0 ||
        state.drivePermanentFailuresCount > 0 ||
        state.drivePendingUploadsCount > 0 ||
        state.driveFailedUploadsCount > 0

    Column(
        Modifier
            .padding(top = BookconverterTheme.spacing.md)
            .fillMaxWidth()
            .clip(RoundedCornerShape(BookconverterTheme.radii.card))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(BookconverterTheme.radii.card))
            .padding(BookconverterTheme.spacing.md),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Google Drive",
                color = BookconverterTheme.colors.textPrimary,
                style = BookconverterTheme.typography.editorialTitle,
                modifier = Modifier.weight(1f),
            )
            if (state.isDriveConnected) {
                EditorialStatusPill(
                    label = healthBadge.label,
                    tone = healthBadge.tone,
                    icon = healthIcon,
                )
            }
        }
        Text(
            "Envie livros traduzidos automaticamente para a pasta BookConverter no seu Drive.",
            color = BookconverterTheme.colors.textSecondary,
            style = BookconverterTheme.typography.authorText,
            modifier = Modifier.padding(top = BookconverterTheme.spacing.xxs, bottom = BookconverterTheme.spacing.md),
        )

        if (state.hasLegacyDriveCredentials) {
            StatusBanner(
                text = "Credenciais antigas do Google Drive detectadas. Conecte com sua conta Google para migrar e limpar os tokens antigos.",
                color = BookconverterTheme.colors.accent,
            )
            Spacer(Modifier.height(BookconverterTheme.spacing.sm))
        }

        AnimatedContent(
            targetState = connectionStep,
            transitionSpec = {
                fadeIn(tween(stateDurationMs)) togetherWith fadeOut(tween(stateDurationMs))
            },
            label = "drive-connection-step",
        ) { step ->
            when (step) {
                DriveConnectionStep.DISCONNECTED -> {
                    PrimaryButton(
                        onClick = onConnect,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Conectar Google Drive", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                DriveConnectionStep.CONNECTING -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = BookconverterTheme.spacing.touchTarget)
                            .clip(RoundedCornerShape(BookconverterTheme.radii.control))
                            .background(BookconverterTheme.colors.field)
                            .padding(horizontal = BookconverterTheme.spacing.md, vertical = BookconverterTheme.spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "Conectando ao Google Drive...",
                            color = BookconverterTheme.colors.textSecondary,
                            style = BookconverterTheme.typography.authorText,
                        )
                    }
                }
                DriveConnectionStep.CONNECTED -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        EditorialDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = BookconverterTheme.spacing.touchTarget)
                                .padding(vertical = BookconverterTheme.spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Conta",
                                    color = BookconverterTheme.colors.textTertiary,
                                    style = BookconverterTheme.typography.metadataText,
                                )
                                Text(
                                    state.driveEmail.ifBlank { "Conectado" },
                                    color = BookconverterTheme.colors.textPrimary,
                                    style = BookconverterTheme.typography.sectionHeading,
                                )
                            }
                            Icon(
                                imageVector = healthIcon,
                                contentDescription = null,
                                tint = healthIconTint,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        EditorialDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = BookconverterTheme.spacing.touchTarget)
                                .padding(vertical = BookconverterTheme.spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BookconverterTheme.spacing.sm),
                        ) {
                            Icon(
                                imageVector = EditorialIcons.Folder,
                                contentDescription = null,
                                tint = BookconverterTheme.colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Pasta",
                                    color = BookconverterTheme.colors.textTertiary,
                                    style = BookconverterTheme.typography.metadataText,
                                )
                                Text(
                                    state.driveFolderName,
                                    color = BookconverterTheme.colors.textPrimary,
                                    style = BookconverterTheme.typography.sectionHeading,
                                )
                            }
                        }

                        EditorialDivider()
                        AdaptiveSwitchRow(
                            checked = state.driveAutoUpload,
                            onCheckedChange = onAutoUploadChange,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = BookconverterTheme.spacing.sm),
                            spacing = 12.dp,
                            switchColors = bookconverterSwitchColors(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Enviar ao concluir",
                                    color = BookconverterTheme.colors.textPrimary,
                                    style = BookconverterTheme.typography.sectionHeading,
                                )
                                Text(
                                    "Enviar automaticamente o arquivo para o Google Drive ao finalizar.",
                                    color = BookconverterTheme.colors.textSecondary,
                                    style = BookconverterTheme.typography.metadataText,
                                )
                            }
                        }

                        EditorialDivider()
                        Spacer(Modifier.height(BookconverterTheme.spacing.sm))

                        PrimaryButton(
                            onClick = onSendTestFile,
                            enabled = !state.isDriveTestingUpload && !state.isDriveLoading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.isDriveTestingUpload) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = BookconverterTheme.colors.textSecondary,
                                        strokeWidth = 2.dp,
                                    )
                                    Text("Enviando teste...", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                Text("Enviar teste", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Spacer(Modifier.height(BookconverterTheme.spacing.xs))

                        if (state.driveNeedsReconnectCount > 0) {
                            Button(
                                onClick = onRequestDisconnect,
                                enabled = !state.isDriveLoading && !state.isDriveTestingUpload,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp),
                                shape = RoundedCornerShape(BookconverterTheme.radii.control),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BookconverterTheme.colors.field,
                                    contentColor = BookconverterTheme.colors.danger,
                                ),
                            ) {
                                Text("Desconectar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            AdaptiveTwoColumnRow(
                                spacing = 8.dp,
                                first = { itemModifier ->
                                    Button(
                                        onClick = onConnect,
                                        enabled = !state.isDriveLoading && !state.isDriveTestingUpload,
                                        modifier = itemModifier.defaultMinSize(minHeight = 48.dp),
                                        shape = RoundedCornerShape(BookconverterTheme.radii.control),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = BookconverterTheme.colors.field,
                                            contentColor = BookconverterTheme.colors.textPrimary,
                                        ),
                                    ) {
                                        Text(
                                            if (state.isDriveLoading) "Reconectando..." else "Reconectar",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                },
                                second = { itemModifier ->
                                    Button(
                                        onClick = onRequestDisconnect,
                                        enabled = !state.isDriveLoading && !state.isDriveTestingUpload,
                                        modifier = itemModifier.defaultMinSize(minHeight = 48.dp),
                                        shape = RoundedCornerShape(BookconverterTheme.radii.control),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = BookconverterTheme.colors.field,
                                            contentColor = BookconverterTheme.colors.danger,
                                        ),
                                    ) {
                                        Text("Desconectar", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (state.driveNeedsReconnectCount > 0) {
            Spacer(Modifier.height(12.dp))
            val suffix = formatAffectedBooksSummary(state.driveReconnectBookTitles).takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            StatusBanner(
                text = "Reconectar para enviar: ${state.driveNeedsReconnectCount} envio(s) aguardando autorização$suffix.",
                color = BookconverterTheme.colors.danger,
            )
            Spacer(Modifier.height(8.dp))
            PrimaryButton(
                onClick = onConnect,
                enabled = !state.isDriveLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (state.isDriveLoading) "Reconectando..." else "Reconectar",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (state.driveFolderInaccessibleCount > 0) {
            Spacer(Modifier.height(12.dp))
            val suffix = formatAffectedBooksSummary(state.driveFolderInaccessibleBookTitles).takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            StatusBanner(
                text = "Pasta inacessível no Google Drive: ${state.driveFolderInaccessibleCount} envio(s) bloqueado(s)$suffix.",
                color = BookconverterTheme.colors.danger,
            )
            Spacer(Modifier.height(8.dp))
            PrimaryButton(
                onClick = onRecreateFolder,
                enabled = !state.isDriveLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Recriar pasta BookConverter", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (state.drivePermanentFailuresCount > 0) {
            Spacer(Modifier.height(12.dp))
            val suffix = formatAffectedBooksSummary(state.drivePermanentFailureBookTitles).takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
            StatusBanner(
                text = "Falha permanente em ${state.drivePermanentFailuresCount} envio(s)$suffix. Abra Atividade para ver o motivo ou dispensar.",
                color = BookconverterTheme.colors.danger,
            )
        }

        val totalQueuedUploads = state.drivePendingUploadsCount + state.driveFailedUploadsCount
        if (totalQueuedUploads > 0) {
            Spacer(Modifier.height(12.dp))
            StatusBanner(
                text = "Envios pendentes: $totalQueuedUploads arquivo(s) na fila do Google Drive.",
                color = BookconverterTheme.colors.accent,
            )
            Spacer(Modifier.height(8.dp))
            PrimaryButton(
                onClick = onRetryPendingUploads,
                enabled = !state.isDriveUploadingPending && !state.isDriveLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (state.isDriveUploadingPending) "Reagendando envios..." else "Enviar pendentes agora",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (hasAnyDriveQueueItems) {
            Spacer(Modifier.height(8.dp))
            AdaptiveOutlinedButton(
                onClick = onOpenActivity,
                modifier = Modifier.fillMaxWidth(),
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                shape = RoundedCornerShape(BookconverterTheme.radii.control),
            ) {
                Text("Ver fila em Atividade", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        state.driveStatusMessage?.let { msg ->
            Spacer(Modifier.height(14.dp))
            StatusBanner(text = msg, color = BookconverterTheme.colors.positive)
        }

        state.driveErrorMessage?.let { err ->
            Spacer(Modifier.height(14.dp))
            StatusBanner(text = err, color = BookconverterTheme.colors.danger)
        }
    }
}

private const val CACHED_BOOKS_PREVIEW_LIMIT = 5

@Composable
private fun TranslationCacheSettingsCard(
    useByDefault: Boolean,
    totalEntries: Int,
    cachedBooks: List<CachedBookSummary>,
    isClearing: Boolean,
    statusMessage: String?,
    onToggleDefault: (Boolean) -> Unit,
    onRequestClearBook: (Long) -> Unit,
    onRequestClearAll: () -> Unit,
) {
    var showAllCachedBooks by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Cache de traduções",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Reaproveita blocos já traduzidos com o mesmo provedor, modelo, glossário e instruções, evitando custos duplicados.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )

        AdaptiveSwitchRow(
            checked = useByDefault,
            onCheckedChange = onToggleDefault,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BookconverterTheme.colors.field),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            spacing = 12.dp,
            switchColors = bookconverterSwitchColors(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Usar cache por padrão em novas traduções",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "Você ainda pode ligar ou desligar antes de iniciar cada tradução.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BookconverterTheme.colors.field)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Blocos em cache", color = BookconverterTheme.colors.textTertiary, fontSize = 12.sp)
                Text(
                    text = if (totalEntries == 0) {
                        "Nenhum bloco salvo"
                    } else {
                        "$totalEntries bloco(s) em ${cachedBooks.size} livro(s)"
                    },
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (cachedBooks.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            val visibleBooks = if (showAllCachedBooks || cachedBooks.size <= CACHED_BOOKS_PREVIEW_LIMIT) {
                cachedBooks
            } else {
                cachedBooks.take(CACHED_BOOKS_PREVIEW_LIMIT)
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                visibleBooks.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(BookconverterTheme.colors.field)
                            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.bookTitle,
                                color = BookconverterTheme.colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${item.entryCount} bloco(s)",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(
                            onClick = { onRequestClearBook(item.bookId) },
                            enabled = !isClearing,
                            modifier = Modifier
                                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                                .semantics {
                                    contentDescription = "Limpar cache de ${item.bookTitle}"
                                },
                        ) {
                            Text(
                                "Limpar",
                                color = BookconverterTheme.colors.danger,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (cachedBooks.size > CACHED_BOOKS_PREVIEW_LIMIT) {
                    TextButton(
                        onClick = { showAllCachedBooks = !showAllCachedBooks },
                        modifier = Modifier
                            .align(Alignment.End)
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                    ) {
                        Text(
                            text = if (showAllCachedBooks) {
                                "Mostrar menos"
                            } else {
                                "Ver todos os ${cachedBooks.size} livros"
                            },
                            color = BookconverterTheme.colors.accentText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onRequestClearAll,
            enabled = totalEntries > 0 && !isClearing,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = BookconverterTheme.colors.field,
                contentColor = BookconverterTheme.colors.danger,
                disabledContainerColor = BookconverterTheme.colors.field,
                disabledContentColor = BookconverterTheme.colors.textTertiary,
            ),
        ) {
            Text(
                text = if (isClearing) "Limpando cache..." else "Limpar todo o cache",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        statusMessage?.let { msg ->
            Spacer(Modifier.height(12.dp))
            StatusBanner(text = msg, color = BookconverterTheme.colors.positive)
        }
    }
}

@Composable
private fun SlidingWindowSettingsCard(
    useByDefault: Boolean,
    paragraphLimit: Int,
    onToggleDefault: (Boolean) -> Unit,
    onSelectParagraphLimit: (Int) -> Unit,
) {
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Contexto entre blocos",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Inclui os últimos parágrafos do bloco anterior do mesmo capítulo como referência somente leitura para melhorar continuidade de pronomes e tom.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )

        AdaptiveSwitchRow(
            checked = useByDefault,
            onCheckedChange = onToggleDefault,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BookconverterTheme.colors.field),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            spacing = 12.dp,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Ativar por padrão em novas traduções",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "Você pode ligar ou desligar por livro antes de iniciar.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        if (useByDefault) {
            Spacer(Modifier.height(12.dp))
            Text(
                "Quantidade padrão de parágrafos anteriores (1 a 6)",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in 1..6) {
                    val selected = paragraphLimit == option
                    val optionDescription = if (option == 1) {
                        "1 parágrafo anterior"
                    } else {
                        "$option parágrafos anteriores"
                    }
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onSelectParagraphLimit(option) },
                            )
                            .semantics { contentDescription = optionDescription },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$option",
                            color = if (selected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupSettingsCard(
    isLoading: Boolean,
    loadingMessage: String,
    statusMessage: String?,
    errorMessage: String?,
    onExportClick: () -> Unit,
    onRestoreClick: () -> Unit,
) {
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Backup e restauração",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Exporta biblioteca, séries, glossários e checkpoints em .zip (chaves de API não são incluídas).",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrimaryButton(
                onClick = onExportClick,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Exportar backup (.zip)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = onRestoreClick,
                enabled = !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BookconverterTheme.colors.field,
                    contentColor = BookconverterTheme.colors.textPrimary,
                    disabledContainerColor = BookconverterTheme.colors.field,
                    disabledContentColor = BookconverterTheme.colors.textTertiary,
                ),
            ) {
                Text("Restaurar backup (.zip)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (isLoading) {
            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = BookconverterTheme.colors.accent,
                    strokeWidth = 2.dp,
                )
                Text(loadingMessage, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
            }
        }

        statusMessage?.let { msg ->
            Spacer(Modifier.height(14.dp))
            StatusBanner(text = msg, color = BookconverterTheme.colors.positive)
        }

        errorMessage?.let { err ->
            Spacer(Modifier.height(14.dp))
            StatusBanner(text = err, color = BookconverterTheme.colors.danger)
        }
    }
}

@Composable
private fun UpdatesSettingsCard(
    version: String,
    isCheckingUpdate: Boolean,
    updateResult: UpdateCheckResult?,
    onCheckForUpdate: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
) {
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BookconverterTheme.colors.surface)
            .border(1.dp, BookconverterTheme.colors.stroke, RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Text(
            "Atualizações",
            color = BookconverterTheme.colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Versão instalada: ${version.ifBlank { "desconhecida" }} · GitHub",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )

        PrimaryButton(
            onClick = onCheckForUpdate,
            enabled = !isCheckingUpdate,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isCheckingUpdate) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = BookconverterTheme.colors.textSecondary,
                        strokeWidth = 2.dp,
                    )
                    Text("Verificando no GitHub...", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Text("Procurar atualização no GitHub", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        when (updateResult) {
            is UpdateCheckResult.UpToDate -> {
                Spacer(Modifier.height(14.dp))
                StatusBanner(
                    text = "Você já está na versão mais recente (${updateResult.latestVersion}).",
                    color = BookconverterTheme.colors.positive,
                )
            }
            is UpdateCheckResult.UpdateAvailable -> {
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(BookconverterTheme.colors.accentSoft)
                        .border(1.dp, BookconverterTheme.colors.accent, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Nova versão disponível: ${updateResult.release.tagName}",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (updateResult.release.releaseNotes.isNotBlank()) {
                        Text(
                            updateResult.release.releaseNotes,
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val apkUrl = updateResult.release.apkDownloadUrl
                    if (apkUrl != null) {
                        PrimaryButton(
                            onClick = { onOpenExternalUrl(apkUrl) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Baixar APK (${updateResult.release.tagName})",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Button(
                            onClick = { onOpenExternalUrl(updateResult.release.htmlUrl) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BookconverterTheme.colors.field,
                                contentColor = BookconverterTheme.colors.textPrimary,
                            ),
                        ) {
                            Text("Ver no GitHub", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        PrimaryButton(
                            onClick = { onOpenExternalUrl(updateResult.release.htmlUrl) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Abrir release no GitHub", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            is UpdateCheckResult.Failed -> {
                Spacer(Modifier.height(14.dp))
                StatusBanner(text = updateResult.message, color = BookconverterTheme.colors.danger)
            }
            null -> Unit
        }
    }
}

@Composable
private fun RestoreBackupConfirmDialog(
    isLoading: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        titleContentColor = BookconverterTheme.colors.textPrimary,
        textContentColor = BookconverterTheme.colors.textSecondary,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                "Substituir dados atuais pelo backup?",
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
            )
        },
        text = {
            Column {
                Text(
                    "Esta ação substituirá a biblioteca, séries, glossários e checkpoints atuais pelos dados do arquivo de backup.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "As chaves de API e configurações de provedores serão mantidas intactas neste aparelho. Jobs de tradução interrompidos serão reconciliados automaticamente.",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 13.sp,
                )
            }
        },
        confirmButton = {
            DangerButton(
                onClick = onConfirm,
                enabled = !isLoading,
            ) {
                Text("Substituir e restaurar", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Cancelar", color = BookconverterTheme.colors.textSecondary)
            }
        },
    )
}

@Composable
private fun DriveFolderPickerDialog(
    currentBrowseId: String,
    currentBrowseName: String,
    isFoldersLoading: Boolean,
    isCreatingFolder: Boolean,
    foldersError: String?,
    foldersList: List<DriveFolder>,
    onNavigateBack: () -> Unit,
    onNavigateRoot: () -> Unit,
    onOpenFolder: (DriveFolder) -> Unit,
    onRetryLoad: () -> Unit,
    onCreateFolder: (String, () -> Unit) -> Unit,
    onConfirmFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    var newFolderNameInput by rememberSaveable { mutableStateOf("") }

    AdaptiveFormDialog(
        title = "Escolher pasta no Drive",
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        confirmButton = {
            PrimaryButton(
                onClick = onConfirmFolder,
                enabled = !isFoldersLoading && !isCreatingFolder && foldersError == null,
                minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
            ) {
                Text("Selecionar esta pasta", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissLabel = "Cancelar",
    ) {
        Text(
            "Pasta atual: $currentBrowseName",
            color = BookconverterTheme.colors.accentText,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(10.dp))

        if (currentBrowseId != DRIVE_ROOT_FOLDER_ID) {
            AdaptiveTwoColumnRow(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.field)
                    .padding(horizontal = 4.dp),
                spacing = 8.dp,
                first = { itemModifier ->
                    Row(
                        modifier = itemModifier
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Voltar para a pasta anterior",
                                onClick = onNavigateBack,
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "← Voltar",
                            color = BookconverterTheme.colors.accentText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                second = { itemModifier ->
                    TextButton(
                        onClick = onNavigateRoot,
                        modifier = itemModifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                    ) {
                        Text("Ir para raiz", color = BookconverterTheme.colors.textTertiary, fontSize = 12.sp)
                    }
                },
            )
            Spacer(Modifier.height(10.dp))
        }

        if (isFoldersLoading) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = BookconverterTheme.colors.accent,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text("Carregando pastas...", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
            }
        } else if (foldersError != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(BookconverterTheme.colors.danger.copy(alpha = 0.15f))
                    .padding(12.dp),
            ) {
                Text(foldersError, color = BookconverterTheme.colors.danger, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onRetryLoad,
                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                ) {
                    Text("Tentar novamente", color = BookconverterTheme.colors.accentText, fontSize = 13.sp)
                }
            }
        } else if (foldersList.isEmpty()) {
            Text(
                "Nenhuma subpasta encontrada.",
                color = BookconverterTheme.colors.textTertiary,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            Text(
                "Subpastas (toque para abrir):",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                foldersList.forEach { folder ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                            .clip(RoundedCornerShape(8.dp))
                            .background(BookconverterTheme.colors.field)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Abrir pasta ${folder.name}",
                            ) { onOpenFolder(folder) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = EditorialIcons.Folder,
                            contentDescription = null,
                            tint = BookconverterTheme.colors.accentText,
                            modifier = Modifier
                                .size(18.dp)
                                .clearAndSetSemantics {},
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            folder.name,
                            color = BookconverterTheme.colors.textPrimary,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = EditorialIcons.ChevronRight,
                            contentDescription = null,
                            tint = BookconverterTheme.colors.textSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .clearAndSetSemantics {},
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Text("Criar nova subpasta:", color = BookconverterTheme.colors.textSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newFolderNameInput,
                onValueChange = { newFolderNameInput = it },
                placeholder = { Text("Nome da pasta", fontSize = 13.sp) },
                singleLine = true,
                colors = bookconverterTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            )
            PrimaryButton(
                onClick = {
                    onCreateFolder(newFolderNameInput) {
                        newFolderNameInput = ""
                    }
                },
                enabled = newFolderNameInput.isNotBlank() && !isCreatingFolder,
                modifier = Modifier
                    .align(Alignment.End)
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) {
                if (isCreatingFolder) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = BookconverterTheme.colors.textTertiary,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("+ Criar", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(text: String, color: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.15f))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, fontSize = 13.sp)
    }
}
