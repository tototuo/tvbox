package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveCategory
import com.tvbox.app.domain.PlatformLiveParentCategory
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.PlatformLiveStreamCandidate
import com.tvbox.app.domain.ResolvedPlatformLiveStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@Serializable
data class PlatformLiveRoomStatus(
    val live: Boolean? = null,
    val title: String = "",
    val anchor: String = "",
    val cover: String = "",
    val online: Int = 0,
)

@Serializable
data class DouyinLoginStatus(
    val loggedIn: Boolean = false,
    val hasCookie: Boolean = false,
    val expired: Boolean = false,
    val expireDate: String = "",
    val message: String = "",
)

@Serializable
data class BilibiliLoginStatus(
    val loggedIn: Boolean = false,
    val name: String = "",
    val expired: Boolean = false,
    val verified: Boolean = true,
    val expiresAt: String = "",
)

@Serializable
data class BilibiliLoginQrcode(val url: String = "", val qrcodeKey: String = "")

/** state：waiting / scanned / expired / success / error */
@Serializable
data class BilibiliLoginPoll(val state: String = "", val message: String = "")

/**
 * Fork 扩展装饰器：包在上游原版 DefaultPlatformLiveRepository 外面。
 * - 斗鱼 / 虎牙 / 快手：直接委托给上游端侧解析，仅补充 PCDN 降权与收藏开播状态；
 * - B站：由端侧 DeviceBilibiliSession 处理本地扫码登录、WBI 原画取流与开播状态；
 * - 抖音 / 小红书：走用户自建的 platform_live_server（serviceUrl 由设置项动态提供）。
 */
