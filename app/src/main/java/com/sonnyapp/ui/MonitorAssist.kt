package com.sonnyapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonnyapp.liveview.AssistState
import com.sonnyapp.liveview.ColorMode
import com.sonnyapp.liveview.FrameAnalyzer
import com.sonnyapp.liveview.GridMode
import com.sonnyapp.liveview.GuideMode
import com.sonnyapp.liveview.MaskMode
import com.sonnyapp.liveview.MeterMode
import com.sonnyapp.liveview.PeakingColor
import com.sonnyapp.liveview.PeakingLevel
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid
import kotlin.math.sqrt

/**
 * 构图网格。
 *
 * 只画在**画面矩形内**（imgLeft..imgBottom 由渲染器按实际缩放算出）。
 * 画到整屏上的话，「适应」模式下网格会跑到上下黑边里，反而干扰构图判断。
 */
@Composable
fun GridOverlay(
    mode: GridMode,
    imgLeft: Float,
    imgTop: Float,
    imgRight: Float,
    imgBottom: Float,
    color: Color = Color(0x59FFFFFF),
) {
    if (mode == GridMode.OFF) return
    Canvas(Modifier.fillMaxSize()) {
        val l = size.width * imgLeft
        val t = size.height * imgTop
        val r = size.width * imgRight
        val b = size.height * imgBottom
        val w = r - l
        val h = b - t
        if (w <= 1f || h <= 1f) return@Canvas

        val stroke = 1.dp.toPx()

        fun vLine(f: Float) = drawLine(color, Offset(l + w * f, t), Offset(l + w * f, b), stroke)
        fun hLine(f: Float) = drawLine(color, Offset(l, t + h * f), Offset(r, t + h * f), stroke)

        when (mode) {
            GridMode.THIRDS -> {
                vLine(1f / 3f); vLine(2f / 3f)
                hLine(1f / 3f); hLine(2f / 3f)
            }

            GridMode.GOLDEN -> {
                vLine(0.382f); vLine(0.618f)
                hLine(0.382f); hLine(0.618f)
            }

            GridMode.CROSS -> {
                vLine(0.5f); hLine(0.5f)
                // 中央方框：手持对准主体时比十字线更好用
                val bw = w * 0.18f
                val bh = h * 0.18f
                drawRect(
                    color = color,
                    topLeft = Offset(l + w / 2f - bw / 2f, t + h / 2f - bh / 2f),
                    size = Size(bw, bh),
                    style = Stroke(stroke),
                )
            }

            GridMode.DIAGONAL -> {
                // 对角线构图引导：左上→右下、右上→左下，交点即黄金分割区
                drawLine(color, Offset(l, t), Offset(r, b), stroke)
                drawLine(color, Offset(r, t), Offset(l, b), stroke)
            }

            GridMode.OFF -> Unit
        }
    }
}

/**
 * 画面遮幅。
 *
 * 语义：在**当前取景画面**里再套一个 [MaskMode.ratio] 的画框，框外压黑。
 * 不是把相机画面裁掉 —— 相机会按自己的画幅存图，遮幅只是构图参考。
 *
 * 为什么按"取景画面的宽高比"再算一次而不是直接贴屏幕：
 * 「适应」模式下画面只占屏幕中间一条，遮幅必须跟着那一条走，
 * 否则黑带会跑到屏幕边缘，看起来像是画面被压扁了。
 */
