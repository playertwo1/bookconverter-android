package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ChatGptAuth
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.OAuthLoopback
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class OAuthLoopbackTest {

    private fun httpGet(port: Int, path: String): String = Socket("127.0.0.1", port).use { s ->
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(Charsets.US_ASCII))
        s.getInputStream().bufferedReader(Charsets.UTF_8).readText()
    }

    private fun assertSignedOutError(expectedMessage: String, block: () -> Unit) {
        try {
            block()
            fail("esperava ProviderError")
        } catch (e: ProviderError) {
            assertEquals(ErrorKind.SIGNED_OUT, e.kind)
            assertEquals(expectedMessage, e.message)
        }
    }

    @Test
    fun loopbackIgnoresIdleSocketsAndFaviconAndDecodesCallbackQuery() {
        val listener = OAuthLoopback.listen()
        val port = listener.localPort
        var faviconResponse: String? = null
        var callbackResponse: String? = null
        // Like Chrome's speculative preconnect: an open socket that never sends a request must not abort the wait.
        val idle = Socket("127.0.0.1", port)
        val client = thread {
            faviconResponse = httpGet(port, "/favicon.ico")
            callbackResponse = httpGet(port, "/auth/callback?code=c%2B1&state=s%201")
        }
        val query = listener.use { OAuthLoopback.awaitCallback(it, "Login de teste", 15_000) }
        idle.close()
        client.join(5_000)

        assertEquals(mapOf("code" to "c+1", "state" to "s 1"), query)
        assertTrue(faviconResponse!!.startsWith("HTTP/1.1 404 Not Found\r\n"))
        assertTrue(callbackResponse!!.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(callbackResponse!!.contains("Cache-Control: no-store"))
        assertTrue(callbackResponse!!.contains("<h2>Login de teste</h2><p>Pode voltar ao Bookconverter.</p>"))
        assertFalse("confirmation page must never echo the auth code", callbackResponse!!.contains("c+1"))
    }

    @Test
    fun loopbackIgnoresImmediateEofPeerSockets() {
        val listener = OAuthLoopback.listen()
        val port = listener.localPort
        var callbackResponse: String? = null
        val client = thread {
            // Speculative connection closed immediately without sending any request bytes (EOF).
            Socket("127.0.0.1", port).close()
            callbackResponse = httpGet(port, "/auth/callback?code=eof-ok&state=s2")
        }
        val query = listener.use { OAuthLoopback.awaitCallback(it, "Login de teste", 15_000) }
        client.join(5_000)

        assertEquals(mapOf("code" to "eof-ok", "state" to "s2"), query)
        assertTrue(callbackResponse!!.startsWith("HTTP/1.1 200 OK\r\n"))
    }

    @Test
    fun loopbackContinuesAfterClosedSocketOn404WriteAndReturnsCallbackOnClosedWrite() {
        val listener = OAuthLoopback.listen()
        val port = listener.localPort
        val client = thread {
            // Send a non-callback request and immediately reset/close before reading the 404 response.
            Socket("127.0.0.1", port).use { s ->
                s.setSoLinger(true, 0)
                s.getOutputStream().write("GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
            }
            // Send the real callback and immediately reset/close before reading the 200 confirmation page.
            Socket("127.0.0.1", port).use { s ->
                s.setSoLinger(true, 0)
                s.getOutputStream().write("GET /auth/callback?code=write-ok&state=s3 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
            }
        }
        val query = listener.use { OAuthLoopback.awaitCallback(it, "Login de teste", 15_000) }
        client.join(5_000)

        assertEquals(mapOf("code" to "write-ok", "state" to "s3"), query)
    }

    @Test
    fun closingServerSocketPropagatesSocketExceptionOutOfAwaitCallback() {
        val listener = OAuthLoopback.listen()
        val started = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val waiter = thread {
            started.countDown()
            try {
                OAuthLoopback.awaitCallback(listener, "Login de teste", 15_000)
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        assertTrue(started.await(3, TimeUnit.SECONDS))
        Thread.sleep(50)
        listener.close()
        waiter.join(5_000)

        assertTrue("Expected SocketException when ServerSocket is closed", failure.get() is SocketException)
    }

    @Test
    fun providerFacadesRenderProviderSpecificConfirmationHeadings() {
        fun assertFacadeHeading(
            listen: () -> java.net.ServerSocket,
            await: (java.net.ServerSocket) -> Map<String, String>,
            expectedHeading: String,
        ) {
            val listener = listen()
            val port = listener.localPort
            var response: String? = null
            val client = thread {
                response = httpGet(port, "/auth/callback?code=abc&state=xyz")
            }
            val query = listener.use { await(it) }
            client.join(5_000)
            assertEquals(mapOf("code" to "abc", "state" to "xyz"), query)
            assertTrue(response!!.startsWith("HTTP/1.1 200 OK\r\n"))
            assertTrue(response!!.contains("<h2>$expectedHeading</h2>"))
        }

        assertFacadeHeading(
            listen = ChatGptAuth::listen,
            await = { ChatGptAuth.awaitCallback(it, 15_000) },
            expectedHeading = "Login recebido",
        )
        assertFacadeHeading(
            listen = GoogleDriveAuth::listen,
            await = { GoogleDriveAuth.awaitCallback(it, 15_000) },
            expectedHeading = "Login do Google Drive recebido",
        )
    }

    @Test
    fun validateCallbackReturnsCodeAndRejectsInvalidCallbacks() {
        assertEquals(
            "auth-code-123",
            OAuthLoopback.validateCallback("expected-state", mapOf("state" to "expected-state", "code" to "auth-code-123")),
        )

        assertSignedOutError("Resposta de login com state inválido") {
            OAuthLoopback.validateCallback("expected-state", mapOf("state" to "wrong-state", "code" to "auth-code-123"))
        }

        assertSignedOutError("Login não concluído: access_denied") {
            OAuthLoopback.validateCallback("expected-state", mapOf("state" to "expected-state", "error" to "access_denied"))
        }

        assertSignedOutError("Login sem código de autorização") {
            OAuthLoopback.validateCallback("expected-state", mapOf("state" to "expected-state"))
        }
    }

    @Test
    fun pkceAndQueryHelpersFollowRfcRules() {
        assertEquals("http://127.0.0.1:1455/auth/callback", OAuthLoopback.redirectUri(1455))
        assertEquals(
            "scope=openid%20profile&redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback",
            OAuthLoopback.encodeQuery(
                listOf(
                    "scope" to "openid profile",
                    "redirect_uri" to "http://127.0.0.1:1455/auth/callback",
                ),
            ),
        )
        val verifier = OAuthLoopback.randomToken(48)
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        assertEquals(expectedChallenge, OAuthLoopback.pkceChallenge(verifier))
    }
}
