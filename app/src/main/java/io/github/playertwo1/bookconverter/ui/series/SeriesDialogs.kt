package io.github.playertwo1.bookconverter.ui.series

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.data.Book
import io.github.playertwo1.bookconverter.data.BookMetadataReviewSelection
import io.github.playertwo1.bookconverter.data.GlossaryEntry
import io.github.playertwo1.bookconverter.data.MemoryStatus
import io.github.playertwo1.bookconverter.data.Series
import io.github.playertwo1.bookconverter.data.SeriesMemoryEntry
import io.github.playertwo1.bookconverter.ui.components.AdaptiveCheckboxRow
import io.github.playertwo1.bookconverter.ui.components.AdaptiveFormDialog
import io.github.playertwo1.bookconverter.ui.sizeLabel
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.DangerButton
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.PrimaryButton
import io.github.playertwo1.bookconverter.ui.theme.Serif
import io.github.playertwo1.bookconverter.ui.theme.bookconverterTextFieldColors
import androidx.compose.material3.Surface as M3Surface

@Composable
internal fun CreateSeriesDialog(
    initialName: String = "",
    initialAuthor: String = "",
    allBooks: List<Book> = emptyList(),
    initialBook: Book? = null,
    lookupState: BookMetadataLookupUiState = BookMetadataLookupUiState(),
    onSearchBookMetadata: (String, String, String) -> Unit = { _, _, _ -> },
    onCancelBookMetadataSearch: () -> Unit = {},
    onClearBookMetadataSearch: () -> Unit = {},
    onConfirm: (
        name: String,
        author: String?,
        styleNotes: String,
        summary: String?,
        targetBookId: Long?,
        metadataSelection: BookMetadataReviewSelection?,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var author by rememberSaveable(initialAuthor) { mutableStateOf(initialAuthor) }
    var styleNotes by rememberSaveable { mutableStateOf("") }
    var summary by rememberSaveable { mutableStateOf("") }
    var showError by rememberSaveable { mutableStateOf(false) }
    var showLookup by rememberSaveable { mutableStateOf(false) }
    var pendingTargetBookId by rememberSaveable(initialBook?.id) { mutableStateOf(initialBook?.id) }
    var pendingSelection by remember { mutableStateOf<BookMetadataReviewSelection?>(null) }

    AdaptiveFormDialog(
        title = "Nova série",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (name.isNotBlank()) {
                        onConfirm(
                            name.trim(),
                            author.trim().ifEmpty { null },
                            styleNotes.trim(),
                            summary.trim().ifEmpty { null },
                            pendingTargetBookId,
                            pendingSelection,
                        )
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Criar")
            }
        },
    ) {
        OutlinedButton(
            onClick = {
                onClearBookMetadataSearch()
                showLookup = true
            },
            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text("Buscar informações do livro", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (pendingSelection != null) {
            val sel = pendingSelection!!
            val sourcesLine = sel.allContributingSources.joinToString(", ") { it.displayName }
            val extras = listOfNotNull(
                sel.characters.size.takeIf { it > 0 }?.let { "$it pers." },
                sel.locations.size.takeIf { it > 0 }?.let { "$it locais" },
            ).joinToString(", ")
            val suffix = listOfNotNull(
                sourcesLine.takeIf { it.isNotEmpty() },
                extras.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            Text(
                text = if (suffix.isNotEmpty()) {
                    "Dados prontos para aplicar ao criar ($suffix)."
                } else {
                    "Dados prontos para aplicar ao criar."
                },
                color = BookconverterTheme.colors.positive,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = { Text("Nome da série") },
            placeholder = { Text("Ex: O Senhor dos Anéis") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && name.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text("Autor (opcional)") },
            placeholder = { Text("Ex: J.R.R. Tolkien") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = summary,
            onValueChange = { summary = it },
            label = { Text("Resumo breve da série (opcional)") },
            placeholder = { Text("Resumo curto sobre a saga...") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = styleNotes,
            onValueChange = { styleNotes = it },
            label = { Text("Notas de estilo (opcional)") },
            placeholder = { Text("Ex: Tom épico e arcaico...") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "O nome da série é obrigatório.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (showLookup) {
        val currentBook = remember(allBooks, pendingTargetBookId, initialBook) {
            allBooks.firstOrNull { it.id == pendingTargetBookId } ?: initialBook
        }
        BookMetadataLookupDialog(
            books = allBooks,
            initialBook = currentBook,
            existingSeries = null,
            currentSeriesName = name,
            currentSeriesAuthor = author,
            currentSeriesSummary = summary,
            lookupState = lookupState,
            onSearch = onSearchBookMetadata,
            onCancelSearch = onCancelBookMetadataSearch,
            onConfirm = { chosenBook, selection ->
                showLookup = false
                onClearBookMetadataSearch()
                pendingTargetBookId = chosenBook?.id
                pendingSelection = selection
                selection.appliedValue(MetadataField.SERIES_NAME)?.let { name = it }
                selection.appliedValue(MetadataField.AUTHOR)?.let { author = it }
                selection.appliedValue(MetadataField.SERIES_SUMMARY)?.let { summary = it }
                showError = false
            },
            onDismiss = {
                showLookup = false
                onClearBookMetadataSearch()
            },
        )
    }
}

@Composable
internal fun EditSeriesDialog(
    series: Series,
    currentName: String,
    currentAuthor: String,
    currentSummary: String,
    allBooks: List<Book>,
    initialBook: Book?,
    lookupState: BookMetadataLookupUiState,
    onSearchBookMetadata: (String, String, String) -> Unit,
    onCancelBookMetadataSearch: () -> Unit,
    onClearBookMetadataSearch: () -> Unit,
    onApplyMetadata: (Long?, BookMetadataReviewSelection) -> Unit,
    onConfirm: (newName: String, newAuthor: String?, newSummary: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(series.id, currentName) { mutableStateOf(currentName) }
    var author by rememberSaveable(series.id, currentAuthor) { mutableStateOf(currentAuthor) }
    var summary by rememberSaveable(series.id, currentSummary) { mutableStateOf(currentSummary) }
    var showError by rememberSaveable { mutableStateOf(false) }
    var showLookup by rememberSaveable { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = "Editar série",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (name.isNotBlank()) {
                        onConfirm(
                            name.trim(),
                            author.trim().ifEmpty { null },
                            summary.trim().ifEmpty { null },
                        )
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Salvar")
            }
        },
    ) {
        OutlinedButton(
            onClick = {
                onClearBookMetadataSearch()
                showLookup = true
            },
            border = BorderStroke(1.dp, BookconverterTheme.colors.accent),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = BookconverterTheme.colors.accentText),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text("Buscar informações do livro", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = { Text("Nome da série") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && name.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = author,
            onValueChange = { author = it },
            label = { Text("Autor (opcional)") },
            placeholder = { Text("Ex: J.R.R. Tolkien") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = summary,
            onValueChange = { summary = it },
            label = { Text("Resumo breve da série (opcional)") },
            minLines = 2,
            maxLines = 4,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "O nome da série não pode ser vazio.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (showLookup) {
        BookMetadataLookupDialog(
            books = allBooks,
            initialBook = initialBook,
            existingSeries = series,
            currentSeriesName = name,
            currentSeriesAuthor = author,
            currentSeriesSummary = summary,
            lookupState = lookupState,
            onSearch = onSearchBookMetadata,
            onCancelSearch = onCancelBookMetadataSearch,
            onConfirm = { chosenBook, selection ->
                showLookup = false
                onClearBookMetadataSearch()
                selection.appliedValue(MetadataField.SERIES_NAME)?.let { name = it }
                selection.appliedValue(MetadataField.AUTHOR)?.let { author = it }
                selection.appliedValue(MetadataField.SERIES_SUMMARY)?.let { summary = it }
                showError = false
                onApplyMetadata(chosenBook?.id, selection)
            },
            onDismiss = {
                showLookup = false
                onClearBookMetadataSearch()
            },
        )
    }
}

@Composable
internal fun LinkBooksDialog(
    series: Series,
    allBooks: List<Book>,
    onToggleBook: (Book) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Vincular livros à série",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.textPrimary,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                Text(
                    text = "Selecione os livros que pertencem a \"${series.name}\":",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (allBooks.isEmpty()) {
                    Text(
                        text = "Nenhum livro importado na biblioteca.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                        items(allBooks, key = { it.id }) { book ->
                            val isLinked = book.seriesId == series.id
                            val isLinkedOther = book.seriesId != null && book.seriesId != series.id
                            AdaptiveCheckboxRow(
                                checked = isLinked,
                                onCheckedChange = { onToggleBook(book) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentPadding = PaddingValues(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = book.title,
                                        color = BookconverterTheme.colors.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val statusNote = when {
                                        isLinked -> "Vinculado a esta série"
                                        isLinkedOther -> "Vinculado a outra série (será movido)"
                                        else -> "Não vinculado a nenhuma série"
                                    }
                                    Text(
                                        text = statusNote,
                                        color = if (isLinked) BookconverterTheme.colors.accentText else BookconverterTheme.colors.textTertiary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = BookconverterTheme.colors.accent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Concluir")
            }
        },
    )
}

@Composable
internal fun AddEditTermDialog(
    initialEntry: GlossaryEntry?,
    onSave: (source: String, target: String, notes: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var source by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.sourceTerm.orEmpty()) }
    var target by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.targetTerm.orEmpty()) }
    var notes by rememberSaveable(initialEntry?.id) { mutableStateOf(initialEntry?.notes.orEmpty()) }
    var showError by rememberSaveable(initialEntry?.id) { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = if (initialEntry == null) "Novo termo" else "Editar termo",
        onDismissRequest = onDismiss,
        confirmButton = {
            PrimaryButton(
                onClick = {
                    if (source.isNotBlank() && target.isNotBlank()) {
                        onSave(source.trim(), target.trim(), notes.trim().ifEmpty { null })
                    } else {
                        showError = true
                    }
                },
            ) {
                Text("Salvar")
            }
        },
    ) {
        OutlinedTextField(
            value = source,
            onValueChange = {
                source = it
                showError = false
            },
            label = { Text("Termo original (source)") },
            placeholder = { Text("Ex: Golden Snitch") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && source.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = target,
            onValueChange = {
                target = it
                showError = false
            },
            label = { Text("Tradução (target)") },
            placeholder = { Text("Ex: Pomo de Ouro") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && target.isBlank(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("Notas / Contexto (opcional)") },
            placeholder = { Text("Ex: Objeto de Quadribol") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showError) {
            Text(
                text = "Preencha o termo original e a tradução.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
internal fun DeleteSeriesDialog(
    seriesName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Excluir série?",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.danger,
            )
        },
        text = {
            Text(
                text = "Tem certeza de que deseja excluir a série \"$seriesName\"?\n\nAs notas de estilo e todo o glossário serão apagados permanentemente.\n\nOs livros da sua biblioteca NÃO serão apagados e continuarão intactos.",
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 14.sp,
            )
        },
        confirmButton = {
            DangerButton(onClick = onConfirm) {
                Text("Excluir série")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
internal fun PickBookForExtractionDialog(
    allBooks: List<Book>,
    onSelectBook: (Book) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BookconverterTheme.colors.surface,
        title = {
            Text(
                text = "Extrair memória de um livro",
                fontFamily = Serif,
                fontWeight = FontWeight.Bold,
                color = BookconverterTheme.colors.textPrimary,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                Text(
                    text = "Escolha um livro da sua biblioteca (original, traduzido no PC ou em português) para extrair termos, personagens e estilo via IA:",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (allBooks.isEmpty()) {
                    Text(
                        text = "Nenhum livro importado na biblioteca.",
                        color = BookconverterTheme.colors.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(allBooks, key = { it.id }) { book ->
                            M3Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Selecionar ${book.title}",
                                        onClick = { onSelectBook(book) },
                                    ),
                                color = BookconverterTheme.colors.field,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = book.title,
                                            color = BookconverterTheme.colors.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val details = listOfNotNull(book.author, book.format, sizeLabel(book.sizeBytes))
                                            .joinToString(" · ")
                                        Text(
                                            text = details,
                                            color = BookconverterTheme.colors.textSecondary,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        imageVector = EditorialIcons.ChevronRight,
                                        contentDescription = null,
                                        tint = BookconverterTheme.colors.accentText,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clearAndSetSemantics {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = BookconverterTheme.colors.textSecondary),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
internal fun EditMemoryProposalDialog(
    entry: SeriesMemoryEntry,
    onApproveWithEdit: (Long, String) -> Unit,
    onUpdateOnly: (Long, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var target by rememberSaveable(entry.id) { mutableStateOf(entry.targetTerm) }
    var showError by rememberSaveable { mutableStateOf(false) }

    AdaptiveFormDialog(
        title = if (entry.status == MemoryStatus.PENDING) "Editar e aprovar proposta" else "Editar tradução",
        onDismissRequest = onDismiss,
        confirmButton = {
            if (entry.status == MemoryStatus.PENDING) {
                PrimaryButton(
                    onClick = {
                        if (target.isNotBlank()) {
                            onApproveWithEdit(entry.id, target.trim())
                        } else {
                            showError = true
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BookconverterTheme.colors.positive,
                        contentColor = BookconverterTheme.colors.onPositive,
                    ),
                ) {
                    Text("Aprovar", fontWeight = FontWeight.SemiBold)
                }
            } else {
                PrimaryButton(
                    onClick = {
                        if (target.isNotBlank()) {
                            onUpdateOnly(entry.id, target.trim())
                        } else {
                            showError = true
                        }
                    },
                ) {
                    Text("Salvar")
                }
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(BookconverterTheme.colors.accentSoft)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = memoryCategoryLabel(entry.category),
                    color = BookconverterTheme.colors.accentText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = entry.sourceBookTitle,
                color = BookconverterTheme.colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Original: ${entry.sourceTerm}",
            color = BookconverterTheme.colors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = target,
            onValueChange = {
                target = it
                showError = false
            },
            label = { Text("Tradução (pt-BR)") },
            singleLine = true,
            colors = bookconverterTextFieldColors(containerColor = BookconverterTheme.colors.field),
            modifier = Modifier.fillMaxWidth(),
            isError = showError && target.isBlank(),
        )
        if (showError) {
            Text(
                text = "A tradução não pode ficar vazia.",
                color = BookconverterTheme.colors.danger,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        M3Surface(
            color = BookconverterTheme.colors.field,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, BookconverterTheme.colors.stroke),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(10.dp)) {
                Text(
                    text = "Trecho original em \"${entry.sourceBookTitle}\":",
                    color = BookconverterTheme.colors.textTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "“${entry.excerpt}”",
                    color = BookconverterTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    fontStyle = FontStyle.Italic,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
