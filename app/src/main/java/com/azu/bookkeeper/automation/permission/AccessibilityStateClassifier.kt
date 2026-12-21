package com.azu.bookkeeper.automation.permission

/**
 * 无障碍 / 识屏异常的真实分类（阶段 F）。
 *
 * 旧版把所有问题都显示成「无障碍权限被系统关闭」：开关开着但服务没绑、服务绑了但初始化失败、
 * 页面没有可读节点、目标 App 不投递事件、OCR 失败、用户暂停……用户看到同一句话，
 * 既无法自救，也把排查方向带偏。
 *
 * 这里用一组客观事实（纯数据）推导出唯一情境，再由 [AccessibilityStateClassifier] 给出
 * 面向用户的说明与建议；任何分支都不自动改写系统设置、不覆盖用户主动关闭的操作。
 */
enum class AccessibilitySituation(val label: String) {
    NEVER_AUTHORIZED("从未授权无障碍"),
    PERMISSION_OFF("无障碍授权已关闭"),
    BINDING("系统正在绑定服务"),
    ENABLED_NOT_CONNECTED("开关开着但服务未连接"),
    CONNECTED_INIT_FAILED("服务已连接但初始化失败"),
    READY("识屏运行中"),
    NO_NODES("当前页面没有可读节点"),
    NO_EVENTS("目标应用未投递事件"),
    SCREENSHOT_UNAVAILABLE("截图通道不可用"),
    OCR_FAILED("OCR 识别失败"),
    PAUSED("识屏已被用户暂停"),
    RULE_NOT_MATCHED("识别规则未命中"),
    FGS_STOPPED("前台服务已停止")
}

/** 判定所需的客观事实（全部由调用方从系统 / 运行时读取，本类不做 IO）。 */
data class AccessibilityFacts(
    val userEnabled: Boolean = true,
    val permissionGranted: Boolean = false,
    val everConnected: Boolean = false,
    val bound: Boolean = false,
    val initialized: Boolean = false,
    val initFailed: Boolean = false,
    val processAgeMs: Long = Long.MAX_VALUE,
    val paused: Boolean = false,
    val fgsRunning: Boolean = false,
    val screenOn: Boolean = true,
    val eventCountToday: Int = 0,
    val paymentEventCountToday: Int = 0,
    val lastCaptureFailed: Boolean = false,
    val lastCaptureReasonName: String = "",
    val screenshotAvailable: Boolean = true,
    val ocrAvailable: Boolean = true,
    val pageReadable: Boolean = true
)

/**
 * 系统无障碍启用列表的精确组件匹配（纯函数）。
 * 列表形如 `pkg/pkg.service.Cls:pkg/.Cls`；只有包名与服务类名都相等才算本服务。
 */
object AccessibilityComponentMatcher {

    fun isOurServiceEnabled(
        enabledServices: String?,
        packageName: String,
        serviceClassName: String
    ): Boolean {
        if (enabledServices.isNullOrBlank() || packageName.isBlank() || serviceClassName.isBlank()) {
            return false
        }
        return enabledServices.split(':').any { entry ->
            matches(entry.trim(), packageName, serviceClassName)
        }
    }

    fun matches(entry: String, packageName: String, serviceClassName: String): Boolean {
        if (entry.isBlank() || !entry.contains('/')) return false
        val left = entry.substringBefore('/').trim()
        val right = entry.substringAfter('/').trim()
        if (left != packageName) return false
        val normalized = if (right.startsWith(".")) packageName + right else right
        return normalized == serviceClassName
    }
}

object AccessibilityStateClassifier {

    /** 进程启动后给系统重新绑定无障碍服务的宽限窗口。 */
    const val REBIND_GRACE_MS = 15_000L
    fun classify(f: AccessibilityFacts): AccessibilitySituation = when {
        !f.permissionGranted && !f.everConnected -> AccessibilitySituation.NEVER_AUTHORIZED
        !f.permissionGranted -> AccessibilitySituation.PERMISSION_OFF
        f.paused -> AccessibilitySituation.PAUSED
        f.bound && f.initFailed -> AccessibilitySituation.CONNECTED_INIT_FAILED
        f.bound && !f.initialized -> AccessibilitySituation.BINDING
        !f.bound && f.processAgeMs < REBIND_GRACE_MS -> AccessibilitySituation.BINDING
        !f.bound -> AccessibilitySituation.ENABLED_NOT_CONNECTED
        // 到这里服务已绑定且初始化完成
        !f.pageReadable -> AccessibilitySituation.NO_NODES
        f.lastCaptureFailed && f.lastCaptureReasonName == "OCR_EMPTY" -> AccessibilitySituation.OCR_FAILED
        f.lastCaptureFailed && !f.screenshotAvailable -> AccessibilitySituation.SCREENSHOT_UNAVAILABLE
        f.lastCaptureFailed -> AccessibilitySituation.RULE_NOT_MATCHED
        f.eventCountToday == 0 -> AccessibilitySituation.NO_EVENTS
        !f.fgsRunning -> AccessibilitySituation.FGS_STOPPED
        else -> AccessibilitySituation.READY
    }

