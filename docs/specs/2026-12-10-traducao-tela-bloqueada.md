# Correção: continuar traduzindo com a tela bloqueada no Android

**Estado: implementado. A tradução roda num serviço em primeiro plano (`TranslationService`, tipo `dataSync`), com wake lock parcial de 10 min renovado por bloco; o WorkManager ficou só para retomada. Motivo: no Android 16, jobs do WorkManager gastam cota mesmo com serviço em primeiro plano. Teste com tela bloqueada por 20–30 min no S25: não executado.**

## Início

Rafael relata que a tradução para quando bloqueia a tela. Alvo: Galaxy S25 Ultra, referência distribuída 1.2.1. O relato ainda não foi reproduzido com logs. A PR #13 (metadados) e a #14 (EPUBCheck) são independentes.

A tradução já roda em [TranslationWorker](https://github.com/playertwo1/bookconverter-android/blob/v1.2.1/app/src/main/java/io/github/playertwo1/bookconverter/worker/TranslationWorker.kt#L56-L90), não na interface. O worker pede primeiro plano; uma exceção específica aciona retry e outras são só logadas antes de o processamento prosseguir sem garantir o serviço em primeiro plano. A fila tem restrição de rede. Isso dá hipóteses verificáveis, não prova que uma delas causou a parada.

## Meio

1. Reproduzir em teste com livro fictício e provedor fake de blocos lentos, sem IA paga. Testar bloqueio logo após tocar em Traduzir, durante um bloco e por 20–30 min, sem carregador e mantendo Wi-Fi. Observar persistência dos blocos e evolução do progresso independentemente da tela ou da permissão de notificação. Usar somente logs técnicos sem título real, trechos do livro, chaves ou resposta de provedor.
2. Classificar a causa antes de mexer na arquitetura: worker não iniciou, falhou ao subir para primeiro plano, foi parado pelo sistema, perdeu rede ou só deixou de atualizar a tela. Registrar modo normal versus Batch; no Batch, o provedor pode continuar a tarefa mesmo se o celular adiar a consulta do resultado. Revisar causas de parada do WorkManager e garantir que RUNNING não fique eternamente sem executor.
3. Corrigir o menor mecanismo demonstrado. Preservar um único executor e checkpoints idempotentes. O worker acionado pelo usuário deve iniciar de forma compatível com o Android e indicar progresso; se o primeiro plano for negado ou o sistema suspender/restringir o trabalho, indicar espera e retomar automaticamente assim que permitido. Reconciliar blocos já gravados e ID de lote antes de reenviar; não prometer que uma chamada remota interrompida sem recibo nunca cobrou, nem duplicar envio de resultado já confirmado.
4. Respeitar [limites de dataSync do Android](https://developer.android.com/develop/background-work/services/fgs/timeout) (o app usa targetSdk 36). Não manter a tela ligada, pedir exclusão geral de otimização de bateria, adicionar wake lock permanente ou reiniciar em ciclo. Pausa/cancelamento manual continuam funcionando. Se precisar comparar Doze, testar separadamente e restaurar qualquer ajuste de desenvolvimento ao final.

## Final esperado

- [ ] Com rede estável, a tradução normal processa e salva novos blocos com a tela bloqueada; conferir pelo contador persistido antes e depois, e não só pela animação.
- [ ] Voltar à tela exibe o progresso real. Bloquear logo no início, durante bloco e por 20–30 min não exige reabrir o app para prosseguir.
- [ ] Em interrupção real de rede ou parada pelo sistema, estado de espera explícito e retomada permitida sem perder/duplicar trabalho confirmado. Pausar/cancelar manualmente não relança o job. Forçar parada do app é cenário separado, não uma garantia de execução.
- [ ] Batch, se oferecido, conserva o ID de lote e volta a consultar sem reenviar lote aceito. Testar também permissão de notificação negada, emulador e S25; indicar o que não foi executado.
- [ ] Relatar SHA, logs resumidos e check antes/depois, sem dados reais, APK publicado ou alteração no celular do Rafael.
