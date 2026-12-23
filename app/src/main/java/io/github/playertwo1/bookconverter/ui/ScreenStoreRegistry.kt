package io.github.playertwo1.bookconverter.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

object ScreenStoreKeys {
    fun verify(bookId: Long): String = "verify-$bookId"
    fun translate(bookId: Long): String = "translate-$bookId"
    fun batchTranslate(bookIds: List<Long>): String = "batch-translate-${bookIds.joinToString(",")}"
    fun review(jobId: Long): String = "review-$jobId"
}

/**
 * Activity-scoped registry that owns a child [ViewModelStoreOwner] per active detail route.
 * Survives configuration changes (such as rotation) while allowing inactive detail screens
 * to be cleared immediately upon back navigation or flow completion.
 */
class ScreenStoreRegistry : ViewModel() {

    private class ChildViewModelStoreOwner : ViewModelStoreOwner {
        override val viewModelStore: ViewModelStore = ViewModelStore()
    }

    private val stores = LinkedHashMap<String, ChildViewModelStoreOwner>()

    val activeKeys: Set<String>
        get() = stores.keys.toSet()

    fun ownerFor(key: String): ViewModelStoreOwner =
        stores.getOrPut(key) { ChildViewModelStoreOwner() }

    fun syncActiveKeys(activeKeys: Set<String>) {
        val staleKeys = stores.keys.filter { it !in activeKeys }
        for (key in staleKeys) {
            stores.remove(key)?.viewModelStore?.clear()
        }
    }

    override fun onCleared() {
        val remaining = stores.values.toList()
        stores.clear()
        for (owner in remaining) {
            owner.viewModelStore.clear()
        }
    }
}
