package com.sonnyapp.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 一条待归档记录。uri 指向已经下载到本机的文件（MediaStore 或 SAF）。
 *
 * [lastError] 与 [paused] 是两个不同的东西，别混：
 *  - lastError：最近一次失败的原因，仅用于给用户看
 *  - paused：已经失败到上限，**自动流程不再碰它**，但记录仍然留着
 *
 * 早期版本失败 5 次就直接从队列删掉。这在弱网下后果很糟：
 * 用户眼看着照片一张张"消失"，既不知道去哪了，也没法补传。
 * 现在改成永不自动丢弃，只暂停 —— 数据要么传上去，要么老实躺在队列里。
 */
data class BackupItem(
    val id: String,
    val name: String,
    val uri: String,
    val addedAt: Long,
    val tries: Int = 0,
    val lastError: String = "",
) {
    val paused: Boolean get() = tries >= BackupService.MAX_TRIES
}

data class BackupConfig(
    val url: String = "",
    val user: String = "",
    val pass: String = "",
    val dir: String = "SonnyLink",
    val auto: Boolean = false,
    /** 只下载 JPEG，跳过 RAW/视频 —— 这台相机的 DLNA 也只给 JPEG */
    val onlyJpg: Boolean = false,
    /** 归档成功后删除手机上的副本。默认关：删照片这种事不该替用户决定 */
    val deleteAfterUpload: Boolean = false,
) {
    val ready: Boolean get() = url.isNotBlank()
}

/**
 * 照片自动归档到 NAS。
 *
 * ## 为什么是「先落地、后上传」而不是「下载完立刻推」
 *
 * 手机连相机热点时**没有外网**：热点是相机自己开的 AP，只跑 DLNA/HTTP，
 * 没有任何上游出口。这时候把照片直接推到 NAS 是物理上做不到的。
 *
 * 所以流程是：
 *   1. 相机连着的当下，照片先落到本机相册；
 *   2. 扔进持久化队列（进程被杀也不会丢）；
 *   3. 一旦手机回到有外网的网络（家里的 Wi-Fi / 移动数据），队列自动上传；
 *      App 在前台时会监听网络变化，不必用户手动点。
 *
 * 队列写 filesDir/backup_queue.json，纯 JSON，不引库。
 */
object BackupService {

    private const val TAG = "BackupService"
    private const val QUEUE_FILE = "backup_queue.json"

    /** 失败到这个次数就暂停自动重试。**不是删除** —— 见 BackupItem 的说明。 */
    const val MAX_TRIES = 5

    /**
     * 单文件上限。
     *
     * 上传本身是流式的（内存恒定 64 KB），这个上限不是为了防 OOM，
     * 而是防「用户把两小时的视频塞进队列，然后在弱网里卡一整天」。
     * 超限的不删除，只暂停并写明原因，用户随时能处理。
     */
    private const val MAX_BYTES = 200L * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var app: Context? = null

    private val _items = MutableStateFlow<List<BackupItem>>(emptyList())
    val items: StateFlow<List<BackupItem>> = _items.asStateFlow()

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var listenerRegistered = false

    // ------------------------------------------------------------- 初始化

