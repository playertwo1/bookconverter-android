package io.github.playertwo1.bookconverter.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

enum class ScannedPageStatus {
    PENDING,
    TRANSCRIBED,
    APPROVED,
    FAILED,
}

data class SavedScannedPage(
    val pageNumber: Int,
    val stableId: String,
    val status: ScannedPageStatus = ScannedPageStatus.PENDING,
    val text: String = "",
    val unreadableMarker: String? = null,
    val error: String? = null,
)

data class ScannedPdfSession(
    val docHash: String,
    val displayName: String,
    val title: String,
    val pageCount: Int,
    val selectedPages: List<Int> = emptyList(),
    val previewCompleted: Boolean = false,
    val selectedModel: String? = null,
    val pages: List<SavedScannedPage> = emptyList(),
)

/**
 * Atomic per-document checkpoint store in private app storage.
 * Keeps approved/transcribed pages so resuming never repeats completed pages.
 * Never logs document text or credentials.
 */
class ScannedPdfSessionStore(private val sessionsDir: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val docLocks = ConcurrentHashMap<String, Any>()

    fun load(docHash: String): ScannedPdfSession? {
        val safeHash = normalizedHash(docHash)
        return synchronized(lockFor(safeHash)) {
            val file = sessionFileForSafeHash(safeHash)
            if (!file.exists()) return null
            runCatching {
                fromJsonObject(json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject)
            }.getOrNull()
        }
    }

    fun save(session: ScannedPdfSession) {
        val safeHash = normalizedHash(session.docHash)
        synchronized(lockFor(safeHash)) {
            if (!sessionsDir.exists() && !sessionsDir.mkdirs() && !sessionsDir.isDirectory) {
                throw IOException("Não foi possível criar pasta de sessão")
            }
            val target = sessionFileForSafeHash(safeHash)
            val tmp = File.createTempFile(".session-${safeHash.take(8)}-", ".tmp", sessionsDir)
            try {
                tmp.writeText(toJsonObject(session).toString(), Charsets.UTF_8)
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } finally {
                runCatching { Files.deleteIfExists(tmp.toPath()) }
            }
        }
    }

    fun delete(docHash: String) {
        val safeHash = normalizedHash(docHash)
        synchronized(lockFor(safeHash)) {
            Files.deleteIfExists(sessionFileForSafeHash(safeHash).toPath())
        }
    }

    private fun toJsonObject(s: ScannedPdfSession): JsonObject = buildJsonObject {
        put("docHash", s.docHash)
        put("displayName", s.displayName)
        put("title", s.title)
        put("pageCount", s.pageCount)
        putJsonArray("selectedPages") { s.selectedPages.forEach { add(it) } }
        put("previewCompleted", s.previewCompleted)
        s.selectedModel?.let { put("selectedModel", it) }
        putJsonArray("pages") {
            s.pages.forEach { p ->
                addJsonObject {
                    put("pageNumber", p.pageNumber)
                    put("stableId", p.stableId)
                    put("status", p.status.name)
                    put("text", p.text)
                    p.unreadableMarker?.let { put("unreadableMarker", it) }
                    p.error?.let { put("error", it) }
                }
            }
        }
    }

    private fun fromJsonObject(o: JsonObject): ScannedPdfSession {
        val pages = o["pages"]?.jsonArray.orEmpty().map { elem ->
            val p = elem.jsonObject
            val statusName = p["status"]?.jsonPrimitive?.contentOrNull
            val status = runCatching { ScannedPageStatus.valueOf(statusName.orEmpty()) }
                .getOrDefault(ScannedPageStatus.PENDING)
            SavedScannedPage(
                pageNumber = p["pageNumber"]!!.jsonPrimitive.intOrNull!!,
                stableId = p["stableId"]!!.jsonPrimitive.content,
                status = status,
                text = p["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                unreadableMarker = p["unreadableMarker"]?.jsonPrimitive?.contentOrNull,
                error = p["error"]?.jsonPrimitive?.contentOrNull,
            )
        }
        return ScannedPdfSession(
            docHash = o["docHash"]!!.jsonPrimitive.content,
            displayName = o["displayName"]!!.jsonPrimitive.content,
            title = o["title"]!!.jsonPrimitive.content,
            pageCount = o["pageCount"]!!.jsonPrimitive.intOrNull!!,
            selectedPages = o["selectedPages"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.intOrNull },
            previewCompleted = o["previewCompleted"]?.jsonPrimitive?.booleanOrNull ?: false,
            selectedModel = o["selectedModel"]?.jsonPrimitive?.contentOrNull,
            pages = pages,
        )
    }

    private fun normalizedHash(docHash: String): String {
        val safeHash = docHash.lowercase().filter { it in 'a'..'f' || it in '0'..'9' }
        require(safeHash.isNotEmpty()) { "Hash de documento inválido" }
        return safeHash
    }

    private fun lockFor(safeHash: String): Any = docLocks.computeIfAbsent(safeHash) { Any() }

    private fun sessionFileForSafeHash(safeHash: String): File = File(sessionsDir, "$safeHash.json")
}
