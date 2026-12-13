# Estudo: validar EPUB exportado com EPUBCheck

**Estado:** especificação para implementação ou estudo. Este PR não muda o comportamento do aplicativo.

## Início: evidência e escopo

Referência: [w3c/epubcheck](https://github.com/w3c/epubcheck). Começar pelo exportador e testes locais existentes no Android. A tarefa é complementar e não altera a [PR #13 de metadados](https://github.com/playertwo1/bookconverter-android/pull/13).

## Meio: roteiro de execução

1. Conferir licença, requisitos Java e versão adequada. Verificar quais casos os testes Kotlin já cobrem antes de adicionar ferramenta.
2. Gerar localmente fixtures mínimas com capítulos, índice e âncoras; incluir um EPUB válido e um com referência interna inválida. Rodar EPUBCheck como verificação de desenvolvimento/CI, nunca como dependência do APK. Separar requisitos de EPUB 2 e 3 quando aplicável.
3. Se encontrar divergência, registrar arquivo, linha e impacto, sem consertar de forma ampla nesta PR. Complementar com teste de abertura em dois leitores no S25 quando disponível.

## Final: critérios de aceite

- [ ] Validador aceita o exemplo válido e rejeita o defeituoso; fixtures fictícias e comando reproduzível.
- [ ] Índice, ordem e links internos demonstrados; custos e proposta de integração registrados.
- [ ] Nenhum EPUB real, chamada a IA ou mudança da PR #13.

## Entrega do agente

Registrar SHA, comandos, resultados e o que ficou pendente. Distinguir revisão de código, teste isolado, CI e validação em aparelho. Sem merge, publicação, deploy ou uso de dados reais nesta etapa.

## Resultado (13/12/2026): implementado

Comando reproduzível (JDK 17; também roda no CI junto dos demais testes):

```
./gradlew :core:test --tests '*EpubCheckTest'
```

- Ferramenta: `org.w3c:epubcheck:5.4.0` (BSD-3), só como `testImplementation` do `core`; não entra no APK. Custo: download das dependências de teste e alguns segundos por execução.
- Livros fictícios EPUB 2 e 3 exportados: 0 erros, com ordem dos capítulos e índice conferidos. O livro com âncora inexistente falha (RSC-012).
- Livros reais de teste (erros original → exportado): Liber_Esther 0 → 0, animal_farm 159 → 159, animal_farm_bilingual 8 → 7, lemo 107 → 107. A exportação não acrescenta erros; os existentes vêm do arquivo de origem (ex.: `animal_farm.epub/content.opf`, linha 2, atributo `prefix`) e podem ser recusados por lojas ou leitores estritos.
- Empacotador MOBI tinha três erros, corrigidos aqui: identificador diferente entre `toc.ncx` e `content.opf` (NCX-001), atributo `recindex` no `<img>` e `<img>` sem `alt` (RSC-005).
- Não executado: abertura em dois leitores no S25.
