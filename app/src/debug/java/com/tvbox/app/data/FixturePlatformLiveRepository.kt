package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveChannel
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.ResolvedPlatformLiveStream

internal class FixturePlatformLiveRepository(
    private val fixedServiceUrl: String,
    private val delegate: DefaultPlatformLiveRepository = DefaultPlatformLiveRepository(useDeviceSites = false),
) : PlatformLiveRepository by delegate {
    override suspend fun getSites(serviceUrl: String): List<PlatformLiveSite> =
        delegate.getSites(fixedServiceUrl)

    override suspend fun getCategoryTree(serviceUrl: String, site: String): PlatformLiveCategoryTree =
        delegate.getCategoryTree(fixedServiceUrl, site)

    override suspend fun getRooms(serviceUrl: String, site: String, categoryId: String, page: Int): PlatformLiveRoomsPage =
        delegate.getRooms(fixedServiceUrl, site, categoryId, page)

    override suspend fun resolve(serviceUrl: String, room: PlatformLiveRoom, forceRefresh: Boolean): ResolvedPlatformLiveStream =
        delegate.resolve(fixedServiceUrl, room, forceRefresh)

    override suspend fun getChannels(serviceUrl: String): List<PlatformLiveChannel> =
        delegate.getChannels(fixedServiceUrl)
}
