package io.github.playertwo1.bookconverter.core.provider

import io.github.playertwo1.bookconverter.core.http.SharedHttpClient
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

internal val http: OkHttpClient get() = SharedHttpClient.longTimeout

internal val json: Json = Json { ignoreUnknownKeys = true }

internal val JSON_TYPE = "application/json".toMediaType()

private const val MAX_ERROR_BODY_CHARS = 500
private const val MAX_JSON_SNIPPET_CHARS = 160

/**
 * Executes [request] with [client] and returns the open successful [Response].
 * Network failures throw [ProviderError] with [ErrorKind.NETWORK]; non-2xx responses
 * are closed and mapped via [classifyError] (defaulting to [classify]).
 */
internal fun executeRaw(
  client: OkHttpClient,
  request: Request,
  classifyError: (Int, String) -> ErrorKind = ::classify,
): Response {
  val response = try {
    client.newCall(request).execute()
  } catch (e: IOException) {
    throw ProviderError(null, "Falha de rede: ${e.message}", ErrorKind.NETWORK)
  }
  if (!response.isSuccessful) {
    response.use { res ->
      val body = readBodySafely(res)
      throw ProviderError(res.code, body.take(MAX_ERROR_BODY_CHARS), classifyError(res.code, body))
    }
  }
  return response
}

/** Executes [request] with [client] and returns the response body as text. */
internal fun executeText(
  client: OkHttpClient,
  request: Request,
  classifyError: (Int, String) -> ErrorKind = ::classify,
): String = executeRaw(client, request, classifyError).use { res ->
  readBodySafely(res)
}

/**
 * Executes [request] with [client] and parses the response body as a [JsonObject].
 * When [allowBlank] is true, a blank successful body returns an empty [JsonObject];
 * otherwise it throws [ProviderError] with [ErrorKind.BAD_OUTPUT].
 */
internal fun executeJson(
  client: OkHttpClient,
  request: Request,
  allowBlank: Boolean = true,
  classifyError: (Int, String) -> ErrorKind = ::classify,
): JsonObject = executeRaw(client, request, classifyError).use { res ->
  val body = readBodySafely(res)
  parseJsonObject(body, status = res.code, allowBlank = allowBlank)
}

internal fun callWithClient(
  client: OkHttpClient,
  request: Request,
  expectJson: Boolean = true,
  classifyError: (Int, String) -> ErrorKind = ::classify,
): JsonObject = if (expectJson) {
  executeJson(client, request, allowBlank = true, classifyError = classifyError)
} else {
  executeText(client, request, classifyError)
  JsonObject(emptyMap())
}

/**
 * Parses [raw] into a [JsonObject], converting blank (when ![allowBlank]), malformed JSON,
 * and non-object JSON roots into [ProviderError] with [ErrorKind.BAD_OUTPUT].
 */
internal fun parseJsonObject(
  raw: String,
  status: Int? = 200,
  allowBlank: Boolean = false,
): JsonObject {
  if (raw.isBlank()) {
    if (allowBlank) return JsonObject(emptyMap())
    throw ProviderError(status, "Resposta JSON vazia", ErrorKind.BAD_OUTPUT)
  }
  val element = try {
    json.parseToJsonElement(raw)
  } catch (e: SerializationException) {
    throw ProviderError(status, "JSON inválido: ${raw.take(MAX_JSON_SNIPPET_CHARS)}", ErrorKind.BAD_OUTPUT)
  } catch (e: IllegalArgumentException) {
    throw ProviderError(status, "JSON inválido: ${raw.take(MAX_JSON_SNIPPET_CHARS)}", ErrorKind.BAD_OUTPUT)
  }
  return element as? JsonObject
    ?: throw ProviderError(status, "JSON não é um objeto: ${raw.take(MAX_JSON_SNIPPET_CHARS)}", ErrorKind.BAD_OUTPUT)
}

private fun readBodySafely(response: Response): String = try {
  response.body?.string().orEmpty()
} catch (e: IOException) {
  throw ProviderError(null, "Falha de rede: ${e.message}", ErrorKind.NETWORK)
}

internal fun JsonElement?.asJsonObjectOrNull(): JsonObject? = this as? JsonObject

internal fun JsonElement?.asJsonArrayOrNull(): JsonArray? = this as? JsonArray

internal fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonElement?.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

internal fun JsonElement?.asLongOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull

internal fun JsonElement?.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.stringOrNull(key: String): String? = this[key].asStringOrNull()

internal fun JsonObject.objectOrNull(key: String): JsonObject? = this[key].asJsonObjectOrNull()

internal fun JsonObject.arrayOrNull(key: String): JsonArray? = this[key].asJsonArrayOrNull()

internal fun JsonObject.intOrNull(key: String): Int? = this[key].asIntOrNull()

internal fun JsonObject.longOrNull(key: String): Long? = this[key].asLongOrNull()

internal fun JsonObject.booleanOrNull(key: String): Boolean? = this[key].asBooleanOrNull()
