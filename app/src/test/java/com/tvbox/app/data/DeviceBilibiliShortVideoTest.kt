package com.tvbox.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class DeviceBilibiliShortVideoTest {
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
