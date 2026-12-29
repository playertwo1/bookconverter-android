package io.github.playertwo1.bookconverter.core.http

import io.github.playertwo1.bookconverter.core.provider.Provider
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Security policy for provider base URLs and cleartext HTTP connections.
 *
 * Cleartext `http://` is permitted ONLY for loopback hosts (`localhost`, `127.0.0.0/8`, `::1`, `10.0.2.2`),
 * `.local` hosts, and private LAN IP ranges (RFC 1918, IPv4/IPv6 link-local, and unique local IPv6).
 * All public internet hosts require `https://` across every provider, including [Provider.LOCAL].
 */
object ProviderUrlPolicy {
    private val IPV6_LITERAL_CHARS = Regex("^[0-9a-fA-F:.]+$")

    /**
     * Returns true when [url] is valid for [provider].
     *
     * For cloud providers, blank/null is valid when [allowBlank] is true (use provider default) and non-blank URLs
     * must use `https://`. For [Provider.LOCAL], `https://` is accepted for any host and `http://` is accepted only
     * when the host is loopback, `.local`, or a private LAN IP.
     */
    fun isValidProviderBaseUrl(
        provider: Provider,
        url: String?,
        allowBlank: Boolean = true,
    ): Boolean {
        val trimmed = url?.trim()?.trimEnd('/').orEmpty()
        if (trimmed.isEmpty()) return allowBlank
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (parsed.host.isBlank()) return false
        return when (parsed.scheme.lowercase()) {
            "https" -> true
            "http" -> provider == Provider.LOCAL && isLocalOrPrivateLanHost(parsed.host)
            else -> false
        }
    }

    /** Returns true when [url] is permitted to use cleartext HTTP on loopback, `.local`, or private LAN hosts. */
    fun isCleartextHttpAllowed(url: HttpUrl): Boolean = url.scheme.equals("http", ignoreCase = true) && isLocalOrPrivateLanHost(url.host)

    /**
     * Pure literal host/IP check (never performs DNS lookups).
     * Accepts loopback, `.local`, RFC 1918 IPv4, IPv4/IPv6 link-local, and IPv6 ULA (`fc00::/7`).
     */
    fun isLocalOrPrivateLanHost(rawHost: String): Boolean {
        val host = normalizeHost(rawHost)
        val ipv4 = parseIpv4Bytes(host)
        val ipv6 = if (ipv4 == null) parseIpv6Address(host) else null
        return when {
            host.isEmpty() -> false
            host == "localhost" || host.endsWith(".localhost") -> true
            host.endsWith(".local") && host.length > ".local".length -> true
            ipv4 != null -> isLocalOrPrivateIpv4(ipv4)
            ipv6 != null -> isLocalOrPrivateAddress(ipv6)
            else -> false
        }
    }

    internal fun isLocalOrPrivateAddress(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> isLocalOrPrivateIpv4(address.address)
        is Inet6Address -> isLocalOrPrivateIpv6(address)
        else -> false
    }

    private fun normalizeHost(rawHost: String): String {
        val trimmed = rawHost.trim().lowercase().trimEnd('.')
        val unbracketed = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        val zoneIdx = unbracketed.indexOf('%')
        return if (zoneIdx >= 0) unbracketed.substring(0, zoneIdx) else unbracketed
    }

    private fun parseIpv4Bytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.mapNotNull { part ->
            part.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }
                ?.toIntOrNull()
                ?.takeIf { it in 0..255 }
                ?.toByte()
        }
        return if (octets.size == 4) octets.toByteArray() else null
    }

    private fun parseIpv6Address(host: String): InetAddress? {
        if (!host.contains(':') || !IPV6_LITERAL_CHARS.matches(host)) return null
        return runCatching { InetAddress.getByName("[$host]") }.getOrNull()
    }

    private fun isLocalOrPrivateIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 127 ||
            // 127.0.0.0/8 loopback
            b0 == 10 ||
            // 10.0.0.0/8 RFC 1918 (includes Android emulator 10.0.2.2)
            (b0 == 172 && b1 in 16..31) ||
            // 172.16.0.0/12 RFC 1918
            (b0 == 192 && b1 == 168) ||
            // 192.168.0.0/16 RFC 1918
            (b0 == 169 && b1 == 254) // 169.254.0.0/16 link-local
    }

    private fun isLocalOrPrivateIpv6(address: Inet6Address): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
        val bytes = address.address
        if (bytes.size != 16) return false
        val firstByte = bytes[0].toInt() and 0xFF
        // Unique Local Address (ULA): fc00::/7 (fc00:: - fdff::)
        return (firstByte and 0xFE) == 0xFC
    }
}

/**
 * OkHttp interceptor that blocks cleartext `http://` requests to non-local/public internet hosts.
 * Installed as both an application interceptor (immediate rejection before DNS/TCP) and a network
 * interceptor (catches redirects and verifies the resolved remote [InetAddress]).
 */
internal class CleartextHostGuardInterceptor : Interceptor {
    private val loopbackCanonicalHost: String? by lazy {
        runCatching { InetAddress.getLoopbackAddress().canonicalHostName.trim().lowercase().trimEnd('.') }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.scheme.equals("http", ignoreCase = true)) {
            val normalizedHost = url.host.trim().lowercase().trimEnd('.')
            val isAllowedHost = ProviderUrlPolicy.isLocalOrPrivateLanHost(url.host) ||
                (loopbackCanonicalHost != null && normalizedHost == loopbackCanonicalHost)
            if (!isAllowedHost) {
                throw IOException(
                    "HTTP sem criptografia bloqueado para host público (${url.host}). Use https:// ou um endereço local/LAN.",
                )
            }
            val remoteAddress = chain.connection()?.socket()?.inetAddress
            if (remoteAddress != null && !ProviderUrlPolicy.isLocalOrPrivateAddress(remoteAddress)) {
                throw IOException(
                    "HTTP sem criptografia bloqueado para endereço IP público (${remoteAddress.hostAddress}).",
                )
            }
        }
        return chain.proceed(request)
    }
}
