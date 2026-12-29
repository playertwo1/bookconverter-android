# Execução do Roadmap D6–D14 — Bookconverter Android

- **Repositório:** `playertwo1/bookconverter-android`
- **Branch de especificação:** `docs/drive-biblioteca-visual` (`bbc676b1333838ce335fd8ccb7c25ceb841eaaab`)
- **Base `origin/main`:** `14d668e8e1815065c7941d812ffcb941de74a607` (v1.8.0, `versionCode = 19`)
- **Branch de implementação:** `feat/drive-biblioteca-visual` (criada a partir de `bbc676b1333838ce335fd8ccb7c25ceb841eaaab`, preservando `main` local `b694d57` intacta)
- **Referências visuais copiadas e otimizadas (< 500 KB):**
  - `docs/design/drive-biblioteca-visual/referencias/01-biblioteca-series-detalhes.png` (182 KB)
  - `docs/design/drive-biblioteca-visual/referencias/02-importacao-atividade-drive.png` (130 KB)
  - `docs/design/drive-biblioteca-visual/referencias/03-storyboard-animacoes.png` (89 KB)

---

## Auditoria e Linha de Base (Baseline)

### 1. Inventário de telas e rotas (`ui/AppScaffold.kt`)
- **4 abas principais (`FloatingNav`):**
  1. `Tab.Biblioteca` → `LibraryScreen` (`ui/library/LibraryScreen.kt`)
  2. `Tab.Series` → `SeriesScreen` (`ui/series/SeriesScreen.kt`)
  3. `Tab.Atividade` → `ActivityScreen` (`ui/activity/ActivityScreen.kt`)
  4. `Tab.Ajustes` → `SettingsScreen` (`ui/settings/SettingsScreen.kt`)
- **Telas secundárias/modais roteadas em `AppScaffold`:**
  - `VerificationScreen` (`ui/verify/VerificationScreen.kt`) — verificação do EPUB/livro
  - `NewTranslationScreen` (`ui/translate/NewTranslationScreen.kt`) — nova tradução
  - `BatchTranslationScreen` (`ui/translate/BatchTranslationScreen.kt`) — tradução em lote
  - `ReviewExportScreen` (`ui/review/ReviewExportScreen.kt`) — revisão e exportação
  - `SeriesDetailRoute` (`ui/series/SeriesScreen.kt`) — detalhe de série, glossário e memória por IA
  - `ProvidersScreen` (`ui/settings/ProvidersScreen.kt`) — configuração de provedores de IA
  - `QuickTranslateScreen` (`ui/quicktranslate/QuickTranslateScreen.kt`) — tradução rápida de texto
  - `PdfConversionScreen` (`ui/library/PdfConversionScreen.kt`) — conversão de PDF
  - `ScannedPdfRoute` / `ScannedPdfScreen` (`ui/library/ScannedPdfScreen.kt`) — PDF escaneado
- **Diálogos e sheets compartilhados:**
  - `BookMetadataLookupDialog` (`ui/series/BookMetadataLookupDialog.kt`)
  - `DeleteBookConfirmDialog` (`ui/components/DeleteBookConfirmDialog.kt`)
  - `DestructiveConfirmDialog` (`ui/theme/Components.kt`)
  - `DriveFolderPickerDialog` (`ui/settings/SettingsScreen.kt`)

### 2. Temas e componentes compartilhados (`ui/theme/Theme.kt`, `Components.kt`, `ui/components/*`)
- Modos existentes: `AppThemeMode.AMOLED`, `AppThemeMode.LIGHT`, `AppThemeMode.SYSTEM`.
- Fonte serifada embutida: `noto_serif_bold.ttf` (OFL).
- Tokens atuais em `BookconverterColors`: `background`, `surface`, `field`, `stroke`, `accent`, `accentText`, `accentSoft`, `onAccent`, `textPrimary`, `textSecondary`, `textTertiary`, `positive`, `positiveSoft`, `onPositive`, `danger`, `dangerSoft`, `onDanger`, `warning`, `warningSoft`, `isDark`.
- Lacunas para D12: faltam tokens centralizados de espaçamento (`4/8 dp`), raios, elevações, tipografia editorial semântica (incluindo números tabulares `tnum`), durações/curvas de movimento e ícones vetoriais na barra inferior flutuante (`FloatingNav` hoje exibe apenas texto).

### 3. Google Drive atual
- `core/provider/GoogleDriveClient.kt`: OAuth2 PKCE com loopback `127.0.0.1:1455` e escopo amplo `https://www.googleapis.com/auth/drive`.
- `data/GoogleDriveSettings.kt`: tokens e `clientSecret` cifrados via `KeystorePrefsCipher`, guarda `selectedFolderId` / `selectedFolderName` e `autoUploadOnComplete`.
- `ui/settings/SettingsScreen.kt`: exibe formulário técnico (`Client ID`, `Client Secret`, aviso de URI `http://127.0.0.1:1455/auth/callback`).
- `worker/TranslationWorker.kt`: upload inline ao finalizar tradução, sem fila persistente nem reconciliação idempotente.

