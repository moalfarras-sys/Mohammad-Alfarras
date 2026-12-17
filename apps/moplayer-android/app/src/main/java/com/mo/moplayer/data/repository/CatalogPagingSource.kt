package com.mo.moplayer.data.repository

import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import androidx.room.RoomDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Observe once per collection. Switching a category cancels the flow and detaches its observer. */
internal fun <T : Any> catalogPages(
    database: RoomDatabase,
    table: String,
    window: suspend (limit: Int, offset: Int) -> List<T>
): Flow<PagingData<T>> = flow {
    val factory = InvalidatingPagingSourceFactory { CatalogPagingSource(window) }
    val observer = object : InvalidationTracker.Observer(table) {
        override fun onInvalidated(tables: Set<String>) = factory.invalidate()
    }
    val config = PagingConfig(pageSize = 50, prefetchDistance = 15, enablePlaceholders = false, initialLoadSize = 50)
    try {
        withContext(Dispatchers.IO) { database.invalidationTracker.addObserver(observer) }
        emitAll(Pager(config, pagingSourceFactory = factory).flow)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { database.invalidationTracker.removeObserver(observer) }
    }
}

/**
 * A title grid does not display placeholders. Fetch one lookahead row instead of asking
 * SQLite to count a sorted subquery containing every synopsis before showing the first card.
 * The DAO reads the numbered range first, then legacy unordered titles in the same statement.
 */
internal class CatalogPagingSource<T : Any>(
    private val window: suspend (limit: Int, offset: Int) -> List<T>
) : PagingSource<Int, T>() {
    override fun getRefreshKey(state: PagingState<Int, T>): Int? {
        val anchor = state.anchorPosition ?: return null
        val firstOffset = state.pages.firstOrNull()?.prevKey ?: 0
        return (firstOffset + anchor - state.config.initialLoadSize / 2).coerceAtLeast(0)
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> = withContext(Dispatchers.IO) {
        try {
            val key = params.key ?: 0
            val prepend = params is LoadParams.Prepend
            val start = if (prepend) (key - params.loadSize).coerceAtLeast(0) else key
            val size = if (prepend) key - start else params.loadSize
            val items = window(size + 1, start)
            if (invalid) return@withContext LoadResult.Invalid()
            if (items.isEmpty() && start > 0 && params is LoadParams.Refresh) {
                // A catalogue refresh can shrink the list past the previous scroll position.
                val first = window(size + 1, 0)
                if (invalid) return@withContext LoadResult.Invalid()
                return@withContext page(first, 0, size)
            }
            page(items, start, size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    private fun page(rows: List<T>, start: Int, size: Int) = LoadResult.Page(
        data = rows.take(size),
        prevKey = start.takeIf { it > 0 },
        nextKey = if (rows.size > size) start + size else null
    )
}
