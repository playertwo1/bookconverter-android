package io.github.playertwo1.bookconverter.core.provider

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Shared OAuth2 PKCE, query encoding, callback validation, and loopback HTTP/1.1 callback server
 * used by loopback OAuth providers in `:core`.
 */
internal object OAuthLoopback {
    const val PREFERRED_PORT = 1455
    const val DEFAULT_TIMEOUT_MS = 10 * 60_000

    private val rng = SecureRandom()

    fun redirectUri(port: Int): String = "http://127.0.0.1:$port/auth/callback"

    fun randomToken(bytes: Int = 32): String = base64Url(ByteArray(bytes).also(rng::nextBytes))

    fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun pkceChallenge(verifier: String): String = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun encodeQuery(params: List<Pair<String, String>>): String = params.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }

    fun validateCallback(expectedState: String, callback: Map<String, String>): String {
        if (callback["state"] != expectedState) {
            throw ProviderError(null, "Resposta de login com state inválido", ErrorKind.SIGNED_OUT)
        }
        callback["error"]?.let {
            throw ProviderError(null, "Login não concluído: $it", ErrorKind.SIGNED_OUT)
        }
        return callback["code"] ?: throw ProviderError(null, "Login sem código de autorização", ErrorKind.SIGNED_OUT)
    }

    /** Binds the loopback listener; 1455 when free, otherwise any port (only the port may vary). */
    fun listen(): ServerSocket = runCatching { ServerSocket(PREFERRED_PORT, 8, InetAddress.getByName("127.0.0.1")) }
        .getOrElse { ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) }

    /**
     * Serves the loopback until /auth/callback arrives (other paths, e.g. favicon, get 404) and returns its query.
     * Throws [SocketTimeoutException] after [timeoutMs]. The page shown never echoes the code.
     */
    fun awaitCallback(server: ServerSocket, heading: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Map<String, String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        val page = confirmationPage(heading)
        while (true) {
            server.soTimeout = (deadline - System.currentTimeMillis()).coerceAtLeast(1).toInt()
            server.accept().use { s ->
                // Browsers open speculative connections that never send a request or close early: a short read timeout,
                // and any per-connection I/O failure only skips that socket instead of aborting the sign-in.
                val target = try {
                    s.soTimeout = 2_000
                    val reader = s.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestTarget = reader.readLine()?.split(' ')?.getOrNull(1)?.takeIf { it.isNotEmpty() }
                    if (requestTarget != null) {
                        while (!reader.readLine().isNullOrEmpty()) Unit
                    }
                    requestTarget
                } catch (_: IOException) {
                    null
                } ?: return@use
                val (path, query) = target.substringBefore('?') to target.substringAfter('?', "")
                val ok = path == "/auth/callback"
                val html = if (ok) page else "Not found"
                val body = html.toByteArray(Charsets.UTF_8)
                try {
                    s.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 ${if (ok) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                    "Content-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII),
                        )
                        write(body)
                        flush()
                    }
                } catch (_: IOException) {
                    // Peer closed before receiving the response; continue waiting for non-callback paths or still return /auth/callback.
                }
                if (ok) {
                    return query.split('&').filter { '=' in it }.associate {
                        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                    }
                }
            }
        }
    }

    private fun confirmationPage(heading: String): String = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>" +
        "<body style='background:#000;color:#f5f5f7;font-family:sans-serif;padding:32px'>" +
        "<h2>$heading</h2><p>Pode voltar ao Bookconverter.</p></body>"
}
