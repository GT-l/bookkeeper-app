package com.azu.bookkeeper.automation.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 分维度运行时状态（阶段 B）。
 *
 * 旧版把「用户开了自动化」「系统给了权限」「服务绑定着」「初始化完成」「识屏真的可用」
 * 全压在一个 Boolean 或 `PaymentAccessibilityService.current() != null` 上，于是：
 * - onServiceConnected 一进来就报「识屏已恢复」，但依赖还没初始化；
 * - 开关开着但服务没绑上，页面显示「正常」；
 * - 暂停 / 前台服务没跑 / OCR 不可用 / 当前页面无节点，全被当成「权限被系统关闭」。
 *
 * 这里把 9 个维度拆开，由 [RuntimeStateReducer] 纯函数汇总成一个对外展示状态。
 */
data class RuntimeDimensions(
    /** 用户是否开启自动记账（用户期望状态，不因服务启动失败自动变 false）。 */
    val userEnabled: Boolean = false,
    /** 系统是否授予无障碍权限（精确组件名匹配）。 */
    val permissionGranted: Boolean = false,
    /** 系统是否真正绑定服务（当前进程内有效会话）。 */
    val bound: Boolean = false,
    /** 服务初始化是否完成（关键依赖可用 + 会话作用域已建立）。 */
    val initialized: Boolean = false,
    /** 初始化是否失败（失败步骤记在 [lastError]）。 */
    val initFailed: Boolean = false,
    /** 是否处于可恢复重试退避。 */
    val backoff: Boolean = false,
    /** 用户是否主动暂停识屏。 */
    val paused: Boolean = false,
    /** 前台服务是否真正进入前台（当前进程会话确认）。 */
    val fgsRunning: Boolean = false,
    /** OCR 通道是否可用（截图 / 识别进程）。 */
    val ocrAvailable: Boolean = false,
    /** 当前页面是否允许读取内容（false = 页面无节点 / 被门禁拦截）。 */
    val pageReadable: Boolean = true,
    /** 当前无障碍连接会话号（0 = 未绑定）。 */
    val sessionId: Long = 0L,
    /** 最近一次失败步骤 / 原因。 */
    val lastError: String = ""
)

/** 对外展示状态（UI 用）。 */
enum class RuntimeDisplayState(val label: String) {
    DISABLED("自动记账已关闭"),
    PERMISSION_REQUIRED("等待授权"),
    WAITING_FOR_BIND("正在连接"),
    INITIALIZING("正在连接"),
    READY("运行正常"),
    PAUSED("识屏已暂停"),
    UNBOUND("识屏服务失效"),
    DEGRADED("服务暂时不可用"),
    BACKOFF("服务暂时不可用"),
    ERROR("识屏服务失效")
}

/**
 * 纯函数汇总器。规则顺序即优先级：
 * 用户关掉 → 权限没给 → 已绑定未初始化 → 未绑定 → 初始化失败 / 退避 / 降级 → 暂停 → 就绪。
 *
 * 关键点：
 * - BOUND 不等于 READY：bound=true 但 initialized=false 时只能是 INITIALIZING / DEGRADED / ERROR；
 * - 只有 initialized=true 且 bound=true 且无错误才可能是 READY；
 * - 暂停优先于 READY（用户主动暂停时显示「识屏已暂停」而不是「运行正常」）。
 */
object RuntimeStateReducer {

    fun derive(d: RuntimeDimensions): RuntimeDisplayState = when {
        !d.userEnabled -> RuntimeDisplayState.DISABLED
        !d.permissionGranted -> RuntimeDisplayState.PERMISSION_REQUIRED
        d.initFailed -> if (d.bound) RuntimeDisplayState.ERROR else RuntimeDisplayState.DEGRADED
        d.bound && !d.initialized -> RuntimeDisplayState.INITIALIZING
        !d.bound -> if (d.backoff) RuntimeDisplayState.BACKOFF else RuntimeDisplayState.WAITING_FOR_BIND
        d.backoff -> RuntimeDisplayState.BACKOFF
        d.paused -> RuntimeDisplayState.PAUSED
        !d.pageReadable || !d.ocrAvailable -> RuntimeDisplayState.DEGRADED
        else -> RuntimeDisplayState.READY
    }

    /** 已经能读节点。独立于可选截图通道和自动记账开关，也用于用户主动识屏。 */
    fun readerReady(d: RuntimeDimensions): Boolean =
        d.permissionGranted && d.bound && d.initialized && !d.initFailed && !d.backoff

    /** 只有这个状态才允许 UI 显示「识屏运行中」。 */
    fun isFullyReady(d: RuntimeDimensions): Boolean =
        derive(d) == RuntimeDisplayState.READY && d.bound && d.initialized

    /** 给出当前状态下最合理的用户操作建议（只读诊断，不自动改系统设置）。 */
    fun advice(d: RuntimeDimensions): String = when (derive(d)) {
        RuntimeDisplayState.DISABLED -> "到「自动化设置」重新打开自动记账开关。"
        RuntimeDisplayState.PERMISSION_REQUIRED -> "点「去开启」到系统无障碍页打开「少花点儿」。"
        RuntimeDisplayState.WAITING_FOR_BIND -> "系统正在绑定无障碍服务；若超过 15 秒仍未连接，请到系统无障碍页把「少花点儿」关掉再打开一次。"
        RuntimeDisplayState.INITIALIZING -> "服务已绑定，正在初始化识屏组件，请稍候。"
        RuntimeDisplayState.READY -> ""
        RuntimeDisplayState.PAUSED -> "识屏被用户暂停，可在通知栏点「恢复识屏」。"
        RuntimeDisplayState.UNBOUND -> "无障碍开关可能还开着，但服务已断开；请到系统无障碍页重开一次。"
        RuntimeDisplayState.DEGRADED -> {
            val err = if (d.lastError.isNotBlank()) "（${d.lastError}）" else ""
            "部分识屏能力暂不可用$err，请稍后重试或打开自检页查看。"
        }
        RuntimeDisplayState.BACKOFF -> "服务启动失败正在退避，稍后会自动重试；不会关闭你的自动化开关。"
        RuntimeDisplayState.ERROR -> {
            val err = if (d.lastError.isNotBlank()) "：${d.lastError}" else ""
            "识屏初始化失败$err；请打开自检页复制诊断信息。"
        }
    }
}

