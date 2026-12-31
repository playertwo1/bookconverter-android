package io.github.playertwo1.bookconverter.ui.settings

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.COMMON_PRICING_CURRENCIES
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_PRICING_CURRENCY
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.core.translate.formatRateInput
import io.github.playertwo1.bookconverter.core.translate.supportsPerModelPricing
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.defaultBase
import io.github.playertwo1.bookconverter.data.parseApiKeys
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.components.SecretTextField
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterColors
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.EditorialExpandableChevron
import io.github.playertwo1.bookconverter.ui.theme.EditorialTopBar
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import androidx.compose.material3.Surface as M3Surface

internal fun providerStatusDotColor(
    row: ProviderRow,
    colors: BookconverterColors,
): Color = when {
    row.check is Check.Ok -> colors.positive
    row.check is Check.Failed -> colors.danger
    row.signingIn || row.check is Check.Running || row.hasKey -> colors.accent
    else -> colors.textTertiary
}

@Composable
fun ProvidersScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: ProvidersViewModel = viewModel { ProvidersViewModel(app) }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val validationErrors by vm.validationErrors.collectAsStateWithLifecycle()
    val saveConfirmations by vm.saveConfirmations.collectAsStateWithLifecycle()
    val pricingCurrency by vm.pricingCurrency.collectAsStateWithLifecycle()
    val currencyError by vm.currencyError.collectAsStateWithLifecycle()
    // Stores the provider name only, so the open card survives recreation without holding any key.
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmChatGptSignOut by rememberSaveable { mutableStateOf(false) }
    // Stores only the provider enum name so dialog state never holds raw keys or tokens.
    var providerNameToRemoveKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRemoveLocalConfig by rememberSaveable { mutableStateOf(false) }

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            EditorialTopBar(
                title = "Provedores de IA",
                onBack = onBack,
            )
            Spacer(Modifier.height(16.dp))
            PricingCurrencyCard(
                currency = pricingCurrency,
                error = currencyError,
                onSelectCurrency = { code -> vm.setPricingCurrency(code) },
                onClearError = vm::clearCurrencyError,
            )
            rows.forEach { row ->
                val p = row.provider
                val open = expanded == p.name
                ProviderCard(
                    row = row,
                    open = open,
                    validationError = validationErrors[p],
                    saveConfirmation = saveConfirmations[p],
                    onToggle = { expanded = if (open) null else p.name },
                    onSave = { key, url, concurrency, intervalMs, chunkChars, temperature, topP, updateBaseUrl ->
                        vm.save(
                            p = p,
                            key = key,
                            baseUrl = url,
                            concurrencyInput = concurrency,
                            intervalMsInput = intervalMs,
                            chunkCharsInput = chunkChars,
                            updateBaseUrl = updateBaseUrl,
                            temperatureInput = temperature,
                            topPInput = topP,
                        )
                    },
                    onSaveTuning = { concurrency, intervalMs, chunkChars ->
                        vm.saveTuning(p, concurrency, intervalMs, chunkChars)
                    },
                    onResetTuning = { vm.resetTuning(p) },
                    onClearFeedback = {
                        vm.clearValidationError(p)
                        vm.clearSaveConfirmation(p)
                    },
                    onVerify = { vm.verify(p) },
                    onSignInChatGpt = vm::signInChatGpt,
                    onCancelSignIn = vm::cancelSignIn,
                    onRequestSignOutChatGpt = { confirmChatGptSignOut = true },
                    onRequestRemoveKey = { providerNameToRemoveKey = p.name },
                    onRequestRemoveLocalConfig = { confirmRemoveLocalConfig = true },
                    pricingCurrency = pricingCurrency,
                    onSaveModelPricing = { modelId, inputRate, outputRate ->
                        vm.saveModelPricing(p, modelId, inputRate, outputRate)
                    },
                    onRemoveModelPricing = { modelId ->
                        vm.removeModelPricing(p, modelId)
                    },
                )
            }
            Card(Modifier.padding(bottom = 8.dp)) {
                Column {
                    Text("Seleção de esforço", color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Aparece na nova tradução e só fica disponível quando o modelo aceita o controle. " +
                            "Se o modelo recusar, o app traduz sem ele e marca o nível como indisponível.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Card(Modifier.padding(bottom = 8.dp)) {
                Column {
                    Text(
                        "Credenciais no armazenamento seguro",
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "As chaves ficam cifradas pelo Android Keystore neste aparelho. " +
                            "Não vão para o banco de dados, backups em texto nem logs.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmChatGptSignOut) {
        val chatGptRow = rows.firstOrNull { it.provider == Provider.CHATGPT && it.hasKey }
        if (chatGptRow != null) {
            val accountLabel = chatGptRow.account?.takeIf { it.isNotBlank() && it != "conta conectada" }
            DestructiveConfirmDialog(
                title = "Sair da conta do ChatGPT?",
                message = if (accountLabel != null) {
                    "Deseja sair da conta \"$accountLabel\" do ChatGPT?"
                } else {
                    "Deseja sair da sua conta do ChatGPT?"
                },
                secondaryMessage = "A sessão será revogada neste aparelho e será necessário fazer login novamente no navegador para usar o ChatGPT.",
                confirmLabel = "Sair da conta",
                onConfirm = {
                    confirmChatGptSignOut = false
                    vm.signOutChatGpt()
                },
                onDismiss = { confirmChatGptSignOut = false },
            )
        }
    }

    val removalRow = providerNameToRemoveKey?.let { name ->
        Provider.entries.firstOrNull { it.name == name }
    }?.let { p -> rows.firstOrNull { it.provider == p && it.hasStoredKey } }
    val showRemoveLocalDialog = removalRow == null &&
        confirmRemoveLocalConfig &&
        rows.any { it.provider == Provider.LOCAL && it.hasKey }
    if (removalRow != null || showRemoveLocalDialog) {
        val targetProvider = removalRow?.provider
        val multiple = (removalRow?.keyCount ?: 0) > 1
        DestructiveConfirmDialog(
            title = when {
                targetProvider == null -> "Remover servidor local?"
                multiple -> "Remover chaves de API?"
                else -> "Remover chave de API?"
            },
            message = when {
                targetProvider == null ->
                    "Deseja remover a URL e as credenciais salvas para ${Provider.LOCAL.label}?"
                multiple ->
                    "Deseja remover todas as ${removalRow.keyCount} chaves de API salvas para ${targetProvider.label}?"
                else ->
                    "Deseja remover a chave de API salva para ${targetProvider.label}?"
            },
            secondaryMessage = when {
                targetProvider == Provider.LOCAL ->
                    "O servidor local continuará configurado, mas as requisições passarão a ser enviadas sem cabeçalho Authorization."
                targetProvider != null && multiple ->
                    "As traduções com ${targetProvider.label} ficarão indisponíveis até que você salve novas chaves."
                targetProvider != null ->
                    "As traduções com ${targetProvider.label} ficarão indisponíveis até que você salve uma nova chave."
                else ->
                    "Você poderá configurar novamente a URL do Ollama ou LM Studio quando quiser."
            },
            confirmLabel = when {
                targetProvider == null -> "Remover servidor"
                multiple -> "Remover chaves"
                else -> "Remover chave"
            },
            onConfirm = {
                if (targetProvider != null) {
                    providerNameToRemoveKey = null
                    vm.removeKey(targetProvider)
                } else {
                    confirmRemoveLocalConfig = false
                    vm.removeLocalConfig()
                }
            },
            onDismiss = {
                providerNameToRemoveKey = null
                confirmRemoveLocalConfig = false
            },
        )
    }
}

@Composable
internal fun ProviderCard(
    row: ProviderRow,
    open: Boolean,
    validationError: ProviderValidationError?,
    saveConfirmation: ProviderSaveConfirmation?,
    onToggle: () -> Unit,
    onSave: (
        key: String,
        url: String,
        concurrency: String,
        intervalMs: String,
        chunkChars: String,
        temperature: String,
        topP: String,
        updateBaseUrl: Boolean,
    ) -> String?,
    onSaveTuning: (concurrency: String, intervalMs: String, chunkChars: String) -> String?,
    onResetTuning: () -> Unit,
    onClearFeedback: () -> Unit,
    onVerify: () -> Unit,
    onSignInChatGpt: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRequestSignOutChatGpt: () -> Unit,
    onRequestRemoveKey: () -> Unit,
    onRequestRemoveLocalConfig: () -> Unit = {},
    pricingCurrency: String = DEFAULT_PRICING_CURRENCY,
    onSaveModelPricing: (modelId: String, inputRate: String, outputRate: String) -> String? = { _, _, _ -> null },
    onRemoveModelPricing: (modelId: String) -> Unit = {},
) {
    val p = row.provider
    val dotColor = providerStatusDotColor(row, BookconverterTheme.colors)
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val expansionDuration = motion.durationOrZero(motion.expansionMs, reducedMotion)
    Card(Modifier.padding(bottom = BookconverterTheme.spacing.xs)) {
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                .semantics {
                    stateDescription = if (open) "Expandido" else "Recolhido"
                }
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "Recolher" else "Expandir",
                    onClick = onToggle,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Spacer(Modifier.width(BookconverterTheme.spacing.md))
            Column(Modifier.weight(1f)) {
                Text(
                    p.label,
                    color = BookconverterTheme.colors.textPrimary,
                    style = BookconverterTheme.typography.sectionHeading,
                )
                val (line, color) = statusLine(row)
                Text(
                    text = line,
                    color = color,
                    style = BookconverterTheme.typography.authorText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                row.baseUrl?.let {
                    val prefix = if (p == Provider.LOCAL) "Servidor" else "Gateway"
                    Text(
                        "$prefix: $it",
                        color = BookconverterTheme.colors.textTertiary,
                        style = BookconverterTheme.typography.metadataText,
                    )
                }
                if (!row.tuning.isDefault) {
                    Text(
                        providerTuningSummary(row.tuning),
                        color = BookconverterTheme.colors.textTertiary,
                        style = BookconverterTheme.typography.metadataText,
                    )
                }
                if (p.supportsPerModelPricing() && row.modelPricings.isNotEmpty()) {
                    val priceCount = row.modelPricings.size
                    val priceLabel = if (priceCount == 1) "1 modelo com preço" else "$priceCount modelos com preço"
                    Text(
                        "$priceLabel ($pricingCurrency)",
                        color = BookconverterTheme.colors.textTertiary,
                        style = BookconverterTheme.typography.metadataText,
                    )
                }
            }
            Spacer(Modifier.width(BookconverterTheme.spacing.sm))
            EditorialExpandableChevron(expanded = open)
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(expansionDuration)) + fadeIn(tween(expansionDuration)),
            exit = shrinkVertically(tween(expansionDuration)) + fadeOut(tween(expansionDuration)),
        ) {
            Column {
                if (p == Provider.CHATGPT) {
                    ChatGptFields(
                        row = row,
                        validationError = validationError,
                        saveConfirmation = saveConfirmation,
                        onSaveTuning = onSaveTuning,
                        onResetTuning = onResetTuning,
                        onClearFeedback = onClearFeedback,
                        onVerify = onVerify,
                        onSignIn = onSignInChatGpt,
                        onCancelSignIn = onCancelSignIn,
                        onRequestSignOut = onRequestSignOutChatGpt,
                    )
                } else {
                    ProviderFields(
                        row = row,
                        validationError = validationError,
                        saveConfirmation = saveConfirmation,
                        onSave = onSave,
                        onResetTuning = onResetTuning,
                        onClearFeedback = onClearFeedback,
                        onVerify = onVerify,
                        onRequestRemoveKey = onRequestRemoveKey,
                        onRequestRemoveLocalConfig = onRequestRemoveLocalConfig,
                        pricingCurrency = pricingCurrency,
                        onSaveModelPricing = onSaveModelPricing,
                        onRemoveModelPricing = onRemoveModelPricing,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChatGptFields(
    row: ProviderRow,
    validationError: ProviderValidationError?,
    saveConfirmation: ProviderSaveConfirmation?,
    onSaveTuning: (concurrency: String, intervalMs: String, chunkChars: String) -> String?,
    onResetTuning: () -> Unit,
    onClearFeedback: () -> Unit,
    onVerify: () -> Unit,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRequestSignOut: () -> Unit,
) {
    var concurrency by remember(row.maxConcurrency) { mutableStateOf(row.maxConcurrency.toString()) }
    var intervalMs by remember(row.requestIntervalMs) { mutableStateOf(row.requestIntervalMs.toString()) }
    var chunkChars by remember(row.maxChunkChars) { mutableStateOf(row.maxChunkChars.toString()) }
    var tuningExpanded by remember(row.provider) { mutableStateOf(!row.tuning.isDefault) }
    var tuningToggledByUser by remember(row.provider) { mutableStateOf(false) }

    if (!tuningToggledByUser && !row.tuning.isDefault && !tuningExpanded) {
        tuningExpanded = true
    }
    if (validationError?.isTuningError == true && !tuningExpanded) {
        tuningExpanded = true
    }

    val submitTuning: () -> Unit = {
        onSaveTuning(concurrency, intervalMs, chunkChars)
    }

    Spacer(Modifier.height(12.dp))
    Text(
        "Entre com a sua conta do ChatGPT (Go, Plus, Pro ou Business). As traduções usam a cota de Codex/trabalho " +
            "do seu plano, sem chave de API. O login abre no navegador; depois volte ao app.",
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 13.sp,
    )
    Spacer(Modifier.height(12.dp))
    when {
        row.signingIn -> {
            Text(
                "Aguardando o login no navegador…",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 15.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = onCancelSignIn,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) { Text("Cancelar", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp) }
        }
        !row.hasKey -> AppButton("Entrar com ChatGPT", modifier = Modifier.fillMaxWidth()) { onSignIn() }
        else -> {
            AdaptiveTwoColumnRow(
                spacing = 8.dp,
                first = { itemModifier ->
                    AppButton(
                        "Verificar conexão",
                        modifier = itemModifier,
                        enabled = row.check !is Check.Running,
                        secondary = true,
                    ) { onVerify() }
                },
                second = { itemModifier ->
                    AppButton("Entrar de novo", modifier = itemModifier, secondary = true) { onSignIn() }
                },
            )
            TextButton(
                onClick = onRequestSignOut,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
            ) { Text("Sair da conta", fontSize = 15.sp) }
        }
    }
    CollapsibleProviderTuningSection(
        row = row,
        expanded = tuningExpanded,
        onToggleExpanded = {
            tuningToggledByUser = true
            tuningExpanded = !tuningExpanded
        },
        concurrency = concurrency,
        onConcurrencyChange = {
            concurrency = it.filter(Char::isDigit).take(2)
            onClearFeedback()
        },
        intervalMs = intervalMs,
        onIntervalMsChange = {
            intervalMs = it.filter(Char::isDigit).take(5)
            onClearFeedback()
        },
        chunkChars = chunkChars,
        onChunkCharsChange = {
            chunkChars = it.filter(Char::isDigit).take(5)
            onClearFeedback()
        },
        errorTarget = validationError?.target,
        onDone = submitTuning,
        actionsContent = {
            AdaptiveTwoColumnRow(
                modifier = Modifier.padding(top = 12.dp),
                spacing = 8.dp,
                first = { itemModifier ->
                    AppButton("Salvar ajustes", modifier = itemModifier) {
                        submitTuning()
                    }
                },
                second = { itemModifier ->
                    AppButton("Restaurar padrões", modifier = itemModifier, secondary = true) {
                        concurrency = ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()
                        intervalMs = ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS.toString()
                        chunkChars = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS.toString()
                        onClearFeedback()
                        onResetTuning()
                    }
                },
            )
        },
    )
    ProviderFeedbackLine(
        validationError = validationError,
        saveConfirmation = saveConfirmation,
    )
}

@Composable
private fun statusLine(row: ProviderRow): Pair<String, Color> {
    val text = providerStatusLineText(row)
    val isFailed = (row.provider == Provider.CHATGPT && row.check is Check.Failed) ||
        (row.provider != Provider.CHATGPT && row.hasKey && row.check is Check.Failed)
    val color = if (isFailed && !row.signingIn) BookconverterTheme.colors.danger else BookconverterTheme.colors.textSecondary
    return text to color
}

internal fun providerStatusLineText(row: ProviderRow): String = when {
    row.signingIn -> "Aguardando o login no navegador…"
    // A failed sign-in leaves no session; its message must win over the plain "não conectado".
    row.provider == Provider.CHATGPT && row.check is Check.Failed -> row.check.message
    row.provider == Provider.CHATGPT && !row.hasKey -> "Não conectado · entrar com a conta"
    row.provider == Provider.CHATGPT ->
        "Conectado como ${row.account}" +
            ((row.check as? Check.Ok)?.let { " · ${count(it.models)} modelos" } ?: "")
    !row.hasKey -> if (row.provider == Provider.LOCAL) "Não configurado" else "Sem chave"
    else -> configuredProviderStatusText(row)
}

private fun configuredProviderStatusText(row: ProviderRow): String = when (val c = row.check) {
    Check.Idle -> when {
        row.provider == Provider.LOCAL && row.keyCount > 1 ->
            "Servidor salvo · ${row.keyCount} chaves · verificar conexão"
        row.provider == Provider.LOCAL -> "Servidor salvo · verificar conexão"
        row.keyCount > 1 -> "${row.keyCount} chaves salvas · verificar conexão"
        else -> "Chave salva · verificar conexão"
    }
    Check.Running -> "Verificando…"
    is Check.Ok -> if (row.keyCount > 1) {
        "Conectado · ${row.keyCount} chaves · ${count(c.models)} modelos"
    } else {
        "Conectado · ${count(c.models)} modelos"
    }
    is Check.Failed -> c.message
}

internal fun apiKeySupportingText(
    rawKey: String,
    isLocal: Boolean,
): String {
    val parsedKeyCount = parseApiKeys(rawKey).size
    if (parsedKeyCount == 0) {
        return if (isLocal) {
            "Opcional. Se o servidor exigir autenticação, informe uma ou mais chaves separadas por vírgula ou quebra de linha."
        } else {
            "Separe várias chaves por vírgula ou quebra de linha para rotação automática em caso de limite ou erro."
        }
    }
    val countLabel = if (parsedKeyCount == 1) {
        "1 chave pronta para salvar"
    } else {
        "$parsedKeyCount chaves prontas para salvar"
    }
    val separatorHint = if (isLocal) {
        "Opcional · Separe várias chaves por vírgula ou quebra de linha"
    } else {
        "Separe várias chaves por vírgula ou quebra de linha"
    }
    return "$countLabel · $separatorHint"
}

@Composable
internal fun ProviderFields(
    row: ProviderRow,
    validationError: ProviderValidationError?,
    saveConfirmation: ProviderSaveConfirmation?,
    onSave: (
        key: String,
        url: String,
        concurrency: String,
        intervalMs: String,
        chunkChars: String,
        temperature: String,
        topP: String,
        updateBaseUrl: Boolean,
    ) -> String?,
    onResetTuning: () -> Unit,
    onClearFeedback: () -> Unit,
    onVerify: () -> Unit,
    onRequestRemoveKey: () -> Unit,
    onRequestRemoveLocalConfig: () -> Unit = {},
    pricingCurrency: String = DEFAULT_PRICING_CURRENCY,
    onSaveModelPricing: (modelId: String, inputRate: String, outputRate: String) -> String? = { _, _, _ -> null },
    onRemoveModelPricing: (modelId: String) -> Unit = {},
) {
    val p = row.provider
    val isLocal = p == Provider.LOCAL
    val focusManager = LocalFocusManager.current
    // Typed key lives only here: plain remember, never rememberSaveable, so it stays out of saved instance state.
    var key by remember(p) { mutableStateOf("") }
    var url by remember(p) { mutableStateOf(row.baseUrl ?: if (isLocal) p.defaultBase else "") }
    var urlDirty by remember(p) { mutableStateOf(false) }
    var syncedBaseUrl by remember(p) { mutableStateOf(row.baseUrl) }
    if (row.baseUrl != syncedBaseUrl) {
        syncedBaseUrl = row.baseUrl
        if (!urlDirty) {
            url = row.baseUrl ?: if (isLocal) p.defaultBase else ""
        }
    }

    var concurrency by remember(row.maxConcurrency) { mutableStateOf(row.maxConcurrency.toString()) }
    var intervalMs by remember(row.requestIntervalMs) { mutableStateOf(row.requestIntervalMs.toString()) }
    var chunkChars by remember(row.maxChunkChars) { mutableStateOf(row.maxChunkChars.toString()) }
    var temperature by remember(row.temperature) { mutableStateOf(row.temperature?.toString().orEmpty()) }
    var topP by remember(row.topP) { mutableStateOf(row.topP?.toString().orEmpty()) }
    var tuningExpanded by remember(p) { mutableStateOf(!row.tuning.isDefault) }
    var tuningToggledByUser by remember(p) { mutableStateOf(false) }

    if (!tuningToggledByUser && !row.tuning.isDefault && !tuningExpanded) {
        tuningExpanded = true
    }
    if (validationError?.isTuningError == true && !tuningExpanded) {
        tuningExpanded = true
    }

    val submit: () -> Unit = {
        val updateBaseUrl = row.loaded || urlDirty || url.isNotBlank()
        val err = onSave(key, url, concurrency, intervalMs, chunkChars, temperature, topP, updateBaseUrl)
        if (err == null) {
            key = ""
            urlDirty = false
        }
    }

    Spacer(Modifier.height(16.dp))
    SecretTextField(
        value = key,
        onValueChange = {
            key = it
            onClearFeedback()
        },
        label = if (isLocal) "Chave de API (opcional)" else "Chave de API",
        placeholder = when {
            row.keyCount > 1 -> "${row.keyCount} chaves salvas — deixe em branco para manter"
            row.hasStoredKey -> "Salva — deixe em branco para manter"
            isLocal -> "Opcional — deixe em branco se não precisar"
            else -> "Cole uma ou mais chaves (vírgula ou quebra de linha)"
        },
        isError = validationError?.target == ProviderFieldErrorTarget.API_KEY,
        imeAction = ImeAction.Default,
        keyboardActions = KeyboardActions.Default,
        singleLine = false,
        maxLines = 4,
        supportingText = {
            Text(
                apiKeySupportingText(rawKey = key, isLocal = isLocal),
                color = BookconverterTheme.colors.textTertiary,
                fontSize = 12.sp,
            )
        },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = url,
        onValueChange = {
            url = it
            urlDirty = true
            onClearFeedback()
        },
        label = { Text(if (isLocal) "URL do servidor" else "URL base (opcional)") },
        placeholder = { Text(p.defaultBase) },
        isError = validationError?.target == ProviderFieldErrorTarget.BASE_URL,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = if (tuningExpanded) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onNext = { focusManager.moveFocus(FocusDirection.Down) },
            onDone = {
                focusManager.clearFocus()
                submit()
            },
        ),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = if (isLocal) {
            "Compatível com Ollama, LM Studio e servidores OpenAI locais. HTTP permitido apenas para localhost, .local e IPs privados de LAN; endereços públicos exigem HTTPS."
        } else {
            "Para Cloudflare AI Gateway ou endpoints compatíveis. OpenAI, OpenRouter e Gemini incluem a versão (/v1, /v1beta); Anthropic não."
        },
        color = BookconverterTheme.colors.textTertiary,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
    CollapsibleProviderTuningSection(
        row = row,
        expanded = tuningExpanded,
        onToggleExpanded = {
            tuningToggledByUser = true
            tuningExpanded = !tuningExpanded
        },
        concurrency = concurrency,
        onConcurrencyChange = {
            concurrency = it.filter(Char::isDigit).take(2)
            onClearFeedback()
        },
        intervalMs = intervalMs,
        onIntervalMsChange = {
            intervalMs = it.filter(Char::isDigit).take(5)
            onClearFeedback()
        },
        chunkChars = chunkChars,
        onChunkCharsChange = {
            chunkChars = it.filter(Char::isDigit).take(5)
            onClearFeedback()
        },
        showSampling = true,
        temperature = temperature,
        onTemperatureChange = {
            temperature = filterDecimalInput(it)
            onClearFeedback()
        },
        topP = topP,
        onTopPChange = {
            topP = filterDecimalInput(it)
            onClearFeedback()
        },
        errorTarget = validationError?.target,
        onDone = submit,
        actionsContent = {
            TextButton(
                onClick = {
                    concurrency = ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()
                    intervalMs = ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS.toString()
                    chunkChars = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS.toString()
                    temperature = ""
                    topP = ""
                    onClearFeedback()
                    onResetTuning()
                },
                modifier = Modifier
                    .padding(top = 4.dp)
                    .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) { Text("Restaurar padrões", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp) }
        },
    )
    AdaptiveTwoColumnRow(
        modifier = Modifier.padding(top = 12.dp),
        spacing = 8.dp,
        first = { itemModifier ->
            AppButton("Salvar", modifier = itemModifier) {
                focusManager.clearFocus()
                submit()
            }
        },
        second = { itemModifier ->
            AppButton(
                "Verificar conexão",
                modifier = itemModifier,
                enabled = row.hasKey && row.check !is Check.Running,
                secondary = true,
            ) { onVerify() }
        },
    )
    ProviderFeedbackLine(
        validationError = validationError,
        saveConfirmation = saveConfirmation,
    )
    if (p.supportsPerModelPricing()) {
        CollapsibleModelPricingSection(
            row = row,
            currency = pricingCurrency,
            onSavePricing = onSaveModelPricing,
            onRemovePricing = onRemoveModelPricing,
        )
    }
    if (row.hasStoredKey) {
        TextButton(
            onClick = onRequestRemoveKey,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
        ) { Text(if (row.keyCount > 1) "Remover chaves (${row.keyCount})" else "Remover chave", fontSize = 15.sp) }
    }
    if (isLocal && row.hasKey) {
        TextButton(
            onClick = onRequestRemoveLocalConfig,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
        ) { Text("Remover servidor", fontSize = 15.sp) }
    }
}

@Composable
private fun ProviderFeedbackLine(
    validationError: ProviderValidationError?,
    saveConfirmation: ProviderSaveConfirmation?,
) {
    when {
        validationError != null -> {
            Text(
                text = validationError.message,
                color = BookconverterTheme.colors.danger,
                fontSize = 13.sp,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        saveConfirmation != null -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "✓",
                    color = BookconverterTheme.colors.positive,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = saveConfirmation.message,
                    color = BookconverterTheme.colors.positive,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun providerTuningSummary(tuning: ProviderTuning): String = buildList {
    add("${tuning.maxConcurrency} paralelas")
    add("${tuning.requestIntervalMs} ms")
    add("${tuning.maxChunkChars} caracteres")
    tuning.temperature?.let { add("temp $it") }
    tuning.topP?.let { add("top-p $it") }
}.joinToString(" · ")

private fun filterDecimalInput(raw: String): String = raw.filter { it.isDigit() || it == '.' || it == ',' }.take(6)

@Composable
private fun CollapsibleProviderTuningSection(
    row: ProviderRow,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    concurrency: String,
    onConcurrencyChange: (String) -> Unit,
    intervalMs: String,
    onIntervalMsChange: (String) -> Unit,
    chunkChars: String,
    onChunkCharsChange: (String) -> Unit,
    showSampling: Boolean = false,
    temperature: String = "",
    onTemperatureChange: (String) -> Unit = {},
    topP: String = "",
    onTopPChange: (String) -> Unit = {},
    errorTarget: ProviderFieldErrorTarget?,
    onDone: () -> Unit,
    actionsContent: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val subtitle = if (row.tuning.isDefault) {
        "Padrões ativos"
    } else {
        providerTuningSummary(row.tuning)
    }

    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BookconverterTheme.colors.field)
            .border(1.dp, BookconverterTheme.colors.stroke, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clip(shape)
                .semantics {
                    stateDescription = if (expanded) "Expandido" else "Recolhido"
                }
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Recolher" else "Expandir",
                    onClick = onToggleExpanded,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Desempenho e ritmo",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            EditorialExpandableChevron(expanded = expanded)
        }
        val motion = BookconverterTheme.motion
        val reducedMotion = rememberReducedMotionEnabled()
        val expansionDuration = motion.durationOrZero(motion.expansionMs, reducedMotion)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(expansionDuration)) + fadeIn(tween(expansionDuration)),
            exit = shrinkVertically(tween(expansionDuration)) + fadeOut(tween(expansionDuration)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            ) {
                ProviderTuningFields(
                    concurrency = concurrency,
                    onConcurrencyChange = onConcurrencyChange,
                    intervalMs = intervalMs,
                    onIntervalMsChange = onIntervalMsChange,
                    chunkChars = chunkChars,
                    onChunkCharsChange = onChunkCharsChange,
                    showSampling = showSampling,
                    temperature = temperature,
                    onTemperatureChange = onTemperatureChange,
                    topP = topP,
                    onTopPChange = onTopPChange,
                    errorTarget = errorTarget,
                    onDone = onDone,
                )
                actionsContent()
            }
        }
    }
}

@Composable
private fun ProviderTuningFields(
    concurrency: String,
    onConcurrencyChange: (String) -> Unit,
    intervalMs: String,
    onIntervalMsChange: (String) -> Unit,
    chunkChars: String,
    onChunkCharsChange: (String) -> Unit,
    showSampling: Boolean = false,
    temperature: String = "",
    onTemperatureChange: (String) -> Unit = {},
    topP: String = "",
    onTopPChange: (String) -> Unit = {},
    errorTarget: ProviderFieldErrorTarget?,
    onDone: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Text(
        "Use 1 paralela e intervalo positivo em planos gratuitos para evitar limites de taxa; aumente para endpoints pagos ou locais. O tamanho do bloco vale para novas traduções.",
        color = BookconverterTheme.colors.textTertiary,
        fontSize = 12.sp,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = concurrency,
        onValueChange = onConcurrencyChange,
        label = { Text("Requisições paralelas (${ProviderTuning.MIN_CONCURRENCY}–${ProviderTuning.MAX_CONCURRENCY})") },
        placeholder = { Text(ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()) },
        isError = errorTarget == ProviderFieldErrorTarget.CONCURRENCY,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = intervalMs,
        onValueChange = onIntervalMsChange,
        label = { Text("Intervalo entre requisições (ms, ${ProviderTuning.MIN_REQUEST_INTERVAL_MS}–${ProviderTuning.MAX_REQUEST_INTERVAL_MS})") },
        placeholder = { Text(ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS.toString()) },
        isError = errorTarget == ProviderFieldErrorTarget.INTERVAL_MS,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = chunkChars,
        onValueChange = onChunkCharsChange,
        label = { Text("Tamanho do bloco (${ProviderTuning.MIN_CHUNK_CHARS}–${ProviderTuning.MAX_CHUNK_CHARS} caracteres)") },
        placeholder = { Text(ProviderTuning.DEFAULT_MAX_CHUNK_CHARS.toString()) },
        isError = errorTarget == ProviderFieldErrorTarget.CHUNK_CHARS,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = if (showSampling) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onNext = { focusManager.moveFocus(FocusDirection.Down) },
            onDone = {
                focusManager.clearFocus()
                onDone()
            },
        ),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    if (showSampling) {
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = temperature,
            onValueChange = onTemperatureChange,
            label = { Text("Temperatura (${ProviderTuning.MIN_TEMPERATURE}–${ProviderTuning.MAX_TEMPERATURE}, opcional)") },
            placeholder = { Text("Padrão do modelo") },
            isError = errorTarget == ProviderFieldErrorTarget.TEMPERATURE,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
            singleLine = true,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = topP,
            onValueChange = onTopPChange,
            label = { Text("Top-p (${ProviderTuning.MIN_TOP_P}–${ProviderTuning.MAX_TOP_P}, opcional)") },
            placeholder = { Text("Padrão do modelo") },
            isError = errorTarget == ProviderFieldErrorTarget.TOP_P,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    focusManager.clearFocus()
                    onDone()
                },
            ),
            singleLine = true,
            colors = bookconverterTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Opcional. Deixe em branco para usar o padrão do modelo. Na Anthropic, a temperatura fica limitada a 0–1 e a amostragem é omitida quando o esforço está ativo.",
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun AppButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    onClick: () -> Unit,
) {
    PrimaryButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        minHeight = 56.dp,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (secondary) BookconverterTheme.colors.field else BookconverterTheme.colors.accent,
            contentColor = if (secondary) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.onAccent,
            disabledContainerColor = BookconverterTheme.colors.field,
            disabledContentColor = BookconverterTheme.colors.textTertiary,
        ),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PricingCurrencyCard(
    currency: String,
    error: String?,
    onSelectCurrency: (String) -> String?,
    onClearError: () -> Unit,
) {
    var customCode by remember(currency) { mutableStateOf(currency) }
    Card(Modifier.padding(bottom = BookconverterTheme.spacing.sm)) {
        Text(
            "Moeda para estimativas e tetos",
            color = BookconverterTheme.colors.textPrimary,
            style = BookconverterTheme.typography.sectionHeading,
        )
        Text(
            "Usada nos preços por 1M de tokens que você configurar em cada provedor na nuvem. Nenhum preço é fixado no app.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            COMMON_PRICING_CURRENCIES.forEach { code ->
                val selected = currency == code
                M3Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field,
                    border = BorderStroke(
                        1.dp,
                        if (selected) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
                        .clickable(role = Role.RadioButton) {
                            customCode = code
                            onSelectCurrency(code)
                        },
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = code,
                            color = if (selected) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = customCode,
                onValueChange = { next ->
                    customCode = next.filter(Char::isLetter).uppercase().take(3)
                    onClearError()
                },
                label = { Text("Código ISO (3 letras)") },
                placeholder = { Text(DEFAULT_PRICING_CURRENCY) },
                isError = error != null,
                singleLine = true,
                colors = bookconverterTextFieldColors(),
                modifier = Modifier.weight(1f),
            )
            AppButton(
                label = "Aplicar",
                secondary = true,
                enabled = customCode.length == 3 && customCode != currency,
            ) {
                onSelectCurrency(customCode)
            }
        }
        if (error != null) {
            Text(
                text = error,
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun CollapsibleModelPricingSection(
    row: ProviderRow,
    currency: String,
    onSavePricing: (modelId: String, inputRate: String, outputRate: String) -> String?,
    onRemovePricing: (modelId: String) -> Unit,
) {
    var expanded by remember(row.provider) { mutableStateOf(false) }
    var modelIdInput by remember(row.provider) { mutableStateOf("") }
    var inputRateInput by remember(row.provider) { mutableStateOf("") }
    var outputRateInput by remember(row.provider) { mutableStateOf("") }
    var pricingError by remember(row.provider) { mutableStateOf<String?>(null) }
    var pricingSaved by remember(row.provider) { mutableStateOf<String?>(null) }

    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val expansionDuration = motion.durationOrZero(motion.expansionMs, reducedMotion)

    Spacer(Modifier.height(12.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight)
            .semantics {
                stateDescription = if (expanded) "Expandido" else "Recolhido"
            }
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "Recolher preços por modelo" else "Expandir preços por modelo",
                onClick = { expanded = !expanded },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "Preços por modelo (por 1M tokens)",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (row.modelPricings.isEmpty()) {
                    "Opcional · sem preços configurados"
                } else {
                    "${row.modelPricings.size} modelo(s) configurado(s) em $currency"
                },
                color = BookconverterTheme.colors.textTertiary,
                fontSize = 12.sp,
            )
        }
        EditorialExpandableChevron(expanded = expanded)
    }

    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(expansionDuration)) + fadeIn(tween(expansionDuration)),
        exit = shrinkVertically(tween(expansionDuration)) + fadeOut(tween(expansionDuration)),
    ) {
        Column(Modifier.padding(top = 8.dp)) {
            if (row.modelPricings.isNotEmpty()) {
                row.modelPricings.forEach { (savedModel, pricing) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = savedModel,
                                color = BookconverterTheme.colors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Entrada ${formatMoney(pricing.inputPerMillion, currency)} · Saída ${formatMoney(pricing.outputPerMillion, currency)} / 1M",
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(
                            onClick = {
                                modelIdInput = savedModel
                                inputRateInput = formatRateInput(pricing.inputPerMillion)
                                outputRateInput = formatRateInput(pricing.outputPerMillion)
                                pricingError = null
                                pricingSaved = null
                            },
                            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                        ) {
                            Text("Editar", fontSize = 13.sp)
                        }
                        TextButton(
                            onClick = {
                                onRemovePricing(savedModel)
                                pricingError = null
                                pricingSaved = "Preço removido para $savedModel."
                            },
                            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
                        ) {
                            Text("Remover", fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            OutlinedTextField(
                value = modelIdInput,
                onValueChange = {
                    modelIdInput = it
                    pricingError = null
                    pricingSaved = null
                },
                label = { Text("Modelo (ex.: gpt-4.1-mini)") },
                singleLine = true,
                colors = bookconverterTextFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            AdaptiveTwoColumnRow(
                spacing = 8.dp,
                first = { itemModifier ->
                    OutlinedTextField(
                        value = inputRateInput,
                        onValueChange = {
                            inputRateInput = it
                            pricingError = null
                            pricingSaved = null
                        },
                        label = { Text("Entrada ($currency/1M)") },
                        placeholder = { Text("0.40") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        colors = bookconverterTextFieldColors(),
                        modifier = itemModifier,
                    )
                },
                second = { itemModifier ->
                    OutlinedTextField(
                        value = outputRateInput,
                        onValueChange = {
                            outputRateInput = it
                            pricingError = null
                            pricingSaved = null
                        },
                        label = { Text("Saída ($currency/1M)") },
                        placeholder = { Text("1.60") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        colors = bookconverterTextFieldColors(),
                        modifier = itemModifier,
                    )
                },
            )
            Spacer(Modifier.height(8.dp))
            AppButton(
                label = "Salvar preço do modelo",
                secondary = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val err = onSavePricing(modelIdInput, inputRateInput, outputRateInput)
                if (err != null) {
                    pricingError = err
                    pricingSaved = null
                } else {
                    val savedName = modelIdInput.trim()
                    modelIdInput = ""
                    inputRateInput = ""
                    outputRateInput = ""
                    pricingError = null
                    pricingSaved = "Preço salvo para $savedName."
                }
            }
            if (pricingError != null) {
                Text(
                    text = pricingError.orEmpty(),
                    color = BookconverterTheme.colors.danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else if (pricingSaved != null) {
                Text(
                    text = pricingSaved.orEmpty(),
                    color = BookconverterTheme.colors.positive,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}
