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
 * ## 为什么只有一个 analyze 入口
 *
 * 1.2.0 里直方图和波形是各自独立的方法，每个都自己 getPixels() 一遍。
 * 同时打开亮度直方图 + RGB 直方图 + RGB Parade 时，一次刷新要
 * **5 次全图拷贝 + 5 遍遍历**（640×424 每遍约 1MB）。现在合并成一趟：
 * 一次 getPixels、一次像素循环，全部指标顺手算完。
 *
 * ## 波形图的坐标约定
 *
 * 数组下标 = 通道段偏移 + level * [WAVE_COLS] + col：
 *   - level 0..255 是亮度/通道电平，作图时**0 在底部**
 *   - col 0..(WAVE_COLS-1) 是画面从左到右的列
 *   - 通道段：0 = 亮度（WAVEFORM）或 R（PARADE），1 = G，2 = B
 */
object FrameAnalyzer {

    /** 波形图的水平分辨率。128 列足够看清分布，再多就是浪费。 */
    const val WAVE_COLS = 128

    /** 波形图的电平分辨率 */
    const val WAVE_ROWS = 256

    /** 波形数据的总长度（3 个通道连续存放） */
    const val WAVE_CHANNELS = 3

    /** 单段波形的 int 数量 */
    const val WAVE_SEG = WAVE_COLS * WAVE_ROWS

    /** 一份完整的波形容器长度 */
    const val WAVE_TOTAL = WAVE_SEG * WAVE_CHANNELS

    /** 复用采样缓冲，避免每次分配。只在取景线程访问。 */
    private var pixels = IntArray(0)

    /**
     * 一次取像素，算出被请求的全部指标。
     *
     * @param lumaOut  长度 256；传 null 表示不算亮度直方图
     * @param rgbOut   长度 768（R/G/B 各 256）；传 null 表示不算
     * @param waveOut  长度 [WAVE_TOTAL]；传 null 表示不算波形
     * @param meter    [MeterMode.WAVEFORM] 只填通道 0（亮度）；
     *                 [MeterMode.PARADE] 填通道 0/1/2（R/G/B）
     * @param peaksOut 长度 3；写入各通道峰值
     *
     * 三项全 null 时直接返回，不碰像素 —— 用户没开辅助就不该有开销。
     */
    fun analyze(
        bmp: Bitmap,
        lumaOut: IntArray?,
        rgbOut: IntArray?,
        waveOut: IntArray?,
        meter: MeterMode,
        peaksOut: IntArray?,
    ) {
        if (bmp.isRecycled) return
        val wantWave = waveOut != null && meter != MeterMode.OFF
        if (lumaOut == null && rgbOut == null && !wantWave) return

        if (lumaOut != null && lumaOut.size >= 256) java.util.Arrays.fill(lumaOut, 0, 256, 0)
        if (rgbOut != null && rgbOut.size >= 768) java.util.Arrays.fill(rgbOut, 0, 768, 0)

        val parade = wantWave && meter == MeterMode.PARADE
        val waveLen = if (parade) WAVE_TOTAL else WAVE_SEG
        // 波形缓冲由调用方提供且必须是复用的（双缓冲），这里只负责清零后填充。
        // 尺寸不对说明调用方传错了数组 —— 直接放弃，不要越界写。
        val wave: IntArray? = if (wantWave) {
            val w: IntArray = waveOut
            if (w.size < waveLen) return
            java.util.Arrays.fill(w, 0, waveLen, 0)
            w
        } else {
            null
        }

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
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // (0.299R + 0.587G + 0.114B)，定点运算后落在 0..255
                val luma = (r * 77 + g * 150 + b * 29) shr 8

                if (lumaOut != null) lumaOut[luma]++
                if (rgbOut != null) {
                    rgbOut[r]++
                    rgbOut[256 + g]++
                    rgbOut[512 + b]++
                }
                if (wave != null) {
                    val col = (x * WAVE_COLS) / w
                    if (parade) {
                        // Parade 三段就是 R / G / B，按电平落行
                        wave[r * WAVE_COLS + col]++
                        wave[WAVE_SEG + g * WAVE_COLS + col]++
                        wave[WAVE_SEG * 2 + b * WAVE_COLS + col]++
                    } else {
                        wave[luma * WAVE_COLS + col]++
                    }
                }
                x += step
            }
            y += step
        }

        if (wantWave && peaksOut != null && wave != null) {
            if (parade) {
                for (ch in 0 until WAVE_CHANNELS) {
                    peaksOut[ch] = peak(wave, ch * WAVE_SEG, WAVE_SEG)
                }
            } else {
                peaksOut[0] = peak(wave, 0, WAVE_SEG)
            }
        }
    }

    /** 直方图的峰值（用于纵向归一化）。 */
    fun peak(bins: IntArray): Int {
        var m = 0
        for (v in bins) if (v > m) m = v
        return m
    }

    /** 指定区间内的峰值。 */
    fun peak(arr: IntArray, offset: Int, length: Int): Int {
        var m = 0
        val end = minOf(offset + length, arr.size)
        var i = offset
        while (i < end) {
            if (arr[i] > m) m = arr[i]
            i++
        }
        return m
    }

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
}
