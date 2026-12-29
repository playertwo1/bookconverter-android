package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MetadataEnrichmentMode(val storageValue: String) {
    UNDECIDED("UNDECIDED"),
    ONLINE_AUTO("ONLINE_AUTO"),
    LOCAL_ONLY("LOCAL_ONLY"),
    ;

    companion object {
        fun fromStorage(raw: String?): MetadataEnrichmentMode = entries.firstOrNull { it.storageValue == raw } ?: UNDECIDED
    }
}

/**
 * Stores the user's one-time, reversible consent for automatic online metadata enrichment.
 * Until [MetadataEnrichmentMode.ONLINE_AUTO] is explicitly selected, zero automatic queries occur.
 */
class MetadataEnrichmentSettings internal constructor(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val _modeFlow = MutableStateFlow(readMode())
    val modeFlow: StateFlow<MetadataEnrichmentMode> = _modeFlow.asStateFlow()

    // Each screen has its own instance. SharedPreferences holds listeners weakly, so keep the reference.
    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_MODE) _modeFlow.value = readMode()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(changeListener)
    }

    fun currentMode(): MetadataEnrichmentMode = readMode()

    fun isOnlineAutoEnabled(): Boolean = readMode() == MetadataEnrichmentMode.ONLINE_AUTO

    fun hasDecided(): Boolean = readMode() != MetadataEnrichmentMode.UNDECIDED

    fun setMode(mode: MetadataEnrichmentMode) {
        prefs.edit().putString(KEY_MODE, mode.storageValue).apply()
        _modeFlow.value = mode
    }

    private fun readMode(): MetadataEnrichmentMode = MetadataEnrichmentMode.fromStorage(prefs.getString(KEY_MODE, null))

    companion object {
        private const val PREFS_NAME = "metadata_enrichment"
        private const val KEY_MODE = "mode"
    }
}
