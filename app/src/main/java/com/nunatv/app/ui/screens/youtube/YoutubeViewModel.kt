package com.nunatv.app.ui.screens.youtube

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nunatv.app.data.preferences.AppPreferences
import com.nunatv.app.data.repository.YoutubeContentFilter
import com.nunatv.app.data.repository.YoutubeSearchItem
import com.nunatv.app.data.repository.YoutubeSearchRepository
import com.nunatv.app.data.repository.YoutubeSortOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class YoutubeTabUiState(
    val searchQuery: String = "",
    val activeCategory: String = "FOR_YOU",
    val contentFilter: YoutubeContentFilter = YoutubeContentFilter.ALL,
    val sortOption: YoutubeSortOption = YoutubeSortOption.DEFAULT,
    val activeChannel: ChannelDestination? = null,
    val results: List<YoutubeSearchItem> = emptyList(),
    val shortsList: List<YoutubeSearchItem> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val errorMessage: String? = null,
    val hasLoadedOnce: Boolean = false
)

class YoutubeViewModel(
    private val appContext: Context,
    private val appPreferences: AppPreferences
) : ViewModel() {

    private val _uiState = MutableStateFlow(YoutubeTabUiState())
    val uiState: StateFlow<YoutubeTabUiState> = _uiState.asStateFlow()

    // Pertahankan posisi scroll di mobile maupun TV saat berpindah tab atau kembali dari player
    val gridState: LazyGridState = LazyGridState()
    val mobileListState: LazyListState = LazyListState()

    // Pagination berbasis continuation token Innertube (mode SEARCH / SHORTS)
    private var paginationToken: String? = null
    private var paginationQuery: String = ""
    private var paginationMode: String = ""
    private var loadMoreJob: Job? = null

    private fun resetPagination(mode: String = "", query: String = "", token: String? = null) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        paginationMode = mode
        paginationQuery = query
        paginationToken = token
    }

    fun ensureInitialFeedLoaded() {
        val current = _uiState.value
        if (!current.hasLoadedOnce && current.activeCategory == "FOR_YOU" && !current.isLoading) {
            loadRecommendedFeed(force = false)
        }
    }

    fun showSubscriptions() {
        resetPagination()
        _uiState.update {
            it.copy(
                activeCategory = "SUBSCRIPTIONS",
                searchQuery = "",
                activeChannel = null,
                contentFilter = YoutubeContentFilter.ALL,
                isLoading = false,
                isRefreshing = false,
                isLoadingMore = false,
                canLoadMore = false,
                errorMessage = null
            )
        }
    }

    fun loadRecommendedFeed(force: Boolean = true, asRefresh: Boolean = false) {
        val current = _uiState.value
        if (!force && current.hasLoadedOnce && current.results.isNotEmpty() && current.activeCategory == "FOR_YOU") {
            return
        }
        viewModelScope.launch {
            resetPagination()
            _uiState.update {
                it.copy(
                    activeCategory = "FOR_YOU",
                    searchQuery = "",
                    activeChannel = null,
                    contentFilter = YoutubeContentFilter.ALL,
                    isLoading = !asRefresh && it.results.isEmpty(),
                    isRefreshing = asRefresh,
                    isLoadingMore = false,
                    canLoadMore = false,
                    errorMessage = null
                )
            }
            val lastId = appPreferences.lastWatchedVideoId.first()
            val lastTitle = appPreferences.lastWatchedVideoTitle.first()
            val searches = appPreferences.recentSearchQueries.first()

            val mainDeferred = async {
                YoutubeSearchRepository.getRecommendedFeed(
                    context = appContext,
                    lastVideoId = lastId,
                    lastVideoTitle = lastTitle,
                    recentSearches = searches
                )
            }
            val shortsDeferred = async {
                YoutubeSearchRepository.getShortsFeed(
                    context = appContext,
                    topic = searches.firstOrNull().orEmpty()
                )
            }

            val res = mainDeferred.await()
            val fetchedShorts = shortsDeferred.await().getOrDefault(emptyList())

            res.fold(
                onSuccess = { list ->
                    val inlineShorts = list.filter { it.isShort }
                    val mergedShorts = (inlineShorts + fetchedShorts).distinctBy { it.videoId }
                    val regularVideos = list.filterNot { it.isShort }.ifEmpty { list }
                    _uiState.update {
                        it.copy(
                            results = regularVideos,
                            shortsList = mergedShorts.ifEmpty { it.shortsList },
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            canLoadMore = false,
                            hasLoadedOnce = true,
                            errorMessage = if (regularVideos.isEmpty()) "Belum ada video tersedia." else null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            shortsList = fetchedShorts.ifEmpty { it.shortsList },
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = "Gagal memuat video: ${err.message ?: "Periksa koneksi internet"}"
                        )
                    }
                }
            )
        }
    }

    fun loadShortsFeed(topic: String = "", asRefresh: Boolean = false) {
        viewModelScope.launch {
            resetPagination(mode = "SHORTS", query = topic)
            val existingShorts = _uiState.value.shortsList
            _uiState.update {
                it.copy(
                    activeCategory = "SHORTS",
                    activeChannel = null,
                    contentFilter = YoutubeContentFilter.ALL,
                    isLoading = !asRefresh && existingShorts.isEmpty(),
                    isRefreshing = asRefresh,
                    isLoadingMore = false,
                    canLoadMore = false,
                    errorMessage = null
                )
            }
            val res = YoutubeSearchRepository.getShortsPage(appContext, topic, continuationToken = null)
            res.fold(
                onSuccess = { page ->
                    val list = page.items
                    paginationToken = page.continuationToken
                    _uiState.update {
                        it.copy(
                            results = list,
                            shortsList = list.ifEmpty { it.shortsList },
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            canLoadMore = page.continuationToken != null && list.isNotEmpty(),
                            hasLoadedOnce = true,
                            errorMessage = if (list.isEmpty()) "Belum ada video Shorts ditemukan." else null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            results = existingShorts,
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            canLoadMore = false,
                            errorMessage = if (existingShorts.isEmpty()) {
                                "Gagal memuat Shorts: ${err.message ?: "Periksa koneksi internet"}"
                            } else null
                        )
                    }
                }
            )
        }
    }

    fun refreshActiveTab() {
        val current = _uiState.value
        when {
            current.activeCategory == "FOR_YOU" -> loadRecommendedFeed(force = true, asRefresh = true)
            current.activeCategory == "SHORTS" -> loadShortsFeed(topic = current.searchQuery, asRefresh = true)
            current.activeCategory == "CHANNEL" && current.activeChannel != null -> openChannelPage(current.activeChannel)
            current.activeCategory == "WATCH_HISTORY" -> _uiState.update { it.copy(isRefreshing = false) }
            else -> performSearch(
                query = current.searchQuery.ifBlank { current.activeCategory.removePrefix("HIST:").ifBlank { "Trending Indonesia" } },
                categoryKey = current.activeCategory,
                asRefresh = true
            )
        }
    }

    fun performSearch(
        query: String,
        categoryKey: String = "",
        saveToHistory: Boolean = false,
        asRefresh: Boolean = false
    ) {
        viewModelScope.launch {
            if (saveToHistory && query.isNotBlank()) {
                appPreferences.addSearchHistory(query)
            }
            resetPagination(mode = "SEARCH", query = query)
            _uiState.update {
                it.copy(
                    searchQuery = query,
                    activeCategory = categoryKey,
                    activeChannel = null,
                    isLoading = !asRefresh,
                    isRefreshing = asRefresh,
                    isLoadingMore = false,
                    canLoadMore = false,
                    errorMessage = null
                )
            }
            val res = YoutubeSearchRepository.searchPaged(appContext, query)
            res.fold(
                onSuccess = { page ->
                    val list = page.items
                    paginationToken = page.continuationToken
                    _uiState.update {
                        it.copy(
                            results = list,
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            canLoadMore = page.continuationToken != null && list.isNotEmpty(),
                            hasLoadedOnce = true,
                            errorMessage = if (list.isEmpty()) "Video tidak ditemukan untuk \"$query\"." else null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            canLoadMore = false,
                            errorMessage = "Gagal memuat hasil: ${err.message ?: "Periksa koneksi internet"}"
                        )
                    }
                }
            )
        }
    }

    fun selectWatchHistoryMode() {
        resetPagination()
        _uiState.update {
            it.copy(
                activeCategory = "WATCH_HISTORY",
                searchQuery = "",
                activeChannel = null,
                isLoadingMore = false,
                canLoadMore = false,
                errorMessage = null
            )
        }
    }

    /**
     * Muat halaman pencarian berikutnya dan gabungkan ke hasil saat ini.
     * Dipicu UI saat scroll/fokus mendekati akhir daftar. Hasil basi dari
     * query/token lama dibuang agar tidak tercampur ke hasil yang baru.
     */
    fun loadMoreResults() {
        val state = _uiState.value
        val token = paginationToken ?: return
        if (state.isLoading || state.isLoadingMore || !state.canLoadMore) return
        val capturedMode = paginationMode
        val capturedQuery = paginationQuery
        val capturedToken = token

        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            val res = when (capturedMode) {
                "SHORTS" -> YoutubeSearchRepository.getShortsPage(
                    appContext,
                    capturedQuery,
                    continuationToken = capturedToken
                )
                else -> YoutubeSearchRepository.searchContinuation(capturedQuery, capturedToken)
            }
            res.fold(
                onSuccess = { page ->
                    if (paginationToken != capturedToken) return@fold
                    paginationToken = page.continuationToken
                    _uiState.update { current ->
                        val existingIds = current.results.map { it.videoId }.toSet()
                        val appended = current.results + page.items.filter { it.videoId !in existingIds }
                        val mergedShorts = if (capturedMode == "SHORTS") {
                            val shortIds = current.shortsList.map { it.videoId }.toSet()
                            current.shortsList + page.items.filter { it.videoId !in shortIds }
                        } else {
                            current.shortsList
                        }
                        current.copy(
                            results = appended,
                            shortsList = mergedShorts,
                            isLoadingMore = false,
                            canLoadMore = page.continuationToken != null && page.items.isNotEmpty()
                        )
                    }
                },
                onFailure = {
                    if (paginationToken != capturedToken) return@fold
                    // Hentikan pemicu otomatis agar tidak retry tanpa henti;
                    // pengguna bisa memuat ulang lewat pull-to-refresh / cari ulang.
                    _uiState.update { it.copy(isLoadingMore = false, canLoadMore = false) }
                }
            )
        }
    }

    fun openChannelPage(dest: ChannelDestination) {
        resetPagination()
        _uiState.update {
            it.copy(
                activeCategory = "CHANNEL",
                searchQuery = "",
                contentFilter = YoutubeContentFilter.ALL,
                activeChannel = dest,
                isLoading = true,
                isLoadingMore = false,
                canLoadMore = false,
                errorMessage = null
            )
        }
        viewModelScope.launch {
            var targetId = dest.channelId
            var targetName = dest.channelName
            if ((targetId.isBlank() || !targetId.startsWith("UC")) && dest.sourceVideoId.isNotBlank()) {
                val owner = YoutubeSearchRepository.fetchVideoChannelInfo(dest.sourceVideoId)
                if (owner != null) {
                    if (owner.first.isNotBlank()) targetId = owner.first
                    if (owner.second.isNotBlank()) targetName = owner.second
                }
            }
            val resolvedDest = dest.copy(
                channelId = targetId,
                channelName = targetName.ifBlank { "Channel YouTube" }
            )
            _uiState.update { it.copy(activeChannel = resolvedDest) }

            val res = YoutubeSearchRepository.getChannelData(appContext, targetId, targetName, dest.sourceVideoId)
            res.fold(
                onSuccess = { channelData ->
                    _uiState.update {
                        it.copy(
                            activeChannel = channelData.channel,
                            results = channelData.videos,
                            isLoading = false,
                            hasLoadedOnce = true,
                            errorMessage = if (channelData.videos.isEmpty()) "Belum ada video di channel ini." else null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "Gagal memuat channel: ${err.message ?: "Periksa koneksi internet"}"
                        )
                    }
                }
            )
        }
    }

    fun updateSearchInput(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setContentFilter(filter: YoutubeContentFilter) {
        _uiState.update { it.copy(contentFilter = filter) }
    }

    fun setSortOption(sort: YoutubeSortOption) {
        _uiState.update { it.copy(sortOption = sort) }
    }
}
