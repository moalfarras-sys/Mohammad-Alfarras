package com.mo.moplayer

import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingConfig
import androidx.paging.PagingState
import com.mo.moplayer.data.repository.CatalogPagingSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogPagingSourceTest {
    @Test fun nonAlignedRefreshAndPrependKeepEveryTitleExactlyOnce() = runBlocking {
        val titles = (0 until 127).toList()
        val source = CatalogPagingSource { limit, offset -> titles.drop(offset).take(limit) }
        val middle = source.load(LoadParams.Refresh(33, 50, false)) as LoadResult.Page
        val before = source.load(LoadParams.Prepend(requireNotNull(middle.prevKey), 50, false)) as LoadResult.Page
        val end = source.load(LoadParams.Append(requireNotNull(middle.nextKey), 50, false)) as LoadResult.Page
        assertEquals(titles, before.data + middle.data + end.data)
        assertNull(before.prevKey)
        assertNull(end.nextKey)
        val state = PagingState(listOf(middle, end), 40,
            PagingConfig(50, enablePlaceholders = false, initialLoadSize = 50), 0)
        assertEquals(48, source.getRefreshKey(state))
    }

    @Test fun shorterCatalogueRestartsAtZeroAndExactPageHasNoNextKey() = runBlocking {
        val source = CatalogPagingSource { limit, offset -> (1..50).drop(offset).take(limit) }
        val page = source.load(LoadParams.Refresh(200, 50, false)) as LoadResult.Page
        assertEquals((1..50).toList(), page.data)
        assertNull(page.prevKey)
        assertNull(page.nextKey)
    }
}
