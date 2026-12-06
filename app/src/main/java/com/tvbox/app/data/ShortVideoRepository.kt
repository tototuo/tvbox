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

/** 小红书短视频：推荐流、播放地址、扫码登录，全部经由解析服务（Cookie 只在服务端）。 */
interface ShortVideoRepository {
    suspend fun loginStatus(serviceUrl: String): XhsLoginStatus
    suspend fun loginQrcode(serviceUrl: String): XhsLoginQrcode
    suspend fun loginPoll(serviceUrl: String, key: String): XhsLoginPoll
    suspend fun logout(serviceUrl: String)
    suspend fun feed(serviceUrl: String, cursor: String): ShortVideoPage
    suspend fun play(serviceUrl: String, item: ShortVideoItem): ShortVideoPlay
    suspend fun comments(serviceUrl: String, item: ShortVideoItem, cursor: String): ShortVideoCommentPage
    /** action：like / unlike / collect / uncollect */
    suspend fun interact(serviceUrl: String, noteId: String, action: String)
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
    val cover: String = "",
    val likes: String = "",
)

@Serializable
data class ShortVideoPage(val items: List<ShortVideoItem> = emptyList(), val cursor: String = "")

@Serializable
data class ShortVideoPlay(
    val url: String = "",
    val backupUrls: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val duration: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    // 自己是否已点赞 / 收藏，以及点赞数、收藏数（可能是“1.2万”这种文字）
    val liked: Boolean = false,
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
private data class ShortVideoError(val error: String = "")

class DefaultShortVideoRepository : ShortVideoRepository {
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

    override suspend fun feed(serviceUrl: String, cursor: String): ShortVideoPage =
        json.decodeFromString(get(serviceUrl, "v1/xhs/feed?cursor=${encode(cursor)}"))

    override suspend fun play(serviceUrl: String, item: ShortVideoItem): ShortVideoPlay =
        json.decodeFromString(get(serviceUrl, "v1/xhs/video?id=${encode(item.id)}&token=${encode(item.xsecToken)}"))

    override suspend fun comments(serviceUrl: String, item: ShortVideoItem, cursor: String): ShortVideoCommentPage =
        json.decodeFromString(
            get(serviceUrl, "v1/xhs/comments?id=${encode(item.id)}&token=${encode(item.xsecToken)}&cursor=${encode(cursor)}"),
        )

    override suspend fun interact(serviceUrl: String, noteId: String, action: String) {
        get(serviceUrl, "v1/xhs/interact?id=${encode(noteId)}&action=${encode(action)}")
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
