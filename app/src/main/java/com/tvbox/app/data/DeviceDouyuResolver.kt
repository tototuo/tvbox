package com.tvbox.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveStreamCandidate
import com.tvbox.app.domain.ResolvedPlatformLiveStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 端侧斗鱼快速取流：直接调 homeH5Enc + 空白 WebView 执行 ub98484234 签名（约 30ms，不加载完整网页）
 * + getH5Play 探测最高实际码率与多 CDN 线路，免登录即可秒开原画 / 蓝光。
 */
internal class DeviceDouyuResolver(
    private val context: Context?,
    private val client: OkHttpClient = defaultDouyuHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolve(room: PlatformLiveRoom): ResolvedPlatformLiveStream = withContext(Dispatchers.IO) {
        val requestedId = room.roomId.trim()
        if (!requestedId.matches(Regex("[0-9]{1,20}"))) throw IOException("斗鱼房间号无效")

        val detail = getRoomDetail(requestedId)
        val roomId = detail.str("room_id").ifBlank { requestedId }
        if (detail.int("show_status") != 1) throw IOException("该房间当前未开播")
        val title = detail.str("room_name").ifBlank { room.title }
        val anchor = detail.str("owner_name").ifBlank { room.anchor }

        val playArgs = getPlayArgs(roomId)
        val firstInfo = getPlayInfo(roomId, playArgs, cdn = "", rate = -1)
        val tiers = parseTiers(firstInfo)
        val cdns = orderCdns(firstInfo["cdnsWithName"] as? JsonArray)
        val (requestRate, actualRate) = probeBestRate(roomId, playArgs, tiers)
        val quality = actualRate?.let { tiers[it]?.first }.orEmpty().ifBlank { "自动" }

        val preferred = mutableListOf<PlatformLiveStreamCandidate>()
        val fallback = mutableListOf<PlatformLiveStreamCandidate>()
        val seen = linkedSetOf<String>()
        for (cdn in cdns) {
            val info = runCatching { getPlayInfo(roomId, playArgs, cdn = cdn, rate = requestRate) }.getOrNull() ?: continue
            val url = buildStreamUrl(info)
            if (url.isBlank() || !seen.add(url)) continue
            val proto = if (url.contains(".m3u8", ignoreCase = true)) "hls" else "flv"
            val candidate = PlatformLiveStreamCandidate(cdn.ifBlank { "默认" }, proto, url)
            val returned = info.intOrNull("rate") ?: requestRate
            if (actualRate == null || returned == actualRate) preferred += candidate else fallback += candidate
        }
        val candidates = rankLiveCandidatesBySpeed(preferred + fallback)
        if (candidates.isEmpty()) throw IOException("未能获取到可播放的斗鱼直播地址")

        ResolvedPlatformLiveStream(
            channelId = room.id,
            title = title,
            anchor = anchor,
            quality = quality,
            headers = mapOf(
                "Referer" to "https://www.douyu.com/$roomId",
                "User-Agent" to DOUYU_DESKTOP_UA,
            ),
            candidates = candidates,
        )
    }

    private fun getRoomDetail(roomId: String): JsonObject {
        val request = Request.Builder()
            .url("https://www.douyu.com/betard/$roomId")
            .header("User-Agent", DOUYU_DESKTOP_UA)
            .header("Referer", "https://www.douyu.com/$roomId")
            .get()
            .build()
        val root = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("斗鱼房间信息请求失败：HTTP ${response.code}")
            parseObj(response.body.string()) ?: throw IOException("斗鱼房间信息格式异常")
        }
        return root["room"] as? JsonObject ?: throw IOException("斗鱼未返回房间信息")
    }

    private suspend fun getPlayArgs(roomId: String): Map<String, String> {
        val request = Request.Builder()
            .url("https://www.douyu.com/swf_api/homeH5Enc?rids=$roomId")
            .header("User-Agent", DOUYU_MOBILE_UA)
            .header("Referer", "https://m.douyu.com/$roomId")
            .get()
            .build()
        val ciphertext = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("斗鱼签名脚本请求失败：HTTP ${response.code}")
            val root = parseObj(response.body.string())
            (root?.get("data") as? JsonObject)?.str("room$roomId").orEmpty()
        }
        if (ciphertext.isBlank()) throw IOException("斗鱼未返回签名脚本")

        val match = Regex("""(vdwdae325w_64we[\s\S]*?function ub98484234[\s\S]*?)function""").find(ciphertext)
            ?: throw IOException("斗鱼签名脚本格式已变化")
        val runtimeJs = match.groupValues[1].replace(Regex("""eval.*?;\u007d"""), "strc;}")

        val template = evalJs(runtimeJs, "ub98484234()")
            ?: throw IOException("执行斗鱼签名脚本失败")
        val version = Regex("""v=(\d+)""").find(template)?.groupValues?.get(1)
            ?: throw IOException("斗鱼签名脚本缺少版本号")
        val timestamp = (System.currentTimeMillis() / 1000L).toString()
        val md5Value = md5Hex("$roomId$DOUYU_DID$timestamp$version")

        val signJs = template
            .replace(Regex("""return rt;\}\);?"""), "return rt;}")
            .replace("(function (", "function sign(")
            .replace("CryptoJS.MD5(cb).toString()", "\"$md5Value\"")
        val signedQuery = evalJs("$runtimeJs;$signJs", """sign("$roomId","$DOUYU_DID","$timestamp")""")
            ?: throw IOException("计算斗鱼播放签名失败")

        val result = linkedMapOf<String, String>()
        for (pair in signedQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
            val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            result[k] = v
        }
        if (result.isEmpty()) throw IOException("斗鱼播放签名为空")
        return result
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun evalJs(script: String, expression: String): String? = withContext(Dispatchers.Main.immediate) {
        val ctx = context ?: return@withContext null
        val deferred = CompletableDeferred<String?>()
        val view = try {
            WebView(ctx)
        } catch (_: RuntimeException) {
            return@withContext null
        }
        try {
            view.settings.javaScriptEnabled = true
            view.settings.allowFileAccess = false
            val js = "(function(){ $script; return String($expression); })()"
            view.evaluateJavascript(js) { raw ->
                val decoded = runCatching {
                    if (raw == null || raw == "null") null
                    else (json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull
                }.getOrNull()
                deferred.complete(decoded)
            }
            withTimeoutOrNull(4_000L) { deferred.await() }
        } finally {
            view.destroy()
        }
    }

    private fun getPlayInfo(roomId: String, playArgs: Map<String, String>, cdn: String, rate: Int): JsonObject {
        val form = FormBody.Builder()
        playArgs.forEach { (k, v) -> form.add(k, v) }
        form.add("cdn", cdn)
            .add("rate", rate.toString())
            .add("ver", "Douyu_223061205")
            .add("iar", "1")
            .add("ive", "1")
            .add("hevc", "0")
            .add("fa", "0")
        val request = Request.Builder()
            .url("https://www.douyu.com/lapi/live/getH5Play/$roomId")
            .header("User-Agent", DOUYU_MOBILE_UA)
            .header("Referer", "https://m.douyu.com/$roomId")
            .post(form.build())
            .build()
        val payload = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("斗鱼取流请求失败：HTTP ${response.code}")
            parseObj(response.body.string()) ?: throw IOException("斗鱼取流响应格式异常")
        }
        if (payload.int("error") != 0) {
            throw IOException("斗鱼取流失败：${payload.str("msg").ifBlank { payload.str("error") }}")
        }
        return payload["data"] as? JsonObject ?: throw IOException("斗鱼未返回播放信息")
    }

    private fun parseTiers(playInfo: JsonObject): Map<Int, Pair<String, Int>> {
        val result = linkedMapOf<Int, Pair<String, Int>>()
        val list = playInfo["multirates"] as? JsonArray ?: return result
        for (item in list) {
            val obj = item as? JsonObject ?: continue
            val rate = obj.intOrNull("rate") ?: continue
            result[rate] = obj.str("name").ifBlank { "自动" } to (obj.intOrNull("bit") ?: -1)
        }
        return result
    }

    private fun orderCdns(array: JsonArray?): List<String> {
        val raw = array.orEmpty()
            .mapNotNull { (it as? JsonObject)?.str("cdn")?.takeIf { c -> c.isNotBlank() } }
            .distinct()
        if (raw.isEmpty()) return listOf("")
        val nonP2p = raw.filterNot { it.startsWith("scdn", ignoreCase = true) || "p2p" in it.lowercase() }
        val p2p = raw.filter { it.startsWith("scdn", ignoreCase = true) || "p2p" in it.lowercase() }
        return (nonP2p + p2p).take(4)
    }

    private fun probeBestRate(
        roomId: String,
        playArgs: Map<String, String>,
        tiers: Map<Int, Pair<String, Int>>,
    ): Pair<Int, Int?> {
        if (tiers.isEmpty()) return 0 to null
        val ranked = tiers.keys.sortedWith(
            compareByDescending<Int> { tiers[it]?.second ?: -1 }
                .thenByDescending { if (it == 0) 1 else 0 }
                .thenByDescending { it },
        )
        var bestReq = ranked.first()
        var bestActual: Int? = null
        fun rankOf(r: Int) = Triple(tiers[r]?.second ?: -1, if (r == 0) 1 else 0, r)
        for (rate in ranked) {
            val info = runCatching { getPlayInfo(roomId, playArgs, cdn = "", rate = rate) }.getOrNull() ?: continue
            val actual = info.intOrNull("rate") ?: rate
            if (bestActual == null || compareTriples(rankOf(actual), rankOf(bestActual)) > 0) {
                bestReq = rate
                bestActual = actual
            }
            if (actual == ranked.first()) break
        }
        return bestReq to bestActual
    }

    private fun buildStreamUrl(playInfo: JsonObject): String {
        val base = playInfo.str("rtmp_url").trimEnd('/')
        val live = playInfo.str("rtmp_live").trimStart('/')
        return if (base.startsWith("http") && live.isNotBlank()) "$base/$live" else ""
    }

    private fun parseObj(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    private companion object {
        const val DOUYU_DID = "10000000000000000000000000001501"
        const val DOUYU_DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val DOUYU_MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1"
    }
}

private fun defaultDouyuHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .preferIpv4()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(12, TimeUnit.SECONDS)
    .build()

private fun md5Hex(input: String): String =
    MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

private fun compareTriples(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int {
    if (a.first != b.first) return a.first.compareTo(b.first)
    if (a.second != b.second) return a.second.compareTo(b.second)
    return a.third.compareTo(b.third)
}

private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
private fun JsonObject.intOrNull(key: String): Int? = str(key).toIntOrNull()
private fun JsonObject.int(key: String): Int = intOrNull(key) ?: 0
