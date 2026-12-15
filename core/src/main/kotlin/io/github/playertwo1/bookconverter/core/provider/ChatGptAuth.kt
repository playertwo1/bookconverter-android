package io.github.playertwo1.bookconverter.core.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.Request
import java.math.BigInteger
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** Everything kept after "Sign in with ChatGPT". Secret: the app stores it encrypted, never logs it. */
data class ChatGptTokens(
  val clientId: String,
  val subject: String,
  val email: String?,
  val idToken: String,
  val accessToken: String,
  val refreshToken: String,
  /** Epoch seconds. */
  val expiresAt: Long,
  val scopes: String,
) {
  /** Refresh a minute early so a request never leaves with a token about to expire. */
  fun expiresSoon(now: Long = System.currentTimeMillis() / 1000) = now >= expiresAt - 60

  fun toJson(): String = buildJsonObject {
    put("clientId", clientId); put("subject", subject); email?.let { put("email", it) }
    put("idToken", idToken); put("accessToken", accessToken); put("refreshToken", refreshToken)
    put("expiresAt", expiresAt); put("scopes", scopes)
  }.toString()

  /** Redacted on purpose: data class toString would print the tokens. */
  override fun toString() = "ChatGptTokens(subject=$subject, expiresAt=$expiresAt)"

  companion object {
    fun fromJson(s: String): ChatGptTokens {
      val o = json.parseToJsonElement(s).jsonObject
      fun f(k: String) = o[k]!!.jsonPrimitive.content
      return ChatGptTokens(f("clientId"), f("subject"), o["email"]?.jsonPrimitive?.content, f("idToken"), f("accessToken"),
        f("refreshToken"), f("expiresAt").toLong(), f("scopes"))
    }
  }
}

/** One sign-in attempt; lives only in memory between opening the browser and the loopback callback. */
class PendingSignIn(val url: String, val redirectUri: String, val clientId: String, val state: String, val nonce: String, val verifier: String)

/**
 * "Sign in with ChatGPT" for open-source / locally hosted apps (developers.openai.com/siwc): dynamic client
 * registration, PKCE, loopback callback on 127.0.0.1. The plan then pays Responses API calls ([ChatGptClient]).
 */
class ChatGptAuth(private val issuer: String = "https://auth.openai.com", private val now: () -> Long = { System.currentTimeMillis() / 1000 }) {
  private val tokenUrl = "$issuer/api/accounts/oauth/token"

  /**
   * [issuedClientId] null = first registration (dynamic client); otherwise reauthorization of the saved client.
   * [hostId] is a stable opaque `urn:uuid:` per install.
   */
  fun start(port: Int, hostId: String, appName: String, issuedClientId: String?, idTokenHint: String? = null, loginHint: String? = null): PendingSignIn {
    val redirect = OAuthLoopback.redirectUri(port)
    val clientId = issuedClientId ?: DYNAMIC_CLIENT
    val state = OAuthLoopback.randomToken()
    val nonce = OAuthLoopback.randomToken()
    val verifier = OAuthLoopback.randomToken(48)
    val challenge = OAuthLoopback.pkceChallenge(verifier)
    val params = buildList {
      add("client_id" to clientId)
      if (issuedClientId == null) add("agent_name_hint" to appName)
      add("ext_agent_host_id" to hostId)
      if (issuedClientId != null && idTokenHint != null) add("id_token_hint" to idTokenHint)
      if (issuedClientId != null && loginHint != null) add("login_hint" to loginHint)
      add("response_type" to "code")
      add("redirect_uri" to redirect)
      add("scope" to SCOPES)
      add("resource" to RESOURCE)
      add("state" to state)
      add("nonce" to nonce)
      add("code_challenge_method" to "S256")
      add("code_challenge" to challenge)
    }
    val query = OAuthLoopback.encodeQuery(params)
    return PendingSignIn("$issuer/api/accounts/authorize?$query", redirect, clientId, state, nonce, verifier)
  }

  /** Validates the callback, exchanges the code and checks the ID token. Throws [ProviderError] with a pt-BR-ready kind. */
  fun finish(p: PendingSignIn, callback: Map<String, String>): ChatGptTokens {
    val code = OAuthLoopback.validateCallback(p.state, callback)
    val clientId = if (p.clientId == DYNAMIC_CLIENT) {
      callback["client_id"]?.takeIf { it.isNotBlank() && it != DYNAMIC_CLIENT }
        ?: throw ProviderError(null, "Registro do app incompleto (sem client_id)", ErrorKind.SIGNED_OUT)
    } else {
      callback["client_id"]?.let { if (it != p.clientId) throw ProviderError(null, "client_id diferente do salvo", ErrorKind.SIGNED_OUT) }
      p.clientId
    }
    val r = post(FormBody.Builder()
      .add("grant_type", "authorization_code").add("client_id", clientId).add("code", code)
      .add("code_verifier", p.verifier).add("redirect_uri", p.redirectUri).add("resource", RESOURCE).build())
    return tokensFrom(r, clientId, p.nonce, previous = null)
  }

  /** Rotating refresh: the returned set replaces the old one entirely. */
  fun refresh(t: ChatGptTokens): ChatGptTokens {
    val r = post(FormBody.Builder()
      .add("grant_type", "refresh_token").add("client_id", t.clientId)
      .add("refresh_token", t.refreshToken).add("resource", RESOURCE).build())
    return tokensFrom(r, t.clientId, nonce = null, previous = t)
  }

