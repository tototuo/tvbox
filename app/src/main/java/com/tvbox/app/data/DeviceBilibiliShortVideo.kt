package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveStreamCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater

/**
 * 纯端侧 B站短视频客户端：直接连接 B站官方接口，完全脱离本地解析服务，
 * 并复用电视本机扫码登录的 [BilibiliCookieStore]（直播与短视频共享登录态）。
 */
internal class DeviceBilibiliShortVideo(
    private val cookieStore: BilibiliCookieStore = InMemoryBilibiliCookieStore(),
    private val client: OkHttpClient = defaultBilibiliShortVideoHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val defaultFavCache = ConcurrentHashMap<String, String>()
    @Volatile private var buvidCookie: String = ""
    @Volatile private var wbiKeys: Pair<String, String>? = null
    @Volatile private var wbiKeysFetchedAtMs: Long = 0L

    suspend fun feed(cursor: String = ""): ShortVideoPage = withContext(Dispatchers.IO) {
        val freshIdx = cursor.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val payload = getJson(
            "https://api.bilibili.com/x/web-interface/wbi/index/top/feed/rcmd",
            params = mapOf("fresh_type" to "3", "ps" to "15", "fresh_idx" to freshIdx.toString()),
        )
        val rawItems = (payload["data"] as? JsonObject)?.get("item") as? JsonArray ?: JsonArray(emptyList())
        val items = rawItems.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val bvid = entry.bstr("bvid")
            val aid = entry.bstr("id")
            val cid = entry.bstr("cid")
            if (bvid.isBlank() || cid.isBlank()) return@mapNotNull null
            val owner = entry["owner"] as? JsonObject
            val stat = entry["stat"] as? JsonObject
            ShortVideoItem(
                id = bvid,
                xsecToken = "$aid:$cid",
                title = entry.bstr("title"),
                author = owner?.bstr("name").orEmpty(),
                authorId = owner?.bstr("mid").orEmpty(),
                cover = normalizeHttpsUrl(entry.bstr("pic")),
                likes = formatBiliCount(stat?.blong("like") ?: 0L),
                duration = formatBiliDuration(entry.blong("duration")),
                publishTime = formatBiliPublishDate(entry.blong("pubdate")),
            )
        }
        ShortVideoPage(items = items, cursor = (freshIdx + 1).toString())
    }

    suspend fun play(item: ShortVideoItem, maxQn: Int = 0): ShortVideoPlay = withContext(Dispatchers.IO) {
        val bvid = item.id.trim()
        if (bvid.isEmpty()) throw IOException("缺少 B站视频 BV 号")
        val (_, cid) = splitToken(bvid, item.xsecToken)
        if (cid.isBlank()) throw IOException("未能获取 B站视频 cid")
        val referer = "https://www.bilibili.com/video/$bvid/"
        val headers = mapOf("Referer" to referer, "User-Agent" to BILI_SHORT_UA)

        // 1. 优先请求 WBI 签名 DASH（fnval=4048 + fourk=1），可拿到 1080P / 1080P+ / 1080P60 / 4K
        val targetQn = if (maxQn > 0) maxQn.toString() else "120"
        val dashParams = signWbiParams(
            mapOf("bvid" to bvid, "cid" to cid, "qn" to targetQn, "fnval" to "4048", "fnver" to "0", "fourk" to "1"),
        )
        val dashPayload = runCatching {
            getJson("https://api.bilibili.com/x/player/wbi/playurl", params = dashParams, referer = referer)
        }.getOrNull()
        val dashData = dashPayload?.get("data") as? JsonObject
        val dashSelection = (dashData?.get("dash") as? JsonObject)?.let { selectBilibiliDashStreams(it, maxQn) }
        if (dashSelection != null) {
            val rankedVideo = rankDashUrls(dashSelection.videoUrls)
            val rankedAudio = rankDashUrls(dashSelection.audioUrls)
            if (rankedVideo.isNotEmpty() && rankedAudio.isNotEmpty()) {
                val durationSec = ((dashData.blong("timelength")).takeIf { it > 0L }
                    ?: (dashSelection.durationSec * 1000L)).let { (it / 1000L).toInt().coerceAtLeast(0) }
                val (relation, resumeMs) = coroutineScope {
                    val relDeferred = async { fetchArchiveRelation(bvid, referer) }
                    val posDeferred = async { fetchLastPlayTimeMs(bvid, cid, durationSec, referer) }
                    relDeferred.await() to posDeferred.await()
                }
                val (liked, collected, coined) = relation
                return@withContext ShortVideoPlay(
                    url = rankedVideo.first(),
                    backupUrls = rankedVideo.drop(1),
                    audioUrl = rankedAudio.first(),
                    audioBackupUrls = rankedAudio.drop(1),
                    qualityId = dashSelection.qualityId,
                    qualityLabel = bilibiliQualityLabel(dashSelection.qualityId),
                    availableQualities = dashSelection.availableQualities,
                    width = dashSelection.width,
                    height = dashSelection.height,
                    duration = durationSec,
                    resumePositionMs = resumeMs,
                    headers = headers,
                    liked = liked,
                    coined = coined,
                    collected = collected,
                )
            }
        }

        // 2. 兜底回退单文件 MP4（fnval=1）
        var durl: JsonArray? = null
        var dataObj: JsonObject? = null
        val fallbackQn = if (maxQn in 1..80) maxQn.toString() else "80"
        val paramAttempts = listOf(
            signWbiParams(mapOf("bvid" to bvid, "cid" to cid, "qn" to fallbackQn, "fnval" to "1")),
            signWbiParams(mapOf("bvid" to bvid, "cid" to cid, "qn" to fallbackQn, "fnval" to "1", "platform" to "html5", "high_quality" to "1")),
        )
        for (params in paramAttempts) {
            val payload = runCatching {
                getJson("https://api.bilibili.com/x/player/wbi/playurl", params = params, referer = referer)
            }.getOrNull() ?: continue
            val data = payload["data"] as? JsonObject ?: continue
            val rawDurl = data["durl"] as? JsonArray ?: continue
            val first = rawDurl.firstOrNull() as? JsonObject ?: continue
            if (first.bstr("url").isNotBlank()) {
                durl = rawDurl
                dataObj = data
                break
            }
        }
        val first = durl?.firstOrNull() as? JsonObject
            ?: throw IOException("B站未返回可播放视频地址")
        val rawUrl = first.bstr("url")
        val rawBackups = (first["backup_url"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val ranked = rankDashUrls(listOf(rawUrl) + rawBackups)
        val bestUrl = ranked.firstOrNull() ?: rawUrl
        val backups = if (ranked.size > 1) ranked.drop(1) else emptyList()
        val durationSec = ((dataObj?.blong("timelength") ?: 0L) / 1000L).toInt().coerceAtLeast(0)
        val (relation, resumeMs) = coroutineScope {
            val relDeferred = async { fetchArchiveRelation(bvid, referer) }
            val posDeferred = async { fetchLastPlayTimeMs(bvid, cid, durationSec, referer) }
            relDeferred.await() to posDeferred.await()
        }
        val (liked, collected, coined) = relation
        val actualQn = dataObj?.bint("quality") ?: 0
        ShortVideoPlay(
            url = bestUrl,
            backupUrls = backups,
            qualityId = actualQn,
            qualityLabel = bilibiliQualityLabel(actualQn),
            availableQualities = if (actualQn > 0) listOf(actualQn) else emptyList(),
            duration = durationSec,
            resumePositionMs = resumeMs,
            headers = headers,
            liked = liked,
            coined = coined,
            collected = collected,
        )
    }

    private suspend fun rankDashUrls(urls: List<String>): List<String> {
        val unique = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (unique.size <= 1) return unique
        val candidates = unique.mapIndexed { idx, u ->
            PlatformLiveStreamCandidate(cdn = "line$idx", url = u, protocol = "mp4")
        }
        return rankLiveCandidatesBySpeed(candidates).map { it.url }
    }

    suspend fun comments(item: ShortVideoItem, cursor: String = ""): ShortVideoCommentPage = withContext(Dispatchers.IO) {
        val bvid = item.id.trim()
        val (aid, _) = splitToken(bvid, item.xsecToken)
        if (aid.isBlank()) return@withContext ShortVideoCommentPage()
        val page = cursor.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val payload = getJson(
            "https://api.bilibili.com/x/v2/reply",
            params = mapOf("type" to "1", "oid" to aid, "sort" to "2", "pn" to page.toString(), "ps" to "15"),
        )
        val data = payload["data"] as? JsonObject ?: return@withContext ShortVideoCommentPage()
        val rawReplies = data["replies"] as? JsonArray ?: JsonArray(emptyList())
        val comments = rawReplies.mapNotNull { elem ->
            val entry = elem as? JsonObject ?: return@mapNotNull null
            val member = entry["member"] as? JsonObject
            val content = entry["content"] as? JsonObject
            val text = content?.bstr("message").orEmpty()
            if (text.isBlank()) return@mapNotNull null
            val replies = (entry["replies"] as? JsonArray).orEmpty().take(3).mapNotNull { subElem ->
                val sub = subElem as? JsonObject ?: return@mapNotNull null
                val sm = sub["member"] as? JsonObject
                val sc = sub["content"] as? JsonObject
                val subText = sc?.bstr("message").orEmpty()
                if (subText.isBlank()) null else ShortVideoReply(user = sm?.bstr("uname").orEmpty(), content = subText)
            }
            ShortVideoComment(
                id = entry.bstr("rpid"),
                user = member?.bstr("uname").orEmpty(),
                content = text,
                likes = formatBiliCount(entry.blong("like")),
                time = formatBiliTime(entry.blong("ctime")),
                replyCount = formatBiliCount(entry.blong("rcount")),
                replies = replies,
            )
        }
        val total = (data["page"] as? JsonObject)?.blong("count") ?: 0L
        val hasMore = rawReplies.isNotEmpty() && (page * 15L < total)
        ShortVideoCommentPage(comments = comments, cursor = (page + 1).toString(), hasMore = hasMore)
    }

    suspend fun interact(item: ShortVideoItem, action: String): Unit = withContext(Dispatchers.IO) {
        val bvid = item.id.trim()
        if (bvid.isEmpty()) throw IOException("缺少 B站视频 BV 号")
        val csrf = csrfToken()
        if (csrf.isBlank()) throw IOException("请先在账号管理中登录 B站")
        val referer = "https://www.bilibili.com/video/$bvid/"
        when (action) {
            "like", "unlike" -> {
                val payload = postForm(
                    "https://api.bilibili.com/x/web-interface/archive/like",
                    mapOf("bvid" to bvid, "like" to if (action == "like") "1" else "2", "csrf" to csrf),
                    referer,
                )
                val code = payload.bint("code", -1)
                val alreadyCode = if (action == "like") 65006 else 65004
                if (code != 0 && code != alreadyCode) {
                    throw IOException("B站点赞失败：${payload.bstr("message").ifBlank { code.toString() }}")
                }
            }
            "coin" -> {
                val payload = postForm(
                    "https://api.bilibili.com/x/web-interface/coin/add",
                    mapOf("bvid" to bvid, "multiply" to "1", "select_like" to "0", "csrf" to csrf),
                    referer,
                )
                val code = payload.bint("code", -1)
                if (code != 0 && code != 34005) {
                    throw IOException("B站投币失败：${payload.bstr("message").ifBlank { code.toString() }}")
                }
            }
            "triple" -> {
                val payload = postForm(
                    "https://api.bilibili.com/x/web-interface/archive/like/triple",
                    mapOf("bvid" to bvid, "csrf" to csrf),
                    referer,
                )
                if (payload.bint("code", -1) != 0) {
                    interact(item, "like")
                    runCatching { interact(item, "coin") }
                    runCatching { interact(item, "collect") }
                }
            }
            "collect", "uncollect" -> {
                val (aid, _) = splitToken(bvid, item.xsecToken)
                if (aid.isBlank()) throw IOException("未能获取 B站视频 aid")
                val favId = defaultFavFolderId()
                val payload = postForm(
                    "https://api.bilibili.com/x/v3/fav/resource/deal",
                    mapOf(
                        "rid" to aid,
                        "type" to "2",
                        "add_media_ids" to if (action == "collect") favId else "",
                        "del_media_ids" to if (action == "uncollect") favId else "",
                        "csrf" to csrf,
                    ),
                    referer,
                )
                val code = payload.bint("code", -1)
                if (code != 0) {
                    throw IOException("B站收藏失败：${payload.bstr("message").ifBlank { code.toString() }}")
                }
            }
            else -> throw IOException("不支持的 B站操作：$action")
        }
    }

    suspend fun reportHistory(item: ShortVideoItem, progressSeconds: Long = 0L) = withContext(Dispatchers.IO) {
        val bvid = item.id.trim()
        val csrf = csrfToken()
        if (bvid.isEmpty() || csrf.isBlank()) return@withContext
        val (aid, cid) = runCatching { splitToken(bvid, item.xsecToken) }.getOrNull() ?: return@withContext
        if (aid.isBlank() || cid.isBlank()) return@withContext
        val progress = progressSeconds.coerceAtLeast(0L).toString()
        runCatching {
            postForm(
                "https://api.bilibili.com/x/v2/history/report",
                mapOf("aid" to aid, "cid" to cid, "progress" to progress, "platform" to "web", "csrf" to csrf),
                referer = "https://www.bilibili.com/video/$bvid/",
            )
        }
    }

    private suspend fun fetchLastPlayTimeMs(bvid: String, cid: String, durationSec: Int, referer: String): Long {
        if (biliCookieValue("SESSDATA").isBlank()) return 0L
        return runCatching {
            val signed = signWbiParams(mapOf("bvid" to bvid, "cid" to cid))
            val payload = getJson("https://api.bilibili.com/x/player/wbi/v2", params = signed, referer = referer)
            val data = payload["data"] as? JsonObject ?: return@runCatching 0L
            val lastCid = data.bstr("last_play_cid")
            if (lastCid.isNotBlank() && lastCid != "0" && lastCid != cid) return@runCatching 0L
            sanitizeResumePositionMs(data.blong("last_play_time"), durationSec)
        }.getOrDefault(0L)
    }

    suspend fun danmaku(item: ShortVideoItem): List<ShortVideoDanmakuItem> = withContext(Dispatchers.IO) {
        val bvid = item.id.trim()
        if (bvid.isEmpty()) return@withContext emptyList()
        val (_, cid) = runCatching { splitToken(bvid, item.xsecToken) }.getOrNull() ?: return@withContext emptyList()
        if (cid.isBlank()) return@withContext emptyList()
        val request = Request.Builder()
            .url("https://comment.bilibili.com/$cid.xml")
            .header("User-Agent", BILI_SHORT_UA)
            .header("Referer", "https://www.bilibili.com/video/$bvid/")
            .apply {
                val cookie = effectiveCookie()
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .get()
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                parseBilibiliDanmakuXml(response.body.bytes())
            }
        }.getOrDefault(emptyList())
    }

    suspend fun historyList(cursor: String = ""): ShortVideoPage = withContext(Dispatchers.IO) {
        if (biliCookieValue("SESSDATA").isBlank()) {
            throw IOException("请先在账号管理中登录 B站以查看观看历史")
        }
        val params = linkedMapOf("type" to "archive", "ps" to "20")
        if (":" in cursor) {
            val parts = cursor.split(":", limit = 2)
            val maxId = parts[0].trim()
            val viewAt = parts[1].trim()
            if (maxId.all { it.isDigit() } && viewAt.all { it.isDigit() } && maxId.isNotEmpty() && viewAt.isNotEmpty()) {
                params["max"] = maxId
                params["view_at"] = viewAt
                params["business"] = "archive"
            }
        }
        val payload = getJson("https://api.bilibili.com/x/web-interface/history/cursor", params = params)
        val data = payload["data"] as? JsonObject ?: return@withContext ShortVideoPage()
        val rawList = data["list"] as? JsonArray ?: JsonArray(emptyList())
        val items = rawList.mapNotNull { elem ->
            val entry = elem as? JsonObject ?: return@mapNotNull null
            val hist = entry["history"] as? JsonObject ?: return@mapNotNull null
            val bvid = hist.bstr("bvid")
            if (bvid.isBlank()) return@mapNotNull null
            val oid = hist.bstr("oid")
            val cid = hist.bstr("cid")
            ShortVideoItem(
                id = bvid,
                xsecToken = if (oid.isNotBlank() && cid.isNotBlank()) "$oid:$cid" else "",
                title = entry.bstr("title"),
                author = entry.bstr("author_name"),
                authorId = entry.bstr("author_mid"),
                cover = normalizeHttpsUrl(entry.bstr("cover")),
                likes = formatBiliTime(entry.blong("view_at")),
                duration = formatBiliDuration(entry.blong("duration")),
                publishTime = formatBiliPublishDate(entry.blong("pubdate")),
            )
        }
        val cur = data["cursor"] as? JsonObject
        val nextMax = cur?.blong("max") ?: 0L
        val nextViewAt = cur?.blong("view_at") ?: 0L
        val nextCursor = if (rawList.isNotEmpty() && nextMax > 0L && nextViewAt > 0L) "$nextMax:$nextViewAt" else ""
        ShortVideoPage(items = items, cursor = nextCursor)
    }

    suspend fun search(keyword: String, cursor: String = ""): ShortVideoPage = withContext(Dispatchers.IO) {
        val clean = keyword.trim()
        if (clean.isEmpty()) return@withContext ShortVideoPage()
        val page = cursor.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val signed = signWbiParams(
            mapOf("search_type" to "video", "keyword" to clean, "page" to page.toString(), "page_size" to "20"),
        )
        val payload = getJson(
            "https://api.bilibili.com/x/web-interface/wbi/search/type",
            params = signed,
            referer = "https://search.bilibili.com/all?keyword=${URLEncoder.encode(clean, "UTF-8")}",
        )
        val data = payload["data"] as? JsonObject ?: return@withContext ShortVideoPage()
        val results = data["result"] as? JsonArray ?: JsonArray(emptyList())
        val items = results.mapNotNull { elem ->
            val entry = elem as? JsonObject ?: return@mapNotNull null
            val bvid = entry.bstr("bvid")
            if (bvid.isBlank()) return@mapNotNull null
            val aid = entry.bstr("aid")
            val rawTitle = entry.bstr("title")
            val cleanTitle = stripHtmlEmTags(rawTitle)
            ShortVideoItem(
                id = bvid,
                xsecToken = if (aid.isNotBlank()) "$aid:" else "",
                title = cleanTitle,
                author = entry.bstr("author"),
                authorId = entry.bstr("mid"),
                cover = normalizeHttpsUrl(entry.bstr("pic")),
                likes = formatBiliCount(entry.blong("play")),
                duration = normalizeBiliDurationText(entry.bstr("duration")),
                publishTime = formatBiliPublishDate(entry.blong("pubdate")),
            )
        }
        val numPages = data.bint("numPages", 1)
        val nextCursor = if (items.isNotEmpty() && page < numPages) (page + 1).toString() else ""
        ShortVideoPage(items = items, cursor = nextCursor)
    }

    suspend fun authorVideos(authorId: String, cursor: String = ""): ShortVideoPage = withContext(Dispatchers.IO) {
        val mid = authorId.trim()
        if (mid.isEmpty() || !mid.all { it.isDigit() }) {
            throw IOException("缺少有效的 B站 UP 主 ID")
        }
        val page = cursor.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val signed = signWbiParams(
            mapOf("mid" to mid, "ps" to "20", "pn" to page.toString(), "order" to "pubdate"),
        )
        val payload = getJson(
            "https://api.bilibili.com/x/space/wbi/arc/search",
            params = signed,
            referer = "https://space.bilibili.com/$mid/video",
        )
        val data = payload["data"] as? JsonObject ?: return@withContext ShortVideoPage()
        val vlist = (data["list"] as? JsonObject)?.get("vlist") as? JsonArray ?: JsonArray(emptyList())
        val items = vlist.mapNotNull { elem ->
            val entry = elem as? JsonObject ?: return@mapNotNull null
            val bvid = entry.bstr("bvid")
            if (bvid.isBlank()) return@mapNotNull null
            ShortVideoItem(
                id = bvid,
                xsecToken = "",
                title = entry.bstr("title"),
                author = entry.bstr("author"),
                authorId = mid,
                cover = normalizeHttpsUrl(entry.bstr("pic")),
                likes = formatBiliCount(entry.blong("play")),
                duration = normalizeBiliDurationText(entry.bstr("length")),
                publishTime = formatBiliPublishDate(entry.blong("created")),
            )
        }
        val totalCount = (data["page"] as? JsonObject)?.blong("count") ?: 0L
        val hasMore = vlist.isNotEmpty() && (page * 20L < totalCount)
        ShortVideoPage(items = items, cursor = if (hasMore) (page + 1).toString() else "")
    }

    private fun fetchArchiveRelation(bvid: String, referer: String): Triple<Boolean, Boolean, Boolean> {
        if (csrfToken().isBlank()) return Triple(false, false, false)
        return runCatching {
            val payload = getJson(
                "https://api.bilibili.com/x/web-interface/archive/relation",
                params = mapOf("bvid" to bvid),
                referer = referer,
            )
            val rel = payload["data"] as? JsonObject ?: return@runCatching Triple(false, false, false)
            val liked = rel.bbool("like")
            val fav = rel.bbool("favorite")
            val coined = rel.blong("coin") > 0L
            Triple(liked, fav, coined)
        }.getOrDefault(Triple(false, false, false))
    }

    private fun splitToken(bvid: String, token: String): Pair<String, String> {
        if (":" in token) {
            val parts = token.split(":", limit = 2)
            val a = parts[0].trim()
            val c = parts[1].trim()
            if (a.isNotEmpty() && c.isNotEmpty()) return a to c
        }
        val payload = getJson("https://api.bilibili.com/x/web-interface/view", params = mapOf("bvid" to bvid))
        val data = payload["data"] as? JsonObject ?: return "" to ""
        return data.bstr("aid") to data.bstr("cid")
    }

    private fun defaultFavFolderId(): String {
        val uid = biliCookieValue("DedeUserID")
        if (uid.isBlank()) throw IOException("请先登录 B站账号")
        defaultFavCache[uid]?.let { return it }
        val payload = getJson(
            "https://api.bilibili.com/x/v3/fav/folder/created/list-all",
            params = mapOf("up_mid" to uid),
        )
        val folders = (payload["data"] as? JsonObject)?.get("list") as? JsonArray
        val first = folders?.firstOrNull() as? JsonObject
        val favId = first?.bstr("id").orEmpty()
        if (favId.isBlank()) throw IOException("未找到 B站默认收藏夹")
        defaultFavCache[uid] = favId
        return favId
    }

    private fun ensureBuvidCookie(): String {
        val existing = buvidCookie
        if (existing.isNotEmpty()) return existing
        val request = Request.Builder()
            .url("https://api.bilibili.com/x/frontend/finger/spi")
            .header("User-Agent", BILI_SHORT_UA)
            .header("Referer", BILI_SHORT_REFERER)
            .get()
            .build()
        val fetched = runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use ""
                val root = json.parseToJsonElement(response.body.string()) as? JsonObject ?: return@use ""
                val data = root["data"] as? JsonObject ?: return@use ""
                val parts = buildList {
                    data.bstr("b_3").takeIf { it.isNotBlank() }?.let { add("buvid3=$it") }
                    data.bstr("b_4").takeIf { it.isNotBlank() }?.let { add("buvid4=$it") }
                }
                parts.joinToString("; ")
            }
        }.getOrDefault("")
        if (fetched.isNotEmpty()) buvidCookie = fetched
        return fetched
    }

    private fun effectiveCookie(): String {
        val saved = cookieStore.getCookie().trim()
        val buvid = ensureBuvidCookie()
        return when {
            saved.isNotEmpty() && buvid.isNotEmpty() && "buvid3=" !in saved -> "$saved; $buvid"
            saved.isNotEmpty() -> saved
            else -> buvid
        }
    }

    private fun biliCookieValue(name: String): String {
        val prefix = "$name="
        return cookieStore.getCookie().split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.trim()
            .orEmpty()
    }

    private fun csrfToken(): String = biliCookieValue("bili_jct")

    private fun getJson(
        url: String,
        params: Map<String, String> = emptyMap(),
        referer: String = BILI_SHORT_REFERER,
    ): JsonObject {
        val httpUrl = url.toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", BILI_SHORT_UA)
            .header("Referer", referer)
            .apply {
                val cookie = effectiveCookie()
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("B站接口请求失败：HTTP ${response.code}")
            val root = json.parseToJsonElement(response.body.string()) as? JsonObject
                ?: throw IOException("B站接口返回格式异常")
            val code = root.bint("code", 0)
            if (code != 0) {
                throw IOException("B站接口错误：${root.bstr("message").ifBlank { code.toString() }}")
            }
            return root
        }
    }

    private fun postForm(
        url: String,
        data: Map<String, String>,
        referer: String,
    ): JsonObject {
        val body = FormBody.Builder().apply {
            data.forEach { (k, v) -> add(k, v) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BILI_SHORT_UA)
            .header("Referer", referer)
            .header("Origin", "https://www.bilibili.com")
            .apply {
                val cookie = effectiveCookie()
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("B站操作请求失败：HTTP ${response.code}")
            return json.parseToJsonElement(response.body.string()) as? JsonObject
                ?: throw IOException("B站操作响应异常")
        }
    }

    private fun getWbiKeys(): Pair<String, String> {
        val now = System.currentTimeMillis()
        val cached = wbiKeys
        if (cached != null && now - wbiKeysFetchedAtMs < 30 * 60_000L) return cached
        val request = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/nav")
            .header("User-Agent", BILI_SHORT_UA)
            .header("Referer", BILI_SHORT_REFERER)
            .apply {
                val cookie = effectiveCookie()
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("获取 B站 WBI 密钥失败：HTTP ${response.code}")
            val root = json.parseToJsonElement(response.body.string()) as? JsonObject
                ?: throw IOException("B站 WBI 响应格式异常")
            val wbiImg = (root["data"] as? JsonObject)?.get("wbi_img") as? JsonObject
                ?: throw IOException("缺少 B站 WBI 密钥")
            val imgKey = wbiImg.bstr("img_url").substringAfterLast('/').substringBefore('.')
            val subKey = wbiImg.bstr("sub_url").substringAfterLast('/').substringBefore('.')
            if (imgKey.isBlank() || subKey.isBlank()) throw IOException("B站 WBI 密钥无效")
            val pair = imgKey to subKey
            wbiKeys = pair
            wbiKeysFetchedAtMs = now
            return pair
        }
    }

    private fun signWbiParams(params: Map<String, String>): Map<String, String> {
        val (imgKey, subKey) = getWbiKeys()
        return signBilibiliWbiParams(params, imgKey, subKey, System.currentTimeMillis() / 1000L)
    }
}

