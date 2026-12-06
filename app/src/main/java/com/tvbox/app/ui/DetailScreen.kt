package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tvbox.app.ui.components.tvFocusScale
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PlayEpisode
import com.tvbox.app.domain.PlaybackAgent
import com.tvbox.app.domain.PlaybackHealthSnapshot
import kotlinx.coroutines.launch
import com.tvbox.app.domain.PlaybackIssueType
import com.tvbox.app.domain.PlaySource
import com.tvbox.app.domain.playbackHealthKey
import com.tvbox.app.ui.components.CategoryPill
import com.tvbox.app.ui.components.ErrorState
import com.tvbox.app.ui.components.InfoLine
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.PosterImage
import com.tvbox.app.ui.components.SmallMeta
import com.tvbox.app.ui.theme.TvColors
import com.tvbox.app.ui.theme.TvLayout

private val EpisodeButtonHorizontalPadding = 12.dp
private val EpisodeButtonVerticalPadding = 10.dp

@Composable
fun DetailScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    PageSurface { padding ->
        when {
            state.detailLoading -> LoadingState(text = "正在加载详情", modifier = Modifier.padding(padding))
            state.detailError != null -> ErrorState(
                message = state.detailError,
                onRetry = actions::retryCurrent,
                modifier = Modifier.padding(padding),
            )
            state.detailMovie == null -> ErrorState(
                message = "影片详情为空",
                onRetry = actions::goBack,
                modifier = Modifier.padding(padding),
            )
            else -> {
                val movie = state.detailMovie
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    val compact = maxHeight < 560.dp
                    val posterWidth = if (compact) 136.dp else 210.dp
                    val horizontalGap = if (compact) 18.dp else 28.dp
                    val headerMaxHeight = if (compact) 235.dp else 330.dp
                    val descriptionLines = if (compact) 3 else 5
                    val sectionGap = if (compact) 10.dp else 20.dp
                    val selectedSource = movie.playSources.getOrNull(state.selectedSourceIndex)
                    val canPlay = selectedSource?.episodes?.isNotEmpty() == true
                    var descriptionDialogVisible by remember(movie.id) { mutableStateOf(false) }

                    if (descriptionDialogVisible) {
                        MovieDescriptionDialog(
                            movie = movie,
                            onDismiss = { descriptionDialogVisible = false },
                        )
                    }

                    Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = headerMaxHeight),
                    ) {
                        PosterImage(
                            movie = movie,
                            modifier = Modifier
                                .width(posterWidth)
                                .aspectRatio(2f / 3f),
                        )
                        Spacer(modifier = Modifier.width(horizontalGap))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = movie.name,
                                        style = MaterialTheme.typography.headlineLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SmallMeta(movie.typeName)
                                        SmallMeta(movie.year)
                                        SmallMeta(movie.remarks)
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    DetailActionButton(
                                        text = "立即播放",
                                        enabled = canPlay,
                                        onClick = {
                                            actions.openPlayer(
                                                state.selectedSourceIndex,
                                                state.selectedEpisodeIndex,
                                            )
                                        },
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    DetailActionButton(
                                        text = "返回",
                                        onClick = actions::goBack,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(if (compact) 6.dp else 14.dp))
                            InfoLine(label = "主演", value = movie.actor)
                            InfoLine(label = "导演", value = movie.director)
                            val areaAndLang = listOf(movie.area, movie.language).filter { it.isNotBlank() }.joinToString(" · ")
                            InfoLine(label = "地区/语言", value = areaAndLang)
                            Spacer(modifier = Modifier.height(if (compact) 6.dp else 10.dp))
                            DetailDescriptionCard(
                                description = movie.description.ifBlank { "暂无简介" },
                                maxLines = descriptionLines,
                                onClick = { descriptionDialogVisible = true },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(sectionGap))
                    Text(
                        text = "播放线路",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (
                        state.detailTotalSources > 1 &&
                        state.detailCompletedSources < state.detailTotalSources
                    ) {
                        Text(
                            text = "正在补充播放线路（${state.detailCompletedSources}/${state.detailTotalSources}）",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    PlaySourceTabs(
                        movie = movie,
                        selectedIndex = state.selectedSourceIndex,
                        selectedEpisodeIndex = state.selectedEpisodeIndex,
                        playbackHealth = state.playbackHealth,
                        onSelect = actions::selectPlaySource,
                    )
                    Spacer(modifier = Modifier.height(if (compact) 10.dp else 16.dp))
                    EpisodeGrid(
                        source = movie.playSources.getOrNull(state.selectedSourceIndex),
                        selectedEpisodeIndex = state.selectedEpisodeIndex,
                        onEpisode = { episodeIndex -> actions.openPlayer(state.selectedSourceIndex, episodeIndex) },
                        modifier = Modifier.weight(1f),
                    )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaySourceTabs(
    movie: Movie,
    selectedIndex: Int,
    selectedEpisodeIndex: Int,
    playbackHealth: PlaybackHealthSnapshot,
    onSelect: (Int) -> Unit,
) {
    val sources = movie.playSources
    if (sources.isEmpty()) {
        Text("暂无可播放源", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val playbackAgent = remember { PlaybackAgent() }
    val nowMs = System.currentTimeMillis()
    val recommendedIndex = playbackAgent.selectBestSource(
        movie = movie,
        requestedSourceIndex = selectedIndex,
        episodeIndex = selectedEpisodeIndex,
        healthSnapshot = playbackHealth,
        nowMs = nowMs,
    )?.sourceIndex
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp), // 留出聚焦放大和边框的空间
    ) {
        itemsIndexed(sources) { index, source ->
            val statusLabel = playSourceStatusLabel(
                movieId = movie.id,
                source = source,
                sourceIndex = index,
                episodeIndex = selectedEpisodeIndex,
                playbackHealth = playbackHealth,
                recommendedIndex = recommendedIndex,
                nowMs = nowMs,
            )
            CategoryPill(
                label = listOfNotNull(source.name, statusLabel).joinToString(" · "),
                selected = index == selectedIndex,
                onClick = { onSelect(index) },
            )
        }
    }
}

@Composable
private fun EpisodeGrid(
    source: PlaySource?,
    selectedEpisodeIndex: Int,
    onEpisode: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val episodes = source?.episodes.orEmpty()
    if (episodes.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("当前播放源暂无剧集", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val safeSelectedEpisodeIndex = selectedEpisodeIndex.coerceIn(0, episodes.lastIndex)
    val gridState = rememberLazyGridState()
    val focusRequesters = remember(episodes.map { it.title }) {
        List(episodes.size) { FocusRequester() }
    }

    LaunchedEffect(safeSelectedEpisodeIndex) {
        withFrameNanos { }
        if (gridState.layoutInfo.visibleItemsInfo.none { it.index == safeSelectedEpisodeIndex }) {
            gridState.scrollToItem(safeSelectedEpisodeIndex)
        }
        withFrameNanos { }
        runCatching {
            focusRequesters[safeSelectedEpisodeIndex].requestFocus()
        }
    }

    val textStyle = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading)
    val textMeasurer = rememberTextMeasurer()
    val spacing = 12.dp
    val density = LocalDensity.current
    val gapWidth = with(density) { spacing.roundToPx() }
    val horizontalPadding = with(density) { EpisodeButtonHorizontalPadding.roundToPx() } * 2
    val verticalPadding = with(density) { EpisodeButtonVerticalPadding.roundToPx() } * 2
    val baseWidth = TvLayout.EpisodeGridMinWidth
    val baseWidthPx = with(density) { baseWidth.roundToPx() }
    val titles = remember(episodes) { episodes.map { it.title }.distinct() }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val gridWidth = constraints.maxWidth
        val (columnCount, textHeight) = remember(
            titles, textMeasurer, textStyle, gridWidth, baseWidthPx, gapWidth, horizontalPadding,
        ) {
            val unwrappedSizes = titles.map { title ->
                textMeasurer.measure(title, style = textStyle, softWrap = false).size
            }
            val widest = unwrappedSizes.maxOf { it.width } + horizontalPadding
            // Cap the requested width near two standard cells; longer titles can wrap.
            val desiredWidth = widest.coerceIn(baseWidthPx, baseWidthPx * 2 + gapWidth)
            val columns = ((gridWidth + gapWidth) / (desiredWidth + gapWidth)).coerceAtLeast(1)
            val cellWidth = (gridWidth - gapWidth * (columns - 1)) / columns
            val textWidth = (cellWidth - horizontalPadding).coerceAtLeast(1)
            val tallest = unwrappedSizes.indices.maxOf { index ->
                val unwrapped = unwrappedSizes[index]
                if (unwrapped.width <= textWidth) unwrapped.height else {
                    textMeasurer.measure(titles[index], style = textStyle, constraints = Constraints(maxWidth = textWidth))
                        .size.height
                }
            }
            columns to tallest
        }
        val buttonHeight = with(density) { (textHeight + verticalPadding).toDp() }.coerceAtLeast(48.dp)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnCount),
            state = gridState,
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                items = episodes,
                key = { index, episode -> "$index-${episode.url}" },
            ) { index, episode ->
                EpisodeButton(
                    episode = episode,
                    height = buttonHeight,
                    textStyle = textStyle,
                    focusRequester = focusRequesters[index],
                    onClick = { onEpisode(index) },
                )
            }
        }
    }
}

@Composable
private fun DetailDescriptionCard(
    description: String,
    maxLines: Int,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    var focused by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .border(if (focused) 2.dp else 0.dp, if (focused) TvColors.Accent else MaterialTheme.colorScheme.surface.copy(alpha = 0f), shape)
            .clip(shape)
            .clickable(onClick = onClick)
            .focusable(),
        shape = shape,
        color = if (focused) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
    ) {
        Column(modifier = Modifier.padding(horizontal = if (focused) 10.dp else 0.dp, vertical = 4.dp)) {
            Text(
                text = description,
                color = if (focused) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (focused) {
                Text(
                    text = "按确认键查看完整简介",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun MovieDescriptionDialog(
    movie: Movie,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${movie.name} · 简介", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier
                    .width(640.dp)
                    .heightIn(max = 360.dp)
                    .verticalScroll(scrollState)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.nativeKeyEvent.keyCode) {
                            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                                scope.launch { scrollState.animateScrollTo((scrollState.value + 140).coerceAtMost(scrollState.maxValue)) }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                                scope.launch { scrollState.animateScrollTo((scrollState.value - 140).coerceAtLeast(0)) }
                                true
                            }
                            else -> false
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (movie.actor.isNotBlank()) InfoLine(label = "主演", value = movie.actor)
                if (movie.director.isNotBlank()) InfoLine(label = "导演", value = movie.director)
                val areaAndLang = listOf(movie.area, movie.language).filter { it.isNotBlank() }.joinToString(" · ")
                if (areaAndLang.isNotBlank()) InfoLine(label = "地区/语言", value = areaAndLang)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = movie.description.ifBlank { "暂无简介" },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
        confirmButton = {
            SettingsActionButton(
                text = "关闭（上下键滚动）",
                onClick = onDismiss,
                modifier = Modifier
                    .focusRequester(closeFocus)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.nativeKeyEvent.keyCode) {
                            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                                scope.launch { scrollState.animateScrollTo((scrollState.value + 140).coerceAtMost(scrollState.maxValue)) }
                                true
                            }
                            AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                                scope.launch { scrollState.animateScrollTo((scrollState.value - 140).coerceAtLeast(0)) }
                                true
                            }
                            else -> false
                        }
                    },
            )
        },
    )
}

@Composable
private fun DetailActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        focused -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        focused -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier
            .width(124.dp)
            .tvFocusScale(shape = shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .border(if (focused) 3.dp else 1.dp, if (focused) TvColors.Accent else TvColors.Border, shape)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick)
            .focusable(enabled = enabled),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun EpisodeButton(
    episode: PlayEpisode,
    height: Dp,
    textStyle: TextStyle,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    var focused by remember { mutableStateOf(false) }
    val containerColor = if (focused) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (focused) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier
            .focusRequester(focusRequester)
            .tvFocusScale(shape = shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .border(if (focused) 3.dp else 1.dp, if (focused) TvColors.Accent else TvColors.Border, shape)
            .clip(shape)
            .background(containerColor)
            .clickable(onClick = onClick)
            .focusable(),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = height)
                .padding(horizontal = EpisodeButtonHorizontalPadding, vertical = EpisodeButtonVerticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = episode.title,
                modifier = Modifier.fillMaxWidth(),
                style = textStyle,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun playSourceStatusLabel(
    movieId: Int,
    source: PlaySource,
    sourceIndex: Int,
    episodeIndex: Int,
    playbackHealth: PlaybackHealthSnapshot,
    recommendedIndex: Int?,
    nowMs: Long,
): String? {
    val key = playbackHealthKey(movieId, episodeIndex, source)
    return when (playbackHealth.entryFor(key)?.recentIssueType(nowMs)) {
        PlaybackIssueType.Error -> "近期失败"
        PlaybackIssueType.SlowBuffer -> "较慢"
        null -> if (sourceIndex == recommendedIndex) "推荐" else null
    }
}
