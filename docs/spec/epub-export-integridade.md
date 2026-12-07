# BookConvert Android: garantir capítulos e índice no EPUB exportado

## Objetivo

O EPUB traduzido em pt-BR deve abrir no leitor com todos os capítulos do original, na mesma ordem, e um sumário utilizável. Corrigir a exportação e validar o arquivo antes de compartilhá-lo, sem modificar o livro original nem mudar o formato pt-BR existente. Portar comportamentos e testes, não o código Python do upstream.

Referências: [Bilingual Book Maker v1.3.3](https://github.com/yihong0618/bilingual_book_maker/releases/tag/v1.3.3), [alvos de navegação #583](https://github.com/yihong0618/bilingual_book_maker/pull/583), [NCX sem NAV #586](https://github.com/yihong0618/bilingual_book_maker/pull/586), [sumário vazio #588](https://github.com/yihong0618/bilingual_book_maker/pull/588) e [validação com corpus #585](https://github.com/yihong0618/bilingual_book_maker/pull/585).

## Ponto de partida

- `core/.../epub/Epub.kt`: já lê NAV e NCX; `Verification.tocBroken` conta alvos sem arquivo, não testa a âncora dentro de um arquivo existente. A leitura usa `mapNotNull` para referências inválidas da spine, portanto comparar só as duas listas filtradas não prova que o OPF completo sobreviveu.
- `core/.../epub/EpubExporter.kt`: já preserva arquivos auxiliares e compara ordem, contagens de spine e blocos. Estender a verificação do OPF/XHTML sem substituir o exportador Kotlin nem afrouxar as proteções de importação.
- Começar por `EpubExporterTest.kt` e `ReviewAndEpubExportTest.kt`. Separar leitura interna, validação externa e teste físico.

## Regras de exportação

1. Comparar a spine **declarada** no OPF com a do original, item por item, na ordem, sem excluir capítulos sem texto ou entradas não lineares. Checar referências até seus arquivos no manifesto e no ZIP. Não fabricar capítulo ausente, nem publicar uma saída aparentemente bem-sucedida se o conteúdo obrigatório não puder ser preservado.
2. Manter o sumário válido e sua hierarquia quando existente. Para EPUB 2 com apenas NCX, tratar como entrada válida; preservar o NCX e o formato EPUB 2, sem impor migração para EPUB 3. Para EPUB 3 sem NAV utilizável, usar NCX válido quando houver, ou gerar sumário a partir da spine. Se não houver rótulo de capítulo disponível, usar “Capítulo N”, sem IA e sem inventar títulos. Não criar entradas para deslocar a ordem de leitura.
3. Resolver links relativos e seus fragmentos a partir do arquivo NAV/NCX correto. Validar a existência do documento e da âncora, sem confundir arquivos com nomes iguais em diretórios distintos. Garantir unicidade dos IDs gerados e evitar entradas geradas repetidas acidentalmente; preservar entradas legítimas distintas que apontam ao mesmo alvo. Se um item tem caminho válido mas âncora inexistente, aceitar reparo ao início do capítulo apenas quando inequívoco e reportado; não deixar links quebrados gerados.
4. Preservar bytes do original, conteúdo não traduzível, imagens, CSS/fontes e metadados necessários. Manter limitação de caminhos, recusa de DRM, ordem do `mimetype` no ZIP e compatibilidade do EPUB pt-BR. Não buscar arquivos externos nem enviar exemplares para serviços.
5. Validar a saída antes do compartilhamento. Falha irrecuperável: nenhum arquivo apresentado como aprovado e mensagem com capítulo ou item; reparo conservador: aviso claro sem interromper uma exportação válida. Não registrar texto de livros ou caminho privado em evidências.

## Testes de aceite

- Fixtures EPUB 2 e 3 pequenas e geradas para testes, sem obras comerciais: EPUB 2 com NCX, EPUB 3 com NAV, EPUB 3 com NAV ausente/vazio e NCX utilizável, EPUB 3 sem índice, ordem de três capítulos incluindo um só com imagem, arquivo de capítulo ausente do ZIP, âncora inexistente, capítulos em subpastas e âncoras homônimas em arquivos distintos. Cobrir hierarquia e destinos legítimos repetidos versus IDs/links gerados em duplicidade.
- Conferir OPF, spine e cada link em leitura independente do Kotlin; rodar EPUBCheck no checkout/CI para as saídas esperadas válidas, sem adicionar Java/EPUBCheck como dependência no APK. Confirmar que o SHA-256 do original não muda e que a saída conserva a tradução e imagens.
- No S25, exportar dois EPUBs sintéticos e abrir em dois leitores (por exemplo, ReadEra e Moon+); navegar pelo sumário e conferir primeiro, intermediário e último capítulo. Registrar modelo/build, leitores, resultado e `NOT_RUN` se não validado no aparelho.

**Fora desta PR de implementação:** novo modo de exportação bilíngue, PDF → EPUB, recuperação de lotes de tradução e mudanças de provedores.

**Estado:** a implementação e a suíte JVM da `core` estão concluídas nesta branch. EPUBCheck e validação física no S25 com dois leitores permanecem `NOT_RUN`.
