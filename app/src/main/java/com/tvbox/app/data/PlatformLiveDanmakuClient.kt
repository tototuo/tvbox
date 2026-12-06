package com.tvbox.app.data

import com.tvbox.app.BuildConfig
import com.tvbox.app.domain.BILIBILI_OP_AUTH
import com.tvbox.app.domain.BILIBILI_OP_HEARTBEAT
import com.tvbox.app.domain.LiveDanmakuClient
import com.tvbox.app.domain.LiveDanmakuMessage
import com.tvbox.app.domain.decodeBilibiliPackets
import com.tvbox.app.domain.encodeBilibiliAuthBody
import com.tvbox.app.domain.encodeBilibiliPacket
import com.tvbox.app.domain.encodeHuyaHeartbeat
import com.tvbox.app.domain.encodeHuyaRegisterGroup
import com.tvbox.app.domain.parseBilibiliDanmuMessage
import com.tvbox.app.domain.parseHuyaDanmakuFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@Serializable
private data class DanmakuBootstrapDto(
    val site: String = "",
    val roomId: String = "",
    val uid: Long = 0L,
    val buvid: String = "",
    val token: String = "",
    val urls: List<String> = emptyList(),
)

@Serializable
private data class SseDanmakuDto(
    val sender: String = "",
    val text: String = "",
)

/** 统一平台弹幕入口：斗鱼/B站/虎牙由电视直连平台 WSS，小红书经由本地解析服务 SSE 桥接。 */
class DefaultLiveDanmakuClient(
    private val serviceUrl: String = BuildConfig.PLATFORM_LIVE_SERVICE_URL,
) : LiveDanmakuClient {
    private val clients: List<LiveDanmakuClient> = listOf(
        DouyuDanmakuClient(),
        BilibiliDanmakuClient(serviceUrl),
        HuyaDanmakuClient(serviceUrl),
        SseBridgeDanmakuClient(serviceUrl, supportedSites = setOf("xhs")),
    )

    override fun supports(site: String): Boolean = clients.any { it.supports(site) }

    override fun observeRoom(site: String, roomId: String): Flow<LiveDanmakuMessage> =
        clients.firstOrNull { it.supports(site) }?.observeRoom(site, roomId) ?: emptyFlow()
}

private val danmakuBootstrapJson = Json { ignoreUnknownKeys = true }

private fun defaultDanmakuWsHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .preferIpv4()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .build()

private suspend fun fetchDanmakuBootstrap(
    client: OkHttpClient,
    serviceUrl: String,
    site: String,
    roomId: String,
): DanmakuBootstrapDto? = withContext(Dispatchers.IO) {
    val base = serviceUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return@withContext null
    val url = base.newBuilder()
        .addPathSegments("v1/live/danmaku/info")
        .addQueryParameter("site", site)
        .addQueryParameter("roomId", roomId)
        .build()
    val request = Request.Builder().url(url).get().build()
    runCatching {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body.string()
            danmakuBootstrapJson.decodeFromString<DanmakuBootstrapDto>(body)
        }
    }.getOrNull()
}