internal class ForkPlatformLiveRepository(
    private val deviceDelegate: PlatformLiveRepository = DefaultPlatformLiveRepository(),
    private val bilibiliSession: DeviceBilibiliSession = DeviceBilibiliSession(),
    private val douyuResolver: DeviceDouyuResolver? = null,
    private val huyaResolver: DeviceHuyaResolver = DeviceHuyaResolver(),
    private val kuaishouResolver: DeviceKuaishouResolver = DeviceKuaishouResolver(),
    private val serviceUrlProvider: () -> String = { "" },
) : PlatformLiveRepository {
    private val client = OkHttpClient.Builder()
        .preferIpv4()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val extrasClient = defaultDeviceExtrasHttpClient()
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    private fun isDeviceSite(site: String): Boolean =
        site.trim().lowercase() in DEVICE_MIGRATED_LIVE_SITES

    override suspend fun getSites(): List<PlatformLiveSite> = withContext(Dispatchers.IO) {
        val serviceUrl = serviceUrlProvider().trim()
        val serverExtras = if (serviceUrl.isNotBlank()) {
            runCatching {
                val body = get(serviceUrl, "v1/live/sites")
                json.decodeFromString<ForkLiveSitesResponse>(body)
                    .sites
                    .mapNotNull { it.toDomainOrNull() }
                    .filterNot { it.id in DEVICE_MIGRATED_LIVE_SITES }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        (deviceMigratedLiveSiteList + serverExtras).distinctBy { it.id }
    }

    override suspend fun getCategoryTree(site: String): PlatformLiveCategoryTree = withContext(Dispatchers.IO) {
        if (isDeviceSite(site)) return@withContext deviceDelegate.getCategoryTree(site)
        val body = get(serviceUrlProvider(), "v1/live/categories?site=${site.forkUrlEncode()}")
        val response = runCatching { json.decodeFromString<ForkLiveCategoriesResponse>(body) }
            .getOrElse { throw IOException("平台直播分类列表格式错误", it) }
        val categories = response.categories.mapNotNull { it.toDomainOrNull() }
        val parentCategories = response.parentCategories
            .mapNotNull { it.toDomainOrNull() }
            .ifEmpty {
                categories
                    .filter { it.parentId.isNotBlank() && it.parentName.isNotBlank() }
                    .distinctBy { it.parentId }
                    .map { PlatformLiveParentCategory(it.parentId, it.parentName, "") }
            }
        PlatformLiveCategoryTree(
            parentCategories = parentCategories.distinctBy { it.id },
            categories = categories.distinctBy { it.id },
        )
    }

    override suspend fun getRooms(
        site: String,
        categoryId: String,
        page: Int,
    ): PlatformLiveRoomsPage = withContext(Dispatchers.IO) {
        if (site.trim().lowercase() == "kuaishou") {
            return@withContext kuaishouResolver.getRooms(categoryId, page)
        }
        if (isDeviceSite(site)) return@withContext deviceDelegate.getRooms(site, categoryId, page)
        val body = get(
            serviceUrlProvider(),
            "v1/live/rooms?site=${site.forkUrlEncode()}&categoryId=${categoryId.forkUrlEncode()}&page=${page.coerceAtLeast(1)}",
        )
        val response = runCatching { json.decodeFromString<ForkLiveRoomsResponse>(body) }
            .getOrElse { throw IOException("平台直播房间列表格式错误", it) }
        PlatformLiveRoomsPage(
            page = response.page.coerceAtLeast(1),
            pageCount = response.pageCount.coerceAtLeast(1),
            rooms = response.rooms.mapNotNull { it.toDomainOrNull(site) },
        )
    }

    override suspend fun resolve(
        room: PlatformLiveRoom,
        forceRefresh: Boolean,
    ): ResolvedPlatformLiveStream = withContext(Dispatchers.IO) {
        val site = room.site.trim().lowercase()
        if (site == "bilibili") {
            return@withContext bilibiliSession.resolveRoom(room)
        }
        if (site == "huya") {
            val resolved = runCatching { huyaResolver.resolve(room) }
            if (resolved.isSuccess) return@withContext resolved.getOrThrow()
            if (resolved.exceptionOrNull()?.message?.contains("未开播") == true) throw resolved.exceptionOrNull()!!
            if (serviceUrlProvider().isBlank()) return@withContext deviceDelegate.resolve(room, forceRefresh)
        } else if (site == "douyu" && douyuResolver != null) {
            val resolved = runCatching { douyuResolver.resolve(room) }
            if (resolved.isSuccess) return@withContext resolved.getOrThrow()
            if (resolved.exceptionOrNull()?.message?.contains("未开播") == true) throw resolved.exceptionOrNull()!!
            // 端侧 WebView 不可用等异常时，如果配了服务端则自动兜底
            if (serviceUrlProvider().isBlank()) throw resolved.exceptionOrNull()!!
        } else if (site == "kuaishou") {
            val resolved = kuaishouResolver.resolve(room, forceRefresh)
            if (resolved != null) return@withContext resolved
            return@withContext deviceDelegate.resolve(room, forceRefresh)
        } else if (isDeviceSite(site)) {
            val resolved = deviceDelegate.resolve(room, forceRefresh)
            return@withContext resolved.copy(candidates = rankLiveCandidatesBySpeed(resolved.candidates))
        }
        val body = get(
            serviceUrlProvider(),
            "v1/live/resolve?site=${room.site.forkUrlEncode()}&roomId=${room.roomId.forkUrlEncode()}&refresh=${if (forceRefresh) 1 else 0}",
        )
        val response = runCatching { json.decodeFromString<ForkLiveResolveResponse>(body) }
            .getOrElse { throw IOException("平台直播解析结果格式错误", it) }
        if (!response.live) throw IOException("该房间当前未开播")
        val candidates = response.streams
            .mapNotNull { it.toDomainOrNull(response.protocol) }
            .ifEmpty {
                listOfNotNull(
                    ForkLiveStreamCandidateDto("默认", response.protocol, response.url)
                        .toDomainOrNull(response.protocol),
                )
            }
        if (candidates.isEmpty()) throw IOException("解析服务未返回有效播放地址")
        ResolvedPlatformLiveStream(
            channelId = room.id,
            title = response.title.trim().ifBlank { room.title },
            anchor = response.anchor.trim(),
            quality = response.quality.trim().ifBlank { "自动" },
            headers = response.headers.mapNotNull { (k, v) ->
                val nk = k.trim()
                val nv = v.trim()
                nk.takeIf { it.isNotBlank() }?.let { it to nv }
            }.toMap(),
            candidates = candidates,
        )
    }

    override suspend fun bilibiliLoginStatus(): BilibiliLoginStatus = bilibiliSession.loginStatus()
    override suspend fun bilibiliLoginQrcode(): BilibiliLoginQrcode = bilibiliSession.generateQrcode()
    override suspend fun bilibiliLoginPoll(qrcodeKey: String): BilibiliLoginPoll = bilibiliSession.pollQrcode(qrcodeKey)
    override suspend fun bilibiliLogout() = bilibiliSession.logout()

    override suspend fun douyinLoginStatus(): DouyinLoginStatus = withContext(Dispatchers.IO) {
        json.decodeFromString<DouyinLoginStatus>(get(serviceUrlProvider(), "v1/douyin/login/status"))
    }

    override suspend fun douyinLoginQrcode(): BilibiliLoginQrcode = withContext(Dispatchers.IO) {
        json.decodeFromString<BilibiliLoginQrcode>(get(serviceUrlProvider(), "v1/douyin/login/qrcode"))
    }

    override suspend fun douyinLoginPoll(qrcodeKey: String): BilibiliLoginPoll = withContext(Dispatchers.IO) {
        json.decodeFromString<BilibiliLoginPoll>(
            get(serviceUrlProvider(), "v1/douyin/login/poll?key=${qrcodeKey.forkUrlEncode()}"),
        )
    }

    override suspend fun douyinLogout() {
        withContext(Dispatchers.IO) { get(serviceUrlProvider(), "v1/douyin/login/logout") }
    }

    override suspend fun getRoomStatuses(rooms: List<PlatformLiveRoom>): Map<String, PlatformLiveRoomStatus> =
        withContext(Dispatchers.IO) {
            if (rooms.isEmpty()) return@withContext emptyMap()
            val serviceUrl = serviceUrlProvider().trim()
            val (deviceRooms, serverRooms) = rooms.partition { isDeviceSite(it.site) }
            coroutineScope {
                val deviceDeferred = deviceRooms.map { room ->
                    async {
                        room.id to runCatching {
                            fetchDeviceRoomStatus(room, bilibiliSession, extrasClient)
                        }.getOrDefault(PlatformLiveRoomStatus(live = null))
                    }
                }
                val serverDeferred = async {
                    if (serverRooms.isEmpty() || serviceUrl.isBlank()) {
                        emptyMap()
                    } else {
                        runCatching {
                            val itemsParam = serverRooms.joinToString(",") { "${it.site}:${it.roomId}" }
                            val body = get(serviceUrl, "v1/live/rooms/status?items=${itemsParam.forkUrlEncode()}")
                            json.decodeFromString<ForkLiveRoomStatusesResponse>(body).statuses
                        }.getOrDefault(emptyMap())
                    }
                }
                val result = linkedMapOf<String, PlatformLiveRoomStatus>()
                deviceDeferred.awaitAll().forEach { (id, status) -> result[id] = status }
                result.putAll(serverDeferred.await())
                result
            }
        }

    private fun get(serviceUrl: String, path: String): String {
        val base = serviceUrl.trim().trimEnd('/')
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            throw IOException("解析服务未配置，请在「设置 → 电视 → 解析服务器地址」填写")
        }
        val request = Request.Builder().url("$base/$path").build()
        client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val message = runCatching { json.decodeFromString<ForkLiveErrorResponse>(body).error }
                    .getOrDefault("").trim()
                throw IOException(message.ifBlank { "平台直播服务请求失败：${response.code}" })
            }
            return body
        }
    }
}