    fun init(context: Context) {
        if (app != null) return
        val c = context.applicationContext
        app = c
        _items.value = loadQueue(c)
        registerNetworkListener(c)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("sonnyapp", 0)

    fun config(): BackupConfig {
        val c = app ?: return BackupConfig()
        val p = prefs(c)
        return BackupConfig(
            url = p.getString(KEY_URL, "") ?: "",
            user = p.getString(KEY_USER, "") ?: "",
            pass = p.getString(KEY_PASS, "") ?: "",
            dir = p.getString(KEY_DIR, "SonnyLink") ?: "SonnyLink",
            auto = p.getBoolean(KEY_AUTO, false),
            onlyJpg = p.getBoolean(KEY_ONLY_JPG, false),
            deleteAfterUpload = p.getBoolean(KEY_DELETE_AFTER, false),
        )
    }

    fun saveConfig(cfg: BackupConfig) {
        val c = app ?: return
        prefs(c).edit()
            .putString(KEY_URL, cfg.url.trim())
            .putString(KEY_USER, cfg.user)
            .putString(KEY_PASS, cfg.pass)
            .putString(KEY_DIR, cfg.dir.trim())
            .putBoolean(KEY_AUTO, cfg.auto)
            .putBoolean(KEY_ONLY_JPG, cfg.onlyJpg)
            .putBoolean(KEY_DELETE_AFTER, cfg.deleteAfterUpload)
            .apply()
    }

    /** 用当前配置试连一次，返回 null 表示通。 */
    fun probe(cfg: BackupConfig): String? {
        if (!cfg.ready) return "请先填写服务器地址"
        return WebDavClient(cfg.url, cfg.user, cfg.pass)
            .probe(cfg.dir.ifBlank { "SonnyLink" })
    }

    // --------------------------------------------------------------- 入队

    /**
     * 把一张已下载的照片加入归档队列，并在有外网时立刻尝试上传。
     *
     * 文件名从 ContentResolver 查，查不到就用 URI 最后一段。
     */
    fun enqueue(context: Context, uri: String, fallbackName: String) {
        init(context)
        val c = app ?: return
        val name = queryName(c, uri) ?: fallbackName
        val item = BackupItem(
            id = UUID.randomUUID().toString(),
            name = name,
            uri = uri,
            addedAt = System.currentTimeMillis(),
        )
        _items.value = _items.value + item
        saveQueue(c, _items.value)
        Log.i(TAG, "enqueue " + name + " (队列 " + _items.value.size + ")")
        maybeAutoUpload()
    }

    private fun queryName(c: Context, uri: String): String? = try {
        c.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cur -> if (cur.moveToFirst()) cur.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    // --------------------------------------------------------------- 上传

    /** 只有存在「已验证可用」的网络时才自动上传（相机热点不算）。 */
    fun maybeAutoUpload() {
        val c = app ?: return
        if (!config().auto) return
        if (_items.value.isEmpty()) return
        if (_running.value) return
        if (!hasInternet(c)) {
            _status.value = "已排队 " + _items.value.size + " 张，等回到有网络的 Wi-Fi 再自动归档"
            return
        }
        uploadNow()
    }

    fun uploadNow() {
        startUpload(null)
    }

    /** 只传某一条（用户在队列里点"传这张"）。 */
    fun uploadOne(context: Context, id: String) {
        init(context)
        startUpload(id)
    }

    /** 把某一条的失败计数清零，让它重新进入自动队列。 */
    fun retryItem(context: Context, id: String) {
        init(context)
        val c = app ?: return
        _items.value = _items.value.map {
            if (it.id == id) it.copy(tries = 0, lastError = "") else it
        }
        saveQueue(c, _items.value)
        _status.value = "已重置重试次数"
    }

    /**
     * 上传主流程。
     *
     * @param onlyId 非空时只传这一条；为空时传全队列（跳过已暂停的）。
     */
    private fun startUpload(onlyId: String?) {
        val c = app ?: return
        if (_running.value) return
        val cfg = config()
        if (!cfg.ready) {
            _status.value = "未配置 NAS 地址"
            return
        }
        val all = _items.value
        if (all.isEmpty()) {
            _status.value = "队列为空"
            return
        }
        // 自动流程跳过暂停项；手动单条上传不看暂停（用户点了就是要传）
        val queue = if (onlyId != null) all.filter { it.id == onlyId } else all.filterNot { it.paused }
        if (queue.isEmpty()) {
            _status.value = "没有待上传的项（" + all.size + " 条已暂停，可逐条重试）"
            return
        }

        _running.value = true
        scope.launch {
            // 无论中途抛什么异常，_running 都必须复位。
            // 之前没有 finally：一旦出现未预料的异常（OOM、IllegalState），
            // _running 永远停在 true，此后所有上传都被 "已在运行" 挡掉，
            // 表现为「点了上传没反应」，重启 App 才能恢复。
            try {
                val client = WebDavClient(cfg.url, cfg.user, cfg.pass)
                val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val remoteDir = listOf(cfg.dir.trim('/'), day)
                    .filter { it.isNotEmpty() }
                    .joinToString("/")

                if (!client.ensureDir(remoteDir)) {
                    _status.value = client.lastError ?: "无法创建远程目录"
                    return@launch
                }

                var ok = 0
                var failed = 0
                for (item in queue) {
                    _status.value = "上传中 " + item.name
                    val size = sizeOf(c, item.uri)
                    if (size < 0) {
                        // 本地文件没了（用户删了照片 / SAF 授权失效）：从队列移除并说明原因
                        removeItem(c, item.id)
                        _status.value = item.name + " 已不在本机，已从队列移除"
                        continue
                    }
                    if (size > MAX_BYTES) {
                        // 单文件超限（比如误塞进来的视频）：明确暂停并说明，不偷偷丢弃
                        val msg = "文件 " + (size / 1024 / 1024) + " MB 超过单文件上限 " +
                            (MAX_BYTES / 1024 / 1024) + " MB，已暂停"
                        _items.value = _items.value.map {
                            if (it.id == item.id) {
                                it.copy(tries = MAX_TRIES, lastError = msg)
                            } else it
                        }
                        saveQueue(c, _items.value)
                        failed++
                        continue
                    }

                    val st = client.putStream(
                        remotePath = remoteDir + "/" + item.name,
                        length = size,
                        mime = mimeOf(item.name),
                    ) { openQuiet(c, item.uri) }

                    if (st in 200..299) {
                        ok++
                        removeItem(c, item.id)
                        if (cfg.deleteAfterUpload) deleteLocal(c, item.uri)
                    } else {
                        failed++
                        val msg = client.lastError ?: ("HTTP " + st)
                        val tries = item.tries + 1
                        // 注意：这里**只更新状态，不删除**
                        _items.value = _items.value.map {
                            if (it.id == item.id) it.copy(tries = tries, lastError = msg) else it
                        }
                        saveQueue(c, _items.value)
                    }
                }
                _status.value = if (failed == 0) {
                    "归档完成：成功 " + ok + " 张"
                } else {
                    "归档完成：成功 " + ok + "，失败 " + failed + "（失败的仍在队列里）"
                }
            } catch (e: Exception) {
                Log.w(TAG, "上传流程异常: " + e.message)
                _status.value = "上传中断：" + (e.message ?: e.javaClass.simpleName)
            } finally {
                _running.value = false
            }
        }
    }

    /**
     * 删掉手机上已经归档成功的副本。
     *
     * 只对 MediaStore 的 content:// 生效，且**只在用户明确打开"归档后删除"时**调用。
     * 失败一律忽略 —— 删不掉不是错误，用户手上还有照片。
     */
    private fun deleteLocal(c: Context, uri: String) {
        try {
            val u = Uri.parse(uri)
            if (u.scheme == "content") c.contentResolver.delete(u, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "删除本地副本失败: " + e.message)
        }
    }

    fun removeItem(context: Context, id: String) {
        val c = app ?: context.applicationContext
        _items.value = _items.value.filterNot { it.id == id }
        saveQueue(c, _items.value)
    }

    fun clearQueue(context: Context) {
        init(context)
        _items.value = emptyList()
        saveQueue(context.applicationContext, emptyList())
        _status.value = "队列已清空"
    }

    /**
     * 查本地文件的字节数。
     *
     * 返回 -1 表示**文件已经不在本机**（用户删了 / SAF 授权失效），
     * 调用方据此把它从队列摘掉。返回 0 表示查不到但流打得开 ——
     * 那就用 chunked 上传，照样能传上去。
     *
     * 为什么不读一遍算长度：那等于把文件整个读进内存（最多 200 MB），
     * 正是这次要避免的事。
     */
    private fun sizeOf(c: Context, uri: String): Long {
        val u = Uri.parse(uri)
        try {
            c.contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cur ->
                    if (cur.moveToFirst()) {
                        val idx = cur.getColumnIndex(OpenableColumns.SIZE)
                        if (idx >= 0 && !cur.isNull(idx)) {
                            val v = cur.getLong(idx)
                            if (v > 0) return v
                        }
                    }
                }
        } catch (e: Exception) {
            Log.w(TAG, "查询文件大小失败: " + e.message)
        }
        // SIZE 拿不到（有些 SAF provider 不给）：开一次流确认还在，长度交给 chunked
        val probe = openQuiet(c, uri) ?: return -1L
        try {
            probe.close()
        } catch (e: Exception) {
            // 关不掉不影响结论
        }
        return 0L
    }

    /** 打开本地文件流；打不开返回 null（不抛异常）。 */
    private fun openQuiet(c: Context, uri: String): InputStream? = try {
        c.contentResolver.openInputStream(Uri.parse(uri))
    } catch (e: Exception) {
        Log.w(TAG, "打开本地文件失败: " + e.message)
        null
    }

    private fun mimeOf(name: String): String = when {
        name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) -> "image/jpeg"
        name.endsWith(".mp4", true) -> "video/mp4"
        else -> "application/octet-stream"
    }

