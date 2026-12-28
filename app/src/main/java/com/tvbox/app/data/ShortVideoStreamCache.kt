package com.tvbox.app.data

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * 短视频流磁盘预缓存（96 MB LRU）：
 * - 播放器与后台预加载共用同一个 SimpleCache，切下一条时首段 2 MB 已在本地，几乎 0 等待起播；
 * - 支持协程取消，连续快速切视频不会浪费带宽。
 */
@UnstableApi
internal object ShortVideoStreamCache {
    private const val MAX_CACHE_BYTES = 96L * 1024 * 1024
    private const val DEFAULT_PRECACHE_BYTES = 2L * 1024 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    private fun getCache(context: Context): SimpleCache {
        return cache ?: synchronized(this) {
            cache ?: SimpleCache(
                File(context.applicationContext.cacheDir, "short_video_cache"),
                LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                StandaloneDatabaseProvider(context.applicationContext),
            ).also { cache = it }
        }
    }

    fun dataSourceFactory(context: Context, headers: Map<String, String>): CacheDataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        return CacheDataSource.Factory()
            .setCache(getCache(context))
            .setUpstreamDataSourceFactory(httpFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    suspend fun precache(
        context: Context,
        url: String,
        headers: Map<String, String>,
        maxBytes: Long = DEFAULT_PRECACHE_BYTES,
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || maxBytes <= 0L) return
        withContext(Dispatchers.IO) {
            val dataSource = dataSourceFactory(context, headers).createDataSourceForDownloading()
            val dataSpec = DataSpec.Builder()
                .setUri(Uri.parse(cleanUrl))
                .setPosition(0L)
                .setLength(maxBytes)
                .build()
            val writer = CacheWriter(dataSource, dataSpec, null, null)
            try {
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { writer.cancel() }
                    runCatching { writer.cache() }
                    if (cont.isActive) cont.resume(Unit)
                }
            } catch (cancelled: CancellationException) {
                writer.cancel()
                throw cancelled
            } catch (_: Throwable) {
                // 预缓存失败不影响正常在线播放
            }
        }
    }
}
