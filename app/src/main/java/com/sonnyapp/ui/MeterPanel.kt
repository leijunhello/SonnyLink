package com.sonnyapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonnyapp.CameraStats
import com.sonnyapp.camera.StorageInfo
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.OkGreen
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid
import com.sonnyapp.theme.WarnAmber

/**
 * 帧率仪表盘。
 *
 * ## 为什么单独做一个面板
 *
 * 「帧率差」这句话本身没法排查：可能是相机只吐 15fps、可能是 Wi-Fi 丢包导致
 * 帧变小、可能是解码跟不上、也可能是 GPU 绘制排队。
 * 这四个数字分开摆出来，一眼就能判断是哪一段的问题，不用再靠猜。
 *
 * ## 判定口径
 *
 * 判定用的是**相对关系**而不是绝对阈值：
 *  - 解码耗时 > 帧间隔 → 解码是瓶颈（帧到了但处理不完）
 *  - 跳帧持续增长 → 绘制侧排队
 *  - 两个都不高但 fps 仍低 → 相机端就只给这么多，改 App 没用
 *
 * 这段话也直接显示在面板底部，避免用户拿着"18fps"去骂 App。
 */
@Composable
fun BoxScope.MeterPanel(
    stats: CameraStats,
    onClose: () -> Unit,
) {
    val verdict = remember(stats.fps, stats.decodeMs, stats.drawMs, stats.skipped) {
        diagnose(stats)
    }

    Column(
        Modifier.align(Alignment.BottomStart)
            .padding(start = 8.dp, bottom = 150.dp)
            .widthIn(max = 210.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xE6141417))
            .border(1.dp, Ink3, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("取景仪表", color = TextHi, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(
                "收起",
                color = TextMid,
                fontSize = 10.sp,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClose() },
            )
        }

        Spacer(Modifier.height(6.dp))

        MeterRow("帧率", String.format("%.1f fps", stats.fps), highlight = true)
        MeterRow("规格", if (stats.width > 0) stats.width.toString() + "×" + stats.height else "—")
        MeterRow("帧大小", (stats.jpegBytes / 1024).toString() + " KB")
        MeterRow("解码", stats.decodeMs.toString() + " ms")
        MeterRow("绘制", stats.drawMs.toString() + " ms")
        MeterRow("跳帧", stats.skipped.toString())
        if (stats.reconnects > 0) {
            MeterRow("重连", stats.reconnects.toString() + " 次", warn = true)
        }

        Spacer(Modifier.height(6.dp))
        Text(
            verdict.text,
            color = verdict.color,
            fontSize = 9.sp,
            lineHeight = 12.sp,
        )
    }
}

