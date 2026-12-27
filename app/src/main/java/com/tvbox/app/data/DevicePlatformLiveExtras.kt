package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal val DEVICE_MIGRATED_LIVE_SITES = setOf("douyu", "huya", "bilibili", "kuaishou")

internal val deviceMigratedLiveSiteList = listOf(
    PlatformLiveSite("douyu", "斗鱼", "设备直连 · 原画/蓝光多线路"),
    PlatformLiveSite("huya", "虎牙", "设备直连 · 原画/蓝光多线路"),
    PlatformLiveSite("bilibili", "哔哩哔哩", "设备直连 · 本地扫码登录享原画"),
    PlatformLiveSite("kuaishou", "快手", "设备直连 · 公开直播间"),
)

private val deviceExtrasJson = Json { ignoreUnknownKeys = true }

internal fun defaultDeviceExtrasHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .preferIpv4()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

/** 端侧直连虎牙 mp 接口获取主播 lUid（用于直连 wss://cdnws.api.huya.com/ 收弹幕）。 */
internal suspend fun fetchHuyaDanmakuUid(
    roomId: String,
    client: OkHttpClient = defaultDeviceExtrasHttpClient(),
): Long = withContext(Dispatchers.IO) {
    val clean = roomId.trim()
    if (!clean.matches(Regex("[0-9]{1,20}"))) return@withContext 0L
    val data = fetchHuyaMpProfileData(clean, client) ?: return@withContext 0L
    val liveData = data["liveData"] as? JsonObject ?: return@withContext 0L
    liveData.extraLong("uid")
}

/** 端侧直连查询收藏房间的开播状态（斗鱼 / 虎牙 / B站 / 快手）。 */
internal suspend fun fetchDeviceRoomStatus(
    room: PlatformLiveRoom,
    bilibiliSession: DeviceBilibiliSession,
    client: OkHttpClient = defaultDeviceExtrasHttpClient(),
): PlatformLiveRoomStatus = when (room.site.trim().lowercase()) {
    "bilibili" -> bilibiliSession.roomStatus(room.roomId)
    "huya" -> fetchHuyaRoomStatus(room.roomId, client)
    "douyu" -> fetchDouyuRoomStatus(room.roomId, client)
    else -> PlatformLiveRoomStatus(live = null)
}

private suspend fun fetchHuyaRoomStatus(
    roomId: String,
    client: OkHttpClient,
): PlatformLiveRoomStatus = withContext(Dispatchers.IO) {
    val clean = roomId.trim()
    if (!clean.matches(Regex("[0-9]{1,20}"))) return@withContext PlatformLiveRoomStatus(live = null)
    val data = fetchHuyaMpProfileData(clean, client) ?: return@withContext PlatformLiveRoomStatus(live = null)
    val liveStatus = data.extraStr("liveStatus")
    val liveData = data["liveData"] as? JsonObject
    val isLive = when (liveStatus.uppercase()) {
        "ON" -> true
        "OFF", "REPLAY" -> false
        else -> null
    }
    PlatformLiveRoomStatus(
        live = isLive,
        title = liveData?.extraStr("introduction").orEmpty(),
        anchor = liveData?.extraStr("nick").orEmpty(),
        cover = liveData?.extraStr("screenshot").orEmpty(),
        online = liveData?.extraInt("totalCount") ?: 0,
    )
}

private suspend fun fetchDouyuRoomStatus(
    roomId: String,
    client: OkHttpClient,
): PlatformLiveRoomStatus = withContext(Dispatchers.IO) {
    val clean = roomId.trim()
    if (!clean.matches(Regex("[0-9]{1,20}"))) return@withContext PlatformLiveRoomStatus(live = null)
    val request = Request.Builder()
        .url("https://www.douyu.com/betard/$clean")
        .header("User-Agent", DEVICE_LIVE_AGENT)
        .header("Referer", "https://www.douyu.com/$clean")
        .get()
        .build()
    val root = runCatching {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            deviceExtrasJson.parseToJsonElement(response.body.string()) as? JsonObject
        }
    }.getOrNull() ?: return@withContext PlatformLiveRoomStatus(live = null)
    val room = root["room"] as? JsonObject ?: return@withContext PlatformLiveRoomStatus(live = null)
    val showStatus = room.extraInt("show_status")
    val videoLoop = room.extraInt("videoLoop")
    val biz = room["room_biz_all"] as? JsonObject
    PlatformLiveRoomStatus(
        live = showStatus == 1 && videoLoop != 1,
        title = room.extraStr("room_name"),
        anchor = room.extraStr("owner_name"),
        cover = room.extraStr("room_pic"),
        online = biz?.extraInt("hot") ?: 0,
    )
}

private fun fetchHuyaMpProfileData(roomId: String, client: OkHttpClient): JsonObject? {
    val request = Request.Builder()
        .url("https://mp.huya.com/cache.php?m=Live&do=profileRoom&roomid=$roomId")
        .header("User-Agent", DEVICE_LIVE_AGENT)
        .header("Referer", "https://www.huya.com/$roomId")
        .get()
        .build()
    return runCatching {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val root = deviceExtrasJson.parseToJsonElement(response.body.string()) as? JsonObject
                ?: return@use null
            root["data"] as? JsonObject
        }
    }.getOrNull()
}

private fun JsonObject.extraStr(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

private fun JsonObject.extraInt(key: String): Int =
    extraStr(key).toIntOrNull() ?: 0

private fun JsonObject.extraLong(key: String): Long =
    extraStr(key).toLongOrNull() ?: 0L
