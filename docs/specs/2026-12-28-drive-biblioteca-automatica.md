# Spec: conectar o Google Drive e organizar livros na importação

**Repositório:** `playertwo1/bookconverter-android`

**Prioridade:** P1 para conexão e organização, P2 para completar a apresentação

**Estado:** PROPOSTA em 28/12/2026. Implementação e validação no S25 Ultra NOT_RUN.

**Origem:** pedido do proprietário. [Roadmap vigente, D6–D14](../../ROADMAP.md#depois). Estes códigos são entregas, distintos das [decisões D1–D11](../DECISOES.md).

## Resultado para quem usa

Em Ajustes, tocar **Conectar Google Drive**, escolher a conta e conceder acesso se o Google pedir. Mostrar destino e ação **Enviar teste**. Ativar envio ao concluir tradução continua opcional. Importar livros funciona sem conta Google e nunca os envia ao Drive.

Ao adicionar um livro, exibi-lo imediatamente com os dados locais. Depois de uma única escolha sobre consultas online, completar lacunas em segundo plano. Na Biblioteca, alternar **Recentes / Autores / Séries**, abrir um grupo e ver capa, título e número. No detalhe, mostrar sinopse, fontes, edição e correção. Só oferecer revisão quando houver dúvida. Nenhum diálogo por volume, nenhuma tradução automática.

## Evidências do checkout 14d668e (v1.8.0)

Caminhos relativos a `io/github/playertwo1/bookconverter` em `app/src/main/java` e `core/src/main/kotlin`.

| Hoje | Consequência para a mudança |
|---|---|
| `ui/settings/SettingsScreen.kt` pede Client ID, segredo opcional e configuração de retorno na porta 1455. `core/provider/GoogleDriveClient.kt` abre listener em 127.0.0.1, podendo mudar de porta, usa navegador e escopo drive completo. | Configuração técnica no celular, risco de divergência do retorno e acesso maior que o necessário. A [migração do Google](https://developers.google.com/identity/protocols/oauth2/resources/loopback-migration) exclui loopback para clientes Android. Isso não prova falha de toda credencial desktop existente. |
| `data/GoogleDriveSettings.kt` protege tokens e segredo com Keystore, renova acesso e guarda pasta. `worker/TranslationWorker.kt` tenta enviar EPUB ao concluir e registra falhas em log. | Preservar destino e intenção de envio. Separar falha do Drive do sucesso da tradução e tornar a pendência visível. |
| `ui/library/LibraryViewModel.kt` e `PdfConversionViewModel.kt` convergem em `data/BookImporter.kt`. Há cópia privada, detecção de formato, conversão MOBI/AZW3 e vínculo de série por nome e autor. `core/epub/Epub.kt` lê primeiro criador, ISBN e coleção EPUB 3 ou Calibre. | Um ponto comum para EPUB direto e convertido, inclusive PDF adicionado após conversão. Exportar PDF convertido sem adicionar fica fora. Faltam coautores estruturados, posição local e capa persistida. |
| Room v12 em `data/AppDatabase.kt` tem SHA-256 único, autor textual, idioma, ISBN, editora, data, resumo, série, posição textual, IDs externos e fontes JSON. Lista por importação recente. `ui/series/SeriesScreen.kt` já ordena posições numéricas. | Reaproveitar Book e Series, filtros e ordenação. Agrupar por consulta, sem mover originais nem duplicar linhas de livro. |
| `ui/translate/NewTranslationViewModel.kt` busca ao abrir Nova Tradução e usa confirmedEditionForAutoApply com o ISBN antes de aplicar campos. `ui/series/SeriesViewModel.kt` oferece revisão. `data/BookMetadataApplier.kt` prevê substituições e limpeza na confirmação. | Antecipar a busca e unificar sua política. A seleção automática precisa de operação parcial própria, sem limpar campos ausentes ou substituir listas. |

## D6 e D7 · Autorização e envio

**D6 — configuração do mantenedor.** Habilitar Drive API no projeto Google Cloud, configurar marca, público, escopos e usuários de teste conforme o modo de publicação. Registrar cliente OAuth Android para `io.github.playertwo1.bookconverter` e SHA-1 de cada assinatura efetiva (debug e APK distribuído, verificar variantes). Validar Play services e dependência de autorização no módulo Android. Nunca distribuir segredo ou chave de assinatura. Documentar no futuro como recompilações com outra assinatura exigem registro próprio.

Usar [AuthorizationClient](https://developer.android.com/identity/authorization) ao solicitar Drive. Tratar retorno imediato ou resolução via Activity Result, cancelamento, recriação da tela e conta revogada. Sem identidade de aplicativo obrigatória. Credential Manager só se for necessária seleção explícita de identidade adicional. Verificar a conta autorizada antes de associar destino, por exemplo via Drive about.get com campos mínimos de usuário. Se não for possível verificar, pedir reconexão antes de qualquer envio. Falha de assinatura/configuração deve orientar o mantenedor, sem formulário de segredo. Sem Play services, manter uso local e exportação via seletor Android.

| Alternativa | Compatibilidade e limite |
|---|---|
| [drive.file](https://developers.google.com/workspace/drive/api/guides/api-specific-auth) e pasta BookConverter criada pelo app | Recomendada. Guardar ID por conta e marcador privado da pasta. Reutilizar após reconexão, reconciliar criação interrompida e nunca escolher só pelo nome. Não oferece navegação irrestrita em pastas antigas. |
| Escopo drive completo | Preserva navegação ampla, mas é restrito, expõe arquivos alheios e pode exigir verificação adicional. Fora do padrão proposto. |
| SAF com provedor Drive instalado | Útil para salvar manualmente. Disponibilidade e permissões dependem do provedor. Não garante o fluxo de envio automático. |
| OAuth no navegador com [AppAuth-Android](https://github.com/openid/AppAuth-Android) ou backend com acesso offline | AppAuth demonstra navegador externo e PKCE, mas não elimina restrições de retorno do Google. Servidor poderia manter renovação delegada, com custo de operação e custódia incompatível com a premissa local. |

**D7 — continuidade.** Injetar obtenção de token no adaptador Android, manter HTTP de arquivos no core. Solicitar autorização válida sob demanda, sem presumir refresh token local. Provar com tela apagada e processo reiniciado que a autorização silenciosa funciona na versão escolhida. Se exigir interação, marcar **Reconectar para enviar** e resolver apenas no primeiro plano. Em 401 invalidar token e tentar uma vez, em 403 distinguir permissão de cota, em 429/5xx usar espera limitada. Tornar o envio pendente persistente por conta, destino, job e revisão da saída. Reconciliar resposta perdida por ID remoto previamente reservado ou marcador antes de repetir. Nunca reenviar tradução nem cobrar IA por falha de upload.

Na atualização, manter configurações legadas protegidas até a troca confirmada. Suspender envio ao trocar identidade, validar acesso à pasta antiga e pedir escolha explícita se inacessível. Não redirecionar silenciosamente para a raiz. Confirmar nova conta e destino antes de retomar pendências, sem transferi-las entre contas. Após migração remover credenciais antigas locais, explicar revogação do acesso antigo. Desconectar interrompe fila e limpa vínculo local, oferecer revogação explícita sem apagar arquivos. Se o teste silencioso falhar, entregar envio assistido com pendência visível e marcar automático NOT_RUN ou FAIL conforme a evidência.

## D8 a D11 · Pipeline da biblioteca

**D8 — extrair sem rede.** No OPF, ler criadores e papéis, preservando ordem e grafia. Preferir autores identificados, excluir editor/tradutor quando o papel for conhecido. Associar `belongs-to-collection` do tipo série ao respectivo `group-position` por `refines`. Usar `calibre:series` e `calibre:series_index` como par alternativo. Nunca combinar posição de outra coleção. Múltiplas séries plausíveis ou divergentes vão para revisão. Ler descrição sem HTML ativo e imagem do manifesto `cover-image` ou referência EPUB 2 `meta name="cover"`. Arquivo sem título recebe nome legível provisório, sem usá-lo como prova de identidade.

Migrar Room da v12 ou da versão vigente sem recriar tabelas com perda. Manter author para compatibilidade, adicionar relação ordenada livro–autor, referência de capa privada, estado de busca, revisão e origem/bloqueio por campo, inclusive edições manuais vazias. Preservar IDs, fontes JSON, vínculos, jobs e glossários. Autor legado entra inteiro sem quebrar sobrenomes por vírgula. Tratar valores antigos de origem incerta como protegidos. SHA identifica arquivo, ISBN identifica edição. Dois arquivos diferentes com mesmo ISBN continuam distintos.

**D9 — navegação local.** Recentes continua padrão. Cada coautor aponta para o mesmo livro, contado uma vez nos totais gerais. Normalizar espaços e caixa para agrupamento, conservar acentos e distinguir identificadores incompatíveis. Sem evidência para unir pseudônimos, manter separados. Resolver série por ID externo compatível ou nome normalizado e autoria inequívoca. Criar uma vez em transação se a evidência for suficiente e não houver colisão. Nunca fundir séries homônimas, alterar memória, glossário ou vínculo manual por inferência. Autor ausente com homônimos exige revisão. Exibir **Autor desconhecido** e **Sem série**. Ordenar volumes por decimal positivo ou zero, aceitar vírgula decimal, depois título e ID, desconhecidos por último. Preservar rótulos especiais sem inventar número pela data, nome do arquivo ou ordem de entrada. Reutilizar comparador na aba Séries. Aplicar filtros existentes antes de agrupar.

**D10 — completar com segurança.** Oferecer uma vez **Completar online** ou **Só neste aparelho**, reversível em Ajustes. Até consentimento, nenhuma consulta automática, inclusive em Nova Tradução. Explicar que ISBN, título e autor podem revelar hábitos de leitura. Enviar só os campos necessários, IDs públicos para detalhes/capa e identificação do cliente. Nunca arquivo, trechos, caminho, conta Drive ou token de outro provedor. Busca manual avulsa exige ação informada e não liga a automação.

Após commit de livro novo, agendar trabalho único por livro e revisão com WorkManager e rede disponível. Reconciliar pendências na inicialização se o processo morrer entre commit e agendamento. Reimportação idêntica, rotação e abertura de Nova Tradução observam o mesmo estado. Reutilizar `core/metadata/BookMetadataAggregator.kt`, provedores e diálogo de revisão. Cache por consulta normalizada e provedor, fila limitada por serviço, respeitar Retry-After e [política da Open Library](https://openlibrary.org/developers/api). Após três tentativas transitórias oferecer **Tentar de novo**. Falha isolada permite resultado parcial. Cancelar ao excluir livro ou desativar rede, descartar respostas tardias.

| Evidência | Decisão automática |
|---|---|
| ISBN válido com dígito verificador, ISBN-10/13 equivalente, edição única e sem contradição de autoria, idioma ou título confiável | Completar campos vazios da edição e da obra vinculada. Resultado de busca que só lista vários ISBNs exige confirmar a edição. |
| Sem ISBN confiável, título e autor normalizados exatos, obra única e sem conflito | Completar somente dados da obra, como sinopse e série confirmada. Não importar ISBN, editora, data ou capa específica de outra edição. |
| Só título, arquivo genérico, empate, ISBN divergente ou série conflitante | Manter local, mostrar **Revisar** com diferenças, idioma, edição e fontes. Permitir aceitar campos, ignorar ou corrigir. Não repetir sugestão descartada para a mesma revisão. |
| Nenhum resultado ou offline | Distinguir **Não identificado** de **Aguardando rede**. Manter uso e tradução disponíveis. Rebuscar após correção ou solicitação, sem laço de consultas. |

Prioridade por campo: manual protegido, local confiável, externo confirmado, provisório. Em transação reler livro, revisão e bloqueios antes de gravar diferenças. Se excluído ou alterado, descartar resultado obsoleto e reavaliar se necessário. Nunca recriar livro, mudar contexto de job já iniciado ou substituir dados da série compartilhada. Registrar fonte e identificador por campo, incluir posição apenas com vínculo seguro. Não automatizar personagens, lugares ou glossário.

**D11 — capa e sinopse.** Preferir capa incorporada. Na ausência, usar ID de capa da edição Open Library ou [Covers API](https://openlibrary.org/dev/docs/api/covers) por ISBN confirmado com `?default=false`. Só HTTPS em hosts autorizados, conferir redirecionamentos, tipo, dimensões e tamanho antes de decodificar. Propor limites iniciais de 5 MiB e 16 MP, miniatura de até 512 px, gravação temporária privada e troca atômica. Invalidar ao trocar edição e limpar órfãos na exclusão. Em 404, corrupção ou excesso, mostrar capa tipográfica e manter o livro. Imagem local independe da consulta online.

Para resumo, preferir descrição local, depois descrição da edição ou obra correspondente da Open Library ou Hardcover. Preferir idioma do livro, indicar idioma alternativo e fonte. Respeitar o limite atual de 400 caracteres do resumo breve. Não apresentar primeira frase ou rótulo curto do Wikidata como sinopse. Sem texto adequado, mostrar **Resumo indisponível**. Sem geração paga ou extração de capítulos. Wikidata P179 com qualificador P1545 e Hardcover com posição explícita complementam séries. Conflito entre ordens de publicação e leitura pede revisão.

## D12 a D14 · Identidade visual e movimento

**D12 — direção editorial.** Preservar o índigo e os modos AMOLED, claro e sistema de `ui/theme/Theme.kt`. Usar a família serifada do projeto nos títulos de obra e a sans nos controles. Criar estilos semânticos para título, autoria, metadado, legenda e número tabular. Em vez de empilhar cartões, separar linhas por respiro e alinhamento. Reservar superfícies elevadas para menus, seletores e folhas de ação. No AMOLED, manter o fundo preto e diferenciar superfícies por contraste tonal. No claro, usar fundo de papel neutro. Aplicar o índigo à ação principal e à seleção. Sucesso, espera e erro sempre combinam texto e símbolo.

Definir no tema ritmo de 4/8 dp, margens compactas de 16 dp e alvos de 48 dp. Em `AppScaffold`, preservar as rotas, posição de leitura e estado das abas. Testar barras do sistema, teclado, retorno e mudança de tema. Validar contraste de texto comum de 4,5:1 e componentes de 3:1. Com fonte a 200%, permitir expansão vertical e empilhar ações sem perder rótulos.

**D13 — a capa como ponto de orientação.** Na `LazyColumn` da Biblioteca, reservar uma coluna de proporção 2:3 para capa ou composição tipográfica com as iniciais da obra. Ao lado, título em primeiro plano, autoria, série e volume em seguida. Situar o estado da tradução junto à ação de continuar. Manter Importar ao alcance do polegar, sem encobrir a última linha. Recentes, Autores e Séries compartilham estrutura, busca quando disponível e filtros. Em Séries, alinhar número, miniatura e título em colunas, com lacuna explícita para ordem desconhecida. Distinguir biblioteca vazia de filtro sem resultados, oferecendo respectivamente importar ou limpar filtro.

Usar chaves estáveis por livro e grupo. Na chegada da imagem, trocar só o conteúdo da moldura por dissolução de 150 ms. Ao expandir uma série, animar altura e rotação do indicador em 200 ms. Ao trocar agrupamento, transição curta de opacidade sem animar a lista inteira item a item. Manter âncora de rolagem e foco após atualização em segundo plano. Ao voltar do detalhe, retornar ao mesmo exemplar mesmo quando visível por dois autores.

**D14 — continuidade entre tarefas.** Em Verificação, PDF e PDF escaneado, separar prévia, alertas e única ação de avanço. Na tradução rápida, em lote e Nova Tradução, reunir idioma, provedor, estimativa e ação em ordem de decisão. Em Atividade, manter o progresso real, fase e controle de pausa visíveis. Na revisão e exportação, preservar a posição do texto ao abrir opções de saída. Em Ajustes e Provedores, mostrar conta e destino antes das ações de gestão. Mudança de estado do Drive substitui a linha de ação no lugar, sem ocultar erro nem voltar ao topo.

Centralizar no tema as durações propostas. Feedback de pressão por indicação Material, mudança de estado em 120–160 ms e entrada de detalhe em até 240 ms com deslocamento curto e retorno inverso. Evitar animar números a cada token, repetir entrada na recomposição ou apresentar progresso fictício. Animações interrompíveis e sem bloquear toques. Com escala do sistema zero, aplicar o estado final imediatamente, sem depender de callback visual para concluir ações. TalkBack anuncia mudança de fase, sem narrar cada percentual.

**Evidência por entrega.** Registrar antes e depois nas mesmas condições, nos dois temas e com fontes 100% e 200%. Gravar importação, mudança de agrupamento, retorno, pausa, erro e reconexão. Repetir rolagem e abertura de detalhe com 500 livros de teste no mesmo S25 e build equivalente, comparar p95 de duração de quadros e percentual de quadros lentos com a linha de base. Investigar regressão repetível antes do aceite. Sem medições, fluidez permanece NOT_RUN. Valores de duração e espaçamento são propostas para prototipação.

## Pesquisa comparada e decisões

- [android/identity-samples](https://github.com/android/identity-samples) orienta integração Android de identidade. A autorização de dados segue a API oficial acima. Não importar uma tela obrigatória de login para o aplicativo.
- [BookLore](https://github.com/booklore-app/booklore) combina entrada BookDrop, metadados automáticos e estantes inteligentes. Adaptar a separação entre entrada e classificação para Room e WorkManager. Servidor, vigilância de diretórios e sincronização ficam fora.
- [calibre, identify.py](https://github.com/kovidgoyal/calibre/blob/master/src/calibre/ebooks/metadata/sources/identify.py) separa workers, combinação por ISBN e consolidação entre fontes. Reaproveitar o princípio no agregador Kotlin, sem portar Python nem fundir edições por semelhança.
- [AppAuth-Android](https://github.com/openid/AppAuth-Android) serve de comparação para OAuth genérico. A restrição de loopback e o destino Android favorecem o SDK Google. Referências consultadas em 28/12/2026, sem incorporar código externo.

**Premissas propostas.** APK pessoal no S25 Ultra com Play services, sem servidor próprio, organização lógica e uma série principal por livro. Consultas externas opcionais e independentes do Drive. Acervo anterior recebe agrupamento local, sem varredura online em massa. A disponibilidade de capas, sinopses e ordinais depende das fontes.

**Pendências antes de liberar.** D6/D7: definir mantenedor do projeto Cloud, assinaturas suportadas, necessidade de escolher pastas externas e prazo de transição das credenciais antigas. D8/D9: decidir se coleções múltiplas e pseudônimos justificam modelo ampliado. D10/D11: validar política de rede móvel, validade do cache, termos de armazenamento e atribuição de capas e descrições. Sem permissão confirmada para persistir conteúdo externo, limitar ao material local e links da fonte. Reprocessamento em lote e resumo por IA exigem decisão separada.
