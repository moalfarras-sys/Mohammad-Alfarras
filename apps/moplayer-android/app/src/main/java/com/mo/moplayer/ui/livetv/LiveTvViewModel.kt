package com.mo.moplayer.ui.livetv

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mo.moplayer.data.local.entity.CategoryEntity
import com.mo.moplayer.data.local.entity.ChannelEntity
import com.mo.moplayer.data.local.entity.EpgEntity
import com.mo.moplayer.data.repository.IptvRepository
import com.mo.moplayer.util.NetworkErrorHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class LiveTvViewModel @Inject constructor(
    private val repository: IptvRepository,
    private val parentalLockManager: com.mo.moplayer.util.ParentalLockManager,
    private val networkErrorHandler: NetworkErrorHandler,
    private val xmltvEpgRepository: com.mo.moplayer.data.epg.XmltvEpgRepository
) : ViewModel() {

    private val _currentEpg = MutableLiveData<EpgEntity?>()
    val currentEpg: LiveData<EpgEntity?> = _currentEpg

    private val _nextEpg = MutableLiveData<EpgEntity?>()
    val nextEpg: LiveData<EpgEntity?> = _nextEpg

    private val _channelNowEpg = MutableLiveData<Map<String, EpgEntity>>(emptyMap())
    val channelNowEpg: LiveData<Map<String, EpgEntity>> = _channelNowEpg

    private val _favoriteChannelIds = MutableLiveData<Set<String>>(emptySet())
    val favoriteChannelIds: LiveData<Set<String>> = _favoriteChannelIds

    private val _favoritesOnly = MutableLiveData(false)
    val favoritesOnly: LiveData<Boolean> = _favoritesOnly

    private val _searchQuery = MutableLiveData("")
    val searchQuery: LiveData<String> = _searchQuery

    private var serverId: Long = 0

    private val _filteredChannels = MutableLiveData<List<ChannelEntity>>()
    val filteredChannels: LiveData<List<ChannelEntity>> = _filteredChannels

    private val _categories = MutableLiveData<List<CategoryEntity>>()
    val categories: LiveData<List<CategoryEntity>> = _categories

    private val _categoryCounts = MutableLiveData<Map<String?, Int>>(emptyMap())
    val categoryCounts: LiveData<Map<String?, Int>> = _categoryCounts

    private val _currentChannel = MutableLiveData<ChannelEntity?>()
    val currentChannel: LiveData<ChannelEntity?> = _currentChannel

    private val _currentChannelIndex = MutableLiveData(0)
    val currentChannelIndex: LiveData<Int> = _currentChannelIndex

    private val _filteredChannelIndex = MutableLiveData(0)
    val filteredChannelIndex: LiveData<Int> = _filteredChannelIndex

    private val _selectedCategory = MutableLiveData<String?>(null)
    val selectedCategory: LiveData<String?> = _selectedCategory

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _networkError = MutableStateFlow<NetworkErrorHandler.NetworkError?>(null)
    val networkError: StateFlow<NetworkErrorHandler.NetworkError?> = _networkError.asStateFlow()

    private var currentFilteredList = listOf<ChannelEntity>()
    private var loadJob: Job? = null
    private var channelsJob: Job? = null
    private var favoritesJob: Job? = null
    private var inlineEpgJob: Job? = null
    private var epgDebounceJob: Job? = null
    private val epgLastFetchByStream = mutableMapOf<Int, Long>()
    private var openingChannel: ChannelEntity? = null
    private var channelWindowSize = CHANNEL_PAGE_SIZE
    private var channelTotalCount = 0

    /** Channels in the selected category (the list itself loads in windows of 400). */
    private val _categoryChannelTotal = MutableLiveData(0)
    val categoryChannelTotal: LiveData<Int> = _categoryChannelTotal
    private var channelLoadInFlight = false

    companion object {
        private const val EPG_FOCUS_DEBOUNCE_MS = 550L
        private const val EPG_REMOTE_FETCH_COOLDOWN_MS = 30_000L
        private const val CHANNEL_SEARCH_DEBOUNCE_MS = 180L
        private const val CHANNEL_PAGE_SIZE = 400
    }

    init {
        loadData()
    }

    fun clearError() {
        _networkError.value = null
        networkErrorHandler.clearError()
    }

    fun retry() {
        clearError()
        loadData()
    }

    fun loadData() {
        loadJob?.cancel()
        channelsJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                _isLoading.value = true
                _networkError.value = null

                val server = repository.getActiveServerSync()
                if (server != null) {
                    serverId = server.id
                    observeFavorites(server.id)
                    // M3U sources with an XMLTV link fill the guide in the background.
                    if (!server.serverType.equals("xtream", ignoreCase = true)) {
                        xmltvEpgRepository.refreshInBackground(server.id)
                    }
                    try {
                        val (cats, counts) = withContext(Dispatchers.IO) {
                            val filtered = parentalLockManager.filterAdultCategories(
                                repository.getLiveCategories(server.id).first()
                            ) { it.name }
                            val groupedCounts = repository.getChannelCategoryCounts(server.id)
                            val mappedCounts: Map<String?, Int> = filtered.associate { cat ->
                                (cat.categoryId as String?) to (groupedCounts[cat.categoryId] ?: 0)
                            }
                            filtered to mappedCounts
                        }
                        _categoryCounts.value = counts
                        _categories.value = cats
                        Log.d("LiveTvViewModel", "Loaded ${cats.size} categories (grouped counts)")

                        val initialCategoryId = if (openingChannel != null) openingChannel?.categoryId
                            else _selectedCategory.value ?: cats.firstOrNull()?.categoryId
                        _selectedCategory.value = initialCategoryId
                        observeChannelsForCategory(initialCategoryId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("LiveTvViewModel", "Error loading categories: ${e.message}", e)
                        _networkError.value = networkErrorHandler.categorizeError(e)
                        _categories.value = emptyList()
                        _isLoading.value = false
                        clearChannels()
                    }
                } else {
                    Log.w("LiveTvViewModel", "No active server found")
                    serverId = 0
                    _categories.value = emptyList()
                    _isLoading.value = false
                    clearChannels()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("LiveTvViewModel", "Unexpected error in loadData: ${e.message}", e)
                _networkError.value = networkErrorHandler.categorizeError(e)
                _categories.value = emptyList()
                _isLoading.value = false
                clearChannels()
            }
        }
    }

    private fun observeFavorites(serverId: Long) {
        favoritesJob?.cancel()
        favoritesJob = viewModelScope.launch {
            repository.getAllFavorites(serverId).collect { favorites ->
                _favoriteChannelIds.value = favorites
                    .filter { it.contentType.equals("channel", ignoreCase = true) }
                    .map { it.contentId }
                    .toSet()
            }
        }
    }

    fun loadEpgForChannel(channel: ChannelEntity, immediate: Boolean = false) {
        epgDebounceJob?.cancel()
        epgDebounceJob = viewModelScope.launch {
            if (!immediate) delay(EPG_FOCUS_DEBOUNCE_MS)
            fetchChannelEpg(channel, forceRemoteFetch = immediate)
        }
    }

    private suspend fun fetchChannelEpg(channel: ChannelEntity, forceRemoteFetch: Boolean) {
        try {
            val server = repository.getActiveServerSync() ?: return

            withContext(Dispatchers.IO) {
                val streamId = channel.streamId
                val now = System.currentTimeMillis()
                val lastFetchAt = epgLastFetchByStream[streamId] ?: 0L
                val hasCachedEpg = repository.hasEpgData(streamId, server.id)
                val supportsRemoteEpg = server.serverType.equals("xtream", ignoreCase = true) &&
                    server.serverUrl.isNotBlank()

                val shouldFetchRemote =
                    supportsRemoteEpg &&
                        (forceRemoteFetch || (!hasCachedEpg && now - lastFetchAt >= EPG_REMOTE_FETCH_COOLDOWN_MS))

                if (shouldFetchRemote) {
                    try {
                        repository.fetchAndSaveEpg(server, streamId)
                        epgLastFetchByStream[streamId] = now
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("LiveTvViewModel", "Error fetching EPG for channel ${channel.name}: ${e.message}")
                    }
                }

                try {
                    val currentProgram = repository.getCurrentProgram(streamId, server.id)
                    val nextProgram = repository.getNextProgram(streamId, server.id)
                    _currentEpg.postValue(currentProgram)
                    _nextEpg.postValue(nextProgram)
                    if (currentProgram != null) {
                        val updated = _channelNowEpg.value.orEmpty().toMutableMap()
                        updated[channel.channelId] = currentProgram
                        _channelNowEpg.postValue(updated)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("LiveTvViewModel", "Error getting EPG programs: ${e.message}")
                    _currentEpg.postValue(null)
                    _nextEpg.postValue(null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("LiveTvViewModel", "Error loading EPG: ${e.message}", e)
            _currentEpg.value = null
            _nextEpg.value = null
        }
    }

    private fun loadInlineEpgForWindow(channels: List<ChannelEntity>) {
        inlineEpgJob?.cancel()
        if (channels.isEmpty() || serverId == 0L) {
            _channelNowEpg.value = emptyMap()
            return
        }
        inlineEpgJob = viewModelScope.launch {
            val mapped = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val streamIds = channels.map { it.streamId }.filter { it > 0 }.distinct()
                if (streamIds.isEmpty()) return@withContext emptyMap()
                val byStream = repository.getEpgWindowForChannels(serverId, streamIds, now, now + 1_000L)
                buildMap<String, EpgEntity> {
                    channels.forEach { ch ->
                        val programs = byStream[ch.streamId].orEmpty()
                        val airing = programs.firstOrNull { it.startTime <= now && it.endTime > now }
                        if (airing != null) put(ch.channelId, airing)
                    }
                }
            }
            _channelNowEpg.value = mapped
        }
    }

    suspend fun getEpgForChannel(channel: ChannelEntity): Pair<EpgEntity?, EpgEntity?> {
        return try {
            val server = repository.getActiveServerSync() ?: return Pair(null, null)
            val currentProgram = repository.getCurrentProgram(channel.streamId, server.id)
            val nextProgram = repository.getNextProgram(channel.streamId, server.id)
            Pair(currentProgram, nextProgram)
        } catch (_: Exception) {
            Pair(null, null)
        }
    }

    fun selectCategory(categoryId: String?) {
        openingChannel = null
        _selectedCategory.value = categoryId
        observeChannelsForCategory(categoryId, resetWindow = true)
    }

    fun selectChannel(channel: ChannelEntity, immediateEpg: Boolean = true): ChannelEntity {
        val index = currentFilteredList.indexOfFirst { it.channelId == channel.channelId }.coerceAtLeast(0)
        _currentChannelIndex.value = index
        _filteredChannelIndex.value = index
        _currentChannel.value = channel
        loadEpgForChannel(channel, immediate = immediateEpg)
        return channel
    }

    fun adjacentChannel(direction: Int): ChannelEntity? {
        if (currentFilteredList.isEmpty()) return null
        var index = _filteredChannelIndex.value ?: 0
        repeat(currentFilteredList.size) {
            index = Math.floorMod(index + direction, currentFilteredList.size)
            val candidate = currentFilteredList[index]
            if (!isChannelDivider(candidate.name)) return selectChannel(candidate, immediateEpg = false)
        }
        return null
    }

    fun selectChannelByNumber(number: Int): ChannelEntity? {
        val channel = currentFilteredList.find { it.customOrder == number } ?: currentFilteredList.getOrNull(number - 1)
        return channel?.let { selectChannel(it) }
    }

    suspend fun selectChannelById(channelId: String): ChannelEntity? {
        val channel = repository.getChannelById(channelId) ?: return null
        val activeServer = repository.getActiveServerSync() ?: return null
        if (channel.serverId != activeServer.id) return null
        openingChannel = channel
        _selectedCategory.value = channel.categoryId
        if (serverId == channel.serverId) observeChannelsForCategory(channel.categoryId)
        return selectChannel(channel)
    }

    fun searchChannels(query: String) {
        val sameFilter = _searchQuery.value.orEmpty().trim() == query.trim()
        _searchQuery.value = query
        if (!sameFilter && serverId != 0L) {
            observeChannelsForCategory(_selectedCategory.value, showLoading = false, debounceSearch = query.isNotBlank())
        }
    }

    fun toggleFavoritesOnly() {
        setFavoritesOnly(_favoritesOnly.value != true)
    }

    fun setFavoritesOnly(enabled: Boolean) {
        if (_favoritesOnly.value == enabled) return
        _favoritesOnly.value = enabled
        if (serverId != 0L) observeChannelsForCategory(_selectedCategory.value, showLoading = false)
    }

    private fun publishChannels(filtered: List<ChannelEntity>, selectFallback: Boolean) {
        currentFilteredList = filtered
        _filteredChannels.value = filtered

        if (filtered.isEmpty()) {
            if (selectFallback) {
                _currentChannel.value = null
                _currentChannelIndex.value = 0
                _filteredChannelIndex.value = 0
                _currentEpg.postValue(null)
                _nextEpg.postValue(null)
            }
            return
        }

        val currentIndex = filtered.indexOfFirst { it.channelId == _currentChannel.value?.channelId }
        val selectedIndex = if (currentIndex >= 0) currentIndex
            else filtered.indexOfFirst { !isChannelDivider(it.name) }.coerceAtLeast(0)
        _currentChannelIndex.value = selectedIndex
        _filteredChannelIndex.value = selectedIndex
        if (currentIndex < 0 && selectFallback) {
            val first = filtered[selectedIndex]
            _currentChannel.value = first
            loadEpgForChannel(first)
        }
    }

    fun toggleFavorite(channel: ChannelEntity? = _currentChannel.value) {
        val target = channel ?: return
        viewModelScope.launch {
            val server = repository.getActiveServerSync() ?: return@launch
            repository.toggleFavorite(
                serverId = server.id,
                contentId = target.channelId,
                contentType = "channel",
                name = target.name,
                iconUrl = target.streamIcon
            )
        }
    }

    fun loadMoreChannels() {
        if (channelLoadInFlight || channelWindowSize >= channelTotalCount) return
        channelWindowSize = (channelWindowSize + CHANNEL_PAGE_SIZE).coerceAtMost(channelTotalCount)
        observeChannelsForCategory(_selectedCategory.value, resetWindow = false, showLoading = false)
    }

    private fun clearChannels() {
        channelTotalCount = 0
        channelLoadInFlight = false
        _categoryChannelTotal.value = 0
        publishChannels(emptyList(), selectFallback = true)
    }

    private fun observeChannelsForCategory(
        categoryId: String?,
        resetWindow: Boolean = true,
        showLoading: Boolean = true,
        debounceSearch: Boolean = false
    ) {
        if (resetWindow) {
            channelWindowSize = CHANNEL_PAGE_SIZE
            channelTotalCount = 0
        }
        channelsJob?.cancel()
        channelLoadInFlight = true
        val sourceId = serverId
        val category = categoryId?.takeIf { it.isNotBlank() }
        val favoritesOnly = _favoritesOnly.value == true
        val query = _searchQuery.value.orEmpty().trim()
        val isFiltering = favoritesOnly || query.isNotBlank()
        val requestedLimit = channelWindowSize
        channelsJob = viewModelScope.launch {
            try {
                if (showLoading) _isLoading.value = true
                if (debounceSearch) delay(CHANNEL_SEARCH_DEBOUNCE_MS)
                val flow = when {
                    isFiltering -> repository.observeFilteredLiveChannels(sourceId, category, query, favoritesOnly, requestedLimit)
                    category == null -> repository.getAllChannelsLimited(sourceId, requestedLimit)
                    else -> repository.getChannelsByCategoryLimited(sourceId, category, requestedLimit)
                }

                var previousWindow: List<ChannelEntity>? = null
                flow.collectLatest { channels ->
                    if (previousWindow != null) {
                        // Coalesce bursts of Room invalidations from background sync without adding
                        // latency to the initial category load or explicit pagination.
                        delay(350L)
                    }
                    channelTotalCount = when {
                        channels.size < requestedLimit -> channels.size
                        isFiltering -> repository.countFilteredLiveChannels(sourceId, category, query, favoritesOnly)
                        category == null -> repository.getChannelCount(sourceId)
                        else -> repository.getChannelCountByCategory(sourceId, category)
                    }
                    // A direct tune may land past the first window. Keep that row reachable
                    // when returning to the guide until ordinary pagination reaches it.
                    val anchor = openingChannel?.takeIf { target ->
                        !isFiltering && target.serverId == sourceId &&
                            (category == null || target.categoryId == category) &&
                            channels.none { it.channelId == target.channelId }
                    }
                    _isLoading.value = false
                    channelLoadInFlight = false
                    if (_categoryChannelTotal.value != channelTotalCount) _categoryChannelTotal.value = channelTotalCount
                    val window = if (anchor == null) channels else listOf(anchor) + channels
                    if (previousWindow != window) {
                        previousWindow = window
                        publishChannels(window, selectFallback = !isFiltering)
                        loadInlineEpgForWindow(channels)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("LiveTvViewModel", "Error loading category channels: ${e.message}", e)
                _networkError.value = networkErrorHandler.categorizeError(e)
                _isLoading.value = false
                clearChannels()
            }
        }
    }
}
