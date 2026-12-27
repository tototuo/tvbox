package com.tvbox.app.data

import com.tvbox.app.domain.PlatformLiveStreamCandidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceBilibiliSessionTest {
    @Test
    fun extractBilibiliCookiesKeepsKnownAuthFieldsInOrder() {
        val headers = listOf(
            "DedeUserID=123456; Path=/; Domain=.bilibili.com",
            "SESSDATA=abc%2C1795000000%2Cxyz; Path=/; HttpOnly",
            "bili_jct=csrf_token; Path=/",
            "other=ignored; Path=/",
        )
        assertEquals(
            "SESSDATA=abc%2C1795000000%2Cxyz; bili_jct=csrf_token; DedeUserID=123456",
            extractBilibiliCookies(headers),
        )
    }

    @Test
    fun parseSessdataExpiresAtFormatsUnixTimestamp() {
        val date = parseSessdataExpiresAt("SESSDATA=abc%2C1795000000%2Cxyz; bili_jct=1")
        assertTrue(date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        assertEquals("", parseSessdataExpiresAt("bili_jct=1"))
    }

    @Test
    fun signBilibiliWbiParamsAddsWtsAndDeterministicWRid() {
        val imgKey = "7cd084941338484aae1ad9425b84077c"
        val subKey = "4932caff0ff746eab6f01bf08b70ac45"
        val signed = signBilibiliWbiParams(
            params = mapOf("room_id" to "1001", "qn" to "10000"),
            imgKey = imgKey,
            subKey = subKey,
            wtsSeconds = 1700000000L,
        )
        assertEquals("1700000000", signed["wts"])
        assertEquals(32, signed["w_rid"]?.length)
        assertTrue(signed["w_rid"].orEmpty().all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun deprioritizePcdnCandidatesPlacesStandardCdnFirst() {
        val candidates = listOf(
            PlatformLiveStreamCandidate("pcdn", "flv", "https://xy123.mcdn.bilivideo.cn/live.flv"),
            PlatformLiveStreamCandidate("cdn1", "flv", "https://d1--cn-gotcha04.bilivideo.com/live.flv"),
            PlatformLiveStreamCandidate("p2p", "hls", "https://edge.szbdyd.com/live.m3u8"),
            PlatformLiveStreamCandidate("cdn2", "hls", "https://cn-sh-ct.bilivideo.com/live.m3u8"),
        )
        val ordered = deprioritizePcdnCandidates(candidates)
        assertEquals(listOf("cdn1", "cdn2", "pcdn", "p2p"), ordered.map { it.cdn })
    }

    @Test
    fun buildHuyaMpAntiCodeSignsWsSecretAndRequiredParams() {
        val fm = java.util.Base64.getEncoder().encodeToString("DWq8BcJ3h6DJt6TY_\$0_\$1_\$2_\$3".toByteArray())
        val signed = buildHuyaMpAntiCode(
            streamName = "123456-stream",
            antiCode = "fm=$fm&ctype=tars_mp&fs=bgct&t=102",
            uid = 998877L,
            nowMs = 1_700_000_000_000L,
        )
        assertTrue(signed.contains("wsSecret="))
        assertTrue(signed.contains("ctype=tars_mp"))
        assertTrue(signed.contains("u=998877"))
        assertTrue(signed.contains("codec=264"))
    }

    @Test
    fun hybridRepositoryReturnsFourDeviceSitesEvenWithoutServiceUrl() = runBlocking {
        val repo = ForkPlatformLiveRepository()
        val sites = repo.getSites()
        assertEquals(listOf("douyu", "huya", "bilibili", "kuaishou"), sites.map { it.id })
        assertFalse(repo.bilibiliLoginStatus().loggedIn)
    }
}
