package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.tvFocusScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tvbox.app.data.ShortVideoComment
import com.tvbox.app.data.ShortVideoPlatform
import com.tvbox.app.data.ShortVideoPreflight
import com.tvbox.app.domain.LiveDanmakuMessage
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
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
    if (state.xhsLoginDialogVisible) XhsLoginDialog(state, actions)
    if (state.bilibiliLoginDialogVisible) BilibiliLoginDialog(state, actions)
    if (!state.shortVideoSourceSelected) {
        ShortVideoSources(state, actions)
        return
    }
    val platform = state.shortVideoPlatform
    when (val preflight = platform.preflightStatus(state.xhsLogin, state.xhsLoginError)) {
        is ShortVideoPreflight.Loading -> {
            PageSurface { padding -> LoadingState(text = preflight.message, modifier = Modifier.padding(padding)) }
            return
        }
        is ShortVideoPreflight.Error -> {
            ShortVideoMessage(
                platform = platform,
                message = preflight.message,
                buttonText = if (preflight.retryable) "重试" else null,
                onClick = if (preflight.retryable) ({ actions.openShortVideoPlatform(platform) }) else null,
            )
            return
        }
        is ShortVideoPreflight.NeedLogin -> {
            ShortVideoMessage(
                platform = platform,
                message = preflight.message,
                buttonText = preflight.buttonText,
                onClick = actions::openXhsLoginDialog,
            )
            return
        }
        null -> Unit
    }
    when {
        state.shortVideos.isEmpty() && state.shortVideoError != null ->
            ShortVideoMessage(platform, state.shortVideoError, "重试", actions::loadMoreShortVideos)
        state.shortVideos.isEmpty() ->
            PageSurface { padding -> LoadingState(text = platform.loadingFeedText, modifier = Modifier.padding(padding)) }
        else -> ShortVideoPlayer(state, actions)
    }
}

