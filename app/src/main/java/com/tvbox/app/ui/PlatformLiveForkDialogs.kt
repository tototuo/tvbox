package com.tvbox.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tvbox.app.data.BilibiliLoginStatus

/** 统一渲染各平台的扫码登录弹窗（直播页与短视频页共用）。 */
@Composable
internal fun AccountLoginDialogs(state: TvBoxUiState, actions: TvBoxViewModel) {
    if (state.bilibiliLoginDialogVisible) BilibiliLoginDialog(state = state, actions = actions)
    if (state.douyinLoginDialogVisible) DouyinLoginDialog(state = state, actions = actions)
    if (state.xhsLoginDialogVisible) XhsLoginDialog(state = state, actions = actions)
}

/** 统一账号管理（直播页与短视频页共用）：B站本机直连保存，抖音 / 小红书由解析服务保存。 */
@Composable
internal fun PlatformLiveAccountsDialog(state: TvBoxUiState, actions: TvBoxViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) {
        if (state.bilibiliLogin == null && state.bilibiliLoginStatusError == null) actions.refreshBilibiliLoginStatus()
        if (state.douyinLogin == null && state.douyinLoginStatusError == null) actions.refreshDouyinLoginStatus()
        if (state.xhsLogin == null && state.xhsLoginError == null) actions.refreshXhsLoginStatus()
    }
    val login = state.bilibiliLogin
    val (bilibiliStatus, bilibiliColor) = bilibiliLoginStatusLine(login, state.bilibiliLoginStatusError)
    val douyin = state.douyinLogin
    val (douyinStatus, douyinColor) = when {
        state.douyinLoginStatusError != null -> "状态查询失败：${state.douyinLoginStatusError}" to MaterialTheme.colorScheme.error
        douyin == null -> "正在检测 Cookie..." to MaterialTheme.colorScheme.onSurfaceVariant
        douyin.loggedIn -> {
            val exp = douyin.expireDate.takeIf { it.isNotBlank() }?.let { "（有效期至 $it）" }.orEmpty()
            "✓ 已登录 · 已解锁原画 / 蓝光$exp" to MaterialTheme.colorScheme.primary
        }
        douyin.expired -> "✗ Cookie 已过期（请重新扫码登录）" to MaterialTheme.colorScheme.error
        else -> "未登录（通过解析服务登录可解锁原画）" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val xhs = state.xhsLogin
    val (xhsStatus, xhsColor) = when {
        state.xhsLoginError != null -> "无法连接解析服务" to MaterialTheme.colorScheme.error
        xhs == null -> "正在检查小红书登录…" to MaterialTheme.colorScheme.onSurfaceVariant
        !xhs.installed -> "服务端未安装 Spider_XHS" to MaterialTheme.colorScheme.onSurfaceVariant
        xhs.loggedIn -> "✓ 已登录：${xhs.name.ifBlank { "小红书账号" }}" to MaterialTheme.colorScheme.primary
        xhs.expired -> "✗ 登录已失效，需要重新扫码" to MaterialTheme.colorScheme.error
        else -> "未登录（短视频 / 小红书直播需要登录）" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("账号管理") },
        text = {
            Column(
                modifier = Modifier.width(640.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiveAccountBlock(platform = "哔哩哔哩（本机直连 · 直播/短视频共用）", status = bilibiliStatus, statusColor = bilibiliColor) {
                    if (login?.loggedIn == true) {
                        SettingsActionButton(text = "切换账号", onClick = actions::switchBilibiliAccount)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutBilibili)
                    } else {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openBilibiliLoginDialog)
                    }
                    SettingsActionButton(text = "重新检测", onClick = actions::refreshBilibiliLoginStatus)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                LiveAccountBlock(platform = "抖音（解析服务）", status = douyinStatus, statusColor = douyinColor) {
                    if (douyin?.loggedIn == true) {
                        SettingsActionButton(text = "扫码换号", onClick = actions::openDouyinLoginDialog)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutDouyin)
                    } else {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openDouyinLoginDialog)
                    }
                    SettingsActionButton(text = "重新检测", onClick = actions::refreshDouyinLoginStatus)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                LiveAccountBlock(platform = "小红书（解析服务）", status = xhsStatus, statusColor = xhsColor) {
                    if (xhs?.loggedIn == true) {
                        SettingsActionButton(text = "切换账号", onClick = actions::switchXhsAccount)
                        SettingsActionButton(text = "退出登录", onClick = actions::logoutXhs)
                    } else if (xhs?.installed != false) {
                        SettingsActionButton(text = "扫码登录", onClick = actions::openXhsLoginDialog)
                    }
                    SettingsActionButton(text = "重新检测", onClick = { actions.refreshXhsLoginStatus() })
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                LiveAccountBlock(
                    platform = "斗鱼 · 虎牙 · 快手（本机直连）",
                    status = "免登录即可观看原画 / 蓝光",
                    statusColor = MaterialTheme.colorScheme.onSurfaceVariant,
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
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { actionsContent() }
        }
    }
}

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

internal fun supportsLiveDanmaku(site: String): Boolean =
    site.lowercase() in setOf("douyu", "bilibili", "huya", "xhs", "douyin")