private const val BILI_SHORT_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
private const val BILI_SHORT_REFERER = "https://www.bilibili.com/"

private const val MAX_DANMAKU_XML_BYTES = 4 * 1024 * 1024

internal fun parseBilibiliDanmakuXml(rawBytes: ByteArray): List<ShortVideoDanmakuItem> {
    if (rawBytes.isEmpty()) return emptyList()
    val xmlBytes = if (rawBytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '<'.code.toByte()) {
        if (rawBytes.size > MAX_DANMAKU_XML_BYTES) rawBytes.copyOf(MAX_DANMAKU_XML_BYTES) else rawBytes
    } else {
        inflateRawDeflate(rawBytes) ?: return emptyList()
    }
    val xml = xmlBytes.toString(Charsets.UTF_8)
    val items = ArrayList<ShortVideoDanmakuItem>(256)
    var pos = 0
    val len = xml.length
    while (pos < len) {
        val start = xml.indexOf("<d ", pos)
        if (start < 0) break
        val tagEnd = xml.indexOf('>', start + 3)
        if (tagEnd < 0) break
        val close = xml.indexOf("</d>", tagEnd + 1)
        if (close < 0) break
        pos = close + 4

        val pIdx = xml.indexOf("p=\"", start + 3)
        if (pIdx < 0 || pIdx >= tagEnd) continue
        val pEnd = xml.indexOf('"', pIdx + 3)
        if (pEnd < 0 || pEnd >= tagEnd) continue
        val commaIdx = xml.indexOf(',', pIdx + 3)
        val timeEnd = if (commaIdx in (pIdx + 3) until pEnd) commaIdx else pEnd
        val timeSec = xml.substring(pIdx + 3, timeEnd).toDoubleOrNull() ?: continue

        val rawText = xml.substring(tagEnd + 1, close)
        val text = if ('&' in rawText) unescapeXmlEntities(rawText).trim() else rawText.trim()
        if (text.isEmpty()) continue
        val timeMs = (timeSec * 1000.0).toLong().coerceAtLeast(0L)
        items.add(ShortVideoDanmakuItem(timeMs = timeMs, text = text))
    }
    items.sortBy { it.timeMs }
    return if (items.size > 2000) items.subList(0, 2000) else items
}

