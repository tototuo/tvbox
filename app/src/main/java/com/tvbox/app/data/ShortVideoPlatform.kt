package com.tvbox.app.data

/**
 * 短视频平台抽象基类：封装各平台的元信息、播放 Referer、互动能力与登录前置检查，
 * 用多态与子类重写替代业务层散落的 `if (source == "bili") / else` 分支。
 */
sealed class ShortVideoPlatform(
    val id: String,
    val displayName: String,
    val cardSubtitle: String,
    val referer: String,
    val defaultVideoTitle: String,
    val loadingFeedText: String,
    val enabled: Boolean = true,
    val badgeLabel: String = "",
) {
    /** 平台是否支持点赞 / 收藏互动 */
    open val supportsInteract: Boolean = false

    /** 平台是否支持长按红键一键三连 */
    open val supportsTriple: Boolean = false

    /** 平台是否支持主动上报观看历史 */
    open val supportsHistoryReport: Boolean = false

    /** 平台是否支持视频时间轴弹幕 */
    open val supportsDanmaku: Boolean = false

    /** 平台是否支持在播放页拉取观看历史列表 */
    open val supportsHistoryList: Boolean = false

    /** 平台是否要求先登录才能拉推荐流 */
    open val requiresLoginForFeed: Boolean = false

    /** 播放器顶部操作提示 */
    open val playerHintText: String =
        "上下键切换 · 左右键快退 / 快进 · 确认键看信息 · 播放键暂停 · 快进键倍速 · 红键（或长按确认）点赞 · 黄键收藏 · 蓝键评论"

    /** 构造互动接口路径（子类可按需重写参数格式） */
    open fun interactPath(item: ShortVideoItem, action: String, encode: (String) -> String): String =
        "v1/$id/interact?id=${encode(item.id)}&action=${encode(action)}"

    /** 构造观看历史记录上报路径；不支持时返回 null */
    open fun historyReportPath(item: ShortVideoItem, encode: (String) -> String): String? = null

    /** 构造视频时间轴弹幕拉取路径；不支持时返回 null */
    open fun danmakuPath(item: ShortVideoItem, encode: (String) -> String): String? = null

    /** 构造观看历史列表拉取路径；不支持时返回 null */
    open fun historyListPath(cursor: String, encode: (String) -> String): String? = null

    /** 进入平台前的前置检查（返回 null 表示可直接拉流/播放，否则返回阻塞页状态） */
    open fun preflightStatus(
        xhsLogin: XhsLoginStatus?,
        xhsLoginError: String?,
    ): ShortVideoPreflight? = null

    data object Bilibili : ShortVideoPlatform(
        id = "bili",
        displayName = "哔哩哔哩",
        cardSubtitle = "设备直连 · 首页推荐、弹幕、评论、UP主页与一键三连",
        referer = "https://www.bilibili.com/",
        defaultVideoTitle = "B站视频",
        loadingFeedText = "正在加载 B站推荐视频…",
    ) {
        override val supportsInteract: Boolean = true
        override val supportsTriple: Boolean = true
        override val supportsHistoryReport: Boolean = true
        override val supportsDanmaku: Boolean = true
        override val supportsHistoryList: Boolean = true
        override val playerHintText: String =
            "上下键切换 · 左右键快退 / 快进 · 确认键看信息 · 播放键暂停 · 快进键倍速 · 红键点赞（长按一键三连） · 黄键收藏 · 蓝键评论 · 绿键弹幕设置 · 菜单键观看历史"

        override fun interactPath(item: ShortVideoItem, action: String, encode: (String) -> String): String =
            "v1/$id/interact?id=${encode(item.id)}&action=${encode(action)}&token=${encode(item.xsecToken)}"

        override fun historyReportPath(item: ShortVideoItem, encode: (String) -> String): String =
            "v1/$id/history?id=${encode(item.id)}&token=${encode(item.xsecToken)}&progress=0"

        override fun danmakuPath(item: ShortVideoItem, encode: (String) -> String): String =
            "v1/$id/danmaku?id=${encode(item.id)}&token=${encode(item.xsecToken)}"

        override fun historyListPath(cursor: String, encode: (String) -> String): String =
            "v1/$id/history/list?cursor=${encode(cursor)}"
    }

    data object Xiaohongshu : ShortVideoPlatform(
        id = "xhs",
        displayName = "小红书",
        cardSubtitle = "首页推荐里的视频笔记，需扫码登录",
        referer = "https://www.xiaohongshu.com/",
        defaultVideoTitle = "小红书视频",
        loadingFeedText = "正在加载小红书推荐视频…",
    ) {
        override val supportsInteract: Boolean = true
        override val requiresLoginForFeed: Boolean = true

        override fun preflightStatus(
            xhsLogin: XhsLoginStatus?,
            xhsLoginError: String?,
        ): ShortVideoPreflight? = when {
            xhsLoginError != null -> ShortVideoPreflight.Error("无法连接解析服务：$xhsLoginError", retryable = true)
            xhsLogin == null -> ShortVideoPreflight.Loading("正在检查小红书登录…")
            !xhsLogin.installed -> ShortVideoPreflight.Error("解析服务上没有安装 Spider_XHS，暂时不能刷小红书", retryable = false)
            !xhsLogin.loggedIn -> ShortVideoPreflight.NeedLogin(
                message = if (xhsLogin.expired) "小红书登录已失效，请重新扫码" else "刷小红书视频需要先登录（建议用小号）",
                buttonText = "扫码登录小红书",
            )
            else -> null
        }
    }

    data object Douyin : ShortVideoPlatform(
        id = "douyin",
        displayName = "抖音",
        cardSubtitle = "免登录首页推荐流，支持倍速与评论区",
        referer = "https://www.douyin.com/",
        defaultVideoTitle = "抖音视频",
        loadingFeedText = "正在加载抖音推荐视频…",
        enabled = true,
        badgeLabel = "",
    ) {
        override val playerHintText: String =
            "上下键切换 · 左右键快退 / 快进 10 秒 · 确认键看信息 · 播放键暂停 · 快进键倍速 · 蓝键评论"
    }

    companion object {
        val all: List<ShortVideoPlatform> = listOf(Bilibili, Xiaohongshu, Douyin)
    }
}

sealed interface ShortVideoPreflight {
    data class Loading(val message: String) : ShortVideoPreflight
    data class Error(val message: String, val retryable: Boolean) : ShortVideoPreflight
    data class NeedLogin(val message: String, val buttonText: String) : ShortVideoPreflight
}
