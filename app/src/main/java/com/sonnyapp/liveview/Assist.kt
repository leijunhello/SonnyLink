package com.sonnyapp.liveview

/**
 * 构图网格。
 *
 * 只用**画面矩形内**的线条，不画到黑边上 —— 否则「适应」模式下
 * 网格会跑到黑区里，看起来像画错了。
 */
enum class GridMode(val label: String) {
    OFF("关"),
    THIRDS("九宫"),
    GOLDEN("黄金"),
    CROSS("十字"),
    DIAGONAL("对角"),
}

/**
 * 峰值对焦强度。数值是着色器里的梯度阈值：
 * 阈值越低，被抓出来的边缘越多（也越吵）。
 */
enum class PeakingLevel(val label: String, val threshold: Float) {
    OFF("关", 0f),
    LOW("低", 0.26f),
    MID("中", 0.16f),
    HIGH("高", 0.10f),
}

/** 峰值描边颜色。默认红色 —— 画面里最不容易和真实内容混淆的颜色。 */
enum class PeakingColor(val label: String, val r: Float, val g: Float, val b: Float) {
    RED("红", 1f, 0.20f, 0.16f),
    YELLOW("黄", 1f, 0.86f, 0.15f),
    WHITE("白", 1f, 1f, 1f),
    CYAN("青", 0.15f, 0.95f, 1f),
}

/**
 * 画面遮幅（上下黑带）。
 *
 * 按「在 16:9 的画框里再套一个更宽的画框」来算：ratio 是目标画幅的宽高比，
 * 实际显示高度 = 宽度 / ratio。2.35:1 时上下各压掉一大块，
 * 用来预判宽银幕成片的构图。
 *
 * 注意：**遮幅只是视觉参考**。相机按自己设定的画幅存图，
 * 这里裁掉的区域在成片里依然存在。
 */
enum class MaskMode(val label: String, val ratio: Float) {
    OFF("关", 0f),
    R16_9("16:9", 16f / 9f),
    R4_3("4:3", 4f / 3f),
    R1_1("1:1", 1f),
    R2_35("2.35", 2.35f),
    R9_16("9:16", 9f / 16f),
}

/** 安全框 / 中心标记。 */
enum class GuideMode(val label: String) {
    OFF("关"),
    SAFE_90("安全 90%"),
    SAFE_80("安全 80%"),
    CENTER("中心十字"),
}

/**
 * 显示变换。
 *
 *  - [NORMAL] 原始画面
 *  - [MONO] 去色，只看明暗关系
 *  - [BLUE_ONLY] 只保留蓝通道的灰度 —— 广播行业用来判断蓝色背景/绿幕的纯净度
 *  - [FALSE_COLOR] 伪彩色曝光提示（近似 IRE 分区）
 */
enum class ColorMode(val label: String) {
    NORMAL("原始"),
    MONO("单色"),
    BLUE_ONLY("蓝通道"),
    FALSE_COLOR("伪彩"),
}

/** 示波器。 */
enum class MeterMode(val label: String) {
    OFF("关"),
    WAVEFORM("波形"),
    PARADE("三色"),
}

/**
 * 监看辅助的全部开关 + 当前变焦。
 *
 * 单独抽一个不可变对象，是因为它要同时喂给四个消费者：
 *  - Compose（画网格/遮幅/直方图/波形/面板）
 *  - [LiveviewRenderer]（着色器里的峰值、变焦矩形、翻转、单色、伪彩）
 *  - [LiveviewEngine]（是否需要算直方图/波形）
 * 分散成多个 Boolean 会出现「UI 关了但引擎还在算」这种半状态。
 */
data class AssistState(
    val grid: GridMode = GridMode.OFF,
    val peaking: PeakingLevel = PeakingLevel.OFF,
    val peakColor: PeakingColor = PeakingColor.RED,
    val histogram: Boolean = false,
    val rgbHistogram: Boolean = false,
    val zoom: Float = 1f,
    /** 变焦中心（图像归一化坐标）。1x 时无意义。 */
    val focusX: Float = 0.5f,
    val focusY: Float = 0.5f,
    val mask: MaskMode = MaskMode.OFF,
    val guide: GuideMode = GuideMode.OFF,
    val colorMode: ColorMode = ColorMode.NORMAL,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val meter: MeterMode = MeterMode.OFF,
) {
    val isZoomed: Boolean get() = zoom > 1.001f

    /** 需要引擎在取景线程上做像素统计吗（直方图/示波器都算） */
    val needsAnalysis: Boolean
        get() = histogram || rgbHistogram || meter != MeterMode.OFF

    /** 有任何一项辅助开着 —— 用于胶囊的高亮态。 */
    val anyActive: Boolean
        get() = grid != GridMode.OFF ||
            peaking != PeakingLevel.OFF ||
            needsAnalysis ||
            isZoomed ||
            mask != MaskMode.OFF ||
            guide != GuideMode.OFF ||
            colorMode != ColorMode.NORMAL ||
            flipH || flipV

    fun cycleGrid(): AssistState {
        val vals = GridMode.entries
        return copy(grid = vals[(grid.ordinal + 1) % vals.size])
    }

    fun cyclePeaking(): AssistState {
        val vals = PeakingLevel.entries
        return copy(peaking = vals[(peaking.ordinal + 1) % vals.size])
    }

    fun cycleMask(): AssistState {
        val vals = MaskMode.entries
        return copy(mask = vals[(mask.ordinal + 1) % vals.size])
    }

    fun cycleColorMode(): AssistState {
        val vals = ColorMode.entries
        return copy(colorMode = vals[(colorMode.ordinal + 1) % vals.size])
    }

    fun cycleMeter(): AssistState {
        val vals = MeterMode.entries
        return copy(meter = vals[(meter.ordinal + 1) % vals.size])
    }
}