@Composable
fun MaskOverlay(
    mode: MaskMode,
    imgLeft: Float,
    imgTop: Float,
    imgRight: Float,
    imgBottom: Float,
    strength: Float = 0.82f,
) {
    if (mode == MaskMode.OFF) return
    Canvas(Modifier.fillMaxSize()) {
        val l = size.width * imgLeft
        val t = size.height * imgTop
        val r = size.width * imgRight
        val b = size.height * imgBottom
        val w = r - l
        val h = b - t
        if (w <= 1f || h <= 1f) return@Canvas

        val target = mode.ratio
        if (target <= 0f) return@Canvas

        // 目标框先按宽度算；算出来比画面还高，就反过来按高度算（1:1、9:16 会遇到）
        var vw = w
        var vh = w / target
        if (vh > h) {
            vh = h
            vw = h * target
        }
        val vx = l + (w - vw) / 2f
        val vy = t + (h - vh) / 2f

        val bar = Color(0f, 0f, 0f, strength)
        // 上、下、左、右四条独立填，避免出现半像素缝隙
        if (vy > t) {
            drawRect(bar, Offset(l, t), Size(w, vy - t))
            drawRect(bar, Offset(l, vy + vh), Size(w, b - (vy + vh)))
        }
        if (vx > l) {
            drawRect(bar, Offset(l, vy), Size(vx - l, vh))
            drawRect(bar, Offset(vx + vw, vy), Size(r - (vx + vw), vh))
        }
        // 画框线：万一黑带不明显（暗场景），至少还能看见边界
        drawRect(
            color = Color(0x66FFFFFF),
            topLeft = Offset(vx, vy),
            size = Size(vw, vh),
            style = Stroke(1.dp.toPx()),
        )
    }
}

/** 安全框 / 中心标记。 */
@Composable
fun GuideOverlay(
    mode: GuideMode,
    imgLeft: Float,
    imgTop: Float,
    imgRight: Float,
    imgBottom: Float,
    color: Color = Color(0x8CFFD54A),
) {
    if (mode == GuideMode.OFF) return
    Canvas(Modifier.fillMaxSize()) {
        val l = size.width * imgLeft
        val t = size.height * imgTop
        val r = size.width * imgRight
        val b = size.height * imgBottom
        val w = r - l
        val h = b - t
        if (w <= 1f || h <= 1f) return@Canvas
        val stroke = 1.dp.toPx()

        fun inset(pct: Float) {
            val dx = w * (1f - pct) / 2f
            val dy = h * (1f - pct) / 2f
            drawRect(
                color = color,
                topLeft = Offset(l + dx, t + dy),
                size = Size(w - dx * 2f, h - dy * 2f),
                style = Stroke(stroke),
            )
        }

        when (mode) {
            GuideMode.SAFE_90 -> inset(0.90f)
            GuideMode.SAFE_80 -> {
                inset(0.90f)
                inset(0.80f)
            }
            GuideMode.CENTER -> {
                val cx = l + w / 2f
                val cy = t + h / 2f
                val arm = minOf(w, h) * 0.06f
                drawLine(color, Offset(cx - arm, cy), Offset(cx + arm, cy), stroke)
                drawLine(color, Offset(cx, cy - arm), Offset(cx, cy + arm), stroke)
            }
            GuideMode.OFF -> Unit
        }
    }
}

/**
 * 点对焦的落点方框。
 *
 * 只亮 1.5 秒 —— 相机不告诉我们焦平面在哪，这个框表示"我确实把坐标发过去了"，
 * 是"操作被接收"的凭据，不是"已经合焦"的证明。
 */
