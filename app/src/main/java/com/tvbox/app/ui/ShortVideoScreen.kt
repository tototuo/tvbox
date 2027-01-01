package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import coil.compose.AsyncImage
import com.tvbox.app.data.ShortVideoItem
import com.tvbox.app.data.ShortVideoPlay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.ShortcutKeyLabel
import com.tvbox.app.ui.components.tvFocusScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tvbox.app.data.ShortVideoComment
import com.tvbox.app.data.ShortVideoPlatform
import com.tvbox.app.data.ShortVideoStreamCache
import com.tvbox.app.data.ShortVideoPreflight
import com.tvbox.app.domain.LiveDanmakuMessage
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxHeight

private const val SHORT_VIDEO_SEEK_MS = 10_000L
private const val SHORT_VIDEO_HINT_MS = 4_000L

/**
 * 短视频（小红书）：上下键切换视频，左右键快退 / 快进 5 秒，确认键显示视频信息，播放键暂停 / 继续，
 * 快进 / 快退键调倍速，红键或长按确认点赞，黄键收藏；播完自动下一条；返回键回平台选择。
 */
@Composable
fun ShortVideoScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    BackHandler { actions.goBack() }
    AccountLoginDialogs(state, actions)
    if (state.shortVideoPlayerActive && state.shortVideos.isNotEmpty()) {
        ShortVideoPlayer(state, actions)
    } else {
        ShortVideoBrowserScreen(state, actions)
    }
}

/**
 * 短视频浏览页（4 列 16:9 卡片网格，与平台直播风格一致）：
 * - 顶栏左侧：平台切换 Tab（B站 / 小红书 / 抖音），或 UP 主主页标题；
 * - 顶栏右上角：搜索、历史（B站）、换一换、账号管理；
 * - 统一承载推荐流网格、搜索结果网格与 UP 主作品网格，点击卡片进入全屏连刷。
 */
@Composable
private fun ShortVideoBrowserScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val platform = state.shortVideoPlatform
    val authorMode = state.shortVideoAuthorMode
    val searchMode = state.shortVideoSearchVisible
    var accountsVisible by remember { mutableStateOf(false) }
    var searchText by remember(state.shortVideoSearchQuery) { mutableStateOf(state.shortVideoSearchQuery) }
    val gridState = rememberLazyGridState()
    val historyListState = rememberLazyListState()
    var historySelectedIndex by remember { mutableIntStateOf(0) }
    val searchInputFocus = remember { FocusRequester() }
    val firstTabFocus = remember { FocusRequester() }

    if (accountsVisible && !state.xhsLoginDialogVisible && !state.bilibiliLoginDialogVisible && !state.douyinLoginDialogVisible) {
        PlatformLiveAccountsDialog(state, actions, onDismiss = { accountsVisible = false })
    }

    LaunchedEffect(Unit) {
        if (!searchMode && authorMode == null) {
            runCatching { firstTabFocus.requestFocus() }
        }
    }
    LaunchedEffect(searchMode) {
        if (searchMode && state.shortVideoSearchResults.isEmpty()) {
            runCatching { searchInputFocus.requestFocus() }
        }
    }
    LaunchedEffect(state.shortVideoHistoryVisible) {
        if (state.shortVideoHistoryVisible) {
            historySelectedIndex = 0
            historyListState.scrollToItem(0)
        }
    }

    val activeItems = if (searchMode) state.shortVideoSearchResults else state.shortVideos
    val activeLoading = if (searchMode) state.shortVideoSearchLoading else state.shortVideoLoading
    val activeError = if (searchMode) state.shortVideoSearchError else state.shortVideoError

    LaunchedEffect(gridState, activeItems.size, searchMode, authorMode?.authorId) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last ->
                if (activeItems.isNotEmpty() && last >= activeItems.size - 8) {
                    if (searchMode) {
                        actions.searchShortVideos(state.shortVideoSearchQuery, append = true)
                    } else {
                        actions.loadMoreShortVideos()
                    }
                }
            }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                // 搜索输入态不拦截数字键，允许输入数字关键词；其余状态按 1/2/3 快速切换短视频平台
                if (searchMode || state.shortVideoHistoryVisible) return@onPreviewKeyEvent false
                val digit = when (event.nativeKeyEvent.keyCode) {
                    in AndroidKeyEvent.KEYCODE_1..AndroidKeyEvent.KEYCODE_9 ->
                        event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_0
                    in AndroidKeyEvent.KEYCODE_NUMPAD_1..AndroidKeyEvent.KEYCODE_NUMPAD_9 ->
                        event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0
                    else -> return@onPreviewKeyEvent false
                }
                val target = ShortVideoPlatform.all.getOrNull(digit - 1) ?: return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyUp) {
                    actions.openShortVideoPlatform(target)
                }
                true
            },
    ) {
        PageSurface { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 28.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 顶栏：左侧平台 Tab（或 UP 主主页标题），右侧搜索 / 历史 / 换一换 / 账号
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (authorMode != null && !searchMode) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ShortVideoControlButton(
                                text = "← 返回",
                                onClick = { actions.exitShortVideoAuthorFeed() },
                            )
                            Text(
                                text = "@${authorMode.authorName} · TA 的主页",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "短视频",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            ShortVideoPlatform.all.forEachIndexed { idx, p ->
                                ShortVideoControlButton(
                                    text = p.displayName,
                                    active = p == platform,
                                    shortcutKey = idx + 1,
                                    onClick = { actions.openShortVideoPlatform(p) },
                                    modifier = if (idx == 0) Modifier.focusRequester(firstTabFocus) else Modifier,
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShortVideoControlButton(
                            text = if (searchMode) "关闭搜索" else "搜索",
                            active = searchMode,
                            onClick = {
                                if (searchMode) actions.closeShortVideoSearch()
                                else actions.openShortVideoSearch()
                            },
                        )
                        if (platform.supportsHistoryList && !searchMode) {
                            ShortVideoControlButton(
                                text = "历史",
                                active = state.shortVideoHistoryVisible,
                                onClick = { actions.toggleShortVideoHistory() },
                            )
                        }
                        if (!searchMode && authorMode == null) {
                            ShortVideoControlButton(
                                text = "换一换",
                                onClick = { actions.refreshShortVideoFeed() },
                            )
                        }
                        ShortVideoControlButton(
                            text = "账号",
                            onClick = { accountsVisible = true },
                        )
                    }
                }

                // 搜索栏（点击右上角「搜索」展开）
                if (searchMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchInputFocus),
                            singleLine = true,
                            placeholder = { Text("搜索${platform.displayName}视频或 UP 主...") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { actions.searchShortVideos(searchText, append = false) }),
                        )
                        ShortVideoControlButton(
                            text = "搜索",
                            active = true,
                            onClick = { actions.searchShortVideos(searchText, append = false) },
                        )
                    }
                }

                // 主体内容：登录前置检查 / 加载态 / 空态 / 4 列视频卡片网格
                val preflight = if (!searchMode) platform.preflightStatus(state.xhsLogin, state.xhsLoginError) else null
                when {
                    preflight is ShortVideoPreflight.Loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LoadingState(text = preflight.message)
                        }
                    }
                    preflight is ShortVideoPreflight.Error -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(preflight.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (preflight.retryable) {
                                    SettingsActionButton(text = "重试", onClick = { actions.openShortVideoPlatform(platform) })
                                }
                            }
                        }
                    }
                    preflight is ShortVideoPreflight.NeedLogin -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(preflight.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SettingsActionButton(text = preflight.buttonText, onClick = actions::openXhsLoginDialog)
                            }
                        }
                    }
                    activeLoading && activeItems.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LoadingState(text = if (searchMode) "正在搜索..." else platform.loadingFeedText)
                        }
                    }
                    activeError != null && activeItems.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(activeError, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SettingsActionButton(
                                    text = "重试",
                                    onClick = {
                                        if (searchMode) actions.searchShortVideos(searchText, append = false)
                                        else actions.loadMoreShortVideos()
                                    },
                                )
                            }
                        }
                    }
                    searchMode && activeItems.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("输入关键词搜索${platform.displayName}视频", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            gridItemsIndexed(activeItems, key = { idx, item -> "${item.id}_$idx" }) { index, item ->
                                ShortVideoGridCard(
                                    item = item,
                                    onClick = {
                                        if (searchMode) actions.playShortVideoSearchResult(index)
                                        else actions.playShortVideoAt(index)
                                    },
                                )
                            }
                            if (activeLoading) {
                                item(span = { GridItemSpan(4) }, key = "grid_loading_more") {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.shortVideoHistoryVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000))
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                        val list = state.shortVideoHistory
                        when (event.nativeKeyEvent.keyCode) {
                            AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                                if (list.isNotEmpty()) {
                                    historySelectedIndex = (historySelectedIndex - 1).coerceAtLeast(0)
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (list.isNotEmpty()) {
                                    historySelectedIndex = (historySelectedIndex + 1).coerceAtMost(list.lastIndex)
                                    if (historySelectedIndex >= list.size - 4) actions.loadMoreShortVideoHistory()
                                }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> {
                                list.getOrNull(historySelectedIndex)?.let(actions::playShortVideoItem)
                                true
                            }
                            AndroidKeyEvent.KEYCODE_BACK, AndroidKeyEvent.KEYCODE_MENU -> {
                                actions.closeShortVideoHistory()
                                true
                            }
                            else -> false
                        }
                    },
            ) {
                LaunchedEffect(historySelectedIndex) {
                    if (state.shortVideoHistory.isNotEmpty()) {
                        historyListState.animateScrollToItem(historySelectedIndex.coerceIn(0, state.shortVideoHistory.lastIndex))
                    }
                }
                ShortVideoHistoryDrawer(
                    state = state,
                    listState = historyListState,
                    selectedIndex = historySelectedIndex,
                    currentVideoId = "",
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            }
        }
    }
}

