package io.github.playertwo1.bookconverter.core.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class BatchRequestItem(val customId: String, val systemPrompt: String, val userText: String)

enum class BatchJobState { SUBMITTED, IN_PROGRESS, COMPLETED, FAILED, EXPIRED, CANCELLED }

data class BatchStatus(
  val batchId: String,
  val state: BatchJobState,
  val doneCount: Int = 0,
  val totalCount: Int = 0,
  val errorMessage: String? = null
)

data class BatchItemResult(
  val customId: String,
  val text: String?,
  val inputTokens: Long = 0,
  val outputTokens: Long = 0,
  val errorMessage: String? = null
)

interface BatchProviderClient {
  suspend fun submitBatch(model: String, effort: String? = null, items: List<BatchRequestItem>): String
  suspend fun pollBatch(batchId: String): BatchStatus
  suspend fun fetchResults(batchId: String): List<BatchItemResult>
}

val defaultBatchHttp: OkHttpClient get() = http

private val MEDIA_TYPE_JSONL = "application/jsonl".toMediaType()

class OpenAiBatchClient(
  private val apiKey: String,
  baseUrl: String? = null,
  private val http: OkHttpClient = defaultBatchHttp
) : BatchProviderClient {
  private val base = (baseUrl ?: "https://api.openai.com/v1").removeSuffix("/")

  override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>): String =
    withContext(Dispatchers.IO) {
      require(items.isNotEmpty()) { "items cannot be empty" }

      val jsonl = items.joinToString("\n") { item ->
        buildJsonObject {
          put("custom_id", item.customId)
          put("method", "POST")
          put("url", "/v1/responses")
          put("body", buildJsonObject {
            put("model", model)
            put("instructions", item.systemPrompt)
            put("input", item.userText)
            if (effort != null) putJsonObject("reasoning") { put("effort", effort) }
          })
        }.toString()
      }

      val multipart = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("purpose", "batch")
        .addFormDataPart("file", "batch.jsonl", jsonl.toByteArray(Charsets.UTF_8).toRequestBody(MEDIA_TYPE_JSONL))
        .build()

      val uploadReq = Request.Builder()
        .url("$base/files")
        .header("Authorization", "Bearer $apiKey")
        .post(multipart)
        .build()

      val uploadResp = executeJson(http, uploadReq)
      val fileId = uploadResp.stringOrNull("id")?.takeIf { it.isNotBlank() }
        ?: throw ProviderError(200, "OpenAI não retornou id do arquivo", ErrorKind.BAD_OUTPUT)

      val batchBody = buildJsonObject {
        put("input_file_id", fileId)
        put("endpoint", "/v1/responses")
        put("completion_window", "24h")
      }

      val batchReq = Request.Builder()
        .url("$base/batches")
        .header("Authorization", "Bearer $apiKey")
        .post(batchBody.toString().toRequestBody(JSON_TYPE))
        .build()

      val batchResp = executeJson(http, batchReq)
      batchResp.stringOrNull("id")?.takeIf { it.isNotBlank() }
        ?: throw ProviderError(200, "OpenAI não retornou id do batch", ErrorKind.BAD_OUTPUT)
    }

  override suspend fun pollBatch(batchId: String): BatchStatus = withContext(Dispatchers.IO) {
    val req = Request.Builder()
      .url("$base/batches/$batchId")
      .header("Authorization", "Bearer $apiKey")
      .get()
      .build()

    val resp = executeJson(http, req)
    val status = resp.stringOrNull("status")
    val state = when (status) {
      "validating", "in_progress", "finalizing" -> BatchJobState.IN_PROGRESS
      "completed" -> BatchJobState.COMPLETED
      "failed" -> BatchJobState.FAILED
      "expired" -> BatchJobState.EXPIRED
      "cancelling", "cancelled" -> BatchJobState.CANCELLED
      else -> BatchJobState.SUBMITTED
    }

    val requestCounts = resp.objectOrNull("request_counts")
    val total = requestCounts?.intOrNull("total") ?: 0
    val completed = requestCounts?.intOrNull("completed") ?: 0
    val errors = resp.objectOrNull("errors")
    val errorMsg = errors?.arrayOrNull("data")?.firstOrNull().asJsonObjectOrNull()?.stringOrNull("message")
      ?: errors?.stringOrNull("message")

    BatchStatus(
      batchId = batchId,
      state = state,
      doneCount = completed,
      totalCount = total,
      errorMessage = errorMsg
    )
  }

  override suspend fun fetchResults(batchId: String): List<BatchItemResult> = withContext(Dispatchers.IO) {
    val pollReq = Request.Builder()
      .url("$base/batches/$batchId")
      .header("Authorization", "Bearer $apiKey")
      .get()
      .build()

    val batchInfo = executeJson(http, pollReq)
    val outputFileId = batchInfo.stringOrNull("output_file_id")
    val errorFileId = batchInfo.stringOrNull("error_file_id")

    val results = mutableListOf<BatchItemResult>()

    if (!outputFileId.isNullOrEmpty()) {
      val contentReq = Request.Builder()
        .url("$base/files/$outputFileId/content")
        .header("Authorization", "Bearer $apiKey")
        .get()
        .build()
      val content = executeText(http, contentReq)
      parseOpenAiJsonl(content, results)
    }

    if (!errorFileId.isNullOrEmpty() && errorFileId != outputFileId) {
      val errReq = Request.Builder()
        .url("$base/files/$errorFileId/content")
        .header("Authorization", "Bearer $apiKey")
        .get()
        .build()
      val errContent = executeText(http, errReq)
      parseOpenAiJsonl(errContent, results)
    }

    results
  }

  private fun parseOpenAiJsonl(content: String, out: MutableList<BatchItemResult>) {
    content.lineSequence().forEach { line ->
      if (line.isBlank()) return@forEach
      val obj = parseJsonObject(line, status = 200)
      val customId = obj.stringOrNull("custom_id").orEmpty()
      val errorObj = obj.objectOrNull("error")
      val responseObj = obj.objectOrNull("response")

      if (errorObj != null) {
        val msg = errorObj.stringOrNull("message") ?: errorObj.toString()
        out.add(BatchItemResult(customId = customId, text = null, errorMessage = msg))
      } else if (responseObj != null) {
        val statusCode = responseObj.intOrNull("status_code") ?: 200
        val body = responseObj.objectOrNull("body")
        if (statusCode in 200..299 && body != null) {
          val text = body.arrayOrNull("output")?.mapNotNull { it.asJsonObjectOrNull() }
            ?.filter { it.stringOrNull("type") == "message" }
            ?.flatMap { it.arrayOrNull("content").orEmpty().mapNotNull { c -> c.asJsonObjectOrNull() } }
            ?.filter { it.stringOrNull("type") == "output_text" }
            ?.joinToString("") { it.stringOrNull("text").orEmpty() }
            ?: body.arrayOrNull("choices")?.firstOrNull().asJsonObjectOrNull()
              ?.objectOrNull("message")?.stringOrNull("content")

          val usage = body.objectOrNull("usage")
          val inTokens = usage?.longOrNull("input_tokens")
            ?: usage?.longOrNull("prompt_tokens") ?: 0L
          val outTokens = usage?.longOrNull("output_tokens")
            ?: usage?.longOrNull("completion_tokens") ?: 0L

          out.add(BatchItemResult(customId = customId, text = text, inputTokens = inTokens, outputTokens = outTokens))
        } else {
          val err = body?.objectOrNull("error")?.stringOrNull("message") ?: "HTTP $statusCode"
          out.add(BatchItemResult(customId = customId, text = null, errorMessage = err))
        }
      }
    }
  }
}

