package io.github.playertwo1.bookconverter.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenStoreRegistryTest {

    private class TrackingViewModel : ViewModel() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var clearedCount = 0
            private set

        init {
            addCloseable { scope.cancel() }
        }

        override fun onCleared() {
            clearedCount++
        }
    }

    private fun ViewModelStoreOwner.trackingVm(key: String): TrackingViewModel =
        ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    TrackingViewModel() as T
            },
        )[key, TrackingViewModel::class.java]

    @Test
    fun syncActiveKeys_clearsRemovedDetailStoreAndCancelsScope() {
        val registry = ScreenStoreRegistry()
        val key = ScreenStoreKeys.review(42L)

        val owner = registry.ownerFor(key)
        val vm = owner.trackingVm(key)
        registry.syncActiveKeys(setOf(key))

        assertEquals(setOf(key), registry.activeKeys)
        assertEquals(0, vm.clearedCount)
        assertTrue(vm.scope.isActive)

        registry.syncActiveKeys(emptySet())

        assertTrue(registry.activeKeys.isEmpty())
        assertEquals(1, vm.clearedCount)
        assertFalse(vm.scope.isActive)
    }

    @Test
    fun syncActiveKeys_keepsParentStoresAliveWhileOverlayOrChildScreenIsOpen() {
        val registry = ScreenStoreRegistry()
        val verifyKey = ScreenStoreKeys.verify(7L)
        val translateKey = ScreenStoreKeys.translate(7L)

        val verifyVm = registry.ownerFor(verifyKey).trackingVm(verifyKey)
        registry.syncActiveKeys(setOf(verifyKey))

        // Opening NewTranslationScreen keeps VerificationScreen's store alive.
        val translateVm = registry.ownerFor(translateKey).trackingVm(translateKey)
        registry.syncActiveKeys(setOf(verifyKey, translateKey))
        assertEquals(0, verifyVm.clearedCount)
        assertEquals(0, translateVm.clearedCount)

        // Opening ProvidersScreen overlay keeps both parent stores alive.
        registry.syncActiveKeys(setOf(verifyKey, translateKey))
        assertSame(translateVm, registry.ownerFor(translateKey).trackingVm(translateKey))
        assertSame(verifyVm, registry.ownerFor(verifyKey).trackingVm(verifyKey))

        // Navigating back from NewTranslationScreen clears only translate-$bookId.
        registry.syncActiveKeys(setOf(verifyKey))
        assertEquals(1, translateVm.clearedCount)
        assertFalse(translateVm.scope.isActive)
        assertEquals(0, verifyVm.clearedCount)
        assertTrue(verifyVm.scope.isActive)
        assertEquals(setOf(verifyKey), registry.activeKeys)
    }

    @Test
    fun syncActiveKeys_startingTranslationClearsBothVerifyAndTranslateStores() {
        val registry = ScreenStoreRegistry()
        val verifyKey = ScreenStoreKeys.verify(11L)
        val translateKey = ScreenStoreKeys.translate(11L)

        val verifyVm = registry.ownerFor(verifyKey).trackingVm(verifyKey)
        val translateVm = registry.ownerFor(translateKey).trackingVm(translateKey)
        registry.syncActiveKeys(setOf(verifyKey, translateKey))

        // onStarted sets both openBookId = null and translateBookId = null.
        registry.syncActiveKeys(emptySet())

        assertTrue(registry.activeKeys.isEmpty())
        assertEquals(1, verifyVm.clearedCount)
        assertEquals(1, translateVm.clearedCount)
        assertFalse(verifyVm.scope.isActive)
        assertFalse(translateVm.scope.isActive)
    }

    @Test
    fun syncActiveKeys_retainsActiveStoresAcrossConfigurationChange() {
        val registry = ScreenStoreRegistry()
        val translateKey = ScreenStoreKeys.translate(99L)
        val reviewKey = ScreenStoreKeys.review(101L)

        val translateOwner = registry.ownerFor(translateKey)
        val reviewOwner = registry.ownerFor(reviewKey)
        val translateVm = translateOwner.trackingVm(translateKey)
        val reviewVm = reviewOwner.trackingVm(reviewKey)

        // Simulate Activity recreation where rememberSaveable restores the same active IDs.
        registry.syncActiveKeys(setOf(translateKey, reviewKey))

        assertSame(translateOwner, registry.ownerFor(translateKey))
        assertSame(reviewOwner, registry.ownerFor(reviewKey))
        assertSame(translateVm, registry.ownerFor(translateKey).trackingVm(translateKey))
        assertSame(reviewVm, registry.ownerFor(reviewKey).trackingVm(reviewKey))
        assertEquals(0, translateVm.clearedCount)
        assertEquals(0, reviewVm.clearedCount)
    }

    @Test
    fun onCleared_clearsAllRemainingChildStoresWhenActivityFinishes() {
        val activityStore = ViewModelStore()
        val activityOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = activityStore
        }
        val registry = ViewModelProvider(activityOwner)[ScreenStoreRegistry::class.java]

        val verifyKey = ScreenStoreKeys.verify(1L)
        val translateKey = ScreenStoreKeys.translate(1L)
        val reviewKey = ScreenStoreKeys.review(2L)

        val verifyVm = registry.ownerFor(verifyKey).trackingVm(verifyKey)
        val translateVm = registry.ownerFor(translateKey).trackingVm(translateKey)
        val reviewVm = registry.ownerFor(reviewKey).trackingVm(reviewKey)

        activityStore.clear()

        assertTrue(registry.activeKeys.isEmpty())
        assertEquals(1, verifyVm.clearedCount)
        assertEquals(1, translateVm.clearedCount)
        assertEquals(1, reviewVm.clearedCount)
        assertFalse(verifyVm.scope.isActive)
        assertFalse(translateVm.scope.isActive)
        assertFalse(reviewVm.scope.isActive)
    }

    @Test
    fun openingAndClosingTenBooksLeavesZeroInactiveStores() {
        val registry = ScreenStoreRegistry()
        val createdVms = mutableListOf<TrackingViewModel>()

        for (id in 1L..10L) {
            val verifyKey = ScreenStoreKeys.verify(id)
            val translateKey = ScreenStoreKeys.translate(id)
            val reviewKey = ScreenStoreKeys.review(id)

            createdVms += registry.ownerFor(verifyKey).trackingVm(verifyKey)
            registry.syncActiveKeys(setOf(verifyKey))

            createdVms += registry.ownerFor(translateKey).trackingVm(translateKey)
            registry.syncActiveKeys(setOf(verifyKey, translateKey))

            registry.syncActiveKeys(emptySet())
            assertTrue(registry.activeKeys.isEmpty())

            createdVms += registry.ownerFor(reviewKey).trackingVm(reviewKey)
            registry.syncActiveKeys(setOf(reviewKey))

            registry.syncActiveKeys(emptySet())
            assertTrue(registry.activeKeys.isEmpty())
        }

        assertEquals(30, createdVms.size)
        assertTrue(createdVms.all { it.clearedCount == 1 && !it.scope.isActive })
    }

    @Test
    fun syncActiveKeys_managesBatchTranslateStoreKeyLifecycle() {
        val registry = ScreenStoreRegistry()
        val batchKey = ScreenStoreKeys.batchTranslate(listOf(1L, 2L, 3L))
        assertEquals("batch-translate-1,2,3", batchKey)

        val vm = registry.ownerFor(batchKey).trackingVm(batchKey)
        registry.syncActiveKeys(setOf(batchKey))
        assertEquals(setOf(batchKey), registry.activeKeys)
        assertEquals(0, vm.clearedCount)
        assertTrue(vm.scope.isActive)

        registry.syncActiveKeys(emptySet())
        assertTrue(registry.activeKeys.isEmpty())
        assertEquals(1, vm.clearedCount)
        assertFalse(vm.scope.isActive)
    }
}
