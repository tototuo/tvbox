package com.tvbox.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 短视频仓库：推荐流、播放地址、评论、互动与历史记录上报，按 ShortVideoPlatform 多态路由。 */
interface ShortVideoRepository {
    suspend fun loginStatus(serviceUrl: String): XhsLoginStatus
    suspend fun loginQrcode(serviceUrl: String): XhsLoginQrcode
    suspend fun loginPoll(serviceUrl: String, key: String): XhsLoginPoll
    suspend fun logout(serviceUrl: String)
    suspend fun feed(serviceUrl: String, cursor: String, platform: ShortVideoPlatform): ShortVideoPage
    suspend fun play(
        serviceUrl: String,
        item: ShortVideoItem,
        platform: ShortVideoPlatform,
        maxQn: Int = 0,
    ): ShortVideoPlay
    suspend fun comments(serviceUrl: String, item: ShortVideoItem, cursor: String, platform: ShortVideoPlatform): ShortVideoCommentPage
    /** action：like / unlike / collect / uncollect / triple */
    suspend fun interact(serviceUrl: String, item: ShortVideoItem, action: String, platform: ShortVideoPlatform)
    /** 上报播放历史与进度（单位：秒，平台不支持时自动跳过）。 */
    suspend fun reportHistory(
        serviceUrl: String,
        item: ShortVideoItem,
        platform: ShortVideoPlatform,
        progressSeconds: Long = 0L,
    ) {}
    /** 拉取视频时间轴弹幕（平台不支持时返回空列表）。 */
    suspend fun danmaku(serviceUrl: String, item: ShortVideoItem, platform: ShortVideoPlatform): List<ShortVideoDanmakuItem> = emptyList()
    /** 拉取账号观看历史列表（平台不支持时返回空页）。 */
    suspend fun historyList(serviceUrl: String, cursor: String, platform: ShortVideoPlatform): ShortVideoPage = ShortVideoPage()
    /** 拉取指定作者的主页视频列表（平台不支持时返回空页）。 */
    suspend fun authorVideos(serviceUrl: String, authorId: String, cursor: String, platform: ShortVideoPlatform): ShortVideoPage = ShortVideoPage()
    /** 按关键词搜索短视频（平台不支持时返回空页）。 */
    suspend fun search(serviceUrl: String, keyword: String, cursor: String, platform: ShortVideoPlatform): ShortVideoPage = ShortVideoPage()
}

@Serializable
data class XhsLoginStatus(
    val loggedIn: Boolean = false,
    val name: String = "",
    val installed: Boolean = true,
    val expired: Boolean = false,
    val message: String = "",
)

@Serializable
data class XhsLoginQrcode(val url: String = "", val qrcodeKey: String = "")

/** state：waiting / scanned / expired / success / error */
@Serializable
data class XhsLoginPoll(val state: String = "", val message: String = "")

@Serializable
data class ShortVideoItem(
    val id: String = "",
    val xsecToken: String = "",
    val title: String = "",
    val author: String = "",
    val authorId: String = "",
    val cover: String = "",
    val likes: String = "",
    val duration: String = "",
    val publishTime: String = "",
)

@Serializable
data class ShortVideoPage(val items: List<ShortVideoItem> = emptyList(), val cursor: String = "")

@Serializable
data class ShortVideoPlay(
    val url: String = "",
    val backupUrls: List<String> = emptyList(),
    val audioUrl: String = "",
    val audioBackupUrls: List<String> = emptyList(),
    val qualityId: Int = 0,
    val qualityLabel: String = "",
    val availableQualities: List<Int> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val duration: Int = 0,
    val resumePositionMs: Long = 0L,
    val headers: Map<String, String> = emptyMap(),
    // 自己是否已点赞 / 投币 / 收藏，以及点赞数、收藏数（可能是“1.2万”这种文字）
    val liked: Boolean = false,
    val coined: Boolean = false,
    val collected: Boolean = false,
    val likedCount: String = "",
    val collectedCount: String = "",
)

@Serializable
data class ShortVideoReply(val user: String = "", val content: String = "")

@Serializable
data class ShortVideoComment(
    val id: String = "",
    val user: String = "",
    val content: String = "",
    val likes: String = "",
    val time: String = "",
    val location: String = "",
    val replyCount: String = "",
    val replies: List<ShortVideoReply> = emptyList(),
)

@Serializable
data class ShortVideoCommentPage(
    val comments: List<ShortVideoComment> = emptyList(),
    val cursor: String = "",
    val hasMore: Boolean = false,
)

@Serializable
data class ShortVideoDanmakuItem(
    val timeMs: Long = 0L,
    val text: String = "",
)

@Serializable
private data class ShortVideoDanmakuPage(
    val items: List<ShortVideoDanmakuItem> = emptyList(),
)

@Serializable
private data class ShortVideoError(val error: String = "")