@Composable
fun FocusMarkOverlay(x: Float, y: Float, imgLeft: Float, imgTop: Float, imgRight: Float, imgBottom: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val l = size.width * imgLeft
        val t = size.height * imgTop
        val r = size.width * imgRight
        val b = size.height * imgBottom
        val w = r - l
        val h = b - t
        if (w <= 1f || h <= 1f) return@Canvas
        val cx = l + w * x.coerceIn(0f, 1f)
        val cy = t + h * y.coerceIn(0f, 1f)
        val half = 26.dp.toPx()
        val stroke = 1.5.dp.toPx()
        val c = Color(0xE6FFD54A)
        // 四角括号：比整框更不挡画面
        val seg = half * 0.55f
        drawLine(c, Offset(cx - half, cy - half), Offset(cx - half + seg, cy - half), stroke)
        drawLine(c, Offset(cx - half, cy - half), Offset(cx - half, cy - half + seg), stroke)
        drawLine(c, Offset(cx + half, cy - half), Offset(cx + half - seg, cy - half), stroke)
        drawLine(c, Offset(cx + half, cy - half), Offset(cx + half, cy - half + seg), stroke)
        drawLine(c, Offset(cx - half, cy + half), Offset(cx - half + seg, cy + half), stroke)
        drawLine(c, Offset(cx - half, cy + half), Offset(cx - half, cy + half - seg), stroke)
        drawLine(c, Offset(cx + half, cy + half), Offset(cx + half - seg, cy + half), stroke)
        drawLine(c, Offset(cx + half, cy + half), Offset(cx + half, cy + half - seg), stroke)
    }
}

/**
 * 亮度直方图。
 *
 * 纵向用**平方根**压缩：真实直方图里单峰常常占 30% 以上（大片天空、白墙），
 * 线性缩放会把其余 200 多档全压成一条平线，等于什么都没显示。
 */
@Composable
fun HistogramOverlay(bins: IntArray, peak: Int, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRoundRect(
            color = Color(0x99000000),
            cornerRadius = CornerRadius(6.dp.toPx()),
        )
        if (bins.size != 256 || peak <= 0) return@Canvas

        val w = size.width
        val h = size.height
        val pad = 2.dp.toPx()
        val usable = (h - pad * 2f).coerceAtLeast(1f)

        val path = Path()
        path.moveTo(0f, h)
        for (i in 0 until 256) {
            val x = w * i / 255f
            val ratio = (bins[i].toFloat() / peak).coerceIn(0f, 1f)
            val y = h - pad - sqrt(ratio) * usable
            path.lineTo(x, y)
        }
        path.lineTo(w, h)
        path.close()
        drawPath(path, Color(0x99EDEDF0))
        // 基线
        drawLine(Color(0x33FFFFFF), Offset(0f, h), Offset(w, h), 1f)
    }
}

/**
 * RGB 直方图：三条曲线叠在一张图上。
 *
 * 半透明叠加，重叠处自然变成混合色 —— 这正是判断白平衡偏色的方式：
 * 三条曲线分得越开，偏色越明显；几乎重合说明中性。
 */
@Composable
fun RgbHistogramOverlay(bins: IntArray, peak: Int, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRoundRect(
            color = Color(0x99000000),
            cornerRadius = CornerRadius(6.dp.toPx()),
        )
        if (bins.size != 768 || peak <= 0) return@Canvas

        val w = size.width
        val h = size.height
        val pad = 2.dp.toPx()
        val usable = (h - pad * 2f).coerceAtLeast(1f)
        val colors = intArrayOf(0xB3FF5A5A.toInt(), 0xB35AFF8A.toInt(), 0xB35A9BFF.toInt())

        for (ch in 0 until 3) {
            val base = ch * 256
            val path = Path()
            path.moveTo(0f, h)
            for (i in 0 until 256) {
                val x = w * i / 255f
                val ratio = (bins[base + i].toFloat() / peak).coerceIn(0f, 1f)
                val y = h - pad - sqrt(ratio) * usable
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(path, Color(colors[ch]))
        }
    }
}

/**
 * 波形图 / RGB Parade。
 *
 * ## 为什么要把密度图先转成 Bitmap
 *
 * 128 列 × 256 级的原始数据是 3 万多个格点。用 Canvas 逐格 drawRect 画，
 * 一帧就是三万次绘制调用，直接把 UI 线程压死。
 * 转成位图后只需要一次 drawImage —— 而且清晰度完全一样（本来就是按格点出的图）。
 *
 * ## 亮度映射
 *
 * 用 sqrt 而不是线性：波形里一条实线在某一级上可能是几百个像素，
 * 而大部分格子只有个位数。线性映射的结果是"要么全白要么全黑"。
 */
