package com.mo.moplayer.util

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mo.moplayer.ui.common.design.ListPerformanceConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * RecyclerView optimization helper for smooth scrolling and reduced memory usage.
 * Shares ViewPools across the RecyclerViews of one screen to reduce view creation.
 *
 * Pools never outlive their screen. A pooled ViewHolder keeps the callbacks of the adapter that
 * created it and its Activity context, so a reopened screen that reused rows of a closed one sent
 * clicks to the destroyed screen (OK on a channel did nothing after reopening Live TV) and leaked it.
 */
@Singleton
class RecyclerViewOptimizer @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val performanceTier = DevicePerformance.tier(context)
    private fun tierValue(low: Int, medium: Int, high: Int): Int = when (performanceTier) {
        DevicePerformance.Tier.LOW -> low
        DevicePerformance.Tier.MEDIUM -> medium
        DevicePerformance.Tier.HIGH -> high
    }
    
    /** Main thread only: lists are set up and screens destroyed on the main thread. */
    private val poolsByScreen = HashMap<LifecycleOwner, ScreenPools>()

    private inner class ScreenPools {
        // Shared ViewPool for content cards
        val contentCardPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(VIEW_TYPE_CONTENT_CARD, tierValue(8, 16, 24))
            setMaxRecycledViews(VIEW_TYPE_HOME_COMPACT_CARD, tierValue(8, 12, 18))
            setMaxRecycledViews(VIEW_TYPE_CONTENT_CARD_SMALL, tierValue(8, 16, 25))
            setMaxRecycledViews(VIEW_TYPE_CHANNEL, tierValue(10, 20, 32))
            setMaxRecycledViews(VIEW_TYPE_EPISODE, tierValue(5, 8, 10))
            setMaxRecycledViews(VIEW_TYPE_MOVIE, tierValue(6, 12, 20))
            setMaxRecycledViews(VIEW_TYPE_SERIES, tierValue(6, 12, 20))
            setMaxRecycledViews(VIEW_TYPE_MOVIE_WIDE, tierValue(4, 6, 8))
            setMaxRecycledViews(VIEW_TYPE_SERIES_WIDE, tierValue(4, 6, 8))
            setMaxRecycledViews(VIEW_TYPE_EPISODE_TV, tierValue(5, 8, 10))
            setMaxRecycledViews(VIEW_TYPE_SEASON, tierValue(5, 8, 10))
            setMaxRecycledViews(VIEW_TYPE_SEASON_TV, tierValue(5, 8, 10))
        }

        // Shared ViewPool for rows (category lists: Movies/Series)
        val rowPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(VIEW_TYPE_ROW, 5)
        }

        // Dedicated ViewPool for home content rows (ContentRowAdapter only)
        val contentRowPool = RecyclerView.RecycledViewPool().apply {
            setMaxRecycledViews(VIEW_TYPE_ROW, 5)
        }

        fun clear() {
            contentCardPool.clear()
            rowPool.clear()
            contentRowPool.clear()
        }
    }

    /** Pools of the screen showing [recyclerView]; null keeps the list's own private pool. */
    private fun poolsFor(recyclerView: RecyclerView): ScreenPools? {
        val screen = recyclerView.context.lifecycleOwner() ?: return null
        val lifecycle = screen.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) return null
        return poolsByScreen.getOrPut(screen) {
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    poolsByScreen.remove(owner)?.clear()
                }
            })
            ScreenPools()
        }
    }

    private fun Context.lifecycleOwner(): LifecycleOwner? {
        var current: Context? = this
        while (current != null) {
            if (current is LifecycleOwner) return current
            current = (current as? ContextWrapper)?.baseContext
        }
        return null
    }
    
    /**
     * Optimize a horizontal RecyclerView for content rows
     */
    fun optimizeHorizontalList(
        recyclerView: RecyclerView,
        prefetchCount: Int = 5
    ) {
        val config = ListPerformanceConfig.HomeRails
        recyclerView.apply {
            // Share view pool
            poolsFor(this)?.let { setRecycledViewPool(it.contentCardPool) }
            
            // Optimize layout
            setHasFixedSize(true)
            setItemViewCacheSize(tierValue(5, 9, config.itemCacheSize))
            
            // Configure layout manager for prefetching
            (layoutManager as? LinearLayoutManager)?.apply {
                initialPrefetchItemCount = tierValue(2, 4, maxOf(prefetchCount, config.prefetchCount))
                isItemPrefetchEnabled = true
            }
            
            // Disable nested scrolling for better performance in nested layouts
            isNestedScrollingEnabled = false
            
            // TV focus remains smooth without pinning dozens of poster bitmaps on 1 GB boxes.
        }
    }
    
    /**
     * Optimize a vertical RecyclerView for content rows (category lists: Movies/Series).
     * Uses shared row pool; do not use for Home content rows.
     */
    fun optimizeVerticalList(
        recyclerView: RecyclerView,
        prefetchCount: Int = 3,
        shareRecycledViews: Boolean = true
    ) {
        recyclerView.apply {
            if (shareRecycledViews) poolsFor(this)?.let { setRecycledViewPool(it.rowPool) }
            setHasFixedSize(true)
            setItemViewCacheSize(tierValue(3, 4, 5))
            (layoutManager as? LinearLayoutManager)?.apply {
                initialPrefetchItemCount = tierValue(1, 2, prefetchCount)
                isItemPrefetchEnabled = true
            }
        }
    }
    
    /**
     * Optimize the home vertical RecyclerView for content rows (ContentRowAdapter only).
     * Uses a dedicated pool so ViewHolders are not shared with category lists.
     */
    fun optimizeContentRowList(
        recyclerView: RecyclerView,
        prefetchCount: Int = 3
    ) {
        recyclerView.apply {
            poolsFor(this)?.let { setRecycledViewPool(it.contentRowPool) }
            setHasFixedSize(true)
            setItemViewCacheSize(tierValue(3, 4, 5))
            (layoutManager as? LinearLayoutManager)?.apply {
                initialPrefetchItemCount = tierValue(1, 2, prefetchCount)
                isItemPrefetchEnabled = true
            }
        }
    }
    
    /**
     * Optimize for channel grid/list
     */
    fun optimizeChannelList(
        recyclerView: RecyclerView,
        shareRecycledViews: Boolean = true
    ) {
        val config = ListPerformanceConfig.LiveChannels
        recyclerView.apply {
            if (shareRecycledViews) poolsFor(this)?.let { setRecycledViewPool(it.contentCardPool) }
            setHasFixedSize(true)
            setItemViewCacheSize(tierValue(6, 12, 20))
            (layoutManager as? LinearLayoutManager)?.apply {
                initialPrefetchItemCount = tierValue(3, 5, config.prefetchCount)
                isItemPrefetchEnabled = true
            }
        }
    }
    
    /**
     * Add scroll listener for infinite loading optimization
     */
    fun addInfiniteScrollListener(
        recyclerView: RecyclerView,
        threshold: Int = 5,
        onLoadMore: () -> Unit
    ): RecyclerView.OnScrollListener {
        val listener = object : RecyclerView.OnScrollListener() {
            private var isLoading = false
            
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (isLoading || dy <= 0) return
                
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val totalItems = layoutManager.itemCount
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                
                if (lastVisible >= totalItems - threshold) {
                    isLoading = true
                    onLoadMore()
                }
            }
            
            fun setLoadingComplete() {
                isLoading = false
            }
        }
        
        recyclerView.addOnScrollListener(listener)
        return listener
    }
    
    /**
     * Clear pools on low memory
     */
    fun clearPools() {
        poolsByScreen.values.forEach { it.clear() }
    }
    
    private fun Context.isTvDevice(): Boolean {
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager
        return uiModeManager.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }
    
    companion object {
        const val VIEW_TYPE_CONTENT_CARD = 1
        const val VIEW_TYPE_CONTENT_CARD_SMALL = 2
        const val VIEW_TYPE_CHANNEL = 3
        const val VIEW_TYPE_EPISODE = 4
        const val VIEW_TYPE_MOVIE = 5
        const val VIEW_TYPE_SERIES = 6
        const val VIEW_TYPE_EPISODE_TV = 7
        const val VIEW_TYPE_SEASON = 8
        const val VIEW_TYPE_SEASON_TV = 9
        const val VIEW_TYPE_ROW = 10
        const val VIEW_TYPE_HOME_COMPACT_CARD = 11
        const val VIEW_TYPE_MOVIE_WIDE = 12
        const val VIEW_TYPE_SERIES_WIDE = 13
    }
}
