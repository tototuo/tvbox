package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveCategory
import com.tvbox.app.domain.PlatformLiveParentCategory
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.ResolvedPlatformLiveStream

interface PlatformLiveRepository {
    suspend fun getSites(): List<PlatformLiveSite>
    suspend fun getCategoryTree(site: String): PlatformLiveCategoryTree
    suspend fun getRooms(
        site: String,
        categoryId: String,
        page: Int,
    ): PlatformLiveRoomsPage
    suspend fun resolve(
        room: PlatformLiveRoom,
        forceRefresh: Boolean = false,
    ): ResolvedPlatformLiveStream

    // Fork 扩展：B站/抖音扫码登录与收藏开播状态（默认空实现，保持与上游测试/Fixture 完全兼容）
    suspend fun bilibiliLoginStatus(): BilibiliLoginStatus = throw UnsupportedOperationException()
    suspend fun bilibiliLoginQrcode(): BilibiliLoginQrcode = throw UnsupportedOperationException()
    suspend fun bilibiliLoginPoll(qrcodeKey: String): BilibiliLoginPoll = throw UnsupportedOperationException()
    suspend fun bilibiliLogout(): Unit = throw UnsupportedOperationException()
    suspend fun douyinLoginStatus(): DouyinLoginStatus = throw UnsupportedOperationException()
    suspend fun douyinLoginQrcode(): BilibiliLoginQrcode = throw UnsupportedOperationException()
    suspend fun douyinLoginPoll(qrcodeKey: String): BilibiliLoginPoll = throw UnsupportedOperationException()
    suspend fun douyinLogout(): Unit = throw UnsupportedOperationException()
    suspend fun getRoomStatuses(rooms: List<PlatformLiveRoom>): Map<String, PlatformLiveRoomStatus> = emptyMap()
}

data class PlatformLiveRoomsPage(
    val page: Int,
    val pageCount: Int,
    val rooms: List<PlatformLiveRoom>,
)

data class PlatformLiveCategoryTree(
    val parentCategories: List<PlatformLiveParentCategory>,
    val categories: List<PlatformLiveCategory>,
)

class DefaultPlatformLiveRepository internal constructor(
    private val resolver: DevicePlatformLiveResolver,
    private val directory: DevicePlatformLiveDirectory = DevicePlatformLiveDirectory(),
) : PlatformLiveRepository {
    constructor() : this(DevicePlatformLiveResolver())
    constructor(context: android.content.Context) : this(
        DevicePlatformLiveResolver(publicPlayer = PublicRoomPlayer(context.applicationContext)::lookup),
    )

    override suspend fun getSites() = builtinLiveSites
    override suspend fun getCategoryTree(site: String) = directory.categories(site)
    override suspend fun getRooms(site: String, categoryId: String, page: Int) = directory.rooms(site, categoryId, page)
    // Signed URLs are not persisted; reconnect always requests fresh public metadata.
    override suspend fun resolve(room: PlatformLiveRoom, forceRefresh: Boolean) = resolver.resolve(room)
}
