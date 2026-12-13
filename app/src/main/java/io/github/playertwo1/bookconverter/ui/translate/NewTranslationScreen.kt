package io.github.playertwo1.bookconverter.ui.translate

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.text.Html
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.core.metadata.parseNamedItems
import io.github.playertwo1.bookconverter.core.provider.EFFORT_LEVELS
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Estimate
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.formatSourceAttribution
import io.github.playertwo1.bookconverter.data.label
import io.github.playertwo1.bookconverter.data.privacyUrl
import io.github.playertwo1.bookconverter.data.shortLabel
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.ui.series.BookMetadataLookupDialog
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewTranslationScreen(
    bookId: Long,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onStarted: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: NewTranslationViewModel = viewModel(key = "translate-$bookId") { NewTranslationViewModel(app, bookId) }
    val state by vm.state.collectAsStateWithLifecycle()
    // Keys may have been added or removed on the providers screen.
    LifecycleResumeEffect(Unit) {
        vm.refreshProviders()
        onPauseOrDispose { }
    }
    var showSheet by remember { mutableStateOf(false) }
    var showSeriesSheet by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current

    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        vm.startTranslation(onStarted = onStarted)
    }

    val onStartClick = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                vm.startTranslation(onStarted = onStarted)
            }
        } else {
            vm.startTranslation(onStarted = onStarted)
        }
    }

    val err = state.loadError
    val book = state.book
    val chunks = state.chunks

    Column(
        Modifier
            .fillMaxSize()
            .background(BookconverterTheme.colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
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
            Text("Nova tradução", fontSize = 17.sp, color = BookconverterTheme.colors.textPrimary, fontWeight = FontWeight.SemiBold)
        }

        if (err != null) {
            Text(err, color = BookconverterTheme.colors.danger, modifier = Modifier.padding(top = 24.dp))
        } else if (book == null || chunks == null) {
            Column(
                Modifier.fillMaxWidth().padding(top = 96.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = BookconverterTheme.colors.accent)
                Spacer(Modifier.height(12.dp))
                Text("Lendo o livro…", color = BookconverterTheme.colors.textSecondary)
            }
        } else {
            Spacer(Modifier.height(16.dp))
            Card {
                Box(Modifier.size(8.dp).clip(CircleShape).background(BookconverterTheme.colors.accent))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        book.title,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "Inglês → Português (Brasil) · ${count(chunks.size)} trechos",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                }
            }

            BookMetadataCard(
                book = book,
                fetchState = state.metadataFetch,
                onRetry = vm::retryAutoMetadataFetch,
                onOpenManualLookup = vm::openMetadataLookup,
                modifier = Modifier.padding(top = 12.dp),
            )

            SectionTitle("Série e Glossário")
            val selectedSeriesSummary = state.selectedSeries
            Card(onClick = { showSeriesSheet = true }) {
                Column(Modifier.weight(1f)) {
                    if (selectedSeriesSummary != null) {
                        Text(
                            selectedSeriesSummary.series.name,
                            color = BookconverterTheme.colors.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val termText = "${count(selectedSeriesSummary.termCount)} ${if (selectedSeriesSummary.termCount == 1) "termo" else "termos"}"
                        val versionText = "v${selectedSeriesSummary.series.glossaryVersion}"
                        val styleText = if (selectedSeriesSummary.series.styleNotes.isNotBlank()) " · com estilo" else ""
                        Text(
                            "$termText · Glossário $versionText$styleText",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    } else {
                        Text(
                            "Sem série",
                            color = BookconverterTheme.colors.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Nenhum termo de glossário ou estilo aplicado",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 17.sp)
            }

            SectionTitle("Provedor de IA")
            if (state.available.isEmpty()) {
                Card(onClick = onOpenProviders) {
                    Column(Modifier.weight(1f)) {
                        Text("Nenhuma chave salva", color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text("Adicione uma chave em Provedores de IA", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                    }
                    Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 17.sp)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.available.forEach { p ->
                        Chip(
                            label = p.shortLabel,
                            selected = state.provider == p,
                            enabled = true,
                            onClick = { vm.selectProvider(p) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                TextButton(onClick = onOpenProviders) {
                    Text("Configurar provedores", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                }
            }

            val provider = state.provider
            if (provider != null) {
                Text("Modelo", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(top = 16.dp))
                when (val m = state.models) {
                    Models.Idle, Models.Loading -> Row(
                        Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = BookconverterTheme.colors.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Carregando modelos…", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                    }
                    is Models.Failed -> {
                        Text(m.message, color = BookconverterTheme.colors.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                        TextButton(onClick = vm::retryModels) {
                            Text("Tentar de novo", color = BookconverterTheme.colors.accent, fontSize = 13.sp)
                        }
                    }
                    is Models.Ready -> if (m.ids.isEmpty()) {
                        Text(
                            "Nenhum modelo de texto disponível para esta chave.",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        Card(onClick = { showSheet = true }) {
                            Text(
                                state.model ?: "Selecionar modelo compatível",
                                color = BookconverterTheme.colors.textPrimary,
                                fontSize = 17.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 17.sp)
                        }
                    }
                }
            }

            if (state.model != null) {
                Text("Esforço de tradução", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(top = 16.dp))
                val efforts: List<String?> = listOf(null) + EFFORT_LEVELS
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    efforts.forEach { e ->
                        Chip(
                            label = effortLabel(e),
                            selected = state.effort == e,
                            enabled = e == null || e !in state.rejectedEfforts,
                            onClick = { vm.selectEffort(e) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Text(
                    "Padrão deixa o provedor decidir. Níveis que o modelo recusar ficam indisponíveis.",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )

                Card(
                    modifier = Modifier.padding(top = 16.dp),
                    onClick = if (state.supportsBatch) { { vm.setUseBatchMode(!state.useBatchMode) } } else null,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Modo econômico (Batch API)",
                            color = if (state.supportsBatch) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Custo menor em lote assíncrono (até 24h). Disponível apenas com chave API (OpenAI, Anthropic, Gemini).",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Switch(
                        checked = state.useBatchMode && state.supportsBatch,
                        onCheckedChange = if (state.supportsBatch) { { vm.setUseBatchMode(it) } } else null,
                        enabled = state.supportsBatch,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BookconverterTheme.colors.textPrimary,
                            checkedTrackColor = BookconverterTheme.colors.accent,
                            uncheckedThumbColor = BookconverterTheme.colors.textSecondary,
                            uncheckedTrackColor = BookconverterTheme.colors.field,
                            disabledCheckedTrackColor = BookconverterTheme.colors.accent.copy(alpha = 0.5f),
                            disabledUncheckedTrackColor = BookconverterTheme.colors.field.copy(alpha = 0.5f),
                            disabledUncheckedThumbColor = BookconverterTheme.colors.textTertiary,
                        ),
                        modifier = Modifier.semantics {
                            contentDescription = "Modo econômico (Batch API)"
                        },
                    )
                }
            }

            SectionTitle("Prévia e custo estimado")
            state.sample?.let { sample ->
                Text(
                    "Traduz um trecho de ${count(sample.htmlChars)} caracteres para você conferir a qualidade e estimar os tokens do livro inteiro.",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
            AppButton(
                "Gerar prévia",
                enabled = state.canPreview,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) { vm.requestPreview() }
            if (state.preview == PreviewState.Running) {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = BookconverterTheme.colors.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Traduzindo a amostra…", color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                }
            }

            when (val pv = state.preview) {
                PreviewState.Idle, PreviewState.Running -> Unit
                is PreviewState.Failed -> Card {
                    Text("!", color = BookconverterTheme.colors.danger, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(16.dp))
                    Text(pv.message, color = BookconverterTheme.colors.textPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                }
                is PreviewState.Done -> PreviewDone(
                    result = pv.result,
                    estimate = pv.estimate,
                    budget = state.budget,
                    overBudget = state.overBudget,
                    batchMode = state.batchMode,
                    onBudget = vm::setBudget,
                )
            }

            if (state.startError != null) {
                Text(
                    state.startError ?: "",
                    color = BookconverterTheme.colors.danger,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            if (state.batchCeilingConflict) {
                Card(Modifier.padding(top = 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "O modo econômico (Batch) envia todos os blocos de uma vez e não consegue parar no teto de ${count(state.budget.toLong())} tokens.",
                            color = BookconverterTheme.colors.textPrimary,
                            fontSize = 13.sp,
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { vm.setUseBatchMode(false) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            ) { Text("Modo normal com teto", fontSize = 13.sp) }
                            OutlinedButton(
                                onClick = vm::confirmBatchWithoutCeiling,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            ) { Text("Batch sem teto", fontSize = 13.sp) }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            AppButton(
                label = if (state.starting) "Iniciando…" else "Iniciar tradução",
                enabled = state.canStart,
                modifier = Modifier.fillMaxWidth(),
                onClick = onStartClick,
            )
            Spacer(Modifier.height(24.dp))

            if (state.askConsent && provider != null) {
                val sample = state.sample
                if (sample != null) {
                    AlertDialog(
                        onDismissRequest = vm::dismissConsent,
                        containerColor = BookconverterTheme.colors.surface,
                        titleContentColor = BookconverterTheme.colors.textPrimary,
                        textContentColor = BookconverterTheme.colors.textSecondary,
                        title = { Text("Enviar texto para ${provider.label}?") },
                        text = {
                            Column {
                                Text(
                                    "Para gerar a prévia, o app envia um trecho do livro (${count(sample.htmlChars)} caracteres) " +
                                        "ao provedor ${provider.label} usando a sua " +
                                        (if (provider == Provider.CHATGPT) "conta do ChatGPT" else "chave") +
                                        ". A tradução completa enviaria o livro todo " +
                                        "(≈ ${count(state.bookChars)} caracteres). O provedor processa e pode reter o texto conforme a política dele:",
                                    fontSize = 13.sp,
                                )
                                Text(
                                    provider.privacyUrl,
                                    color = BookconverterTheme.colors.accent,
                                    fontSize = 13.sp,
                                    textDecoration = TextDecoration.Underline,
                                    modifier = Modifier.padding(top = 8.dp).clickable { uriHandler.openUri(provider.privacyUrl) },
                                )
                                if (provider == Provider.GEMINI) {
                                    Text(
                                        "No nível gratuito da API Gemini, o Google pode usar o conteúdo para melhorar os produtos.",
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(top = 8.dp),
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = vm::acceptConsent) { Text("Enviar", color = BookconverterTheme.colors.accent) }
                        },
                        dismissButton = {
                            TextButton(onClick = vm::dismissConsent) { Text("Cancelar", color = BookconverterTheme.colors.textSecondary) }
                        },
                    )
                }
            }
        }
    }

    val ready = state.models as? Models.Ready
    if (showSheet && ready != null) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }, containerColor = BookconverterTheme.colors.surface) {
            LazyColumn {
                items(ready.ids) { id ->
                    val selected = id == state.model
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable {
                                vm.selectModel(id)
                                showSheet = false
                            }
                            .padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            id,
                            color = if (selected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) Text("✓", color = BookconverterTheme.colors.accent, fontSize = 17.sp)
                    }
                }
            }
        }
    }

    if (showSeriesSheet) {
        ModalBottomSheet(onDismissRequest = { showSeriesSheet = false }, containerColor = BookconverterTheme.colors.surface) {
            LazyColumn(Modifier.padding(bottom = 24.dp)) {
                item {
                    val isNoneSelected = state.selectedSeriesId == null
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable {
                                vm.selectSeries(null)
                                showSeriesSheet = false
                            }
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Sem série",
                                color = if (isNoneSelected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                                fontSize = 15.sp,
                                fontWeight = if (isNoneSelected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(
                                "Tradução sem glossário ou estilo de série",
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                            )
                        }
                        if (isNoneSelected) Text("✓", color = BookconverterTheme.colors.accent, fontSize = 17.sp)
                    }
                }

                items(state.seriesList) { summary ->
                    val selected = summary.series.id == state.selectedSeriesId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable {
                                vm.selectSeries(summary.series.id)
                                showSeriesSheet = false
                            }
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                summary.series.name,
                                color = if (selected) BookconverterTheme.colors.textPrimary else BookconverterTheme.colors.textSecondary,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            val termText = "${count(summary.termCount)} ${if (summary.termCount == 1) "termo" else "termos"}"
                            val versionText = "v${summary.series.glossaryVersion}"
                            val subtitle = listOfNotNull(
                                summary.series.author?.takeIf { it.isNotBlank() },
                                termText,
                                "Glossário $versionText",
                            ).joinToString(" · ")
                            Text(
                                subtitle,
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                            )
                        }
                        if (selected) Text("✓", color = BookconverterTheme.colors.accent, fontSize = 17.sp)
                    }
                }
            }
        }
    }

    if (state.showMetadataLookup && book != null) {
        BookMetadataLookupDialog(
            books = emptyList(),
            initialBook = book,
            existingSeries = state.selectedSeries?.series,
            lookupState = state.metadataLookup,
            onSearch = vm::searchBookMetadata,
            onCancelSearch = vm::cancelBookMetadataSearch,
            onConfirm = { _, selection -> vm.applyBookMetadata(selection) },
            onDismiss = vm::dismissMetadataLookup,
        )
    }
}

@Composable
private fun BookMetadataCard(
    book: Book,
    fetchState: BookMetadataFetchState,
    onRetry: () -> Unit,
    onOpenManualLookup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val charactersCount = remember(book.charactersJson) { parseNamedItems(book.charactersJson).size }
    val locationsCount = remember(book.locationsJson) { parseNamedItems(book.locationsJson).size }
    val sourceAttribution = remember(book.metadataSourcesJson, book.charactersJson, book.locationsJson) {
        formatSourceAttribution(book.metadataSourcesJson, book.charactersJson, book.locationsJson)
    }

    M3Surface(
        modifier = modifier.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Informações do livro",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )

            when {
                fetchState is BookMetadataFetchState.Loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = BookconverterTheme.colors.accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Buscando informações do livro (sinopse, personagens, locais)…",
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }

                fetchState is BookMetadataFetchState.ReviewRequired -> {
                    Text(
                        text = "Encontramos sugestões, mas não confirmamos o ISBN. Revise antes de salvar ou continue sem esses dados.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accent),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Revisar sugestões", fontSize = 13.sp)
                    }
                }

                fetchState is BookMetadataFetchState.Ready || book.hasEnrichedMetadata() -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x2E35B77B))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "✓ Dados do livro prontos",
                                color = BookconverterTheme.colors.positive,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        val note = (fetchState as? BookMetadataFetchState.Ready)?.note
                        if (!note.isNullOrBlank()) {
                            Text(
                                text = note,
                                color = BookconverterTheme.colors.textTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (sourceAttribution != null) {
                        Text(
                            text = sourceAttribution,
                            color = BookconverterTheme.colors.textTertiary,
                            fontSize = 12.sp,
                        )
                    }

                    val summaryText = book.summary?.trim()?.takeIf { it.isNotEmpty() }
                    if (summaryText != null) {
                        Text(
                            text = summaryText,
                            color = BookconverterTheme.colors.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val statsLine = listOfNotNull(
                        charactersCount.takeIf { it > 0 }?.let { n ->
                            if (n == 1) "1 personagem" else "$n personagens"
                        },
                        locationsCount.takeIf { it > 0 }?.let { n ->
                            if (n == 1) "1 local" else "$n locais"
                        },
                        book.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }?.let { "Livro $it" },
                    ).joinToString(" · ")
                    if (statsLine.isNotEmpty()) {
                        Text(
                            text = statsLine,
                            color = BookconverterTheme.colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Revisar / Alterar", fontSize = 13.sp)
                    }
                }

                fetchState is BookMetadataFetchState.NotFound || fetchState is BookMetadataFetchState.Failed -> {
                    val message = when (fetchState) {
                        is BookMetadataFetchState.NotFound -> fetchState.message
                        is BookMetadataFetchState.Failed -> fetchState.message
                        else -> ""
                    }
                    Text(
                        text = message,
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onRetry,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Tentar novamente", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onOpenManualLookup,
                            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accent),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Buscar manualmente", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                else -> {
                    Text(
                        text = "Sinopse, personagens e locais ajudam a manter consistência na tradução.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedButton(
                        onClick = onOpenManualLookup,
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.textPrimary),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Buscar manualmente", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewDone(
    result: PreviewResult,
    estimate: Estimate?,
    budget: String,
    overBudget: Boolean,
    batchMode: Boolean,
    onBudget: (String) -> Unit,
) {
    if (result.effortRejected) {
        Card(Modifier.padding(top = 12.dp)) {
            Text("!", color = BookconverterTheme.colors.danger, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(16.dp))
            Text(
                "O modelo recusou o esforço escolhido; a prévia rodou sem ele e o nível ficou indisponível.",
                color = BookconverterTheme.colors.textPrimary,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
    Text(
        "Modelo usado: ${result.model}" + (result.effortApplied?.let { " · esforço $it" } ?: ""),
        color = BookconverterTheme.colors.textSecondary,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 12.dp),
    )
    Text("Amostra", color = BookconverterTheme.colors.textSecondary, fontSize = 15.sp, modifier = Modifier.padding(top = 16.dp))
    val blocks = result.sample.blocks
    for (i in blocks.indices.take(6)) {
        Card(Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(blocks[i].text, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                Text(
                    Html.fromHtml(result.translated.getOrElse(i) { "" }, Html.FROM_HTML_MODE_COMPACT).toString().trim(),
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
    if (blocks.size > 6) {
        Text(
            "+ ${count(blocks.size - 6)} parágrafos na amostra",
            color = BookconverterTheme.colors.textTertiary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    val inTok = result.inputTokens
    val outTok = result.outputTokens
    Card(Modifier.padding(top = 12.dp)) {
        Text(
            if (inTok != null && outTok != null) {
                "Amostra: ${count(inTok)} de entrada · ${count(outTok)} de saída"
            } else {
                "O provedor não informou tokens"
            },
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
    }

    if (estimate != null) {
        Card(Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Livro inteiro (estimado)", color = BookconverterTheme.colors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "≈ ${count(estimate.total)} tokens",
                    color = BookconverterTheme.colors.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    "Entre ${count(estimate.low.total)} e ${count(estimate.high.total)} · ${count(estimate.calls)} chamadas",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
                Text(
                    "${count(estimate.inputTokens)} de entrada · ${count(estimate.outputTokens)} de saída (inclui raciocínio)",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
        }
    } else {
        Text(
            "Sem dados de uso para estimar o livro.",
            color = BookconverterTheme.colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    OutlinedTextField(
        value = budget,
        onValueChange = onBudget,
        label = { Text("Teto de tokens") },
        supportingText = {
            Text(
                if (batchMode) {
                    "O modo econômico (Batch) não aplica o teto."
                } else {
                    "Confere o teto entre blocos: o último bloco iniciado pode passar um pouco dele."
                },
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
    )
    if (overBudget) {
        Text(
            "A estimativa alta passa do teto: a tradução pode parar antes do fim.",
            color = BookconverterTheme.colors.danger,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = BookconverterTheme.colors.textPrimary,
        fontFamily = Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        modifier = Modifier.padding(top = 24.dp, bottom = 12.dp),
    )
}

private fun effortLabel(effort: String?): String = when (effort) {
    null -> "Padrão"
    "low" -> "Rápido"
    "medium" -> "Médio"
    else -> "Alto"
}

@Composable
private fun Chip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.field)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                fontSize = 15.sp,
                color = when {
                    !enabled -> BookconverterTheme.colors.textTertiary
                    selected -> BookconverterTheme.colors.textPrimary
                    else -> BookconverterTheme.colors.textSecondary
                },
            )
            if (!enabled) Text("indisponível", fontSize = 11.sp, color = BookconverterTheme.colors.textTertiary)
        }
    }
}

@Composable
private fun AppButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    PrimaryButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 56.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = BookconverterTheme.colors.accent,
    unfocusedBorderColor = BookconverterTheme.colors.stroke,
    focusedTextColor = BookconverterTheme.colors.textPrimary,
    unfocusedTextColor = BookconverterTheme.colors.textPrimary,
    focusedLabelColor = BookconverterTheme.colors.textSecondary,
    unfocusedLabelColor = BookconverterTheme.colors.textSecondary,
    focusedPlaceholderColor = BookconverterTheme.colors.textSecondary,
    unfocusedPlaceholderColor = BookconverterTheme.colors.textSecondary,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
)

@Composable
private fun Card(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val base = if (onClick != null) modifier.clip(shape).clickable(role = Role.Button, onClick = onClick) else modifier
    M3Surface(
        modifier = base.fillMaxWidth(),
        color = BookconverterTheme.colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
