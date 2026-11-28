package com.tvbox.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tvbox.app.data.AppSettingsRepository
import com.tvbox.app.data.BilibiliLoginStatus
import com.tvbox.app.data.DefaultShortVideoRepository
import com.tvbox.app.data.ShortVideoComment
import com.tvbox.app.data.ShortVideoItem
import com.tvbox.app.data.ShortVideoPlay
import com.tvbox.app.data.ShortVideoRepository
import com.tvbox.app.data.XhsLoginStatus
import com.tvbox.app.BuildConfig
import com.tvbox.app.data.AiConfigServer
import com.tvbox.app.data.AiPromptsConfigServer
import com.tvbox.app.data.AiRequestConfig
import com.tvbox.app.data.AiRecommendationRepository
import com.tvbox.app.data.AppUpdateRepository
import com.tvbox.app.data.DefaultAiRecommendationRepository
import com.tvbox.app.data.DefaultMovieRepository
import com.tvbox.app.data.DefaultLiveRepository
import com.tvbox.app.data.DefaultDoubanHotRepository
import com.tvbox.app.data.DoubanHotRepository
import com.tvbox.app.data.HistoryRepository
import com.tvbox.app.data.InMemoryLiveLineMemoryRepository
import com.tvbox.app.data.LiveLineMemoryRepository
import com.tvbox.app.data.LiveRepository
import com.tvbox.app.data.MovieRepository
import com.tvbox.app.data.PlaybackHealthRepository
import com.tvbox.app.data.DefaultPlatformLiveRepository
import com.tvbox.app.data.PlatformLiveRepository
import com.tvbox.app.data.PlatformLiveFavoritesRepository
import com.tvbox.app.data.VideoApiConfigServer
import com.tvbox.app.data.PhoneSearchServer
import com.tvbox.app.domain.AiRecommendationItem
import com.tvbox.app.domain.AppSettings
import com.tvbox.app.domain.introSkipKey
import com.tvbox.app.domain.withIntroSkipOverride
import com.tvbox.app.domain.DeviceMode
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.AppUpdate
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.CustomVideoApiLine
import com.tvbox.app.domain.DoubanHotItem
import com.tvbox.app.domain.LiveChannel
import com.tvbox.app.domain.parseAiQuickPrompts
import com.tvbox.app.domain.lineMemoryKey
import com.tvbox.app.domain.nextLiveLineAfterFailure
import com.tvbox.app.domain.preferredLiveLineIndex
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PlaybackAgent
import com.tvbox.app.domain.PlaybackAgentDecision
import com.tvbox.app.domain.PlaybackHealthSnapshot
import com.tvbox.app.domain.PlaybackIssueType
import com.tvbox.app.domain.PlatformLiveCategory
import com.tvbox.app.domain.PlatformLiveParentCategory
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.ResolvedPlatformLiveStream
import com.tvbox.app.domain.WatchHistoryItem
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.domain.TvFontScale
import com.tvbox.app.domain.findBestTitleMatchIndex
import com.tvbox.app.domain.playbackHealthKey
import com.tvbox.app.domain.toApiLines
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TvScreen {
    Home,
    History,
    Search,
    Detail,
    Player,
    Live,
    PlatformLive,
    ShortVideo,
    Settings,
    AiRecommend,
}

enum class HomeFeedMode {
    DoubanHot,
    Catalog,
}

enum class PlatformLiveDestination {
    Sites,
    Favorites,
    ParentCategories,
    Categories,
    Rooms,
    Player,
}

data class AiRecommendationUiItem(
    val recommendation: AiRecommendationItem,
)

data class TvBoxUiState(
    val screen: TvScreen = TvScreen.Home,
    val apiLines: List<ApiLine> = emptyList(),
    val selectedApiLineId: String = "",
    val categories: List<Category> = emptyList(),
    val homeFeedMode: HomeFeedMode = HomeFeedMode.DoubanHot,
    val selectedParentCategoryId: Int? = null,
    val selectedCategoryId: Int? = null,
    val movies: List<Movie> = emptyList(),
    val doubanHotMovies: List<DoubanHotItem> = emptyList(),
    val doubanHotFallbackActive: Boolean = false,
    val homeNotice: String? = null,
    val resolvingDoubanHotId: String? = null,
    val page: Int = 1,
    val pageCount: Int = 1,
    val total: Int = 0,
    val homeLoading: Boolean = false,
    val loadingMore: Boolean = false,
    val homeError: String? = null,
    val historyItems: List<WatchHistoryItem> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<Movie> = emptyList(),
    val searchLoading: Boolean = false,
    val searchError: String? = null,
    val searchCompletedSources: Int = 0,
    val searchTotalSources: Int = 0,
    val detailMovie: Movie? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val detailCompletedSources: Int = 0,
    val detailTotalSources: Int = 0,
    val detailReturnScreen: TvScreen = TvScreen.Home,
    val selectedSourceIndex: Int = 0,
    val selectedEpisodeIndex: Int = 0,
    val playerSourceIndex: Int = 0,
    val playerEpisodeIndex: Int = 0,
    val playerStartPositionMs: Long = 0L,
    val playerCanSkipIntro: Boolean = false,
    val phoneSearchDialogVisible: Boolean = false,
    val phoneSearchUrl: String? = null,
    val phoneSearchError: String? = null,
    val phoneSearchCompletedNonce: Int = 0,
    val playerSpeed: Float = 1f,
    val playerPlayWhenReady: Boolean = true,
    val liveChannels: List<LiveChannel> = emptyList(),
    val liveChannelIndex: Int = 0,
    val liveLineIndex: Int = 0,
    /** 本轮自动换线的起点：失败后从这里往后绕一圈，回到起点就停。 */
    val liveLineStartIndex: Int = 0,
    val liveLoading: Boolean = false,
    val liveError: String? = null,
    val platformLiveDestination: PlatformLiveDestination = PlatformLiveDestination.Sites,
    val platformLiveSites: List<PlatformLiveSite> = emptyList(),
    val platformLiveFavorites: List<PlatformLiveRoom> = emptyList(),
    val platformLiveFavoriteError: String? = null,
    val platformLivePlayerReturnDestination: PlatformLiveDestination = PlatformLiveDestination.Rooms,
    val platformLiveSelectedSite: PlatformLiveSite? = null,
    val platformLiveParentCategories: List<PlatformLiveParentCategory> = emptyList(),
    val platformLiveSelectedParentCategory: PlatformLiveParentCategory? = null,
    val platformLiveCategories: List<PlatformLiveCategory> = emptyList(),
    val platformLiveSelectedCategory: PlatformLiveCategory? = null,
    val platformLiveRooms: List<PlatformLiveRoom> = emptyList(),
    val platformLiveRoomIndex: Int = 0,
    val platformLiveRoomPage: Int = 1,
    val platformLiveRoomPageCount: Int = 1,
    val platformLiveLoading: Boolean = false,
    val platformLiveLoadingMore: Boolean = false,
    val platformLiveResolving: Boolean = false,
    val platformLiveError: String? = null,
    val platformLiveStream: ResolvedPlatformLiveStream? = null,
    // B站扫码登录（登录后解析服务能拿到原画）
    val bilibiliLogin: BilibiliLoginStatus? = null, // null：还没查到
    val bilibiliLoginStatusError: String? = null,
    val bilibiliLoginDialogVisible: Boolean = false,
    val bilibiliLoginQrUrl: String? = null,
    val bilibiliLoginMessage: String = "",
    val bilibiliLoginSwitching: Boolean = false, // 已登录时扫码换号：扫码成功才替换，关掉弹框保持原账号
    // 短视频：先选来源（小红书 / 抖音），目前只实现了小红书
    val shortVideoSourceSelected: Boolean = false,
    val xhsLogin: XhsLoginStatus? = null, // null：还没查到
    val xhsLoginError: String? = null,
    val xhsLoginDialogVisible: Boolean = false,
    val xhsLoginQrUrl: String? = null,
    val xhsLoginMessage: String = "",
    val xhsLoginSwitching: Boolean = false, // 已登录状态下扫码换号：扫码成功才替换，关掉弹框保持原账号
    val shortVideos: List<ShortVideoItem> = emptyList(),
    val shortVideoIndex: Int = 0,
    val shortVideoCursor: String = "",
    val shortVideoLoading: Boolean = false,
    val shortVideoError: String? = null,
    val shortVideoPlay: ShortVideoPlay? = null, // 当前这条的播放地址
    // 右侧评论区（蓝键打开，返回键关闭）
    val shortVideoCommentsVisible: Boolean = false,
    val shortVideoComments: List<ShortVideoComment> = emptyList(),
    val shortVideoCommentsCursor: String = "",
    val shortVideoCommentsHasMore: Boolean = false,
    val shortVideoCommentsLoading: Boolean = false,
    val shortVideoCommentsError: String? = null,
    val availableUpdate: AppUpdate? = null,
    val updateDialogVisible: Boolean = false,
    val updateChecking: Boolean = false,
    val updateDownloading: Boolean = false,
    val updateDownloadProgress: Int? = null,
    val updateDownloadedApkPath: String? = null,
    val updateAutoInstallPath: String? = null,
    val updateAwaitingInstallPermission: Boolean = false,
    val updateExporting: Boolean = false,
    val updateExportMessage: String? = null,
    val updateError: String? = null,
    val appSettings: AppSettings = AppSettings(),
    val playbackHealth: PlaybackHealthSnapshot = PlaybackHealthSnapshot(),
    val aiQuery: String = "",
    val aiTitle: String = "推荐",
    val aiResults: List<AiRecommendationUiItem> = emptyList(),
    val aiLoading: Boolean = false,
    val aiVoiceListening: Boolean = false,
    val aiError: String? = null,
    val aiResolvingKeyword: String? = null,
    val aiConfigDialogVisible: Boolean = false,
    val aiConfigServerUrl: String? = null,
    val aiConfigServerError: String? = null,
    val aiConfigSavedMessage: String? = null,
    val aiPromptsDialogVisible: Boolean = false,
    val aiPromptsServerUrl: String? = null,
    val aiPromptsServerError: String? = null,
    val aiPromptsSavedMessage: String? = null,
    val videoApiConfigDialogVisible: Boolean = false,
    val videoApiConfigServerUrl: String? = null,
    val videoApiConfigServerError: String? = null,
    val videoApiConfigSavedMessage: String? = null,
) {
    val canLoadMore: Boolean
        get() = page < pageCount && !homeLoading && !loadingMore

    val isShowingDoubanHot: Boolean
        get() = homeFeedMode == HomeFeedMode.DoubanHot && !doubanHotFallbackActive

    val homeItemCount: Int
        get() = if (isShowingDoubanHot) doubanHotMovies.size else movies.size

    val selectedApiLine: ApiLine?
        get() = apiLines.firstOrNull { it.id == selectedApiLineId }
}

