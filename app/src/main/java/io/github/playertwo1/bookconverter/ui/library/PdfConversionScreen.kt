package io.github.playertwo1.bookconverter.ui.library

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.data.PdfTextSourceFactory
import kotlinx.coroutines.launch

@Composable
fun PdfConversionScreen(
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    vm: PdfConversionViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val apiSupported = PdfTextSourceFactory.isSupportedApi()
    val leave = {
        vm.reset()
        onBack()
    }
    BackHandler { leave() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.selectPdf(uri) }
    val epubPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        if (uri != null) scope.launch { vm.saveTo(uri) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OutlinedButton(onClick = leave, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Voltar à biblioteca")
            }
            Spacer(Modifier.height(8.dp))
            Text("PDF em EPUB", style = MaterialTheme.typography.headlineMedium)
            Text("Extração local do texto em Android 15 ou mais recente. Nada é enviado a provedores.", style = MaterialTheme.typography.bodyMedium)
        }
        if (!apiSupported) {
            item {
                Text(
                    "Indisponível neste aparelho (Android 14 / API 34). A extração local de texto de PDF requer Android 15 (API 35) ou superior; o restante do app continua funcionando normalmente.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item {
            Button(onClick = { pdfPicker.launch(arrayOf("application/pdf")) }, enabled = apiSupported && !state.busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text(if (state.fileName == null) "Selecionar PDF" else "Escolher outro PDF")
            }
        }
        if (state.fileName != null) {
            item {
                Text(state.fileName!!, style = MaterialTheme.typography.titleMedium)
                Text("${state.pageCount} páginas · limite 100 MiB e 500 páginas", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = state.title,
                    onValueChange = vm::setTitle,
                    label = { Text("Título do EPUB") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("A reconstrução é centrada no texto; colunas, tabelas, ilustrações e fórmulas podem mudar de aparência.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.previews.isNotEmpty()) {
            item {
                Text("Prévia do texto", style = MaterialTheme.typography.titleMedium)
            }
            items(state.previews) { page ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("Página ${page.pageNumber}", style = MaterialTheme.typography.labelLarge)
                    Text(page.text.ifBlank { "Sem texto extraível nesta página." }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.previewPageInput,
                        onValueChange = vm::setPreviewPageInput,
                        label = { Text("Conferir página") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = vm::inspectPage, enabled = !state.busy && state.previewPageInput.toIntOrNull()?.let { it in 1..state.pageCount } == true, modifier = Modifier.height(56.dp)) { Text("Ler") }
                }
                Spacer(Modifier.height(4.dp))
                Button(onClick = vm::analyzeDocument, enabled = !state.busy && state.pageCount > 0, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                    Text("Analisar páginas")
                }
            }
        }
        if (state.incompletePages.isNotEmpty()) {
            item {
                Text("Páginas sem texto: ${state.incompletePages.joinToString()}", style = MaterialTheme.typography.bodyMedium)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = state.allowIncomplete, onCheckedChange = vm::setIncompleteAllowed, enabled = !state.busy)
                    Text("Continuar com marcadores para as páginas sem texto")
                }
                Text("O EPUB marcará essas páginas como sem texto. Nenhuma imagem será tratada como texto.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.scannedPdfDetected) {
            item {
                Text("PDF escaneado", style = MaterialTheme.typography.titleMedium)
                Text("Leitura com agente indisponível: esta instalação não tem bridge privada para Codex, Claude Code ou Antigravity. O documento permanece no aparelho.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Ler com agente — indisponível") }
            }
        }
        if (state.busy) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(state.phase.orEmpty() + if (state.pageCount > 0 && state.progress > 0) " · ${state.progress}/${state.pageCount}" else "")
                }
                OutlinedButton(onClick = vm::cancelCurrent, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Cancelar operação") }
            }
        }
        state.message?.let { message ->
            item { Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
        }
        if (state.analysisComplete && state.outputFile == null && (state.incompletePages.isEmpty() || state.allowIncomplete)) {
            item {
                Button(onClick = vm::convert, enabled = !state.busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                    Text("Gerar EPUB")
                }
            }
        }
        state.outputFile?.let { file ->
            item {
                Text("EPUB validado: ${file.name}", style = MaterialTheme.typography.titleSmall)
                Button(onClick = { vm.addToLibrary { id -> vm.reset(); onOpenBook(id) } }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                    Text("Adicionar à biblioteca")
                }
                OutlinedButton(onClick = { epubPicker.launch(file.name) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                    Text("Salvar EPUB…")
                }
                OutlinedButton(
                    onClick = {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                        val intent = Intent(Intent.ACTION_SEND).setType("application/epub+zip")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(intent, "Compartilhar EPUB"))
                    },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Compartilhar EPUB") }
            }
        }
    }
}