@Serializable
private data class ForkLiveRoomStatusesResponse(val statuses: Map<String, PlatformLiveRoomStatus> = emptyMap())

@Serializable
private data class ForkLiveSitesResponse(val sites: List<ForkLiveSiteDto> = emptyList())

@Serializable
private data class ForkLiveSiteDto(val id: String = "", val name: String = "", val description: String = "") {
    fun toDomainOrNull(): PlatformLiveSite? {
        val nid = id.trim().lowercase()
        val nname = name.trim()
        if (nid.isBlank() || nname.isBlank()) return null
        return PlatformLiveSite(nid, nname, description.trim())
    }
}

@Serializable
private data class ForkLiveCategoriesResponse(
    val parentCategories: List<ForkLiveParentCategoryDto> = emptyList(),
    val categories: List<ForkLiveCategoryDto> = emptyList(),
)

@Serializable
private data class ForkLiveParentCategoryDto(val id: String = "", val name: String = "", val cover: String = "") {
    fun toDomainOrNull(): PlatformLiveParentCategory? {
        val nid = id.trim()
        val nname = name.trim()
        if (nid.isBlank() || nname.isBlank()) return null
        return PlatformLiveParentCategory(nid, nname, cover.trim())
    }
}

@Serializable
private data class ForkLiveCategoryDto(
    val id: String = "",
    val name: String = "",
    val parentId: String = "",
    val parentName: String = "",
    val cover: String = "",
) {
    fun toDomainOrNull(): PlatformLiveCategory? {
        val nid = id.trim()
        val nname = name.trim()
        if (nid.isBlank() || nname.isBlank()) return null
        return PlatformLiveCategory(nid, nname, parentId.trim(), parentName.trim(), cover.trim())
    }
}