    // --------------------------------------------------------- 网络监听

    private fun hasInternet(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * 回到有外网的网络时自动补传。
     *
     * 用 registerDefaultNetworkCallback：相机热点也是「默认网络」，
     * 所以必须再用 VALIDATED 过滤 —— 热点永远拿不到 VALIDATED。
     */
    private fun registerNetworkListener(c: Context) {
        if (listenerRegistered) return
        listenerRegistered = true
        try {
            val cm = c.getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    maybeAutoUpload()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        maybeAutoUpload()
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "注册网络回调失败: " + e.message)
        }
    }

    // ---------------------------------------------------------- 持久化

    private fun queueFile(c: Context) = File(c.filesDir, QUEUE_FILE)

    private fun queueBak(c: Context) = File(c.filesDir, QUEUE_FILE + ".bak")

    /**
     * 读队列。
     *
     * 优先读主文件，坏了解析不出来再退回 `.bak`。
     * 早期版本直接 `readText()` 主文件，主文件被写坏（进程在写一半被杀）时
     * 整条队列就静默消失了 —— 用户的照片还在本机，但再也不会被补传。
     * 队列是**唯一的待办凭据**，丢了就等于丢数据，所以必须能自愈。
     */
    private fun loadQueue(c: Context): List<BackupItem> {
        val main = parseQueue(queueFile(c))
        if (main != null) return main
        val bak = parseQueue(queueBak(c))
        if (bak != null) {
            Log.w(TAG, "主队列不可用，已从备份恢复 " + bak.size + " 条")
            return bak
        }
        if (queueFile(c).exists()) {
            Log.w(TAG, "队列主文件与备份都不可解析，保留原文件不覆盖")
        }
        return emptyList()
    }

