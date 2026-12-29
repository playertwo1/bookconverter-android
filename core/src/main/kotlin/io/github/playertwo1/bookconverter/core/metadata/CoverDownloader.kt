package io.github.playertwo1.bookconverter.core.metadata

import io.github.playertwo1.bookconverter.core.http.SharedHttpClient
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.Locale

sealed interface CoverDownloadResult {
    data class Success(val bytes: ByteArray, val extension: String) : CoverDownloadResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return extension == other.extension && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + extension.hashCode()
    }

    data object NotFound : CoverDownloadResult
    data class Invalid(val reason: String) : CoverDownloadResult
    data class Failed(val reason: String) : CoverDownloadResult
}

/**
 * Safely downloads book cover images from an allowlisted HTTPS origin for confirmed editions.
 *
 * Security & resource bounds:
 * - Only HTTPS URLs on `covers.openlibrary.org`, `archive.org`, and `*.archive.org` are allowed.
 * - Redirects are handled manually (max [MAX_REDIRECTS]) and every hop is re-validated against the
 *   HTTPS + host allowlist so HTTP downgrades or off-allowlist redirects are rejected.
 * - Only `image/jpeg`, `image/png`, and `image/webp` Content-Types are accepted.
 * - Streaming read aborts immediately if the payload exceeds [MAX_COVER_BYTES] (5 MiB).
 * - Payload magic bytes are verified to match JPEG, PNG, or WebP before returning [CoverDownloadResult.Success].
 */