@Composable
private fun MeterRow(label: String, value: String, highlight: Boolean = false, warn: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = TextLo, fontSize = 10.sp)
        Text(
            value,
            color = when {
                warn -> WarnAmber
                highlight -> OkGreen
                else -> TextMid
            },
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private class Verdict(val text: String, val color: Color)

/**
 * 给"为什么慢"一个能落地到具体环节的结论。
 *
 * 判定顺序有讲究：先看解码、再看绘制，最后才归因给相机。
 * 因为前两者是我方能改的，先排除掉才不会冤枉相机。
 */
private fun diagnose(s: CameraStats): Verdict {
    if (s.width == 0) {
        return Verdict("还没有取景帧。先确认相机停在「嵌入式智能遥控」界面。", WarnAmber)
    }
    val frameInterval = if (s.fps > 0.1f) (1000f / s.fps) else 0f
    if (frameInterval > 0f && s.decodeMs > frameInterval * 0.8f) {
        return Verdict(
            "解码耗时接近帧间隔（" + s.decodeMs + "ms / " + frameInterval.toInt() +
                "ms）—— 瓶颈在手机解码，可尝试把锐化关掉。",
            WarnAmber,
        )
    }
    if (s.drawMs > 60) {
        return Verdict(
            "绘制耗时 " + s.drawMs + "ms 偏高 —— GPU 在排队，多半是变焦倍数或峰值太吃性能。",
            WarnAmber,
        )
    }
    if (s.fps >= 14f) {
        return Verdict(
            "帧率正常。这台相机的取景上限就在 15fps 左右，不是 App 拖慢的。",
            OkGreen,
        )
    }
    if (s.fps >= 8f) {
        return Verdict(
            "帧率偏低但链路没有明显瓶颈 —— 多半是 Wi-Fi 信号弱或相机端降帧。",
            WarnAmber,
        )
    }
    return Verdict(
        "帧率很低，但解码和绘制都不慢 —— 相机端只吐这么多，改 App 没用。" +
            "靠近相机、减少中间遮挡通常能改善。",
        WarnAmber,
    )
}

/**
 * 顶部状态条要显示的一行：存储 + 电量。
 *
 * 任何一项读不到就不占位 —— 显示"电量 —"没有意义，用户会以为是 App 坏了。
 */
fun statusLine(storage: StorageInfo?, battery: Int?): String {
    val parts = ArrayList<String>(3)
    if (storage != null) parts.add(storage.summary())
    if (battery != null) parts.add("电量 " + battery + "%")
    return parts.joinToString("  ·  ")
}

/**
 * 参数盘：把 ISO / 快门 / 光圈 / 对焦模式 摆成大字号。
 *
 * ## 为什么"能调的才给按钮"
 *
 * a6000/a6300 的 setIsoSpeedRate / setShutterSpeed / setFNumber 通常在
 * getAvailableApiList 里根本不出现 —— 也就是说**相机不让改**。
 * 这种情况下摆一个调不动的滑杆是最糟的设计：用户会以为是自己操作错了。
 * 所以这里的原则是：能写就给胶囊按钮，不能写就只用大字号显示当前值。
 *
 * 候选值来自 getEvent 的 xxxCandidates。相机不报告候选时，即使方法可写
 * 也没法知道"下一个值是什么"，同样降级为只显示。
 */
@Composable
fun BoxScope.ParamPanel(
    info: com.sonnyapp.CameraInfo,
    onIso: () -> Unit,
    onShutter: () -> Unit,
    onAperture: () -> Unit,
    onFocusMode: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.align(Alignment.TopStart)
            .padding(top = 8.dp, start = 8.dp)
            .widthIn(max = 230.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xE6141417))
            .border(1.dp, Ink3, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("参数", color = TextHi, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Text(
                "收起",
                color = TextMid,
                fontSize = 10.sp,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClose() },
            )
        }
        Spacer(Modifier.height(6.dp))

        ParamRow(
            label = "ISO",
            value = info.iso,
            editable = info.canSetIso && info.isoCandidates.isNotEmpty(),
            onClick = onIso,
        )
        ParamRow(
            label = "快门",
            value = info.shutter,
            editable = info.canSetShutter && info.shutterCandidates.isNotEmpty(),
            onClick = onShutter,
        )
        ParamRow(
            label = "光圈",
            value = if (info.fNumber.isEmpty()) "" else "f/" + info.fNumber,
            editable = info.canSetFNumber && info.fNumberCandidates.isNotEmpty(),
            onClick = onAperture,
        )
        ParamRow(
            label = "对焦",
            value = info.focusMode,
            editable = info.canSetFocusMode && info.focusModeCandidates.isNotEmpty(),
            onClick = onFocusMode,
        )
        ParamRow(
            label = "模式",
            value = info.exposureMode,
            editable = false,
            onClick = {},
        )

        if (!info.canSetIso && !info.canSetShutter && !info.canSetFNumber) {
            Spacer(Modifier.height(4.dp))
            Text(
                "这台相机的 ISO / 快门 / 光圈只读，需在机身上调整",
                color = TextLo,
                fontSize = 9.sp,
                lineHeight = 12.sp,
            )
        }
    }
}

@Composable
private fun ParamRow(label: String, value: String, editable: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = TextLo, fontSize = 10.sp)
        Box(
            Modifier.clip(RoundedCornerShape(6.dp))
                .background(if (editable) Accent else Color(0x22FFFFFF))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = editable,
                ) { onClick() }
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                if (value.isEmpty()) "—" else value,
                color = if (editable) Color.White else TextMid,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