    /** 解析一个队列文件；不存在或解析失败返回 null（区别于「解析成功但为空」）。 */
    private fun parseQueue(f: File): List<BackupItem>? {
        if (!f.exists() || f.length() == 0L) return null
        return try {
            val text = f.readText()
            if (text.isBlank()) return null
            val arr = JSONArray(text)
            val out = ArrayList<BackupItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val uri = o.optString("uri")
                // 没有 uri 的记录是废记录，留着只会让 UI 一直显示一个传不动的条目
                if (uri.isBlank()) continue
                out.add(
                    BackupItem(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        uri = uri,
                        addedAt = o.optLong("addedAt"),
                        tries = o.optInt("tries"),
                        lastError = o.optString("lastError"),
                    )
                )
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "队列文件解析失败(" + f.name + "): " + e.message)
            null
        }
    }

    /**
     * 写队列：先写临时文件，落盘后再原子改名。
     *
     * `writeText` 是「截断后写」，进程在中间被杀就只剩半个 JSON，
     * 下次启动全部解析失败 —— 队列从此作废。改成 tmp + rename 之后，
     * 任何时刻被中断，主文件要么是旧的完整内容，要么是新的完整内容。
     *
     * 另外把上一版留成 `.bak`，给解析失败留一条退路。
     */
    private fun saveQueue(c: Context, list: List<BackupItem>) {
        val target = queueFile(c)
        val tmp = File(c.filesDir, QUEUE_FILE + ".tmp")
        try {
            val arr = JSONArray()
            for (it in list) {
                arr.put(
                    JSONObject().apply {
                        put("id", it.id)
                        put("name", it.name)
                        put("uri", it.uri)
                        put("addedAt", it.addedAt)
                        put("tries", it.tries)
                        put("lastError", it.lastError)
                    }
                )
            }
            val text = arr.toString()

            // 上一版留档。copyTo 失败不影响主流程。
            if (target.exists() && target.length() > 0) {
                try {
                    target.copyTo(queueBak(c), overwrite = true)
                } catch (e: Exception) {
                    Log.w(TAG, "队列备份失败: " + e.message)
                }
            }

            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                // rename 失败（极少数文件系统）时退回直接写，至少别丢数据
                Log.w(TAG, "队列 rename 失败，退回直接写入")
                target.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "写队列失败: " + e.message)
            tmp.delete()
        }
    }

    private const val KEY_URL = "davUrl"
    private const val KEY_USER = "davUser"
    private const val KEY_PASS = "davPass"
    private const val KEY_DIR = "davDir"
    private const val KEY_AUTO = "davAuto"
    private const val KEY_ONLY_JPG = "davOnlyJpg"
    private const val KEY_DELETE_AFTER = "davDeleteAfter"
}
