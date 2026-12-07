# Spec: enxugar a libmobi vendored

**Repositório:** `playertwo1/bookconverter-android`  
**Prioridade:** P (cortar)  
**Estado:** READY (só especificação; a implementação fica para outro responsável)  
**Origem:** auditoria do Revisor de PR em 06/12/2026, achado 4 (bookconverter-android). Aprovado pelo Rafael em 07/12/2026 para abrir PR com spec.  
**Conferido no `main` em `f095708166f4cc9bf7b680ced13a2cc253c739a1` (`docs(release): SHA-256 do APK v1.1.5`).** O achado citava `app/src/main/cpp/libmobi` no mesmo commit (`f0957081`). Nada mudou nesse ponto.  
**Este PR não contém implementação.** Abre apenas este documento para outro responsável executar o trabalho.

## Problema

A cópia vendored de `libmobi` em `app/src/main/cpp/libmobi` traz a árvore inteira do projeto original, inclusive testes com amostras `.mobi`, projetos Visual Studio e Xcode, ferramentas de linha de comando e workflows do GitHub. O app **não usa** nada disso no build: `app/src/main/cpp/CMakeLists.txt` só compila arquivos de `libmobi/src/*.c` (lista explícita) mais `mobi_jni.c`.

Evidência no `main` atual (`f095708166f4cc9bf7b680ced13a2cc253c739a1`), medidas com `du` neste checkout:

| Caminho | `du -sh` | `du -sb` (bytes) |
| --- | --- | --- |
| `app/src/main/cpp/libmobi` (total) | 7.6M | 7.502.699 |
| `tests/` | 6.3M | 6.345.729 |
| `tests/samples/` | 5.7M | 5.851.967 |
| `tests/md5/` | 600K | 486.498 |
| `src/` | 956K | 886.807 |
| `tools/` | 140K (`du -sh`) | 107.475 |
| `msvc/` | 100K (`du -sh`) | 62.734 |
| `mobi.xcodeproj/` | 48K (`du -sh`) | 42.918 |
| `.github/` | — | 6.742 |

Detalhe do que o Revisor resumiu como «46 arquivos, 6,3 MB de amostras `.mobi`»: `tests/` tem de fato **46 arquivos** e **6,3M**, mas isso é a pasta inteira, não só as amostras. Em `tests/samples/` há 12 arquivos (11 `.mobi` e 1 `sample-invalid-indx.fail`, 5.851.967 bytes). Os outros 34 são 32 checksums em `tests/md5/`, mais `tests/Makefile.am` e `tests/test.sh.in`.

`app/src/main/cpp/CMakeLists.txt:7` define `LIBMOBI_DIR` como `${CMAKE_CURRENT_SOURCE_DIR}/libmobi/src`. As linhas 26-43 listam exatamente estes 16 `.c`: `buffer`, `compression`, `debug`, `encryption`, `index`, `memory`, `meta`, `opf`, `parse_rawml`, `randombytes`, `read`, `sha1`, `structure`, `util`, `write`, `xmlwriter`. O alvo `mobi_jni` (linhas 45-50) junta esses arquivos a `mobi_jni.c` e liga `log` e `z` (linhas 52-56). Os `CMakeLists.txt` de `libmobi/` e `libmobi/src/` **não** são invocados; o de `libmobi/CMakeLists.txt` até faria `add_subdirectory(tools)`, o que o build do app evita.

A cópia foi vendored no commit `1a85796267aba28944127848b17fa52366777616` (20/11/2026, «feat: D1 — suporte a MOBI/AZW3 sem DRM via libmobi NDK + empacotamento EPUB»), já com `tests/`, `tools/`, `msvc/` e o Xcode.

O app não roda os testes upstream da `libmobi`. Manter 6,3M de amostras no histórico de trabalho (e em cada clone completo) não ajuda o produto.

## Versão vendored e licença

A versão embutida é **libmobi 0.12**:

