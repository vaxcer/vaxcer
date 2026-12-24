package org.vaxcer.data

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import org.vaxcer.core.pagination.PageRequest

/** One page of results, with no count query. */
@Serializable
public data class Slice<out T>(
    val content: List<T>,
    val page: Long,
    val size: Int,
    val hasNext: Boolean,
)

/** Results and totals for the same filter. An empty result has zero pages. */
@Serializable
public data class Page<out T>(
    val content: List<T>,
    val page: Long,
    val size: Int,
    val totalElements: Long,
) {
    init {
        require(size > 0 && page >= 0 && totalElements >= 0) { "Invalid page size, page number or total count" }
    }

    @EncodeDefault
    public val totalPages: Long = countPages()

    @EncodeDefault
    public val hasNext: Boolean = page < totalPages - 1

    init {
        // A decoder can supply the derived fields instead of using their defaults.
        require(totalPages == countPages() && hasNext == (page < totalPages - 1)) { "Inconsistent page totals" }
    }

    private fun countPages(): Long = if (totalElements == 0L) 0 else (totalElements - 1) / size + 1
}

internal fun <T> List<T>.toSlice(request: PageRequest): Slice<T> {
    val hasNext = size > request.size
    return Slice(if (hasNext) take(request.size) else this, request.page, request.size, hasNext)
}
