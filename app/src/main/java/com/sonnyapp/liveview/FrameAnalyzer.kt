package com.sonnyapp.liveview

import android.graphics.Bitmap

/**
 * 取景画面的统计：亮度直方图、RGB 直方图、波形图 / RGB Parade。
 *
 * ## 为什么放在取景线程上算，而不是在 UI 层
 *
 * 取景帧的 Bitmap 是**复用**的（引擎用 inBitmap 反复解码到同一块内存），
 * UI 线程拿到的引用随时可能被下一帧改写。要么每帧复制一份（17fps × 1MB = 每秒 17MB 垃圾），
 * 要么就在持有它的线程上算完再发结果。这里选后者。
 *
 * ## 降采样
 *
 * 640x424 = 27 万像素，全量统计每帧约 3~5 ms，会直接吃掉取景线程的空闲。
 * 隔点采样（每 2 像素取 1）后样本约 6.8 万，统计耗时降到 1 ms 以内，
 * 而直方图/波形图的**形态**完全不受影响 —— 它们只看分布，不看总像素数。
 *
 * ## 波形图的坐标约定
 *
 * 数组下标 = level * [WAVE_COLS] + col：
 *   - level 0..255 是亮度/通道电平，作图时**0 在底部**
 *   - col 0..(WAVE_COLS-1) 是画面从左到右的列
 * 这样一维数组能直接按行连续写入，缓存友好。
 */
object FrameAnalyzer {

    /** 波形图的水平分辨率。128 列足够看清分布，再多就是浪费。 */
    const val WAVE_COLS = 128

    /** 波形图的电平分辨率 */
    const val WAVE_ROWS = 256

    /** 复用采样缓冲，避免每次分配。只在取景线程访问。 */
    private var pixels = IntArray(0)

    /**
     * 统计亮度直方图，写进 [out]（长度必须为 256，会被先清零）。
     *
     * 亮度用 BT.601 系数：人眼对绿最敏感，这与相机测光的口径一致。
     */
    fun lumaHistogram(bmp: Bitmap, out: IntArray) {
        if (out.size != 256 || bmp.isRecycled) return
        java.util.Arrays.fill(out, 0)
        val px = loadPixels(bmp) ?: return
        val w = bmp.width
        val h = bmp.height
        val step = stepFor(w * h)

        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                out[lumaOf(px[row + x])]++
                x += step
            }
            y += step
        }
    }

    /**
     * RGB 三通道直方图。
     *
     * 与亮度直方图分开统计而不是一次算完：两者很少同时开着，
     * 合在一起会让"只开亮度"也付出三倍代价。
     */
    fun rgbHistogram(bmp: Bitmap, r: IntArray, g: IntArray, b: IntArray) {
        if (r.size != 256 || g.size != 256 || b.size != 256 || bmp.isRecycled) return
        java.util.Arrays.fill(r, 0)
        java.util.Arrays.fill(g, 0)
        java.util.Arrays.fill(b, 0)
        val px = loadPixels(bmp) ?: return
        val w = bmp.width
        val h = bmp.height
        val step = stepFor(w * h)

        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                val c = px[row + x]
                r[(c shr 16) and 0xFF]++
                g[(c shr 8) and 0xFF]++
                b[c and 0xFF]++
                x += step
            }
            y += step
        }
    }

    /**
     * 波形图。`channel` 为 -1 表示亮度，0/1/2 表示 R/G/B。
     *
     * [out] 从 [offset] 开始的一段必须能放下 [WAVE_COLS] * [WAVE_ROWS] 个 int，
     * 这段会被先清零（只清这一段）。
     *
     * 为什么要 offset 而不是给每个通道一个数组：RGB Parade 要三份波形，
     * 分成三个数组意味着三倍的对象开销和三倍的引用切换；
     * 放进一个连续数组里，切帧时只需交换**一个**引用，天然三通道同步。
     */
    fun waveform(bmp: Bitmap, out: IntArray, offset: Int = 0, channel: Int = -1) {
        val need = WAVE_COLS * WAVE_ROWS
        if (out.size < offset + need || bmp.isRecycled) return
        java.util.Arrays.fill(out, offset, offset + need, 0)
        val px = loadPixels(bmp) ?: return
        val w = bmp.width
        val h = bmp.height
        val step = stepFor(w * h)

        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                val c = px[row + x]
                val level = when (channel) {
                    -1 -> lumaOf(c)
                    0 -> (c shr 16) and 0xFF
                    1 -> (c shr 8) and 0xFF
                    else -> c and 0xFF
                }
                val col = (x * WAVE_COLS) / w
                out[offset + level * WAVE_COLS + col]++
                x += step
            }
            y += step
        }
    }

    /** 直方图的峰值（用于纵向归一化）。 */
    fun peak(bins: IntArray): Int {
        var m = 0
        for (v in bins) if (v > m) m = v
        return m
    }

    /** 波形图的峰值（用于亮度归一化）。 */
    fun wavePeak(density: IntArray): Int = peak(density)

    // ---------------------------------------------------------------- 内部

    private fun loadPixels(bmp: Bitmap): IntArray? {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val need = w * h
        if (pixels.size != need) pixels = IntArray(need)
        return try {
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            pixels
        } catch (e: Exception) {
            null
        }
    }

    private fun stepFor(pixelCount: Int): Int = if (pixelCount > 120_000) 2 else 1

    /** (0.299R + 0.587G + 0.114B)，定点运算后落在 0..255。 */
    private fun lumaOf(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }
}
