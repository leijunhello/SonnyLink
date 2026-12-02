package com.sonnyapp.camera

/**
 * 相机存储卡状态。
 *
 * 只保留"拍摄时真的会看"的三项：还能拍多少张、剩多少空间、卡总容量。
 * 相机不报告时整个对象为 null，界面就不显示 —— 显示 0 张比不显示更容易误导。
 */
data class StorageInfo(
    /** 当前画质设置下卡内还能拍多少张 */
    val remainingImages: Int,
    /** 剩余字节数；相机不报时为 0 */
    val availableBytes: Long,
    /** 卡总容量；相机不报时为 0 */
    val totalBytes: Long,
) {
    /** "还剩 1234 张" —— 空间信息缺失时只报张数。 */
    fun summary(): String {
        val sb = StringBuilder()
        sb.append("剩 ").append(remainingImages).append(" 张")
        if (totalBytes > 0) {
            sb.append("  ")
            sb.append(gb(availableBytes)).append('/').append(gb(totalBytes)).append("G")
        }
        return sb.toString()
    }

    private fun gb(bytes: Long): String =
        String.format(java.util.Locale.US, "%.0f", bytes / 1024.0 / 1024.0 / 1024.0)
}
