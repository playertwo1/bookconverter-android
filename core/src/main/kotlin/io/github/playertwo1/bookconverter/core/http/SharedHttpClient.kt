package io.github.playertwo1.bookconverter.core.http

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Process-wide shared [OkHttpClient] factory for `:core`.
 *
 * All profile clients are derived via [OkHttpClient.newBuilder] from a single root instance so
 * every networking flow shares one [okhttp3.ConnectionPool] and [okhttp3.Dispatcher].
 */
object SharedHttpClient {
    private val root: OkHttpClient by lazy {
        val cleartextGuard = CleartextHostGuardInterceptor()
        OkHttpClient.Builder()
            .addInterceptor(cleartextGuard)
            .addNetworkInterceptor(cleartextGuard)
            // Cabeçalhos de chave (x-api-key, x-goog-api-key) não podem cair para http:// num redirect.
            .followSslRedirects(false)
            .build()
    }

    /** Long-timeout profile for LLM provider, batch API, and Google Drive calls (10m read, 15m call). */
    val longTimeout: OkHttpClient by lazy {
        root.newBuilder()
            .readTimeout(10, TimeUnit.MINUTES)
            .callTimeout(15, TimeUnit.MINUTES)
            .build()
    }

    /** Short-timeout profile for metadata lookups and GitHub update checks (15s connect/read/write). */
    val shortTimeout: OkHttpClient by lazy {
        root.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Returns a client derived from the shared root with custom connect/read/write timeouts. */
    fun withTimeoutSeconds(timeoutSeconds: Long): OkHttpClient = if (timeoutSeconds == 15L) {
        shortTimeout
    } else {
        root.newBuilder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .build()
    }
}
