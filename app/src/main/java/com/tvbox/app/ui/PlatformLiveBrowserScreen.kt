package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tvbox.app.domain.PlatformLiveCategory
import com.tvbox.app.domain.PlatformLiveParentCategory
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.ShortcutKeyLabel
import com.tvbox.app.ui.theme.TvColors

@Composable
internal fun PlatformLiveBrowserScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val cinema = state.appSettings.theme == TvTheme.Cinema
    val favorites = state.platformLiveDestination == PlatformLiveDestination.Favorites
    val favoriteFocus = remember { FocusRequester() }
    val siteFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var restoreRoomFocus by remember { mutableStateOf(true) }
    var accountsVisible by remember { mutableStateOf(false) }
    var searchDialogVisible by remember { mutableStateOf(false) }
    if (accountsVisible && !state.bilibiliLoginDialogVisible && !state.douyinLoginDialogVisible && !state.xhsLoginDialogVisible) {
        PlatformLiveAccountsDialog(state, actions, onDismiss = { accountsVisible = false })
    }
    if (searchDialogVisible) {
        PlatformLiveSearchDialog(
            initialQuery = state.platformLiveRoomQuery,
            onSearch = { query ->
                searchDialogVisible = false
                actions.searchPlatformLiveRooms(query)
            },
            onClear = {
                searchDialogVisible = false
                actions.searchPlatformLiveRooms("")
            },
            onDismiss = { searchDialogVisible = false },
        )
    }
    val favoritesEmpty = favorites && state.platformLiveRooms.isEmpty()
    LaunchedEffect(favoritesEmpty) {
        if (favoritesEmpty || state.platformLiveSites.isEmpty()) favoriteFocus.requestPlayerControlFocus()
    }

    val onFavorites = {
        restoreRoomFocus = false
        if (favorites) actions.returnToPlatformLiveBrowse() else actions.openPlatformLiveFavorites()
    }
    val onSite = { site: PlatformLiveSite ->
        restoreRoomFocus = false
        actions.selectPlatformLiveSite(site)
    }
    val onGroup = { group: PlatformLiveParentCategory ->
        restoreRoomFocus = false
        actions.selectPlatformLiveParentCategory(group)
    }
    val onCategory = { category: PlatformLiveCategory ->
        if (category.id != state.platformLiveSelectedCategory?.id || state.platformLiveError != null) {
            restoreRoomFocus = false
            actions.selectPlatformLiveCategory(category)
        }
    }

    if (state.useMobileLayout) {
        PlatformLiveRoomsPanel(
            state = state, actions = actions, favoritesMode = favorites,
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            restoreRoomFocus = false, phone = true,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MobilePageHeading(if (favorites) "收藏的直播间" else "直播") {
                    if (!favorites) {
                        androidx.compose.material3.TextButton(onClick = { accountsVisible = true }) {
                            Text("账号", color = TvColors.TextPrimary, maxLines = 1)
                        }
                    }
                    androidx.compose.material3.TextButton(onClick = onFavorites) {
                        Text(if (favorites) "返回" else "☆ 收藏", color = TvColors.TextPrimary, maxLines = 1)
                    }
                }
                if (!favorites) {
                    if (state.platformLiveSites.isNotEmpty()) {
                        val siteRow = rememberLazyListState()
                        val activeSite = state.platformLiveSelectedSite?.id
                        LaunchedEffect(activeSite, state.platformLiveSites) {
                            val index = state.platformLiveSites.indexOfFirst { it.id == activeSite }
                            if (index >= 0 && siteRow.layoutInfo.visibleItemsInfo.none { it.index == index }) siteRow.scrollToItem(index)
                        }
                        LazyRow(Modifier.fillMaxWidth(), state = siteRow, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.platformLiveSites, key = { it.id }) { site ->
                                PlatformLiveOption(site.name, site.id == activeSite, platform = true, onClick = { onSite(site) })
                            }
                        }
                    }
                    if (state.platformLiveDestination == PlatformLiveDestination.Rooms) {
                        PlatformLiveRoomSearch(state, actions, phone = true)
                    }
                    if (state.platformLiveParentCategories.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (state.platformLiveParentCategories.size > 1) {
                                PlatformLiveGroupMenu(state.platformLiveParentCategories, state.platformLiveSelectedParentCategory,
                                    compact = true, onSelect = onGroup)
                            }
                            PlatformLiveCategoryTabs(state, onCategory, Modifier.weight(1f), phone = true)
                        }
                    }
                }
            }
        }
        return
    }
    PageSurface { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding).onKeyEvent { event ->
                val digit = when (event.nativeKeyEvent.keyCode) {
                    in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 ->
                        event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_0
                    in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 ->
                        event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0
                    else -> return@onKeyEvent false
                }
                if (digit == 0) {
                    if (event.type == KeyEventType.KeyUp) {
                        onFavorites()
                        runCatching { favoriteFocus.requestFocus() }
                    }
                    true
                } else {
                    val target = state.platformLiveSites.getOrNull(digit - 1) ?: return@onKeyEvent false
                    if (event.type == KeyEventType.KeyUp) {
                        onSite(target)
                        runCatching { siteFocusRequesters[target.id]?.requestFocus() }
                    }
                    true
                }
            },
        ) {
            val usePlatformRail = false
            Row(Modifier.fillMaxSize()) {
                if (usePlatformRail) {
                    PlatformLiveSiteRail(state, favorites, favoriteFocus, siteFocusRequesters, onSite, onFavorites)
                    Box(Modifier.fillMaxHeight().width(1.dp).background(TvColors.Border))
                }
                PlatformLiveRoomsPanel(
                    state = state,
                    actions = actions,
                    favoritesMode = favorites,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    restoreRoomFocus = restoreRoomFocus,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // 顶栏（与短视频浏览页统一）：左侧标题 + 平台 Tab（含 1~9/0 快捷键），右侧搜索与账号
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "直播",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            val siteRow = rememberLazyListState()
                            val activeSiteId = state.platformLiveSelectedSite?.id
                            LazyRow(
                                modifier = Modifier.weight(1f).focusGroup(),
                                state = siteRow,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                itemsIndexed(state.platformLiveSites, key = { _, site -> site.id }) { index, site ->
                                    val requester = siteFocusRequesters.getOrPut(site.id) { FocusRequester() }
                                    PlatformLiveOption(
                                        text = site.name,
                                        selected = !favorites && site.id == activeSiteId,
                                        modifier = Modifier.focusRequester(requester),
                                        platform = true,
                                        shortcutKey = (index + 1).takeIf { it <= 9 },
                                        onClick = { onSite(site) },
                                    )
                                }
                                item(key = "favorites_tab") {
                                    PlatformLiveFavoriteOption(favorites, favoriteFocus, onFavorites)
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!favorites && state.platformLiveDestination == PlatformLiveDestination.Rooms) {
                                    val query = state.platformLiveRoomQuery.trim()
                                    PlatformLiveOption(
                                        text = if (query.isNotEmpty()) "搜索：$query" else "搜索",
                                        selected = query.isNotEmpty() || searchDialogVisible,
                                        onClick = { searchDialogVisible = true },
                                    )
                                }
                                PlatformLiveOption(
                                    text = "账号",
                                    selected = accountsVisible,
                                    onClick = { accountsVisible = true },
                                )
                            }
                        }
                        if (!favorites && state.platformLiveParentCategories.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().focusGroup(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (state.platformLiveParentCategories.size > 1) {
                                    PlatformLiveGroupMenu(
                                        state.platformLiveParentCategories,
                                        state.platformLiveSelectedParentCategory,
                                        onSelect = onGroup,
                                    )
                                }
                                PlatformLiveCategoryTabs(state, onCategory, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlatformLiveBrowseFilters(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    cinema: Boolean,
    favorites: Boolean,
    onGroup: (PlatformLiveParentCategory) -> Unit,
    onCategory: (PlatformLiveCategory) -> Unit,
) {
    val site = state.platformLiveSelectedSite
    val group = state.platformLiveSelectedParentCategory
    val category = state.platformLiveSelectedCategory
    val hasGroups = !favorites && state.platformLiveParentCategories.isNotEmpty()
    val showRooms = favorites || state.platformLiveDestination == PlatformLiveDestination.Rooms

    Column {
        if (hasGroups && !cinema) {
            Row(
                modifier = Modifier.fillMaxWidth().focusGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PlatformLiveGroupMenu(state.platformLiveParentCategories, group, onSelect = onGroup)
                PlatformLiveCategoryTabs(state, onCategory, Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
        if (cinema && hasGroups) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                site?.let { Text(it.name + " /", style = MaterialTheme.typography.bodySmall, color = TvColors.TextSecondary) }
                PlatformLiveGroupMenu(state.platformLiveParentCategories, group, compact = true, onSelect = onGroup)
            }
            Spacer(Modifier.height(4.dp))
        }
        if (showRooms) {
            val title = if (favorites) "收藏的直播间" else category?.name ?: "直播间"
            PlatformLiveRoomHeading(title, cinema)
        }
        if (cinema && hasGroups) {
            Spacer(Modifier.height(5.dp))
            PlatformLiveCategoryTabs(state, onCategory, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun PlatformLiveSiteRail(
    state: TvBoxUiState,
    favorites: Boolean,
    favoriteFocus: FocusRequester,
    siteFocusRequesters: MutableMap<String, FocusRequester>,
    onSite: (PlatformLiveSite) -> Unit,
    onFavorites: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.width(126.dp).fillMaxHeight().background(TvColors.Surface).focusGroup(),
        contentPadding = PaddingValues(9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(state.platformLiveSites, key = { _, site -> site.id }) { index, site ->
            val requester = siteFocusRequesters.getOrPut(site.id) { FocusRequester() }
            PlatformLiveOption(
                text = site.name,
                selected = !favorites && site.id == state.platformLiveSelectedSite?.id,
                modifier = Modifier.fillMaxWidth().focusRequester(requester),
                leading = true,
                shortcutKey = (index + 1).takeIf { it <= 9 },
                onClick = { onSite(site) },
            )
        }
        item(key = "favorites") {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (state.platformLiveSites.isNotEmpty()) HorizontalDivider(color = TvColors.Border)
                PlatformLiveFavoriteOption(favorites, favoriteFocus, onFavorites, inRail = true)
            }
        }
    }
}

@Composable
private fun PlatformLiveSiteTabs(
    state: TvBoxUiState,
    favorites: Boolean,
    siteFocusRequesters: MutableMap<String, FocusRequester>,
    onSite: (PlatformLiveSite) -> Unit,
) {
    HorizontalDivider(color = TvColors.Border)
    LazyRow(
        modifier = Modifier.fillMaxWidth().background(TvColors.Surface).focusGroup(),
        contentPadding = PaddingValues(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(state.platformLiveSites, key = { _, site -> site.id }) { index, site ->
            val requester = siteFocusRequesters.getOrPut(site.id) { FocusRequester() }
            PlatformLiveOption(
                text = site.name,
                selected = !favorites && site.id == state.platformLiveSelectedSite?.id,
                modifier = Modifier.focusRequester(requester),
                platform = true,
                shortcutKey = (index + 1).takeIf { it <= 9 },
                onClick = { onSite(site) },
            )
        }
    }
    HorizontalDivider(color = TvColors.Border)
}

@Composable
private fun PlatformLiveFavoriteOption(
    selected: Boolean,
    focus: FocusRequester,
    onClick: () -> Unit,
    inRail: Boolean = false,
) {
    val modifier = Modifier.focusRequester(focus)
    PlatformLiveOption(
        text = if (selected) "★ 收藏" else "☆ 收藏",
        selected = selected,
        modifier = if (inRail) modifier.fillMaxWidth() else modifier,
        leading = inRail,
        shortcutKey = 0,
        onClick = onClick,
    )
}

@Composable
private fun PlatformLiveCategoryTabs(
    state: TvBoxUiState,
    onCategory: (PlatformLiveCategory) -> Unit,
    modifier: Modifier,
    phone: Boolean = false,
) {
    val groupId = state.platformLiveSelectedParentCategory?.id
    val selectedId = state.platformLiveSelectedCategory?.id
    val categories = remember(groupId, state.platformLiveCategories) {
        state.platformLiveCategories.filter { it.parentId == groupId }
    }
    key(state.platformLiveSelectedSite?.id, groupId) {
        val row = rememberLazyListState()
        LaunchedEffect(selectedId, categories) {
            val index = categories.indexOfFirst { it.id == selectedId }
            if (index >= 0 && row.layoutInfo.visibleItemsInfo.none { it.index == index }) row.scrollToItem(index)
        }
        LazyRow(
            modifier = modifier.focusGroup(),
            state = row,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(categories, key = { it.id }) { category ->
                if (phone) MobileUnderlineTab(category.name, category.id == selectedId, { onCategory(category) })
                else PlatformLiveOption(category.name, category.id == selectedId, onClick = { onCategory(category) })
            }
        }
    }
}

@Composable
private fun PlatformLiveSearchDialog(
    initialQuery: String,
    onSearch: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialQuery) { mutableStateOf(initialQuery) }
    val inputFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { inputFocus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("搜索直播间") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth().focusRequester(inputFocus),
                singleLine = true,
                placeholder = { Text("输入主播名或直播间标题...") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch(draft) }),
            )
        },
        confirmButton = {
            SettingsActionButton(text = "搜索", onClick = { onSearch(draft) })
        },
        dismissButton = {
            if (initialQuery.isNotBlank() || draft.isNotBlank()) {
                SettingsActionButton(text = "清除搜索", onClick = onClear)
            } else {
                SettingsActionButton(text = "取消", onClick = onDismiss)
            }
        },
    )
}

@Composable
private fun PlatformLiveRoomHeading(
    title: String,
    cinema: Boolean,
) {
    val style = if (cinema) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge
    Text(
        text = title,
        modifier = Modifier.fillMaxWidth(),
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PlatformLiveGroupMenu(
    groups: List<PlatformLiveParentCategory>,
    selectedGroup: PlatformLiveParentCategory?,
    compact: Boolean = false,
    onSelect: (PlatformLiveParentCategory) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var restoreAnchor by remember { mutableStateOf(false) }
    val anchorFocus = remember { FocusRequester() }
    val selectedItemFocus = remember { FocusRequester() }
    LaunchedEffect(expanded) {
        if (!expanded && restoreAnchor) {
            restoreAnchor = false
            anchorFocus.requestPlayerControlFocus()
        }
    }
    val dismiss = {
        expanded = false
        restoreAnchor = true
    }
    Box {
        PlatformLiveOption(
            text = "${selectedGroup?.name ?: "一级分类"} ▾",
            selected = expanded,
            modifier = Modifier.focusRequester(anchorFocus),
            quiet = compact,
            onClick = { expanded = true },
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = dismiss,
            modifier = Modifier.heightIn(max = 320.dp),
        ) {
            LaunchedEffect(Unit) { selectedItemFocus.requestPlayerControlFocus() }
            groups.forEachIndexed { index, group ->
                val selected = group.id == selectedGroup?.id
                val isInitial = selected || (selectedGroup == null && index == 0)
                var focused by remember(group.id) { mutableStateOf(false) }
                DropdownMenuItem(
                    text = {
                        Text(
                            group.name,
                            color = if (selected || focused) TvColors.AccentStrong else TvColors.TextPrimary,
                        )
                    },
                    onClick = {
                        dismiss()
                        onSelect(group)
                    },
                    modifier = (if (isInitial) Modifier.focusRequester(selectedItemFocus) else Modifier)
                        .onFocusChanged { focused = it.isFocused }
                        .background(if (focused) TvColors.AccentSoft else Color.Transparent)
                        .semantics { this.selected = selected },
                )
            }
        }
    }
}

@Composable
private fun PlatformLiveOption(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    platform: Boolean = false,
    leading: Boolean = false,
    quiet: Boolean = false,
    shortcutKey: Int? = null,
) {
    val shape = RoundedCornerShape(7.dp)
    var focused by remember { mutableStateOf(false) }
    val color = when {
        focused -> Color.White
        selected -> TvColors.AccentStrong
        else -> TvColors.TextPrimary
    }
    Column(
        modifier = modifier
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .border(
                if (focused) 2.dp else 1.dp,
                when {
                    focused -> TvColors.FocusRing
                    platform || quiet -> Color.Transparent
                    else -> TvColors.Border
                },
                shape,
            )
            .background(
                when {
                    focused -> TvColors.AccentSoft
                    !platform && selected -> TvColors.SurfaceRaised
                    platform || quiet -> Color.Transparent
                    else -> TvColors.Surface
                },
            )
            .semantics { this.selected = selected }
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = if (quiet) 38.dp else 44.dp),
        horizontalAlignment = if (leading) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = when {
                platform -> 15.dp
                quiet -> 6.dp
                else -> 12.dp
            }, vertical = if (quiet) 5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text,
                color = color,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
            if (shortcutKey != null) {
                ShortcutKeyLabel(shortcutKey)
            }
        }
        if (platform) {
            Box(Modifier.width(34.dp).height(2.dp).background(if (selected) TvColors.Accent else Color.Transparent))
        }
    }
}
