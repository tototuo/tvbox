package com.tvbox.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvbox.app.data.DefaultLiveDanmakuClient
import com.tvbox.app.domain.LiveDanmakuClient
import com.tvbox.app.domain.LiveDanmakuMessage
import kotlinx.coroutines.isActive

private data class ActiveDanmaku(
    val id: Long,
    val text: String,
    val colorArgb: Int,
    val track: Int,
    val textWidthPx: Float,
    val speedPxPerSec: Float,
    var xPx: Float,
)

/**
 * 轻量级 TV 滚动弹幕层：单 Canvas + 复用 Android Paint（白/彩字 + 黑描边），
 * 仅占画面上方约 36%（5 条防重叠轨道），高峰自动丢弃溢出弹幕，低内存/低 CPU 占用。
 */
@Composable
internal fun LiveDanmakuOverlay(
    site: String,
    roomId: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    client: LiveDanmakuClient = remember { DefaultLiveDanmakuClient() },
) {
    if (!enabled || !client.supports(site) || roomId.isBlank()) return

    val density = LocalDensity.current
    val textSizePx = with(density) { 21.sp.toPx() }
    val topPaddingPx = with(density) { 22.dp.toPx() }
    val trackHeightPx = with(density) { 34.dp.toPx() }
    val minGapPx = with(density) { 48.dp.toPx() }

    val fillPaint = remember(textSizePx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            style = Paint.Style.FILL
        }
    }
    val strokePaint = remember(textSizePx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            style = Paint.Style.STROKE
            strokeWidth = textSizePx * 0.14f
            strokeJoin = Paint.Join.ROUND
            color = 0xCC000000.toInt()
        }
    }

    val activeItems = remember(site, roomId) { mutableStateListOf<ActiveDanmaku>() }
    var viewportWidthPx by remember { mutableLongStateOf(0L) }
    var frameTick by remember { mutableLongStateOf(0L) }

    LaunchedEffect(site, roomId, enabled) {
        activeItems.clear()
        client.observeRoom(site, roomId).collect { msg ->
            val widthPx = viewportWidthPx.toFloat()
            if (widthPx <= 0f) return@collect
            if (activeItems.size >= MAX_ACTIVE_DANMAKU) return@collect
            val text = msg.text.take(MAX_DANMAKU_CHARS)
            val textWidth = fillPaint.measureText(text)
            val speed = (widthPx + textWidth) / DANMAKU_DURATION_SECONDS
            val track = pickAvailableTrack(activeItems, widthPx, textWidth, speed, minGapPx)
            if (track >= 0) {
                activeItems += ActiveDanmaku(
                    id = msg.id,
                    text = text,
                    colorArgb = (0xE6 shl 24) or (msg.colorRgb and 0x00FFFFFF),
                    track = track,
                    textWidthPx = textWidth,
                    speedPxPerSec = speed,
                    xPx = widthPx,
                )
            }
        }
    }

    LaunchedEffect(site, roomId, enabled) {
        var lastNanos = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (lastNanos != 0L && activeItems.isNotEmpty()) {
                    val dtSec = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    val iterator = activeItems.listIterator()
                    while (iterator.hasNext()) {
                        val item = iterator.next()
                        item.xPx -= item.speedPxPerSec * dtSec
                        if (item.xPx + item.textWidthPx < 0f) {
                            iterator.remove()
                        }
                    }
                    frameTick = now
                }
                lastNanos = now
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        // 读取 frameTick 触发按帧重绘
        frameTick
        val width = size.width
        if (width > 0f && viewportWidthPx != width.toLong()) {
            viewportWidthPx = width.toLong()
        }
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val fontMetrics = fillPaint.fontMetrics
        val baselineOffset = -fontMetrics.ascent
        for (index in 0 until activeItems.size) {
            val item = activeItems[index]
            val y = topPaddingPx + item.track * trackHeightPx + baselineOffset
            if (y > size.height * MAX_AREA_FRACTION) continue
            nativeCanvas.drawText(item.text, item.xPx, y, strokePaint)
            fillPaint.color = item.colorArgb
            nativeCanvas.drawText(item.text, item.xPx, y, fillPaint)
        }
    }
}

private fun pickAvailableTrack(
    active: List<ActiveDanmaku>,
    viewportWidth: Float,
    newWidth: Float,
    newSpeed: Float,
    minGap: Float,
): Int {
    for (track in 0 until DANMAKU_TRACK_COUNT) {
        var rightmost: ActiveDanmaku? = null
        for (item in active) {
            if (item.track == track && (rightmost == null || item.xPx > rightmost.xPx)) {
                rightmost = item
            }
        }
        if (rightmost == null) return track
        val tailX = rightmost.xPx + rightmost.textWidthPx
        if (tailX + minGap > viewportWidth) continue
        // 避免更长（更快）的新弹幕在中途追尾前一条
        if (newSpeed > rightmost.speedPxPerSec) {
            val remainingTime = (rightmost.xPx + rightmost.textWidthPx) / rightmost.speedPxPerSec
            val catchUpDistance = (newSpeed - rightmost.speedPxPerSec) * remainingTime
            if (viewportWidth - tailX - minGap < catchUpDistance) continue
        }
        return track
    }
    return -1
}

private const val DANMAKU_TRACK_COUNT = 5
private const val DANMAKU_DURATION_SECONDS = 9.5f
private const val MAX_ACTIVE_DANMAKU = 30
private const val MAX_DANMAKU_CHARS = 48
private const val MAX_AREA_FRACTION = 0.42f