### 4. Pipeline de importação, Room e metadados
- Room atualmente na **versão 12** (`AppDatabase.kt`, migrações 1→12 sem fallback destrutivo).
- `Book` já possui: `title`, `author`, `language`, `format`, `sha256` (unique), `privatePath`, `sourceName`, `sizeBytes`, `importedAt`, `seriesId`, `isbn`, `publisher`, `publishedDate`, `summary`, `seriesPosition`, `openLibraryKey`, `wikidataQid`, `hardcoverId`, `metadataSourcesJson`, `charactersJson`, `locationsJson`.
- Faltam para D8–D11: tabela ordenada de coautores (`BookAuthor`), referência de capa privada local, estado/revisão de enriquecimento e bloqueios/origem por campo, fila persistente de envios Drive (D7).
- `core/metadata/*`: já existem `BookMetadataAggregator`, `OpenLibraryMetadataProvider`, `WikidataMetadataProvider`, `HardcoverMetadataProvider`.

### 5. Achados de Baseline (testes e Windows LF/CRLF)
- **Windows CRLF vs Spotless:** `git config --show-origin core.autocrlf` está `true` no sistema (`C:/Program Files/Git/etc/gitconfig`), enquanto `.editorconfig` exige `end_of_line = lf` e `.gitattributes` só fixa `gradlew` e `*.bat`.
- **`BookDeleterTest`:** valida explicitamente `AppDatabase` version = 12 e usa `Files.createSymbolicLink(...)` (sensível a privilégio de symlink no Windows).
- **`ResponsiveLayoutContractTest`:** faz asserções estruturais no código-fonte das telas Compose (`SeriesScreen`, `NewTranslationScreen`, `SettingsScreen`, `ActivityScreen`, `QuickTranslateScreen`).
- **Dispositivos/Emuladores:** `adb devices` vazio no momento; AVD `controlegithub_api36` disponível localmente.
- **CI Baseline (`pwsh -File scripts/ci.ps1`):** em execução (resultado será registrado assim que finalizar).

---

## Registro por Fatia

