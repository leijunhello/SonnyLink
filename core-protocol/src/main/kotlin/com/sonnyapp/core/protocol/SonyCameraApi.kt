package com.sonnyapp.core.protocol

/**
 * Sony 相机的高层 API。
 *
 * 把实机验证过的调用纪律固化在这里：
 *
 *  1. **版本闸门**：getApplicationInfo 的服务端版本必须 >= 2.0.0。
 *  2. **startRecMode 后必须等一下再重新查能力**：实机从 7 个方法扩到 23 个。
 *  3. **每次状态切换后都要刷新能力**。
 *  4. 取景中直接拍照可行（实机 2485 ms，流不中断），不需要 stopLiveview。
 *  5. 任何调用失败都按能力问题降级，不弹错误。
 *  6. **startRecMode 之后等 cameraStatus 变 IDLE 再 startLiveview**：
 *     未就绪时相机可能返回 URL 却不推送取景数据。
 */
class SonyCameraApi(
    private val client: SonyJsonRpcClient,
    val description: DeviceDescription,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    val endpoint: String = description.cameraEndpoint
        ?: throw IllegalArgumentException("DD.xml 里没有 camera 服务: " + description)

    var serverName: String = ""
        private set
    var serverVersion: String = ""
        private set
    var capabilities: CameraCapabilities = CameraCapabilities()
        private set

    /** 最近一次 getEvent 的原始内容，供调试面板使用。 */
    var lastEventRaw: String? = null
        private set

    val isServerVersionSupported: Boolean
        get() = compareVersions(serverVersion, MIN_SERVER_VERSION) >= 0

    // ---------------------------------------------------------------- 基础

    fun getApplicationInfo(): Pair<String, String> {
        val raw = client.call(endpoint, "getApplicationInfo")
        val info = SonyJson.parseApplicationInfo(raw)
            ?: throw IllegalStateException("getApplicationInfo 返回异常: " + raw.take(200))
        serverName = info.first
        serverVersion = info.second
        return info
    }

    fun getAvailableApiList(): List<String> {
        val raw = client.call(endpoint, "getAvailableApiList")
        return SonyJson.parseApiList(raw)
    }

    fun getMethodTypes(version: String = "1.0"): List<SonyMethodSignature> {
        val raw = client.call(endpoint, "getMethodTypes", listOf(version))
        return SonyJson.parseMethodTypes(raw)
    }

    /** 拉取"固件支持的全部方法"，与当前状态无关。 */
    fun refreshMethodTypes(): CameraCapabilities {
        capabilities = capabilities.withMethodTypes(getMethodTypes())
        return capabilities
    }

    /** 拉取"此刻可用的方法"。每次状态变化后都要调。 */
    fun refreshCapabilities(): CameraCapabilities {
        capabilities = capabilities.withAvailable(getAvailableApiList())
        return capabilities
    }

    // ------------------------------------------------------------ 状态机

    /** 进入遥控拍摄模式。返回后能力集已刷新。 */
    fun startRecMode(): Boolean {
        if (!capabilities.can("startRecMode")) {
            refreshCapabilities()
            return false
        }
        client.call(endpoint, "startRecMode", emptyList(), "1.0", 30000)
        sleeper(REC_MODE_SETTLE_MS)
        refreshCapabilities()
        return true
    }

    /**
     * 开始取景，返回 liveview 流 URL。
     * 只用 startLiveview —— 实机 a6300 的 startLiveviewWithSize 返回 Not Available Now。
     */
    fun startLiveview(): String {
        val raw = client.call(endpoint, "startLiveview", emptyList(), "1.0", 30000)
        SonyJson.throwIfError(raw, "startLiveview")
        val arr = SonyJson.extractResultArrayOrNull(raw)
        val url = arr?.firstOrNull()?.toString()?.trim('"')
        if (url.isNullOrEmpty()) throw IllegalStateException("startLiveview 没有返回 URL: " + raw.take(200))
        refreshCapabilities()
        return url
    }

    fun stopLiveview() {
        client.call(endpoint, "stopLiveview", emptyList(), "1.0", 60000)
        refreshCapabilities()
    }

    fun stopRecMode() {
        client.call(endpoint, "stopRecMode")
        refreshCapabilities()
    }

    // -------------------------------------------------------------- 拍摄

    /**
     * 拍照。**不停止取景** —— 实机验证可行且更快。
     * @return postview 图片 URL（2M；a6300 实测 1616x1080 / 407 KB）。
     */
    fun actTakePicture(): String? {
        val raw = client.call(endpoint, "actTakePicture", emptyList(), "1.0", 60000)
        SonyJson.throwIfError(raw, "actTakePicture")
        val arr = SonyJson.extractResultArrayOrNull(raw) ?: return null
        val inner = arr.firstOrNull() ?: return null
        val url = inner.toString().trim('[', ']', '"')
        return url.ifEmpty { null }
    }

    // -------------------------------------------------------------- 事件

    /**
     * 取事件。longPoll=true 时相机会 hold 住连接直到状态变化。
     * 取景进行中建议用 false（实测往返 384 ms），避免和其他命令抢相机。
     */
    fun getEvent(longPoll: Boolean = false, readTimeoutMs: Int = 0): String {
        val raw = client.call(endpoint, "getEvent", listOf(longPoll), "1.0", readTimeoutMs)
        lastEventRaw = raw
        return raw
    }

    fun isLiveviewReady(): Boolean {
        val raw = try { getEvent(false) } catch (e: Exception) { return false }
        return raw.contains("\"liveviewStatus\":true")
    }

    /** 等待 liveviewStatus 变 true；超时返回 false。 */
    fun awaitLiveviewReady(timeoutMs: Long = 6000, intervalMs: Long = 500): Boolean {
        var waited = 0L
        while (waited < timeoutMs) {
            if (isLiveviewReady()) return true
            sleeper(intervalMs)
            waited += intervalMs
        }
        return false
    }

    /**
     * 等待 cameraStatus 变 IDLE —— 相机进入遥控模式后的就绪标志。
     *
     * startRecMode 返回不代表状态已迁移完成；未就绪时调用 startLiveview，
     * 部分机型会正常返回 URL 但始终不推送取景数据。
     * 相机不报告 cameraStatus 时立即返回 false，不做无谓等待。
     */
    fun awaitCameraIdle(timeoutMs: Long = 5000, intervalMs: Long = 400): Boolean {
        var waited = 0L
        var first = true
        while (waited < timeoutMs) {
            val status = try {
                readEvent().cameraStatus
            } catch (e: Exception) {
                ""
            }
            if (status == "IDLE") return true
            if (first && status.isEmpty()) return false
            first = false
            sleeper(intervalMs)
            waited += intervalMs
        }
        return false
    }

    // ------------------------------------------------------------ 参数写入

    /**
     * 绕过能力门禁直接调用，返回原始响应（不抛异常）。
     * **仅用于探测/调试** —— 正常功能必须走 [tryCall]。
     */
    fun callForce(method: String, params: List<Any?> = emptyList()): String =
        client.call(endpoint, method, params, "1.0", 20000)

    /**
     * 直接调用，**不查能力缓存**，成功与否以相机的回应为准。
     *
     * 为什么不用 [tryCall]：能力缓存 [capabilities] 只在我们主动刷新时更新，很容易过期。
     * 缓存停在 12 个方法时，相机仍可接受 setExposureCompensation，
     * 却被本地门禁挡掉，UI 表现为"调了没反应，而且自己弹回去"。
     *
     * **相机自己是权威**：不可用时它会回 error[1]。
     * UI 的显隐判断交给上层用实时的可用列表（getAvailableApiList）去做。
     */
    private fun callAndCheck(method: String, params: List<Any?>): Boolean {
        return try {
            val raw = client.call(endpoint, method, params)
            !raw.contains("\"error\"")
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 曝光补偿。范围来自 getEvent 的 min/max。
     * a6300 报 -15..+15 是**1/3 EV 步进**，所以实际范围是 ±5 EV。
     * **只在取景运行期间可用** —— 停止取景后该方法会从可用列表消失。
     */
    fun setExposureCompensation(value: Int): Boolean =
        callAndCheck("setExposureCompensation", listOf(value))

    /**
     * 定时自拍秒数。
     * 参数必须是 **int**，且必须是**扁平写法 [v]**：
     *   传字符串 "2"  -> ERR 3 illegal argument（实测）
     *   传嵌套 [[2]]  -> ERR 3 illegal argument（实测）
     */
    fun setSelfTimer(seconds: Int): Boolean =
        callAndCheck("setSelfTimer", listOf(seconds))

    /**
     * 变焦。
     * @param direction "in" / "out"
     * @param movement  "1step" / "start" / "stop"
     * 仅在镜头支持电动变焦时可用（a6300 + 非 PZ 镜头实测不可用）。
     */
    fun actZoom(direction: String, movement: String): Boolean =
        callAndCheck("actZoom", listOf(direction, movement))

    // ------------------------------------------------------ 对焦 / 快门

    /**
     * 半按快门（AF 触发）。
     *
     * 语义上等价于把手按到快门上的一半：相机会开始对焦并锁定，直到
     * [cancelHalfPressShutter] 或真正拍照。**不做"假装成功"** ——
     * a6000 是否支持必须由调用方按返回值判断，不支持就退回"直接拍"。
     */
    fun actHalfPressShutter(): Boolean = callAndCheck("actHalfPressShutter", emptyList())

    /** 松开半按。相机没有这个能力时返回 false，无害。 */
    fun cancelHalfPressShutter(): Boolean = callAndCheck("cancelHalfPressShutter", emptyList())

    /**
     * 对焦模式。取值来自 getEvent 的 focusModeCandidates，常见：
     * "AF-S" / "AF-C" / "AF-A" / "DMF" / "MF" / "AF-D"
     */
    fun setFocusMode(mode: String): Boolean = callAndCheck("setFocusMode", listOf(mode))

    /**
     * 点按对焦（触屏对焦）。
     *
     * 参数写法在不同机型/固件上不统一，这里两种都试：
     *   - 扁平  [x, y]
     *   - 嵌套  [[x, y]]
     * x/y 是**取景画面坐标**（原始 640x424 的像素值），不是屏幕坐标。
     *
     * @return 相机是否接受
     */
    fun setTouchAFPosition(x: Int, y: Int): Boolean {
        if (callAndCheck("setTouchAFPosition", listOf(x, y))) return true
        return callAndCheck("setTouchAFPosition", listOf(listOf(x, y)))
    }

    /** 手动对焦步进。部分机型（含 a6000 的多数固件）并不提供，靠返回值判断。 */
    fun actFocusStep(direction: String, movement: String): Boolean =
        callAndCheck("actFocusStep", listOf(direction, movement))

    // ---------------------------------------------------------- 曝光三要素
    //
    // 这三个在 Camera Remote API beta 里**多数机型只读**：
    // a6000/a6300 的 setIsoSpeedRate / setShutterSpeed / setFNumber
    // 通常返回 error 1 或 12。所以调用方必须按返回值决定要不要显示控件，
    // 绝不能因为"文档里有"就先摆出一个调不动的滑杆。

    fun setIsoSpeedRate(value: String): Boolean = callAndCheck("setIsoSpeedRate", listOf(value))

    fun setShutterSpeed(value: String): Boolean = callAndCheck("setShutterSpeed", listOf(value))

    fun setFNumber(value: String): Boolean = callAndCheck("setFNumber", listOf(value))

    /** "±0.3EV/±0.5EV…" 之类，多数字段名是 "0.3" 这样的步进字符串。 */
    fun setExposureCompensationStep(step: String): Boolean =
        callAndCheck("setExposureCompensationStep", listOf(step))

    // -------------------------------------------------------------- 资源

    /** 存储卡信息原始 JSON；不支持时返回 null。 */
    fun getStorageInformationRaw(): String? = tryRaw("getStorageInformation")

    /** 电池信息原始 JSON；a6000 多数固件不支持。 */
    fun getBatteryInfoRaw(): String? = tryRaw("getBatteryInfo")

    /** 只读查询：失败返回 null，不抛异常。 */
    private fun tryRaw(method: String): String? = try {
        val raw = client.call(endpoint, method, emptyList(), "1.0", 8000)
        if (raw.contains("\"error\"")) null else raw
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------ 能力探针

    /**
     * 把"这台相机到底能干什么"一次性问清楚，输出纯文本。
     *
     * 为什么必须做这件事：本项目的所有功能开关都建立在
     * "相机说支持才显示"之上，而 a6000 与 a6300 的能力集差异很大，
     * 靠公开文档推测会做出一堆按不动的按钮。这份报告是唯一的裁决依据。
     *
     * 报告内容全部是**只读查询**，不改变相机任何状态：
     *   1. getAvailableApiList —— 此刻可调用
     *   2. getMethodTypes      —— 固件声明的全集（含参数签名）
     *   3. getEvent 原始 JSON  —— 所有状态字段的真实拼写与有效值
     *   4. 若干只读资源查询    —— 存储卡、电池
     */
    fun probeReport(): String {
        val sb = StringBuilder()

        val available = try {
            getAvailableApiList()
        } catch (e: Exception) {
            emptyList()
        }
        val signatures = try {
            getMethodTypes()
        } catch (e: Exception) {
            emptyList()
        }
        val supported = signatures.map { it.name }.toSet()

        sb.append("=== 1. 服务端 ===\n")
        sb.append("服务名   : ").append(serverName).append('\n')
        sb.append("版本     : ").append(serverVersion).append('\n')
        sb.append("端点     : ").append(endpoint).append('\n')
        sb.append("机型     : ").append(description.friendlyName).append('\n')
        sb.append("服务类型 : ").append(description.serviceTypes).append('\n')

        sb.append("\n=== 2. 此刻可调用（getAvailableApiList，").append(available.size).append(" 个）===\n")
        sb.append(available.sorted().joinToString("\n"))
        sb.append('\n')

        sb.append("\n=== 3. 固件声明支持（getMethodTypes，").append(supported.size).append(" 个）===\n")
        for (s in signatures.sortedBy { it.name }) {
            sb.append(s.name).append('(').append(s.params.joinToString(", ")).append(')')
            if (s.returns.isNotEmpty()) sb.append(" -> ").append(s.returns.joinToString(", "))
            sb.append("   [v").append(s.version).append("]\n")
        }

        // 我关心的功能逐项对照：可用 / 支持但此刻不可用 / 完全不存在
        sb.append("\n=== 4. 关键能力对照 ===\n")
        for (m in PROBE_INTEREST) {
            val state = when {
                available.contains(m) -> "可用"
                supported.contains(m) -> "支持·此刻不可用"
                else -> "不支持"
            }
            sb.append(m.padEnd(28)).append(" : ").append(state).append('\n')
        }

        sb.append("\n=== 5. getEvent 原始 JSON ===\n")
        sb.append(try {
            getEvent(false)
        } catch (e: Exception) {
            "(读取失败: " + (e.message ?: "") + ")"
        })
        sb.append('\n')

        sb.append("\n=== 6. 只读资源查询 ===\n")
        sb.append("getStorageInformation : ")
            .append(getStorageInformationRaw() ?: "(不支持或失败)").append('\n')
        sb.append("getBatteryInfo        : ")
            .append(getBatteryInfoRaw() ?: "(不支持或失败)").append('\n')

        return sb.toString()
    }

    /** 拉取并解析相机状态。 */
    fun readEvent(): CameraEvent = CameraEvent.parse(getEvent(false))

    /** 只有出现在 availableApiList 里才调用；返回原始响应，不可用时返回 null。 */
    fun tryCall(method: String, params: List<Any?>): String? {
        if (!capabilities.can(method)) return null
        val raw = client.call(endpoint, method, params)
        SonyJson.throwIfError(raw, method)
        return raw
    }

    companion object {
        const val MIN_SERVER_VERSION = "2.0.0"
        const val REC_MODE_SETTLE_MS = 500L

        /**
         * 探针里逐项对照的方法。
         *
         * 选的是"决定本 App 能长成什么样"的那些 —— 其它方法列在 2/3 段里，
         * 用户对照官方文档自己看即可，不必在这里重复。
         */
        private val PROBE_INTEREST = listOf(
            "actTakePicture",
            "actHalfPressShutter",
            "cancelHalfPressShutter",
            "setFocusMode",
            "setTouchAFPosition",
            "actFocusStep",
            "actZoom",
            "setExposureCompensation",
            "setIsoSpeedRate",
            "setShutterSpeed",
            "setFNumber",
            "setSelfTimer",
            "setWhiteBalance",
            "setShootMode",
            "startLiveview",
            "startLiveviewWithSize",
            "getStorageInformation",
            "getBatteryInfo",
            "getApplicationInfo",
        )

        /** 简单点分版本比较，用于 >= 2.0.0 闸门。 */
        fun compareVersions(a: String, b: String): Int {
            val pa = a.trim().split(".")
            val pb = b.trim().split(".")
            val n = maxOf(pa.size, pb.size)
            for (i in 0 until n) {
                val va = if (i < pa.size) numOrZero(pa[i]) else 0
                val vb = if (i < pb.size) numOrZero(pb[i]) else 0
                if (va != vb) return if (va > vb) 1 else -1
            }
            return 0
        }

        private fun numOrZero(s: String): Int {
            val digits = StringBuilder()
            for (c in s) {
                if (c.isDigit()) digits.append(c) else break
            }
            return if (digits.isEmpty()) 0 else digits.toString().toInt()
        }
    }
}
