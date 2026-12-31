package io.github.playertwo1.bookconverter.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

internal const val MAX_DETAIL_BACK_STACK_DEPTH = 20

sealed interface DetailDestination {
    data class Book(val bookId: Long) : DetailDestination
    data class Series(val seriesId: Long) : DetailDestination
}

internal fun pushDetailDestination(
    stack: List<DetailDestination>,
    destination: DetailDestination,
    maxDepth: Int = MAX_DETAIL_BACK_STACK_DEPTH,
): List<DetailDestination> {
    if (stack.lastOrNull() == destination) return stack
    val collapsed = stack.filterNot { it == destination } + destination
    return if (collapsed.size > maxDepth) collapsed.takeLast(maxDepth) else collapsed
}

internal fun popDetailDestination(stack: List<DetailDestination>): List<DetailDestination> = if (stack.isEmpty()) stack else stack.dropLast(1)

internal fun encodeDetailBackStack(stack: List<DetailDestination>): List<String> = stack.map { entry ->
    when (entry) {
        is DetailDestination.Book -> "book:${entry.bookId}"
        is DetailDestination.Series -> "series:${entry.seriesId}"
    }
}

internal fun decodeDetailBackStack(raw: List<String>): List<DetailDestination> = raw.mapNotNull { encoded ->
    val separator = encoded.indexOf(':')
    if (separator <= 0) return@mapNotNull null
    val id = encoded.substring(separator + 1).toLongOrNull() ?: return@mapNotNull null
    when (encoded.substring(0, separator)) {
        "book" -> DetailDestination.Book(id)
        "series" -> DetailDestination.Series(id)
        else -> null
    }
}

internal val DetailBackStackSaver: Saver<List<DetailDestination>, Any> = listSaver(
    save = { encodeDetailBackStack(it) },
    restore = ::decodeDetailBackStack,
)

internal fun activeDetailStoreKeys(
    detailBackStack: List<DetailDestination>,
    transitionCurrent: DetailDestination?,
    transitionTarget: DetailDestination?,
    translateBookId: Long?,
    translateBookIds: List<Long>,
    reviewJobId: Long?,
): Set<String> = buildSet {
    detailBackStack.forEach { entry ->
        if (entry is DetailDestination.Book) {
            add(ScreenStoreKeys.verify(entry.bookId))
        }
    }
    (transitionCurrent as? DetailDestination.Book)?.let { add(ScreenStoreKeys.verify(it.bookId)) }
    (transitionTarget as? DetailDestination.Book)?.let { add(ScreenStoreKeys.verify(it.bookId)) }
    translateBookId?.let { add(ScreenStoreKeys.translate(it)) }
    translateBookIds.takeIf { it.isNotEmpty() }?.let { add(ScreenStoreKeys.batchTranslate(it)) }
    reviewJobId?.let { add(ScreenStoreKeys.review(it)) }
}
