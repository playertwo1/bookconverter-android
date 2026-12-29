package io.github.playertwo1.bookconverter.core.metadata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer
import java.util.Locale

/**
 * Priority order for per-field provenance. Higher priority values cannot be overwritten
 * by lower priority values during automatic enrichment.
 */
enum class FieldProvenance(val priority: Int) {
    PROVISIONAL(0),
    EXTERNAL_CONFIRMED(1),
    LOCAL_RELIABLE(2),
    MANUAL_PROTECTED(3),
    ;

    fun canBeOverwrittenBy(incoming: FieldProvenance): Boolean = incoming.priority >= this.priority
}

data class FieldProvenanceEntry(
    val provenance: FieldProvenance,
    val source: MetadataSource? = null,
    val externalId: String? = null,
)

enum class EnrichmentStatus(val storageValue: String) {
    LOCAL_ONLY("LOCAL_ONLY"),
    QUEUED("QUEUED"),
    WAITING_NETWORK("WAITING_NETWORK"),
    ENRICHED("ENRICHED"),
    NEEDS_REVIEW("NEEDS_REVIEW"),
    NOT_FOUND("NOT_FOUND"),
    FAILED("FAILED"),
    ;

    companion object {
        fun fromStorage(raw: String?): EnrichmentStatus = entries.firstOrNull { it.storageValue == raw } ?: LOCAL_ONLY
    }
}

data class LocalBookSnapshot(
    val title: String,
    val author: String?,
    val language: String?,
    val isbn: String?,
    val publisher: String?,
    val publishedDate: String?,
    val summary: String?,
    val seriesName: String?,
    val seriesPosition: String?,
    val titleIsProvisional: Boolean = false,
    val metadataRevision: Int = 1,
    val fieldProvenance: Map<MetadataField, FieldProvenanceEntry> = emptyMap(),
)

data class PendingReviewDiff(
    val field: MetadataField,
    val localValue: String?,
    val proposedValue: String,
    val source: MetadataSource,
)

data class PendingMetadataReview(
    val revision: Int,
    val reason: String,
    val sources: List<MetadataSource>,
    val diffs: List<PendingReviewDiff>,
    val candidateId: String? = null,
    val dismissed: Boolean = false,
)

sealed interface EnrichmentDecision {
    data class EditionConfirmed(
        val candidate: AggregatedBookCandidate,
        val fieldsToApply: Map<MetadataField, FieldOption>,
        val openLibraryKey: String?,
        val wikidataQid: String?,
        val hardcoverId: String?,
        val seriesOpenLibraryKey: String?,
        val seriesWikidataQid: String?,
        val seriesHardcoverId: String?,
        val coverId: Long? = null,
    ) : EnrichmentDecision

    data class WorkOnly(
        val candidate: AggregatedBookCandidate,
        val fieldsToApply: Map<MetadataField, FieldOption>,
        val openLibraryKey: String?,
        val wikidataQid: String?,
        val hardcoverId: String?,
        val seriesOpenLibraryKey: String?,
        val seriesWikidataQid: String?,
        val seriesHardcoverId: String?,
        val coverId: Long? = null,
    ) : EnrichmentDecision

    data class NeedsReview(
        val review: PendingMetadataReview,
        val candidates: List<AggregatedBookCandidate>,
    ) : EnrichmentDecision

    data class NotFound(val reason: String) : EnrichmentDecision

    data class WaitingNetwork(val reason: String) : EnrichmentDecision
}

/**
 * Validates ISBN-10 and ISBN-13 check digits and provides canonical ISBN-13 conversion
 * for equivalence checks.
 */
object IsbnValidator {
    fun isValidIsbn10(raw: String?): Boolean {
        val norm = normalizeIsbn(raw) ?: return false
        if (norm.length != 10) return false
        val sum = norm.mapIndexed { idx, ch ->
            val digit = if (ch == 'X') 10 else ch.digitToIntOrNull() ?: return false
            (10 - idx) * digit
        }.sum()
        return sum % 11 == 0
    }