@Composable
fun WaveformOverlay(
    density: IntArray,
    peaks: IntArray,
    mode: MeterMode,
    modifier: Modifier = Modifier,
) {
    if (mode == MeterMode.OFF) return
    val image = remember(density, peaks, mode) {
        buildWaveformBitmap(density, peaks, mode)?.asImageBitmap()
    }
    Canvas(modifier) {
        drawRoundRect(
            color = Color(0x99000000),
            cornerRadius = CornerRadius(6.dp.toPx()),
        )
        val img = image ?: return@Canvas
        // 留一点内边距，否则波形会顶到面板圆角上
        val pad = 2.dp.toPx()
        drawImage(
            image = img,
            dstOffset = androidx.compose.ui.unit.IntOffset(pad.toInt(), pad.toInt()),
            dstSize = androidx.compose.ui.unit.IntSize(
                (size.width - pad * 2).toInt().coerceAtLeast(1),
                (size.height - pad * 2).toInt().coerceAtLeast(1),
            ),
        )
    }
}

private const val WAVE_COLS = FrameAnalyzer.WAVE_COLS
private const val WAVE_ROWS = FrameAnalyzer.WAVE_ROWS

/**
 * 把密度数组画成位图。
 *
 * Parade 模式下三条波形并排（红/绿/蓝），中间留两列黑分隔；
 * 波形模式下只画亮度，用中性青白色。
 *
 * 返回 null 表示数据不完整（还没算出来 / 尺寸不对），调用方直接不画。
 */
