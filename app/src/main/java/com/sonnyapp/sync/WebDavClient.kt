package com.sonnyapp.sync

import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 极简 WebDAV 客户端：只做「建目录 + PUT」这两件归档必需的事。
 *
 * 为什么是 WebDAV 而不是 SMB：
 *  - SMB 要额外拉 jcifs-ng（约 1 MB），还要自己处理 NTLM 握手；
 *  - 飞牛 NAS / 群晖 / Nextcloud 全都自带 WebDAV，一个 PUT 就能落盘；
 *  - 纯 HTTP，走的是**默认网络**（不是相机那条），可以在连相机热点时
 *    切到移动数据上传 —— 这正好绕开「相机热点没有外网」的死结。
 *
 * ## 关于流式上传
 *
 * 早期版本把整个文件读成 ByteArray 再 PUT。单张 JPEG 几 MB 无所谓，
 * 但队列里出现一段 4K 视频（或用户手动塞了个大文件）时，200 MB 的
 * byte[] 加上 HttpURLConnection 内部再复制一份，直接就是 OOM。
 * 现在改成「先问长度 → 固定长度流式写」，内存占用恒定 64 KB。
 *
 * ## 关于重试
 *
 * 弱网下最恼人的不是失败，而是**明明能成功却被记成失败**。
 * 超时、连接被重置、502/503/504 这类都是「再试一次多半就好」的错误，
 * 这里在单次调用内部重试 [MAX_ATTEMPTS] 次；4xx（除 408/429）是
 * 配置或权限问题，重试没有意义，立刻返回让用户看到真实原因。
 *
 * ## 不做断点续传
 *
 * 单张照片几 MB，弱网重传一次比实现 Range 协商更划算；
 * 失败次数记在队列里，超过阈值就暂停并显示原因（永不自动丢弃）。
 */