class AnthropicBatchClient(
  private val apiKey: String,
  baseUrl: String? = null,
  private val http: OkHttpClient = defaultBatchHttp
) : BatchProviderClient {
  private val base = (baseUrl ?: "https://api.anthropic.com").removeSuffix("/v1").removeSuffix("/")

  override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>): String =
    withContext(Dispatchers.IO) {
      require(items.isNotEmpty()) { "items cannot be empty" }

      val requestsArray = items.map { item ->
        buildJsonObject {
          put("custom_id", item.customId)
          putJsonObject("params") {
            put("model", model)
            put("max_tokens", 16000L)
            put("system", item.systemPrompt)
            putJsonArray("messages") {
              addJsonObject {
                put("role", "user")
                put("content", item.userText)
              }
            }
            if (effort != null) {
              putJsonObject("output_config") {
                put("effort", effort)
              }
            }
          }
        }
      }

      val body = buildJsonObject {
        putJsonArray("requests") {
          requestsArray.forEach { add(it) }
        }
      }

      val req = Request.Builder()
        .url("$base/v1/messages/batches")
        .header("x-api-key", apiKey)
        .header("anthropic-version", "2023-06-01")
        .header("anthropic-beta", "message-batches-2024-09-24")
        .post(body.toString().toRequestBody(JSON_TYPE))
        .build()

      val resp = executeJson(http, req)
      resp.stringOrNull("id")?.takeIf { it.isNotBlank() }
        ?: throw ProviderError(200, "Anthropic não retornou id do batch", ErrorKind.BAD_OUTPUT)
    }

  override suspend fun pollBatch(batchId: String): BatchStatus = withContext(Dispatchers.IO) {
    val req = Request.Builder()
      .url("$base/v1/messages/batches/$batchId")
      .header("x-api-key", apiKey)
      .header("anthropic-version", "2023-06-01")
      .header("anthropic-beta", "message-batches-2024-09-24")
      .get()
      .build()

    val resp = executeJson(http, req)
    val processingStatus = resp.stringOrNull("processing_status")
    val state = when (processingStatus) {
      "in_progress" -> BatchJobState.IN_PROGRESS
      "ended" -> BatchJobState.COMPLETED
      "canceling" -> BatchJobState.CANCELLED
      else -> BatchJobState.SUBMITTED
    }

    val requestCounts = resp.objectOrNull("request_counts")
    val processing = requestCounts?.intOrNull("processing") ?: 0
    val succeeded = requestCounts?.intOrNull("succeeded") ?: 0
    val errored = requestCounts?.intOrNull("errored") ?: 0
    val canceled = requestCounts?.intOrNull("canceled") ?: 0
    val expired = requestCounts?.intOrNull("expired") ?: 0

    val total = processing + succeeded + errored + canceled + expired
    val done = succeeded + errored + canceled + expired
    val errorMsg = resp.objectOrNull("error")?.stringOrNull("message")

    BatchStatus(
      batchId = batchId,
      state = state,
      doneCount = done,
      totalCount = total,
      errorMessage = errorMsg
    )
  }

  override suspend fun fetchResults(batchId: String): List<BatchItemResult> = withContext(Dispatchers.IO) {
    val req = Request.Builder()
      .url("$base/v1/messages/batches/$batchId/results")
      .header("x-api-key", apiKey)
      .header("anthropic-version", "2023-06-01")
      .header("anthropic-beta", "message-batches-2024-09-24")
      .get()
      .build()

    val content = executeText(http, req)
    val results = mutableListOf<BatchItemResult>()

    content.lineSequence().forEach { line ->
      if (line.isBlank()) return@forEach
      val obj = parseJsonObject(line, status = 200)
      val customId = obj.stringOrNull("custom_id").orEmpty()
      val resultObj = obj.objectOrNull("result")
      val type = resultObj?.stringOrNull("type")

      if (type == "succeeded") {
        val message = resultObj.objectOrNull("message")
        val text = message?.arrayOrNull("content")?.mapNotNull { it.asJsonObjectOrNull() }
          ?.filter { it.stringOrNull("type") == "text" }
          ?.joinToString("") { it.stringOrNull("text").orEmpty() }

        val usage = message?.objectOrNull("usage")
        val inTokens = usage?.longOrNull("input_tokens") ?: 0L
        val outTokens = usage?.longOrNull("output_tokens") ?: 0L

        results.add(BatchItemResult(customId = customId, text = text, inputTokens = inTokens, outputTokens = outTokens))
      } else {
        val errorObj = resultObj?.objectOrNull("error")
        val errorMsg = errorObj?.stringOrNull("message") ?: "Resultado: $type"
        results.add(BatchItemResult(customId = customId, text = null, errorMessage = errorMsg))
      }
    }

    results
  }
}

