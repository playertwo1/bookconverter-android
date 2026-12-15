package io.github.playertwo1.bookconverter.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenStoreRegistryLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    class ProbeScreenViewModel(val routeKey: String) : ViewModel() {
        var clearedCount = 0
            private set

        val isScopeActive: Boolean
            get() = viewModelScope.isActive

        override fun onCleared() {
            clearedCount++
        }
    }

    @Test
    fun openingAndClosingMultipleBooksLeavesZeroInactiveStores() {
        val hostStore = ViewModelStore()
        val hostOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = hostStore
        }
        val registry = ViewModelProvider(hostOwner)[ScreenStoreRegistry::class.java]

        var openBookId by mutableStateOf<Long?>(null)
        var translateBookId by mutableStateOf<Long?>(null)
        var reviewJobId by mutableStateOf<Long?>(null)
        var showProviders by mutableStateOf(false)

        val observedVms = LinkedHashMap<String, ProbeScreenViewModel>()

        composeRule.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides hostOwner) {
                val screenStores: ScreenStoreRegistry = viewModel()
                val activeKeys = remember(openBookId, translateBookId, reviewJobId) {
                    buildSet {
                        openBookId?.let { add(ScreenStoreKeys.verify(it)) }
                        translateBookId?.let { add(ScreenStoreKeys.translate(it)) }
                        reviewJobId?.let { add(ScreenStoreKeys.review(it)) }
                    }
                }
                SideEffect {
                    screenStores.syncActiveKeys(activeKeys)
                }

                when {
                    showProviders -> Text("Providers")
                    reviewJobId != null -> {
                        val key = ScreenStoreKeys.review(reviewJobId!!)
                        CompositionLocalProvider(LocalViewModelStoreOwner provides screenStores.ownerFor(key)) {
                            val vm: ProbeScreenViewModel = viewModel(key = key) { ProbeScreenViewModel(key) }
                            observedVms[key] = vm
                            Text("Review $key")
                        }
                    }
                    translateBookId != null -> {
                        val key = ScreenStoreKeys.translate(translateBookId!!)
                        CompositionLocalProvider(LocalViewModelStoreOwner provides screenStores.ownerFor(key)) {
                            val vm: ProbeScreenViewModel = viewModel(key = key) { ProbeScreenViewModel(key) }
                            observedVms[key] = vm
                            Text("Translate $key")
                        }
                    }
                    openBookId != null -> {
                        val key = ScreenStoreKeys.verify(openBookId!!)
                        CompositionLocalProvider(LocalViewModelStoreOwner provides screenStores.ownerFor(key)) {
                            val vm: ProbeScreenViewModel = viewModel(key = key) { ProbeScreenViewModel(key) }
                            observedVms[key] = vm
                            Text("Verify $key")
                        }
                    }
                    else -> Text("Library")
                }
            }
        }

        for (bookId in 1L..10L) {
            composeRule.runOnIdle { openBookId = bookId }
            composeRule.waitForIdle()
            val verifyKey = ScreenStoreKeys.verify(bookId)
            val verifyVm = observedVms.getValue(verifyKey)
            assertEquals(setOf(verifyKey), registry.activeKeys)
            assertTrue(verifyVm.isScopeActive)

            composeRule.runOnIdle { translateBookId = bookId }
            composeRule.waitForIdle()
            val translateKey = ScreenStoreKeys.translate(bookId)
            val translateVm = observedVms.getValue(translateKey)
            assertEquals(setOf(verifyKey, translateKey), registry.activeKeys)
            assertTrue(verifyVm.isScopeActive)
            assertTrue(translateVm.isScopeActive)

            // Open ProvidersScreen overlay and return: both parent ViewModels stay alive.
            composeRule.runOnIdle { showProviders = true }
            composeRule.waitForIdle()
            assertEquals(setOf(verifyKey, translateKey), registry.activeKeys)
            assertEquals(0, translateVm.clearedCount)
            assertEquals(0, verifyVm.clearedCount)

            composeRule.runOnIdle { showProviders = false }
            composeRule.waitForIdle()
            assertSame(translateVm, observedVms[translateKey])

            // Start translation -> clears both verify and translate stores immediately.
            composeRule.runOnIdle {
                translateBookId = null
                openBookId = null
            }
            composeRule.waitForIdle()
            assertTrue(registry.activeKeys.isEmpty())
            assertEquals(1, verifyVm.clearedCount)
            assertEquals(1, translateVm.clearedCount)
            assertFalse(verifyVm.isScopeActive)
            assertFalse(translateVm.isScopeActive)
        }

        // Open and close ReviewExportScreen.
        composeRule.runOnIdle { reviewJobId = 77L }
        composeRule.waitForIdle()
        val reviewKey = ScreenStoreKeys.review(77L)
        val reviewVm = observedVms.getValue(reviewKey)
        assertEquals(setOf(reviewKey), registry.activeKeys)
        assertTrue(reviewVm.isScopeActive)

        composeRule.runOnIdle { reviewJobId = null }
        composeRule.waitForIdle()
        assertTrue(registry.activeKeys.isEmpty())
        assertEquals(1, reviewVm.clearedCount)
        assertFalse(reviewVm.isScopeActive)

        hostStore.clear()
    }
}