class CoverDownloader internal constructor(
    client: OkHttpClient,
    private val userAgent: String,
    private val urlValidator: (HttpUrl) -> Boolean,
) {
    constructor(
        appVersion: String = "1.0",
        client: OkHttpClient = SharedHttpClient.shortTimeout,
    ) : this(
        client = client,
        userAgent = MetadataUserAgent.forApp(appVersion),
        urlValidator = ::isAllowedCoverUrl,
    )

    private val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun downloadConfirmedCover(
        coverId: Long? = null,
        confirmedIsbn: String? = null,
    ): CoverDownloadResult {
        val url = resolveConfirmedEditionCoverUrl(coverId = coverId, isbn = confirmedIsbn)
            ?: return CoverDownloadResult.Invalid("Nenhuma edição confirmada com capa ou ISBN válido.")
        return download(url)
    }

    suspend fun download(urlString: String): CoverDownloadResult {
        val initialUrl = urlString.toHttpUrlOrNull()
            ?: return CoverDownloadResult.Invalid("URL de capa inválida.")
        if (!urlValidator(initialUrl)) {
            return CoverDownloadResult.Invalid("Origem de capa não autorizada: ${initialUrl.scheme}://${initialUrl.host}")
        }
        return try {
            executeWithRedirects(initialUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            CoverDownloadResult.Failed("Tempo esgotado ao baixar capa.")
        } catch (_: IOException) {
            CoverDownloadResult.Failed("Falha de rede ao baixar capa.")
        } catch (e: IllegalStateException) {
            CoverDownloadResult.Failed("Erro ao baixar capa: ${e.message ?: "estado inválido"}")
        }
    }

    private suspend fun executeWithRedirects(initialUrl: HttpUrl): CoverDownloadResult {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "image/jpeg,image/png,image/webp")
                .get()
                .build()

            noRedirectClient.executeCancellable(request).use { response ->
                if (response.code in REDIRECT_CODES) {
                    val nextUrl = validateRedirect(currentUrl, response, redirects)
                    if (nextUrl is RedirectStep.Stop) return nextUrl.result
                    currentUrl = (nextUrl as RedirectStep.Follow).url
                    redirects++
                } else {
                    return readCoverResponse(response)
                }
            }
        }
    }

    private sealed interface RedirectStep {
        data class Follow(val url: HttpUrl) : RedirectStep
        data class Stop(val result: CoverDownloadResult) : RedirectStep
    }

    private fun validateRedirect(currentUrl: HttpUrl, response: Response, redirects: Int): RedirectStep {
        if (redirects >= MAX_REDIRECTS) {
            return RedirectStep.Stop(CoverDownloadResult.Failed("Excesso de redirecionamentos ao baixar capa."))
        }
        val location = response.header("Location")?.trim().orEmpty()
        val nextUrl = currentUrl.resolve(location)
            ?: return RedirectStep.Stop(CoverDownloadResult.Invalid("Redirecionamento inválido ao baixar capa."))
        if (!urlValidator(nextUrl)) {
            return RedirectStep.Stop(
                CoverDownloadResult.Invalid("Redirecionamento não autorizado: ${nextUrl.scheme}://${nextUrl.host}"),
            )
        }
        return RedirectStep.Follow(nextUrl)
    }

    private fun readCoverResponse(response: Response): CoverDownloadResult {
        val headerError = validateCoverHeaders(response)
        if (headerError != null) return headerError

        val body = response.body ?: return CoverDownloadResult.Invalid("Resposta de capa vazia.")
        val bytes = if (body.contentLength() > MAX_COVER_BYTES) {
            null
        } else {
            readBoundedBytes(body.byteStream(), MAX_COVER_BYTES)
        } ?: return CoverDownloadResult.Invalid("Capa excede o limite de 5 MiB.")

        val detectedExt = detectImageExtension(bytes)
        return if (detectedExt != null) {
            CoverDownloadResult.Success(bytes = bytes, extension = detectedExt)
        } else {
            CoverDownloadResult.Invalid("Assinatura de imagem inválida ou não suportada.")
        }
    }

    private fun validateCoverHeaders(response: Response): CoverDownloadResult? {
        val statusFailure = checkResponseStatus(response)
        if (statusFailure != null) return statusFailure

        val contentType = response.header("Content-Type")
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
        return if (contentType !in ALLOWED_CONTENT_TYPES) {
            CoverDownloadResult.Invalid("Tipo de conteúdo não suportado: ${contentType ?: "ausente"}")
        } else {
            null
        }
    }

    private fun checkResponseStatus(response: Response): CoverDownloadResult? = when {
        response.code == 404 -> CoverDownloadResult.NotFound
        !response.isSuccessful -> CoverDownloadResult.Failed("Servidor respondeu com HTTP ${response.code}.")
        else -> null
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Long): ByteArray? {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_COVER_BYTES: Long = 5L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/png", "image/webp")
        private val ALLOWED_EXACT_HOSTS = setOf("covers.openlibrary.org", "archive.org")
        private val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private val RIFF_MAGIC = "RIFF".encodeToByteArray()
        private val WEBP_MAGIC = "WEBP".encodeToByteArray()

        fun isAllowedCoverUrl(url: HttpUrl): Boolean {
            if (!url.scheme.equals("https", ignoreCase = true)) return false
            val host = url.host.lowercase(Locale.ROOT)
            return host in ALLOWED_EXACT_HOSTS || host.endsWith(".archive.org")
        }

        fun resolveConfirmedEditionCoverUrl(coverId: Long?, isbn: String?): String? {
            if (coverId != null && coverId > 0L) {
                return "https://covers.openlibrary.org/b/id/$coverId-L.jpg?default=false"
            }
            val normalizedIsbn = normalizeIsbn(isbn) ?: return null
            return "https://covers.openlibrary.org/b/isbn/$normalizedIsbn-L.jpg?default=false"
        }

        internal fun detectImageExtension(bytes: ByteArray): String? = when {
            matchesAt(bytes, 0, JPEG_MAGIC) -> "jpg"
            matchesAt(bytes, 0, PNG_MAGIC) -> "png"
            matchesAt(bytes, 0, RIFF_MAGIC) && matchesAt(bytes, 8, WEBP_MAGIC) -> "webp"
            else -> null
        }

        private fun matchesAt(bytes: ByteArray, offset: Int, signature: ByteArray): Boolean {
            if (bytes.size < offset + signature.size) return false
            for (i in signature.indices) {
                if (bytes[offset + i] != signature[i]) return false
            }
            return true
        }
    }
}