class WebDavClient(
    baseUrl: String,
    user: String,
    pass: String,
) {
    private val base = baseUrl.trim().trimEnd('/')

    private val auth: String? =
        if (user.isEmpty() && pass.isEmpty()) null
        else "Basic " + Base64.encodeToString(
            (user + ":" + pass).toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )

    @Volatile
    var lastError: String? = null
        private set

    /** 最近一次 PUT 是否因为「服务器要跳转」失败 —— UI 据此提示改 https。 */
    @Volatile
    var sawRedirect: Boolean = false
        private set

    /**
     * 确保远程目录存在（逐级 MKCOL）。
     *
     * 201 = 创建成功，405 = 已存在（RFC 4918 正解），
     * 某些服务器（老版本群晖）对已存在目录返回 403，也按成功处理 ——
     * 因为下一步的 PUT 会给出真正的答案，没必要在这里替服务器下结论。
     * 409 表示父目录不存在，递归到这里通常意味着账号没有写权限。
     */
    fun ensureDir(remoteDir: String): Boolean {
        val segments = remoteDir.trim('/').split('/').filter { it.isNotEmpty() }
        var path = base
        for (seg in segments) {
            path = path + "/" + encode(seg)
            val status = try {
                val c = open(path, "MKCOL")
                val s = c.responseCode
                c.disconnect()
                s
            } catch (e: Exception) {
                lastError = "建目录失败：" + describe(e)
                return false
            }
            if (status !in 200..299 && status != 405 && status != 403) {
                lastError = when {
                    status == 409 -> "建目录失败 HTTP 409（上级目录不存在或没有写权限）"
                    status == 401 -> "建目录失败 HTTP 401（检查用户名/密码）"
                    status >= 300 && status < 400 ->
                        "建目录被跳转 HTTP " + status + "（把地址改成 https，或补上正确的子目录）"
                    else -> "建目录失败 HTTP " + status + "（" + remoteDir + "）"
                }
                return false
            }
        }
        return true
    }

    /** 上传一个内存中的字节数组。返回 HTTP 状态码，异常时返回 -1。 */
    fun put(remotePath: String, bytes: ByteArray, mime: String): Int =
        putStream(remotePath, bytes.size.toLong(), mime) { java.io.ByteArrayInputStream(bytes) }

    /**
     * 流式上传。
     *
     * @param length  文件字节数；<= 0 表示未知，走 chunked 模式
     * @param opener  每次尝试都重新打开一次流 —— 重试时旧流已经废了，
     *                复用同一个 InputStream 会直接抛 "stream closed"
     *
     * 返回 HTTP 状态码；异常或重试耗尽返回 -1。
     */
    fun putStream(
        remotePath: String,
        length: Long,
        mime: String,
        opener: () -> InputStream?,
    ): Int {
        sawRedirect = false
        val url = base + "/" + remotePath.trim('/').split('/').filter { it.isNotEmpty() }
            .joinToString("/") { encode(it) }

        var attempt = 0
        var lastStatus = -1
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            val result = try {
                val c = open(url, "PUT")
                c.doOutput = true
                c.setRequestProperty("Content-Type", mime)
                if (length > 0) c.setFixedLengthStreamingMode(length)
                else c.setChunkedStreamingMode(64 * 1024)

                val src = opener() ?: run {
                    c.disconnect()
                    lastError = "打不开本地文件"
                    return -1
                }
                src.use { input ->
                    c.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                }
                val status = c.responseCode
                val body = if (status !in 200..299) readError(c) else ""
                c.disconnect()
                Outcome(status, body)
            } catch (e: Exception) {
                Outcome(-1, describe(e))
            }

            lastStatus = result.status
            if (result.status in 200..299) {
                lastError = null
                return result.status
            }

            // 跳转：PUT + 流式输出时 HttpURLConnection 不会自动跟随，必须明确告诉用户改地址
            if (result.status in 300..399) {
                sawRedirect = true
                lastError = "服务器要求跳转 HTTP " + result.status +
                    "（把地址改成 https:// 开头，或去掉多余的子路径）"
                return result.status
            }

            // 4xx 是配置/权限问题，重试没意义（408 超时和 429 限流例外）
            val retriable = result.status == -1 ||
                result.status == 408 ||
                result.status == 429 ||
                result.status >= 500
            lastError = when {
                result.status == -1 -> "上传失败：" + result.body
                else -> "上传失败 HTTP " + result.status + " " + result.body
            }
            if (!retriable) {
                Log.w(TAG, "put not retriable, status=" + result.status)
                return result.status
            }
            if (attempt < MAX_ATTEMPTS) {
                Log.w(TAG, "put retry " + attempt + "/" + MAX_ATTEMPTS + " (" + result.status + ")")
                try {
                    Thread.sleep(RETRY_DELAY_MS * attempt)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return result.status
                }
            }
        }
        Log.w(TAG, "put gave up after " + MAX_ATTEMPTS + " attempts, last=" + lastStatus)
        return lastStatus
    }

    /**
     * 探测服务器是否可达、凭据是否有效、能不能写。
     *
     * 三步降级，因为现实里的 WebDAV 实现差异很大：
     *  1. PROPFIND 根路径 —— 标准做法，最快；
     *  2. 服务器禁用了 PROPFIND（返回 405/501）时，用 OPTIONS 看是否允许 PUT；
     *  3. 再不行就用 MKCOL 建一个真实目录 —— 能建就说明凭据和写权限都对。
     *
     * 返回 null 表示通；否则是一句人能看懂的原因。
     */
    fun probe(probeDir: String = "SonnyLink"): String? {
        // 1. PROPFIND
        val pf = tryOnce {
            val c = open(base + "/", "PROPFIND")
            c.setRequestProperty("Depth", "0")
            val s = c.responseCode
            c.disconnect()
            s
        }
        when {
            pf == null -> return lastError ?: "连不上服务器"
            pf in 200..299 -> return null
            pf == 401 || pf == 403 -> return "认证失败 HTTP " + pf + "（检查用户名/密码）"
            pf == 404 -> return "路径不存在 HTTP 404（检查地址里的目录是否正确）"
            pf in 300..399 -> return "服务器要求跳转 HTTP " + pf + "（把地址改成 https:// 开头）"
            // 405/501 是「服务器不支持这个方法」，不代表配置错，继续降级
            pf != 405 && pf != 501 -> return "服务器返回 HTTP " + pf
        }

        // 2. OPTIONS：看是否允许 PUT
        val opt = tryOnce {
            val c = open(base + "/", "OPTIONS")
            val s = c.responseCode
            val allow = c.getHeaderField("Allow") ?: c.getHeaderField("DAV") ?: ""
            c.disconnect()
            if (s in 200..299 && !allow.contains("PUT", true) && allow.contains("GET", true)) {
                // 明确列出了 Allow 却没有 PUT —— 这就是只读挂载
                498
            } else {
                s
            }
        }
        when {
            opt == null -> return lastError ?: "连不上服务器"
            opt == 401 || opt == 403 -> return "认证失败 HTTP " + opt + "（检查用户名/密码）"
            opt == 498 -> return "服务器不允许写入（Allow 里没有 PUT），检查该目录的权限"
            opt == 404 -> return "路径不存在 HTTP 404（检查地址里的目录是否正确）"
            opt in 200..299 -> return null
            opt != 405 && opt != 501 -> return "服务器返回 HTTP " + opt
        }

        // 3. 直接建探测目录
        return if (ensureDir(probeDir)) null else (lastError ?: "服务器无响应")
    }

    /** 跑一个探测请求，网络层异常返回 null 并把原因写进 lastError。 */
    private fun tryOnce(block: () -> Int): Int? = try {
        block()
    } catch (e: Exception) {
        lastError = "连不上：" + describe(e)
        null
    }

    private fun open(url: String, method: String, connectMs: Int = CONNECT_TIMEOUT_MS): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = connectMs
        c.readTimeout = READ_TIMEOUT_MS
        // PUT 用流式输出时跟随跳转本来就不生效，索性自己处理，避免出现半截写入
        c.instanceFollowRedirects = false
        c.useCaches = false
        auth?.let { c.setRequestProperty("Authorization", it) }
        return c
    }

    private fun readError(c: HttpURLConnection): String = try {
        val out = ByteArrayOutputStream()
        c.errorStream?.use { s ->
            val buf = ByteArray(512)
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() > 400) break
            }
        }
        out.toString("UTF-8").replace("\n", " ").replace("\r", " ").trim().take(120)
    } catch (e: Exception) {
        ""
    }

    /**
     * 把异常翻成一句人话。
     *
     * 弱网下最常见的是超时和连接重置，直接把 "java.net.SocketTimeoutException"
     * 甩给用户没有意义 —— 用户需要知道的是「网不好，会重试」还是「地址错了」。
     */
    private fun describe(e: Throwable): String {
        val m = e.message ?: ""
        return when {
            e is java.net.SocketTimeoutException -> "连接超时（网络太慢或地址不可达）"
            e is java.net.UnknownHostException -> "找不到主机（检查地址拼写 / DNS）"
            e is java.net.ConnectException -> "连接被拒绝（端口没开或服务没启动）"
            e is javax.net.ssl.SSLException -> "TLS 握手失败（https 证书不被信任）"
            m.contains("ECONNRESET", true) || m.contains("reset by peer", true) -> "连接被重置"
            m.contains("EPIPE", true) || m.contains("Broken pipe", true) -> "连接中断"
            m.isNotEmpty() -> m
            else -> e.javaClass.simpleName
        }
    }

    /** 路径片段编码：文件名里可能有中文或空格。 */
    private fun encode(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private class Outcome(val status: Int, val body: String)

    companion object {
        private const val TAG = "WebDavClient"
        private const val CONNECT_TIMEOUT_MS = 12000
        private const val READ_TIMEOUT_MS = 45000
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 800L
    }
}