    fun isValidIsbn13(raw: String?): Boolean {
        val norm = normalizeIsbn(raw) ?: return false
        if (norm.length != 13) return false
        if (!norm.startsWith("978") && !norm.startsWith("979")) return false
        val expected = isbn13CheckDigit(norm.take(12)) ?: return false
        return norm[12].digitToIntOrNull() == expected
    }

    fun isValid(raw: String?): Boolean = isValidIsbn10(raw) || isValidIsbn13(raw)

    fun toCanonicalIsbn13(raw: String?): String? {
        val norm = normalizeIsbn(raw) ?: return null
        if (norm.length == 13) return norm.takeIf { isValidIsbn13(it) }
        if (!isValidIsbn10(norm)) return null
        val prefix = "978" + norm.take(9)
        val check = isbn13CheckDigit(prefix) ?: return null
        return prefix + check
    }

    fun areEquivalent(a: String?, b: String?): Boolean {
        val canonA = toCanonicalIsbn13(a) ?: return false
        val canonB = toCanonicalIsbn13(b) ?: return false
        return canonA == canonB
    }

    private fun isbn13CheckDigit(prefix12: String): Int? {
        if (prefix12.length != 12) return null
        var sum = 0
        for (i in 0 until 12) {
            val d = prefix12[i].digitToIntOrNull() ?: return null
            sum += d * if (i % 2 == 0) 1 else 3
        }
        return (10 - sum % 10) % 10
    }
}

object MetadataEnrichmentPolicy {
    private val WORK_ONLY_FIELDS = setOf(
        MetadataField.SUMMARY,
        MetadataField.SERIES_NAME,
        MetadataField.SERIES_POSITION,
        MetadataField.SERIES_SUMMARY,
    )