/** 来源选择：小红书可用，抖音还没实现（点了没反应）。 */
@Composable
private fun ShortVideoSources(state: TvBoxUiState, actions: TvBoxViewModel) {
    val focus = remember { FocusRequester() }
    var accountsVisible by remember { mutableStateOf(false) }
    if (accountsVisible && !state.xhsLoginDialogVisible && !state.bilibiliLoginDialogVisible) {
        ShortVideoAccountsDialog(state, actions, onDismiss = { accountsVisible = false })
    }
    PageSurface { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 28.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("短视频", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "选择平台",
                        modifier = Modifier.padding(top = 5.dp, bottom = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 右上角：账号管理（各平台登录状态、登录 / 切换 / 退出）
                SettingsActionButton(text = "账号管理", onClick = { accountsVisible = true }, modifier = Modifier.padding(bottom = 24.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ShortVideoPlatform.all.forEachIndexed { index, platform ->
                    ShortVideoSourceCard(
                        title = platform.displayName,
                        subtitle = platform.cardSubtitle,
                        label = platform.badgeLabel,
                        onClick = { actions.openShortVideoPlatform(platform) },
                        modifier = Modifier
                            .weight(1f)
                            .then(if (index == 0) Modifier.focusRequester(focus) else Modifier),
                    )
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** 账号管理：每个平台一行，显示登录状态和能执行的操作。 */
@Composable
private fun ShortVideoAccountsDialog(state: TvBoxUiState, actions: TvBoxViewModel, onDismiss: () -> Unit) {
    val login = state.xhsLogin
    val biliLogin = state.bilibiliLogin
    val (biliStatus, biliColor) = bilibiliLoginStatusLine(biliLogin, state.bilibiliLoginStatusError)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("账号管理") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.width(620.dp)) {
                AccountRow(
                    platform = "哔哩哔哩",
                    status = biliStatus,
                    statusColor = biliColor,
                ) {
                    if (biliLogin?.loggedIn == true) {
                        SettingsActionButton(text = "切换账号", onClick = actions::switchBilibiliAccount)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutBilibili)
                    } else {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openBilibiliLoginDialog)
                    }
                }
                AccountRow(
                    platform = "小红书",
                    status = when {
                        state.xhsLoginError != null -> "无法连接解析服务"
                        login == null -> "检查中…"
                        !login.installed -> "服务端未安装 Spider_XHS"
                        login.loggedIn -> "已登录：${login.name.ifBlank { "小红书账号" }}"
                        login.expired -> "登录已失效，需要重新扫码"
                        else -> "未登录"
                    },
                    statusColor = if (login?.loggedIn == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    if (login?.loggedIn == true) {
                        SettingsActionButton(text = "切换账号", onClick = actions::switchXhsAccount)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutXhs)
                    } else if (login?.installed != false) {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openXhsLoginDialog)
                    }
                }
                AccountRow(platform = "抖音", status = "未实现", statusColor = MaterialTheme.colorScheme.onSurfaceVariant) {}
                Text(
                    "登录信息只保存在解析服务那台电脑上，不在电视里。B站账号与「直播」页共用。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { SettingsActionButton(text = "关闭", onClick = onDismiss) },
    )
}

@Composable
private fun AccountRow(
    platform: String,
    status: String,
    statusColor: Color,
    actionsContent: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(platform, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(status, color = statusColor, style = MaterialTheme.typography.bodyMedium)
        }
        actionsContent()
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
    val player = remember(platform) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultHttpDataSource.Factory()
                        .setAllowCrossProtocolRedirects(true)
                        .setDefaultRequestProperties(
                            mapOf(
                                "Referer" to platform.referer,
                                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                            ),
                        ),
                ),
            )
            .build()
            .apply {
                playWhenReady = true
                repeatMode = Player.REPEAT_MODE_OFF // 播完自动下一条（见 STATE_ENDED）
            }
    }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var paused by remember { mutableStateOf(false) }
    var seekHint by remember { mutableStateOf("") }
    var seekHintCount by remember { mutableIntStateOf(0) }
    var hintVisible by remember { mutableStateOf(true) }
    var speedIndex by remember { mutableIntStateOf(0) } // 倍速，换视频后保持
    var okLongPressHandled by remember { mutableStateOf(false) }
    var redLongPressHandled by remember { mutableStateOf(false) }
    var danmakuSettingsVisible by remember { mutableStateOf(false) }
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
    LaunchedEffect(state.shortVideoCommentsVisible) {
        if (state.shortVideoCommentsVisible) commentsListState.scrollToItem(0)
    }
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
    LaunchedEffect(infoShowCount) {
        delay(SHORT_VIDEO_HINT_MS)
        infoVisible = false
    }
    LaunchedEffect(state.shortVideoIndex) { showInfo() }
    LaunchedEffect(play?.liked, play?.collected) { showInfo() }
    val focus = remember { FocusRequester() }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                actions.onShortVideoPlaybackError()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) actions.switchShortVideo(1)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(play?.url) {
        if (play == null) {
            player.stop()
            return@LaunchedEffect
        }
        paused = false
        player.setMediaItem(MediaItem.fromUri(play.url))
        player.prepare()
        player.play()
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

    fun seekBy(deltaMs: Long) {
        val target = (player.currentPosition + deltaMs).coerceIn(0L, (player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
        player.seekTo(target)
        seekHint = if (deltaMs > 0) "快进 ${deltaMs / 1000} 秒" else "快退 ${-deltaMs / 1000} 秒"
        seekHintCount++
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                // 左右键长按会连续触发 KeyDown，用 KeyDown 实现连续快进；其余键在 KeyUp 时处理
                if (event.type == KeyEventType.KeyDown) {
                    when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-SHORT_VIDEO_SEEK_MS); return@onPreviewKeyEvent true }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(SHORT_VIDEO_SEEK_MS); return@onPreviewKeyEvent true }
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
                    // 历史抽屉或评论区开着时上下键滚动/选择，否则切换视频
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        if (state.shortVideoHistoryVisible) {
                            if (state.shortVideoHistory.isNotEmpty()) {
                                val next = (historySelectedIndex - 1).coerceAtLeast(0)
                                historySelectedIndex = next
                                scope.launch { historyListState.animateScrollToItem(next) }
                            }
                        } else if (state.shortVideoCommentsVisible) {
                            scope.launch { commentsListState.animateScrollToItem((commentsListState.firstVisibleItemIndex - 1).coerceAtLeast(0)) }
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
                        } else if (state.shortVideoCommentsVisible) {
                            scope.launch { commentsListState.animateScrollToItem(commentsListState.firstVisibleItemIndex + 1) }
                        } else {
                            actions.switchShortVideo(1)
                        }
                        true
                    }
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
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> true
                    // 历史抽屉开着时确认键切换播放，否则显示视频信息
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> {
                        if (state.shortVideoHistoryVisible) {
                            state.shortVideoHistory.getOrNull(historySelectedIndex)?.let { selected ->
                                actions.playShortVideoItem(selected)
                            }
                        } else {
                            showInfo()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_MEDIA_PLAY, AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        when (code) {
                            AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                            AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
                            else -> if (player.playWhenReady) player.pause() else player.play()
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
        // 底部：标题、作者、点赞、收藏；进度条
        if (infoVisible || paused || state.shortVideoError != null) Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color(0x66000000))
                .padding(horizontal = 32.dp, vertical = 18.dp),
        ) {
            item?.let {
                Text(
                    text = it.title.ifBlank { platform.defaultVideoTitle },
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(modifier = Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    val meta = Color(0xFFDDDDDD)
                    if (it.author.isNotBlank()) Text("@${it.author}", color = meta, style = MaterialTheme.typography.bodyMedium)
                    // 点赞（红键）/ 收藏（黄键）：点过的变色
                    Text(
                        text = "♥ ${play?.likedCount?.ifBlank { null } ?: it.likes}",
                        color = if (play?.liked == true) Color(0xFFFF4D6A) else meta,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (play?.liked == true) FontWeight.Bold else FontWeight.Normal,
                    )
                    if (play != null) {
                        Text(
                            text = "★ ${play.collectedCount}",
                            color = if (play.collected) Color(0xFFFFC53D) else meta,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (play.collected) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                    if (speedIndex != 0) {
                        Text(formatSpeed(SHORT_VIDEO_SPEEDS[speedIndex]), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text("${state.shortVideoIndex + 1}/${state.shortVideos.size}", color = meta, style = MaterialTheme.typography.bodyMedium)
                }
            }
            state.shortVideoError?.let {
                Text(text = it, modifier = Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
            }
            Row(modifier = Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                Box(modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x55FFFFFF))) {
                    Box(modifier = Modifier.fillMaxWidth(fraction).height(4.dp).background(MaterialTheme.colorScheme.primary))
                }
                Text(
                    text = "${formatClock(positionMs)} / ${formatClock(durationMs)}",
                    modifier = Modifier.padding(start = 12.dp),
                    color = Color(0xFFDDDDDD),
                    style = MaterialTheme.typography.bodySmall,
                )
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
        if (hintVisible) {
            ShortVideoChip(
                platform.playerHintText,
                Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
            )
        }
    }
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

/** 右侧评论区：上下键滚动，返回键 / 蓝键关闭。 */
@Composable
private fun ShortVideoComments(state: TvBoxUiState, listState: LazyListState, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(440.dp)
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

/** 小红书扫码登录：二维码由解析服务向小红书申请，登录 Cookie 只保存在服务端。 */
@Composable
private fun XhsLoginDialog(state: TvBoxUiState, actions: TvBoxViewModel) {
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
                        Text("已登录：${login?.name?.ifBlank { null } ?: "小红书账号"}", style = MaterialTheme.typography.titleMedium)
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