@Serializable
private data class ForkLiveRoomsResponse(
    val page: Int = 1,
    val pageCount: Int = 1,
    val rooms: List<ForkLiveRoomDto> = emptyList(),
)

@Serializable
private data class ForkLiveRoomDto(
    val id: String = "",
    val site: String = "",
    val roomId: String = "",
    val title: String = "",
    val anchor: String = "",
    val cover: String = "",
    val online: Int = 0,
    val categoryId: String = "",
    val categoryName: String = "",
) {
    fun toDomainOrNull(fallbackSite: String): PlatformLiveRoom? {
        val nsite = site.trim().lowercase().ifBlank { fallbackSite.trim().lowercase() }
        val nroom = roomId.trim()
        if (nsite.isBlank() || nroom.isBlank()) return null
        return PlatformLiveRoom(
            id = id.trim().ifBlank { "$nsite:$nroom" },
            site = nsite,
            roomId = nroom,
            title = title.trim().ifBlank { anchor.trim().ifBlank { nroom } },
            anchor = anchor.trim(),
            cover = cover.trim(),
            online = online.coerceAtLeast(0),
            categoryId = categoryId.trim(),
            categoryName = categoryName.trim(),
        )
    }
}

@Serializable
private data class ForkLiveResolveResponse(
    val live: Boolean = false,
    val title: String = "",
    val anchor: String = "",
    val quality: String = "",
    val protocol: String = "",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val streams: List<ForkLiveStreamCandidateDto> = emptyList(),
)

@Serializable
private data class ForkLiveStreamCandidateDto(
    val cdn: String = "",
    val protocol: String = "",
    val url: String = "",
) {
    fun toDomainOrNull(defaultProtocol: String): PlatformLiveStreamCandidate? {
        val nurl = url.trim()
        if (!nurl.startsWith("http://") && !nurl.startsWith("https://")) return null
        val nproto = protocol.trim().lowercase().ifBlank { defaultProtocol.trim().lowercase() }
            .ifBlank { if (nurl.contains(".m3u8", ignoreCase = true)) "hls" else "flv" }
        return PlatformLiveStreamCandidate(cdn.trim().ifBlank { "默认" }, nproto, nurl)
    }
}

@Serializable
private data class ForkLiveErrorResponse(val error: String = "")

private fun String.forkUrlEncode(): String = URLEncoder.encode(this, "UTF-8")