/**
 * 自动化运行时总控（进程内单例）。
 *
 * 只保存「当前进程会话」的真实状态：进程被杀重启后所有维度回到初始值，
 * 由冷启动对账（BookkeeperApp / MainActivity / 无障碍连接）重新填。
 * 持久化运行状态（如 DataStore 的 serviceRunning）不能当成本次进程的运行事实。
 */
object AutomationRuntimeController {

    private val _dimensions = MutableStateFlow(RuntimeDimensions())
    val dimensions: StateFlow<RuntimeDimensions> = _dimensions.asStateFlow()

    private val generation = AtomicLong(0L)
    @Volatile
    private var activeSessionId: Long = 0L
    /** 当前进程是否已确认前台服务进入前台（只属于本进程会话）。 */
    @Volatile
    private var fgsConfirmedInProcess: Boolean = false

    fun currentSessionId(): Long = activeSessionId

    fun isSessionActive(sessionId: Long): Boolean =
        sessionId != 0L && sessionId == activeSessionId

    fun isFullyReady(): Boolean = RuntimeStateReducer.isFullyReady(_dimensions.value)

    fun displayState(): RuntimeDisplayState = RuntimeStateReducer.derive(_dimensions.value)

    fun snapshot(): RuntimeDimensions = _dimensions.value

    @Synchronized
    fun setUserEnabled(enabled: Boolean) {
        _dimensions.value = _dimensions.value.copy(userEnabled = enabled)
    }

    @Synchronized
    fun setPermissionGranted(granted: Boolean) {
        _dimensions.value = _dimensions.value.copy(permissionGranted = granted)
    }

    @Synchronized
    fun setPaused(paused: Boolean) {
        _dimensions.value = _dimensions.value.copy(paused = paused)
    }

    @Synchronized
    fun setOcrAvailable(available: Boolean) {
        _dimensions.value = _dimensions.value.copy(ocrAvailable = available)
    }

    @Synchronized
    fun setPageReadable(readable: Boolean) {
        _dimensions.value = _dimensions.value.copy(pageReadable = readable)
    }

    @Synchronized
    fun setBackoff(backoff: Boolean) {
        _dimensions.value = _dimensions.value.copy(backoff = backoff)
    }

    @Synchronized
    fun setFgsRunning(running: Boolean) {
        fgsConfirmedInProcess = running
        _dimensions.value = _dimensions.value.copy(fgsRunning = running)
    }

    fun isFgsRunningInProcess(): Boolean = fgsConfirmedInProcess

    /**
     * 系统绑定成功：生成新的连接会话号并进入 INITIALIZING。
     * 注意这里**不会**把状态置为 READY —— 必须等 [onInitCompleted]。
     */
    @Synchronized
    fun onBound(nowMs: Long = System.currentTimeMillis()): Long {
        val id = generation.incrementAndGet()
        activeSessionId = id
        val d = _dimensions.value
        _dimensions.value = d.copy(
            permissionGranted = true,
            bound = true,
            initialized = false,
            initFailed = false,
            backoff = false,
            sessionId = id,
            lastError = ""
        )
        FaultTimeline.record(null, TimelineEvent.SERVICE_BOUND, "session=$id")
        return id
    }

    /** 初始化成功：只有这一步完成后才允许对外显示「运行正常」。 */
    @Synchronized
    fun onInitCompleted(sessionId: Long) {
        if (!isSessionActive(sessionId)) return
        val d = _dimensions.value
        _dimensions.value = d.copy(initialized = true, initFailed = false, backoff = false, lastError = "")
        FaultTimeline.record(null, TimelineEvent.INIT_DONE, "session=$sessionId")
    }

    /** 初始化失败：记录失败步骤，进入 DEGRADED / ERROR，不伪造就绪。 */
    @Synchronized
    fun onInitFailed(sessionId: Long, step: String, reason: String) {
        if (!isSessionActive(sessionId)) return
        val d = _dimensions.value
        _dimensions.value = d.copy(
            initialized = false,
            initFailed = true,
            lastError = "$step: $reason".take(120)
        )
        FaultTimeline.record(null, TimelineEvent.INIT_FAILED, "session=$sessionId step=$step $reason")
    }

    /** 解绑：立即标记连接失效，旧会话号作废。 */
    @Synchronized
    fun onUnbound(sessionId: Long = activeSessionId) {
        if (!isSessionActive(sessionId)) return
        val old = activeSessionId
        activeSessionId = 0L
        val d = _dimensions.value
        _dimensions.value = d.copy(
            bound = false,
            initialized = false,
            initFailed = false,
            sessionId = 0L,
            lastError = ""
        )
        FaultTimeline.record(null, TimelineEvent.SERVICE_UNBOUND, "session=$old")
    }

    /** 进程重启 / 测试用：全部维度复位。 */
    @Synchronized
    fun reset() {
        activeSessionId = 0L
        fgsConfirmedInProcess = false
        _dimensions.value = RuntimeDimensions()
    }
}