  /** Best effort; the caller clears local tokens either way. */
  fun revoke(t: ChatGptTokens) {
    post(FormBody.Builder().add("token", t.refreshToken).add("token_type_hint", "refresh_token").add("client_id", t.clientId).build(),
      url = "$issuer/api/accounts/oauth/revoke", expectJson = false)
  }

  private fun tokensFrom(r: JsonObject, clientId: String, nonce: String?, previous: ChatGptTokens?): ChatGptTokens {
    fun s(k: String) = r[k]?.jsonPrimitive?.content
    val scopes = s("scope") ?: previous?.scopes.orEmpty()
    if ("chatgpt.tokens.use.direct" !in scopes.split(' ')) throw ProviderError(403, "Permissão de uso do plano não concedida", ErrorKind.PLAN_UNAVAILABLE)
    val idToken = s("id_token") ?: previous?.idToken ?: throw ProviderError(null, "Resposta sem id_token", ErrorKind.SIGNED_OUT)
    val claims = if (s("id_token") != null) verifyIdToken(idToken, clientId, nonce) else null
    val subject = claims?.get("sub")?.jsonPrimitive?.content ?: previous!!.subject
    if (previous != null && subject != previous.subject) throw ProviderError(null, "A conta do token renovado é outra", ErrorKind.SIGNED_OUT)
    return ChatGptTokens(
      clientId = clientId,
      subject = subject,
      email = claims?.get("email")?.jsonPrimitive?.content ?: previous?.email,
      idToken = idToken,
      accessToken = s("access_token") ?: throw ProviderError(null, "Resposta sem access_token", ErrorKind.SIGNED_OUT),
      refreshToken = s("refresh_token") ?: previous?.refreshToken ?: throw ProviderError(null, "Resposta sem refresh_token", ErrorKind.SIGNED_OUT),
      expiresAt = now() + (r["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600),
      scopes = scopes,
    )
  }

  /** RS256 signature against the issuer's JWKS, then iss/aud/exp/nonce. Returns the claims. */
  internal fun verifyIdToken(jwt: String, audience: String, nonce: String?): JsonObject {
    val parts = jwt.split('.')
    if (parts.size != 3) throw bad("formato")
    val header = json.parseToJsonElement(String(b64dec(parts[0]))).jsonObject
    if (header["alg"]?.jsonPrimitive?.content != "RS256") throw bad("algoritmo")
    val kid = header["kid"]?.jsonPrimitive?.content
    val keys = executeJson(http, Request.Builder().url("$issuer/.well-known/jwks.json").get().build(), allowBlank = false)["keys"]!!.jsonArray.map { it.jsonObject }
    val jwk = keys.firstOrNull { it["kid"]?.jsonPrimitive?.content == kid } ?: throw bad("chave desconhecida")
    val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(
      BigInteger(1, b64dec(jwk["n"]!!.jsonPrimitive.content)), BigInteger(1, b64dec(jwk["e"]!!.jsonPrimitive.content))))
    val ok = Signature.getInstance("SHA256withRSA").run {
      initVerify(pub); update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII)); verify(b64dec(parts[2]))
    }
    if (!ok) throw bad("assinatura")
    val c = json.parseToJsonElement(String(b64dec(parts[1]))).jsonObject
    if (c["iss"]?.jsonPrimitive?.content != issuer) throw bad("emissor")
    val aud = c["aud"]?.let { a -> runCatching { a.jsonArray.map { it.jsonPrimitive.content } }.getOrElse { listOf(a.jsonPrimitive.content) } }.orEmpty()
    if (audience !in aud) throw bad("audiência")
    if ((c["exp"]?.jsonPrimitive?.longOrNull ?: 0) < now() - 60) throw bad("expirado")
    if (nonce != null && c["nonce"]?.jsonPrimitive?.content != nonce) throw bad("nonce")
    if (c["sub"]?.jsonPrimitive?.content.isNullOrBlank()) throw bad("sem sub")
    return c
  }

  private fun bad(what: String) = ProviderError(null, "ID token inválido ($what)", ErrorKind.SIGNED_OUT)

  private fun post(body: FormBody, url: String = tokenUrl, expectJson: Boolean = true): JsonObject {
    val req = Request.Builder().url(url).post(body).build()
    // 4xx from the token endpoint (invalid_grant, refresh_token_reused...) means the session is gone: sign in again.
    val classifier: (Int, String) -> ErrorKind = { code, msg ->
      if (code in 400..499) ErrorKind.SIGNED_OUT else classify(code, msg)
    }
    if (!expectJson) {
      executeRaw(http, req, classifyError = classifier).close()
      return JsonObject(emptyMap())
    }
    return executeJson(http, req, allowBlank = false, classifyError = classifier)
  }

  companion object {
    const val DYNAMIC_CLIENT = "dynamic_agent_client"
    const val RESOURCE = "https://api.openai.com/v1"
    const val SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val PREFERRED_PORT = OAuthLoopback.PREFERRED_PORT
    private const val CALLBACK_HEADING = "Login recebido"

    private fun b64dec(s: String) = Base64.getUrlDecoder().decode(s)

    /** Binds the loopback listener; 1455 when free, otherwise any port (only the port may vary). Start it before the browser. */
    fun listen(): ServerSocket = OAuthLoopback.listen()

    /**
     * Serves the loopback until /auth/callback arrives (other paths, e.g. favicon, get 404) and returns its query.
     * Throws [SocketTimeoutException] after [timeoutMs]. The page shown never echoes the code.
     */
    fun awaitCallback(server: ServerSocket, timeoutMs: Int = OAuthLoopback.DEFAULT_TIMEOUT_MS): Map<String, String> =
      OAuthLoopback.awaitCallback(server, CALLBACK_HEADING, timeoutMs)
  }
}
