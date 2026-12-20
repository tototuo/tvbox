package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.tvbox.app.data.BilibiliLoginStatus
import com.tvbox.app.data.PlatformLiveRoomStatus
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.ResolvedPlatformLiveStream
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.ui.components.ErrorState
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.tvFocusScale
import kotlinx.coroutines.delay

@Composable
fun PlatformLiveScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    BackHandler { actions.goBack() }
    if (state.bilibiliLoginDialogVisible) {
        BilibiliLoginDialog(state = state, actions = actions)
    }
    if (state.douyinLoginDialogVisible) {
        DouyinLoginDialog(state = state, actions = actions)
    }
    if (state.platformLiveDestination == PlatformLiveDestination.Player) {
        PlatformLivePlayerScreen(state, actions)
    } else {
        PlatformLiveBrowserScreen(state, actions)
    }
}

/** 直播账号管理：每个平台一块——第一行平台名，第二行状态（B站实时检测 Cookie），下面一行操作按钮。 */
@Composable
internal fun PlatformLiveAccountsDialog(state: TvBoxUiState, actions: TvBoxViewModel, onDismiss: () -> Unit) {
    val login = state.bilibiliLogin
    val (bilibiliStatus, bilibiliColor) = bilibiliLoginStatusLine(login, state.bilibiliLoginStatusError)
    val douyin = state.douyinLogin
    val (douyinStatus, douyinColor) = when {
        state.douyinLoginStatusError != null -> "状态查询失败：${state.douyinLoginStatusError}" to MaterialTheme.colorScheme.error
        douyin == null -> "正在检测 Cookie..." to MaterialTheme.colorScheme.onSurfaceVariant
        douyin.loggedIn -> {
            val exp = douyin.expireDate.takeIf { it.isNotBlank() }?.let { "（有效期至 $it）" }.orEmpty()
            "已登录 · 已解锁原画 / 蓝光$exp" to Color(0xFF4ADE80)
        }
        douyin.expired -> "Cookie 已过期（请更新服务端 douyin_cookie.txt）" to MaterialTheme.colorScheme.error
        else -> "未登录（仅支持部分超清/高清，可在服务端配置 douyin_cookie.txt）" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("账号管理") },
        text = {
            Column(modifier = Modifier.width(640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                LiveAccountBlock(platform = "哔哩哔哩", status = bilibiliStatus, statusColor = bilibiliColor) {
                    if (login?.loggedIn == true) {
                        SettingsActionButton(text = "切换账号", onClick = actions::switchBilibiliAccount)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutBilibili)
                    } else {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openBilibiliLoginDialog)
                    }
                    SettingsActionButton(text = "重新检测", onClick = actions::refreshBilibiliLoginStatus)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                LiveAccountBlock(platform = "抖音", status = douyinStatus, statusColor = douyinColor) {
                    if (douyin?.loggedIn == true) {
                        SettingsActionButton(text = "扫码换号", onClick = actions::openDouyinLoginDialog)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutDouyin)
                    } else {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openDouyinLoginDialog)
                    }
                    SettingsActionButton(text = "重新检测", onClick = actions::refreshDouyinLoginStatus)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                LiveAccountBlock(
                    platform = "斗鱼 · 虎牙 · 快手",
                    status = "未实现（不登录也能看，部分平台画质受限）",
                    statusColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                Text(
                    text = "登录后 B站 / 抖音直播可以看原画 / 蓝光。登录信息只保存在解析服务那台电脑上。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { SettingsActionButton(text = "关闭", onClick = onDismiss) },
    )
}

@Composable
private fun LiveAccountBlock(
    platform: String,
    status: String,
    statusColor: Color,
    actionsContent: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text(platform, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(status, color = statusColor, style = MaterialTheme.typography.bodyMedium)
        if (actionsContent != null) {
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { actionsContent() }
        }
    }
}

@Composable
internal fun PlatformLiveRoomsPanel(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    favoritesMode: Boolean,
    modifier: Modifier = Modifier,
    restoreRoomFocus: Boolean,
) {
    val gridState = rememberLazyGridState()
    val selectedRoomFocusRequester = remember { FocusRequester() }
    val loadMoreTargetFocusRequester = remember { FocusRequester() }
    val loadMoreCardFocusRequester = remember { FocusRequester() }
    var pendingLoadMoreFocusIndex by remember(state.platformLiveSelectedSite?.id, state.platformLiveSelectedCategory?.id) {
        mutableStateOf<Int?>(null)
    }
    val query = state.platformLiveRoomQuery
    val searching = !favoritesMode && query.isNotBlank()
    val rooms = remember(state.platformLiveRooms, query) { state.visiblePlatformLiveRooms }
    val hasMore = !favoritesMode && state.platformLiveRoomPage < state.platformLiveRoomPageCount
    val selectedRoomId = state.platformLiveRooms.getOrNull(state.platformLiveRoomIndex)?.id
    val selectedRoomIndex = rooms.indexOfFirst { it.id == selectedRoomId }.coerceAtLeast(0)
    val loading = !favoritesMode && state.platformLiveLoading
    val error = if (favoritesMode) null else state.platformLiveError
    val roomGridReady = rooms.isNotEmpty() && !loading && error == null
    val cinema = state.appSettings.theme == TvTheme.Cinema
    var restoredFocus by remember { mutableStateOf(false) }
    var displayedQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query != displayedQuery) {
            restoredFocus = true
            displayedQuery = query
            if (error == null && !loading) gridState.scrollToItem(0)
        }
    }
    LaunchedEffect(rooms.size, state.platformLiveLoadingMore, pendingLoadMoreFocusIndex) {
        val target = pendingLoadMoreFocusIndex ?: return@LaunchedEffect
        if (state.platformLiveLoadingMore) return@LaunchedEffect
        if (target < rooms.size) {
            if (gridState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                gridState.scrollToItem(target)
            }
            loadMoreTargetFocusRequester.requestPlayerControlFocus()
        } else if (hasMore) {
            loadMoreCardFocusRequester.requestPlayerControlFocus()
        }
        pendingLoadMoreFocusIndex = null
    }
    LaunchedEffect(roomGridReady, state.platformLiveRoomIndex) {
        if (!roomGridReady) return@LaunchedEffect
        val isInitialRestore = !restoredFocus && restoreRoomFocus
        val isLoadMoreFocus = restoredFocus && state.platformLiveRoomIndex > 0
        if (!isInitialRestore && !isLoadMoreFocus) return@LaunchedEffect
        restoredFocus = true
        if (gridState.layoutInfo.visibleItemsInfo.none { it.index == selectedRoomIndex }) {
            gridState.scrollToItem(selectedRoomIndex)
        }
        selectedRoomFocusRequester.requestPlayerControlFocus()
    }
    val emptyMessage = if (favoritesMode) "还没有收藏的直播房间" else "这个分类暂时没有正在直播的房间"
    Column(modifier) {
        state.platformLiveFavoriteError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 8.dp))
        }
        when {
            loading -> LoadingState("正在加载直播间", Modifier.weight(1f))
            error != null -> ErrorState(error, actions::refreshPlatformLive, Modifier.weight(1f))
            state.platformLiveRooms.isEmpty() && !hasMore -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(emptyMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val columns = when {
                    !cinema && maxWidth >= 780.dp -> 4
                    maxWidth >= if (cinema) 620.dp else 540.dp -> 3
                    else -> 2
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(rooms, key = { _, room -> room.id }) { index, room ->
                        PlatformLiveRoomCard(
                            room = room,
                            onClick = { actions.openPlatformLiveRoom(room) },
                            isFavorite = state.platformLiveFavorites.any { it.id == room.id },
                            onToggleFavorite = { actions.togglePlatformLiveFavorite(room) },
                            favoritesMode = favoritesMode,
                            liveStatus = if (favoritesMode) state.platformLiveFavoriteStatuses[room.id] else null,
                            modifier = Modifier
                                .then(
                                    if (index == selectedRoomIndex) Modifier.focusRequester(selectedRoomFocusRequester)
                                    else Modifier
                                )
                                .then(
                                    if (index == pendingLoadMoreFocusIndex) Modifier.focusRequester(loadMoreTargetFocusRequester)
                                    else Modifier
                                ),
                        )
                    }
                    if (searching && rooms.isEmpty() && !state.platformLiveLoadingMore) {
                        item(key = "room-search-empty", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = if (hasMore) "已查页面暂无匹配，可继续搜索。" else "当前分类没有匹配的直播间。",
                                modifier = Modifier.padding(vertical = 14.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (hasMore) {
                        item(key = "load-more") {
                            PlatformLiveLoadMoreCard(
                                loading = state.platformLiveLoadingMore,
                                text = when {
                                    state.platformLiveLoadMoreFailed -> "加载失败，重试本页"
                                    searching -> "继续搜索"
                                    else -> "已加载 ${state.platformLiveRoomPage}/${state.platformLiveRoomPageCount} 页"
                                },
                                onClick = {
                                    pendingLoadMoreFocusIndex = rooms.size
                                    actions.loadMorePlatformLiveRooms()
                                },
                                modifier = Modifier.focusRequester(loadMoreCardFocusRequester),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlatformLiveRoomSearch(state: TvBoxUiState, actions: TvBoxViewModel, modifier: Modifier = Modifier) {
    var draft by rememberSaveable(state.platformLiveSelectedSite?.id, state.platformLiveSelectedCategory?.id) {
        mutableStateOf(state.platformLiveRoomQuery)
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val inputFocus = remember { FocusRequester() }
    val submit = {
        keyboard?.hide()
        actions.searchPlatformLiveRooms(draft)
    }
    val canClear = draft.isNotEmpty() || state.platformLiveRoomQuery.isNotEmpty()
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f).focusRequester(inputFocus)
                    .semantics { contentDescription = "用户名或直播标题" },
                placeholder = { Text("用户名或直播标题", maxLines = 1) },
                trailingIcon = if (canClear) {
                    {
                        IconButton(
                            onClick = {
                                draft = ""
                                keyboard?.hide()
                                actions.searchPlatformLiveRooms("")
                                inputFocus.requestFocus()
                            },
                            modifier = Modifier.semantics { contentDescription = "清除搜索" },
                        ) { Text("×", style = MaterialTheme.typography.titleLarge) }
                    }
                } else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
            val shape = RoundedCornerShape(8.dp)
            Button(
                onClick = submit,
                enabled = !state.platformLiveLoading,
                shape = shape,
                modifier = Modifier.tvFocusScale(shape, focusedBorder = Color.White, idleBorder = Color.Transparent),
            ) { Text("搜索") }
        }
        if (state.platformLiveRoomQuery.isNotEmpty()) {
            Text(
                text = if (state.platformLiveLoadingMore) "已查前 ${state.platformLiveRoomPage} 页 · 正在搜索后续页面"
                    else "已查前 ${state.platformLiveRoomPage} 页",
                modifier = Modifier.padding(bottom = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PlatformLiveRoomCard(
    room: PlatformLiveRoom,
    onClick: () -> Unit,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    favoritesMode: Boolean,
    liveStatus: PlatformLiveRoomStatus? = null,
    modifier: Modifier = Modifier,
) {
    val onlineLabel = when {
        favoritesMode && liveStatus?.live == true && room.online > 0 -> "${room.site.uppercase()} · ${formatOnline(room.online)}"
        favoritesMode -> room.site.uppercase()
        else -> formatOnline(room.online)
    }
    val subtitle = listOf(room.anchor, onlineLabel)
        .filter { it.isNotBlank() }
        .joinToString(" / ")
    val shape = MaterialTheme.shapes.medium
    var focused by remember { mutableStateOf(false) }
    // 遥控器：长按确认键或按菜单键 = 收藏 / 取消收藏（星星在卡片里，方向键移不到它上面）
    var longPressHandled by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .tvFocusScale(shape = shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .background(if (focused) Color(0xFF252525) else MaterialTheme.colorScheme.surface)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val isOk = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER || native.keyCode == AndroidKeyEvent.KEYCODE_ENTER
                when {
                    native.keyCode == AndroidKeyEvent.KEYCODE_MENU -> {
                        if (event.type == KeyEventType.KeyUp) onToggleFavorite()
                        true
                    }
                    isOk && event.type == KeyEventType.KeyDown && native.repeatCount > 0 -> {
                        if (!longPressHandled) {
                            longPressHandled = true
                            onToggleFavorite()
                        }
                        true
                    }
                    isOk && event.type == KeyEventType.KeyUp && longPressHandled -> {
                        longPressHandled = false
                        true // 长按松开不再当作点击进入直播间
                    }
                    else -> false
                }
            }
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (room.cover.isBlank()) {
                    Text("直播", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    AsyncImage(
                        model = room.cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (liveStatus?.live == false) {
                    Box(Modifier.fillMaxSize().background(Color(0x7A000000)))
                }
                liveStatus?.live?.let { isLive ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isLive) Color(0xCC16A34A) else Color(0xCC3A3F45))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = if (isLive) "● 直播中" else "未开播",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Text(
                text = room.title,
                modifier = Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 12.dp, end = 62.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = subtitle.ifBlank { "正在直播" },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        var starFocused by remember { mutableStateOf(false) }
        val starShape = MaterialTheme.shapes.small
        Box(
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 4.dp).size(44.dp)
                .tvFocusScale(starShape).clip(starShape)
                .focusProperties { canFocus = false } // 只做标记；遥控器用长按确认 / 菜单键，手机可直接点
                .onFocusChanged { starFocused = it.isFocused }
                .background(if (starFocused) MaterialTheme.colorScheme.primary else Color(0xCC101010))
                .semantics { contentDescription = if (isFavorite) "取消收藏 ${room.title}" else "收藏 ${room.title}" }
                .clickable(onClick = onToggleFavorite),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isFavorite) "★" else "☆",
                color = when {
                    starFocused -> MaterialTheme.colorScheme.onPrimary
                    isFavorite -> MaterialTheme.colorScheme.primary
                    else -> Color.White
                },
                style = MaterialTheme.typography.headlineSmall,
            )
        }
    }
}

@Composable
private fun PlatformLiveLoadMoreCard(
    loading: Boolean,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 和直播间卡片同样的结构和高度（16:9 区域 + 两行字）：加载后新房间正好填进这个位置，
    // 光标移过去不需要任何滚动
    var focused by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier = modifier
            .fillMaxWidth()
            .tvFocusScale(shape = shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .background(if (focused) Color(0xFF252525) else MaterialTheme.colorScheme.surface)
            // 加载中也保持可点击：禁用会让卡片丢焦点，系统把焦点挪到别的房间并滚动页面（日志确认的跳动原因）。
            // 重复点击由 ViewModel 忽略
            .clickable(onClick = { if (!loading) onClick() })
            .focusable(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(36.dp))
            } else {
                Text(text = "＋", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            text = if (loading) "正在加载…" else "加载更多",
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = text,
            modifier = Modifier.padding(start = 12.dp, top = 3.dp, end = 12.dp, bottom = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlatformLivePlayerScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val room = state.platformLiveRooms.getOrNull(state.platformLiveRoomIndex)
    if (room == null) {
        PageSurface { padding ->
            ErrorState(
                message = "未选择直播间",
                onRetry = { actions.goBack() },
                modifier = Modifier.padding(padding),
            )
        }
        return
    }
    if (!state.appSettingsLoaded) {
        LoadingState("正在读取播放设置")
        return
    }
    KeepScreenOnWhileVisible()
    FullscreenWhilePlayingPageVisible(LocalActivity.current)
    val stream = state.platformLiveStream?.takeIf { it.channelId == room.id }
    val context = androidx.compose.ui.platform.LocalContext.current
    val decoders = remember {
        VideoDecoders(state.appSettings.videoDecoderMode, state.appSettings.mp2AudioEnabled)
    }
    val player = remember(room.id, stream?.activeCandidateIndex, stream?.url, stream?.headers) {
        stream?.let { resolved ->
            val dataSourceFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(20_000)
                .setDefaultRequestProperties(resolved.headers)
            ExoPlayer.Builder(context, decoders.renderers(context))
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .build()
                .apply { playWhenReady = true }
        }
    }
    val diagnostics = rememberPlaybackDiagnostics(player, decoders, isLive = true)
    val playerFocusRequester = remember { FocusRequester() }
    val session = rememberPlaybackSession()
    BindPlaybackSession(session, player)
    var playbackError by remember(stream?.url) { mutableStateOf<String?>(null) }
    var playerState by remember(stream?.url) { mutableIntStateOf(Player.STATE_IDLE) }
    var badgeVisible by remember(room.id) { mutableStateOf(true) }
    var badgeShowCount by remember(room.id) { mutableIntStateOf(0) }
    val showBadge = {
        badgeVisible = true
        badgeShowCount++
    }
    var infoOpen by remember(room.id) { mutableStateOf(false) }
    var badgeFocused by remember(room.id) { mutableStateOf(false) }
    var requestInfoFocus by remember(room.id) { mutableStateOf(false) }
    val infoFocus = remember { FocusRequester() }

    BackHandler(enabled = badgeVisible && badgeFocused && !infoOpen) {
        badgeVisible = false
        playerFocusRequester.requestFocus()
    }

    LaunchedEffect(badgeVisible, requestInfoFocus) {
        if (badgeVisible && requestInfoFocus) {
            infoFocus.requestPlayerControlFocus()
            requestInfoFocus = false
        }
    }

    DisposableEffect(player) {
        if (player == null) {
            onDispose { }
        } else {
            val listener = object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (!session.canPlay || player.playerError != error) return
                    if (decoders.mp2.retryWithSystem(player, error)) return
                    playbackError = if (error.isVideoDecoderFailure()) "当前视频解码失败"
                        else error.localizedMessage ?: "平台直播播放失败"
                    showBadge()
                    actions.recoverPlatformLiveChannel()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    playerState = playbackState
                }
            }
            player.addListener(listener)
            onDispose {
                player.removeListener(listener)
                player.release()
            }
        }
    }

    LaunchedEffect(player, stream?.url) {
        if (player == null || stream == null) return@LaunchedEffect
        playbackError = null
        showBadge()
        decoders.mp2.startStream()
        val mediaId = diagnostics?.newLiveAttempt().orEmpty()
        player.setMediaItem(MediaItem.Builder().setMediaId(mediaId).setUri(stream.url).build())
        player.prepare()
        session.preparePlayback(player)
    }

    LaunchedEffect(player, badgeVisible, badgeShowCount, badgeFocused, infoOpen, requestInfoFocus) {
        if (player == null || !badgeVisible || badgeFocused || infoOpen || requestInfoFocus) return@LaunchedEffect
        delay(PLATFORM_LIVE_BADGE_HIDE_DELAY_MS)
        badgeVisible = false
    }

    LaunchedEffect(playerState, player, stream?.url, session.canPlay) {
        if (player == null || stream == null || !session.canPlay) return@LaunchedEffect
        when (playerState) {
            Player.STATE_ENDED -> actions.recoverPlatformLiveChannel()
            Player.STATE_BUFFERING -> {
                delay(8_000L)
                if (player.playbackState == Player.STATE_BUFFERING) {
                    playbackError = "直播连接中断，正在重新获取播放地址"
                    showBadge()
                    actions.recoverPlatformLiveChannel()
                }
            }
        }
    }

    var danmakuSettingsVisible by remember { mutableStateOf(false) }
    LaunchedEffect(room.id) { playerFocusRequester.requestFocus() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(playerFocusRequester)
            .pointerInput(room.id) { detectTapGestures { badgeVisible = true } }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyUp) {
                    return@onPreviewKeyEvent event.nativeKeyEvent.keyCode in PLATFORM_LIVE_PLAYER_KEYS
                }
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                        actions.playPreviousPlatformLiveRoom()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        actions.playNextPlatformLiveRoom()
                        true
                    }
                    // 上下键换 CDN 线路
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        actions.switchPlatformLiveCandidate(-1)
                        showBadge()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        actions.switchPlatformLiveCandidate(1)
                        showBadge()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MENU -> {
                        if (supportsLiveDanmaku(room.site)) {
                            danmakuSettingsVisible = true
                            true
                        } else {
                            false
                        }
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    -> {
                        val confirm = event.nativeKeyEvent.keyCode != AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        if (confirm && badgeFocused && !session.interrupted && state.platformLiveError == null) {
                            return@onPreviewKeyEvent false
                        }
                        if (session.interrupted && player != null) {
                            session.play(player)
                            actions.reconnectPlatformLiveChannel()
                        } else if (state.platformLiveError != null) actions.reconnectPlatformLiveChannel()
                        else if (confirm) requestInfoFocus = true
                        showBadge()
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        if (player != null) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = player
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        isFocusable = false
                        isFocusableInTouchMode = false
                        useController = false
                        setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
            LiveDanmakuOverlay(
                site = room.site,
                roomId = room.roomId,
                enabled = state.appSettings.platformLiveDanmakuEnabled,
                fontSizeSp = state.appSettings.danmakuFontSizeSp,
                alphaPercent = state.appSettings.danmakuAlphaPercent,
                areaPercent = state.appSettings.danmakuAreaPercent,
                serviceUrl = state.appSettings.platformLiveServiceUrl.trim()
                    .ifBlank { com.tvbox.app.BuildConfig.PLATFORM_LIVE_SERVICE_URL },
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
                    runCatching { playerFocusRequester.requestFocus() }
                },
            )
        }
        if (session.interrupted && player != null) {
            ControlButton("继续播放", {
                session.play(player)
                actions.reconnectPlatformLiveChannel()
            }, Modifier.align(Alignment.Center))
        }
        if (badgeVisible || state.platformLiveResolving || state.platformLiveError != null) {
            PlatformLivePlayerBadge(
                room = room,
                stream = stream,
                error = state.platformLiveError ?: playbackError,
                danmakuEnabled = if (supportsLiveDanmaku(room.site)) {
                    state.appSettings.platformLiveDanmakuEnabled
                } else {
                    null
                },
                onPlaybackInfo = { infoOpen = true },
                infoModifier = Modifier.focusRequester(infoFocus).onFocusChanged { badgeFocused = it.hasFocus },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(28.dp),
            )
        }
        if (infoOpen) {
            PlaybackInfoDialog(diagnostics, decoders.mode) {
                infoOpen = false
                badgeVisible = true
                requestInfoFocus = true
            }
        }
        if (state.platformLiveResolving) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text("正在解析 ${room.title}", color = Color.White)
            }
        }
    }
}

@Composable
private fun PlatformLivePlayerBadge(
    room: PlatformLiveRoom,
    stream: ResolvedPlatformLiveStream?,
    error: String?,
    danmakuEnabled: Boolean? = null,
    onPlaybackInfo: () -> Unit,
    infoModifier: Modifier,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(Color(0x99000000))
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Text(
            text = stream?.title ?: room.title,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 主播名单独一行，解析出播放地址后也一直显示
        val anchor = stream?.anchor?.takeIf { it.isNotBlank() } ?: room.anchor
        if (anchor.isNotBlank()) {
            Text(
                text = "主播：$anchor",
                modifier = Modifier.padding(top = 2.dp),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        stream?.let {
            val danmakuHint = danmakuEnabled?.let { on ->
                if (on) " / 弹幕：开（菜单键）" else " / 弹幕：关（菜单键）"
            }.orEmpty()
            Text(
                text = "${it.quality} / ${it.protocol.uppercase()} / ${it.activeCandidate.cdn} ${it.activeCandidateIndex + 1}/${it.candidates.size}$danmakuHint",
                modifier = Modifier.padding(top = 2.dp),
                color = Color.LightGray,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (error != null) {
            Text(
                text = error,
                color = MaterialTheme.colorScheme.tertiary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ControlButton("播放信息", onPlaybackInfo, infoModifier.padding(top = 4.dp))
    }
}

private fun formatOnline(value: Int): String {
    return when {
        value <= 0 -> "正在直播"
        value < 10_000 -> "$value 人气"
        else -> "${value / 10_000}.${(value % 10_000) / 1_000} 万人气"
    }
}

private const val PLATFORM_LIVE_BADGE_HIDE_DELAY_MS = 4_000L

/** B站登录状态一行字：账号、Cookie 是否有效、到期日。 */
@Composable
internal fun bilibiliLoginStatusLine(login: BilibiliLoginStatus?, error: String?): Pair<String, Color> {
    val ok = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val bad = MaterialTheme.colorScheme.error
    val expiry = login?.expiresAt?.takeIf { it.isNotBlank() }?.let { " · 有效期至 $it" }.orEmpty()
    return when {
        error != null -> "无法查询登录状态：$error" to bad
        login == null -> "正在检查 B站登录…" to muted
        login.loggedIn && login.verified -> "✓ 已登录：${login.name.ifBlank { "B站账号" }} · Cookie 有效$expiry" to ok
        login.loggedIn -> "已保存登录，暂时无法向 B站确认是否有效$expiry" to muted
        login.expired -> "✗ 登录已失效（Cookie 过期），只能看超清" to bad
        else -> "未登录 · 只能看超清 720p" to muted
    }
}

private fun supportsLiveDanmaku(site: String): Boolean =
    site.lowercase() in setOf("douyu", "bilibili", "huya", "xhs")

private val PLATFORM_LIVE_PLAYER_KEYS = setOf(
    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
    AndroidKeyEvent.KEYCODE_DPAD_UP,
    AndroidKeyEvent.KEYCODE_DPAD_DOWN,
    AndroidKeyEvent.KEYCODE_MENU,
)
