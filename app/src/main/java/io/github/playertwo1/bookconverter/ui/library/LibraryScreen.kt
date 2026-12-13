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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Surface as M3Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.ui.languageLabel
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif

private val PositiveSoft = Color(0x2E35B77B)

@Composable
fun LibraryScreen(
    onOpenBook: (Long) -> Unit,
    onOpenQuickTranslate: () -> Unit = {},
    onConvertPdf: () -> Unit = {},
    onOpenScannedPdf: () -> Unit = {},
    vm: LibraryViewModel = viewModel(),
) {
    val bookItems by vm.bookItems.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri, onOpenBook)
    }

    val translatedCount = bookItems.count { it.hasCompletedTranslation }
    val pendingCount = bookItems.size - translatedCount
    val visibleItems = when (filter) {
        LibraryFilter.ALL -> bookItems
        LibraryFilter.TRANSLATED -> bookItems.filter { it.hasCompletedTranslation }
        LibraryFilter.PENDING -> bookItems.filter { !it.hasCompletedTranslation }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        // 96dp clears the floating nav capsule (8dp margin + 64dp height, plus its own inset above the navigation bar).
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 96.dp),
    ) {
        item {
            Text("Minha Biblioteca", style = MaterialTheme.typography.displaySmall, color = BookconverterTheme.colors.textPrimary)
            Spacer(Modifier.height(24.dp))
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
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 56.dp),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(if (importing) "Importando…" else "+ Importar livro")
                }
                OutlinedButton(
                    onClick = onOpenQuickTranslate,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 56.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = BookconverterTheme.colors.surface,
                        contentColor = BookconverterTheme.colors.textPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("Traduzir texto")
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenScannedPdf,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = BookconverterTheme.colors.surface,
                    contentColor = BookconverterTheme.colors.textPrimary,
                ),
            ) {
                Text("PDF escaneado → PDF editável")
            }
        }
        item {
            OutlinedButton(
                onClick = onConvertPdf,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = BookconverterTheme.colors.surface, contentColor = BookconverterTheme.colors.textPrimary),
            ) {
                Text("Converter PDF em EPUB")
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterPill(
                        label = "Todos (${bookItems.size})",
                        selected = filter == LibraryFilter.ALL,
                        onClick = { vm.setFilter(LibraryFilter.ALL) },
                    )
                    FilterPill(
                        label = "Traduzidos ($translatedCount)",
                        selected = filter == LibraryFilter.TRANSLATED,
                        onClick = { vm.setFilter(LibraryFilter.TRANSLATED) },
                    )
                    FilterPill(
                        label = "Pendentes ($pendingCount)",
                        selected = filter == LibraryFilter.PENDING,
                        onClick = { vm.setFilter(LibraryFilter.PENDING) },
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            if (visibleItems.isEmpty()) {
                item {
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
            } else {
                items(visibleItems, key = { it.book.id }) { item -> BookRow(item, onOpenBook) }
            }
        } else {
            item {
                Spacer(Modifier.height(24.dp))
                Text("Nenhum livro ainda. Importe um EPUB, MOBI ou AZW3 sem DRM.", color = BookconverterTheme.colors.textSecondary)
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bgColor = if (selected) BookconverterTheme.colors.accentSoft else BookconverterTheme.colors.surface
    val borderColor = if (selected) BookconverterTheme.colors.accent else BookconverterTheme.colors.stroke
    val textColor = if (selected) BookconverterTheme.colors.accent else BookconverterTheme.colors.textSecondary
    M3Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(role = Role.Tab, onClick = onClick),
        color = bgColor,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = 36.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun BookRow(item: LibraryBookItem, onOpen: (Long) -> Unit) {
    val book = item.book
    val details = listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes), languageLabel(book.language))
        .joinToString(" · ")
    val indicatorColor = when (item.translationStatus) {
        is BookTranslationStatus.Translated -> BookconverterTheme.colors.positive
        is BookTranslationStatus.InProgress,
        is BookTranslationStatus.Queued -> BookconverterTheme.colors.accent
        is BookTranslationStatus.Paused -> BookconverterTheme.colors.warning
        BookTranslationStatus.NotTranslated -> BookconverterTheme.colors.textTertiary
    }
    val borderColor = if (item.hasCompletedTranslation) BookconverterTheme.colors.positive.copy(alpha = 0.35f) else BookconverterTheme.colors.stroke

    M3Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = "Ver verificação", role = Role.Button) { onOpen(book.id) },
        color = BookconverterTheme.colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            Modifier.defaultMinSize(minHeight = 64.dp).padding(16.dp),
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
    }
}

@Composable
private fun TranslationStatusBadge(
    status: BookTranslationStatus,
    hasCompletedTranslation: Boolean,
) {
    val badge: Triple<String, Color, Color> = when (status) {
        is BookTranslationStatus.Translated ->
            Triple("✓ Traduzido", PositiveSoft, BookconverterTheme.colors.positive)
        is BookTranslationStatus.InProgress -> {
            val label = if (hasCompletedTranslation) {
                "Traduzindo ${status.percent}% · Já traduzido"
            } else {
                "Traduzindo ${status.percent}%"
            }
            Triple(label, BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accent)
        }
        is BookTranslationStatus.Queued ->
            Triple("Na fila", BookconverterTheme.colors.accentSoft, BookconverterTheme.colors.accent)
        is BookTranslationStatus.Paused ->
            Triple("Pausado ${status.percent}%", BookconverterTheme.colors.warningSoft, BookconverterTheme.colors.warning)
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