    fun advice(s: AccessibilitySituation): String = when (s) {
        AccessibilitySituation.NEVER_AUTHORIZED ->
            "到系统设置 → 无障碍 → 已下载的服务，打开「少花点儿」。"
        AccessibilitySituation.PERMISSION_OFF ->
            "无障碍授权已被关闭（可能是用户手动关闭或系统撤销）。点「去开启」重新打开；App 不会自动改写系统设置。"
        AccessibilitySituation.BINDING ->
            "系统正在绑定无障碍服务（进程刚启动 15 秒内属正常）。若长时间停在此状态，请到系统无障碍页把「少花点儿」关掉再打开一次。"
        AccessibilitySituation.ENABLED_NOT_CONNECTED ->
            "系统开关还开着，但服务没有连接：请到系统无障碍页把「少花点儿」关掉再重新打开一次。"
        AccessibilitySituation.CONNECTED_INIT_FAILED ->
            "服务已绑定但关键组件初始化失败，请打开「识屏自检」复制诊断信息。"
        AccessibilitySituation.READY -> ""
        AccessibilitySituation.NO_NODES ->
            "当前页面没有可读节点（自绘 / WebView 页面或页面被防截屏）；可尝试手动记一笔，或开启截图 OCR 兜底。"
        AccessibilitySituation.NO_EVENTS ->
            "服务正常，但今天还没收到任何界面事件：锁屏 / 息屏期间收不到事件是正常的；若在支付页也收不到，请重开一次无障碍开关。"
        AccessibilitySituation.SCREENSHOT_UNAVAILABLE ->
            "节点读不到且截图通道不可用；到「自动化设置 → 截屏授权」完成一次授权，或打开无障碍截屏。"
        AccessibilitySituation.OCR_FAILED ->
            "截图成功但没有识别到文字（首次使用需联网下载中文模型，或页面为空白 / 全黑）。"
        AccessibilitySituation.PAUSED ->
            "识屏被暂停，通知栏点「恢复识屏」即可继续。"
        AccessibilitySituation.RULE_NOT_MATCHED ->
            "页面读到了文字但未命中支付识别规则（可能不是支付结果页，或属于新页面）。"
        AccessibilitySituation.FGS_STOPPED ->
            "前台服务未在运行；打开 App 或「自动化设置」会自动对账并恢复（用户主动关闭则不会自动恢复）。"
    }

    /** 是否需要提醒用户（READY 与正常等待态不打扰）。 */
    fun needsUserAttention(s: AccessibilitySituation): Boolean = when (s) {
        AccessibilitySituation.READY,
        AccessibilitySituation.BINDING,
        AccessibilitySituation.PAUSED -> false
        else -> true
    }

    /** 厂商 ROM 差异化提示（仅作排查线索，不根据品牌直接认定故障原因）。 */
    fun romHint(manufacturer: String?): String {
        val m = manufacturer.orEmpty().lowercase()
        return when {
            m.contains("vivo") || m.contains("iqoo") ->
                "vivo/iQOO：i管家 → 后台高耗电 / 一键加速白名单；系统设置 → 无障碍 重新开关一次。"
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") ->
                "OPPO/realme/一加：允许自启动 + 电池不限制 + 最近任务锁定；无障碍被自动关闭时先查「高级保护 / 受限设置」。"
            m.contains("xiaomi") || m.contains("redmi") ->
                "小米/Redmi：自启动、省电策略设为「无限制」、锁定后台；无障碍开关被关先查 MIUI 优化限制。"
            m.contains("huawei") || m.contains("honor") ->
                "华为/荣耀：应用启动管理改为手动管理（允许自启动/关联启动/后台活动）；查「受保护应用」。"
            m.contains("samsung") ->
                "三星：电池 → 后台使用限制加入「永不休眠的应用」；设备维护 → 内存 → 排除本应用。"
            m.contains("google") ->
                "原生 Android：关闭电池优化（不限制），Doze 下恢复会延迟，属系统限制。"
            else -> "通用：允许自启动 / 电池不限制 / 锁定最近任务；若开关仍被系统关闭，请检查「受限设置 / 高级保护」。"
        }
    }
}