    private val EDITION_AND_WORK_FIELDS = setOf(
        MetadataField.TITLE,
        MetadataField.AUTHOR,
        MetadataField.ISBN,
        MetadataField.PUBLISHER,
        MetadataField.PUBLISHED_DATE,
        MetadataField.LANGUAGE,
        MetadataField.SUMMARY,
        MetadataField.SERIES_NAME,
        MetadataField.SERIES_POSITION,
        MetadataField.SERIES_SUMMARY,
    )

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalizeForExactMatch(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val decomposed = Normalizer.normalize(trimmed, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    fun evaluate(
        local: LocalBookSnapshot,
        response: AggregatedSearchResponse,
        existingPendingReview: PendingMetadataReview? = null,
    ): EnrichmentDecision {
        if (existingPendingReview != null &&
            existingPendingReview.dismissed &&
            existingPendingReview.revision == local.metadataRevision
        ) {
            return EnrichmentDecision.NotFound("Sugestão descartada para a revisão atual.")
        }

        val failedSources = response.failedSources
        val activeSources = response.activeSources
        if (response.candidates.isEmpty()) {
            val allNetworkFailures = activeSources.isEmpty() &&
                failedSources.isNotEmpty() &&
                failedSources.all { isTransientNetworkMessage(it.message) }
            return if (allNetworkFailures) {
                EnrichmentDecision.WaitingNetwork("Aguardando rede")
            } else {
                EnrichmentDecision.NotFound("Não identificado")
            }
        }

        val localCanonicalIsbn = IsbnValidator.toCanonicalIsbn13(local.isbn)
        if (localCanonicalIsbn != null) {
            return evaluateWithValidIsbn(local, localCanonicalIsbn, response.candidates)
        }

        return evaluateWithoutValidIsbn(local, response.candidates)
    }

    private fun evaluateWithValidIsbn(
        local: LocalBookSnapshot,
        localCanonicalIsbn: String,
        candidates: List<AggregatedBookCandidate>,
    ): EnrichmentDecision {
        val matchingEditions = candidates.filter { cand ->
            !cand.editionFieldsUnverified &&
                IsbnValidator.areEquivalent(localCanonicalIsbn, cand.value(MetadataField.ISBN))
        }

        if (matchingEditions.isEmpty()) {
            return buildNeedsReview(
                local = local,
                reason = "ISBN divergente ou edição não confirmada nas fontes.",
                candidates = candidates,
            )
        }

        if (matchingEditions.size > 1) {
            return buildNeedsReview(
                local = local,
                reason = "Múltiplas edições encontradas para o mesmo ISBN.",
                candidates = matchingEditions,
            )
        }

        val candidate = matchingEditions.single()
        val conflictReason = detectEditionContradiction(local, candidate)
        if (conflictReason != null) {
            return buildNeedsReview(
                local = local,
                reason = conflictReason,
                candidates = listOf(candidate),
            )
        }

        val fieldsToApply = selectApplicableFields(
            local = local,
            candidate = candidate,
            allowedFields = EDITION_AND_WORK_FIELDS,
        )

        return EnrichmentDecision.EditionConfirmed(
            candidate = candidate,
            fieldsToApply = fieldsToApply,
            openLibraryKey = candidate.openLibraryKey,
            wikidataQid = candidate.wikidataQid,
            hardcoverId = candidate.hardcoverId,
            seriesOpenLibraryKey = candidate.seriesOpenLibraryKey,
            seriesWikidataQid = candidate.seriesWikidataQid,
            seriesHardcoverId = candidate.seriesHardcoverId,
            coverId = candidate.coverId,
        )
    }

    private fun evaluateWithoutValidIsbn(
        local: LocalBookSnapshot,
        candidates: List<AggregatedBookCandidate>,
    ): EnrichmentDecision {
        // Provisional titles (e.g. derived from filename) or missing author cannot be auto-applied.
        val localTitleNorm = normalizeForExactMatch(local.title)
        val localAuthorNorm = normalizeForExactMatch(local.author)
        val exactMatches = if (local.titleIsProvisional || localTitleNorm == null || localAuthorNorm == null) {
            emptyList()
        } else {
            candidates.filter { cand ->
                normalizeForExactMatch(cand.value(MetadataField.TITLE)) == localTitleNorm &&
                    normalizeForExactMatch(cand.value(MetadataField.AUTHOR)) == localAuthorNorm
            }
        }

        val conflictReason = resolveWorkOnlyConflictReason(local, localTitleNorm, localAuthorNorm, exactMatches)
        if (conflictReason != null) {
            return buildNeedsReview(
                local = local,
                reason = conflictReason,
                candidates = exactMatches.ifEmpty { candidates },
            )
        }

        val primary = exactMatches.first()
        val fieldsToApply = selectApplicableFields(
            local = local,
            candidate = primary,
            allowedFields = WORK_ONLY_FIELDS,
        )
        return EnrichmentDecision.WorkOnly(
            candidate = primary,
            fieldsToApply = fieldsToApply,
            openLibraryKey = primary.openLibraryKey,
            wikidataQid = primary.wikidataQid,
            hardcoverId = primary.hardcoverId,
            seriesOpenLibraryKey = primary.seriesOpenLibraryKey,
            seriesWikidataQid = primary.seriesWikidataQid,
            seriesHardcoverId = primary.seriesHardcoverId,
        )
    }

    private fun resolveWorkOnlyConflictReason(
        local: LocalBookSnapshot,
        localTitleNorm: String?,
        localAuthorNorm: String?,
        exactMatches: List<AggregatedBookCandidate>,
    ): String? {
        val primary = exactMatches.firstOrNull()
        return when {
            local.titleIsProvisional || localTitleNorm == null || localAuthorNorm == null ->
                "Título provisório ou autoria ausente requer revisão manual."
            exactMatches.isEmpty() ->
                "Nenhuma correspondência exata de título e autor; requer revisão."
            exactMatches.size > 1 && !allRepresentSameWork(exactMatches) ->
                "Empate entre múltiplas obras com mesmo título e autor."
            primary != null -> detectSeriesConflict(local, primary)
                ?: "Conflito de série ou posição entre as fontes.".takeIf {
                    primary.fields[MetadataField.SERIES_NAME]?.hasConflict == true ||
                        primary.fields[MetadataField.SERIES_POSITION]?.hasConflict == true
                }
            else -> null
        }
    }

    private fun detectEditionContradiction(
        local: LocalBookSnapshot,
        candidate: AggregatedBookCandidate,
    ): String? {
        val hasTitleConflict = candidate.fields[MetadataField.TITLE]?.hasConflict == true
        val hasAuthorConflict = candidate.fields[MetadataField.AUTHOR]?.hasConflict == true
        val candTitle = normalizeForExactMatch(candidate.value(MetadataField.TITLE))
        val localTitle = normalizeForExactMatch(local.title)
        val titleMismatch = !local.titleIsProvisional && localTitle != null && candTitle != null && localTitle != candTitle
        val candLang = normalizeLanguageCode(candidate.value(MetadataField.LANGUAGE))
        val localLang = normalizeLanguageCode(local.language)
        val langMismatch = localLang != null && candLang != null && localLang != candLang
        val hasSeriesFieldConflict = candidate.fields[MetadataField.SERIES_NAME]?.hasConflict == true ||
            candidate.fields[MetadataField.SERIES_POSITION]?.hasConflict == true

        return when {
            hasTitleConflict || hasAuthorConflict -> "Fontes divergem sobre título ou autoria para este ISBN."
            titleMismatch -> "Título local diverge do título retornado para o ISBN."
            hasAuthorMismatch(local.author, candidate.value(MetadataField.AUTHOR)) ->
                "Autoria local diverge da autoria retornada para o ISBN."
            langMismatch -> "Idioma local ($localLang) diverge do idioma da edição ($candLang)."
            else -> detectSeriesConflict(local, candidate)
                ?: "Fontes divergem sobre a série ou posição na série.".takeIf { hasSeriesFieldConflict }
        }
    }

    private fun hasAuthorMismatch(localAuthorRaw: String?, candAuthorRaw: String?): Boolean {
        val localAuthor = normalizeForExactMatch(localAuthorRaw) ?: return false
        val candAuthor = normalizeForExactMatch(candAuthorRaw) ?: return false
        if (localAuthor == candAuthor) return false
        return !localAuthor.contains(candAuthor) && !candAuthor.contains(localAuthor)
    }

    private fun detectSeriesConflict(
        local: LocalBookSnapshot,
        candidate: AggregatedBookCandidate,
    ): String? {
        val localSeries = normalizeForExactMatch(local.seriesName)
        val candSeries = normalizeForExactMatch(candidate.value(MetadataField.SERIES_NAME))
        if (localSeries != null && candSeries != null && localSeries != candSeries) {
            return "Série local diverge da série retornada pelas fontes."
        }
        val localPos = normalizeSeriesPosition(local.seriesPosition)
        val candPos = normalizeSeriesPosition(candidate.value(MetadataField.SERIES_POSITION))
        if (localPos != null && candPos != null && localPos != candPos) {
            return "Posição na série local ($localPos) diverge da posição retornada ($candPos)."
        }
        return null
    }

    private fun allRepresentSameWork(candidates: List<AggregatedBookCandidate>): Boolean {
        val olKeys = candidates.mapNotNull { it.openLibraryKey }.distinct()
        val wdQids = candidates.mapNotNull { it.wikidataQid }.distinct()
        val hcIds = candidates.mapNotNull { it.hardcoverId }.distinct()
        if (olKeys.size > 1 || wdQids.size > 1 || hcIds.size > 1) return false
        val summaries = candidates.mapNotNull { normalizeForExactMatch(it.value(MetadataField.SUMMARY)) }.distinct()
        if (summaries.size > 1) return false
        val seriesNames = candidates.mapNotNull { normalizeForExactMatch(it.value(MetadataField.SERIES_NAME)) }.distinct()
        return seriesNames.size <= 1
    }

    private fun selectApplicableFields(
        local: LocalBookSnapshot,
        candidate: AggregatedBookCandidate,
        allowedFields: Set<MetadataField>,
    ): Map<MetadataField, FieldOption> {
        val out = linkedMapOf<MetadataField, FieldOption>()
        for (field in allowedFields) {
            val proposal = candidate.fields[field]
            val value = proposal?.selectedValue?.trim()?.takeIf { it.isNotEmpty() }
            if (proposal != null && value != null && canApplyField(local, field)) {
                out[field] = FieldOption(value = value, source = proposal.selectedSource)
            }
        }
        return out
    }

    /**
     * Checks field-level provenance and existing local values.
     * - [FieldProvenance.MANUAL_PROTECTED] is NEVER overwritten (even if the current value is empty/blank).
     * - [FieldProvenance.LOCAL_RELIABLE] is NEVER overwritten automatically.
     * - Non-empty local values (unless marked [FieldProvenance.PROVISIONAL]) are preserved.
     */
    fun canApplyField(local: LocalBookSnapshot, field: MetadataField): Boolean {
        val entry = local.fieldProvenance[field]
        if (entry != null) {
            if (entry.provenance == FieldProvenance.MANUAL_PROTECTED ||
                entry.provenance == FieldProvenance.LOCAL_RELIABLE
            ) {
                return false
            }
            return entry.provenance.canBeOverwrittenBy(FieldProvenance.EXTERNAL_CONFIRMED)
        }

        val currentVal = when (field) {
            MetadataField.TITLE -> if (local.titleIsProvisional) null else local.title
            MetadataField.AUTHOR -> local.author
            MetadataField.LANGUAGE -> local.language
            MetadataField.ISBN -> local.isbn
            MetadataField.PUBLISHER -> local.publisher
            MetadataField.PUBLISHED_DATE -> local.publishedDate
            MetadataField.SUMMARY -> local.summary
            MetadataField.SERIES_NAME -> local.seriesName
            MetadataField.SERIES_POSITION -> local.seriesPosition
            MetadataField.SERIES_SUMMARY -> null
        }?.trim()?.takeIf { it.isNotEmpty() }

        return currentVal == null
    }

    private fun buildNeedsReview(
        local: LocalBookSnapshot,
        reason: String,
        candidates: List<AggregatedBookCandidate>,
    ): EnrichmentDecision.NeedsReview {
        val primary = candidates.firstOrNull()
        val diffs = if (primary != null) {
            MetadataField.entries.mapNotNull { field ->
                val proposed = primary.value(field)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val source = primary.sourceOf(field) ?: return@mapNotNull null
                val current = when (field) {
                    MetadataField.TITLE -> local.title
                    MetadataField.AUTHOR -> local.author
                    MetadataField.LANGUAGE -> local.language
                    MetadataField.ISBN -> local.isbn
                    MetadataField.PUBLISHER -> local.publisher
                    MetadataField.PUBLISHED_DATE -> local.publishedDate
                    MetadataField.SUMMARY -> local.summary
                    MetadataField.SERIES_NAME -> local.seriesName
                    MetadataField.SERIES_POSITION -> local.seriesPosition
                    MetadataField.SERIES_SUMMARY -> null
                }?.trim()?.takeIf { it.isNotEmpty() }
                if (current == proposed) return@mapNotNull null
                PendingReviewDiff(
                    field = field,
                    localValue = current,
                    proposedValue = proposed,
                    source = source,
                )
            }
        } else {
            emptyList()
        }
        val sources = candidates.flatMap { it.sources }.distinct().sortedBy { it.ordinal }
        return EnrichmentDecision.NeedsReview(
            review = PendingMetadataReview(
                revision = local.metadataRevision,
                reason = reason,
                sources = sources,
                diffs = diffs,
                candidateId = primary?.id,
                dismissed = false,
            ),
            candidates = candidates,
        )
    }

    private fun normalizeLanguageCode(raw: String?): String? = raw?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotEmpty() }

    private fun isTransientNetworkMessage(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return "sem conexão" in lower ||
            "tempo esgotado" in lower ||
            "timeout" in lower ||
            "network" in lower ||
            "offline" in lower ||
            "429" in lower ||
            "limite de requisições" in lower ||
            "500" in lower ||
            "502" in lower ||
            "503" in lower ||
            "504" in lower
    }
}

fun serializeFieldProvenance(map: Map<MetadataField, FieldProvenanceEntry>): String? {
    if (map.isEmpty()) return null
    val obj = buildJsonObject {
        map.entries
            .sortedBy { it.key.storageKey }
            .forEach { (field, entry) ->
                put(
                    field.storageKey,
                    buildJsonObject {
                        put("provenance", JsonPrimitive(entry.provenance.name))
                        entry.source?.let { put("source", JsonPrimitive(it.name)) }
                        entry.externalId?.takeIf { it.isNotBlank() }?.let { put("externalId", JsonPrimitive(it)) }
                    },
                )
            }
    }
    return obj.toString()
}

fun parseFieldProvenance(jsonText: String?): Map<MetadataField, FieldProvenanceEntry> {
    if (jsonText.isNullOrBlank()) return emptyMap()
    val obj: JsonObject = runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return emptyMap()
    val fieldsByKey = MetadataField.entries.associateBy { it.storageKey }
    val result = linkedMapOf<MetadataField, FieldProvenanceEntry>()
    for ((key, value) in obj) {
        val field = fieldsByKey[key]
        val entryObj = runCatching { value.jsonObject }.getOrNull()
        val provName = runCatching { entryObj?.get("provenance")?.jsonPrimitive?.contentOrNull }.getOrNull()
        val prov = FieldProvenance.entries.firstOrNull { it.name == provName }
        if (field != null && entryObj != null && prov != null) {
            val sourceName = runCatching { entryObj["source"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            val source = MetadataSource.entries.firstOrNull { it.name == sourceName }
            val externalId = runCatching { entryObj["externalId"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            result[field] = FieldProvenanceEntry(provenance = prov, source = source, externalId = externalId)
        }
    }
    return result
}

fun serializePendingReview(review: PendingMetadataReview?): String? {
    if (review == null) return null
    val obj = buildJsonObject {
        put("revision", JsonPrimitive(review.revision))
        put("reason", JsonPrimitive(review.reason))
        review.candidateId?.let { put("candidateId", JsonPrimitive(it)) }
        put("dismissed", JsonPrimitive(review.dismissed))
        put(
            "sources",
            kotlinx.serialization.json.buildJsonArray {
                review.sources.forEach { add(JsonPrimitive(it.name)) }
            },
        )
        put(
            "diffs",
            kotlinx.serialization.json.buildJsonArray {
                review.diffs.forEach { diff ->
                    add(
                        buildJsonObject {
                            put("field", JsonPrimitive(diff.field.storageKey))
                            diff.localValue?.let { put("localValue", JsonPrimitive(it)) }
                            put("proposedValue", JsonPrimitive(diff.proposedValue))
                            put("source", JsonPrimitive(diff.source.name))
                        },
                    )
                }
            },
        )
    }
    return obj.toString()
}

fun parsePendingReview(jsonText: String?): PendingMetadataReview? {
    if (jsonText.isNullOrBlank()) return null
    val obj = runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
    val revision = runCatching { obj["revision"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: return null
    val reason = runCatching { obj["reason"]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
    val candidateId = runCatching { obj["candidateId"]?.jsonPrimitive?.contentOrNull }.getOrNull()
    val dismissed = runCatching { obj["dismissed"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() }.getOrNull() ?: false
    val sources = obj["sources"]?.asJsonArrayOrNull()?.mapNotNull { el ->
        val name = runCatching { el.jsonPrimitive.contentOrNull }.getOrNull()
        MetadataSource.entries.firstOrNull { it.name == name }
    }.orEmpty()
    val fieldsByKey = MetadataField.entries.associateBy { it.storageKey }
    val diffs = obj["diffs"]?.asJsonArrayOrNull()?.mapNotNull { el ->
        val dObj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
        val fieldKey = runCatching { dObj["field"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return@mapNotNull null
        val field = fieldsByKey[fieldKey] ?: return@mapNotNull null
        val proposedValue = runCatching { dObj["proposedValue"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return@mapNotNull null
        val sourceName = runCatching { dObj["source"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return@mapNotNull null
        val source = MetadataSource.entries.firstOrNull { it.name == sourceName } ?: return@mapNotNull null
        val localValue = runCatching { dObj["localValue"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        PendingReviewDiff(field = field, localValue = localValue, proposedValue = proposedValue, source = source)
    }.orEmpty()
    return PendingMetadataReview(
        revision = revision,
        reason = reason,
        sources = sources,
        diffs = diffs,
        candidateId = candidateId,
        dismissed = dismissed,
    )
}