private fun inflateRawDeflate(input: ByteArray): ByteArray? {
    val inflater = Inflater(true)
    return try {
        inflater.setInput(input)
        val out = ByteArrayOutputStream(minOf(input.size * 2, 65_536))
        val buf = ByteArray(4096)
        var total = 0
        while (!inflater.finished() && total < 4 * 1024 * 1024) {
            val n = inflater.inflate(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        out.toByteArray()
    } catch (_: Exception) {
        null
    } finally {
        inflater.end()
    }
}

private fun unescapeXmlEntities(text: String): String = text
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&apos;", "'")

internal data class BilibiliDashSelection(
    val qualityId: Int,
    val availableQualities: List<Int>,
    val width: Int,
    val height: Int,
    val durationSec: Long,
    val videoUrls: List<String>,
    val audioUrls: List<String>,
)

internal fun selectBilibiliDashStreams(dash: JsonObject, maxQn: Int = 0): BilibiliDashSelection? {
    val videos = (dash["video"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { extractDashUrls(it).isNotEmpty() }
    if (videos.isEmpty()) return null
    // Android 9 电视无 AV1 硬解：优先选非 AV1（codecid != 13 且非 av01），4K 优先 HEVC，1080P 及以下优先 H.264
    val nonAv1 = videos.filterNot(::isAv1DashStream)
    val videoPool = nonAv1.ifEmpty { videos }
    val availableQualities = videoPool.map { it.bint("id") }.filter { it > 0 }.distinct().sortedDescending()
    val cappedPool = if (maxQn > 0) {
        videoPool.filter { it.bint("id") <= maxQn }.ifEmpty { videoPool }
    } else {
        videoPool
    }
    val bestVideo = cappedPool.maxWithOrNull(
        compareBy<JsonObject>(
            { it.bint("id") },
            { dashCodecPriority(it) },
            { it.blong("bandwidth") },
        ),
    ) ?: return null

    val primaryAudios = (dash["audio"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { extractDashUrls(it).isNotEmpty() }
    val fallbackAudios = if (primaryAudios.isEmpty()) {
        ((dash["dolby"] as? JsonObject)?.get("audio") as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { extractDashUrls(it).isNotEmpty() }
    } else {
        emptyList()
    }
    val bestAudio = (primaryAudios.ifEmpty { fallbackAudios })
        .maxByOrNull { it.blong("bandwidth") } ?: return null

    return BilibiliDashSelection(
        qualityId = bestVideo.bint("id"),
        availableQualities = availableQualities,
        width = bestVideo.bint("width"),
        height = bestVideo.bint("height"),
        durationSec = dash.blong("duration"),
        videoUrls = extractDashUrls(bestVideo),
        audioUrls = extractDashUrls(bestAudio),
    )
}

internal fun stripHtmlEmTags(raw: String): String {
    if ('<' !in raw) return unescapeXmlEntities(raw)
    val sb = StringBuilder(raw.length)
    var inTag = false
    for (ch in raw) {
        when {
            ch == '<' -> inTag = true
            ch == '>' -> inTag = false
            !inTag -> sb.append(ch)
        }
    }
    return unescapeXmlEntities(sb.toString()).trim()
}

internal fun sanitizeResumePositionMs(rawMs: Long, durationSec: Int): Long {
    if (rawMs < 3_000L) return 0L
    if (durationSec > 0) {
        val maxResumeMs = durationSec * 1000L - 5_000L
        if (maxResumeMs < 3_000L || rawMs >= maxResumeMs) return 0L
    }
    return rawMs
}

internal fun bilibiliQualityLabel(qn: Int): String = when (qn) {
    127 -> "8K"
    126 -> "杜比视界"
    125 -> "HDR"
    120 -> "4K"
    116 -> "1080P60"
    112 -> "1080P+"
    80 -> "1080P"
    64 -> "720P"
    32 -> "480P"
    16 -> "360P"
    else -> ""
}

private fun isAv1DashStream(stream: JsonObject): Boolean {
    val codecId = stream.bint("codecid")
    val codecs = stream.bstr("codecs").lowercase(Locale.US)
    return codecId == 13 || codecs.startsWith("av01")
}

private fun dashCodecPriority(stream: JsonObject): Int {
    val qn = stream.bint("id")
    val codecId = stream.bint("codecid")
    val codecs = stream.bstr("codecs").lowercase(Locale.US)
    val isHevc = codecId == 12 || codecs.startsWith("hev1") || codecs.startsWith("hvc1")
    val isAvc = codecId == 7 || codecs.startsWith("avc1")
    return when {
        isAv1DashStream(stream) -> 0
        qn >= 120 -> when {
            isHevc -> 3
            isAvc -> 2
            else -> 1
        }
        else -> when {
            isAvc -> 3
            isHevc -> 2
            else -> 1
        }
    }
}

private fun extractDashUrls(stream: JsonObject): List<String> {
    val out = ArrayList<String>(4)
    val base = stream.bstr("baseUrl").ifBlank { stream.bstr("base_url") }
    if (base.isNotEmpty()) out.add(base)
    val backups = (stream["backupUrl"] as? JsonArray) ?: (stream["backup_url"] as? JsonArray)
    backups?.forEach { elem ->
        val url = (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (url.isNotEmpty() && url !in out) out.add(url)
    }
    return out
}

internal fun formatBiliDuration(seconds: Long): String {
    if (seconds <= 0L) return ""
    val h = seconds / 3600L
    val m = (seconds % 3600L) / 60L
    val s = seconds % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

private fun normalizeBiliDurationText(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    clean.toLongOrNull()?.let { return formatBiliDuration(it) }
    val parts = clean.split(":")
    if (parts.size == 2) {
        val m = parts[0].toLongOrNull()
        val s = parts[1].toLongOrNull()
        if (m != null && s != null) return String.format(Locale.US, "%02d:%02d", m, s)
    }
    return clean
}

internal fun formatBiliCount(value: Long): String = when {
    value <= 0L -> ""
    value >= 10_000L -> String.format(Locale.US, "%.1f万", value / 10_000.0)
    else -> value.toString()
}

internal fun formatBiliPublishDate(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return ""
    return runCatching {
        val nowCal = java.util.Calendar.getInstance()
        val targetCal = java.util.Calendar.getInstance().apply { timeInMillis = epochSeconds * 1000L }
        val pattern = if (nowCal.get(java.util.Calendar.YEAR) == targetCal.get(java.util.Calendar.YEAR)) {
            "MM-dd"
        } else {
            "yyyy-MM-dd"
        }
        SimpleDateFormat(pattern, Locale.CHINA).format(Date(epochSeconds * 1000L))
    }.getOrDefault("")
}

private fun formatBiliTime(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return ""
    return runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(epochSeconds * 1000L))
    }.getOrDefault("")
}

private fun normalizeHttpsUrl(url: String): String = when {
    url.startsWith("//") -> "https:$url"
    else -> url
}

private fun defaultBilibiliShortVideoHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .preferIpv4()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .build()

private fun JsonObject.bstr(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

private fun JsonObject.blong(key: String): Long =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull() ?: 0L

private fun JsonObject.bint(key: String, default: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() ?: default

private fun JsonObject.bbool(key: String): Boolean =
    bstr(key).let { it.equals("true", ignoreCase = true) || it == "1" }