- `app/src/main/cpp/CMakeLists.txt:10` define `-DPACKAGE_VERSION="0.12"`.
- `app/src/main/cpp/libmobi/configure.ac:5` tem `AC_INIT([libmobi], [0.12])`.
- `app/src/main/cpp/libmobi/ChangeLog` registra «Version 0.12» em 2024-06-17 (entrada logo abaixo de correções de 2024-10-29 no CMake/Actions, ainda na série 0.12).
- Origem: [bfabiszewski/libmobi](https://github.com/bfabiszewski/libmobi). Cabeçalhos em `src/` (por exemplo `src/config.h` e `src/mobi.h`) trazem «Copyright (c) … Bartek Fabiszewski» e «Licensed under LGPL, either version 3, or any later».

Licença: **LGPL-3.0-or-later**.

- `app/src/main/cpp/libmobi/COPYING` é o texto da GNU Lesser General Public License, Version 3, 29 June 2007.
- `app/src/main/cpp/libmobi/README.md:137-138` afirma: «LGPL, either version 3, or any later».

Obrigação relevante para este corte: ao distribuir o app que incorpora a biblioteca, o projeto precisa continuar oferecendo o **Corresponding Source** da `libmobi` como ela é compilada aqui, o texto da licença e os avisos de copyright. Isso está em `src/` (os `.c` e `.h` usados, e o restante da pasta `src/`) mais `COPYING` e o `CMakeLists.txt` do app que de fato constrói a biblioteca. `tests/`, `tools/`, `msvc/`, `mobi.xcodeproj/` e os workflows upstream **não** entram no build e não são necessários para relinkar ou reconstruir a cópia que o app usa.

Não alterar o modelo de linkage neste trabalho: hoje os fontes da `libmobi` entram no mesmo `.so` que o JNI (`mobi_jni`), ligando `z` e `log`. Isso já era assim no D1; enxugar pastas não usadas não piora nem corrige essa forma de combinação. Também não é recorte desta spec acrescentar uma tela de avisos LGPL no app (hoje não há menção à licença na UI).

## Desenho proposto

**Decisão:** apagar do working tree só o que o CMake do app não usa, e **manter** o que é fonte, cabeçalho, licença ou identificação da versão 0.12.

Não reescrever o histórico (`git filter-repo` / `filter-branch` / BFG). Os arquivos continuam recuperáveis no commit `1a85796` e no `main` atual. O ganho aparece nos clones novos e no tamanho do working tree.

### Manter (obrigatório)

- `app/src/main/cpp/libmobi/src/` **inteira** (38 arquivos neste checkout): os 16 `.c` listados no CMake, os `.h` correspondentes (o JNI inclui `mobi.h` em `app/src/main/cpp/mobi_jni.c:10`; o CMake adiciona `libmobi/src` em `include_directories`, linhas 21-24), `config.h`, `miniz.c` e `miniz.h` (não entram no alvo atual, que usa `z` em vez de `USE_MINIZ`, mas fazem parte da fonte upstream e ficam), e também `src/CMakeLists.txt` e `src/Makefile.am` (pequenos, e o `src/CMakeLists.txt` documenta a lista oficial de fontes).
- `app/src/main/cpp/libmobi/COPYING` (texto da LGPL-3).
- `app/src/main/cpp/libmobi/README.md` (descrição, licença e créditos).

Não tocar em `app/src/main/cpp/CMakeLists.txt` nem em `app/src/main/cpp/mobi_jni.c`, salvo se, depois do corte, o configure do CMake quebrar por um caminho que esta spec não previu — o esperado é que não quebre, porque ambos só referenciam `libmobi/src`.

### Manter (recomendado, identificação da versão)

Estes arquivos não são compilados pelo app, mas são pequenos e são a prova da versão 0.12:

- `app/src/main/cpp/libmobi/ChangeLog` (19.050 bytes; contém «Version 0.12»).
- `app/src/main/cpp/libmobi/configure.ac` (13.279 bytes; `AC_INIT([libmobi], [0.12])`).

Quem implementar deve mantê-los, a menos que haja um motivo explícito e documentado para tirá-los. Se forem removidos, a versão 0.12 precisa continuar registrada em algum arquivo que permaneça na árvore (o `PACKAGE_VERSION` do CMake do app já o faz, mas o ChangeLog é a trilha do upstream).

### Remover

Apagar estas pastas e arquivos, que o build do app não referencia:

| Caminho | Arquivos | Bytes (`du -sb`) | O que é |
| --- | --- | --- | --- |
| `app/src/main/cpp/libmobi/tests/` | 46 | 6.345.729 | `samples/` (11 `.mobi` + 1 `.fail`), `md5/` (32 checksums), `Makefile.am`, `test.sh.in` |
| `app/src/main/cpp/libmobi/tools/` | 13 | 107.475 | `mobitool`, `mobimeta`, `mobidrm`, `common.c`/`common.h`, man pages, `win32/getopt`, CMake/Makefile |
| `app/src/main/cpp/libmobi/msvc/` | 9 | 62.734 | `libmobi.sln`, vcxproj e `packages.config` |
| `app/src/main/cpp/libmobi/mobi.xcodeproj/` | 1 | 42.918 | `project.pbxproj` |
| `app/src/main/cpp/libmobi/.github/` | 3 | 6.742 | `workflows/build.yml`, `codeql-analysis.yml`, `coverity-scan.yml` (não são workflows deste repositório; o GitHub só lê `.github/` na raiz) |
| `app/src/main/cpp/libmobi/.travis.yml` | 1 | 1.289 | CI antigo do upstream |
| `app/src/main/cpp/libmobi/autogen.sh` | 1 | 62 | autotools |
| `app/src/main/cpp/libmobi/Makefile.am` | 1 | 186 | autotools (o da raiz; o de `src/` permanece) |
| `app/src/main/cpp/libmobi/libmobi.pc.in` | 1 | 310 | pkg-config |
| `app/src/main/cpp/libmobi/CMakeLists.txt` | 1 | 3.393 | CMake do upstream (chama `tools/`; o app não o usa) |
| `app/src/main/cpp/libmobi/AUTHORS` | 1 | 0 | vazio |
| `app/src/main/cpp/libmobi/NEWS` | 1 | 0 | vazio |

Com `src/` + `COPYING` + `README.md` + `ChangeLog` + `configure.ac` preservados, saem cerca de **6,3M** do working tree (o grosso é `tests/`). O total restante da pasta `libmobi` fica na casa de ~0,9M.

Não apagar `miniz.c` / `miniz.h` só porque o alvo atual liga `z`. Não apagar cabeçalhos de arquivos `.c` que hoje não estão na lista do CMake se eles residirem em `src/` — a regra é manter `src/` intacta.

## Como implementar

1. No ramo de implementação, a partir do `main` atual, remover **somente** os caminhos da tabela «Remover», com `git rm -r` (para pastas) e `git rm` (para arquivos avulsos). Não usar `git rm` em `src/`, `COPYING`, `README.md`, `ChangeLog` ou `configure.ac`.

2. Não editar `app/src/main/cpp/CMakeLists.txt`, `mobi_jni.c`, `app/build.gradle.kts` nem testes do app/core, a menos que o configure do CMake prove um caminho quebrado — o que não é esperado.

3. Conferir com `git diff --stat` que nenhum arquivo de `libmobi/src/`, `COPYING` ou `README.md` foi tocado, e que `mobi_jni.c` e o CMake do app também não.

4. Rodar `./gradlew :app:assembleDebug` (ou `./gradlew assembleDebug`) com a toolchain do README (JDK 17, SDK 36, NDK side-by-side, CMake 3.22.1). O APK de debug precisa ser gerado e a biblioteca `mobi_jni` compilada para `arm64-v8a` e `x86_64`. Os testes JVM (`:core:test :app:testDebugUnitTest`) não dependem de `libmobi/tests/` e devem continuar passando; rodar essa suíte é recomendado, não um substituto do `assembleDebug`.

5. Não rodar, e não tentar preservar, o `tests/test.sh.in` do upstream. Esses testes deixam de existir no working tree de propósito. O teste instrumentado `app/src/androidTest/java/io/github/playertwo1/bookconverter/data/MobiNativeTest.kt` permanece (está fora de `libmobi/`) e não é obrigatório rodá-lo neste recorte (precisa de aparelho ou emulador).

### O que não muda

- Versão compilada (`PACKAGE_VERSION="0.12"`), flags (`USE_ENCRYPTION`, `USE_XMLWRITER`, etc.) e lista de `.c` do CMake do app.
- ABI `arm64-v8a` e `x86_64`, minSdk 34, compileSdk 36.
- O código Kotlin/JNI de importação MOBI/AZW3.
- O histórico git dos arquivos removidos.
- A licença e os cabeçalhos de copyright dentro de `src/`.

### Arquivos que mudam na implementação

| Arquivo / pasta | Mudança |
| --- | --- |
| `app/src/main/cpp/libmobi/tests/` | Remover. |
| `app/src/main/cpp/libmobi/tools/` | Remover. |
| `app/src/main/cpp/libmobi/msvc/` | Remover. |
| `app/src/main/cpp/libmobi/mobi.xcodeproj/` | Remover. |
| `app/src/main/cpp/libmobi/.github/` | Remover. |
| `app/src/main/cpp/libmobi/.travis.yml` | Remover. |
| `app/src/main/cpp/libmobi/autogen.sh` | Remover. |
| `app/src/main/cpp/libmobi/Makefile.am` | Remover (só o da raiz). |
| `app/src/main/cpp/libmobi/libmobi.pc.in` | Remover. |
| `app/src/main/cpp/libmobi/CMakeLists.txt` | Remover (só o da raiz de `libmobi/`; o de `src/` permanece). |
| `app/src/main/cpp/libmobi/AUTHORS` | Remover. |
| `app/src/main/cpp/libmobi/NEWS` | Remover. |

Nenhum outro arquivo precisa mudar.

## Testes de regressão

Descrever o cenário; **não** apagar pastas nem rodar o Gradle neste PR. Nesta máquina não há JDK nem Android SDK, então `assembleDebug` e a suíte JVM estão `NOT_RUN`.

Na implementação:

- [ ] `./gradlew assembleDebug` conclui com sucesso no checkout já enxuto e gera `app/build/outputs/apk/debug/app-debug.apk`.
- [ ] O `.so` de `mobi_jni` aparece para `arm64-v8a` e `x86_64`.
- [ ] `git grep` / `find` não encontram `libmobi/tests`, `libmobi/tools`, `libmobi/msvc`, `libmobi/mobi.xcodeproj` nem `libmobi/.github` no working tree.
- [ ] `libmobi/src`, `libmobi/COPYING` e `libmobi/README.md` estão intactos (mesmo conteúdo do `main`).
- [ ] Recomendado: `:core:test :app:testDebugUnitTest` continua verde. `ProviderSpikeTest` pode ser pulado sem chaves, como já acontece hoje.
- [ ] `MobiNativeTest` (instrumentado) permanece no repositório; executá-lo é opcional neste recorte (`NOT_RUN` é aceitável se não houver emulador/aparelho).

## Critérios de aceite

- [ ] AC-01. As pastas e arquivos da tabela «Remover» saíram do working tree. `src/`, `COPYING` e `README.md` (e, salvo justificativa, `ChangeLog` e `configure.ac`) permaneceram.
- [ ] AC-02. `app/src/main/cpp/CMakeLists.txt` e `mobi_jni.c` não foram alterados (ou só o foram com justificação e evidência de um caminho quebrado, o que não é o caso esperado).
- [ ] AC-03. `./gradlew assembleDebug` passa e gera o APK de debug com `mobi_jni` nas duas ABIs.
- [ ] AC-04. `COPYING` (LGPL-3) e os cabeçalhos de copyright em `src/` continuam no repositório. Nenhum arquivo de `src/` foi apagado.
- [ ] AC-05. O histórico não foi reescrito. Os arquivos removidos ainda existem no `main` anterior e no commit `1a85796`.
- [ ] AC-06. Não foi adicionado workflow, testdata substituta, nem mudança de comportamento no importador MOBI/AZW3.

## Riscos

- Apagar `src/` ou `COPYING` por engano quebraria o build ou a obrigação da LGPL. A conferência do `git diff --stat` no passo 3 existe para evitar isso.
- Se alguém no futuro quiser rodar a suíte original da `libmobi`, ela não estará mais no working tree. Dá para recuperar pelo git (`1a85796` ou o `main` anterior). O app nunca executou essa suíte no CI (este repositório sequer tem workflow hoje).
- `src/config.h` inclui `../config.h` só quando `HAVE_CONFIG_H` está definido. O CMake do app **não** define isso; não criar um `config.h` na raiz de `libmobi` nem apagar `src/config.h`.
- `miniz.c` não é compilado hoje. Removê-lo sairia do recorte e tiraria fonte corresponding se no futuro o build deixar de usar `z`. Manter.
- Clones rasos já existentes não encolhem sozinhos; o ganho vale para checkouts novos e para o working tree. Não usar `filter-repo` para «limpar de vez» o histórico, a menos que o Rafael peça isso à parte.
- Há um `.github/workflows` **dentro** da `libmobi`. Removê-lo é correto e **não** cria nem apaga workflows do repositório `bookconverter-android` (que hoje não tem `.github/` na raiz). Mesmo assim, se o token da implementação não tiver escopo `workflow`, um push que só apaga YAML **dentro** de `app/src/main/cpp/libmobi/.github/workflows/` em geral **não** precisa desse escopo — esses arquivos não são workflows do repositório. Se o GitHub recusar o push, tirar essa pasta pela interface ou pedir o escopo; não é o caso típico.

## Fora de escopo

- Implementação neste PR (este arquivo é a entrega).
- Criar o workflow de CI do repositório (spec e PR irmãos, achado 3 da mesma auditoria).
- Atualizar a `libmobi` para uma versão posterior à 0.12.
- Separar `libmobi` em um `.so` próprio, mudar flags (`USE_ENCRYPTION`, `USE_XMLWRITER`, zlib vs miniz) ou acrescentar aviso de licença na UI.
- Rodar testes instrumentados ou reescrever o histórico git.
- Enxugar outros binários ou pastas fora de `app/src/main/cpp/libmobi`.
