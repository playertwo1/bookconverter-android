package io.github.playertwo1.bookconverter.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.ui.components.AdaptiveControlsDefaults
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFilterPill
import io.github.playertwo1.bookconverter.ui.components.AdaptiveInsetContainer
import io.github.playertwo1.bookconverter.ui.components.AdaptiveOutlinedButton
import io.github.playertwo1.bookconverter.ui.components.BookDeleteImpact
import io.github.playertwo1.bookconverter.ui.components.DeleteBookConfirmDialog
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@Composable
fun LibraryScreen(
    onOpenBook: (Long) -> Unit,
    onReviewExport: (Long) -> Unit = {},
    onOpenActivity: () -> Unit = {},
    onOpenQuickTranslate: () -> Unit = {},
    onConvertPdf: () -> Unit = {},
    onOpenScannedPdf: () -> Unit = {},
    onOpenProviders: () -> Unit = {},
    restoreBannerMessage: String? = null,
    onDismissRestoreBanner: () -> Unit = {},
    externalMessage: String? = null,
    onConsumeExternalMessage: () -> Unit = {},
    vm: LibraryViewModel = viewModel(),
) {
    val bookItems by vm.bookItems.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val deletingBookId by vm.deletingBookId.collectAsStateWithLifecycle()
    val hasConfiguredProvider by vm.hasConfiguredProvider.collectAsStateWithLifecycle()
    var pendingDeleteBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri, onOpenBook)
    }

    LifecycleResumeEffect(vm) {
        vm.refreshProviderReadiness()
        onPauseOrDispose {}
    }

    LaunchedEffect(externalMessage) {
        if (!externalMessage.isNullOrBlank()) {
            vm.showMessage(externalMessage)
            onConsumeExternalMessage()
        }
    }

    val translatedCount = bookItems.count { it.hasCompletedTranslation }
    val pendingCount = bookItems.size - translatedCount
    val visibleItems = filterLibraryBookItems(bookItems, filter, searchQuery)

    AdaptiveInsetContainer(includeIme = false) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // 96dp clears the floating nav capsule (8dp margin + 64dp height, plus its own inset above the navigation bar).
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
        ) {
            item {
                Text("Minha Biblioteca", style = MaterialTheme.typography.displaySmall, color = BookconverterTheme.colors.textPrimary)
                Spacer(Modifier.height(24.dp))
            }
            restoreBannerMessage?.let { banner ->
                item {
                    M3Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        color = BookconverterTheme.colors.surface,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.positive.copy(alpha = 0.5f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = banner,
                                color = BookconverterTheme.colors.positive,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = onDismissRestoreBanner,
                                modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                            ) {
                                Text("OK", color = BookconverterTheme.colors.textPrimary)
                            }
                        }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PrimaryButton(
                        onClick = {
                            vm.clearMessage()
                            picker.launch(arrayOf("*/*"))
                        },
                        enabled = !importing,
                        modifier = Modifier.weight(1f),
                        minHeight = 56.dp,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Text(
                            if (importing) "Importando…" else "+ Importar livro",
                            textAlign = TextAlign.Center,
                        )
                    }
                    AdaptiveOutlinedButton(
                        onClick = onOpenQuickTranslate,
                        modifier = Modifier.weight(1f),
                        minHeight = 56.dp,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = BookconverterTheme.colors.surface,
                            contentColor = BookconverterTheme.colors.textPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    ) {
                        Text("Traduzir texto", textAlign = TextAlign.Center)
                    }
                }
                Spacer(Modifier.height(10.dp))
                AdaptiveOutlinedButton(
                    onClick = onOpenScannedPdf,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 52.dp,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.surface,
                        contentColor = BookconverterTheme.colors.textPrimary,
                    ),
                ) {
                    Text("PDF escaneado → PDF editável", textAlign = TextAlign.Center)
                }
            }
            item {
                AdaptiveOutlinedButton(
                    onClick = onConvertPdf,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    minHeight = 52.dp,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.surface,
                        contentColor = BookconverterTheme.colors.textPrimary,
                    ),
                ) {
                    Text("Converter PDF em EPUB", textAlign = TextAlign.Center)
                }
            }
            message?.let { msg ->
                item {
                    Text(msg, color = BookconverterTheme.colors.textSecondary, modifier = Modifier.padding(top = 12.dp))
                }
            }
            if (bookItems.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(24.dp))
                    Text(
                        "Livros",
                        color = BookconverterTheme.colors.textPrimary,
                        fontFamily = Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 24.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Buscar por título ou autor") },
                        singleLine = true,
                        colors = bookconverterTextFieldColors(),
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                TextButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                ) {
                                    Text("Limpar", color = BookconverterTheme.colors.accentText, fontSize = 13.sp)
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AdaptiveFilterPill(
                            label = "Todos (${bookItems.size})",
                            selected = filter == LibraryFilter.ALL,
                            onClick = { vm.setFilter(LibraryFilter.ALL) },
                        )
                        AdaptiveFilterPill(
                            label = "Traduzidos ($translatedCount)",
                            selected = filter == LibraryFilter.TRANSLATED,
                            onClick = { vm.setFilter(LibraryFilter.TRANSLATED) },
                        )
                        AdaptiveFilterPill(
                            label = "Pendentes ($pendingCount)",
                            selected = filter == LibraryFilter.PENDING,
                            onClick = { vm.setFilter(LibraryFilter.PENDING) },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (visibleItems.isEmpty()) {
                    item {
                        if (searchQuery.isNotBlank()) {
                            Column(modifier = Modifier.padding(vertical = 12.dp)) {
                                Text(
                                    text = "Nenhum livro encontrado para \"${searchQuery.trim()}\".",
                                    color = BookconverterTheme.colors.textSecondary,
                                    fontSize = 14.sp,
                                )
                                TextButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.defaultMinSize(minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight),
                                ) {
                                    Text("Limpar busca", color = BookconverterTheme.colors.accentText, fontSize = 14.sp)
                                }
                            }
                        } else {
                            val emptyText = when (filter) {
                                LibraryFilter.TRANSLATED -> "Nenhum livro traduzido ainda."
                                LibraryFilter.PENDING -> "Todos os livros já foram traduzidos."
                                LibraryFilter.ALL -> "Nenhum livro encontrado."
                            }
                            Text(
                                text = emptyText,
                                color = BookconverterTheme.colors.textSecondary,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                } else {
                    items(visibleItems, key = { it.book.id }) { item ->
                        BookRow(
                            item = item,
                            deleting = deletingBookId == item.book.id,
                            onOpen = onOpenBook,
                            onReviewExport = onReviewExport,
                            onOpenActivity = onOpenActivity,
                            onRequestDelete = { pendingDeleteBookId = item.book.id },
                        )
                    }
                }
            } else {
                item {
                    Spacer(Modifier.height(24.dp))
                    Text("Nenhum livro ainda. Importe um EPUB, MOBI ou AZW3 sem DRM.", color = BookconverterTheme.colors.textSecondary)
                    if (!hasConfiguredProvider) {
                        Spacer(Modifier.height(16.dp))
                        M3Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = BookconverterTheme.colors.surface,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Configure um provedor de IA",
                                    color = BookconverterTheme.colors.textPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Antes de traduzir seus livros, conecte sua conta do ChatGPT ou adicione uma chave de API.",
                                    color = BookconverterTheme.colors.textSecondary,
                                    fontSize = 13.sp,
                                )
                                AdaptiveOutlinedButton(
                                    onClick = onOpenProviders,
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = BookconverterTheme.colors.accentSoft,
                                        contentColor = BookconverterTheme.colors.accentText,
                                    ),
                                ) {
                                    Text("Configurar provedor", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val pendingDeleteItem = pendingDeleteBookId?.let { targetId ->
        bookItems.firstOrNull { it.book.id == targetId }
    }
    if (pendingDeleteItem != null) {
        DeleteBookConfirmDialog(
            impact = BookDeleteImpact(
                bookId = pendingDeleteItem.book.id,
                bookTitle = pendingDeleteItem.book.title,
                sizeBytes = pendingDeleteItem.book.sizeBytes,
                totalTranslations = pendingDeleteItem.totalTranslations,
                activeOrQueuedTranslations = pendingDeleteItem.activeOrQueuedTranslations,
                belongsToSeries = pendingDeleteItem.book.seriesId != null,
            ),
            deleting = deletingBookId == pendingDeleteItem.book.id,
            onConfirm = {
                vm.deleteBook(pendingDeleteItem.book.id) {
                    pendingDeleteBookId = null
                }
            },
            onDismiss = { pendingDeleteBookId = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookRow(
    item: LibraryBookItem,
    deleting: Boolean,
    onOpen: (Long) -> Unit,
    onReviewExport: (Long) -> Unit,
    onOpenActivity: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val book = item.book
    val details = listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes), languageLabel(book.language))
        .joinToString(" · ")
    val indicatorColor = when (item.translationStatus) {
        is BookTranslationStatus.Translated -> BookconverterTheme.colors.positive
        is BookTranslationStatus.InProgress,
        is BookTranslationStatus.Queued,
        -> BookconverterTheme.colors.accent
        is BookTranslationStatus.Paused -> BookconverterTheme.colors.warning
        is BookTranslationStatus.Failed -> BookconverterTheme.colors.danger
        is BookTranslationStatus.Cancelled -> BookconverterTheme.colors.textSecondary
        BookTranslationStatus.NotTranslated -> BookconverterTheme.colors.textTertiary
    }
    val borderColor = if (item.hasCompletedTranslation) BookconverterTheme.colors.positive.copy(alpha = 0.35f) else BookconverterTheme.colors.stroke
    val actions = resolveBookRowActions(item)

    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !deleting, onClickLabel = "Ver verificação", role = Role.Button) { onOpen(book.id) }
                    .defaultMinSize(minHeight = 64.dp)
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(indicatorColor))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        book.title,
                        color = BookconverterTheme.colors.textPrimary,
                        fontSize = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(details, color = BookconverterTheme.colors.textSecondary, fontSize = 13.sp)
                    TranslationStatusBadge(
                        status = item.translationStatus,
                        hasCompletedTranslation = item.hasCompletedTranslation,
                    )
                }
                Text("›", color = BookconverterTheme.colors.textSecondary, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp))
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actions.reviewJobId?.let { reviewId ->
                    val isCompleted = item.hasCompletedTranslation
                    AdaptiveOutlinedButton(
                        onClick = { onReviewExport(reviewId) },
                        enabled = !deleting,
                        modifier = Modifier.semantics {
                            contentDescription = "Revisar ou exportar ${book.title}"
                        },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isCompleted) BookconverterTheme.colors.positive.copy(alpha = 0.45f) else BookconverterTheme.colors.stroke,
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (isCompleted) BookconverterTheme.colors.positiveSoft else BookconverterTheme.colors.field,
                            contentColor = if (isCompleted) BookconverterTheme.colors.positive else BookconverterTheme.colors.textPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Revisar / Exportar",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (actions.showOpenActivity) {
                    AdaptiveOutlinedButton(
                        onClick = onOpenActivity,
                        enabled = !deleting,
                        modifier = Modifier.semantics {
                            contentDescription = "Ver atividade de ${book.title}"
                        },
                        minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = BookconverterTheme.colors.field,
                            contentColor = BookconverterTheme.colors.textPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Ver atividade",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                AdaptiveOutlinedButton(
                    onClick = onRequestDelete,
                    enabled = !deleting,
                    modifier = Modifier.semantics {
                        contentDescription = "Excluir livro ${book.title}"
                    },
                    minHeight = AdaptiveControlsDefaults.MinTouchTargetHeight,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.danger.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.dangerSoft,
                        contentColor = BookconverterTheme.colors.danger,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = if (deleting) "Excluindo…" else "Excluir",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun TranslationStatusBadge(
    status: BookTranslationStatus,
    hasCompletedTranslation: Boolean,
) {
    val badge: Triple<String, Color, Color> = when (status) {
        is BookTranslationStatus.Translated ->
            Triple("✓ Traduzido", BookconverterTheme.colors.positiveSoft, BookconverterTheme.colors.positive)
        is BookTranslationStatus.InProgress -> {
            val label = if (hasCompletedTranslation) {
                "Traduzindo ${status.percent}% · Já traduzido"
            } else {
                "Traduzindo ${status.percent}%"
            }
            Triple(label, BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        }
        is BookTranslationStatus.Queued ->
            Triple("Na fila", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accentText)
        is BookTranslationStatus.Paused ->
            Triple("Pausado ${status.percent}%", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
        is BookTranslationStatus.Failed -> {
            val label = if (status.percent > 0) "Falhou · ${status.percent}%" else "Falhou"
            Triple(label, BookconverterTheme.colors.dangerSoft, BookconverterTheme.colors.danger)
        }
        is BookTranslationStatus.Cancelled -> {
            val label = if (status.percent > 0) "Cancelado · ${status.percent}%" else "Cancelado"
            Triple(label, BookconverterTheme.colors.field, BookconverterTheme.colors.textSecondary)
        }
        BookTranslationStatus.NotTranslated -> return
    }

    Spacer(Modifier.height(6.dp))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(badge.second)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = badge.first,
            color = badge.third,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