@Composable
private fun ShortVideoGridCard(
    item: ShortVideoItem,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusScale(shape = shape)
            .clip(shape)
            .background(if (focused) Color(0xFF253042) else Color(0xFF151A22))
            .then(
                if (focused) Modifier.border(2.dp, Color(0xFF7AE2BA), shape)
                else Modifier,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(bottom = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color(0xFF0E1117)),
        ) {
            if (item.cover.isNotBlank()) {
                AsyncImage(
                    model = item.cover,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (item.duration.isNotBlank()) {
                Text(
                    text = item.duration,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xB3000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (item.likes.isNotBlank()) {
                Text(
                    text = item.likes,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xB3000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        Text(
            text = item.title.ifBlank { "未命名视频" },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (item.author.isNotBlank()) "@${item.author}" else " ",
                modifier = Modifier.weight(1f),
                color = Color(0xFF9FB0C8),
                style = MaterialTheme.typography.labelMedium,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.publishTime.isNotBlank()) {
                Text(
                    text = item.publishTime,
                    color = Color(0xFF8896AC),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ShortVideoSourceCard(
    title: String,
    subtitle: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.medium
    val disabled = label.isNotBlank()
    Column(
        modifier = modifier
            .height(136.dp)
            .tvFocusScale(shape = shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .background(if (focused) Color(0xFF252525) else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .focusable()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = if (disabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (disabled) {
                Text(
                    text = label,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x33FFFFFF))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Text(
            text = subtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShortVideoMessage(
    platform: ShortVideoPlatform,
    message: String,
    buttonText: String?,
    onClick: (() -> Unit)?,
) {
    val focus = remember { FocusRequester() }
    PageSurface { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("短视频 · ${platform.displayName}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                text = message,
                modifier = Modifier.padding(top = 10.dp, bottom = 20.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (buttonText != null && onClick != null) {
                SettingsActionButton(text = buttonText, onClick = onClick, modifier = Modifier.focusRequester(focus))
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ShortVideoPlayer(state: TvBoxUiState, actions: TvBoxViewModel) {
    KeepScreenOnWhileVisible()
    val context = LocalContext.current
    val item = state.shortVideos.getOrNull(state.shortVideoIndex)
    val play = state.shortVideoPlay
    val platform = state.shortVideoPlatform
    val autoNextEnabled by rememberUpdatedState(state.appSettings.shortVideoAutoNext)
    val streamHeaders = remember(platform) {
        mapOf(
            "Referer" to platform.referer,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        )
    }
    val player = remember(platform) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    ShortVideoStreamCache.dataSourceFactory(context, streamHeaders),
                ),
            )
            .build()
            .apply {
                playWhenReady = true
                repeatMode = Player.REPEAT_MODE_OFF
            }
    }
    // 后台预缓存下一条短视频前 2MB 数据流（DASH 同时预缓存 512KB 音轨），切下一条几乎 0 等待起播
    LaunchedEffect(state.shortVideoPrefetchPlay?.url, state.shortVideoPrefetchPlay?.audioUrl, platform) {
        val nextPlay = state.shortVideoPrefetchPlay ?: return@LaunchedEffect
        if (nextPlay.url.isBlank() || nextPlay.url == play?.url) return@LaunchedEffect
        val headers = if (nextPlay.headers.isNotEmpty()) nextPlay.headers else streamHeaders
        ShortVideoStreamCache.precache(context, nextPlay.url, headers)
        if (nextPlay.audioUrl.isNotBlank()) {
            ShortVideoStreamCache.precache(context, nextPlay.audioUrl, headers, maxBytes = 512L * 1024L)
        }
    }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var paused by remember { mutableStateOf(false) }
    val session = rememberPlaybackSession()
    BindPlaybackSession(session, player) {
        paused = true
    }
    var seekHint by remember { mutableStateOf("") }
    var seekHintCount by remember { mutableIntStateOf(0) }
    var hintVisible by remember { mutableStateOf(true) }
    var speedIndex by remember { mutableIntStateOf(0) } // 倍速，换视频后保持
    var okLongPressHandled by remember { mutableStateOf(false) }
    var redLongPressHandled by remember { mutableStateOf(false) }
    var danmakuSettingsVisible by remember { mutableStateOf(false) }
    var moreDrawerVisible by remember { mutableStateOf(false) }
    var videoLineIndex by remember(play?.url, play?.audioUrl) { mutableIntStateOf(0) }
    var audioLineIndex by remember(play?.url, play?.audioUrl) { mutableIntStateOf(0) }
    var failoverResumeMs by remember(play?.url, play?.audioUrl) { mutableLongStateOf(0L) }
    var controlsInteractive by remember { mutableStateOf(false) }
    var scrubPreviewMs by remember { mutableStateOf<Long?>(null) }
    var lastSeekEventTime by remember { mutableLongStateOf(Long.MIN_VALUE) }
    val controlBarFirstFocus = remember { FocusRequester() }
    val historyListState = rememberLazyListState()
    var historySelectedIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.shortVideoHistoryVisible) {
        if (state.shortVideoHistoryVisible) {
            historySelectedIndex = 0
            historyListState.scrollToItem(0)
        }
    }
    val danmakuEnabled = platform.supportsDanmaku && state.appSettings.platformLiveDanmakuEnabled
    val danmakuFlow = remember(item?.id) {
        MutableSharedFlow<LiveDanmakuMessage>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
    // 按视频播放进度同步发射时间轴弹幕；快进/快退时自动重新定位指针
    LaunchedEffect(item?.id, state.shortVideoDanmaku, danmakuEnabled) {
        val list = state.shortVideoDanmaku
        if (!danmakuEnabled || list.isEmpty()) return@LaunchedEffect
        var nextIndex = list.indexOfFirst { it.timeMs >= positionMs }.let { if (it < 0) list.size else it }
        var lastPos = positionMs
        var nextMsgId = 1L
        snapshotFlow { positionMs to paused }.collect { (pos, isPaused) ->
            if (isPaused) return@collect
            if (pos < lastPos || pos - lastPos > 3_000L) {
                nextIndex = list.indexOfFirst { it.timeMs >= pos }.let { if (it < 0) list.size else it }
            }
            lastPos = pos
            var emitted = 0
            while (nextIndex < list.size && list[nextIndex].timeMs <= pos) {
                val entry = list[nextIndex++]
                if (emitted < 5) {
                    danmakuFlow.tryEmit(LiveDanmakuMessage(id = nextMsgId++, sender = "", text = entry.text))
                    emitted++
                }
            }
        }
    }
    val commentsListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 评论滚到最后几条时自动加载下一页
    LaunchedEffect(commentsListState, state.shortVideoComments.size) {
        snapshotFlow { commentsListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last ->
                if (state.shortVideoCommentsVisible && last >= state.shortVideoComments.size - 3) actions.loadMoreShortVideoComments()
            }
    }
    // 底部视频信息：平时自动隐藏，按确认 / 换视频 / 点赞收藏 / 调倍速时显示几秒，暂停时一直显示
    var infoVisible by remember { mutableStateOf(true) }
    var infoShowCount by remember { mutableIntStateOf(0) }
    fun showInfo() {
        infoVisible = true
        infoShowCount++
    }
    val focus = remember { FocusRequester() }
    var wasCommentsVisible by remember { mutableStateOf(false) }
    LaunchedEffect(state.shortVideoCommentsVisible) {
        if (state.shortVideoCommentsVisible) {
            wasCommentsVisible = true
            controlsInteractive = false
            infoVisible = false
            commentsListState.scrollToItem(0)
        } else if (wasCommentsVisible) {
            wasCommentsVisible = false
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(infoShowCount, controlsInteractive) {
        delay(if (controlsInteractive) 6_000L else SHORT_VIDEO_HINT_MS)
        infoVisible = false
        if (controlsInteractive) {
            controlsInteractive = false
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(controlsInteractive) {
        if (controlsInteractive) {
            infoVisible = true
            infoShowCount++
            runCatching { controlBarFirstFocus.requestFocus() }
        }
    }
    LaunchedEffect(state.shortVideoIndex, state.shortVideoAuthorMode) {
        controlsInteractive = false
        scrubPreviewMs = null
        showInfo()
    }
    LaunchedEffect(play?.liked, play?.coined, play?.collected) { showInfo() }
    BackHandler(enabled = moreDrawerVisible) {
        moreDrawerVisible = false
        runCatching { focus.requestFocus() }
    }
    BackHandler(enabled = controlsInteractive && !moreDrawerVisible) {
        controlsInteractive = false
        infoVisible = false
        runCatching { focus.requestFocus() }
    }

    val currentItemState by rememberUpdatedState(item)
    val currentPlayState by rememberUpdatedState(play)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val activePlay = currentPlayState
                if (activePlay != null) {
                    val videoUrls = listOf(activePlay.url) + activePlay.backupUrls
                    val audioUrls = if (activePlay.audioUrl.isNotBlank()) {
                        listOf(activePlay.audioUrl) + activePlay.audioBackupUrls
                    } else {
                        emptyList()
                    }
                    val curPos = runCatching { player.currentPosition }.getOrDefault(positionMs).coerceAtLeast(0L)
                    if (videoLineIndex + 1 < videoUrls.size) {
                        failoverResumeMs = curPos
                        videoLineIndex += 1
                        seekHint = "切换备用线路 (${videoLineIndex + 1}/${videoUrls.size})"
                        seekHintCount++
                        return
                    }
                    if (audioLineIndex + 1 < audioUrls.size) {
                        failoverResumeMs = curPos
                        audioLineIndex += 1
                        seekHint = "切换备用音轨 (${audioLineIndex + 1}/${audioUrls.size})"
                        seekHintCount++
                        return
                    }
                }
                actions.onShortVideoPlaybackError()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && session.canPlay) {
                    currentItemState?.let { endedItem ->
                        val dur = player.duration.coerceAtLeast(durationMs)
                        actions.saveShortVideoProgress(endedItem, dur, dur, completed = true)
                    }
                    if (autoNextEnabled) {
                        actions.switchShortVideo(1)
                    } else {
                        player.seekTo(0L)
                        player.play()
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    // 切走视频或退出短视频页时保存当前进度（所有平台本地记忆 + B站同步云端）
    DisposableEffect(item?.id) {
        val trackedItem = item
        onDispose {
            if (trackedItem != null) {
                val pos = runCatching { player.currentPosition }.getOrDefault(positionMs).coerceAtLeast(0L)
                val dur = runCatching { player.duration }.getOrDefault(durationMs).coerceAtLeast(0L)
                actions.saveShortVideoProgress(trackedItem, pos, dur)
            }
        }
    }
    LaunchedEffect(play?.url, play?.audioUrl, videoLineIndex, audioLineIndex) {
        if (play == null) {
            player.stop()
            return@LaunchedEffect
        }
        val videoUrls = listOf(play.url) + play.backupUrls
        val activeVideoUrl = videoUrls.getOrElse(videoLineIndex) { play.url }
        if (play.audioUrl.isNotBlank()) {
            val audioUrls = listOf(play.audioUrl) + play.audioBackupUrls
            val activeAudioUrl = audioUrls.getOrElse(audioLineIndex) { play.audioUrl }
            val headers = play.headers.ifEmpty { streamHeaders }
            val progressiveFactory = ProgressiveMediaSource.Factory(
                ShortVideoStreamCache.dataSourceFactory(context, headers),
            )
            val videoSource = progressiveFactory.createMediaSource(MediaItem.fromUri(activeVideoUrl))
            val audioSource = progressiveFactory.createMediaSource(MediaItem.fromUri(activeAudioUrl))
            player.setMediaSource(MergingMediaSource(videoSource, audioSource))
        } else {
            player.setMediaItem(MediaItem.fromUri(activeVideoUrl))
        }
        val isFailover = videoLineIndex > 0 || audioLineIndex > 0
        val resumeMs = if (isFailover) failoverResumeMs else play.resumePositionMs
        if (resumeMs >= 3_000L) {
            player.seekTo(resumeMs)
            positionMs = resumeMs
            if (!isFailover) {
                seekHint = "已续播至 ${formatClock(resumeMs)}"
                seekHintCount++
            }
        } else if (!isFailover) {
            positionMs = 0L
        }
        player.prepare()
        session.play(player)
        if (!session.canPlay) session.preparePlayback(player)
        paused = !player.playWhenReady
    }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition
            durationMs = player.duration.coerceAtLeast(0L)
            delay(500)
        }
    }
    LaunchedEffect(seekHintCount) {
        if (seekHintCount == 0) return@LaunchedEffect
        delay(1_200)
        seekHint = ""
    }
    LaunchedEffect(Unit) {
        runCatching { focus.requestFocus() }
        delay(SHORT_VIDEO_HINT_MS)
        hintVisible = false
    }

    fun changeSpeed(delta: Int) {
        speedIndex = (speedIndex + delta).mod(SHORT_VIDEO_SPEEDS.size)
        player.setPlaybackSpeed(SHORT_VIDEO_SPEEDS[speedIndex])
        seekHint = "倍速 ${formatSpeed(SHORT_VIDEO_SPEEDS[speedIndex])}"
        seekHintCount++
        showInfo()
    }

    fun stepScrub(direction: Int, repeatCount: Int, eventTime: Long) {
        if (repeatCount > 0 && lastSeekEventTime != Long.MIN_VALUE && eventTime - lastSeekEventTime < 150L) return
        lastSeekEventTime = eventTime
        val stepMs = when {
            repeatCount < 5 -> SHORT_VIDEO_SEEK_MS
            repeatCount < 13 -> 30_000L
            else -> 60_000L
        }
        val base = scrubPreviewMs ?: player.currentPosition
        val maxDur = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (base + direction * stepMs).coerceIn(0L, maxDur)
        scrubPreviewMs = target
        val dirLabel = if (direction > 0) "快进" else "快退"
        val stepTag = if (repeatCount >= 5) " (+${stepMs / 1000}s)" else ""
        seekHint = if (durationMs > 0) "$dirLabel$stepTag  ${formatClock(target)} / ${formatClock(durationMs)}" else "$dirLabel  ${formatClock(target)}"
        seekHintCount++
        showInfo()
    }

    fun commitScrub() {
        val target = scrubPreviewMs ?: return
        scrubPreviewMs = null
        lastSeekEventTime = Long.MIN_VALUE
        player.seekTo(target)
    }

    fun togglePlayPause() {
        if (player.playWhenReady) session.pause(player) else session.play(player)
        paused = !player.playWhenReady
        showInfo()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (moreDrawerVisible || danmakuSettingsVisible) {
                    return@onPreviewKeyEvent false
                }
                val code = event.nativeKeyEvent.keyCode
                // 评论区打开时焦点锁定在评论区，只响应返回键、上下滚动与播放/暂停，屏蔽其余操作
                if (state.shortVideoCommentsVisible) {
                    if (code == AndroidKeyEvent.KEYCODE_BACK ||
                        code == AndroidKeyEvent.KEYCODE_ESCAPE ||
                        code == AndroidKeyEvent.KEYCODE_VOLUME_UP ||
                        code == AndroidKeyEvent.KEYCODE_VOLUME_DOWN ||
                        code == AndroidKeyEvent.KEYCODE_VOLUME_MUTE
                    ) {
                        return@onPreviewKeyEvent false
                    }
                    if (code == AndroidKeyEvent.KEYCODE_DPAD_UP || code == AndroidKeyEvent.KEYCODE_DPAD_DOWN) {
                        if (event.type == KeyEventType.KeyDown) {
                            val maxIndex = state.shortVideoComments.size.coerceAtLeast(0)
                            val target = if (code == AndroidKeyEvent.KEYCODE_DPAD_UP) {
                                (commentsListState.firstVisibleItemIndex - 1).coerceAtLeast(0)
                            } else {
                                (commentsListState.firstVisibleItemIndex + 1).coerceAtMost(maxIndex)
                            }
                            scope.launch { commentsListState.animateScrollToItem(target) }
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (code == AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        code == AndroidKeyEvent.KEYCODE_MEDIA_PLAY ||
                        code == AndroidKeyEvent.KEYCODE_MEDIA_PAUSE
                    ) {
                        if (event.type == KeyEventType.KeyUp) {
                            when (code) {
                                AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> session.play(player)
                                AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> session.pause(player)
                                else -> if (player.playWhenReady) session.pause(player) else session.play(player)
                            }
                            paused = !player.playWhenReady
                        }
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent true
                }
                // 底部控制栏处于交互状态时，左右键和确认键交给按钮自己处理；上键收起控制栏
                if (controlsInteractive && !state.shortVideoHistoryVisible && !state.shortVideoCommentsVisible) {
                    if (code == AndroidKeyEvent.KEYCODE_DPAD_LEFT ||
                        code == AndroidKeyEvent.KEYCODE_DPAD_RIGHT ||
                        code == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                        code == AndroidKeyEvent.KEYCODE_ENTER
                    ) {
                        if (event.type == KeyEventType.KeyDown) showInfo()
                        return@onPreviewKeyEvent false
                    }
                    if (code == AndroidKeyEvent.KEYCODE_DPAD_UP && event.type == KeyEventType.KeyUp) {
                        controlsInteractive = false
                        infoVisible = false
                        runCatching { focus.requestFocus() }
                        return@onPreviewKeyEvent true
                    }
                }
                // 左右键长按加速预览快进/快退，松手一次性 seek；其余键在 KeyUp 时处理
                if (event.type == KeyEventType.KeyDown) {
                    when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                            stepScrub(-1, event.nativeKeyEvent.repeatCount, event.nativeKeyEvent.eventTime)
                            return@onPreviewKeyEvent true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                            stepScrub(1, event.nativeKeyEvent.repeatCount, event.nativeKeyEvent.eventTime)
                            return@onPreviewKeyEvent true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> {
                            // 长按确认 = 点赞（像手机上双击点赞），只触发一次
                            if (event.nativeKeyEvent.repeatCount > 0 && !okLongPressHandled) {
                                okLongPressHandled = true
                                actions.toggleShortVideoLike()
                            }
                            return@onPreviewKeyEvent true
                        }
                        AndroidKeyEvent.KEYCODE_PROG_RED -> {
                            // 支持一键三连的平台长按红键触发一键三连，否则降级为点赞
                            if (event.nativeKeyEvent.repeatCount > 0 && !redLongPressHandled) {
                                redLongPressHandled = true
                                actions.tripleShortVideo()
                                if (platform.supportsTriple) {
                                    seekHint = "一键三连！"
                                    seekHintCount++
                                    showInfo()
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                    return@onPreviewKeyEvent code in SHORT_VIDEO_KEYS
                }
                if (event.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                if ((code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER) && okLongPressHandled) {
                    okLongPressHandled = false
                    return@onPreviewKeyEvent true // 长按松开不再当作暂停
                }
                if (code == AndroidKeyEvent.KEYCODE_PROG_RED && redLongPressHandled) {
                    redLongPressHandled = false
                    return@onPreviewKeyEvent true
                }
                when (code) {
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { changeSpeed(1); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> { changeSpeed(-1); true }
                    AndroidKeyEvent.KEYCODE_PROG_RED -> { actions.toggleShortVideoLike(); true }
                    AndroidKeyEvent.KEYCODE_PROG_YELLOW -> { actions.toggleShortVideoCollect(); true }
                    // 历史抽屉开着时上下键滚动/选择，否则切换视频
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        if (state.shortVideoHistoryVisible) {
                            if (state.shortVideoHistory.isNotEmpty()) {
                                val next = (historySelectedIndex - 1).coerceAtLeast(0)
                                historySelectedIndex = next
                                scope.launch { historyListState.animateScrollToItem(next) }
                            }
                        } else {
                            actions.switchShortVideo(-1)
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (state.shortVideoHistoryVisible) {
                            if (state.shortVideoHistory.isNotEmpty()) {
                                val next = (historySelectedIndex + 1).coerceAtMost(state.shortVideoHistory.lastIndex)
                                historySelectedIndex = next
                                scope.launch { historyListState.animateScrollToItem(next) }
                                if (next >= state.shortVideoHistory.size - 4) actions.loadMoreShortVideoHistory()
                            }
                        } else {
                            actions.switchShortVideo(1)
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_CHANNEL_UP -> { actions.switchShortVideo(1); true }
                    AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> { actions.switchShortVideo(-1); true }
                    AndroidKeyEvent.KEYCODE_PROG_BLUE -> { actions.toggleShortVideoComments(); true }
                    AndroidKeyEvent.KEYCODE_MENU -> {
                        if (platform.supportsHistoryList) {
                            actions.toggleShortVideoHistory()
                            true
                        } else {
                            false
                        }
                    }
                    AndroidKeyEvent.KEYCODE_PROG_GREEN -> {
                        if (platform.supportsDanmaku) {
                            danmakuSettingsVisible = true
                            true
                        } else {
                            false
                        }
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { commitScrub(); true }
                    // 历史抽屉开着时确认键切换播放，否则呼出可操作底部控制栏
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> {
                        if (state.shortVideoHistoryVisible) {
                            state.shortVideoHistory.getOrNull(historySelectedIndex)?.let { selected ->
                                actions.playShortVideoItem(selected)
                            }
                        } else {
                            controlsInteractive = true
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_MEDIA_PLAY, AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        when (code) {
                            AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> session.play(player)
                            AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> session.pause(player)
                            else -> if (player.playWhenReady) session.pause(player) else session.play(player)
                        }
                        paused = !player.playWhenReady
                        showInfo()
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    this.player = player
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT // 竖屏视频两侧留黑边
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    isFocusable = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (danmakuEnabled) {
            DanmakuFlowOverlay(
                messages = danmakuFlow,
                key = item?.id.orEmpty(),
                enabled = true,
                paused = paused,
                fontSizeSp = state.appSettings.danmakuFontSizeSp,
                alphaPercent = state.appSettings.danmakuAlphaPercent,
                areaPercent = state.appSettings.danmakuAreaPercent,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (state.appSettings.showPlaybackClock && !state.shortVideoCommentsVisible) {
            PlaybackBeijingClock(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                    .padding(top = 14.dp, end = 20.dp),
            )
        }
        if (danmakuSettingsVisible) {
            DanmakuSettingsDialog(
                settings = state.appSettings,
                onUpdate = { enabled, fontSize, alpha, area ->
                    actions.updateDanmakuSettings(enabled, fontSize, alpha, area)
                },
                onDismiss = {
                    danmakuSettingsVisible = false
                    runCatching { focus.requestFocus() }
                },
            )
        }
        if (play == null && state.shortVideoError == null) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }
        if (paused) {
            Text("▶", modifier = Modifier.align(Alignment.Center), color = Color.White, style = MaterialTheme.typography.displayLarge)
        }
        if (seekHint.isNotBlank()) {
            ShortVideoChip(seekHint, Modifier.align(Alignment.Center))
        }
        val overlayVisible = infoVisible || controlsInteractive || paused || scrubPreviewMs != null || state.shortVideoError != null
        // 剧集播放器风格底部控制栏：标题、作者、点赞/投币/收藏状态、进度条与可聚焦操作按钮
        if (overlayVisible) Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f))))
                .padding(horizontal = 28.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item?.let {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = it.title.ifBlank { platform.defaultVideoTitle },
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(modifier = Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            val meta = Color(0xFFCCCCCC)
                            if (it.author.isNotBlank()) Text("@${it.author}", color = meta, style = MaterialTheme.typography.bodySmall)
                            if (it.publishTime.isNotBlank()) Text(it.publishTime, color = meta, style = MaterialTheme.typography.bodySmall)
                            if (platform.supportsInteract) {
                                Text(
                                    text = if (play?.liked == true) "♥ 已赞 ${play.likedCount.ifBlank { it.likes }}" else "♥ ${play?.likedCount?.ifBlank { null } ?: it.likes.ifBlank { "赞" }}",
                                    color = if (play?.liked == true) Color(0xFFFF4D6A) else meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (play?.liked == true) FontWeight.Bold else FontWeight.Normal,
                                )
                                if (platform.supportsTriple) {
                                    Text(
                                        text = if (play?.coined == true) "◉ 已投币" else "◎ 未投币",
                                        color = if (play?.coined == true) Color(0xFF00AEEC) else meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (play?.coined == true) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                                Text(
                                    text = if (play?.collected == true) {
                                        if (play.collectedCount.isNotBlank()) "★ 已收藏 ${play.collectedCount}" else "★ 已收藏"
                                    } else {
                                        if (play?.collectedCount?.isNotBlank() == true) "★ 未收藏 ${play.collectedCount}" else "★ 未收藏"
                                    },
                                    color = if (play?.collected == true) Color(0xFFFFC53D) else meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (play?.collected == true) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                            play?.qualityLabel?.takeIf { it.isNotBlank() }?.let { label ->
                                Text(label, color = Color(0xFF7AE2BA), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                            if (speedIndex != 0) {
                                Text(formatSpeed(SHORT_VIDEO_SPEEDS[speedIndex]), color = Color(0xFF7AE2BA), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                            Text("${state.shortVideoIndex + 1}/${state.shortVideos.size}", color = meta, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            state.shortVideoError?.let {
                Text(text = it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
            }
            val displayPos = scrubPreviewMs ?: positionMs
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatClock(displayPos),
                    modifier = Modifier.width(56.dp),
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                )
                val fraction = if (durationMs > 0) (displayPos.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                Box(modifier = Modifier.weight(1f).height(if (scrubPreviewMs != null) 6.dp else 4.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x48FFFFFF))) {
                    Box(modifier = Modifier.fillMaxWidth(fraction).height(if (scrubPreviewMs != null) 6.dp else 4.dp).background(Color(0xFF7AE2BA)))
                }
                Text(
                    text = if (durationMs > 0) formatClock(durationMs) else "--:--",
                    modifier = Modifier.padding(start = 12.dp).width(56.dp),
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                )
            }
            if (controlsInteractive) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (platform.supportsInteract) {
                        ShortVideoControlButton(
                            text = if (play?.liked == true) "♥ 已赞" else "♥ 点赞",
                            active = play?.liked == true,
                            activeColor = Color(0xFFFF4D6A),
                            onClick = { actions.toggleShortVideoLike(); showInfo() },
                            modifier = Modifier.focusRequester(controlBarFirstFocus),
                            onLongClick = if (platform.supportsTriple) {
                                {
                                    actions.tripleShortVideo()
                                    seekHint = "一键三连！"
                                    seekHintCount++
                                    showInfo()
                                }
                            } else null,
                        )
                        if (platform.supportsTriple) {
                            ShortVideoControlButton(
                                text = if (play?.coined == true) "◉ 已投币" else "◎ 投币",
                                active = play?.coined == true,
                                activeColor = Color(0xFF00AEEC),
                                onClick = {
                                    if (play?.coined != true) {
                                        actions.coinShortVideo()
                                        seekHint = "已投币"
                                        seekHintCount++
                                    }
                                    showInfo()
                                },
                            )
                        }
                        ShortVideoControlButton(
                            text = if (play?.collected == true) "★ 已收藏" else "★ 收藏",
                            active = play?.collected == true,
                            activeColor = Color(0xFFFFC53D),
                            onClick = { actions.toggleShortVideoCollect(); showInfo() },
                        )
                    }
                    ShortVideoControlButton(
                        text = "评论",
                        onClick = {
                            controlsInteractive = false
                            infoVisible = false
                            actions.toggleShortVideoComments()
                        },
                        modifier = if (!platform.supportsInteract) Modifier.focusRequester(controlBarFirstFocus) else Modifier,
                    )
                    if (state.shortVideoAuthorMode == null && item != null && item.authorId.isNotBlank()) {
                        ShortVideoControlButton(
                            text = "TA的主页",
                            onClick = {
                                controlsInteractive = false
                                actions.openShortVideoAuthorFeed(item)
                            },
                        )
                    }
                    ShortVideoControlButton(
                        text = "更多",
                        onClick = {
                            controlsInteractive = false
                            infoVisible = false
                            moreDrawerVisible = true
                        },
                    )
                }
            }
        }
        if (state.shortVideoHistoryVisible) {
            ShortVideoHistoryDrawer(
                state = state,
                listState = historyListState,
                selectedIndex = historySelectedIndex,
                currentVideoId = item?.id.orEmpty(),
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        if (state.shortVideoCommentsVisible) {
            ShortVideoComments(state, commentsListState, Modifier.align(Alignment.CenterEnd))
        }
        if (moreDrawerVisible) {
            ShortVideoMoreDrawer(
                platform = platform,
                state = state,
                play = play,
                speedIndex = speedIndex,
                onSelectQuality = { maxQn ->
                    val pos = runCatching { player.currentPosition }.getOrDefault(positionMs).coerceAtLeast(0L)
                    actions.updateShortVideoBilibiliMaxQn(maxQn, pos)
                    seekHint = "画质偏好：${formatBilibiliMaxQnLabel(maxQn)}"
                    seekHintCount++
                    moreDrawerVisible = false
                    runCatching { focus.requestFocus() }
                },
                onSelectSpeed = { idx ->
                    speedIndex = idx
                    player.setPlaybackSpeed(SHORT_VIDEO_SPEEDS[idx])
                    seekHint = "倍速 ${formatSpeed(SHORT_VIDEO_SPEEDS[idx])}"
                    seekHintCount++
                },
                onToggleAutoNext = { enabled ->
                    actions.updateShortVideoAutoNext(enabled)
                    seekHint = if (enabled) "已开启播完自动连播" else "已切换为单条循环"
                    seekHintCount++
                },
                onOpenDanmakuSettings = {
                    moreDrawerVisible = false
                    danmakuSettingsVisible = true
                },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
        if (overlayVisible) {
            val topStartBadge = when {
                state.shortVideoAuthorMode != null ->
                    "TA 的主页 · @${state.shortVideoAuthorMode.authorName}（按返回回到主页）"
                state.shortVideoPlayingSearchResult ->
                    "搜索：${state.shortVideoSearchQuery}（按返回回到结果网格）"
                else -> null
            }
            if (topStartBadge != null) {
                ShortVideoChip(
                    text = topStartBadge,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                        .padding(top = 18.dp, start = 24.dp),
                )
            }
        }
        if (hintVisible && state.shortVideoAuthorMode == null) {
            ShortVideoChip(
                platform.playerHintText,
                Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
            )
        }
    }
}

@Composable
private fun ShortVideoControlButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeColor: Color = Color(0xFF7AE2BA),
    shortcutKey: Int? = null,
    onLongClick: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    var longPressHandled by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val bg = when {
        focused -> Color.White
        active -> activeColor.copy(alpha = 0.25f)
        else -> Color(0x38FFFFFF)
    }
    val fg = when {
        focused -> Color.Black
        active -> activeColor
        else -> Color.White
    }
    Row(
        modifier = modifier
            .tvFocusScale(shape = shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (onLongClick != null) {
                    Modifier.onPreviewKeyEvent { event ->
                        val code = event.nativeKeyEvent.keyCode
                        if (code != AndroidKeyEvent.KEYCODE_DPAD_CENTER && code != AndroidKeyEvent.KEYCODE_ENTER) {
                            return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown) {
                            if (event.nativeKeyEvent.repeatCount > 0 && !longPressHandled) {
                                longPressHandled = true
                                onLongClick()
                                return@onPreviewKeyEvent true
                            }
                            return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyUp && longPressHandled) {
                            longPressHandled = false
                            return@onPreviewKeyEvent true
                        }
                        false
                    }
                } else Modifier,
            )
            .background(bg)
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (focused || active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
        if (shortcutKey != null) {
            ShortcutKeyLabel(shortcutKey)
        }
    }
}

@Composable
private fun ShortVideoSpeedDialog(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("播放设置 · 倍速") },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SHORT_VIDEO_SPEEDS.forEachIndexed { idx, speed ->
                    ShortVideoControlButton(
                        text = formatSpeed(speed),
                        active = idx == selectedIndex,
                        onClick = { onSelect(idx) },
                        modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        },
        confirmButton = { SettingsActionButton(text = "关闭", onClick = onDismiss) },
    )
}

/** 左侧观看历史抽屉：上下键选择，确认键切换播放，菜单键 / 返回键关闭。 */
@Composable
private fun ShortVideoHistoryDrawer(
    state: TvBoxUiState,
    listState: LazyListState,
    selectedIndex: Int,
    currentVideoId: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(440.dp)
            .background(Color(0xE6101010))
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        Text("观看历史", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
            "上下键选择 · 确认键播放 · 返回键关闭",
            color = Color(0xFF999999),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
        )
        when {
            state.shortVideoHistory.isEmpty() && state.shortVideoHistoryLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.shortVideoHistory.isEmpty() && state.shortVideoHistoryError != null -> {
                Text(state.shortVideoHistoryError, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
            }
            else -> {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.shortVideoHistory.size, key = { state.shortVideoHistory[it].id }) { index ->
                        val entry = state.shortVideoHistory[index]
                        val selected = index == selectedIndex
                        val playing = entry.id == currentVideoId
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                        playing -> Color(0x33FFFFFF)
                                        else -> Color(0x1AFFFFFF)
                                    },
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = entry.title.ifBlank { entry.id },
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected || playing) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (entry.author.isNotBlank()) {
                                    Text(
                                        text = "@${entry.author}",
                                        color = Color(0xFFBBBBBB),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (entry.likes.isNotBlank()) {
                                    Text(
                                        text = entry.likes,
                                        color = Color(0xFF888888),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (playing) {
                                    Text(
                                        text = "播放中",
                                        color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                    if (state.shortVideoHistoryLoading) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 右侧评论区：打开后锁定焦点，只响应上下键滚动与返回键关闭。 */
@Composable
private fun ShortVideoComments(state: TvBoxUiState, listState: LazyListState, modifier: Modifier = Modifier) {
    val commentsFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { commentsFocus.requestFocus() } }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(440.dp)
            .focusRequester(commentsFocus)
            .focusable()
            .background(Color(0xE6101010))
            .padding(horizontal = 22.dp, vertical = 20.dp),
    ) {
        Text("评论", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
            text = "上下键滚动 · 返回键关闭",
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            color = Color(0xFF999999),
            style = MaterialTheme.typography.bodySmall,
        )
        val error = state.shortVideoCommentsError
        when {
            state.shortVideoComments.isEmpty() && state.shortVideoCommentsLoading ->
                CircularProgressIndicator(modifier = Modifier.padding(top = 24.dp).align(Alignment.CenterHorizontally))
            state.shortVideoComments.isEmpty() && error != null -> Text(error, color = MaterialTheme.colorScheme.tertiary)
            state.shortVideoComments.isEmpty() -> Text("还没有评论", color = Color(0xFFBBBBBB))
            else -> LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(state.shortVideoComments, key = { it.id }) { comment -> ShortVideoCommentRow(comment) }
                item {
                    Text(
                        text = when {
                            state.shortVideoCommentsLoading -> "正在加载…"
                            state.shortVideoCommentsHasMore -> ""
                            else -> "没有更多评论了"
                        },
                        color = Color(0xFF888888),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShortVideoCommentRow(comment: ShortVideoComment) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(comment.user, color = Color(0xFFBBBBBB), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            Text(
                listOf(comment.time, comment.location).filter { it.isNotBlank() }.joinToString(" · "),
                color = Color(0xFF777777),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(comment.content, modifier = Modifier.padding(top = 3.dp), color = Color.White, style = MaterialTheme.typography.bodyLarge)
        val replies = if (comment.replyCount.isNotBlank() && comment.replyCount != "0") "   回复 ${comment.replyCount}" else ""
        Text(
            text = "♥ ${comment.likes}$replies",
            modifier = Modifier.padding(top = 3.dp),
            color = Color(0xFF888888),
            style = MaterialTheme.typography.bodySmall,
        )
        comment.replies.forEach { reply ->
            Text(
                text = "${reply.user}：${reply.content}",
                modifier = Modifier.padding(start = 14.dp, top = 4.dp),
                color = Color(0xFFAAAAAA),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ShortVideoChip(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xAA000000))
            .padding(horizontal = 18.dp, vertical = 10.dp),
        color = Color.White,
        style = MaterialTheme.typography.titleSmall,
    )
}

private val SHORT_VIDEO_SPEEDS = floatArrayOf(1f, 1.25f, 1.5f, 2f)

private fun formatSpeed(speed: Float): String = if (speed == speed.toInt().toFloat()) "${speed.toInt()}.0x" else "${speed}x"

private fun formatClock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private val SHORT_VIDEO_KEYS = setOf(
    AndroidKeyEvent.KEYCODE_DPAD_UP,
    AndroidKeyEvent.KEYCODE_DPAD_DOWN,
    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
    AndroidKeyEvent.KEYCODE_ENTER,
    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    AndroidKeyEvent.KEYCODE_MEDIA_PLAY,
    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE,
    AndroidKeyEvent.KEYCODE_MEDIA_REWIND,
    AndroidKeyEvent.KEYCODE_PROG_RED,
    AndroidKeyEvent.KEYCODE_PROG_GREEN,
    AndroidKeyEvent.KEYCODE_PROG_YELLOW,
    AndroidKeyEvent.KEYCODE_PROG_BLUE,
    AndroidKeyEvent.KEYCODE_MENU,
)

private val BILIBILI_MAX_QN_OPTIONS = listOf(
    0 to "自动最高",
    120 to "4K",
    116 to "1080P60",
    80 to "1080P",
    64 to "720P",
)

private fun formatBilibiliMaxQnLabel(maxQn: Int): String =
    BILIBILI_MAX_QN_OPTIONS.firstOrNull { it.first == maxQn }?.second ?: "自动最高"

@Composable
private fun ShortVideoMoreDrawer(
    platform: ShortVideoPlatform,
    state: TvBoxUiState,
    play: ShortVideoPlay?,
    speedIndex: Int,
    onSelectQuality: (Int) -> Unit,
    onSelectSpeed: (Int) -> Unit,
    onToggleAutoNext: (Boolean) -> Unit,
    onOpenDanmakuSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Column(
        modifier = modifier
            .width(400.dp)
            .fillMaxHeight()
            .background(Color(0xE010141D))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End))
            .padding(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = "更多设置",
            color = Color.White,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (platform == ShortVideoPlatform.Bilibili) {
                item(key = "more_quality") {
                    val available = play?.availableQualities.orEmpty()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("清晰度偏好（当前 ${play?.qualityLabel.orEmpty().ifBlank { "自动" }}）", color = Color(0xFFB8C4D8), style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BILIBILI_MAX_QN_OPTIONS.take(3).forEachIndexed { idx, (qn, label) ->
                                val supported = qn == 0 || available.isEmpty() || qn in available
                                ShortVideoControlButton(
                                    text = if (supported) label else "$label(无)",
                                    active = state.appSettings.shortVideoBilibiliMaxQn == qn,
                                    onClick = { onSelectQuality(qn) },
                                    modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BILIBILI_MAX_QN_OPTIONS.drop(3).forEach { (qn, label) ->
                                val supported = qn == 0 || available.isEmpty() || qn in available
                                ShortVideoControlButton(
                                    text = if (supported) label else "$label(无)",
                                    active = state.appSettings.shortVideoBilibiliMaxQn == qn,
                                    onClick = { onSelectQuality(qn) },
                                )
                            }
                        }
                    }
                }
            }
            item(key = "more_speed") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("播放倍速", color = Color(0xFFB8C4D8), style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SHORT_VIDEO_SPEEDS.forEachIndexed { idx, speed ->
                            ShortVideoControlButton(
                                text = formatSpeed(speed),
                                active = idx == speedIndex,
                                onClick = { onSelectSpeed(idx) },
                                modifier = if (platform != ShortVideoPlatform.Bilibili && idx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            )
                        }
                    }
                }
            }
            item(key = "more_autonext") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("播完行为", color = Color(0xFFB8C4D8), style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShortVideoControlButton(
                            text = "自动连播",
                            active = state.appSettings.shortVideoAutoNext,
                            onClick = { onToggleAutoNext(true) },
                        )
                        ShortVideoControlButton(
                            text = "单条循环",
                            active = !state.appSettings.shortVideoAutoNext,
                            onClick = { onToggleAutoNext(false) },
                        )
                    }
                }
            }
            if (platform.supportsDanmaku) {
                item(key = "more_danmaku") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("弹幕", color = Color(0xFFB8C4D8), style = MaterialTheme.typography.bodyMedium)
                        ShortVideoControlButton(
                            text = "弹幕设置",
                            active = state.appSettings.platformLiveDanmakuEnabled,
                            onClick = onOpenDanmakuSettings,
                        )
                    }
                }
            }
        }
        Text(
            text = "按返回键关闭",
            color = Color(0xFF8896AC),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** 小红书扫码登录：二维码由解析服务向小红书申请，登录 Cookie 只保存在服务端。 */
@Composable
internal fun XhsLoginDialog(state: TvBoxUiState, actions: TvBoxViewModel) {
    val login = state.xhsLogin
    val qrUrl = state.xhsLoginQrUrl
    // 切换账号时虽然已登录，也显示二维码
    val showAccount = login?.loggedIn == true && !state.xhsLoginSwitching
    AlertDialog(
        onDismissRequest = actions::closeXhsLoginDialog,
        title = { Text(if (showAccount) "小红书账号" else if (state.xhsLoginSwitching) "切换小红书账号" else "扫码登录小红书") },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!showAccount) {
                    Box(
                        modifier = Modifier.size(220.dp).background(Color.White, RoundedCornerShape(8.dp)).padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qrUrl == null) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        } else {
                            val bitmap = remember(qrUrl) { createQrBitmap(qrUrl, 320) }
                            Image(bitmap = bitmap.asImageBitmap(), contentDescription = "小红书登录二维码", modifier = Modifier.fillMaxSize())
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.width(300.dp)) {
                    if (showAccount) {
                        Text("已登录：${login.name.ifBlank { "小红书账号" }}", style = MaterialTheme.typography.titleMedium)
                    } else {
                        if (state.xhsLoginSwitching) {
                            Text(
                                "当前账号：${login?.name?.ifBlank { null } ?: "小红书账号"}。用新账号扫码确认后才会替换；直接关闭则保持当前账号。",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Text("打开小红书 App → 左上角菜单 → 扫一扫", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "登录信息只保存在解析服务那台电脑上，不在电视里。频繁刷可能被限流，建议用小号。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.xhsLoginMessage.isNotBlank()) {
                        Text(state.xhsLoginMessage, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { SettingsActionButton(text = "关闭", onClick = actions::closeXhsLoginDialog) },
        dismissButton = {
            if (showAccount) SettingsActionButton(text = "退出登录", onClick = actions::logoutXhs)
        },
    )
}
