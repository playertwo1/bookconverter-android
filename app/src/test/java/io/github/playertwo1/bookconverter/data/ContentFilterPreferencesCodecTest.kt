package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentFilterPreferencesCodecTest {

    @Test
    fun emptyStoreRestoresDefaultRulesWithCodeExclusionEnabled() {
        val restored = ContentFilterPreferencesCodec.read { null }
        assertEquals(ContentFilterRules.DEFAULT, restored)
        assertTrue(restored.excludeCodeBlocks)
        assertFalse(restored.excludeFootnotes)
        assertFalse(restored.excludeTables)
    }

    @Test
    fun roundTripPreservesPresetsAndCustomRules() {
        val store = linkedMapOf<String, String>()
        val rules = ContentFilterRules(
            excludeCodeBlocks = false,
            excludeFootnotes = true,
            excludeTables = true,
            customExcludedTags = listOf("Aside", "figcaption", "aside"),
            customIgnoreSelectors = listOf(".copyright", "div.note > p"),
            customRegexPatterns = listOf("^https?://\\S+$", "^Copyright \\d{4}"),
        )

        ContentFilterPreferencesCodec.write(
            rules = rules,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )

        val restored = ContentFilterPreferencesCodec.read { k -> store[k] }
        assertEquals(rules.normalized(), restored)
    }

    @Test
    fun clearingCustomListsRemovesKeysFromPreferences() {
        val store = linkedMapOf<String, String>(
            ContentFilterPreferencesCodec.KEY_CUSTOM_EXCLUDED_TAGS to "aside",
            ContentFilterPreferencesCodec.KEY_CUSTOM_IGNORE_SELECTORS to ".copyright",
            ContentFilterPreferencesCodec.KEY_CUSTOM_REGEX_PATTERNS to "^https?://",
        )

        ContentFilterPreferencesCodec.write(
            rules = ContentFilterRules.DEFAULT,
            putString = { k, v -> store[k] = v },
            remove = { k -> store.remove(k) },
        )

        assertFalse(store.containsKey(ContentFilterPreferencesCodec.KEY_CUSTOM_EXCLUDED_TAGS))
        assertFalse(store.containsKey(ContentFilterPreferencesCodec.KEY_CUSTOM_IGNORE_SELECTORS))
        assertFalse(store.containsKey(ContentFilterPreferencesCodec.KEY_CUSTOM_REGEX_PATTERNS))
        assertEquals(ContentFilterRules.DEFAULT, ContentFilterPreferencesCodec.read { k -> store[k] })
    }

    @Test
    fun corruptedPreferencesAreSanitizedSafelyOnRead() {
        val corrupt = mapOf(
            ContentFilterPreferencesCodec.KEY_EXCLUDE_CODE_BLOCKS to "not-a-bool",
            ContentFilterPreferencesCodec.KEY_EXCLUDE_FOOTNOTES to "invalid",
            ContentFilterPreferencesCodec.KEY_EXCLUDE_TABLES to "true",
            ContentFilterPreferencesCodec.KEY_CUSTOM_EXCLUDED_TAGS to "aside, 123bad, bad tag!",
            ContentFilterPreferencesCodec.KEY_CUSTOM_IGNORE_SELECTORS to ".valid\ndiv[unclosed\n..bad",
            ContentFilterPreferencesCodec.KEY_CUSTOM_REGEX_PATTERNS to "^URL:\n.*\n[unclosed",
        )

        val restored = ContentFilterPreferencesCodec.read { k -> corrupt[k] }
        assertTrue(restored.excludeCodeBlocks)
        assertFalse(restored.excludeFootnotes)
        assertTrue(restored.excludeTables)
        assertEquals(listOf("aside"), restored.customExcludedTags)
        assertEquals(listOf(".valid"), restored.customIgnoreSelectors)
        assertEquals(listOf("^URL:"), restored.customRegexPatterns)
    }
}
