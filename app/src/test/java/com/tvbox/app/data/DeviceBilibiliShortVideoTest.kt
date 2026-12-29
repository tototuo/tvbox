package com.tvbox.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class DeviceBilibiliShortVideoTest {
    @Test
    fun selectDashStreamsPicksHighestNonAv1VideoAndBestAudio() {
        val dash = Json.parseToJsonElement(
            """
            {
              "duration": 95,
              "video": [
                {"id": 80, "codecid": 13, "codecs": "av01.0.08M.08", "bandwidth": 4000000, "width": 1920, "height": 1080, "baseUrl": "https://v/av1.m4s"},
                {"id": 80, "codecid": 12, "codecs": "hvc1.1.6.L120.90", "bandwidth": 2500000, "width": 1920, "height": 1080, "baseUrl": "https://v/hevc.m4s"},
                {"id": 80, "codecid": 7, "codecs": "avc1.640032", "bandwidth": 3000000, "width": 1920, "height": 1080, "baseUrl": "https://v/avc.m4s", "backupUrl": ["https://v/avc-bak.m4s"]},
                {"id": 64, "codecid": 7, "codecs": "avc1.64001F", "bandwidth": 1500000, "width": 1280, "height": 720, "baseUrl": "https://v/720.m4s"}
              ],
              "audio": [
                {"id": 30216, "bandwidth": 64000, "baseUrl": "https://a/low.m4s"},
                {"id": 30280, "bandwidth": 192000, "baseUrl": "https://a/high.m4s", "backup_url": ["https://a/high-bak.m4s"]}
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val selected = selectBilibiliDashStreams(dash)
        assertNotNull(selected)
        assertEquals(80, selected!!.qualityId)
        assertEquals(1920, selected.width)
        assertEquals(1080, selected.height)
        assertEquals(listOf("https://v/avc.m4s", "https://v/avc-bak.m4s"), selected.videoUrls)
        assertEquals(listOf("https://a/high.m4s", "https://a/high-bak.m4s"), selected.audioUrls)
        assertEquals("1080P", bilibiliQualityLabel(selected.qualityId))
        assertEquals(listOf(80, 64), selected.availableQualities)
        assertEquals("4K", bilibiliQualityLabel(120))

        val capped720 = selectBilibiliDashStreams(dash, maxQn = 64)
        assertNotNull(capped720)
        assertEquals(64, capped720!!.qualityId)
        assertEquals(listOf("https://v/720.m4s"), capped720.videoUrls)
    }

    @Test
    fun stripHtmlEmTagsRemovesHighlightTagsAndUnescapesEntities() {
        assertEquals("电影 & 剪辑", stripHtmlEmTags("<em class=\"keyword\">电影</em> &amp; 剪辑"))
        assertEquals("普通标题", stripHtmlEmTags("普通标题"))
    }

    @Test
    fun sanitizeResumePositionDropsTooEarlyAndNearEnd() {
        assertEquals(0L, sanitizeResumePositionMs(2_500L, 120))
        assertEquals(45_000L, sanitizeResumePositionMs(45_000L, 120))
        assertEquals(0L, sanitizeResumePositionMs(116_000L, 120))
        assertEquals(30_000L, sanitizeResumePositionMs(30_000L, 0))
    }

    @Test
    fun parseDanmakuXmlSupportsPlainAndRawDeflateSortedByTime() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <i>
              <d p="12.5,1,25,16777215,1700000000,0,abc,1">后发的弹幕</d>
              <d p="1.25,1,25,16777215,1700000000,0,def,2">A &amp; B &lt;3</d>
              <d p="bad,1,25">skip</d>
            </i>
        """.trimIndent()
        val plain = parseBilibiliDanmakuXml(xml.toByteArray(Charsets.UTF_8))
        assertEquals(2, plain.size)
        assertEquals(1250L, plain[0].timeMs)
        assertEquals("A & B <3", plain[0].text)
        assertEquals(12500L, plain[1].timeMs)
        assertEquals("后发的弹幕", plain[1].text)

        val deflated = deflateRaw(xml.toByteArray(Charsets.UTF_8))
        val parsedDeflated = parseBilibiliDanmakuXml(deflated)
        assertEquals(plain, parsedDeflated)
    }

    @Test
    fun signWbiParamsProducesDeterministicRidAndStripsReservedChars() {
        val signed = signBilibiliWbiParams(
            params = mapOf("mid" to "12345", "order" to "pubdate", "pn" to "1"),
            imgKey = "7cd084941338484aae1ad9425b84077c",
            subKey = "4932caff0ff746eab6f01bf08b70ac45",
            wtsSeconds = 1_700_000_000L,
        )
        assertEquals("pubdate", signed["order"])
        assertEquals("1700000000", signed["wts"])
        assertTrue(signed["w_rid"]?.matches(Regex("[0-9a-f]{32}")) == true)
    }

    @Test
    fun formatBiliCountFormatsTenThousands() {
        assertEquals("", formatBiliCount(0L))
        assertEquals("999", formatBiliCount(999L))
        assertEquals("1.2万", formatBiliCount(12_345L))
    }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }
}