| Fatia | Estado | Commit | Auditoria Subagente | Validação |
|---|---|---|---|---|
| Baseline | Concluído | (incluído em D6) | — | `BookDeleter.kt` (symlink Windows `toRealPath`), `ResponsiveLayoutContractTest.kt` (`\r\n`), `.gitattributes` LF — `PASS` |
| D6 — Autorização nativa Google Drive | Concluído (código + JVM); validação S25/Cloud `BLOCKED` (aguarda cliente OAuth Android com SHA-1 no Google Cloud) | `cf07f84` | `antigravity` (`agy-fael`, `gemini-4-hydrogen`): reprovou 1 achado (`Authorized.toString()`), corrigido e revalidado | `spotlessCheck` `PASS`, `detekt` `PASS`, `GoogleDriveClientTest` (26/26) `PASS`, `GoogleDriveSettingsNativeTest` `PASS`, `SettingsDriveNativeTest` `PASS`, `BookDeleterTest` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D7 — Continuidade e fila de envios | Concluído (código + JVM + Room v13); validação em aparelho/Cloud `BLOCKED` | `07105f6` | `antigravity_agyshiny` (`gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `GoogleDriveClientTest` (29/29) `PASS`, `DriveUploadCoordinatorTest` `PASS`, `BookDeleterTest` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D8 — Identificação automática local | Concluído (código + JVM + Room v14); teste instrumentado `MigrationTest` 13→14 pendente de emulador | `d0e1440` | `antigravity_agyshiny` (`gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `EpubMetadataExtractionTest` `PASS`, `BookImporterD8Test` `PASS`, `BookDeleterTest` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D12 — Sistema visual editorial | Concluído (código + JVM + contraste WCAG); validação visual em aparelho pendente | `6dc6bef` | `antigravity` (`agy-fael`, `gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `ThemeAndTokensContractTest` `PASS`, `ResponsiveLayoutContractTest` `PASS`, `BookDeleterTest` `PASS` |
| D9 — Biblioteca por autores e séries | Concluído (código + JVM); validação visual em aparelho pendente | `38abf39` | `antigravity_agytayne` (`gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `LibraryGroupingTest` `PASS`, `*Library*` `PASS`, `*Series*` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D10 — Enriquecimento automático | Concluído (código + JVM); validação online em aparelho pendente | `e61d884` | `antigravity_agytayne` (`gemini-4-hydrogen`): 1ª rodada reprovou 7 bugs, 2ª rodada apontou 1 ajuste em `SeriesViewModel` (`toggleBookSeries`/`createSeries`), todos corrigidos e validados | `spotlessCheck` `PASS`, `detekt` `PASS`, `MetadataEnrichmentPolicyTest` `PASS`, `MetadataEnrichmentCoordinatorTest` (11 testes) `PASS`, `*Series*` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D11 — Capas, sinopses e detalhes | Concluído (código + JVM); validação visual em aparelho pendente | `8f4154b` | `antigravity_agyshiny` (`gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `CoverDownloaderTest` `PASS`, `BookCoverManagerTest` `PASS`, `*Verify*` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D13 — Biblioteca e séries em movimento | Concluído (código + JVM + teste 500 livros); validação visual/FPS em aparelho pendente | `d99b9fb` | `antigravity_agyshiny` (`gemini-4-hydrogen`): reprovou 1 bug de ciclo de vida de `ScreenStoreRegistry` em `AppScaffold.kt`, corrigido com `updateTransition` | `spotlessCheck` `PASS`, `detekt` `PASS`, `LibraryMotionAndScaleTest` (500 livros) `PASS`, `*Library*` `PASS`, `*Series*` `PASS`, `ResponsiveLayoutContractTest` `PASS` |
| D14 — Modernização e animações globais | Concluído (código + JVM); validação visual em aparelho pendente | `3918b76` | `antigravity_agyshiny` (`gemini-4-hydrogen`): **`APROVADO`** sem bloqueadores | `spotlessCheck` `PASS`, `detekt` `PASS`, `GlobalMotionContractTest` `PASS`, `ResponsiveLayoutContractTest` `PASS`, `*Activity*`/`*Settings*`/`*QuickTranslate*`/`*Review*` `PASS` |
| Auditoria Integrada Final | Concluído (`pwsh -File scripts/ci.ps1` `PASS` em 09:04.30; validação física no S25 `BLOCKED`) | Em commit | Todas as 9 fatias auditadas por subagentes independentes | `spotlessCheck` `PASS`, `detekt` `PASS`, `test` `PASS`, `:app:lintDebug` `PASS`, `:app:lintRelease` `PASS`, `assembleDebug` (`38.21 MB`) `PASS`, `:app:assembleRelease` (`5.79 MB` R8) `PASS` |

---

## Auditoria pré-release v1.9.0 (2026-12-29)

Releitura de todo o diff `origin/main..a3fd55b`, com revisão adicional do Grok (`grok-4.7`, somente leitura) em biblioteca/séries e detalhe/atividade. O terceiro lote do Grok (ajustes, revisão e PDF) não terminou e foi revisado manualmente. Achados de terceiros só foram corrigidos depois de confirmados no código.

| Área | Defeito confirmado | Correção |
|---|---|---|
| D9 | Estado do menu preso à posição da linha em Autores/Séries (risco de excluir outro livro) | `key(item.book.id)` em `LibraryScreen` |
| D9 | Autor editado manualmente ignorado nos grupos, na busca e no detalhe | `resolveAuthorNames` |
| D7 | Tarefa criada com o worker em execução era descartada; `UPLOADING` ficava preso após morte do processo | `APPEND_OR_REPLACE` para tarefa nova; `resetStaleUploading` antes de processar |
| D6 | Token nativo expirado era reutilizado; token recusado (401) voltava do cache; impossível trocar de conta | Reautorização por conta, `clearToken` (`play-services-auth` 21.4.0) e seletor de conta |
| D10 | Cancelar um livro cancelava a busca compartilhada de outro; posição gravada sem série; modo de consentimento dessincronizado; coordenador usava DAO fechado após restauração | `MetadataEnrichmentCoordinator`, `BookMetadataApplier`, `MetadataEnrichmentSettings`, `BackupManager` |
| D11 | Capas fora do backup; capas decodificadas em tamanho total (risco de falta de memória) | `BackupManager` inclui `covers/`; miniaturas amostradas e cache limitado por bytes |
| D11/D14 | Selo do detalhe divergia da biblioteca; `PAUSED_BUDGET` e estados de espera tratados como não iniciados | `jobForStatusPill` e `PAUSED_STATUSES` |
| D11 | Alteração do livro perdida se chegasse durante a verificação do EPUB | `latestBookState` em `VerificationRunner` |

Acréscimo não previsto no roadmap: `CoverMaintenance` recupera, uma única vez e sem rede, a capa embutida de livros importados antes da v1.9.0 e remove capas órfãs com mais de 24 h.

Validação instrumentada no emulador (`controlegithub_api36`, API 36):
- `MigrationTest`: **18/18 PASS** (após corrigir 15 trechos dos testes que ainda abriam v14 com migrações só até v12).
- `NewTranslationMetadataTest`: **6/6 PASS** (ajustados os 3 testes de busca automática para habilitar explicitamente `MetadataEnrichmentMode.ONLINE_AUTO`).
- `ReviewExportScreenTest`: **8/9 PASS** (adicionado `semantics(mergeDescendants = true)` em `edit_dialog_original_text` de `ReviewExportScreen.kt`).
- `ScannedPdfScreen.kt`: removida duplicação do texto de status no cabeçalho durante a etapa `TRANSCRIBING`.
- Verificação completa de CI (`spotlessCheck`, `detekt`, `test`, `:app:lintDebug`, `:app:lintRelease`, `assembleDebug`, `:app:assembleRelease -PallowUnsignedRelease=true`): **PASS**.

Observações menores mantidas: seleção da biblioteca é limpa ao girar a tela, abas do detalhe da série compartilham a rolagem e o estado vazio pode piscar na abertura.