class TvBoxViewModel(
    private val repository: MovieRepository = DefaultMovieRepository(),
    private val doubanHotRepository: DoubanHotRepository = DefaultDoubanHotRepository(),
    private val liveRepository: LiveRepository = DefaultLiveRepository(),
    private val platformLiveRepository: PlatformLiveRepository = DefaultPlatformLiveRepository(),
    private val aiRecommendationRepository: AiRecommendationRepository = DefaultAiRecommendationRepository(BuildConfig.AI_API_KEY),
    private val appUpdateRepository: AppUpdateRepository = DefaultAppUpdateRepositoryPlaceholder(),
    private val appSettingsRepository: AppSettingsRepository = DefaultAppSettingsRepositoryPlaceholder(),
    private val playbackHealthRepository: PlaybackHealthRepository = DefaultPlaybackHealthRepositoryPlaceholder(),
    private val historyRepository: HistoryRepository,
    private val platformLiveFavoritesRepository: PlatformLiveFavoritesRepository,
    private val liveLineMemoryRepository: LiveLineMemoryRepository = InMemoryLiveLineMemoryRepository(),
) : ViewModel() {
    private val _state = MutableStateFlow(TvBoxUiState())
    val state: StateFlow<TvBoxUiState> = _state.asStateFlow()

    private var homeJob: Job? = null
    private var doubanHotResolveJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var historyResumeJob: Job? = null
    private var liveJob: Job? = null
    private var platformLiveJob: Job? = null
    private var platformLiveResolveJob: Job? = null
    private var platformLiveRecoveryCount = 0
    private var platformLiveRecoveryInProgress = false
    private val platformLiveFavoritesMutex = Mutex()
    private var bilibiliLoginJob: Job? = null
    private val shortVideoRepository: ShortVideoRepository = DefaultShortVideoRepository()
    private var xhsLoginJob: Job? = null
    private var shortVideoFeedJob: Job? = null
    private var shortVideoPlayJob: Job? = null
    private var shortVideoCommentsJob: Job? = null
    private val shortVideoPlayCache = mutableMapOf<String, ShortVideoPlay>() // 笔记 id → 播放地址（预取下一条）
    private val historyWriteMutex = Mutex()
    private var aiJob: Job? = null
    private var updateJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var updateInstallStateJob: Job? = null
    private var settingsWriteJob: Job? = null
    private var aiConfigServer: AiConfigServer? = null
    private var aiPromptsServer: AiPromptsConfigServer? = null
    private var videoApiConfigServer: VideoApiConfigServer? = null
    private var phoneSearchServer: PhoneSearchServer? = null
    private var phoneSearchStartJob: Job? = null
    private var phoneSearchGeneration = 0L
    private val playbackAgent = PlaybackAgent()

    init {
        restorePendingUpdateDownload()
        val defaultApiLineId = repository.apiLines.firstOrNull()?.id.orEmpty()
        _state.update {
            it.copy(
                apiLines = repository.apiLines,
                selectedApiLineId = defaultApiLineId,
            )
        }
        loadPlatformLiveFavorites()
        viewModelScope.launch {
            val settings = runCatching { appSettingsRepository.getSettings() }
                .getOrDefault(AppSettings())
            repository.updateCustomApiLines(settings.customVideoApiLines.toApiLines())
            val availableApiLines = repository.apiLines
            val selectedApiLineId = settings.homeApiLineId
                .takeIf { apiLineId -> availableApiLines.any { it.id == apiLineId } }
                ?: defaultApiLineId
            val normalizedSettings = settings.copy(homeApiLineId = selectedApiLineId)
            val playbackHealth = runCatching { playbackHealthRepository.getSnapshot() }
                .getOrDefault(PlaybackHealthSnapshot())
            _state.update {
                it.copy(
                    apiLines = availableApiLines,
                    selectedApiLineId = selectedApiLineId,
                    appSettings = normalizedSettings,
                    playbackHealth = playbackHealth,
                )
            }
            loadHistory()
            refreshHome()
            if (normalizedSettings.checkUpdatesOnStartup && BuildConfig.UPDATE_MANIFEST_URL.isNotBlank()) {
                checkForAppUpdate()
            }
        }
    }

    fun refreshHome(forceRefresh: Boolean = false) {
        loadCategoriesOnly()
        _state.update { state ->
            if (state.homeFeedMode == HomeFeedMode.DoubanHot) {
                state.copy(doubanHotFallbackActive = false, homeNotice = null)
            } else {
                state
            }
        }
        loadHomePage(reset = true, forceRefresh = forceRefresh)
    }

    fun selectDoubanHot() {
        val current = _state.value
        if (current.isShowingDoubanHot && current.doubanHotMovies.isNotEmpty()) return
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.DoubanHot,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                movies = emptyList(),
                doubanHotMovies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectParentCategory(parentCategoryId: Int) {
        val current = _state.value
        if (current.selectedParentCategoryId == parentCategoryId && current.selectedCategoryId == null) return
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.Catalog,
                selectedParentCategoryId = parentCategoryId,
                selectedCategoryId = null,
                movies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectChildCategory(categoryId: Int) {
        val current = _state.value
        if (current.selectedCategoryId == categoryId) return
        val parentCategoryId = current.categories
            .firstOrNull { it.id == categoryId }
            ?.parentId
            ?.takeIf { it > 0 }
            ?: current.selectedParentCategoryId
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.Catalog,
                selectedParentCategoryId = parentCategoryId,
                selectedCategoryId = categoryId,
                movies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectApiLine(apiLineId: String) {
        updateHomeApiLine(apiLineId)
    }

    fun updateHomeApiLine(apiLineId: String) {
        if (_state.value.apiLines.none { it.id == apiLineId }) return
        if (_state.value.selectedApiLineId == apiLineId) return
        val settings = _state.value.appSettings.copy(homeApiLineId = apiLineId)
        saveSettings(settings)
        _state.update {
            it.copy(
                appSettings = settings,
                selectedApiLineId = apiLineId,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                categories = emptyList(),
                movies = emptyList(),
                doubanHotMovies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
                homeError = null,
            )
        }
        refreshHome()
    }

    fun loadNextPage() {
        val current = _state.value
        if (!current.canLoadMore) return
        loadHomePage(reset = false, forceRefresh = current.homeNotice != null)
    }

    fun openHome() {
        _state.update {
            it.copy(
                screen = TvScreen.Home,
                detailReturnScreen = TvScreen.Home,
                platformLiveDestination = PlatformLiveDestination.Sites,
                platformLiveStream = null,
            )
        }
    }

    fun openSearch() {
        _state.update { it.copy(screen = TvScreen.Search, searchError = null) }
    }

    fun openAiRecommend() {
        _state.update { it.copy(screen = TvScreen.AiRecommend, aiVoiceListening = false, aiError = null) }
    }

    fun openLive() {
        _state.update { it.copy(screen = TvScreen.Live, liveError = null) }
        if (_state.value.liveChannels.isEmpty()) {
            loadLiveChannels()
        }
    }

    fun openPlatformLive() {
        refreshBilibiliLoginStatus() // 直播首页的“账号管理”要显示 B站 Cookie 是否有效
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.Sites,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        if (BuildConfig.PLATFORM_LIVE_SERVICE_URL.isBlank()) {
            _state.update {
                it.copy(platformLiveError = "测试服务未配置，请使用 TVBOX_PLATFORM_LIVE_SERVICE_URL 构建 APK")
            }
        } else if (_state.value.platformLiveSites.isEmpty()) {
            loadPlatformLiveSites()
        }
    }

    /** 进入短视频的来源选择页（小红书 / 抖音）。 */
    fun openShortVideo() {
        _state.update { it.copy(screen = TvScreen.ShortVideo, shortVideoSourceSelected = false, shortVideoError = null) }
        refreshXhsLoginStatus() // 平台选择页显示当前登录的账号
    }

    fun openXhsShortVideo() {
        _state.update { it.copy(shortVideoSourceSelected = true, shortVideoError = null) }
        refreshXhsLoginStatus(loadFeedIfLoggedIn = true)
    }

    private fun refreshXhsLoginStatus(loadFeedIfLoggedIn: Boolean = false) {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        _state.update { it.copy(xhsLoginError = null) }
        viewModelScope.launch {
            runCatching { shortVideoRepository.loginStatus(serviceUrl) }
                .onSuccess { status ->
                    _state.update { it.copy(xhsLogin = status) }
                    if (loadFeedIfLoggedIn && status.loggedIn && _state.value.shortVideos.isEmpty()) loadMoreShortVideos()
                }
                .onFailure { error -> _state.update { it.copy(xhsLoginError = error.userMessage()) } }
        }
    }

    fun loadMoreShortVideos() {
        if (shortVideoFeedJob?.isActive == true) return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        _state.update { it.copy(shortVideoLoading = true, shortVideoError = null) }
        shortVideoFeedJob = viewModelScope.launch {
            runCatching { shortVideoRepository.feed(serviceUrl, _state.value.shortVideoCursor) }
                .onSuccess { page ->
                    val wasEmpty = _state.value.shortVideos.isEmpty()
                    _state.update { state ->
                        state.copy(
                            shortVideos = (state.shortVideos + page.items).distinctBy { it.id },
                            shortVideoCursor = page.cursor,
                            shortVideoLoading = false,
                            shortVideoError = if (state.shortVideos.isEmpty() && page.items.isEmpty()) "推荐里暂时没有视频，稍后再试" else null,
                        )
                    }
                    if (wasEmpty) resolveCurrentShortVideo()
                }
                .onFailure { error ->
                    _state.update { it.copy(shortVideoLoading = false, shortVideoError = error.userMessage()) }
                }
        }
    }

    /** 上下键切换；快到列表末尾时预加载下一页。 */
    fun switchShortVideo(delta: Int) {
        val state = _state.value
        if (state.shortVideos.isEmpty()) return
        val next = (state.shortVideoIndex + delta).coerceIn(0, state.shortVideos.lastIndex)
        if (next == state.shortVideoIndex) {
            if (delta > 0) loadMoreShortVideos()
            return
        }
        shortVideoCommentsJob?.cancel()
        _state.update {
            it.copy(
                shortVideoIndex = next, shortVideoPlay = null, shortVideoError = null,
                shortVideoCommentsVisible = false, shortVideoComments = emptyList(), shortVideoCommentsLoading = false,
            )
        }
        if (next >= state.shortVideos.size - 3) loadMoreShortVideos()
        resolveCurrentShortVideo()
    }

    /** 播放失败（地址过期等）：丢掉缓存重新解析一次，还不行就跳到下一条。 */
    fun onShortVideoPlaybackError() {
        val item = _state.value.shortVideos.getOrNull(_state.value.shortVideoIndex) ?: return
        if (shortVideoPlayCache.remove(item.id) != null) {
            resolveCurrentShortVideo()
        } else {
            switchShortVideo(1)
        }
    }

    private fun resolveCurrentShortVideo() {
        val state = _state.value
        val item = state.shortVideos.getOrNull(state.shortVideoIndex) ?: return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        shortVideoPlayJob?.cancel()
        shortVideoPlayCache[item.id]?.let { cached ->
            _state.update { it.copy(shortVideoPlay = cached) }
            prefetchShortVideo(state.shortVideoIndex + 1)
            return
        }
        shortVideoPlayJob = viewModelScope.launch {
            runCatching { shortVideoRepository.play(serviceUrl, item) }
                .onSuccess { play ->
                    shortVideoPlayCache[item.id] = play
                    if (_state.value.shortVideos.getOrNull(_state.value.shortVideoIndex)?.id == item.id) {
                        _state.update { it.copy(shortVideoPlay = play, shortVideoError = null) }
                    }
                    prefetchShortVideo(_state.value.shortVideoIndex + 1)
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.update { it.copy(shortVideoError = "${error.userMessage()}，按下键看下一条") }
                }
        }
    }

    private fun prefetchShortVideo(index: Int) {
        val item = _state.value.shortVideos.getOrNull(index) ?: return
        if (item.id in shortVideoPlayCache) return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        viewModelScope.launch {
            runCatching { shortVideoRepository.play(serviceUrl, item) }
                .onSuccess { shortVideoPlayCache[item.id] = it }
        }
    }

    /** 蓝键：打开 / 关闭右侧评论区。 */
    fun toggleShortVideoComments() {
        if (_state.value.shortVideoCommentsVisible) {
            closeShortVideoComments()
            return
        }
        _state.update {
            it.copy(
                shortVideoCommentsVisible = true, shortVideoComments = emptyList(), shortVideoCommentsCursor = "",
                shortVideoCommentsHasMore = false, shortVideoCommentsError = null,
            )
        }
        loadMoreShortVideoComments()
    }

    fun closeShortVideoComments() {
        shortVideoCommentsJob?.cancel()
        _state.update { it.copy(shortVideoCommentsVisible = false, shortVideoCommentsLoading = false) }
    }

    fun loadMoreShortVideoComments() {
        val state = _state.value
        val item = state.shortVideos.getOrNull(state.shortVideoIndex) ?: return
        if (shortVideoCommentsJob?.isActive == true) return
        if (state.shortVideoComments.isNotEmpty() && !state.shortVideoCommentsHasMore) return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        _state.update { it.copy(shortVideoCommentsLoading = true, shortVideoCommentsError = null) }
        shortVideoCommentsJob = viewModelScope.launch {
            runCatching { shortVideoRepository.comments(serviceUrl, item, state.shortVideoCommentsCursor) }
                .onSuccess { page ->
                    _state.update {
                        if (it.shortVideos.getOrNull(it.shortVideoIndex)?.id != item.id) it else it.copy(
                            shortVideoComments = (it.shortVideoComments + page.comments).distinctBy { c -> c.id },
                            shortVideoCommentsCursor = page.cursor,
                            shortVideoCommentsHasMore = page.hasMore,
                            shortVideoCommentsLoading = false,
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.update { it.copy(shortVideoCommentsLoading = false, shortVideoCommentsError = error.userMessage()) }
                }
        }
    }

    /** 红键 / 长按确认：点赞或取消；先改界面，失败再改回来。 */
    fun toggleShortVideoLike() = toggleShortVideoInteract(collect = false)

    /** 黄键：收藏或取消。 */
    fun toggleShortVideoCollect() = toggleShortVideoInteract(collect = true)

    private fun toggleShortVideoInteract(collect: Boolean) {
        val state = _state.value
        val item = state.shortVideos.getOrNull(state.shortVideoIndex) ?: return
        val play = state.shortVideoPlay ?: return
        val on = if (collect) !play.collected else !play.liked
        val updated = if (collect) {
            play.copy(collected = on, collectedCount = adjustCount(play.collectedCount, if (on) 1 else -1))
        } else {
            play.copy(liked = on, likedCount = adjustCount(play.likedCount, if (on) 1 else -1))
        }
        shortVideoPlayCache[item.id] = updated
        _state.update { it.copy(shortVideoPlay = updated) }
        val action = when {
            collect && on -> "collect"
            collect -> "uncollect"
            on -> "like"
            else -> "unlike"
        }
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        viewModelScope.launch {
            runCatching { shortVideoRepository.interact(serviceUrl, item.id, action) }
                .onFailure { error ->
                    shortVideoPlayCache[item.id] = play
                    _state.update {
                        if (it.shortVideos.getOrNull(it.shortVideoIndex)?.id != item.id) it
                        else it.copy(shortVideoPlay = play, shortVideoError = error.userMessage())
                    }
                }
        }
    }

    fun openXhsLoginDialog() = openXhsLoginDialog(switching = false)

    /** 切换账号：不先退出，直接扫新账号的码；扫码成功服务端才用新账号覆盖，关掉弹框原账号不变。 */
    fun switchXhsAccount() = openXhsLoginDialog(switching = true)

    private fun openXhsLoginDialog(switching: Boolean) {
        xhsLoginJob?.cancel()
        val showAccountOnly = _state.value.xhsLogin?.loggedIn == true && !switching
        _state.update {
            it.copy(
                xhsLoginDialogVisible = true, xhsLoginSwitching = switching, xhsLoginQrUrl = null,
                xhsLoginMessage = if (showAccountOnly) "" else "正在获取二维码…",
            )
        }
        if (showAccountOnly) return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        xhsLoginJob = viewModelScope.launch {
            try {
                repeat(BILIBILI_QR_MAX_ROUNDS) {
                    val qrcode = shortVideoRepository.loginQrcode(serviceUrl)
                    _state.update { it.copy(xhsLoginQrUrl = qrcode.url, xhsLoginMessage = "请用小红书 App 扫码，并在手机上确认登录") }
                    while (true) {
                        delay(BILIBILI_POLL_INTERVAL_MS)
                        val poll = runCatching { shortVideoRepository.loginPoll(serviceUrl, qrcode.qrcodeKey) }
                            .getOrNull() ?: continue
                        when (poll.state) {
                            "success" -> {
                                // 换了账号：旧账号的推荐和播放缓存都作废
                                shortVideoPlayCache.clear()
                                _state.update {
                                    it.copy(
                                        xhsLoginQrUrl = null, xhsLoginMessage = poll.message,
                                        shortVideos = emptyList(), shortVideoIndex = 0, shortVideoCursor = "", shortVideoPlay = null,
                                    )
                                }
                                delay(1200)
                                _state.update { it.copy(xhsLoginDialogVisible = false, xhsLoginSwitching = false) }
                                refreshXhsLoginStatus(loadFeedIfLoggedIn = true)
                                return@launch
                            }
                            "expired" -> break
                            "error" -> {
                                _state.update { it.copy(xhsLoginMessage = poll.message) }
                                return@launch
                            }
                            else -> _state.update { it.copy(xhsLoginMessage = poll.message) }
                        }
                    }
                }
                _state.update { it.copy(xhsLoginQrUrl = null, xhsLoginMessage = "二维码已过期，请重新打开") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update { it.copy(xhsLoginMessage = error.userMessage()) }
            }
        }
    }

    fun closeXhsLoginDialog() {
        xhsLoginJob?.cancel()
        _state.update { it.copy(xhsLoginDialogVisible = false, xhsLoginSwitching = false, xhsLoginQrUrl = null) }
    }

    fun logoutXhs() {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        viewModelScope.launch {
            runCatching { shortVideoRepository.logout(serviceUrl) }
            shortVideoPlayCache.clear()
            _state.update {
                it.copy(
                    xhsLogin = XhsLoginStatus(), xhsLoginDialogVisible = false,
                    shortVideos = emptyList(), shortVideoIndex = 0, shortVideoCursor = "", shortVideoPlay = null,
                )
            }
        }
    }

    fun openSettings() {
        _state.update { it.copy(screen = TvScreen.Settings, updateError = null) }
        refreshPlaybackHealth()
    }

    fun refreshLive() {
        loadLiveChannels()
    }

    fun refreshPlatformLive() {
        when (_state.value.platformLiveDestination) {
            PlatformLiveDestination.Sites -> loadPlatformLiveSites()
            PlatformLiveDestination.Favorites -> loadPlatformLiveFavorites()
            PlatformLiveDestination.ParentCategories -> _state.value.platformLiveSelectedSite?.let(::loadPlatformLiveCategories)
            PlatformLiveDestination.Categories -> _state.value.platformLiveSelectedSite?.let(::loadPlatformLiveCategories)
            PlatformLiveDestination.Rooms -> _state.value.platformLiveSelectedCategory?.let {
                loadPlatformLiveRooms(it, reset = true)
            }
            PlatformLiveDestination.Player -> resolvePlatformLiveRoom(forceRefresh = true)
        }
    }

    fun checkForAppUpdate(showError: Boolean = false) {
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            _state.update { it.copy(updateChecking = true, updateError = null) }
            runCatching { appUpdateRepository.checkForUpdate(BuildConfig.VERSION_CODE.toLong()) }
                .onSuccess { update ->
                    _state.update {
                        if (update == null) {
                            it.copy(updateChecking = false)
                        } else if (it.updateDownloading || it.updateDownloadedApkPath != null) {
                            it.copy(updateChecking = false)
                        } else {
                            it.copy(
                                availableUpdate = update,
                                updateDialogVisible = true,
                                updateChecking = false,
                                updateDownloading = false,
                                updateDownloadProgress = null,
                                updateDownloadedApkPath = null,
                                updateError = null,
                            )
                        }
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            updateChecking = false,
                            updateDialogVisible = showError && it.availableUpdate != null,
                            updateError = if (showError) error.userMessage() else null,
                        )
                    }
                }
        }
    }

    fun dismissUpdateDialog() {
        if (_state.value.availableUpdate?.force == true) return
        _state.update { it.copy(updateDialogVisible = false, updateError = null) }
    }

    fun startUpdateDownload() {
        val update = _state.value.availableUpdate ?: return
        if (_state.value.updateDownloading) return
        updateDownloadJob?.cancel()
        _state.update {
            it.copy(updateDialogVisible = false, updateDownloading = true,
                updateDownloadProgress = 0, updateDownloadedApkPath = null,
                updateAutoInstallPath = null, updateAwaitingInstallPermission = false, updateError = null,
                updateExporting = false, updateExportMessage = null)
        }
        updateDownloadJob = viewModelScope.launch {
            try {
                updateInstallStateJob?.join()
                val apkFile = appUpdateRepository.downloadUpdate(update) { progress ->
                    _state.update { it.copy(updateDownloadProgress = progress.takeIf { value -> value >= 0 }) }
                }
                val autoInstall = appUpdateRepository.shouldAutoInstall(apkFile.absolutePath)
                val awaitingPermission = appUpdateRepository.isAwaitingInstallPermission(apkFile.absolutePath)
                _state.update {
                    it.copy(updateDownloading = false, updateDownloadProgress = 100,
                        updateDownloadedApkPath = apkFile.absolutePath,
                        updateAwaitingInstallPermission = awaitingPermission,
                        updateAutoInstallPath = apkFile.absolutePath.takeIf { autoInstall }, updateError = null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _state.update {
                    it.copy(updateDownloading = false, updateDownloadProgress = null,
                        updateDownloadedApkPath = null, updateAutoInstallPath = null,
                        updateAwaitingInstallPermission = false, updateError = error.userMessage())
                }
            }
        }
    }

    private fun restorePendingUpdateDownload() {
        viewModelScope.launch {
            val pending = runCatching { appUpdateRepository.pendingDownload() }.getOrNull() ?: return@launch
            if (_state.value.updateDownloading) return@launch
            _state.update { it.copy(availableUpdate = pending, updateDialogVisible = false) }
            startUpdateDownload()
        }
    }

    fun markUpdateInstallPrompted(apkPath: String) {
        _state.update { it.copy(updateAutoInstallPath = null, updateDialogVisible = false,
            updateAwaitingInstallPermission = false, updateError = null) }
        persistUpdateInstallState { appUpdateRepository.markInstallPrompted(apkPath) }
    }

    fun beginUpdateInstallAttempt(apkPath: String): Boolean {
        if (_state.value.updateDownloadedApkPath != apkPath || _state.value.updateExporting) return false
        // Consume only the UI event, not the persistent successful-launch marker.
        _state.update { it.copy(updateAutoInstallPath = null, updateDialogVisible = false,
            updateAwaitingInstallPermission = false, updateError = null) }
        return true
    }

    fun awaitUpdateInstallPermission(apkPath: String, message: String? = null) {
        if (_state.value.updateDownloadedApkPath != apkPath) return
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = true,
            updateError = message) }
        persistUpdateInstallState { appUpdateRepository.setAwaitingInstallPermission(apkPath, true) }
    }

    fun resumeUpdateInstallAfterPermission(apkPath: String) {
        _state.update {
            if (it.updateDownloadedApkPath == apkPath && it.updateAwaitingInstallPermission)
                it.copy(updateAutoInstallPath = apkPath, updateError = null) else it
        }
    }

    fun reportUpdateInstallFailure(apkPath: String, message: String, fileMissing: Boolean = false) {
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = false,
            updateDownloadedApkPath = if (fileMissing) null else it.updateDownloadedApkPath, updateError = message) }
        persistUpdateInstallState {
            if (fileMissing) appUpdateRepository.forgetDownload(apkPath)
            else appUpdateRepository.setAwaitingInstallPermission(apkPath, false)
        }
    }

    fun beginUpdateApkExport(apkPath: String): Boolean {
        if (_state.value.updateDownloadedApkPath != apkPath || _state.value.updateExporting) return false
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = false,
            updateExporting = true, updateExportMessage = null, updateError = null) }
        persistUpdateInstallState { appUpdateRepository.chooseManualInstall(apkPath) }
        return true
    }

    fun cancelUpdateApkExport(message: String = "已取消保存，安装包仍保留") {
        _state.update { it.copy(updateExporting = false, updateExportMessage = message) }
    }

    fun saveUpdateApk(apkPath: String, destination: android.net.Uri?) {
        _state.update { it.copy(updateExporting = true, updateExportMessage = null) }
        viewModelScope.launch {
            try {
                updateInstallStateJob?.join()
                val location = appUpdateRepository.exportUpdateApk(apkPath, destination)
                _state.update { it.copy(updateExporting = false,
                    updateExportMessage = "已保存：$location。请通过文件管理器打开安装") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("TVBoxUpdate", "Unable to export update APK", error)
                _state.update { it.copy(updateExporting = false, updateExportMessage = "保存失败：${error.userMessage()}") }
            }
        }
    }

    private fun persistUpdateInstallState(write: suspend () -> Unit) {
        val previous = updateInstallStateJob
        updateInstallStateJob = viewModelScope.launch {
            previous?.join()
            try { write() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("TVBoxUpdate", "Unable to persist install state", error) }
        }
    }

    fun openHistory() {
        loadHistory()
        _state.update { it.copy(screen = TvScreen.History) }
    }

    fun deleteHistoryItem(item: WatchHistoryItem) {
        viewModelScope.launch {
            historyWriteMutex.withLock {
                runCatching { historyRepository.deleteItem(item.apiLineId, item.movieId) }
                    .onSuccess { history -> _state.update { it.copy(historyItems = history) } }
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            runCatching { historyRepository.clearHistory() }
                .onSuccess { history ->
                    _state.update { it.copy(historyItems = history) }
                }
        }
    }

    fun updateStartupUpdateCheck(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(checkUpdatesOnStartup = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateLiveStartFromRememberedLine(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(liveStartFromRememberedLine = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updatePlaybackAgentAutoSwitch(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(playbackAgentAutoSwitchEnabled = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateVideoScaleMode(mode: com.tvbox.app.domain.VideoScaleMode) {
        val settings = _state.value.appSettings.copy(videoScaleMode = mode)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateAiProvider(providerId: String) {
        val provider = AiProviders.find(providerId)
        val settings = _state.value.appSettings.copy(
            aiProviderId = provider.id,
            aiModelName = provider.defaultModel,
        )
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings, aiError = null) }
    }

    fun updateAiModelName(modelName: String) {
        val settings = _state.value.appSettings.copy(aiModelName = modelName)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings, aiError = null) }
    }

    fun updateAiApiKey(apiKey: String) {
        val settings = _state.value.appSettings.copy(aiApiKey = apiKey)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings, aiError = null) }
    }

    fun openAiConfigDialog() {
        closeAiConfigDialog(stopOnly = true)
        val current = _state.value
        val provider = AiProviders.find(current.appSettings.aiProviderId)
        val modelName = current.appSettings.aiModelName.ifBlank { provider.defaultModel }
        val server = AiConfigServer(viewModelScope) { submittedModelName, submittedApiKey ->
            applyAiConfigFromPhone(
                modelName = submittedModelName,
                apiKey = submittedApiKey,
            )
        }
        aiConfigServer = server
        _state.update {
            it.copy(
                aiConfigDialogVisible = true,
                aiConfigServerUrl = null,
                aiConfigServerError = null,
                aiConfigSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching {
                server.start(
                    provider = provider,
                    modelName = modelName,
                )
            }.onSuccess { session ->
                _state.update {
                    it.copy(
                        aiConfigServerUrl = session.url,
                        aiConfigServerError = null,
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        aiConfigServerUrl = null,
                        aiConfigServerError = "启动手机配置服务失败：${error.userMessage()}",
                    )
                }
            }
        }
    }

    fun closeAiConfigDialog() {
        closeAiConfigDialog(stopOnly = false)
    }

    fun openAiPromptsDialog() {
        aiPromptsServer?.stop()
        // 回调在网络线程上，切回主线程再改设置（saveSettings 不是线程安全的）
        val server = AiPromptsConfigServer(viewModelScope) { text -> viewModelScope.launch { applyAiPromptsFromPhone(text) } }
        aiPromptsServer = server
        _state.update {
            it.copy(
                aiPromptsDialogVisible = true,
                aiPromptsServerUrl = null,
                aiPromptsServerError = null,
                aiPromptsSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { server.start(_state.value.appSettings.aiQuickPrompts) }
                .onSuccess { session -> _state.update { it.copy(aiPromptsServerUrl = session.url) } }
                .onFailure { error ->
                    _state.update { it.copy(aiPromptsServerError = "启动手机编辑服务失败：${error.userMessage()}") }
                }
        }
    }

    fun closeAiPromptsDialog() {
        aiPromptsServer?.stop()
        aiPromptsServer = null
        _state.update {
            it.copy(
                aiPromptsDialogVisible = false,
                aiPromptsServerUrl = null,
                aiPromptsServerError = null,
                aiPromptsSavedMessage = null,
            )
        }
    }

    private fun applyAiPromptsFromPhone(text: String) {
        val prompts = parseAiQuickPrompts(text)
        val settings = _state.value.appSettings.copy(aiQuickPrompts = prompts)
        saveSettings(settings)
        _state.update {
            it.copy(
                appSettings = settings,
                aiPromptsSavedMessage = "已保存 ${prompts.size} 个快捷推荐词：${prompts.joinToString("、")}",
            )
        }
    }

    fun openVideoApiConfigDialog() {
        closeVideoApiConfigDialog(stopOnly = true)
        val server = VideoApiConfigServer(viewModelScope) { submittedLineName, submittedApiUrl ->
            applyCustomVideoApiFromPhone(
                lineName = submittedLineName,
                apiUrl = submittedApiUrl,
            )
        }
        videoApiConfigServer = server
        _state.update {
            it.copy(
                videoApiConfigDialogVisible = true,
                videoApiConfigServerUrl = null,
                videoApiConfigServerError = null,
                videoApiConfigSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { server.start() }
                .onSuccess { session ->
                    _state.update {
                        it.copy(
                            videoApiConfigServerUrl = session.url,
                            videoApiConfigServerError = null,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            videoApiConfigServerUrl = null,
                            videoApiConfigServerError = "启动视频接口配置服务失败：${error.userMessage()}",
                        )
                    }
                }
        }
    }

    fun closeVideoApiConfigDialog() {
        closeVideoApiConfigDialog(stopOnly = false)
    }

    private fun closeAiConfigDialog(stopOnly: Boolean) {
        aiConfigServer?.stop()
        aiConfigServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    aiConfigDialogVisible = false,
                    aiConfigServerUrl = null,
                    aiConfigServerError = null,
                    aiConfigSavedMessage = null,
                )
            }
        }
    }

    private fun closeVideoApiConfigDialog(stopOnly: Boolean) {
        videoApiConfigServer?.stop()
        videoApiConfigServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    videoApiConfigDialogVisible = false,
                    videoApiConfigServerUrl = null,
                    videoApiConfigServerError = null,
                    videoApiConfigSavedMessage = null,
                )
            }
        }
    }

    private fun applyAiConfigFromPhone(modelName: String, apiKey: String) {
        val settings = _state.value.appSettings.copy(
            aiModelName = modelName.trim(),
            aiApiKey = apiKey.trim(),
        )
        saveSettings(settings)
        _state.update {
            it.copy(
                appSettings = settings,
                aiConfigServerError = null,
                aiConfigSavedMessage = "已收到手机配置，模型和 API Key 已保存。",
            )
        }
    }

    private fun applyCustomVideoApiFromPhone(lineName: String, apiUrl: String): String? {
        val normalizedName = lineName.trim()
        val normalizedUrl = normalizeMacCmsApiUrl(apiUrl)
            ?: return "请输入 http:// 或 https:// 开头的 MacCms 接口地址。"
        if (normalizedName.isBlank()) {
            return "接口名称需要填写。"
        }

        val customLine = CustomVideoApiLine(
            id = customVideoApiLineId(normalizedUrl),
            name = normalizedName,
            baseUrl = normalizedUrl,
        )
        val currentSettings = _state.value.appSettings
        val customLines = (currentSettings.customVideoApiLines
            .filterNot { it.id == customLine.id || it.baseUrl.equals(customLine.baseUrl, ignoreCase = true) } +
            customLine)
        val settings = currentSettings.copy(
            homeApiLineId = customLine.id,
            customVideoApiLines = customLines,
        )
        saveSettings(settings)
        repository.updateCustomApiLines(settings.customVideoApiLines.toApiLines())
        _state.update {
            it.copy(
                apiLines = repository.apiLines,
                selectedApiLineId = customLine.id,
                appSettings = settings,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                categories = emptyList(),
                movies = emptyList(),
                page = 1,
                pageCount = 1,
                total = 0,
                homeError = null,
                videoApiConfigServerError = null,
                videoApiConfigSavedMessage = "已添加视频接口：${customLine.name}",
            )
        }
        refreshHome()
        return null
    }

    fun updateSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun openPhoneSearchDialog() {
        closePhoneSearchDialog()
        if (_state.value.screen != TvScreen.Search) return
        val generation = phoneSearchGeneration
        _state.update { it.copy(phoneSearchDialogVisible = true) }
        val server = PhoneSearchServer(viewModelScope,
            onSubmit = { query ->
                withContext(Dispatchers.Main.immediate) {
                    if (generation != phoneSearchGeneration || !_state.value.phoneSearchDialogVisible ||
                        _state.value.screen != TvScreen.Search || phoneSearchServer?.isSessionActive != true)
                        "扫码窗口已关闭或过期，请重新扫码。"
                    else { updateSearchQuery(query); submitSearch(); null }
                }
            },
            onDelivered = {
                withContext(Dispatchers.Main.immediate) {
                    if (generation == phoneSearchGeneration) {
                        _state.update { it.copy(phoneSearchCompletedNonce = it.phoneSearchCompletedNonce + 1) }
                        closePhoneSearchDialog()
                    }
                }
            },
            onExpired = {
                withContext(Dispatchers.Main.immediate) {
                    if (generation == phoneSearchGeneration) _state.update {
                        it.copy(phoneSearchUrl = null, phoneSearchError = "二维码已过期，请重新生成。")
                    }
                }
            },
        )
        phoneSearchServer = server
        phoneSearchStartJob = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { server.start() }
                if (generation != phoneSearchGeneration) server.stop()
                else _state.update { it.copy(phoneSearchUrl = session.url) }
            } catch (cancelled: CancellationException) {
                server.stop()
                throw cancelled
            } catch (error: Exception) {
                server.stop()
                if (generation == phoneSearchGeneration) _state.update { it.copy(phoneSearchError = error.userMessage()) }
            }
        }
    }

    fun closePhoneSearchDialog() {
        phoneSearchGeneration++
        phoneSearchStartJob?.cancel()
        phoneSearchStartJob = null
        phoneSearchServer?.stop()
        phoneSearchServer = null
        _state.update { it.copy(phoneSearchDialogVisible = false, phoneSearchUrl = null, phoneSearchError = null) }
    }

    fun updateAiQuery(query: String) {
        _state.update { it.copy(aiQuery = query, aiVoiceListening = false, aiError = null) }
    }

    fun submitAiRecommendation() {
        submitAiRecommendation(query = _state.value.aiQuery)
    }

    fun submitAiRecommendation(query: String) {
        submitAiRecommendationInternal(query = query, refreshBatch = false)
    }

    fun refreshAiRecommendationBatch() {
        submitAiRecommendationInternal(query = _state.value.aiQuery, refreshBatch = true)
    }

    fun showAiMessage(message: String) {
        _state.update {
            it.copy(
                screen = TvScreen.AiRecommend,
                aiLoading = false,
                aiVoiceListening = false,
                aiResolvingKeyword = null,
                aiError = message,
            )
        }
    }

    fun startAiVoiceListening() {
        _state.update {
            it.copy(
                screen = TvScreen.AiRecommend,
                aiLoading = false,
                aiVoiceListening = true,
                aiResolvingKeyword = null,
                aiError = null,
            )
        }
    }

    private fun submitAiRecommendationInternal(query: String, refreshBatch: Boolean) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isBlank()) {
            _state.update { it.copy(aiVoiceListening = false, aiResults = emptyList(), aiError = "请输入找片需求") }
            return
        }
        val excludedNames = if (refreshBatch) {
            _state.value.aiResults.map { it.recommendation.name }
        } else {
            emptyList()
        }
        val requestQuery = buildAiRecommendationRequest(trimmedQuery, excludedNames)
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    aiQuery = trimmedQuery,
                    aiLoading = true,
                    aiVoiceListening = false,
                    aiError = null,
                    aiResults = emptyList(),
                    aiResolvingKeyword = null,
                    aiTitle = if (refreshBatch) "AI 正在换一批" else "AI 正在找片",
                )
            }
            runCatching {
                val recommendations = aiRecommendationRepository.getRecommendations(
                    query = requestQuery,
                    userConfig = _state.value.appSettings.userAiRequestConfigOrNull(),
                )
                recommendations.title to recommendations.items.map { AiRecommendationUiItem(recommendation = it) }
            }.onSuccess { (title, items) ->
                _state.update {
                    it.copy(
                        aiLoading = false,
                        aiVoiceListening = false,
                        aiTitle = title.ifBlank { "AI 推荐" },
                        aiResults = items,
                        aiError = if (items.isEmpty()) "AI 没有返回可展示的推荐" else null,
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        aiLoading = false,
                        aiVoiceListening = false,
                        aiResults = emptyList(),
                        aiResolvingKeyword = null,
                        aiError = error.userMessage(),
                    )
                }
            }
        }
    }

    fun openAiRecommendation(item: AiRecommendationItem) {
        val keyword = item.searchKeyword.ifBlank { item.name }.trim()
        if (keyword.isBlank()) {
            _state.update { it.copy(aiError = "暂无该视频资源") }
            return
        }
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    aiError = null,
                    aiResolvingKeyword = keyword,
                )
            }
            runCatching { findPlayableMovie(item) }
                .onSuccess { movie ->
                    if (movie == null) {
                        _state.update {
                            it.copy(
                                screen = TvScreen.AiRecommend,
                                aiResolvingKeyword = null,
                                aiError = "暂无该视频资源",
                            )
                        }
                    } else {
                        _state.update { it.copy(aiResolvingKeyword = null, aiError = null) }
                        openDetail(movie.id, movie.apiLineId)
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            screen = TvScreen.AiRecommend,
                            aiResolvingKeyword = null,
                            aiError = error.userMessage(),
                        )
                    }
                }
        }
    }

    fun openDoubanHotDetail(item: DoubanHotItem) {
        val current = _state.value
        if (current.resolvingDoubanHotId == item.doubanId) return

        val apiLineId = current.selectedApiLineId
        doubanHotResolveJob?.cancel()
        doubanHotResolveJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    homeNotice = null,
                    resolvingDoubanHotId = item.doubanId,
                )
            }
            runCatching { findPlayableDoubanMovie(item.title, apiLineId) }
                .onSuccess { movie ->
                    _state.update { it.copy(resolvingDoubanHotId = null) }
                    if (movie == null) {
                        _state.update { it.copy(homeNotice = "暂无该视频资源") }
                    } else {
                        openDetail(movie.id, movie.apiLineId)
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            resolvingDoubanHotId = null,
                            homeNotice = error.userMessage(),
                        )
                    }
                }
        }
    }

    fun submitSearch() {
        val query = _state.value.searchQuery.trim()
        if (query.isBlank()) {
            _state.update { it.copy(searchResults = emptyList(), searchError = "请输入搜索关键词") }
            return
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    searchLoading = true,
                    searchError = null,
                    searchResults = emptyList(),
                    searchCompletedSources = 0,
                    searchTotalSources = 0,
                )
            }
            try {
                repository.searchProgressively(
                    apiLineId = _state.value.selectedApiLineId,
                    page = 1,
                    keyword = query,
                ).collect { update ->
                    _state.update {
                        it.copy(
                            searchLoading = update.completedSources < update.totalSources,
                            searchResults = update.movies,
                            searchCompletedSources = update.completedSources,
                            searchTotalSources = update.totalSources,
                            searchError = if (
                                update.completedSources == update.totalSources && update.movies.isEmpty()
                            ) {
                                "没有找到相关影片"
                            } else {
                                null
                            },
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update {
                    it.copy(searchLoading = false, searchError = error.userMessage())
                }
            }
        }
    }

    fun openDetail(movieId: Int, apiLineId: String = _state.value.selectedApiLineId) {
        historyResumeJob?.cancel()
        detailJob?.cancel()
        val current = _state.value
        val returnScreen = when (current.screen) {
            TvScreen.AiRecommend -> TvScreen.AiRecommend
            TvScreen.Search -> TvScreen.Search
            TvScreen.History -> TvScreen.History
            TvScreen.Detail -> current.detailReturnScreen
            else -> TvScreen.Home
        }
        _state.update {
            it.copy(
                screen = TvScreen.Detail,
                detailReturnScreen = returnScreen,
                detailMovie = null,
                detailLoading = true,
                detailError = null,
                detailCompletedSources = 0,
                detailTotalSources = 0,
                selectedSourceIndex = 0,
                selectedEpisodeIndex = 0,
                playerSourceIndex = 0,
                playerEpisodeIndex = 0,
                playerStartPositionMs = 0L,
            )
        }
        detailJob = viewModelScope.launch {
            var receivedPrimary = false
            try {
                repository.getDetailProgressively(apiLineId = apiLineId, id = movieId).collect { update ->
                    receivedPrimary = true
                    _state.update { state ->
                        val sourceIndex = if (state.detailMovie == null) {
                            resolveBestPlaybackSourceIndex(
                                state = state,
                                movie = update.movie,
                                requestedSourceIndex = update.movie.preferredSourceIndex(),
                                episodeIndex = 0,
                            )
                        } else {
                            state.selectedSourceIndex.coerceIn(
                                0,
                                update.movie.playSources.lastIndex.coerceAtLeast(0),
                            )
                        }
                        state.copy(
                            detailMovie = update.movie,
                            detailLoading = false,
                            detailError = null,
                            detailCompletedSources = update.completedSources,
                            detailTotalSources = update.totalSources,
                            selectedSourceIndex = sourceIndex,
                            selectedEpisodeIndex = 0,
                            playerSourceIndex = sourceIndex,
                            playerEpisodeIndex = 0,
                            playerStartPositionMs = 0L,
                        )
                    }
                }
                if (!receivedPrimary) {
                    _state.update {
                        it.copy(detailLoading = false, detailError = "影片详情不存在")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update {
                    it.copy(detailLoading = false, detailError = error.userMessage())
                }
            }
        }
    }

    fun selectPlaySource(index: Int) {
        _state.update { state ->
            val maxIndex = (state.detailMovie?.playSources?.lastIndex ?: 0).coerceAtLeast(0)
            state.copy(
                selectedSourceIndex = index.coerceIn(0, maxIndex),
                selectedEpisodeIndex = 0,
            )
        }
    }

    fun openPlayer(sourceIndex: Int, episodeIndex: Int, startPositionMs: Long = 0L) {
        _state.update { state ->
            val movie = state.detailMovie
            val maxSourceIndex = (movie?.playSources?.lastIndex ?: 0).coerceAtLeast(0)
            val requestedSourceIndex = sourceIndex.coerceIn(0, maxSourceIndex)
            val requestedSource = movie?.playSources?.getOrNull(requestedSourceIndex)
            val requestedEpisodeIndex = episodeIndex.coerceIn(
                0,
                (requestedSource?.episodes?.lastIndex ?: 0).coerceAtLeast(0),
            )
            val selectedSourceIndex = movie?.let {
                resolveBestPlaybackSourceIndex(
                    state = state,
                    movie = it,
                    requestedSourceIndex = requestedSourceIndex,
                    episodeIndex = requestedEpisodeIndex,
                )
            } ?: requestedSourceIndex
            val selectedSource = movie?.playSources?.getOrNull(selectedSourceIndex)
            val selectedEpisodeIndex = requestedEpisodeIndex.coerceIn(
                0,
                (selectedSource?.episodes?.lastIndex ?: 0).coerceAtLeast(0),
            )
            state.copy(
                screen = TvScreen.Player,
                selectedSourceIndex = selectedSourceIndex,
                selectedEpisodeIndex = selectedEpisodeIndex,
                playerSourceIndex = selectedSourceIndex,
                playerEpisodeIndex = selectedEpisodeIndex,
                playerStartPositionMs = startPositionMs.coerceAtLeast(0L),
                playerCanSkipIntro = startPositionMs <= 0L,
                playerPlayWhenReady = true,
            )
        }
    }

    fun clearPlaybackStats() {
        viewModelScope.launch {
            runCatching { playbackHealthRepository.clear() }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    /** 主屏「接下来播放」点进来：按线路 + 影片 id 找到历史记录，从上次的线路、集数、进度继续。 */
    fun resumeFromWatchNext(apiLineId: String, movieId: Int) {
        viewModelScope.launch {
            val item = runCatching { historyRepository.getHistory() }.getOrDefault(emptyList())
                .firstOrNull { it.apiLineId == apiLineId && it.movieId == movieId }
            if (item != null) resumeHistory(item) else openHistory()
        }
    }

    fun resumeHistory(item: WatchHistoryItem, returnScreen: TvScreen = TvScreen.Home) {
        historyResumeJob?.cancel()
        detailJob?.cancel()
        _state.update {
            it.copy(
                screen = TvScreen.Detail,
                detailReturnScreen = returnScreen,
                detailMovie = null,
                detailLoading = true,
                detailError = null,
                selectedSourceIndex = item.sourceIndex,
                selectedEpisodeIndex = item.episodeIndex,
            )
        }
        historyResumeJob = viewModelScope.launch {
            var opened = false
            try {
                val movie = repository.getResumeDetail(item.apiLineId, item.movieId)
                if (movie == null || movie.playSources.none { it.episodes.isNotEmpty() }) {
                    _state.update { it.copy(detailLoading = false, detailError = "暂时无法获取播放地址，请稍后重试") }
                    return@launch
                }
                val (sourceIndex, episodeIndex) = resolveHistoryPosition(movie, item)
                _state.update {
                    it.copy(
                        detailMovie = movie, detailLoading = false, detailError = null,
                        selectedSourceIndex = sourceIndex, selectedEpisodeIndex = episodeIndex,
                        playerSourceIndex = sourceIndex, playerEpisodeIndex = episodeIndex,
                        playerStartPositionMs = item.positionMs.coerceAtLeast(0L),
                        playerCanSkipIntro = false,
                        playerPlayWhenReady = true, screen = TvScreen.Player,
                    )
                }
                opened = true
                // Append alternatives without replacing the playing source or resetting its playlist.
                repository.getDetailProgressively(item.apiLineId, item.movieId).collect { update ->
                    _state.update { current ->
                        val active = current.detailMovie
                        if (active == null || active.id != movie.id || active.apiLineId != movie.apiLineId ||
                            current.screen !in listOf(TvScreen.Player, TvScreen.Detail)) current
                        else {
                            val sources = (active.playSources + update.movie.playSources)
                                .distinctBy { source -> source.episodes.map { it.url } }
                            current.copy(detailMovie = active.copy(playSources = sources),
                                detailCompletedSources = update.completedSources, detailTotalSources = update.totalSources)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (!opened) _state.update {
                    it.copy(detailLoading = false, detailError = "续播加载失败，请稍后重试或从搜索重新打开影片")
                }
            }
        }
    }

    fun playNextEpisode() {
        val current = _state.value
        val episodes = current.detailMovie
            ?.playSources
            ?.getOrNull(current.playerSourceIndex)
            ?.episodes
            .orEmpty()
        if (current.playerEpisodeIndex < episodes.lastIndex) {
            _state.update {
                val nextEpisodeIndex = it.playerEpisodeIndex + 1
                it.copy(
                    selectedSourceIndex = it.playerSourceIndex,
                    selectedEpisodeIndex = nextEpisodeIndex,
                    playerEpisodeIndex = nextEpisodeIndex,
                    playerStartPositionMs = 0L,
                    playerCanSkipIntro = true,
                )
            }
        }
    }

    fun playPreviousEpisode() {
        if (_state.value.playerEpisodeIndex > 0) {
            _state.update {
                val previousEpisodeIndex = it.playerEpisodeIndex - 1
                it.copy(
                    selectedSourceIndex = it.playerSourceIndex,
                    selectedEpisodeIndex = previousEpisodeIndex,
                    playerEpisodeIndex = previousEpisodeIndex,
                    playerStartPositionMs = 0L,
                    playerCanSkipIntro = true,
                )
            }
        }
    }

    fun switchToNextPlayableSource(
        blockedSourceIndexes: Set<Int>,
        positionMs: Long,
        playWhenReady: Boolean,
        issueType: PlaybackIssueType? = null,
        autoTriggered: Boolean = true,
    ): PlaybackAgentDecision {
        val current = _state.value
        if (issueType != null) {
            recordPlaybackIssue(current, issueType)
        }
        if (autoTriggered && !current.appSettings.playbackAgentAutoSwitchEnabled) {
            return PlaybackAgentDecision(nextSourceIndex = null)
        }
        val movie = current.detailMovie ?: return PlaybackAgentDecision(nextSourceIndex = null)
        val decision = playbackAgent.selectNextSource(
            movie = movie,
            currentSourceIndex = current.playerSourceIndex,
            episodeIndex = current.playerEpisodeIndex,
            blockedSourceIndexes = blockedSourceIndexes,
            healthSnapshot = current.playbackHealth,
        )
        val nextSourceIndex = decision.nextSourceIndex ?: return decision

        if (!switchPlayerSource(nextSourceIndex, positionMs, playWhenReady)) {
            return PlaybackAgentDecision(nextSourceIndex = null)
        }
        return decision
    }

    fun recordPlaybackSuccess() {
        val current = _state.value
        val key = current.playbackHealthKeyOrNull() ?: return
        viewModelScope.launch {
            runCatching { playbackHealthRepository.recordSuccess(key, System.currentTimeMillis()) }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    fun playNextLiveChannel() {
        _state.update { state ->
            val channels = state.liveChannels
            if (channels.isEmpty()) return@update state
            state.withLiveChannel((state.liveChannelIndex + 1) % channels.size)
        }
    }

    /** 切到某个频道时从它上次播放成功的线路开始（设置里可改成总是从线路 1 开始）。 */
    private fun TvBoxUiState.withLiveChannel(index: Int): TvBoxUiState {
        val channelIndex = index.coerceIn(0, (liveChannels.lastIndex).coerceAtLeast(0))
        val lineIndex = if (!appSettings.liveStartFromRememberedLine) {
            0
        } else {
            liveChannels.getOrNull(channelIndex)
                ?.let { preferredLiveLineIndex(it, liveLineMemoryRepository.rememberedLineUrl(it.lineMemoryKey())) }
                ?: 0
        }
        return copy(
            liveChannelIndex = channelIndex,
            liveLineIndex = lineIndex,
            liveLineStartIndex = lineIndex,
        )
    }

    /** 某条线路已经稳定播放：记下来，下次打开这个频道直接从它开始。 */
    fun rememberLiveLine(lineUrl: String) {
        val state = _state.value
        val channel = state.liveChannels.getOrNull(state.liveChannelIndex) ?: return
        if (channel.lines.none { it.url == lineUrl }) return
        liveLineMemoryRepository.rememberLineUrl(channel.lineMemoryKey(), lineUrl)
    }

    fun updateDeviceMode(mode: DeviceMode) {
        if (_state.value.appSettings.deviceMode == mode) return
        val settings = _state.value.appSettings.copy(deviceMode = mode)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateDefaultIntroSkipSeconds(seconds: Int) {
        val settings = _state.value.appSettings.copy(defaultIntroSkipSeconds = seconds.coerceIn(0, 600))
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun consumeIntroStartRequest(playbackKey: String?) {
        _state.update {
            if (playbackKey != null && it.currentPlaybackKey() == playbackKey) it.copy(playerCanSkipIntro = false) else it
        }
    }

    fun updateMovieIntroSkipSeconds(seconds: Int?) {
        val movie = _state.value.detailMovie ?: return
        val settings = _state.value.appSettings.withIntroSkipOverride(introSkipKey(movie.apiLineId, movie.id), seconds)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateTheme(theme: TvTheme) {
        if (_state.value.appSettings.theme == theme) return
        val settings = _state.value.appSettings.copy(theme = theme)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateFontScale(fontScale: TvFontScale) {
        if (_state.value.appSettings.fontScale == fontScale) return
        val settings = _state.value.appSettings.copy(fontScale = fontScale)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun playPreviousLiveChannel() {
        _state.update { state ->
            val channels = state.liveChannels
            if (channels.isEmpty()) return@update state
            val previousIndex = if (state.liveChannelIndex <= 0) channels.lastIndex else state.liveChannelIndex - 1
            state.withLiveChannel(previousIndex)
        }
    }

    // 手动换线后，自动换线的起点跟着变成手动选的那条
    fun playNextLiveLine(): Boolean {
        val state = _state.value
        val lines = state.liveChannels.getOrNull(state.liveChannelIndex)?.lines.orEmpty()
        if (lines.size <= 1) return false
        _state.update {
            val nextIndex = (it.liveLineIndex + 1) % lines.size
            it.copy(liveLineIndex = nextIndex, liveLineStartIndex = nextIndex)
        }
        return true
    }

    fun playPreviousLiveLine(): Boolean {
        val state = _state.value
        val lines = state.liveChannels.getOrNull(state.liveChannelIndex)?.lines.orEmpty()
        if (lines.size <= 1) return false
        _state.update {
            val previousIndex = if (it.liveLineIndex <= 0) lines.lastIndex else it.liveLineIndex - 1
            it.copy(liveLineIndex = previousIndex, liveLineStartIndex = previousIndex)
        }
        return true
    }

    fun advanceLiveLineAfterFailure(): Boolean {
        val state = _state.value
        val lines = state.liveChannels.getOrNull(state.liveChannelIndex)?.lines.orEmpty()
        val nextIndex = nextLiveLineAfterFailure(state.liveLineIndex, state.liveLineStartIndex, lines.size)
            ?: return false
        _state.update { it.copy(liveLineIndex = nextIndex) }
        return true
    }

    fun selectPlatformLiveSite(site: PlatformLiveSite) {
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.ParentCategories,
                platformLiveSelectedSite = site,
                platformLiveParentCategories = emptyList(),
                platformLiveSelectedParentCategory = null,
                platformLiveSelectedCategory = null,
                platformLiveCategories = emptyList(),
                platformLiveRooms = emptyList(),
                platformLiveRoomIndex = 0,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        loadPlatformLiveCategories(site)
        if (site.id == BILIBILI_SITE_ID) refreshBilibiliLoginStatus()
    }

    fun refreshBilibiliLoginStatus() {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        if (serviceUrl.isBlank()) return
        _state.update { it.copy(bilibiliLogin = null, bilibiliLoginStatusError = null) }
        viewModelScope.launch {
            runCatching { platformLiveRepository.bilibiliLoginStatus(serviceUrl) }
                .onSuccess { status -> _state.update { it.copy(bilibiliLogin = status) } }
                .onFailure { error -> _state.update { it.copy(bilibiliLoginStatusError = error.userMessage()) } }
        }
    }

    /** 已登录时只显示账号和“退出登录”；未登录时取二维码并每 2 秒轮询，过期自动换新码。 */
    fun openBilibiliLoginDialog() = openBilibiliLoginDialog(switching = false)

    /** 切换 B站账号：不先退出，扫新账号的码；成功后服务端才用新 Cookie 覆盖。 */
    fun switchBilibiliAccount() = openBilibiliLoginDialog(switching = true)

    private fun openBilibiliLoginDialog(switching: Boolean) {
        bilibiliLoginJob?.cancel()
        val showAccountOnly = _state.value.bilibiliLogin?.loggedIn == true && !switching
        _state.update {
            it.copy(
                bilibiliLoginDialogVisible = true,
                bilibiliLoginSwitching = switching,
                bilibiliLoginQrUrl = null,
                bilibiliLoginMessage = if (showAccountOnly) "" else "正在获取二维码…",
            )
        }
        if (showAccountOnly) return
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        bilibiliLoginJob = viewModelScope.launch {
            try {
                repeat(BILIBILI_QR_MAX_ROUNDS) {
                    val qrcode = platformLiveRepository.bilibiliLoginQrcode(serviceUrl)
                    _state.update {
                        it.copy(bilibiliLoginQrUrl = qrcode.url, bilibiliLoginMessage = "请用 B站 App 扫码，并在手机上确认登录")
                    }
                    while (true) {
                        delay(BILIBILI_POLL_INTERVAL_MS)
                        val poll = runCatching { platformLiveRepository.bilibiliLoginPoll(serviceUrl, qrcode.qrcodeKey) }
                            .getOrNull() ?: continue
                        when (poll.state) {
                            "success" -> {
                                _state.update { it.copy(bilibiliLoginQrUrl = null, bilibiliLoginMessage = poll.message) }
                                refreshBilibiliLoginStatus()
                                delay(1500)
                                _state.update { it.copy(bilibiliLoginDialogVisible = false, bilibiliLoginSwitching = false) }
                                return@launch
                            }
                            "expired" -> break // 换一张新二维码
                            "error" -> {
                                _state.update { it.copy(bilibiliLoginMessage = poll.message) }
                                return@launch
                            }
                            else -> _state.update { it.copy(bilibiliLoginMessage = poll.message) }
                        }
                    }
                }
                _state.update { it.copy(bilibiliLoginQrUrl = null, bilibiliLoginMessage = "二维码已过期，请重新打开") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update { it.copy(bilibiliLoginMessage = error.userMessage()) }
            }
        }
    }

    fun closeBilibiliLoginDialog() {
        bilibiliLoginJob?.cancel()
        _state.update { it.copy(bilibiliLoginDialogVisible = false, bilibiliLoginSwitching = false, bilibiliLoginQrUrl = null) }
    }

    fun logoutBilibili() {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        viewModelScope.launch {
            runCatching { platformLiveRepository.bilibiliLogout(serviceUrl) }
                .onFailure { error -> _state.update { it.copy(bilibiliLoginMessage = error.userMessage()) } }
                .onSuccess {
                    _state.update { it.copy(bilibiliLogin = BilibiliLoginStatus(), bilibiliLoginDialogVisible = false) }
                }
        }
    }

    fun openPlatformLiveFavorites() {
        platformLiveJob?.cancel()
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.Favorites,
                platformLiveRooms = it.platformLiveFavorites,
                platformLiveRoomIndex = 0,
                platformLiveLoading = false,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
    }

    fun togglePlatformLiveFavorite(room: PlatformLiveRoom) {
        viewModelScope.launch {
            platformLiveFavoritesMutex.withLock {
                runCatching { platformLiveFavoritesRepository.toggleFavorite(room) }
                    .onSuccess { favorites ->
                        _state.update { current ->
                            if (current.platformLiveDestination == PlatformLiveDestination.Favorites) {
                                current.copy(
                                    platformLiveFavorites = favorites,
                                    platformLiveRooms = favorites,
                                    platformLiveRoomIndex = current.platformLiveRoomIndex.coerceAtMost(favorites.lastIndex.coerceAtLeast(0)),
                                    platformLiveFavoriteError = null,
                                )
                            } else {
                                current.copy(platformLiveFavorites = favorites, platformLiveFavoriteError = null)
                            }
                        }
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        _state.update { it.copy(platformLiveFavoriteError = error.userMessage()) }
                    }
            }
        }
    }

    fun selectPlatformLiveParentCategory(parentCategory: PlatformLiveParentCategory) {
        val hasCategories = _state.value.platformLiveCategories.any { it.parentId == parentCategory.id }
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.Categories,
                platformLiveSelectedParentCategory = parentCategory,
                platformLiveSelectedCategory = null,
                platformLiveRooms = emptyList(),
                platformLiveRoomIndex = 0,
                platformLiveError = if (hasCategories) null else "这个大分类暂时没有可用的二级分类",
                platformLiveStream = null,
            )
        }
    }

    fun selectPlatformLiveCategory(category: PlatformLiveCategory) {
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.Rooms,
                platformLiveSelectedCategory = category,
                platformLiveRooms = emptyList(),
                platformLiveRoomIndex = 0,
                platformLiveRoomPage = 1,
                platformLiveRoomPageCount = 1,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        loadPlatformLiveRooms(category, reset = true)
    }

    fun loadMorePlatformLiveRooms() {
        val state = _state.value
        val category = state.platformLiveSelectedCategory ?: return
        if (state.platformLiveLoading || state.platformLiveLoadingMore ||
            state.platformLiveRoomPage >= state.platformLiveRoomPageCount
        ) {
            return
        }
        loadPlatformLiveRooms(category, reset = false)
    }

    fun openPlatformLiveRoom(room: PlatformLiveRoom) {
        val index = _state.value.platformLiveRooms.indexOfFirst { it.id == room.id }
        if (index < 0) return
        _state.update {
            it.copy(
                screen = TvScreen.PlatformLive,
                platformLiveDestination = PlatformLiveDestination.Player,
                platformLivePlayerReturnDestination = it.platformLiveDestination,
                platformLiveRoomIndex = index,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        resolvePlatformLiveRoom()
    }

    fun playNextPlatformLiveRoom() {
        val state = _state.value
        val rooms = state.platformLiveRooms
        if (rooms.isEmpty()) return
        _state.update {
            it.copy(
                platformLiveRoomIndex = (state.platformLiveRoomIndex + 1) % rooms.size,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        resolvePlatformLiveRoom()
    }

    fun playPreviousPlatformLiveRoom() {
        val state = _state.value
        val rooms = state.platformLiveRooms
        if (rooms.isEmpty()) return
        val previousIndex = if (state.platformLiveRoomIndex <= 0) rooms.lastIndex else {
            state.platformLiveRoomIndex - 1
        }
        _state.update {
            it.copy(
                platformLiveRoomIndex = previousIndex,
                platformLiveError = null,
                platformLiveStream = null,
            )
        }
        resolvePlatformLiveRoom()
    }

    fun selectLiveChannel(index: Int) {
        _state.update { state ->
            val channels = state.liveChannels
            if (channels.isEmpty()) return@update state
            state.withLiveChannel(index)
        }
    }

    fun selectLiveChannelNumber(number: Int): Boolean {
        val index = number - 1
        val channels = _state.value.liveChannels
        if (index !in channels.indices) return false
        selectLiveChannel(index)
        return true
    }

    fun retryPlatformLiveChannel() {
        refreshPlatformLive()
    }

    fun reconnectPlatformLiveChannel() {
        resolvePlatformLiveRoom(forceRefresh = true)
    }

    /** 手动切换 CDN 线路（上下键），首尾循环；同一清晰度，只是换服务器。 */
    fun switchPlatformLiveCandidate(delta: Int) {
        val stream = _state.value.platformLiveStream ?: return
        if (stream.candidates.size < 2 || _state.value.platformLiveResolving) return
        val next = Math.floorMod(stream.activeCandidateIndex + delta, stream.candidates.size)
        platformLiveRecoveryCount = 0
        _state.update { it.copy(platformLiveError = null, platformLiveStream = stream.withActiveCandidate(next)) }
    }

    fun recoverPlatformLiveChannel() {
        val state = _state.value
        val stream = state.platformLiveStream ?: run {
            reconnectPlatformLiveChannel()
            return
        }
        if (platformLiveRecoveryInProgress || state.platformLiveResolving) return

        if (platformLiveRecoveryCount < PLATFORM_LIVE_RETRY_PER_LINE) {
            val retryCount = platformLiveRecoveryCount
            platformLiveRecoveryCount++
            platformLiveRecoveryInProgress = true
            viewModelScope.launch {
                if (retryCount == PLATFORM_LIVE_RETRY_PER_LINE - 1) {
                    delay(PLATFORM_LIVE_SECOND_RETRY_DELAY_MS)
                }
                resolvePlatformLiveRoom(
                    forceRefresh = true,
                    candidateIndex = stream.activeCandidateIndex,
                    isRecovery = true,
                )
            }
            return
        }

        platformLiveRecoveryCount = 0
        if (stream.activeCandidateIndex < stream.candidates.lastIndex) {
            _state.update {
                it.copy(
                    platformLiveError = null,
                    platformLiveStream = stream.withActiveCandidate(stream.activeCandidateIndex + 1),
                )
            }
        } else {
            _state.update {
                it.copy(platformLiveError = "全部 CDN 线路均播放失败，请稍后重试")
            }
        }
    }

    fun switchPlayerSource(index: Int, positionMs: Long, playWhenReady: Boolean): Boolean {
        val current = _state.value
        val movie = current.detailMovie ?: return false
        val target = com.tvbox.app.domain.resolvePlaybackSourceSwitch(
            movie, current.playerSourceIndex, current.playerEpisodeIndex, index, positionMs, playWhenReady,
        ) ?: return false
        _state.update {
            it.copy(
                playerSourceIndex = target.sourceIndex,
                selectedSourceIndex = target.sourceIndex,
                playerEpisodeIndex = target.episodeIndex,
                selectedEpisodeIndex = target.episodeIndex,
                playerStartPositionMs = target.positionMs,
                playerCanSkipIntro = false,
                playerPlayWhenReady = target.playWhenReady,
            )
        }
        return true
    }

    fun updatePlaybackSpeed(speed: Float) {
        if (speed <= 0f || _state.value.playerSpeed == speed) return
        _state.update { it.copy(playerSpeed = speed) }
    }

    fun updatePlayerPlayIntent(playWhenReady: Boolean) {
        _state.update { it.copy(playerPlayWhenReady = playWhenReady) }
    }

    fun savePlaybackProgress(positionMs: Long, durationMs: Long, snapshot: TvBoxUiState = _state.value) {
        val current = snapshot
        val movie = current.detailMovie ?: return
        val source = movie.playSources.getOrNull(current.playerSourceIndex) ?: return
        val episode = source.episodes.getOrNull(current.playerEpisodeIndex) ?: return
        if (episode.url.isBlank()) return

        val item = WatchHistoryItem(
            movieId = movie.id,
            apiLineId = movie.apiLineId,
            apiLineName = movie.apiLineName,
            movieName = movie.name,
            posterUrl = movie.posterUrl,
            typeName = movie.typeName,
            remarks = movie.remarks,
            sourceIndex = current.playerSourceIndex,
            sourceName = source.name,
            episodeIndex = current.playerEpisodeIndex,
            episodeTitle = episode.title,
            episodeUrl = episode.url,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            historyWriteMutex.withLock {
                runCatching { historyRepository.saveProgress(item) }
                    .onSuccess { history ->
                        _state.update { it.copy(historyItems = history) }
                    }
            }
        }
    }

    fun retryCurrent() {
        when (_state.value.screen) {
            TvScreen.Home -> refreshHome(forceRefresh = true)
            TvScreen.History -> loadHistory()
            TvScreen.Search -> submitSearch()
            TvScreen.Detail -> _state.value.detailMovie?.let { openDetail(it.id) }
            TvScreen.Player -> Unit
            TvScreen.Live -> refreshLive()
            TvScreen.PlatformLive -> retryPlatformLiveChannel()
            TvScreen.ShortVideo -> loadMoreShortVideos()
            TvScreen.Settings -> checkForAppUpdate(showError = true)
            TvScreen.AiRecommend -> submitAiRecommendation()
        }
    }

    fun goBack(): Boolean {
        val current = _state.value
        return when (current.screen) {
            TvScreen.Player -> {
                _state.update {
                    it.copy(
                        screen = TvScreen.Detail,
                        selectedSourceIndex = it.playerSourceIndex,
                        selectedEpisodeIndex = it.playerEpisodeIndex,
                    )
                }
                true
            }
            TvScreen.Detail -> {
                historyResumeJob?.cancel()
                detailJob?.cancel()
                _state.update { it.copy(screen = it.detailReturnScreen) }
                true
            }
            TvScreen.ShortVideo -> {
                // 评论区开着先关评论；在小红书里按返回：回到来源选择页；在选择页按返回：回首页
                if (current.shortVideoCommentsVisible) {
                    closeShortVideoComments()
                } else if (current.shortVideoSourceSelected) {
                    _state.update { it.copy(shortVideoSourceSelected = false, xhsLoginDialogVisible = false) }
                } else {
                    _state.update { it.copy(screen = TvScreen.Home) }
                }
                true
            }
            TvScreen.Search, TvScreen.History, TvScreen.Settings, TvScreen.AiRecommend -> {
                _state.update { it.copy(screen = TvScreen.Home) }
                true
            }
            TvScreen.Live -> {
                _state.update { it.copy(screen = TvScreen.Home) }
                true
            }
            TvScreen.PlatformLive -> {
                when (current.platformLiveDestination) {
                    PlatformLiveDestination.Player -> _state.update {
                        it.copy(
                            platformLiveDestination = it.platformLivePlayerReturnDestination,
                            platformLiveResolving = false,
                            platformLiveError = null,
                            platformLiveStream = null,
                        )
                    }
                    PlatformLiveDestination.Rooms -> _state.update {
                        it.copy(
                            platformLiveDestination = PlatformLiveDestination.Categories,
                            platformLiveSelectedCategory = null,
                            platformLiveError = null,
                        )
                    }
                    PlatformLiveDestination.Favorites -> _state.update {
                        it.copy(
                            platformLiveDestination = PlatformLiveDestination.Sites,
                            platformLiveRooms = emptyList(),
                            platformLiveError = null,
                        )
                    }
                    PlatformLiveDestination.Categories -> _state.update {
                        it.copy(
                            platformLiveDestination = PlatformLiveDestination.ParentCategories,
                            platformLiveSelectedCategory = null,
                            platformLiveError = null,
                        )
                    }
                    PlatformLiveDestination.ParentCategories -> _state.update {
                        it.copy(
                            platformLiveDestination = PlatformLiveDestination.Sites,
                            platformLiveSelectedParentCategory = null,
                            platformLiveError = null,
                        )
                    }
                    PlatformLiveDestination.Sites -> _state.update { it.copy(screen = TvScreen.Home) }
                }
                true
            }
            TvScreen.Home -> false
        }
    }

    private fun loadHomePage(reset: Boolean, forceRefresh: Boolean = false) {
        if (_state.value.isShowingDoubanHot) {
            loadDoubanHotPage(reset = reset, forceRefresh = forceRefresh)
        } else {
            launchCatalogHomePage(reset = reset)
        }
    }

    fun syncPlayerEpisode(episodeIndex: Int) {
        _state.update { state ->
            val episodes = state.detailMovie
                ?.playSources
                ?.getOrNull(state.playerSourceIndex)
                ?.episodes
                .orEmpty()
            if (episodeIndex !in episodes.indices) {
                state
            } else {
                state.copy(
                    selectedSourceIndex = state.playerSourceIndex,
                    selectedEpisodeIndex = episodeIndex,
                    playerEpisodeIndex = episodeIndex,
                    playerStartPositionMs = 0L,
                )
            }
        }
    }

    private fun loadDoubanHotPage(reset: Boolean, forceRefresh: Boolean) {
        homeJob?.cancel()
        val current = _state.value
        val nextPage = if (reset) 1 else current.page + 1
        homeJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    homeLoading = reset,
                    loadingMore = !reset,
                    homeError = null,
                    homeNotice = if (reset) null else it.homeNotice,
                    movies = if (reset) emptyList() else it.movies,
                    doubanHotMovies = if (reset) emptyList() else it.doubanHotMovies,
                    doubanHotFallbackActive = false,
                )
            }
            runCatching {
                doubanHotRepository.getRecentHot(page = nextPage, forceRefresh = forceRefresh)
            }.onSuccess { result ->
                _state.update {
                    it.copy(
                        doubanHotMovies = if (reset) {
                            result.items
                        } else {
                            (it.doubanHotMovies + result.items)
                                .distinctBy { item -> item.doubanId.ifBlank { item.title } }
                        },
                        page = result.page,
                        pageCount = result.pageCount,
                        total = result.total,
                        homeLoading = false,
                        loadingMore = false,
                        homeError = if (result.items.isEmpty() && reset) "当前没有热播内容" else null,
                        homeNotice = null,
                    )
                }
            }.onFailure { error ->
                if (reset) {
                    val fallbackNotice = "豆瓣热播暂时不可用，已显示当前线路最近更新"
                    _state.update { it.copy(doubanHotFallbackActive = true, homeNotice = fallbackNotice) }
                    launchCatalogHomePage(
                        reset = true,
                        fallbackNotice = fallbackNotice,
                        cancelCurrent = false,
                    )
                } else {
                    _state.update {
                        it.copy(
                            homeLoading = false,
                            loadingMore = false,
                            homeNotice = "热播加载失败，点击加载更多重试",
                        )
                    }
                }
            }
        }
    }

    private fun launchCatalogHomePage(
        reset: Boolean,
        fallbackNotice: String? = null,
        cancelCurrent: Boolean = true,
    ) {
        if (cancelCurrent) homeJob?.cancel()
        val current = _state.value
        val nextPage = if (reset) 1 else current.page + 1
        homeJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    homeLoading = reset,
                    loadingMore = !reset,
                    homeError = null,
                    homeNotice = fallbackNotice ?: if (reset) null else it.homeNotice,
                    movies = if (reset) emptyList() else it.movies,
                    doubanHotFallbackActive = fallbackNotice != null || it.doubanHotFallbackActive,
                )
            }
            runCatching {
                val latest = _state.value
                val selectedTypeId = latest.selectedCategoryId
                val parentTypeIds = latest.childCategoryIdsForSelectedParent()
                when {
                    selectedTypeId != null -> repository.getMovies(
                        apiLineId = latest.selectedApiLineId,
                        page = nextPage,
                        typeId = selectedTypeId,
                    )
                    parentTypeIds.isNotEmpty() -> repository.getMoviesByTypeIds(
                        apiLineId = latest.selectedApiLineId,
                        page = nextPage,
                        typeIds = parentTypeIds,
                    )
                    latest.selectedParentCategoryId != null -> repository.getMovies(
                        apiLineId = latest.selectedApiLineId,
                        page = nextPage,
                        typeId = latest.selectedParentCategoryId,
                    )
                    latest.isDefaultAllCategorySelection() -> repository.getMovies(
                        apiLineId = latest.selectedApiLineId,
                        page = nextPage,
                        typeId = DEFAULT_ALL_CATEGORY_TYPE_ID,
                    )
                    else -> repository.getMovies(
                        apiLineId = latest.selectedApiLineId,
                        page = nextPage,
                    )
                }
            }.onSuccess { result ->
                _state.update {
                    it.copy(
                        categories = if (result.categories.isNotEmpty()) result.categories else it.categories,
                        movies = if (reset) {
                            result.movies
                        } else {
                            (it.movies + result.movies).distinctBy { movie -> "${movie.apiLineId}-${movie.id}" }
                        },
                        page = result.page,
                        pageCount = result.pageCount,
                        total = result.total,
                        homeLoading = false,
                        loadingMore = false,
                        homeError = if (result.movies.isEmpty() && reset) "当前没有影片" else null,
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        homeLoading = false,
                        loadingMore = false,
                        homeError = error.userMessage(),
                    )
                }
                if (_state.value.categories.isEmpty()) {
                    loadCategoriesOnly()
                }
            }
        }
    }

    private fun loadCategoriesOnly() {
        viewModelScope.launch {
            runCatching { repository.getCategories(apiLineId = _state.value.selectedApiLineId) }
                .onSuccess { categories ->
                    _state.update { it.copy(categories = categories) }
                }
        }
    }

    private suspend fun findPlayableMovie(item: AiRecommendationItem): Movie? {
        val keyword = item.searchKeyword.ifBlank { item.name }.trim()
        if (keyword.isBlank()) return null
        val normalizedKeyword = keyword.normalizeAiMatchText()
        val normalizedName = item.name.normalizeAiMatchText()
        return searchPreferringSelectedLine(keyword, _state.value.selectedApiLineId) { movies ->
            movies.firstOrNull { movie ->
                val candidate = movie.name.normalizeAiMatchText()
                candidate == normalizedKeyword || candidate == normalizedName
            } ?: movies.firstOrNull { movie ->
                val candidate = movie.name.normalizeAiMatchText()
                candidate.isNotBlank() &&
                    (candidate.contains(normalizedKeyword) || normalizedKeyword.contains(candidate))
            } ?: movies.firstOrNull()
        }
    }

    private suspend fun findPlayableDoubanMovie(title: String, apiLineId: String): Movie? {
        val keyword = title.trim()
        if (keyword.isBlank()) return null
        return searchPreferringSelectedLine(keyword, apiLineId) { movies ->
            findBestTitleMatchIndex(keyword, movies.map { it.name })?.let(movies::get)
        }
    }

    /**
     * 先在当前资源站搜；当前站连不上或没匹配到，再所有站一起搜，用第一个匹配上的结果。
     * 返回的 Movie 带着它所在站的 apiLineId，打开详情时要用它。
     */
    private suspend fun searchPreferringSelectedLine(
        keyword: String,
        apiLineId: String,
        pick: (List<Movie>) -> Movie?,
    ): Movie? {
        val primary = try {
            repository.getMovies(apiLineId = apiLineId, page = 1, keyword = keyword).movies
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            emptyList()
        }
        pick(primary)?.let { return it }
        return repository.searchProgressively(apiLineId = apiLineId, page = 1, keyword = keyword)
            .map { update -> pick(update.movies) }
            .firstOrNull { it != null }
    }

    private fun buildAiRecommendationRequest(query: String, excludedNames: List<String>): String {
        val distinctNames = excludedNames
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
        if (distinctNames.isEmpty()) return query
        return buildString {
            append(query)
            append("\n请换一批推荐，不要重复这些作品：")
            append(distinctNames.joinToString("、"))
            append("。")
        }
    }

    private fun loadHistory() {
        viewModelScope.launch {
            runCatching { historyRepository.getHistory() }
                .onSuccess { history ->
                    _state.update { it.copy(historyItems = history) }
                }
        }
    }

    private fun refreshPlaybackHealth() {
        viewModelScope.launch {
            runCatching { playbackHealthRepository.getSnapshot() }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    private fun saveSettings(settings: AppSettings) {
        val previous = settingsWriteJob
        settingsWriteJob = viewModelScope.launch {
            previous?.join()
            runCatching { appSettingsRepository.saveSettings(settings) }
        }
    }

    private fun recordPlaybackIssue(state: TvBoxUiState, issueType: PlaybackIssueType) {
        val key = state.playbackHealthKeyOrNull() ?: return
        viewModelScope.launch {
            runCatching {
                playbackHealthRepository.recordIssue(
                    key = key,
                    issueType = issueType,
                    nowMs = System.currentTimeMillis(),
                )
            }.onSuccess { snapshot ->
                _state.update { it.copy(playbackHealth = snapshot) }
            }
        }
    }

    private fun loadLiveChannels() {
        liveJob?.cancel()
        liveJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    screen = TvScreen.Live,
                    liveLoading = true,
                    liveError = null,
                )
            }
            runCatching { liveRepository.getChannels() }
                .onSuccess { channels ->
                    _state.update {
                        it.copy(
                            liveChannels = channels,
                            liveLoading = false,
                            liveError = if (channels.isEmpty()) "没有可用直播频道" else null,
                        ).withLiveChannel(it.liveChannelIndex)
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            liveLoading = false,
                            liveError = error.userMessage(),
                        )
                    }
                }
        }
    }

    private fun loadPlatformLiveSites() {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        if (serviceUrl.isBlank()) {
            _state.update {
                it.copy(
                    screen = TvScreen.PlatformLive,
                    platformLiveLoading = false,
                    platformLiveError = "测试服务未配置，请使用 TVBOX_PLATFORM_LIVE_SERVICE_URL 构建 APK",
                )
            }
            return
        }
        platformLiveJob?.cancel()
        platformLiveResolveJob?.cancel()
        platformLiveJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    screen = TvScreen.PlatformLive,
                    platformLiveDestination = PlatformLiveDestination.Sites,
                    platformLiveLoading = true,
                    platformLiveLoadingMore = false,
                    platformLiveResolving = false,
                    platformLiveError = null,
                    platformLiveStream = null,
                )
            }
            runCatching { platformLiveRepository.getSites(serviceUrl) }
                .onSuccess { sites ->
                    _state.update {
                        if (it.platformLiveDestination != PlatformLiveDestination.Sites) it else it.copy(
                            platformLiveSites = sites,
                            platformLiveLoading = false,
                            platformLiveError = if (sites.isEmpty()) "没有可用平台直播服务" else null,
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) return@onFailure
                    _state.update {
                        if (it.platformLiveDestination != PlatformLiveDestination.Sites) it else it.copy(
                            platformLiveLoading = false,
                            platformLiveError = error.userMessage(),
                        )
                    }
                }
        }
    }

    private fun loadPlatformLiveFavorites() {
        viewModelScope.launch {
            platformLiveFavoritesMutex.withLock {
                runCatching { platformLiveFavoritesRepository.getFavorites() }
                    .onSuccess { favorites ->
                        _state.update { current ->
                            if (current.platformLiveDestination == PlatformLiveDestination.Favorites) {
                                current.copy(platformLiveFavorites = favorites, platformLiveRooms = favorites, platformLiveFavoriteError = null)
                            } else {
                                current.copy(platformLiveFavorites = favorites, platformLiveFavoriteError = null)
                            }
                        }
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        _state.update { it.copy(platformLiveFavoriteError = error.userMessage()) }
                    }
            }
        }
    }

    private fun loadPlatformLiveCategories(site: PlatformLiveSite) {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        if (serviceUrl.isBlank()) return
        platformLiveJob?.cancel()
        platformLiveJob = viewModelScope.launch {
            _state.update {
                if (it.platformLiveSelectedSite?.id != site.id) it else {
                    it.copy(platformLiveLoading = true, platformLiveError = null)
                }
            }
            runCatching { platformLiveRepository.getCategoryTree(serviceUrl, site.id) }
                .onSuccess { tree ->
                    _state.update {
                        if (it.platformLiveSelectedSite?.id != site.id) it else {
                            it.copy(
                                platformLiveDestination = PlatformLiveDestination.ParentCategories,
                                platformLiveParentCategories = tree.parentCategories,
                                platformLiveSelectedParentCategory = null,
                                platformLiveCategories = tree.categories,
                                platformLiveLoading = false,
                                platformLiveError = if (tree.parentCategories.isEmpty()) "没有可用直播大分类" else null,
                            )
                        }
                    }
                }
                .onFailure { error ->
                    _state.update {
                        if (it.platformLiveSelectedSite?.id != site.id) it else {
                            it.copy(platformLiveLoading = false, platformLiveError = error.userMessage())
                        }
                    }
                }
        }
    }

    private fun loadPlatformLiveRooms(category: PlatformLiveCategory, reset: Boolean) {
        val state = _state.value
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        val site = state.platformLiveSelectedSite ?: return
        if (serviceUrl.isBlank()) return
        val page = if (reset) 1 else state.platformLiveRoomPage + 1
        platformLiveJob?.cancel()
        platformLiveJob = viewModelScope.launch {
            _state.update {
                if (it.platformLiveSelectedCategory?.id != category.id) it else {
                    if (reset) {
                        it.copy(platformLiveLoading = true, platformLiveLoadingMore = false, platformLiveError = null)
                    } else {
                        it.copy(platformLiveLoadingMore = true, platformLiveError = null)
                    }
                }
            }
            runCatching { platformLiveRepository.getRooms(serviceUrl, site.id, category.id, page) }
                .onSuccess { result ->
                    _state.update {
                        if (it.platformLiveSelectedCategory?.id != category.id) it else {
                            val rooms = if (reset) {
                                result.rooms
                            } else {
                                (it.platformLiveRooms + result.rooms).distinctBy { room -> room.id }
                            }
                            val previousCount = it.platformLiveRooms.size
                            it.copy(
                                platformLiveRooms = rooms,
                                // 加载更多后光标落在新加载的第一个房间（原来“加载更多”的位置），而不是跳回第一张卡片
                                platformLiveRoomIndex = when {
                                    reset -> it.platformLiveRoomIndex
                                    rooms.size > previousCount -> previousCount
                                    else -> rooms.lastIndex.coerceAtLeast(0)
                                },
                                platformLiveRoomPage = result.page,
                                platformLiveRoomPageCount = result.pageCount,
                                platformLiveLoading = false,
                                platformLiveLoadingMore = false,
                                platformLiveError = if (rooms.isEmpty()) "这个分类暂时没有正在直播的房间" else null,
                            )
                        }
                    }
                }
                .onFailure { error ->
                    _state.update {
                        if (it.platformLiveSelectedCategory?.id != category.id) it else {
                            it.copy(
                                platformLiveLoading = false,
                                platformLiveLoadingMore = false,
                                platformLiveError = error.userMessage(),
                            )
                        }
                    }
                }
        }
    }

    private fun resolvePlatformLiveRoom(
        forceRefresh: Boolean = false,
        candidateIndex: Int = 0,
        isRecovery: Boolean = false,
    ) {
        val serviceUrl = BuildConfig.PLATFORM_LIVE_SERVICE_URL
        val state = _state.value
        val room = state.platformLiveRooms.getOrNull(state.platformLiveRoomIndex) ?: return
        if (serviceUrl.isBlank()) return
        if (!isRecovery) {
            platformLiveRecoveryCount = 0
            platformLiveRecoveryInProgress = false
        }
        platformLiveResolveJob?.cancel()
        platformLiveResolveJob = viewModelScope.launch {
            _state.update {
                if (it.platformLiveDestination != PlatformLiveDestination.Player ||
                    it.platformLiveRooms.getOrNull(it.platformLiveRoomIndex)?.id != room.id
                ) {
                    it
                } else {
                    it.copy(platformLiveResolving = true, platformLiveError = null, platformLiveStream = null)
                }
            }
            runCatching { platformLiveRepository.resolve(serviceUrl, room, forceRefresh) }
                .onSuccess { stream ->
                    _state.update {
                        if (it.platformLiveDestination != PlatformLiveDestination.Player ||
                            it.platformLiveRooms.getOrNull(it.platformLiveRoomIndex)?.id != room.id
                        ) {
                            it
                        } else {
                            it.copy(
                                platformLiveResolving = false,
                                platformLiveError = null,
                                platformLiveStream = stream.withActiveCandidate(candidateIndex),
                            )
                        }
                    }
                    platformLiveRecoveryInProgress = false
                }
                .onFailure { error ->
                    _state.update {
                        if (it.platformLiveDestination != PlatformLiveDestination.Player ||
                            it.platformLiveRooms.getOrNull(it.platformLiveRoomIndex)?.id != room.id
                        ) {
                            it
                        } else {
                            it.copy(
                                platformLiveResolving = false,
                                platformLiveStream = null,
                                platformLiveError = error.userMessage(),
                            )
                        }
                    }
                    platformLiveRecoveryInProgress = false
                }
        }
    }

    private fun resolveHistoryPosition(movie: Movie, item: WatchHistoryItem): Pair<Int, Int> {
        val sourceIndexByUrl = movie.playSources.indexOfFirst { source ->
            source.episodes.any { episode -> episode.url == item.episodeUrl }
        }
        val sourceIndex = when {
            sourceIndexByUrl >= 0 -> sourceIndexByUrl
            item.sourceIndex in movie.playSources.indices -> item.sourceIndex
            else -> movie.preferredSourceIndex()
        }.coerceAtLeast(0)

        val episodes = movie.playSources.getOrNull(sourceIndex)?.episodes.orEmpty()
        val episodeIndexByUrl = episodes.indexOfFirst { it.url == item.episodeUrl }
        val episodeIndex = when {
            episodeIndexByUrl >= 0 -> episodeIndexByUrl
            item.episodeIndex in episodes.indices -> item.episodeIndex
            else -> 0
        }.coerceAtLeast(0)

        return sourceIndex to episodeIndex
    }

    private fun resolveBestPlaybackSourceIndex(
        state: TvBoxUiState,
        movie: Movie,
        requestedSourceIndex: Int,
        episodeIndex: Int,
    ): Int {
        val safeRequestedSourceIndex = requestedSourceIndex.coerceIn(
            0,
            movie.playSources.lastIndex.coerceAtLeast(0),
        )
        if (!state.appSettings.playbackAgentAutoSwitchEnabled) {
            return safeRequestedSourceIndex
        }
        return playbackAgent.selectBestSource(
            movie = movie,
            requestedSourceIndex = safeRequestedSourceIndex,
            episodeIndex = episodeIndex,
            healthSnapshot = state.playbackHealth,
        )?.sourceIndex ?: safeRequestedSourceIndex
    }

    override fun onCleared() {
        closePhoneSearchDialog()
        aiConfigServer?.stop()
        aiConfigServer = null
        aiPromptsServer?.stop()
        aiPromptsServer = null
        videoApiConfigServer?.stop()
        videoApiConfigServer = null
        super.onCleared()
    }
}

private fun Throwable.userMessage(): String {
    return localizedMessage?.takeIf { it.isNotBlank() } ?: "网络请求失败，请稍后重试"
}

private fun TvBoxUiState.childCategoryIdsForSelectedParent(): List<Int> {
    val parentId = selectedParentCategoryId ?: return emptyList()
    return categories
        .filter { it.parentId == parentId }
        .map { it.id }
}

private fun TvBoxUiState.isDefaultAllCategorySelection(): Boolean {
    return selectedParentCategoryId == null && selectedCategoryId == null
}

private fun TvBoxUiState.playbackHealthKeyOrNull(): String? {
    val movie = detailMovie ?: return null
    val source = movie.playSources.getOrNull(playerSourceIndex) ?: return null
    if (source.episodes.getOrNull(playerEpisodeIndex)?.url.isNullOrBlank()) return null
    return playbackHealthKey(
        movieId = movie.id,
        episodeIndex = playerEpisodeIndex,
        source = source,
    )
}

private fun AppSettings.userAiRequestConfigOrNull(): AiRequestConfig? {
    val apiKey = aiApiKey.trim()
    if (apiKey.isBlank()) return null
    val provider = AiProviders.find(aiProviderId)
    return AiRequestConfig(
        chatCompletionsUrl = provider.chatCompletionsUrl,
        model = aiModelName.trim().ifBlank { provider.defaultModel },
        apiKey = apiKey,
    )
}

private fun String.normalizeAiMatchText(): String {
    return lowercase().filter { it.isLetterOrDigit() }
}

private fun normalizeMacCmsApiUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) &&
        !trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
    if (withoutQuery.length <= "http://".length) return null
    return "$withoutQuery/"
}

private fun customVideoApiLineId(baseUrl: String): String {
    return "custom_" + Integer.toUnsignedString(baseUrl.lowercase().hashCode(), 36)
}

private const val DEFAULT_ALL_CATEGORY_TYPE_ID = 13
private const val BILIBILI_SITE_ID = "bilibili"

/** 点赞数 / 收藏数 ±1；“1.2万”这种已经取整的文字不改。 */
internal fun adjustCount(text: String, delta: Int): String =
    text.toIntOrNull()?.let { (it + delta).coerceAtLeast(0).toString() } ?: text
private const val BILIBILI_POLL_INTERVAL_MS = 2_000L
private const val BILIBILI_QR_MAX_ROUNDS = 5 // 二维码约 3 分钟过期，最多自动换 5 次
private const val PLATFORM_LIVE_RETRY_PER_LINE = 2
private const val PLATFORM_LIVE_SECOND_RETRY_DELAY_MS = 1_000L

private class DefaultAppUpdateRepositoryPlaceholder : AppUpdateRepository {
    override suspend fun checkForUpdate(currentVersionCode: Long): AppUpdate? = null
    override suspend fun downloadUpdate(update: AppUpdate, onProgress: (Int) -> Unit): java.io.File {
        error("AppUpdateRepository is not configured")
    }
}

private class DefaultAppSettingsRepositoryPlaceholder : AppSettingsRepository {
    override suspend fun getSettings(): AppSettings = AppSettings()
    override suspend fun saveSettings(settings: AppSettings): AppSettings = settings
}

private class DefaultPlaybackHealthRepositoryPlaceholder : PlaybackHealthRepository {
    override suspend fun getSnapshot(): PlaybackHealthSnapshot = PlaybackHealthSnapshot()
    override suspend fun recordIssue(
        key: String,
        issueType: PlaybackIssueType,
        nowMs: Long,
    ): PlaybackHealthSnapshot = PlaybackHealthSnapshot()

    override suspend fun recordSuccess(key: String, nowMs: Long): PlaybackHealthSnapshot = PlaybackHealthSnapshot()

    override suspend fun clear(): PlaybackHealthSnapshot = PlaybackHealthSnapshot()
}
