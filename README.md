<div align="center">

# 📚 Bookconverter Android

**Traduza livros inteiros do inglês para o português brasileiro diretamente no Android — com contexto literário automático, memória de série, revisão bilíngue e exportação em EPUB, DOCX ou PDF.**

[![Release](https://img.shields.io/badge/release-v1.5.0-6366F1?style=for-the-badge&logo=android&logoColor=white)](https://github.com/playertwo1/bookconverter-android/releases/latest)
[![Android](https://img.shields.io/badge/Android-14%2B%20(API%2034)-35B77B?style=for-the-badge&logo=android&logoColor=white)](#instalacao)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](#arquitetura)
[![Arquitetura](https://img.shields.io/badge/ABIs-arm64--v8a%20%7C%20x86__64-1E293B?style=for-the-badge)](#desenvolvimento)

[⬇️ Baixar APK v1.5.0](https://github.com/playertwo1/bookconverter-android/releases/latest) · [✨ Novidades](#novidades-da-v150) · [📸 Telas](#-tour-visual) · [📊 Fluxos e Arquitetura](#-como-funciona) · [💡 Exemplos](#-exemplos-práticos) · [🛠️ Desenvolvimento](#-desenvolvimento)

<br/>

![Prancha de design do Bookconverter Android com biblioteca e leitura bilíngue](docs/spec/04_DESIGN/referencias_aprovadas/Conceito_Biblioteca_Leitura_Bilingue.png)

*Conceito visual da biblioteca AMOLED e da leitura/revisão bilíngue lado a lado.*

</div>

---

## Novidades da v1.5.0

- Exportação EPUB bilíngue intercalada e estimativa de tokens por capítulo na configuração da tradução.
- Melhorias de recuperação de erros, edição de blocos e transcrição de PDF escaneado.
- Ajustes de acessibilidade, layout e desempenho em várias telas.

[Baixe o APK assinado v1.5.0](https://github.com/playertwo1/bookconverter-android/releases/tag/v1.5.0) para Android 14 ou mais recente.

## Mudanças na branch principal após a v1.5.0 (ainda sem APK)

- Configuração, verificação e revisão: seleção de provedor/modelo, navegação até o fluxo de tradução, filtro por capítulo e busca por palavra.
- PDF escaneado: avisos com ações, validação de páginas e recuperação de tarefas; instruções de tradução podem ser definidas por tarefa.
- Exportação: opções bilíngue e em português mais claras, com melhorias de desempenho na exportação EPUB e no processamento em lote.
- Telas estreitas: botões da seleção de capítulos e ações de tarefas pausadas quebram linha sem apertar os rótulos. O seletor de intervalo informa ao leitor de tela se está expandido ou recolhido.

Essas mudanças já estão no código da branch principal, mas não no APK v1.5.0.

## ✨ Novidades da v1.2.1

- **Indicador de livros traduzidos na Biblioteca**: cada card na tela inicial agora exibe claramente o status da tradução (**`✓ Traduzido`**, **`Traduzindo X%`**, **`Na fila`** ou **`Pausado X%`**), ponto lateral colorido e filtros rápidos (**Todos**, **Traduzidos**, **Pendentes**) com contagem.
- **Busca automática de informações antes da tradução**: ao abrir a configuração de uma nova tradução, o app extrai o ISBN do EPUB e consulta automaticamente **Open Library**, **Wikidata** (com suporte a busca full-text e fallback em português) e **Hardcover** (opcional), preenchendo sinopse, personagens, locais e posição na série com revisão em 1 toque.
- **Contexto literário real no prompt (`BookContext`)**: título, autor, série/volume, sinopse, personagens e locais conhecidos são enviados automaticamente ao provedor de IA na **prévia**, na **tradução síncrona** e na **Batch API**, garantindo coerência de tom e nomes desde o primeiro parágrafo.

---

## 📸 Tour Visual

### Fluxo principal no aparelho

| 1. Minha Biblioteca | 2. Verificação do EPUB | 3. Nova Tradução + Metadados |
| :---: | :---: | :---: |
| <img src="docs/readme/biblioteca.png" width="230" alt="Biblioteca do app com livros importados"> | <img src="docs/readme/verificacao.png" width="230" alt="Verificação do EPUB com índice, texto extraído e status do DRM"> | <img src="docs/readme/nova-traducao.png" width="230" alt="Nova tradução com informações do livro, série, provedor e prévia"> |
| Importe EPUB, MOBI, AZW3 ou converta PDFs, com status visual de traduzidos e filtros. | Confira capítulos, idioma, cobertura de texto e integridade antes de traduzir. | Busque metadados do livro, vincule à série, escolha o modelo e rode uma prévia. |

### Memória de série, acompanhamento e revisão bilíngue

| 4. Memória de Série | 5. Progresso em 2º Plano | 6. Revisão Bilíngue | 7. Exportação |
| :---: | :---: | :---: | :---: |
| <img src="docs/spec/04_DESIGN/screens/08_Memoria_serie.png" width="185" alt="Tela de memória de série e glossário"> | <img src="docs/spec/04_DESIGN/screens/13_Progresso.png" width="185" alt="Acompanhamento de progresso da tradução"> | <img src="docs/spec/04_DESIGN/screens/16_Revisao_bilingue.png" width="185" alt="Revisão bilíngue lado a lado"> | <img src="docs/spec/04_DESIGN/screens/18_Exportar.png" width="185" alt="Opções de exportação EPUB, DOCX e PDF"> |
| Glossário, personagens e notas de estilo compartilhados. | Checkpoint por bloco com pausa, retomada e teto de tokens. | Compare original e tradução, edite ou retraduza trechos. | Gere EPUB, DOCX ou PDF em pt-BR preservando o original. |

---

## 📊 Como Funciona

### Pipeline ponta a ponta

```mermaid
flowchart LR
    A["📂 Entrada<br/>EPUB · MOBI · AZW3<br/>PDF / PDF Escaneado"] --> B["🔎 Importação Local<br/>Extração de texto, TOC<br/>e ISBN do OPF"]
    B --> C["🌐 Metadados Pré-Tradução<br/>Open Library · Wikidata<br/>Hardcover (opcional)"]
    C --> D["🧠 Contexto Literário<br/>BookContext + Glossário<br/>+ Memória de Série"]
    D --> E["🤖 Motor de Tradução<br/>Síncrono ou Batch API<br/>Checkpoint por bloco"]
    E --> F["📖 Revisão Bilíngue<br/>Edição e retradução<br/>bloco a bloco"]
    F --> G["📤 Exportação pt-BR<br/>EPUB · DOCX · PDF"]
```

### Enriquecimento automático antes da tradução

```mermaid
sequenceDiagram
    autonumber
    actor User as Leitor
    participant UI as Nova Tradução
    participant Meta as BookMetadataAggregator
    participant DB as Room (Book / Series)
    participant Worker as TranslationWorker
    participant AI as Provedor de IA

    User->>UI: Abre livro para traduzir
    UI->>Meta: Busca automática (ISBN / título limpo / autor)
    par Fontes Públicas
        Meta->>Meta: Open Library (ISBN → catálogo)
        Meta->>Meta: Wikidata (título + full-text EN/PT)
        Meta->>Meta: Hardcover (se token configurado)
    end
    Meta-->>UI: Candidato mesclado (sinopse, personagens, locais, série)
    UI->>DB: Salva metadados no livro (revisável pelo usuário)
    User->>UI: Inicia prévia ou tradução
    UI->>Worker: Enfileira job com snapshot de glossário e estilo
    Worker->>DB: Lê Book + Series + Memória aprovada
    Worker->>AI: Envia System Prompt + BookContext + Glossário + Bloco HTML
    AI-->>Worker: Segmentos traduzidos preservando tags HTML
    Worker->>DB: Salva progresso por bloco (retomável)
```

---

## 🤖 Provedores de IA e Formatos Suportados

| Provedor | Autenticação | Modo Síncrono | Batch API (Assíncrono) | Observações |
| :--- | :--- | :---: | :---: | :--- |
| **OpenAI** | API Key | ✅ | ✅ | Suporte a modelos de raciocínio e controle de `effort` |
| **ChatGPT** | Login OAuth | ✅ | — | Uso direto da conta ChatGPT |
| **Anthropic (Claude)** | API Key | ✅ | ✅ | Excelente fluência literária e Batch API nativa |
| **Google Gemini** | API Key | ✅ | ✅ | Alta janela de contexto e Batch API nativa |
| **OpenRouter** | API Key | ✅ | — | Acesso a múltiplos modelos via catálogo unificado |
| **Compatível OpenAI** | API Key + URL Base | ✅ | — | Qualquer endpoint `/v1/chat/completions` |

| Etapa | Formatos Suportados |
| :--- | :--- |
| **Importação de livros** | `EPUB 2/3`, `MOBI`, `AZW3` (sem DRM, conversão nativa via `libmobi`) |
| **Ferramentas de PDF** | `PDF com texto → EPUB 3` e `PDF escaneado → PDF editável (OCR)` |
| **Glossários** | Importação de `.txt` compatível com o [Bookconverter Desktop](https://github.com/playertwo1/bookconverter) |
| **Exportação de livros** | `EPUB`, `DOCX`, `PDF` (compartilhamento nativo Android) |
| **Texto avulso** | `TXT`, `Markdown`, `DOCX`, `PDF` |

---

## 💡 Exemplos Práticos

### 1. Contexto enviado automaticamente ao tradutor (`BookContext`)

Quando o livro tem informações carregadas antes da tradução, o motor injeta automaticamente um bloco estruturado no prompt de sistema:

```text
Contexto do livro:
- Título: A Little Hatred
- Autor: Joe Abercrombie
- Série: The Age of Madness (Livro 1)
- Sinopse: The chimneys of industry rise over Adua and the world seethes with new opportunities...
- Personagens conhecidos: Savine dan Glokta, Orso dan Luthar, Leo dan Brock, Rikke
- Locais conhecidos: Adua, Midderland, The North

Glossário obrigatório (use exatamente estas traduções):
- The Union → A União
- The North → O Norte
```

### 2. Glossário consistente entre volumes de uma série

Crie uma série na aba **Séries**, vincule os livros e importe um arquivo `.txt` (uma entrada por linha, aceitando `→` ou `->`):

```text
Moon Harbor → Porto da Lua
Council of Tides → Conselho das Marés
First of the Magi -> Primeiro dos Magos
```

O app aplica apenas os termos relevantes encontrados em cada bloco, economizando tokens e mantendo consistência em toda a trilogia.

### 3. Fluxo rápido de PDF escaneado até o EPUB traduzido

1. Na tela inicial, toque em **PDF escaneado → PDF editável** para aplicar OCR local.
2. Toque em **Converter PDF em EPUB** para gerar um EPUB 3 limpo e importá-lo na biblioteca.
3. Abra o livro → confira os metadados carregados automaticamente → rode a prévia e inicie a tradução.

### 4. Tradução de trecho avulso

Na biblioteca, abra **Traduzir texto** e cole um parágrafo:

> **Original (EN):** *"The lighthouse went dark before dawn."*
> **Tradução (pt-BR):** *"O farol se apagou antes do amanhecer."*

Opcionalmente aplique o glossário de uma série e exporte em **TXT, Markdown, DOCX ou PDF**.

---

## ⬇️ Instalação

1. Em um dispositivo com **Android 14 ou superior** (`arm64-v8a` ou `x86_64`), baixe o APK assinado na [página de Releases](https://github.com/playertwo1/bookconverter-android/releases/latest).
2. Abra o arquivo `.apk` e autorize a instalação pela origem escolhida, se solicitado pelo Android.
3. No app, acesse **Ajustes → Provedores**, configure sua chave (ou login) e escolha o modelo padrão.

> **Privacidade nas buscas de metadados:** nas consultas à Open Library, Wikidata e Hardcover são enviados apenas ISBN, título e/ou autor, além do `User-Agent` do app — **nunca** o conteúdo do livro nem dados pessoais. O token da Hardcover é opcional e enviado apenas à API da Hardcover.

---

## 🏗️ Arquitetura

```mermaid
flowchart TD
    subgraph APP[":app (Android · Jetpack Compose)"]
        UI["Telas Compose<br/>Biblioteca · Séries · Nova Tradução<br/>Atividade · Revisão · Ajustes"]
        VM["ViewModels + StateFlow"]
        ROOM["Room Database<br/>Book · Series · TranslationJob<br/>TranslationChunk · Glossary"]
        WM["WorkManager<br/>TranslationWorker (Sync / Batch)"]
        NDK["NDK / CMake<br/>libmobi nativo (MOBI/AZW3)"]
    end

    subgraph CORE[":core (Kotlin / JVM puro)"]
        EPUB["Parser & Exporter EPUB<br/>Extração de ISBN, TOC e blocos"]
        META["BookMetadataAggregator<br/>Open Library · Wikidata · Hardcover"]
        ENGINE["TranslationEngine & Prompt<br/>BookContext · Glossary · SeriesRag"]
        PROV["Adaptadores de Provedores<br/>OpenAI · Claude · Gemini · OpenRouter"]
    end

    UI --> VM
    VM --> ROOM
    VM --> WM
    VM --> META
    VM --> NDK
    WM --> ENGINE
    ENGINE --> PROV
    WM --> EPUB
    EPUB --> ROOM
```

- **[`app/`](app/)**: interface Material 3 em Jetpack Compose (temas AMOLED, claro e sistema; suporte a fonte ampliada e TalkBack), persistência Room com migrações versionadas, fila em segundo plano via WorkManager, backup ZIP criptografável (credenciais isoladas no Android Keystore) e `libmobi` via CMake/NDK.
- **[`core/`](core/)**: módulo Kotlin/JVM independente do Android com parser/exportador EPUB, agregador de metadados bibliográficos, motor de tradução com retry/backoff/checkpoint e adaptadores dos provedores de IA.

---

## 🛠️ Desenvolvimento

### Pré-requisitos
- **JDK 17**
- **Android SDK 36**, **NDK (Side by side)** e **CMake 3.22.1**

### Comandos locais (build e testes)

```powershell
# Compilar APK debug
.\gradlew.bat :app:assembleDebug

# Rodar toda a suíte de testes unitários (core + app)
.\gradlew.bat :core:test :app:testDebugUnitTest

# Script de CI 100% local (lint + testes)
.\scripts\ci.ps1

# Instalar APK debug via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

*(No Linux/macOS, use `./gradlew` e `./scripts/ci.sh`.)*

Para testes de integração reais com provedores, defina `OPENAI_API_KEY` + `OPENAI_MODEL`, `ANTHROPIC_API_KEY` + `ANTHROPIC_MODEL` ou `GEMINI_API_KEY` + `GEMINI_MODEL`.

---

## 📚 Documentação

- [Especificação do produto e critérios de aceite](docs/spec/README_COMECE_AQUI.md)
- [Índice e precedência dos documentos](docs/README.md)
- [Decisões técnicas (ADRs)](docs/DECISOES.md)
- [Roadmap do projeto](ROADMAP.md)
- [Notas da versão 1.0.0](docs/releases/v1.0.0.md)