class DefaultShortVideoRepository internal constructor(
    private val bilibiliClient: DeviceBilibiliShortVideo? = null,
) : ShortVideoRepository {
    constructor() : this(bilibiliClient = null)

    private val client = OkHttpClient.Builder()
        .preferIpv4()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS) // 服务端申请二维码 / 拉推荐流要算签名，几秒到十几秒
        .build()
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    override suspend fun loginStatus(serviceUrl: String): XhsLoginStatus =
        json.decodeFromString(get(serviceUrl, "v1/xhs/login/status"))

    override suspend fun loginQrcode(serviceUrl: String): XhsLoginQrcode =
        json.decodeFromString(get(serviceUrl, "v1/xhs/login/qrcode"))

    override suspend fun loginPoll(serviceUrl: String, key: String): XhsLoginPoll =
        json.decodeFromString(get(serviceUrl, "v1/xhs/login/poll?key=${encode(key)}"))

    override suspend fun logout(serviceUrl: String) {
        get(serviceUrl, "v1/xhs/login/logout")
    }

    override suspend fun feed(serviceUrl: String, cursor: String, platform: ShortVideoPlatform): ShortVideoPage {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.feed(cursor)
        }
        return json.decodeFromString(get(serviceUrl, "v1/${platform.id}/feed?cursor=${encode(cursor)}"))
    }

    override suspend fun authorVideos(
        serviceUrl: String,
        authorId: String,
        cursor: String,
        platform: ShortVideoPlatform,
    ): ShortVideoPage {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.authorVideos(authorId, cursor)
        }
        return json.decodeFromString(
            get(serviceUrl, "v1/${platform.id}/author/videos?authorId=${encode(authorId)}&cursor=${encode(cursor)}"),
        )
    }

    override suspend fun search(
        serviceUrl: String,
        keyword: String,
        cursor: String,
        platform: ShortVideoPlatform,
    ): ShortVideoPage {
        val clean = keyword.trim()
        if (clean.isEmpty()) return ShortVideoPage()
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.search(clean, cursor)
        }
        return json.decodeFromString(
            get(serviceUrl, "v1/${platform.id}/search?keyword=${encode(clean)}&cursor=${encode(cursor)}"),
        )
    }

    override suspend fun play(
        serviceUrl: String,
        item: ShortVideoItem,
        platform: ShortVideoPlatform,
        maxQn: Int,
    ): ShortVideoPlay {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.play(item, maxQn)
        }
        return json.decodeFromString(get(serviceUrl, "v1/${platform.id}/video?id=${encode(item.id)}&token=${encode(item.xsecToken)}"))
    }

    override suspend fun comments(serviceUrl: String, item: ShortVideoItem, cursor: String, platform: ShortVideoPlatform): ShortVideoCommentPage {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.comments(item, cursor)
        }
        return json.decodeFromString(
            get(serviceUrl, "v1/${platform.id}/comments?id=${encode(item.id)}&token=${encode(item.xsecToken)}&cursor=${encode(cursor)}"),
        )
    }

    override suspend fun interact(serviceUrl: String, item: ShortVideoItem, action: String, platform: ShortVideoPlatform) {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            bilibiliClient.interact(item, action)
            return
        }
        get(serviceUrl, platform.interactPath(item, action, ::encode))
    }

    override suspend fun reportHistory(
        serviceUrl: String,
        item: ShortVideoItem,
        platform: ShortVideoPlatform,
        progressSeconds: Long,
    ) {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            bilibiliClient.reportHistory(item, progressSeconds)
            return
        }
        val path = platform.historyReportPath(item, ::encode) ?: return
        get(serviceUrl, path)
    }

    override suspend fun danmaku(
        serviceUrl: String,
        item: ShortVideoItem,
        platform: ShortVideoPlatform,
    ): List<ShortVideoDanmakuItem> {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.danmaku(item)
        }
        val path = platform.danmakuPath(item, ::encode) ?: return emptyList()
        return json.decodeFromString<ShortVideoDanmakuPage>(get(serviceUrl, path)).items
    }

    override suspend fun historyList(
        serviceUrl: String,
        cursor: String,
        platform: ShortVideoPlatform,
    ): ShortVideoPage {
        if (platform == ShortVideoPlatform.Bilibili && bilibiliClient != null) {
            return bilibiliClient.historyList(cursor)
        }
        val path = platform.historyListPath(cursor, ::encode) ?: return ShortVideoPage()
        return json.decodeFromString(get(serviceUrl, path))
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    private suspend fun get(serviceUrl: String, path: String): String = withContext(Dispatchers.IO) {
        val base = serviceUrl.trim().trimEnd('/')
        if (base.isBlank()) throw IOException("解析服务未配置")
        val request = Request.Builder().url("$base/$path").build()
        client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val message = runCatching { json.decodeFromString<ShortVideoError>(body).error }.getOrDefault("")
                throw IOException(message.ifBlank { "解析服务请求失败：${response.code}" })
            }
            body
        }
    }
}