/** B站弹幕客户端：从解析服务获取 WBI 签名后的 token/host_list，再由电视直连 WSS。 */
class BilibiliDanmakuClient(
    private val serviceUrl: String = BuildConfig.PLATFORM_LIVE_SERVICE_URL,
    private val client: OkHttpClient = defaultDanmakuWsHttpClient(),
) : LiveDanmakuClient {
    private val nextId = AtomicLong(1L)

    override fun supports(site: String): Boolean = site.equals("bilibili", ignoreCase = true)

    override fun observeRoom(site: String, roomId: String): Flow<LiveDanmakuMessage> {
        val cleanRoomId = roomId.trim()
        if (!supports(site) || cleanRoomId.isEmpty() || serviceUrl.isBlank()) return emptyFlow()
        return channelFlow {
            var attempt = 0
            while (currentCoroutineContext().isActive) {
                val info = fetchDanmakuBootstrap(client, serviceUrl, "bilibili", cleanRoomId)
                val realRoomId = info?.roomId?.toLongOrNull() ?: cleanRoomId.toLongOrNull()
                val urls = info?.urls.orEmpty().ifEmpty { listOf("wss://broadcastlv.chat.bilibili.com:443/sub") }
                if (info == null || realRoomId == null || realRoomId <= 0L) {
                    attempt++
                    delay((1_500L * attempt.coerceAtMost(4)).coerceAtMost(6_000L))
                    continue
                }
                val wsUrl = urls[attempt % urls.size]
                val disconnected = CompletableDeferred<Unit>()
                var heartbeatJob: Job? = null
                val request = Request.Builder()
                    .url(wsUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                val socket = client.newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            attempt = 0
                            val auth = encodeBilibiliAuthBody(realRoomId, info.uid, info.buvid, info.token)
                            webSocket.send(encodeBilibiliPacket(BILIBILI_OP_AUTH, auth).toByteString())
                            heartbeatJob?.cancel()
                            heartbeatJob = launch(Dispatchers.IO) {
                                while (isActive) {
                                    val hb = encodeBilibiliPacket(BILIBILI_OP_HEARTBEAT, "[object Object]".toByteArray())
                                    if (!webSocket.send(hb.toByteString())) break
                                    delay(30_000L)
                                }
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            decodeBilibiliPackets(bytes.toByteArray()).forEach { json ->
                                val msg = parseBilibiliDanmuMessage(json, nextId.getAndIncrement())
                                if (msg != null) trySend(msg)
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(1000, null)
                            disconnected.complete(Unit)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            disconnected.complete(Unit)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            disconnected.complete(Unit)
                        }
                    },
                )
                try {
                    disconnected.await()
                } catch (cancelled: CancellationException) {
                    heartbeatJob?.cancel()
                    socket.close(1000, "closed")
                    throw cancelled
                } finally {
                    heartbeatJob?.cancel()
                    socket.cancel()
                }
                if (!currentCoroutineContext().isActive) break
                attempt++
                delay((1_500L * attempt.coerceAtMost(4)).coerceAtMost(6_000L))
            }
        }.buffer(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
}

/** 虎牙弹幕客户端：从解析服务获取主播 lUid，再由电视直连 wss://cdnws.api.huya.com/ 接收 Tars 弹幕。 */
class HuyaDanmakuClient(
    private val serviceUrl: String = BuildConfig.PLATFORM_LIVE_SERVICE_URL,
    private val client: OkHttpClient = defaultDanmakuWsHttpClient(),
) : LiveDanmakuClient {
    private val nextId = AtomicLong(1L)

    override fun supports(site: String): Boolean = site.equals("huya", ignoreCase = true)

    override fun observeRoom(site: String, roomId: String): Flow<LiveDanmakuMessage> {
        val cleanRoomId = roomId.trim()
        if (!supports(site) || cleanRoomId.isEmpty() || serviceUrl.isBlank()) return emptyFlow()
        return channelFlow {
            var cachedUid = 0L
            var attempt = 0
            while (currentCoroutineContext().isActive) {
                if (cachedUid <= 0L) {
                    cachedUid = fetchDanmakuBootstrap(client, serviceUrl, "huya", cleanRoomId)?.uid ?: 0L
                }
                if (cachedUid <= 0L) {
                    attempt++
                    delay((1_500L * attempt.coerceAtMost(4)).coerceAtMost(6_000L))
                    continue
                }
                val uid = cachedUid
                val disconnected = CompletableDeferred<Unit>()
                var heartbeatJob: Job? = null
                val request = Request.Builder()
                    .url("wss://cdnws.api.huya.com/")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                val socket = client.newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            attempt = 0
                            webSocket.send(encodeHuyaRegisterGroup(uid).toByteString())
                            heartbeatJob?.cancel()
                            heartbeatJob = launch(Dispatchers.IO) {
                                while (isActive) {
                                    delay(60_000L)
                                    if (!webSocket.send(encodeHuyaHeartbeat().toByteString())) break
                                }
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            val msg = parseHuyaDanmakuFrame(bytes.toByteArray(), nextId.getAndIncrement())
                            if (msg != null) trySend(msg)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(1000, null)
                            disconnected.complete(Unit)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            disconnected.complete(Unit)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            disconnected.complete(Unit)
                        }
                    },
                )
                try {
                    disconnected.await()
                } catch (cancelled: CancellationException) {
                    heartbeatJob?.cancel()
                    socket.close(1000, "closed")
                    throw cancelled
                } finally {
                    heartbeatJob?.cancel()
                    socket.cancel()
                }
                if (!currentCoroutineContext().isActive) break
                attempt++
                delay((1_500L * attempt.coerceAtMost(4)).coerceAtMost(6_000L))
            }
        }.buffer(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
}

/** 服务端 SSE 弹幕桥接客户端：用于需要服务端签名/Cookie 代连上游 WS 的平台（如小红书直播）。 */
class SseBridgeDanmakuClient(
    private val serviceUrl: String = BuildConfig.PLATFORM_LIVE_SERVICE_URL,
    private val supportedSites: Set<String> = setOf("xhs"),
    private val client: OkHttpClient = defaultDanmakuWsHttpClient(),
) : LiveDanmakuClient {
    private val nextId = AtomicLong(1L)

    override fun supports(site: String): Boolean = supportedSites.any { it.equals(site, ignoreCase = true) }

    override fun observeRoom(site: String, roomId: String): Flow<LiveDanmakuMessage> {
        val cleanSite = site.trim().lowercase()
        val cleanRoomId = roomId.trim()
        if (!supports(cleanSite) || cleanRoomId.isEmpty() || serviceUrl.isBlank()) return emptyFlow()
        return channelFlow {
            var attempt = 0
            while (currentCoroutineContext().isActive) {
                val base = serviceUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: break
                val url = base.newBuilder()
                    .addPathSegments("v1/live/danmaku/stream")
                    .addQueryParameter("site", cleanSite)
                    .addQueryParameter("roomId", cleanRoomId)
                    .build()
                val call = client.newCall(
                    Request.Builder()
                        .url(url)
                        .header("Accept", "text/event-stream")
                        .get()
                        .build(),
                )
                val cancelWatcher = launch(Dispatchers.IO) {
                    try {
                        CompletableDeferred<Unit>().await()
                    } catch (cancelled: CancellationException) {
                        call.cancel()
                        throw cancelled
                    }
                }
                try {
                    withContext(Dispatchers.IO) {
                        call.execute().use { response ->
                            if (!response.isSuccessful) return@use
                            attempt = 0
                            val source = response.body.source()
                            while (currentCoroutineContext().isActive && !source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                if (!line.startsWith("data:")) continue
                                val payload = line.removePrefix("data:").trim()
                                if (payload.isEmpty()) continue
                                val dto = runCatching {
                                    danmakuBootstrapJson.decodeFromString<SseDanmakuDto>(payload)
                                }.getOrNull() ?: continue
                                val text = dto.text.trim()
                                if (text.isNotEmpty()) {
                                    trySend(
                                        LiveDanmakuMessage(
                                            id = nextId.getAndIncrement(),
                                            sender = dto.sender.trim(),
                                            text = text,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    call.cancel()
                    throw cancelled
                } catch (_: Throwable) {
                    // 断开重连
                } finally {
                    cancelWatcher.cancel()
                    call.cancel()
                }
                if (!currentCoroutineContext().isActive) break
                attempt++
                delay((1_500L * attempt.coerceAtMost(4)).coerceAtMost(6_000L))
            }
        }.buffer(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
}
