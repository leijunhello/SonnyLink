package com.sonnyapp.diag

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地崩溃记录（环形缓冲）。
 *
 * ## 为什么它不违反"不收集日志"的承诺
 *
 * 这里写的文件**只在应用私有目录**（/data/data/com.sonnyapp/files/crash/），
 * 不联网、不上传、没有任何后台传输路径。它唯一的作用是：
 * 下次启动时如果发现上次是崩溃退出的，能在诊断页里把堆栈给用户看，
 * 由用户自己决定要不要复制出来。
 *
 * 不做这件事的后果是：相机 App 在真机上偶发闪退，用户只能说"它闪退了"，
 * 而 MIUI 的日志抓取门槛很高，等于完全无法定位。
 *
 * ## 环形策略
 *
 * 单个文件超过 [MAX_BYTES] 就滚动成 .1，最多保留 [MAX_FILES] 份。
 * 上限合计 256 KB —— 不会因为崩溃循环把手机存储写满。
 */
object CrashLog {

    private const val DIR = "crash"
    private const val FILE = "crash.log"
    private const val MAX_BYTES = 64 * 1024
    private const val MAX_FILES = 4

    private var installed = false

    /** 应用启动时调用一次。重复调用无副作用。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                write(app, thread, error)
            } catch (e: Exception) {
                // 记不下来也不能二次崩溃 —— 否则用户看到的是"闪退两次"
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 最近一次崩溃的文本（含时间与设备信息）。没有就返回空串。 */
    fun lastCrash(context: Context): String {
        val f = File(File(context.filesDir, DIR), FILE)
        if (!f.exists()) return ""
        return try {
            // 只取最后 8 KB：够看堆栈头部，又不会把面板塞满
            val text = f.readText()
            if (text.length <= 8192) text else text.substring(text.length - 8192)
        } catch (e: Exception) {
            ""
        }
    }

    fun clear(context: Context) {
        val dir = File(context.filesDir, DIR)
        try {
            dir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val dir = File(context.filesDir, DIR)
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, FILE)
        rotateIfNeeded(dir, file)

        val sw = StringWriter()
        PrintWriter(sw).use { error.printStackTrace(it) }

        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val head = StringBuilder()
            .append("\n=== ").append(ts).append(" ===\n")
            .append("线程 : ").append(thread.name).append('\n')
            .append("机型 : ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append("  Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            .append(sw.toString())
            .append('\n')
            .toString()

        file.appendText(head)
    }

    private fun rotateIfNeeded(dir: File, file: File) {
        if (!file.exists() || file.length() < MAX_BYTES) return
        // 从最老的开始往后挪：.3 -> .4 ... crash.log -> .1
        for (i in MAX_FILES - 1 downTo 1) {
            val src = File(dir, "$FILE.$i")
            if (src.exists()) {
                val dst = File(dir, "$FILE.${i + 1}")
                if (i + 1 >= MAX_FILES) src.delete() else src.renameTo(dst)
            }
        }
        file.renameTo(File(dir, "$FILE.1"))
    }
}
