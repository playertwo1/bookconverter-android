package io.github.playertwo1.bookconverter.ui.settings

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.data.ProviderTuning
import io.github.playertwo1.bookconverter.data.defaultBase
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveTwoColumnRow
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DestructiveConfirmDialog
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@Composable
fun ProvidersScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: ProvidersViewModel = viewModel { ProvidersViewModel(app) }
    val rows by vm.rows.collectAsStateWithLifecycle()
    // Stores the provider name only, so the open card survives recreation without holding any key.
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmChatGptSignOut by rememberSaveable { mutableStateOf(false) }
    // Stores only the provider enum name so dialog state never holds raw keys or tokens.
    var providerNameToRemoveKey by rememberSaveable { mutableStateOf<String?>(null) }

    AdaptiveInsetContainer {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clickable(role = Role.Button, onClickLabel = "Voltar", onClick = onBack)
                        .semantics { contentDescription = "Voltar" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("‹", fontSize = 28.sp, color = BookconverterTheme.colors.textPrimary)
                }
                Text("Provedores de IA", fontSize = 17.sp, color = BookconverterTheme.colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(16.dp))
            rows.forEach { row ->
                val open = expanded == row.provider.name
                ProviderCard(
                    row = row,
                    open = open,
                    onToggle = { expanded = if (open) null else row.provider.name },
                    vm = vm,
                    onRequestSignOutChatGpt = { confirmChatGptSignOut = true },
                    onRequestRemoveKey = { providerNameToRemoveKey = it.name },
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

    providerNameToRemoveKey?.let { providerName ->
        val targetProvider = Provider.entries.firstOrNull { it.name == providerName }
        val targetRow = targetProvider?.let { p -> rows.firstOrNull { it.provider == p && it.hasKey } }
        if (targetProvider != null && targetRow != null) {
            DestructiveConfirmDialog(
                title = "Remover chave de API?",
                message = "Deseja remover a chave de API salva para ${targetProvider.label}?",
                secondaryMessage = "As traduções com ${targetProvider.label} ficarão indisponíveis até que você salve uma nova chave.",
                confirmLabel = "Remover chave",
                onConfirm = {
                    providerNameToRemoveKey = null
                    vm.removeKey(targetProvider)
                },
                onDismiss = { providerNameToRemoveKey = null },
            )
        }
    }
}

@Composable
private fun ProviderCard(
    row: ProviderRow,
    open: Boolean,
    onToggle: () -> Unit,
    vm: ProvidersViewModel,
    onRequestSignOutChatGpt: () -> Unit,
    onRequestRemoveKey: (Provider) -> Unit,
) {
    val p = row.provider
    Card(Modifier.padding(bottom = 8.dp)) {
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
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (row.check is Check.Ok) BookconverterTheme.colors.positive else BookconverterTheme.colors.accent))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(p.label, color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                val (line, color) = statusLine(row)
                Text(line, color = color, fontSize = 13.sp)
                row.baseUrl?.let { Text("Gateway: $it", color = BookconverterTheme.colors.textTertiary, fontSize = 12.sp) }
                if (!row.tuning.isDefault) {
                    Text(
                        "${row.maxConcurrency} paralelas · ${row.requestIntervalMs} ms · ${row.maxChunkChars} caracteres",
                        color = BookconverterTheme.colors.textTertiary,
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = if (open) "▴" else "▾",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 16.sp,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        if (open) {
            if (p == Provider.CHATGPT) {
                ChatGptFields(row, vm, onRequestSignOut = onRequestSignOutChatGpt)
            } else {
                ProviderFields(row, vm, onRequestRemoveKey = { onRequestRemoveKey(p) })
            }
        }
    }
}

@Composable
private fun ChatGptFields(row: ProviderRow, vm: ProvidersViewModel, onRequestSignOut: () -> Unit) {
    var concurrency by remember(row.maxConcurrency) { mutableStateOf(row.maxConcurrency.toString()) }
    var intervalMs by remember(row.requestIntervalMs) { mutableStateOf(row.requestIntervalMs.toString()) }
    var chunkChars by remember(row.maxChunkChars) { mutableStateOf(row.maxChunkChars.toString()) }
    var tuningError by remember { mutableStateOf<String?>(null) }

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
            Text("Aguardando o login no navegador…", color = BookconverterTheme.colors.textPrimary, fontSize = 15.sp)
            TextButton(
                onClick = vm::cancelSignIn,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            ) { Text("Cancelar", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp) }
        }
        !row.hasKey -> AppButton("Entrar com ChatGPT", modifier = Modifier.fillMaxWidth()) { vm.signInChatGpt() }
        else -> {
            AdaptiveTwoColumnRow(
                spacing = 8.dp,
                first = { itemModifier ->
                    AppButton(
                        "Verificar conexão",
                        modifier = itemModifier,
                        enabled = row.check !is Check.Running,
                        secondary = true,
                    ) { vm.verify(Provider.CHATGPT) }
                },
                second = { itemModifier ->
                    AppButton("Entrar de novo", modifier = itemModifier, secondary = true) { vm.signInChatGpt() }
                },
            )
            TextButton(
                onClick = onRequestSignOut,
                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
            ) { Text("Sair da conta", fontSize = 15.sp) }
        }
    }
    ProviderTuningFields(
        concurrency = concurrency,
        onConcurrencyChange = {
            concurrency = it.filter(Char::isDigit).take(2)
            tuningError = null
        },
        intervalMs = intervalMs,
        onIntervalMsChange = {
            intervalMs = it.filter(Char::isDigit).take(5)
            tuningError = null
        },
        chunkChars = chunkChars,
        onChunkCharsChange = {
            chunkChars = it.filter(Char::isDigit).take(5)
            tuningError = null
        },
    )
    AdaptiveTwoColumnRow(
        modifier = Modifier.padding(top = 12.dp),
        spacing = 8.dp,
        first = { itemModifier ->
            AppButton("Salvar ajustes", modifier = itemModifier) {
                tuningError = vm.saveTuning(Provider.CHATGPT, concurrency, intervalMs, chunkChars)
            }
        },
        second = { itemModifier ->
            AppButton("Restaurar padrões", modifier = itemModifier, secondary = true) {
                concurrency = ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()
                intervalMs = ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS.toString()
                chunkChars = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS.toString()
                tuningError = null
                vm.resetTuning(Provider.CHATGPT)
            }
        },
    )
    tuningError?.let {
        Text(it, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun statusLine(row: ProviderRow): Pair<String, Color> = when {
    row.signingIn -> "Aguardando o login no navegador…" to BookconverterTheme.colors.textSecondary
    // A failed sign-in leaves no session; its message must win over the plain "não conectado".
    row.provider == Provider.CHATGPT && row.check is Check.Failed -> (row.check as Check.Failed).message to BookconverterTheme.colors.danger
    row.provider == Provider.CHATGPT && !row.hasKey -> "Não conectado · entrar com a conta" to BookconverterTheme.colors.textSecondary
    row.provider == Provider.CHATGPT ->
        "Conectado como ${row.account}" +
            ((row.check as? Check.Ok)?.let { " · ${count(it.models)} modelos" } ?: "") to BookconverterTheme.colors.textSecondary
    !row.hasKey -> "Sem chave" to BookconverterTheme.colors.textSecondary
    else -> when (val c = row.check) {
        Check.Idle -> "Chave salva · verificar conexão" to BookconverterTheme.colors.textSecondary
        Check.Running -> "Verificando…" to BookconverterTheme.colors.textSecondary
        is Check.Ok -> "Conectado · ${count(c.models)} modelos" to BookconverterTheme.colors.textSecondary
        is Check.Failed -> c.message to BookconverterTheme.colors.danger
    }
}

@Composable
private fun ProviderFields(row: ProviderRow, vm: ProvidersViewModel, onRequestRemoveKey: () -> Unit) {
    val p = row.provider
    // Typed key lives only here: plain remember, never rememberSaveable, so it stays out of saved instance state.
    var key by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(row.baseUrl.orEmpty()) }
    var concurrency by remember(row.maxConcurrency) { mutableStateOf(row.maxConcurrency.toString()) }
    var intervalMs by remember(row.requestIntervalMs) { mutableStateOf(row.requestIntervalMs.toString()) }
    var chunkChars by remember(row.maxChunkChars) { mutableStateOf(row.maxChunkChars.toString()) }
    var error by remember { mutableStateOf<String?>(null) }

    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("Chave de API") },
        placeholder = { Text(if (row.hasKey) "Salva — deixe em branco para manter" else "Cole sua chave") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("URL base (opcional)") },
        placeholder = { Text(p.defaultBase) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        "Para Cloudflare AI Gateway ou endpoints compatíveis. OpenAI, OpenRouter e Gemini incluem a versão (/v1, /v1beta); Anthropic não.",
        color = BookconverterTheme.colors.textTertiary,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
    ProviderTuningFields(
        concurrency = concurrency,
        onConcurrencyChange = {
            concurrency = it.filter(Char::isDigit).take(2)
            error = null
        },
        intervalMs = intervalMs,
        onIntervalMsChange = {
            intervalMs = it.filter(Char::isDigit).take(5)
            error = null
        },
        chunkChars = chunkChars,
        onChunkCharsChange = {
            chunkChars = it.filter(Char::isDigit).take(5)
            error = null
        },
    )
    AdaptiveTwoColumnRow(
        modifier = Modifier.padding(top = 12.dp),
        spacing = 8.dp,
        first = { itemModifier ->
            AppButton("Salvar", modifier = itemModifier) {
                val err = vm.save(p, key, url, concurrency, intervalMs, chunkChars)
                error = err
                if (err == null) key = ""
            }
        },
        second = { itemModifier ->
            AppButton(
                "Verificar conexão",
                modifier = itemModifier,
                enabled = row.hasKey && row.check !is Check.Running,
                secondary = true,
            ) { vm.verify(p) }
        },
    )
    error?.let { Text(it, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
    TextButton(
        onClick = {
            concurrency = ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()
            intervalMs = ProviderTuning.DEFAULT_REQUEST_INTERVAL_MS.toString()
            chunkChars = ProviderTuning.DEFAULT_MAX_CHUNK_CHARS.toString()
            error = null
            vm.resetTuning(p)
        },
        modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
    ) { Text("Restaurar padrões", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp) }
    if (row.hasKey) {
        TextButton(
            onClick = onRequestRemoveKey,
            modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
            colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.danger),
        ) { Text("Remover chave", fontSize = 15.sp) }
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
) {
    Spacer(Modifier.height(16.dp))
    Text(
        "Desempenho e ritmo",
        color = BookconverterTheme.colors.textPrimary,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        "Use 1 paralela e intervalo positivo em planos gratuitos para evitar limites de taxa; aumente para endpoints pagos ou locais. O tamanho do bloco vale para novas traduções.",
        color = BookconverterTheme.colors.textTertiary,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = concurrency,
        onValueChange = onConcurrencyChange,
        label = { Text("Requisições paralelas (${ProviderTuning.MIN_CONCURRENCY}–${ProviderTuning.MAX_CONCURRENCY})") },
        placeholder = { Text(ProviderTuning.DEFAULT_MAX_CONCURRENCY.toString()) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        colors = bookconverterTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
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