class GeminiBatchClient(
  private val apiKey: String,
  baseUrl: String? = null,
  private val http: OkHttpClient = defaultBatchHttp
) : BatchProviderClient {
  private val base = (baseUrl ?: "https://generativelanguage.googleapis.com").removeSuffix("/v1beta").removeSuffix("/")

  private fun batchUrl(batchId: String): String {
    val clean = batchId.trim().removePrefix("/").removePrefix("v1beta/").removePrefix("/")
    return "$base/v1beta/$clean"
  }

  override suspend fun submitBatch(model: String, effort: String?, items: List<BatchRequestItem>): String =
    withContext(Dispatchers.IO) {
      require(items.isNotEmpty()) { "items cannot be empty" }
      val cleanModel = model.removePrefix("models/")

      val requestsArray = items.map { item ->
        buildJsonObject {
          putJsonObject("metadata") {
            put("key", item.customId)
          }
          putJsonObject("request") {
            putJsonObject("systemInstruction") {
              putJsonArray("parts") {
                addJsonObject { put("text", item.systemPrompt) }
              }
            }
            putJsonArray("contents") {
              addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                  addJsonObject { put("text", item.userText) }
                }
              }
            }
            if (effort != null) {
              putJsonObject("generationConfig") {
                putJsonObject("thinkingConfig") {
                  put("thinkingLevel", effort)
                }
              }
            }
          }
        }
      }

      val body = buildJsonObject {
        putJsonObject("batch") {
          putJsonObject("inputConfig") {
            putJsonObject("requests") {
              putJsonArray("requests") {
                requestsArray.forEach { add(it) }
              }
            }
          }
        }
      }

      val req = Request.Builder()
        .url("$base/v1beta/models/$cleanModel:batchGenerateContent")
        .header("x-goog-api-key", apiKey)
        .post(body.toString().toRequestBody(JSON_TYPE))
        .build()

      val resp = executeJson(http, req)
      val name = resp.stringOrNull("name")?.takeIf { it.isNotBlank() }
        ?: resp.objectOrNull("batch")?.stringOrNull("name")?.takeIf { it.isNotBlank() }
        ?: throw ProviderError(200, "Gemini não retornou o nome do batch", ErrorKind.BAD_OUTPUT)

      name
    }

  override suspend fun pollBatch(batchId: String): BatchStatus = withContext(Dispatchers.IO) {
    val req = Request.Builder()
      .url(batchUrl(batchId))
      .header("x-goog-api-key", apiKey)
      .get()
      .build()

    val resp = executeJson(http, req)
    val metadata = resp.objectOrNull("metadata")
    val rawState = resp.stringOrNull("state")
      ?: metadata?.stringOrNull("state")
    val done = resp.booleanOrNull("done") ?: false

    val state = when {
      rawState != null -> when (rawState.uppercase().removePrefix("BATCH_STATE_").removePrefix("JOB_STATE_").removePrefix("STATE_")) {
        "SUCCEEDED", "COMPLETED" -> BatchJobState.COMPLETED
        "RUNNING", "ACTIVE", "PROCESSING" -> BatchJobState.IN_PROGRESS
        "PENDING", "QUEUED", "SUBMITTED" -> BatchJobState.IN_PROGRESS
        "FAILED" -> BatchJobState.FAILED
        "CANCELLED", "CANCELED" -> BatchJobState.CANCELLED
        "EXPIRED" -> BatchJobState.EXPIRED
        else -> if (done) BatchJobState.COMPLETED else BatchJobState.IN_PROGRESS
      }
      done -> BatchJobState.COMPLETED
      else -> BatchJobState.IN_PROGRESS
    }

    val total = metadata?.intOrNull("totalItemCount")
      ?: metadata?.intOrNull("totalCount")
      ?: metadata?.objectOrNull("itemCounts")?.intOrNull("total")
      ?: 0
    val completed = metadata?.intOrNull("completedItemCount")
      ?: metadata?.intOrNull("completedCount")
      ?: metadata?.objectOrNull("itemCounts")?.intOrNull("completed")
      ?: if (state == BatchJobState.COMPLETED && total > 0) total else 0

    val errorMsg = resp.objectOrNull("error")?.stringOrNull("message")
      ?: metadata?.stringOrNull("errorMessage")

    BatchStatus(
      batchId = batchId,
      state = state,
      doneCount = completed,
      totalCount = total,
      errorMessage = errorMsg
    )
  }

  override suspend fun fetchResults(batchId: String): List<BatchItemResult> = withContext(Dispatchers.IO) {
    val req = Request.Builder()
      .url(batchUrl(batchId))
      .header("x-goog-api-key", apiKey)
      .get()
      .build()

    val resp = executeJson(http, req)
    val inlinedList = resp.objectOrNull("response")?.objectOrNull("inlinedResponses")?.arrayOrNull("inlinedResponses")
      ?: resp.objectOrNull("output")?.objectOrNull("inlinedResponses")?.arrayOrNull("inlinedResponses")
      ?: resp.objectOrNull("inlinedResponses")?.arrayOrNull("inlinedResponses")
      ?: resp.arrayOrNull("inlinedResponses")
      ?: emptyList()

    inlinedList.mapNotNull { itemElem ->
      val itemObj = itemElem.asJsonObjectOrNull() ?: return@mapNotNull null
      val customId = itemObj.objectOrNull("metadata")?.stringOrNull("key").orEmpty()
      val itemError = itemObj.objectOrNull("error")

      if (itemError != null) {
        val errMsg = itemError.stringOrNull("message") ?: itemError.toString()
        BatchItemResult(customId = customId, text = null, errorMessage = errMsg)
      } else {
        val itemResp = itemObj.objectOrNull("response") ?: itemObj
        val firstCandidate = itemResp.arrayOrNull("candidates")?.firstOrNull().asJsonObjectOrNull()
        val parts = firstCandidate?.objectOrNull("content")?.arrayOrNull("parts").orEmpty()

        val text = parts.mapNotNull { it.asJsonObjectOrNull() }
          .filter { it.booleanOrNull("thought") != true }
          .joinToString("") { it.stringOrNull("text").orEmpty() }

        val usage = itemResp.objectOrNull("usageMetadata")
        val inTokens = usage?.longOrNull("promptTokenCount") ?: 0L
        val candidateTokens = usage?.longOrNull("candidatesTokenCount") ?: 0L
        val thoughtsTokens = usage?.longOrNull("thoughtsTokenCount") ?: 0L
        val outTokens = candidateTokens + thoughtsTokens

        if (text.isEmpty()) {
          val finishReason = firstCandidate?.stringOrNull("finishReason")
            ?: itemResp.objectOrNull("promptFeedback")?.stringOrNull("blockReason")
          val errMsg = if (finishReason != null) "Recusado pelo modelo ($finishReason)" else "Sem texto gerado"
          BatchItemResult(customId = customId, text = null, inputTokens = inTokens, outputTokens = outTokens, errorMessage = errMsg)
        } else {
          BatchItemResult(customId = customId, text = text, inputTokens = inTokens, outputTokens = outTokens)
        }
      }
    }
  }
}

fun batchProviderClient(
  provider: Provider,
  apiKey: String,
  baseUrl: String? = null,
  http: OkHttpClient = defaultBatchHttp
): BatchProviderClient = when (provider) {
  Provider.OPENAI -> OpenAiBatchClient(apiKey, baseUrl, http)
  Provider.CHATGPT -> throw ProviderError(null, "Batch API não é suportada no plano ChatGPT", ErrorKind.PLAN_UNAVAILABLE)
  Provider.ANTHROPIC -> AnthropicBatchClient(apiKey, baseUrl, http)
  Provider.GEMINI -> GeminiBatchClient(apiKey, baseUrl, http)
  Provider.OPENROUTER -> throw ProviderError(null, "Batch API não é suportada pelo OpenRouter / Genérico", ErrorKind.PLAN_UNAVAILABLE)
}
