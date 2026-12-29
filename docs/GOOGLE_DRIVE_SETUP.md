# Configuração do Google Drive (OAuth Android)

Este documento descreve a configuração do Google Drive no **Bookconverter Android**, separando claramente o que compete ao **desenvolvedor / mantenedor** do que é exibido para o **usuário final**.

---

## Experiência do usuário final

O usuário final **não** precisa acessar o Google Cloud Console, nem informar Client ID, Client Secret ou configurar redirecionamentos locais (`127.0.0.1`).

Em **Ajustes → Google Drive (Upload automático)**:

1. Tocar em **Conectar Google Drive**.
2. Escolher a conta Google e conceder permissão na tela oficial do Google Play Services (escopo restrito `drive.file`, que dá acesso apenas à pasta e aos arquivos criados pelo aplicativo).
3. O aplicativo verifica a conta conectada, cria ou reutiliza automaticamente a pasta **`BookConverter`** no Drive daquela conta e exibe o destino configurado.
4. Opcionalmente, o usuário pode tocar em **Enviar teste** para validar o envio, ativar **Enviar ao concluir**, **Reconectar** ou **Desconectar**.

> **Nota sobre aparelhos sem Google Play Services:** o uso local da biblioteca, tradução e exportação manual pelo seletor do sistema continuam funcionando normalmente sem conta Google.

---

## Configuração do mantenedor (Google Cloud Console)

A autorização nativa usa o [`AuthorizationClient`](https://developer.android.com/identity/authorization) do Google Play Services (`com.google.android.gms:play-services-auth`). A identificação do aplicativo é validada pelo Google usando o **`applicationId`** e a **impressão digital SHA-1** do certificado que assinou o APK.

**Nenhum segredo de cliente (`client_secret`) ou chave de assinatura deve ser incluído no APK ou no repositório.**

### 1. Criar projeto e ativar a Google Drive API

1. Acesse o [Google Cloud Console](https://console.cloud.google.com/).
2. Crie ou selecione o projeto do aplicativo.
3. Em **APIs e serviços → Biblioteca**, pesquise e ative a **Google Drive API**.

### 2. Configurar a Tela de permissão OAuth (OAuth consent screen)

1. Em **Google Auth Platform → Marca / Público (Audience)**:
   - Defina o nome do aplicativo (**Bookconverter**), e-mail de suporte e contatos de desenvolvedor.
   - Enquanto o aplicativo estiver em modo **Teste (Testing)**, adicione em **Usuários de teste (Test users)** as contas Google que poderão autorizar o Drive.
   - Para liberar para qualquer conta Google sem limite de usuários de teste, altere o status de publicação para **Em produção (In production)** (observando os requisitos de verificação do Google, caso aplicável).
2. Em **Acesso a dados (Data Access / Scopes)**:
   - Adicione apenas o escopo não restrito:
     `https://www.googleapis.com/auth/drive.file`

### 3. Registrar clientes OAuth do tipo Android

Em **Google Auth Platform → Clientes → Criar cliente**, selecione **Android** e preencha:

- **Nome do pacote (`applicationId`):** `io.github.playertwo1.bookconverter`
- **Impressão digital do certificado SHA-1:** uma entrada para cada assinatura efetiva usada nos builds.

#### Como obter o SHA-1 de debug e release

**Via Gradle (debug e variantes configuradas):**

```bash
./gradlew signingReport
```

No Windows (PowerShell):

```powershell
.\gradlew.bat signingReport
```

Procure o bloco `Variant: debug` (e `Variant: release` quando as variáveis de assinatura estiverem configuradas) e copie o valor de **`SHA1`**.

**Via `keytool` diretamente:**

- **Keystore de debug padrão** (`~/.android/debug.keystore`, senha padrão `android`):

  ```bash
  keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android
  ```

- **Keystore de release:**

  ```bash
  keytool -list -v -keystore /caminho/para/release.keystore -alias <seu-alias>
  ```

> **Importante:** crie um cliente OAuth Android separado (ou registre o SHA-1 correspondente) para **debug** e outro para **release** com o mesmo `applicationId` (`io.github.playertwo1.bookconverter`).

### 4. Aviso sobre recompilações com outra assinatura

Se o APK for recompilado em outra máquina (com outro `debug.keystore`), distribuído por um fork ou assinado com uma chave diferente:

- O Google Play Services rejeitará a autorização com erro de configuração (`DEVELOPER_ERROR` / código 10), pois o par `(applicationId, SHA-1)` não corresponderá ao registrado no projeto Cloud do mantenedor original.
- Quem compilar com outra assinatura precisa registrar o próprio projeto no Google Cloud Console com o **SHA-1 da sua própria chave** e o `applicationId` efetivo do build.