private fun buildWaveformBitmap(density: IntArray, peaks: IntArray, mode: MeterMode): Bitmap? {
    val one = WAVE_COLS * WAVE_ROWS
    if (density.size < one) return null

    val channels = if (mode == MeterMode.PARADE) 3 else 1
    val gap = if (channels == 3) 2 else 0
    val outW = WAVE_COLS * channels + gap * (channels - 1)
    val outH = WAVE_ROWS
    if (outW <= 0) return null

    val px = IntArray(outW * outH)
    val tints = intArrayOf(0xFFFF6B6B.toInt(), 0xFF6BFF9C.toInt(), 0xFF6BB5FF.toInt())

    for (ch in 0 until channels) {
        val base = ch * one
        val peak = peaks.getOrNull(ch) ?: 0
        if (peak <= 0) continue
        val tint = if (channels == 1) 0xFFB9FFE0.toInt() else tints[ch]
        val xOff = ch * (WAVE_COLS + gap)
        for (level in 0 until WAVE_ROWS) {
            // 数组里 level 0 在底部，位图第 0 行在顶部 —— 这里要翻过来
            val rowTop = WAVE_ROWS - 1 - level
            val rowBase = rowTop * outW + xOff
            val srcBase = base + level * WAVE_COLS
            for (col in 0 until WAVE_COLS) {
                val v = density[srcBase + col]
                if (v == 0) continue
                val norm = sqrt(v.toFloat() / peak).coerceIn(0f, 1f)
                val a = (norm * 255f).toInt().coerceIn(0, 255)
                // ARGB_8888：alpha 在最高字节，drawImage 会按 alpha 混合到黑底上
                px[rowBase + col] = (a shl 24) or (tint and 0x00FFFFFF)
            }
        }
    }

    return try {
        Bitmap.createBitmap(px, outW, outH, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) {
        null
    }
}

/**
 * 监看辅助面板。
 *
 * 采用「点一下切换、常驻可见当前值」的形式，而不是滑杆：
 * 拍摄中手是稳不住的，滑杆要精确拖动反而更难用。
 *
 * 面板本身可滚动：功能加到十来项后，268dp 宽 × 屏幕高度的面板放不下，
 * 不滚动就会把最下面的"截图"顶出屏幕外，用户以为没有这个功能。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoxScope.AssistPanel(
    state: AssistState,
    onGrid: () -> Unit,
    onPeaking: () -> Unit,
    onPeakColor: (PeakingColor) -> Unit,
    onMask: () -> Unit,
    onGuide: () -> Unit,
    onColorMode: () -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onMeter: () -> Unit,
    onHistogram: () -> Unit,
    onRgbHistogram: () -> Unit,
    onResetZoom: () -> Unit,
    onCapture: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.align(Alignment.TopEnd)
            .padding(top = 8.dp, end = 8.dp)
            .widthIn(max = 272.dp)
            .heightIn(max = 460.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xE6141417))
            .border(1.dp, Ink3, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("监看辅助", color = TextHi, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(
                "收起",
                color = TextMid,
                fontSize = 11.sp,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClose() },
            )
        }

        Spacer(Modifier.height(8.dp))

        Column(Modifier.verticalScroll(rememberScrollState())) {
            AssistRow(label = "网格") {
                AssistChip(state.grid.label, state.grid != GridMode.OFF, onGrid)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "峰值") {
                AssistChip(state.peaking.label, state.peaking != PeakingLevel.OFF, onPeaking)
            }

            // 颜色单独一行：峰值档位 4 颗 + 颜色 4 颗塞不进 272dp，会被裁掉
            if (state.peaking != PeakingLevel.OFF) {
                Spacer(Modifier.height(6.dp))
                AssistRow(label = "颜色") {
                    for (c in PeakingColor.entries) {
                        AssistChip(c.label, state.peakColor == c) { onPeakColor(c) }
                        Spacer(Modifier.width(4.dp))
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "遮幅") {
                AssistChip(state.mask.label, state.mask != MaskMode.OFF, onMask)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "安全框") {
                AssistChip(state.guide.label, state.guide != GuideMode.OFF, onGuide)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "显示") {
                AssistChip(state.colorMode.label, state.colorMode != ColorMode.NORMAL, onColorMode)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "翻转") {
                AssistChip("水平", state.flipH, onFlipH)
                Spacer(Modifier.width(4.dp))
                AssistChip("垂直", state.flipV, onFlipV)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "示波") {
                AssistChip(state.meter.label, state.meter != MeterMode.OFF, onMeter)
            }

            Spacer(Modifier.height(6.dp))

            AssistRow(label = "直方") {
                AssistChip("亮度", state.histogram, onHistogram)
                Spacer(Modifier.width(4.dp))
                AssistChip("RGB", state.rgbHistogram, onRgbHistogram)
            }

            Spacer(Modifier.height(8.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(
                    if (state.isZoomed) String.format("变焦 %.1f×", state.zoom) else "变焦",
                    state.isZoomed,
                ) { if (state.isZoomed) onResetZoom() }
                AssistChip("截图", false, onCapture)
            }
        }
    }
}

@Composable
private fun AssistRow(label: String, content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextLo, fontSize = 10.sp, modifier = Modifier.width(34.dp))
        content()
    }
}

/** 辅助面板里的小胶囊：比取景用的 Chip 更紧凑，字号也更小。 */
@Composable
fun AssistChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (active) Accent else Color(0x33FFFFFF))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            color = if (active) Color.White else TextMid,
            fontSize = 10.sp,
            maxLines = 1,
        )
    }
}

/**
 * 底部浮出的短提示（截图结果等）。
 *
 * 不用 Toast：系统 Toast 在 MIUI 上会出现两套样式，而且会盖住快门。
 */
@Composable
fun BoxScope.ToastPill(text: String, bottomPadding: androidx.compose.ui.unit.Dp) {
    if (text.isEmpty()) return
    Box(
        Modifier.align(Alignment.BottomCenter)
            .padding(bottom = bottomPadding)
            .clip(RoundedCornerShape(50))
            .background(Color(0xD91E1E22))
            .border(1.dp, Ink3, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = TextHi, fontSize = 11.sp)
    }
}
