package com.azu.bookkeeper.automation.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.FingerprintGestureController
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import com.azu.bookkeeper.R
import com.azu.bookkeeper.automation.capture.ForegroundTarget
import com.azu.bookkeeper.automation.capture.AccessibilityCaptureParser
import com.azu.bookkeeper.automation.capture.CaptureChannels
import com.azu.bookkeeper.automation.capture.CaptureCoordinator
import com.azu.bookkeeper.automation.capture.BillDirection
import com.azu.bookkeeper.automation.capture.DouyinVideoFeedGuard
import com.azu.bookkeeper.automation.capture.PaymentScreen
import com.azu.bookkeeper.automation.capture.PaymentScene
import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer
import com.azu.bookkeeper.automation.capture.PaymentSceneArbiter
import com.azu.bookkeeper.automation.capture.PaymentSceneSilencer
import com.azu.bookkeeper.automation.capture.FingerprintGesturePolicy
import com.azu.bookkeeper.automation.capture.ForegroundShadeGuard
import com.azu.bookkeeper.automation.capture.OcrFailureBackoff
import com.azu.bookkeeper.automation.capture.PendingPaymentCache
import com.azu.bookkeeper.automation.capture.PollIntervalPolicy
import com.azu.bookkeeper.automation.capture.ScreenDigestGuard
import com.azu.bookkeeper.automation.capture.BillPagePolicy
import com.azu.bookkeeper.automation.capture.ConsAppOrderRecognizer
import com.azu.bookkeeper.automation.capture.ReceiptTimeResolver
import com.azu.bookkeeper.automation.capture.WechatReceipt
import com.azu.bookkeeper.automation.capture.StrictOrderId
import com.azu.bookkeeper.automation.capture.ScreenTextCollector
import com.azu.bookkeeper.automation.capture.WechatNonPaymentPageGuard
import com.azu.bookkeeper.automation.capture.WechatPayFinalPageResolver
import com.azu.bookkeeper.automation.capture.VisibleWindowPicker
import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.automation.learning.AdjacentPagePolicy
import com.azu.bookkeeper.automation.learning.AdjacentPageTracker
import com.azu.bookkeeper.automation.learning.LearnedAutoCaptureUseCase
import com.azu.bookkeeper.automation.learning.ManualPageLearningCache
import com.azu.bookkeeper.core.AutomationPause
import com.azu.bookkeeper.core.CaptureLog
import com.azu.bookkeeper.automation.pipeline.PipelineOrchestrator
import com.azu.bookkeeper.automation.capture.PaymentEntryGuard
import com.azu.bookkeeper.automation.dedup.MoneyKey
import com.azu.bookkeeper.automation.dedup.PaymentOrderSession
import com.azu.bookkeeper.automation.ocr.OcrIpcClient
import com.azu.bookkeeper.automation.classify.BusinessTag
import com.azu.bookkeeper.automation.classify.DouyinBusinessTagger
import com.azu.bookkeeper.core.CaptureBudget
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.NotifyGuard
import com.azu.bookkeeper.core.QuickGestureCache
import com.azu.bookkeeper.core.QuickGestureCodes
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.model.QuickEntry
import com.azu.bookkeeper.ui.quick.QuickCaptureLauncher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import com.azu.bookkeeper.automation.runtime.AutomationRuntimeController
import com.azu.bookkeeper.automation.runtime.FaultTimeline
import com.azu.bookkeeper.automation.runtime.RecognitionPriority
import com.azu.bookkeeper.automation.runtime.RecognitionRequest
import com.azu.bookkeeper.automation.runtime.RecognitionTrigger
import com.azu.bookkeeper.automation.runtime.ScreenRecognitionScheduler
import com.azu.bookkeeper.automation.runtime.TimelineEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 无障碍读屏捕获（主架构 §5.1 主路径，AC-4）：
 * 仅对白名单包名、完成态关键词触发；1.5s 去抖 + eventId 幂等避免连发重复抓取。
 * 抖音包名作为强信号打 businessTag=DOUYIN，但不改 captureType。
 *
 * 同时承载「指纹手势 → 记一笔」（指纹传感器四向滑动，需用户开启本服务）。
 * 摇一摇已迁到独立前台服务 ShakeQuickAddService，不再依赖本服务；
 * 「无障碍按钮」选项已移除——ColorOS 会把它渲染成系统悬浮球，造成困扰。
 * 所有手势回调只做轻动作，异常一律降级，绝不让无障碍服务崩掉（它崩了读屏也没了）。
 */
class PaymentAccessibilityService : AccessibilityService() {

    /**
     * 关键：这里绝不使用 @AndroidEntryPoint 字段注入。
     *
     * 字段注入发生在 onCreate 之前，一旦 CaptureCoordinator 那套重依赖
     * （OCR / Room / 校验视图 / 多 Repository）中任何一环构造失败，
     * 服务会在系统绑定阶段直接崩溃；很多 ROM（尤其 ColorOS / Orange 等定制系统）
     * 检测到无障碍服务崩溃后会自动把它关掉 —— 表现就是「开完返回再进来，
     * 读屏服务被自动取消」。改为惰性取 + 每个回调全链路 runCatching，
     * 最坏情况只是这一次没识别，服务本身永远活着。
     */
    private val deps by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext, AccessibilityDepsEntryPoint::class.java
        )
    }

    /**
     * 阶段 B：连接会话作用域。每次 onServiceConnected 新建一个（旧会话先 cancel），
     * 解绑后旧会话里在途的异步结果不会落账。
     */
    @Volatile private var scope: CoroutineScope = CoroutineScope(SupervisorJob())
    private val scopeLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 阶段 B/C：当前无障碍连接会话号（0 = 未绑定）。所有识屏任务都带上它做隔离。 */
    @Volatile private var connectionSessionId: Long = 0L
    @Volatile private var sessionInitialized = false
    private var initJob: Job? = null
    private var sensitivityJob: Job? = null

    /** 阶段 C：统一识屏调度器（有界队列 + 并发上限 + OCR 信号量 + 会话隔离）。 */
    private val recognitionScheduler = ScreenRecognitionScheduler()

    /** 阶段 C：状态机 / 去重状态 / 重试链的写保护（调度器 worker 可能并发执行任务）。 */
    private val recognitionLock = Any()

    private fun isSessionAlive(sid: Long = connectionSessionId): Boolean =
        sid != 0L && sid == connectionSessionId && AutomationRuntimeController.isSessionActive(sid)

    /**
     * v1.5.0：已学习页面自动记账。构造失败只关闭这一个旁路，不影响读屏服务存活。
     */
    private val learnedAutoCapture: LearnedAutoCaptureUseCase? by lazy {
        runCatching { deps.learnedAutoCapture() }
            .onFailure { Log.w(TAG, "已学习页面自动记账初始化失败（旁路关闭）", it) }
            .getOrNull()
    }

    /** v1.4.8：息屏 / 亮屏广播——息屏时停掉主动扫描，避免锁屏放口袋里空转耗电。 */
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    runCatching { mainHandler.removeCallbacks(screenPollRunnable) }
                    runCatching {
                        CaptureLog.i(applicationContext, "A11Y", "息屏，暂停主动扫描")
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    runCatching {
                        mainHandler.removeCallbacks(screenPollRunnable)
                        mainHandler.postDelayed(screenPollRunnable, SCREEN_POLL_INTERVAL_MS)
                    }
                    runCatching {
                        CaptureLog.i(applicationContext, "A11Y", "亮屏，恢复主动扫描")
                    }
                }
            }
        }
    }
    @Volatile private var screenReceiverRegistered = false

    private fun automaticCaptureAllowed(): Boolean =
        sessionInitialized && AutomationRuntimeController.snapshot().userEnabled &&
            !AutomationPause.isPaused(applicationContext) && isScreenInteractive()

    private fun isScreenInteractive(): Boolean = runCatching {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isInteractive ?: true
    }.getOrDefault(true)

    /**
     * v1.3.25：主动扫描兜底。
     *
     * 真机证据（realme RMX3888 / Android 37）：诊断页显示当天 1090 条无障碍事件
     * **全部来自 App 自己**，微信支付页一条都没投递。事件驱动链路再完善也收不到，
     * 所以由服务自己定时读当前窗口；只扫描支付白名单内的应用，
     * 重复提交仍由 submitCapture 的指纹 + 静默期拦住。
     *
     * 与摇一摇的区别：摇一摇走截图 OCR，这里走节点读屏（失败时仍会走截图兜底），
     * 两条链路共用 processScreenText，判定口径一致。
     */
    /**
     * v1.3.31（真机问题 A）：主线程**只做调度**，整轮读屏下沉 IO。
     *
     * 旧实现每 2.5s 在主线程调用 rootInActiveWindow / getWindows() / collectText，
     * 与账单首页 LazyColumn 的滑动重组抢主线程，真机表现为「上下滑动卡顿」。
     * 现在 Handler 只 postDelayed + 启动协程；间隔按 [PollIntervalPolicy] 自适应，
     * 非支付包长时间空转降到 5s/10s，不再永远 2.5s 满载。
     */
    private val screenPollRunnable = object : Runnable {
        override fun run() {
            // 阶段 B：会话已失效（解绑 / 销毁）后不再续扫，避免旧 Handler 持有服务实例空转。
            if (!isSessionAlive()) {
                runCatching { mainHandler.removeCallbacks(this) }
                return
            }
            // v1.4.8：息屏时不再续下一次，等 ACTION_SCREEN_ON 广播重新拉起。
            if (!isScreenInteractive()) {
                runCatching { mainHandler.removeCallbacks(this) }
                // 广播注册失败时没有 SCREEN_ON 回调，降频自愈，避免永久停扫。
                if (!screenReceiverRegistered) {
                    runCatching { mainHandler.postDelayed(this, SCREEN_POLL_INTERVAL_MS * 4) }
                }
                runCatching { CaptureLog.i(applicationContext, "A11Y", "息屏，暂停主动扫描") }
                return
            }
            runCatching {
                val sid = connectionSessionId
                val dispatcher = runCatching { deps.ioDispatcher() }.getOrDefault(Dispatchers.IO)
                // 阶段 C：主动扫描单飞 + 统一队列（上一轮未结束不重复启动，不在主线程读节点）。
                recognitionScheduler.submitScan(sid, mergeKey = "poll") {
                    try {
                        withContext(dispatcher) {
                            val gotText = pollOnce(sid)
                            pollMisses = PollIntervalPolicy.nextMisses(pollMisses, gotText)
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        timber.log.Timber.w(t, "screen poll failed (service kept alive)")
                    }
                }
            }
            // 无论本轮是否异常都必须续下一次，否则主动扫描会永久停摆
            runCatching {
                mainHandler.postDelayed(
                    this, PollIntervalPolicy.nextInterval(pollMisses, lastPollInPayment)
                )
            }
        }
    }

    /** 首帧可能尚未渲染；窗口事件密集时也不能反复把下一次轮询向后推。只在主线程调用。 */
    private var earlyPollAt = 0L

    private fun scheduleEarlyPoll() {
        pollMisses = 0
        val now = SystemClock.uptimeMillis()
        if (earlyPollAt > now) return
        earlyPollAt = now + 750L
        mainHandler.removeCallbacks(screenPollRunnable)
        mainHandler.postAtTime(screenPollRunnable, earlyPollAt)
    }

    /** 后台执行一轮读屏。返回值表示是否读到文本，供自适应降频使用。 */
    private suspend fun pollOnce(sid: Long = connectionSessionId): Boolean {
        if (!isSessionAlive(sid)) return false
        // v1.4.8：兜底——广播漏投时也不在息屏下读节点 / 截图。
        if (!isScreenInteractive()) return false
        val now = System.currentTimeMillis()
        if (!automaticCaptureAllowed()) return false
        val root = activeRoot() ?: return false
        val rawPkg = PaymentScreenRecognizer.normalizePackage(windowPackage(root))
        if (ForegroundShadeGuard.isSystemUiPackage(rawPkg)) {
            lastPollInPayment = false
            advanceArbiterLeave()
            return false
        }
        val inPayment = PaymentScreenRecognizer.isPaymentPackage(rawPkg)
        // v1.5.0：用户手动识屏学过的页面所在 App 也参与轮询，否则非白名单 App
        // 永远不会被读到，学习结果无法生效。只监控「已有页面被学习」的包名，不是全量监控。
        val inLearnedPackage = ManualPageLearningCache.isWatchedPackage(rawPkg)
        lastPollInPayment = inPayment || inLearnedPackage
        if (inPayment || inLearnedPackage) {
            // 阶段 C：记录当前页面包名，旧包名排队中的普通任务作废
            runCatching { recognitionScheduler.markCurrentPage(rawPkg) }
        }
        if (!inPayment && !inLearnedPackage) {
            // v1.4.8（C-01）：离开支付包名时立即回 IDLE，避免跨应用残留证据。
            advanceArbiterLeave()
            return false
        }
        if (!inPayment) advanceArbiterLeave()
        val cls = root.className?.toString().orEmpty()
        val parser = runCatching { deps.parser() }.getOrNull() ?: return false
        val snapshot = visibleText(root)
        if (!isSessionAlive(sid)) return false
        // 自绘空壳可同时尝试截图兜底，但不能直接 return 丢掉节点识别与已学习页面旁路。
        if (WechatReceipt.needsVisualDetail(rawPkg, snapshot)) {
            scheduleScreenshotFallback(parser, PaymentScreenRecognizer.normalizePackage(rawPkg), cls, fromNodeReview = true)
        }
        if (BillPagePolicy.rejectScreen(rawPkg, snapshot)) {
            observeCashier(rawPkg, snapshot)
            // v1.7.9：节点读到下层列表残留（如淘宝详情页读到下层「待付款」tab）时不再静默死路，
            // 非密码/非微信非支付场景允许截图 OCR 复核，由真实像素文本再过完整 rejectScreen。
            if (inPayment && !BillPagePolicy.blockBeforeScreenshot(rawPkg, snapshot)) {
                logScreenThrottled("节点门禁拒绝转截图复核 gate=${BillPagePolicy.rejectScreenReason(rawPkg, snapshot)} pkg=$rawPkg preview=${ScreenTextCollector.preview(snapshot)}")
                scheduleScreenshotFallback(parser, PaymentScreenRecognizer.normalizePackage(rawPkg), cls)
            } else if (inPayment) {
                logScreenThrottled("rejectScreen 短路 gate=${BillPagePolicy.rejectScreenReason(rawPkg, snapshot)} pkg=$rawPkg")
            }
            return false
        }
        if (ForegroundShadeGuard.shouldSkip(snapshot)) {
            logScreenThrottled(
                "下拉通知栏快照跳过 pkg=$rawPkg preview=${ScreenTextCollector.preview(snapshot)}"
            )
            return false
        }
        // v1.5.4：记录当前屏，供下一屏主动识屏 / 已学习页面联判取「上级页」指纹。
        // 重复轮询同一屏不会推进，切到下一屏才会记成新的上级页。
        if (snapshot.isNotBlank()) {
            AdjacentPageTracker.observe(rawPkg, snapshot, now)
        }
        // v1.5.0：只被「学习页面」带入轮询的非支付 App，不进入支付状态机，
        // 直接尝试已学习页面的自动记账；失败静默，不影响后续轮询。
        if (!inPayment) {
            processLearnedPageOnly(rawPkg, snapshot)
            return snapshot.isNotBlank()
        }
        // v1.3.35 D2：先用这一帧推进状态机（IDLE 只读文本不识别），
        // 状态为 ARMED / CAPTURING 时才进入识别链；未武装不触发截图 OCR / 提交。
        advanceArbiter(rawPkg, snapshot, now)
        if (!arbiterAllowsRecognition()) {
            if (noEvidenceFrames % 20 == 0) {
                logScreenThrottled("D2 未武装跳过识别 pkg=$rawPkg state=${arbiterState.name}")
            }
            // v1.5.0：已学习页面不受支付状态机约束——用户是直接从订单页 / 通知
            // 打开页面的，不一定经历过「收银台 → 结果页」流程，状态机可能停在 IDLE。
            // v1.7.9：主链能认出的支付凭据页优先走主链/截图主链，学习旁路只接主链认不出的页，
            // 避免两条链路对同一订单并发各记一次。
            val looksMainReceipt = PaymentScreenRecognizer.looksLikeReceipt(snapshot) || BillPagePolicy.hasEvidence(snapshot)
            if (!looksMainReceipt && maybeLearnedAutoCapture(rawPkg, snapshot)) return snapshot.isNotBlank()
            // v1.3.38：IDLE 只挡「直接识别」，不再顺带挡死截图 OCR 兜底。
            // 自绘 / WebView 的微信转账·收款页、抖音订单页节点里没有文字，永远算不出
            // 凭据、永远停在 IDLE，而截图 OCR 是它们唯一的识别路径（见 mustFallbackToOcrInIdle）。
            if (mustFallbackToOcrInIdle(snapshot, cls)) {
                scheduleScreenshotFallback(
                    parser, PaymentScreenRecognizer.normalizePackage(rawPkg), cls
                )
            }
            return snapshot.isNotBlank()
        }
        if (!isSessionAlive(sid)) return false
        // 空快照照样进共用入口，由 UNKNOWN 分支触发截图 OCR 兜底
        processScreenText(
            PaymentScreenRecognizer.normalizePackage(rawPkg),
            cls,
            snapshot,
            fromPoll = true
        )
        return snapshot.isNotBlank()
    }

    /**
     * v1.5.0：非支付 App 中「用户手动识屏学过」的页面。
     *
     * 只有页面指纹已学习才继续；暂停识屏 / 静默场景 / 通知栏展开一律不触发。
     * 实际记账在 IO 线程的 [LearnedAutoCaptureUseCase] 内完成，失败静默，不弹表单。
     */
    private fun processLearnedPageOnly(rawPackage: String, text: String) {
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastLearnedProcessAt < LEARNED_PROCESS_THROTTLE_MS) return
        lastLearnedProcessAt = now
        if (AutomationPause.isPaused(applicationContext)) return
        if (PaymentSceneSilencer.shouldSilence(text)) return
        if (ForegroundShadeGuard.shouldSkip(text)) return
        val pkg = PaymentScreenRecognizer.normalizePackage(rawPackage)
        if (pkg.isBlank()) return
        val pageHash = PageFingerprint.of(pkg, text)
        // v1.5.4：当前页 + 上级页联合指纹；老的单页学习样本仍兼容。
        val parentHash = AdjacentPageTracker.parentHash(pkg, text, now)
        val jointHash = AdjacentPagePolicy.jointHash(parentHash, pageHash)
        if (!ManualPageLearningCache.isLearned(jointHash) &&
            !ManualPageLearningCache.isLearned(pageHash)
        ) return
        val useCase = learnedAutoCapture ?: return
        val sid = connectionSessionId
        scope.launch {
            if (!isSessionAlive(sid) || !automaticCaptureAllowed()) return@launch
            try {
                useCase.tryCapture(pkg, text, parentHash, now)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                timber.log.Timber.w(t, "learned auto capture failed (service kept alive)")
            }
        }
    }

    /**
     * v1.5.0：支付 App 内被识别为 UNKNOWN、但其实是用户学过的页面。
     *
     * 返回 true 表示「这个页面由学习旁路接管」，调用方不再走截图 OCR 兜底，
     * 避免同一屏既触发学习自动记账、又触发兜底 OCR 造成重复。
     */
    private fun maybeLearnedAutoCapture(packageName: String, text: String): Boolean {
        if (text.isBlank()) return false
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        if (pkg.isBlank()) return false
        // 先用包名集合挡一层，避免对完全没有学习页面的 App 每次轮询都算指纹
        if (!ManualPageLearningCache.isWatchedPackage(pkg)) return false
        val now = System.currentTimeMillis()
        val pageHash = PageFingerprint.of(pkg, text)
        // v1.5.4：联判——上级页 + 当前页联合指纹命中才算学过；老的单页样本兼容。
        val parentHash = AdjacentPageTracker.parentHash(pkg, text, now)
        val jointHash = AdjacentPagePolicy.jointHash(parentHash, pageHash)
        if (!ManualPageLearningCache.isLearned(jointHash) &&
            !ManualPageLearningCache.isLearned(pageHash)
        ) return false
        val useCase = learnedAutoCapture ?: return false
        // 同一屏事件可能非常密集：只在节流窗口外真正跑一次分析与查库，
        // 但本帧仍返回 true，避免又落回截图 OCR 兜底造成重复。
        if (now - lastLearnedProcessAt >= LEARNED_PROCESS_THROTTLE_MS) {
            lastLearnedProcessAt = now
            val sid = connectionSessionId
            scope.launch {
                if (!isSessionAlive(sid) || !automaticCaptureAllowed()) return@launch
                try {
                    useCase.tryCapture(pkg, text, parentHash, now)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    timber.log.Timber.w(t, "learned auto capture failed (service kept alive)")
                }
            }
        }
        return true
    }


    @Volatile private var lastShotDigest = 0L
    @Volatile private var lastShotDigestAt = 0L
    /** v1.3.31：轮询自适应状态（由后台任务更新，主线程只读取决定下一次间隔）。 */
    @Volatile private var pollMisses = 0
    @Volatile private var lastPollInPayment = false
    /** v1.5.0：非支付学习包的事件风暴节流，避免每个节点事件都跑一次分析与查库。 */
    @Volatile private var lastLearnedProcessAt = 0L

    /** v1.4.7：SCENE 帧日志节流——状态变化必记，否则最多 1 秒一条。 */
    @Volatile private var lastSceneLogAt = 0L
    @Volatile private var lastLoggedScene = ""
    /** v1.4.7：Pipeline 旁路节流——观察模式对识别零贡献，30 秒评估一次足够。 */
    @Volatile private var lastPipelineEvaluateAt = 0L

    // v1.3.35 D2：识屏状态机。状态与记忆由服务持有，判定逻辑全在纯函数 PaymentSceneArbiter。
    @Volatile private var arbiterState = PaymentSceneArbiter.SceneState.IDLE
    @Volatile private var arbiterMemory = PaymentSceneArbiter.SceneMemory.EMPTY
    @Volatile private var arbiterSessionId = ""
    /** v1.4.8：上次有证据帧的包名 / 时间，用于包名变化与会话超时轮换。 */
    @Volatile private var arbiterLastPackage = ""
    @Volatile private var arbiterSessionAnchorAt = 0L
    @Volatile private var noEvidenceFrames = 0
    /** 灵敏度档位（D5），从 DataStore 实时读，默认均衡。 */
    @Volatile private var arbiterSensitivity = PaymentSceneArbiter.Sensitivity.BALANCED

    private val gestureEntryPoint by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext, QuickGestureEntryPoint::class.java
        )
    }

    // v1.3.0：旧的两个去抖状态会「先占位」吞掉结果页事件，已移除。
    // 改为「成功页内容指纹 5s 冷却」+「付款界面识别日志 5s 节流」。
    @Volatile private var lastEntryAt = 0L
    @Volatile private var lastSuccessFingerprint = 0L
    @Volatile private var lastSuccessAt = 0L

    // v1.3.4：同一轮支付只提交一次。
    // 成功页文字是逐步加载的（先「支付成功」，再金额、商户），
    // 而 scheduleResultRetry 的多条重试链并行，每次读到的文本完整度不同 →
    // 内容指纹每次都不一样，旧 5s 指纹冷却完全拦不住 → 同一笔支付被提交 2~4 次 →
    // 后几次命中去重，弹「这笔已记过」，看起来就是「识屏快速触发误判重复」。
    // 现在：成功页提交后按包名进入静默期；再次进入付款界面（ENTRY）视为新一轮支付，解除静默。
    // v1.3.5：静默期带上「金额指纹」——同一包名但金额不同，说明是另一笔，必须放行，
    // 否则用户 12 秒内连看两笔消费记录时，第二笔会被静默吞掉（表现为「概率识别失败」）。
    /**
     * 静默标记。
     *
     * v1.3.11 增加 [timeKey]：页面上的交易时间（支付时间 / 转账时间…）。
     * 用户要求「转账记录按记录时间判断是否重复」——同一笔反复识屏时间一致，
     * 不同笔即使金额相同时间也不同，靠这一项区分，不再只依赖 12 秒 + 金额。
     */
    // v1.3.22 问题三方案 A：改用 SettledQuiet.Mark，静默期判定抽成纯函数可单测
    private val settledPackages = ConcurrentHashMap<String, com.azu.bookkeeper.automation.dedup.SettledQuiet.Mark>()

    /**
     * v1.6.0：无障碍服务存活心跳（30s 一次写 SharedPreferences）。
     * 进程被系统杀掉时不会走 onUnbind / onDestroy，lastDisconnected 不会更新；
     * 靠心跳过期识别「开关还开着但服务已经不在运行」，由守护弹出提示。
     */
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!isSessionAlive()) {
                runCatching { mainHandler.removeCallbacks(this) }
                return
            }
            runCatching {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_LAST_HEARTBEAT, System.currentTimeMillis()).apply()
            }
            // 某些 ROM 漏发亮屏广播。心跳只在亮屏并且轮询缺失时补排一次。
            if (isScreenInteractive() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !mainHandler.hasCallbacks(screenPollRunnable)
            ) mainHandler.post(screenPollRunnable)
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    /** 重试链代号：新的读屏事件让旧链失效，避免多条链并行各提交一次。 */
    @Volatile private var retryGeneration = 0

    /** v1.3.12：上次截图兜底的时间，15 秒节流，避免在自绘页面上反复截图耗电。 */
    @Volatile private var lastShotFallbackAt = 0L
    /** v1.3.31：连续 OCR 失败次数，退避与用户通知都依据它。 */
    @Volatile private var ocrFailures = 0

    // ---- 手势相关状态 ----
    private var fingerprintController: FingerprintGestureController? = null
    private var fingerprintCallback: FingerprintGestureController.FingerprintGestureCallback? = null
    private var lastTriggerAt = 0L

    override fun onServiceConnected() {
        // 整个回调零异常逃出：系统绑定阶段一旦抛异常，服务会被 ROM 直接禁用，
        // 用户看到的就是「刚打开无障碍，几秒后又被自动关掉」。
        runCatching { connectedInternal() }.onFailure { t ->
            Log.e(TAG, "onServiceConnected 执行异常（服务保持存活）", t)
            runCatching { com.azu.bookkeeper.core.CaptureLog.e(applicationContext, "A11Y", "onServiceConnected 异常", t) }
        }
    }

    private fun connectedInternal() {
        super.onServiceConnected()
        val now = System.currentTimeMillis()
        // 阶段 B：重复 onServiceConnected（系统重投递 / 配置变化）不重复注册监听、不重复启动轮询或收集 Flow。
        val existing = connectionSessionId
        if (isSessionAlive(existing) && instance === this && (sessionInitialized || initJob?.isActive == true)) {
            Log.w(TAG, "重复 onServiceConnected，沿用现有会话 session=$existing")
            return
        }
        instance = this
        com.azu.bookkeeper.core.BootTrace.step("A11Y", "onServiceConnected")
        // 阶段 B：每次连接新建会话作用域；旧作用域先取消，旧会话的在途结果一律作废。
        val newScope: CoroutineScope
        synchronized(scopeLock) {
            runCatching { scope.cancel() }
            initJob?.cancel()
            sensitivityJob?.cancel()
            newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            scope = newScope
        }
        val sessionId = AutomationRuntimeController.onBound(now)
        connectionSessionId = sessionId
        sessionInitialized = false
        runCatching {
            FaultTimeline.record(applicationContext, TimelineEvent.INIT_START, "session=$sessionId")
        }
        // 旧会话遗留的监听 / 回调先做幂等清理（同一实例被系统重复绑定时的残留）
        runCatching { mainHandler.removeCallbacks(screenPollRunnable) }
        runCatching { mainHandler.removeCallbacks(heartbeatRunnable) }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        runCatching { fingerprintCallback?.let { fingerprintController?.unregisterFingerprintGestureCallback(it) } }
        fingerprintCallback = null
        QuickGestureCache.onCodeChanged = null

        val canShot = runCatching { canCaptureScreen() }.getOrDefault(false)
        // 用 Log.w 而不是 Timber.i：release 的 -assumenosideeffects 会把 i() 整段裁掉，
        // 连不上服务时必须有能在 logcat 里看到的日志。
        Log.w(TAG, "无障碍服务已连接: canTakeScreenshot=$canShot sdk=${Build.VERSION.SDK_INT} session=$sessionId")
        com.azu.bookkeeper.core.CaptureLog.i(
            applicationContext, "A11Y", "服务已连接 canTakeScreenshot=$canShot session=$sessionId"
        )
        runCatching { logScreenshotCapability() }
        // 心跳 + 进程现场：pid / 进程已运行时长 / 第几次连接。
        runCatching { recordConnectPrefs(canShot, now) }
        // 记录「曾经开启」，供调试页识别「连上后又被系统关掉」
        runCatching {
            com.azu.bookkeeper.automation.permission.AccessibilityHealth
                .onServiceConnected(applicationContext)
        }
        // 阶段 B：关键依赖初始化完成后才宣布恢复（清提示 / 重置守护节流）；
        // 初始化未完成时绝不报「已恢复」，失败进入 ERROR 并保留有限重试。
        initializeReader(sessionId)
    }

    /** 仅修复当前绑定内的读屏任务，不模拟系统连接或改写授权。 */
    fun recoverReader() {
        val sessionId = connectionSessionId
        mainHandler.post {
            if (!isSessionAlive(sessionId) || initJob?.isActive == true) return@post
            if (!sessionInitialized) {
                initializeReader(sessionId)
            } else {
                pollMisses = 0
                ocrFailures = 0
                lastShotFallbackAt = 0
                lastShotDigest = 0
                mainHandler.removeCallbacks(screenPollRunnable)
                mainHandler.post(screenPollRunnable)
            }
        }
    }

    private fun initializeReader(sessionId: Long) {
        initJob?.cancel()
        initJob = scope.launch {
            val ok = runInitWithRetry(sessionId)
            if (!ok || !isSessionAlive(sessionId)) return@launch
            withContext(Dispatchers.Main.immediate) {
                if (!isSessionAlive(sessionId)) return@withContext
                sessionInitialized = true
                AutomationRuntimeController.onInitCompleted(sessionId)
                runCatching { CaptureHealthNotifier.clear(applicationContext) }
                runCatching { A11yWatchdogService.onRestored(applicationContext) }
                runCatching { com.azu.bookkeeper.automation.permission.A11yAlertBus.clear() }
            }
        }
    }

    private fun recordConnectPrefs(canShot: Boolean, now: Long) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_CONNECT_COUNT, 0) + 1
        val pid = Process.myPid()
        val age = runCatching {
            SystemClock.uptimeMillis() - Process.getStartUptimeMillis()
        }.getOrDefault(0L)
        val previousPid = prefs.getInt(KEY_CONNECT_PID, 0)
        val pidChanged = previousPid != 0 && previousPid != pid
        val everChanged = prefs.getBoolean(KEY_PID_CHANGED, false) || pidChanged
        prefs.edit()
            .putLong(KEY_LAST_CONNECTED, now)
            .putLong(KEY_LAST_HEARTBEAT, now)
            .putBoolean(KEY_CAN_SHOT, canShot)
            .putInt(KEY_CONNECT_COUNT, count)
            .putInt(KEY_CONNECT_PID, pid)
            .putBoolean(KEY_PID_CHANGED, everChanged)
            .putLong(KEY_PROCESS_AGE, age)
            .apply()
        com.azu.bookkeeper.core.CaptureLog.forceInfo(
            applicationContext, "A11Y",
            "服务已连接 #$count pid=$pid pidChanged=$pidChanged 进程已运行=${age}ms canShot=$canShot " +
                "device=${com.azu.bookkeeper.core.RomCompat.displayName()}"
        )
    }

    /** 阶段 B：初始化失败步骤（用于区分 parser / learning / gesture 等哪一环失败）。 */
    private class InitStepException(val step: String, cause: Throwable) : Exception(cause)

    private suspend fun runInitWithRetry(sessionId: Long): Boolean {
        var lastStep = "init"
        var lastReason = "unknown"
        for (attempt in 1..INIT_MAX_ATTEMPTS) {
            if (!isSessionAlive(sessionId)) return false
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (!isSessionAlive(sessionId)) throw CancellationException("session closed")
                    if (!recognitionScheduler.isCurrentSession(sessionId)) recognitionScheduler.openSession(sessionId)
                }
                runInitSteps(sessionId)
                withContext(Dispatchers.Main.immediate) { startSessionRuntime(sessionId) }
                return true
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val stepEx = t as? InitStepException
                lastStep = stepEx?.step ?: "init"
                val cause = stepEx?.cause ?: t
                lastReason = "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}".take(100)
                runCatching {
                    FaultTimeline.record(
                        applicationContext, TimelineEvent.INIT_FAILED,
                        "session=$sessionId attempt=$attempt step=$lastStep $lastReason"
                    )
                }
                Log.w(TAG, "服务初始化失败 attempt=$attempt step=$lastStep $lastReason", cause)
                if (attempt < INIT_MAX_ATTEMPTS) delay(INIT_RETRY_DELAY_MS)
            }
        }
        if (isSessionAlive(sessionId)) {
            runCatching { AutomationRuntimeController.onInitFailed(sessionId, lastStep, lastReason) }
        }
        return false
    }

    /** 关键依赖初始化：任何一步失败都带步骤名抛出，由 [runInitWithRetry] 记录并有限重试。 */
    private suspend fun runInitSteps(sessionId: Long) {
        try {
            deps.parser()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw InitStepException("parser", t)
        }
        val dispatcher = try {
            deps.ioDispatcher()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw InitStepException("dispatcher", t)
        }
        // v1.5.0：把已学习页面指纹装进进程内缓存，轮询时才能识别「这个页面学过」。
        // 学习缓存和指纹手势不属于读屏依赖。分别加载，失败不阻塞心跳或轮询。
        scope.launch(dispatcher) {
            runCatching {
                val pages = deps.manualCapturePageDao().learnedPages()
                if (isSessionAlive(sessionId)) {
                    ManualPageLearningCache.update(pages.map { it.pageHash to it.packageName })
                }
            }.onFailure { if (it !is CancellationException) Log.w(TAG, "学习缓存暂不可用", it) }
        }
        scope.launch {
            runCatching {
                val settings = gestureEntryPoint.automationSettings()
                val code = settings.quickGesture.first()
                withContext(Dispatchers.Main.immediate) {
                    if (isSessionAlive(sessionId)) {
                        QuickGestureCache.updateCode(code)
                        setupFingerprintGestures()
                    }
                }
            }.onFailure { if (it !is CancellationException) Log.w(TAG, "快捷手势暂不可用", it) }
        }
        if (isSessionAlive(sessionId)) {
            AutomationRuntimeController.setPaused(AutomationPause.isPaused(applicationContext))
            AutomationRuntimeController.setOcrAvailable(runCatching { deps.channels().anyChannelReady() }.getOrDefault(false))
        }
        if (!isSessionAlive(sessionId)) throw CancellationException("session closed")
    }

    /** 初始化成功后才启动：灵敏度收集（每次连接一次）、息屏广播、心跳与主动扫描。 */
    private fun startSessionRuntime(sessionId: Long) {
        if (!isSessionAlive(sessionId)) return
        scope.launch {
            runCatching {
                gestureEntryPoint.automationSettings().enabled.collect { enabled ->
                    withContext(Dispatchers.Main.immediate) {
                        if (!isSessionAlive(sessionId)) return@withContext
                        val wasEnabled = AutomationRuntimeController.snapshot().userEnabled
                        AutomationRuntimeController.setUserEnabled(enabled)
                        // 手动重新开启时，旧的空闲轮询可能仍需等待 30 秒。
                        if (enabled && !wasEnabled && automaticCaptureAllowed()) scheduleEarlyPoll()
                    }
                }
            }.onFailure { if (it !is CancellationException) Log.w(TAG, "读取自动记账开关失败", it) }
        }
        QuickGestureCache.onCodeChanged = { runCatching { syncFingerprintGestures() } }
        // v1.4.1：识屏灵敏度实时收集。每次连接只启动一条收集协程，重复 onServiceConnected 不会叠加。
        sensitivityJob?.cancel()
        sensitivityJob = scope.launch {
            try {
                gestureEntryPoint.automationSettings().recognitionSensitivity.collect { code ->
                    if (!isSessionAlive(sessionId)) return@collect
                    val mapped = PaymentSceneArbiter.Sensitivity.entries.getOrNull(code)
                        ?: PaymentSceneArbiter.Sensitivity.BALANCED
                    arbiterSensitivity = mapped
                    CaptureLog.i(applicationContext, "A11Y", "识屏灵敏度已应用=${mapped.name}")
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Log.w(TAG, "读取识屏灵敏度失败（保持均衡）", t)
            }
        }
        registerScreenStateReceiver()
        // v1.6.0：心跳独立于亮屏门控，只要服务绑定着就写；进程被杀后自然停止。
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
        mainHandler.removeCallbacks(screenPollRunnable)
        if (isScreenInteractive() || !screenReceiverRegistered) {
            mainHandler.postDelayed(screenPollRunnable, SCREEN_POLL_INTERVAL_MS)
            CaptureLog.i(applicationContext, "A11Y", "主动扫描已启动 间隔=${SCREEN_POLL_INTERVAL_MS}ms")
        } else {
            CaptureLog.i(applicationContext, "A11Y", "息屏，暂停主动扫描（亮屏后自动恢复）")
        }
    }

    /** v1.4.8：只关心亮 / 灭屏两个系统广播；注册失败不影响读屏主链路。 */
    private fun registerScreenStateReceiver() {
        if (screenReceiverRegistered) return
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenStateReceiver, filter)
            }
            screenReceiverRegistered = true
        }.onFailure {
            Log.w(TAG, "注册息屏广播失败（主动扫描仍按 isInteractive 兜底）", it)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 整个回调必须零异常逃出：无障碍服务一崩，ROM 就可能自动禁用它
        runCatching { dispatchEvent(event) }.onFailure { t ->
            timber.log.Timber.w(t, "accessibility event failed (service kept alive)")
        }
    }

    /**
     * v1.3.0 识屏主链路重写。
     *
     * 修掉的三个真凶：
     * 1. 旧 1.5s 去抖「解析前先占位」，第一个中间态事件吃掉窗口，真正的结果页事件被直接丢弃
     *    ——微信支付流程事件密集，这是「微信所有付款界面都识别失败」的主因；
     * 2. `event.source` 常只是发生变化的局部子树，不是整页；节点还被带到 IO 线程遍历，可能已失效；
     * 3. 完全不看 className / 页面类型，认不出「用户打开了付款界面」。
     *
     * 现在：后台读取当前活动窗口 → 纯文本快照 → 页面识别 → 付款界面只记录、成功页才提交；
     * 失败不再占用去抖窗口；微信空根节点做 3 次有界重读。
     */
    private fun dispatchEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val rawPackage = runCatching { event.packageName?.toString().orEmpty() }.getOrDefault("")
        // v1.3.13：在任何过滤之前记一条统计。
        // 用户「微信里没有任何反应、log 也没有」时，靠它区分「事件没到」和「事件到了被过滤」。
        val isPayment = PaymentScreenRecognizer.isPaymentPackage(rawPackage)
        val isWatched = ManualPageLearningCache.isWatchedPackage(rawPackage)
        runCatching {
            com.azu.bookkeeper.core.AccessibilityEventStats.onEvent(
                applicationContext, rawPackage, event.eventType, isPayment
            )
        }
        if ((!isPayment && !isWatched) || !automaticCaptureAllowed()) return
        val packageName = PaymentScreenRecognizer.normalizePackage(rawPackage)
        val className = runCatching { event.className?.toString().orEmpty() }.getOrDefault("")

        val parser = runCatching { deps.parser() }.getOrNull() ?: return
        val sid = connectionSessionId
        if (!isSessionAlive(sid)) return
        // 阶段 C：支付白名单里的窗口切换 = 高优先级关键页面事件（不合并、不节流）；
        // 内容变化事件合并 + 节流；被学习的非支付包走低优先级旁路。
        val isWindowChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val priority = when {
            isPayment && isWindowChange -> RecognitionPriority.HIGH
            isPayment -> RecognitionPriority.NORMAL
            else -> RecognitionPriority.LOW
        }
        // 只跨线程传递窗口编号，避免保存过期的事件节点。
        val eventWindowId = event.windowId
        if (isPayment && (isWindowChange || (packageName == PaymentScreenRecognizer.WECHAT && pollMisses > 0))) {
            scheduleEarlyPoll()
        }
        val dispatcher = runCatching { deps.ioDispatcher() }.getOrDefault(Dispatchers.IO)
        runCatching { recognitionScheduler.markCurrentPage(packageName) }
        recognitionScheduler.submit(
            RecognitionRequest(
                trigger = RecognitionTrigger.EVENT,
                priority = priority,
                sessionId = sid,
                mergeKey = "event:$packageName",
                pageKey = packageName,
                timeoutMs = EVENT_TASK_TIMEOUT_MS
            )
        ) {
            try {
                withContext(dispatcher) {
                    if (!isSessionAlive(sid)) return@withContext
                    if (!automaticCaptureAllowed()) return@withContext
                    // 事件可能来自微信的子窗口。只重读同包前台，截图前后仍严格核对实际窗口 ID。
                    val frame = windowFrame(packageName, eventWindowId, allowWechatHost = true) ?: return@withContext
                    val text = frame.text
                    if (!isSessionAlive(sid)) return@withContext
                    if (isPayment && text.isEmpty()) {
                        scheduleScreenshotFallback(parser, packageName, className, frame.id, fromNodeReview = true)
                        return@withContext
                    }
                    if (WechatReceipt.needsVisualDetail(packageName, text)) {
                        scheduleScreenshotFallback(parser, packageName, className, frame.id)
                    }
                    if (BillPagePolicy.rejectScreen(packageName, text)) {
                        observeCashier(packageName, text)
                        if (isPayment && !BillPagePolicy.blockBeforeScreenshot(packageName, text)) {
                            logScreenThrottled("节点门禁拒绝转截图复核(事件) gate=${BillPagePolicy.rejectScreenReason(packageName, text)} pkg=$packageName preview=${ScreenTextCollector.preview(text)}")
                            scheduleScreenshotFallback(parser, packageName, className, frame.id)
                        } else if (isPayment) {
                            logScreenThrottled("rejectScreen 事件短路 gate=${BillPagePolicy.rejectScreenReason(packageName, text)} pkg=$packageName")
                        }
                        return@withContext
                    }
                    // v1.5.0：非支付但被学习过的 App 只走「已学习页面」旁路，
                    // 不进入支付状态机，避免把普通页面误当支付场景。
                    if (!isPayment) {
                        processLearnedPageOnly(packageName, text)
                        return@withContext
                    }
                    // v1.3.35 D2：事件链路也必须过状态机，IDLE 下即使收到内容变化事件也不识别
                    advanceArbiter(packageName, text, System.currentTimeMillis())
                    if (!arbiterAllowsRecognition()) {
                        // v1.5.0：已学习页面不依赖支付状态机（用户可能直接从订单页打开）
                        // v1.7.9：主链凭据页主链优先，避免学习旁路与主链并行双记账/双弹卡。
                        val looksMainReceipt = PaymentScreenRecognizer.looksLikeReceipt(text) || BillPagePolicy.hasEvidence(text)
                        if (!looksMainReceipt && maybeLearnedAutoCapture(packageName, text)) return@withContext
                        // v1.3.38：IDLE 不再顺带挡死截图 OCR 兜底，见 mustFallbackToOcrInIdle 注释。
                        if (mustFallbackToOcrInIdle(text, className)) {
                            scheduleScreenshotFallback(parser, packageName, className)
                        }
                        return@withContext
                    }
                    processScreenText(packageName, className, text)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                timber.log.Timber.w(t, "event parse failed (service kept alive)")
            }
        }
    }

    /**
     * v1.3.35 D2：用一帧读屏文本推进状态机，返回推进后的状态。
     * 凭据判定复用 [PaymentEvidence]，不修改冻结对象；状态转移全在纯函数里。
     */
    private fun advanceArbiter(packageName: String, text: String, nowMs: Long) {
        runCatching { synchronized(recognitionLock) {
            val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
            // v1.4.8（C-01）：包名变化 / 距上次证据帧超过 ARMED_TIMEOUT_MS 时轮换会话。
            // 旧实现 sessionId 永不轮换，昨天在微信留下的证据计数今天仍有效，
            // 「同包 + 同会话 + 间隔 800ms」的两帧时序防护形同虚设。
            rotateArbiterSessionIfNeeded(pkg, nowMs)
            // v1.4.8（C-01）：每轮派发 TICK，让 ARMED 的 120s 超时真正生效；
            // 旧实现 TICK 从未派发，状态机可能长期卡在 ARMED / CAPTURING。
            val tick = PaymentSceneArbiter.reduce(
                arbiterState, arbiterMemory, PaymentSceneArbiter.Event.TICK(nowMs),
                nowMs, arbiterSensitivity
            )
            arbiterState = tick.state
            arbiterMemory = tick.memory
            val hasEvidence = BillPagePolicy.hasEvidence(text)
            if (hasEvidence && arbiterState == PaymentSceneArbiter.SceneState.IDLE &&
                com.azu.bookkeeper.automation.capture.NotificationEvidence.consume(pkg, nowMs)) {
                val armed = PaymentSceneArbiter.reduce(arbiterState, arbiterMemory,
                    PaymentSceneArbiter.Event.NOTIFICATION_ARRIVED(nowMs, pkg), nowMs, arbiterSensitivity)
                arbiterState = armed.state
                arbiterMemory = armed.memory
            }
            val event = if (hasEvidence) {
                PaymentSceneArbiter.Event.FRAME(pkg, true, nowMs, arbiterSessionId)
            } else {
                noEvidenceFrames += 1
                PaymentSceneArbiter.Event.NO_EVIDENCE_FRAMES(noEvidenceFrames)
            }
            val transition = PaymentSceneArbiter.reduce(
                arbiterState, arbiterMemory, event, nowMs, arbiterSensitivity
            )
            arbiterState = transition.state
            arbiterMemory = transition.memory
            if (hasEvidence) {
                noEvidenceFrames = 0
                arbiterSessionAnchorAt = nowMs
            }
            arbiterLastPackage = pkg
            // v1.4.7 耗电优化：SCENE 帧日志原本每 150ms 一条，是 CaptureLog 热路径的
            // 最大来源。状态变化必记（诊断价值最高的时刻），其余最多 1 秒一条。
            val sceneKey = "${transition.state.name}/$hasEvidence"
            val nowForSceneLog = System.currentTimeMillis()
            if (sceneKey != lastLoggedScene || nowForSceneLog - lastSceneLogAt >= 1_000L) {
                lastLoggedScene = sceneKey
                lastSceneLogAt = nowForSceneLog
                com.azu.bookkeeper.core.CaptureLog.forceInfo(
                    applicationContext, "SCENE",
                    "arbiter pkg=$pkg evidence=$hasEvidence state=${transition.state.name}"
                )
            }
        } }
    }

    /**
     * v1.4.8（C-01）：会话轮换。
     * - 首次使用：生成 sessionId；
     * - 包名变化：先派发 PACKAGE_LEFT 回到 IDLE，再换新会话；
     * - 距上次证据帧超过 ARMED_TIMEOUT_MS：派发 SESSION_EXPIRED 清空证据累计。
     */
    private fun rotateArbiterSessionIfNeeded(pkg: String, nowMs: Long) {
        val packageChanged = arbiterLastPackage.isNotBlank() && arbiterLastPackage != pkg
        val sessionExpired = arbiterSessionId.isNotBlank() &&
            arbiterSessionAnchorAt > 0L &&
            nowMs - arbiterSessionAnchorAt >= PaymentSceneArbiter.ARMED_TIMEOUT_MS
        if (arbiterSessionId.isBlank() || packageChanged || sessionExpired) {
            val resetEvent = when {
                packageChanged -> PaymentSceneArbiter.Event.PACKAGE_LEFT
                sessionExpired -> PaymentSceneArbiter.Event.SESSION_EXPIRED
                else -> null
            }
            if (resetEvent != null) {
                val transition = PaymentSceneArbiter.reduce(
                    arbiterState, arbiterMemory, resetEvent, nowMs, arbiterSensitivity
                )
                arbiterState = transition.state
                arbiterMemory = transition.memory
                noEvidenceFrames = 0
            }
            arbiterSessionId = java.util.UUID.randomUUID().toString()
            arbiterSessionAnchorAt = nowMs
        }
        arbiterLastPackage = pkg
    }

    /** v1.4.8（C-01）：离开支付包名 → PACKAGE_LEFT，状态与证据累计立即归零。 */
    private fun advanceArbiterLeave() {
        runCatching { synchronized(recognitionLock) {
            if (arbiterState != PaymentSceneArbiter.SceneState.IDLE ||
                arbiterSessionId.isNotBlank()
            ) {
                val transition = PaymentSceneArbiter.reduce(
                    arbiterState, arbiterMemory, PaymentSceneArbiter.Event.PACKAGE_LEFT,
                    System.currentTimeMillis(), arbiterSensitivity
                )
                arbiterState = transition.state
                arbiterMemory = transition.memory
            }
            arbiterSessionId = ""
            arbiterLastPackage = ""
            arbiterSessionAnchorAt = 0L
            noEvidenceFrames = 0
        } }
    }

    /** D2：IDLE 不进识别链；ARMED 只做轻量判定，CAPTURING 才允许 OCR / 全速提交。 */
    private fun arbiterAllowsRecognition(): Boolean = synchronized(recognitionLock) {
        arbiterState == PaymentSceneArbiter.SceneState.CAPTURING ||
            arbiterState == PaymentSceneArbiter.SceneState.ARMED
    }

    /**
     * v1.3.38：状态机停在 IDLE 时，是否仍要把这一屏交给截图 OCR 兜底。
     *
     * 为什么必须留这条路：v1.3.35 D2 把「未武装不识别」提到了识别链最前面，本意是
     * 别让广告页 / 游戏弹窗的文案变成脏账。但自绘 / WebView 的支付页（微信转账·收款
     * 结果页、抖音订单页）在无障碍节点树里**读不到任何文字**，于是
     * [PaymentEvidence.hasEvidence] 永远为 false → 状态机永远停在 IDLE →
     * 截图 OCR（唯一能救这类页面的兜底）被一起挡死。表现就是用户反馈的
     * 「本来能识别的转账 / 收款界面又不识别了」「抖音订单界面也不识别了」。
     * 给凭据词表加词救不了：节点是空的，加什么词都匹配不上。
     *
     * 代价可控：调用方已经确认前台是支付白名单包名（微信 / 抖音 / 支付宝 / 银联 / 银行），
     * 且 [scheduleScreenshotFallback] 内部本来就有 15s 节流、同屏指纹去重、下载期让路，
     * 以及静默页 / 通知栏 / 微信非交易页三道门禁。所以最坏情况只是「为一张没识别过的
     * 支付应用画面每 15 秒多截一次图」，不会把非支付页面变成账单候选。
     */
    private fun mustFallbackToOcrInIdle(text: String, className: String): Boolean {
        // ① 节点完全读不到 / 只有零星几个字：典型自绘支付页，除了 OCR 没有别的办法。
        if (text.isBlank() || ScreenTextCollector.isSparse(text)) return true
        // ② 文案像交易页（支付 / 转账 / 收款 / 订单…）却没命中凭据：证据画在自绘层里。
        if (PAGE_HINTS.any { text.contains(it) }) return true
        // ③ 类名像结果页：与节点链路 UNKNOWN 分支的截图条件同口径。
        return className.isNotBlank() && PaymentScreenRecognizer.looksLikeResultClass(className)
    }

    /**
     * v1.3.25：识别与提交逻辑抽成独立入口。
     * 事件链路（dispatchEvent）与主动扫描（screenPollRunnable）共用同一套，
     * 避免两条链路判定口径漂移；静默期与指纹去重仍在 submitCapture 内生效。
     */
    private fun processScreenText(
        packageName: String,
        className: String,
        text: String,
        /** v1.3.28：来自主动扫描。扫描每 2.5s 一次，空文本时不必再排「有界重读」，
         *  节点本身就是空的，重读多少次都一样，直接交给截图兜底（另有 15s 节流）。 */
        fromPoll: Boolean = false
    ) {
        if (!isSessionAlive()) {
            logScreenThrottled("旧会话结果丢弃 pkg=$packageName")
            return
        }
        // v1.5.4：无障碍事件路径也记录当前屏（覆盖「非支付 / 未学习」包），
        // 保证用户从任意上一屏进入当前页时，主动识屏能取到上级页指纹。
        if (text.isNotBlank()) {
            AdjacentPageTracker.observe(packageName, text)
            runCatching { recognitionScheduler.markCurrentPage(packageName) }
        }
        // v1.3.26：不再对空文本早退。微信账单页节点本来就是空的，
        // 早退会让主动扫描永远空转（真机：扫描已启动但零识别）。
        // 空文本交给 UNKNOWN 分支触发截图 OCR 兜底。
        // v1.3.34：安全闸门，先于一切识别。通知栏「暂停识屏」后所有源立即停手；
        // 收银台 / 密码输入 / 付款码页直接闭眼，既不提交也不截图（防密码被 OCR 采集）。
        if (com.azu.bookkeeper.core.AutomationPause.isPaused(applicationContext)) {
            logScreenThrottled("一键暂停中，跳过全部识屏 pkg=$packageName")
            return
        }
        val parser = runCatching { deps.parser() }.getOrNull() ?: return
        if (PaymentSceneSilencer.shouldSilence(text)) {
            logScreenThrottled(
                "支付现场静默 pkg=$packageName cls=$className reason=${PaymentSceneSilencer.reason(text)}"
            )
            return
        }
        // v1.3.32：看视频时消息弹窗会把下拉通知栏节点混进快照，且类名可能来自旧窗口。
        // 没有单笔凭据的通知栏快照整轮跳过；有凭据时也清掉不可信类名再判定。
        if (ForegroundShadeGuard.shouldSkip(text)) {
            logScreenThrottled(
                "通知栏/状态栏快照跳过 pkg=$packageName cls=$className " +
                    "preview=${ScreenTextCollector.preview(text)}"
            )
            return
        }
        // v1.3.33：微信会话列表 / 我页 / 联系人资料页只有用户信息，转账气泡里的
        // 「对方已收款」会被冻结词表判成 SUCCESS。按页面结构整轮跳过：
        // 不识别、不有界重读、不截图 OCR、不提交。真实支付页不会带微信底部 tab。
        val nonPayment = WechatNonPaymentPageGuard.evaluate(packageName, text)
        if (nonPayment.skip) {
            logScreenThrottled(
                "微信非交易页面跳过 pkg=$packageName cls=$className " +
                    "reason=${nonPayment.reason} preview=${ScreenTextCollector.preview(text)}"
            )
            return
        }
        // v1.5.4：抖音推荐 / 关注 / 同城等视频流页面——别人晒的订单截图带「实付 / 订单号」，
        // 冻结词表会判 SUCCESS。视频结构判据优先于文本凭据，整轮跳过，不自动记账。
        val douyinFeed = DouyinVideoFeedGuard.evaluate(packageName, text)
        if (douyinFeed.skip) {
            logScreenThrottled(
                "抖音视频流跳过 pkg=$packageName cls=$className " +
                    "reason=${douyinFeed.reason} preview=${ScreenTextCollector.preview(text)}"
            )
            return
        }
        val effectiveClassName = ForegroundShadeGuard.classNameForRecognition(className, text)

        // v1.4.0：新 Pipeline 旁路判定 + unknown_pages 记录。
        // 四道闸门：Gate1 包名白名单 → Gate3 PageSignature 白名单 + 全局黑名单
        // → 未命中记录 unknown_pages，不阻塞主链路，不影响冻结的 PaymentScreenRecognizer。
        // v1.4.7：观察模式旁路对识别零贡献（种子签名全 verified=false/autoCommit=false），
        // 但每帧都做 2 次 Room 查询 + 可能写库 + 多条日志。
        // v1.4.8（B-05）：改用服务自身 scope（随 onDestroy 取消），不再 GlobalScope 泄漏；
        // 节流从 30s 放宽到 5 分钟，只保留诊断价值。保留调用形态与位置（静态一致性脚本钉住）。
        val pipelineNow = System.currentTimeMillis()
        if (pipelineNow - lastPipelineEvaluateAt >= PIPELINE_THROTTLE_MS) {
            lastPipelineEvaluateAt = pipelineNow
            runCatching {
                val platformDao = deps.platformRegistryDao()
                val signatureDao = deps.pageSignatureDao()
                val unknownDao = deps.unknownPageDao()
                val dispatcher = runCatching { deps.ioDispatcher() }.getOrDefault(kotlinx.coroutines.Dispatchers.IO)
                scope.launch(dispatcher) {
                    PipelineOrchestrator.evaluate(
                        applicationContext,
                        packageName, text,
                        platformDao, signatureDao, unknownDao
                    )
                }
            }.onFailure {
                CaptureLog.w(applicationContext, "Pipeline", "旁路评估异常: ${it.message}")
            }
        }

        val recognition = WechatReceipt.classify(packageName, effectiveClassName, text)
        if (recognition.reason.startsWith("chat")) return
        val sparse = ScreenTextCollector.isSparse(text)
        // v1.3.23 · 受 [问题一-全场景触发] 约束：结构性判定提到分支之前。
        // 有些微信成功页带「支付金额」标签，会被旧词表判成 ENTRY 后直接 return；
        // 有些只有「支付成功 + ¥xx」没有单号，会落到 UNKNOWN 后什么都不做。
        // 两种情况都在这里统一识别为最终页，并补上场景 / 收支方向。
        val wechatFinal = packageName == PaymentScreenRecognizer.WECHAT &&
            WechatPayFinalPageResolver.isFinalPayPage(text)
        val effectiveRecognition = if (wechatFinal &&
            (recognition.screen == PaymentScreen.ENTRY || recognition.screen == PaymentScreen.UNKNOWN)
        ) {
            recognition.copy(
                screen = PaymentScreen.SUCCESS,
                reason = "wechatFinalPage",
                confidence = 0.86f,
                scene = WechatPayFinalPageResolver.scene(text),
                direction = WechatPayFinalPageResolver.direction(text)
            )
        } else recognition

        // v1.3.31（P1-1）：冻结文件 PaymentScreenRecognizer 的 hasOrderId 一个字未改。
        // 抖音订单在进入提交前用严格版再判一次：必须有「标签 + 长数字」，
        // 列表页 / 仅标题「订单」/ 只有价格的页面一律不提交。
        if (effectiveRecognition.scene == PaymentScene.DOUYIN_ORDER &&
            !StrictOrderId.hasOrderId(ScreenTextCollector.refine(packageName, text))
        ) {
            logScreenThrottled(
                "抖音订单号证据不足，跳过提交 pkg=$packageName preview=${ScreenTextCollector.preview(text)}"
            )
            return
        }

        // v1.4.8（C-06）：统一用 effectiveRecognition 分流。
        // 旧实现 when(recognition.screen) + if(wechatFinal) 特判，将来若
        // WechatPayFinalPageResolver 把 DETAIL 升级成 SUCCESS，分支不会跟着走。
        when (effectiveRecognition.screen) {
            PaymentScreen.ENTRY -> {
                // 重新进入收银台 = 新一轮支付，解除上一轮成功页的静默锁
                settledPackages.remove(packageName)
                // v1.6.0：记录新一轮付款起点，让上一单的跨页去重不再拦这一笔
                PaymentOrderSession.onEntry(
                    packageName, System.currentTimeMillis()
                )
                // v1.3.6：收银台阶段金额/商户最清晰，先缓存；成功页字段缺失时补齐
                rememberPendingPayment(packageName, text)
                logScreenThrottled(
                    "付款界面 pkg=$packageName cls=$className reason=${effectiveRecognition.reason} " +
                        "len=${text.length} sparse=$sparse preview=${ScreenTextCollector.preview(text)}"
                )
                return
            }
            PaymentScreen.DETAIL -> {
                // v1.3.1：账单详情不再丢弃。它常是「同一笔付款记录」的唯一现场，
                // 提交后 CaptureCoordinator 才会跑去重 → 底部轻卡片提醒「已记过」。
                logScreenThrottled(
                    "账单详情（提交去重） pkg=$packageName cls=$className reason=${effectiveRecognition.reason} " +
                        "len=${text.length} preview=${ScreenTextCollector.preview(text)}"
                )
            }
            PaymentScreen.UNKNOWN -> {
                // v1.3.22 问题一方案 D：事件已到达但未命中场景 → 显式标记「待完善场景」，
                // 让用户复制 log 时一眼看出该补哪类原文；不改任何触发词表（冻结）。
                val looksReceipt = PaymentScreenRecognizer.looksLikeReceipt(text) || "成功付款" in text
                logScreenThrottled(
                    "未识别【待完善场景】pkg=$packageName cls=$className len=${text.length} " +
                        "sparse=$sparse hasReceipt=$looksReceipt wechatFinal=$wechatFinal " +
                        "preview=${ScreenTextCollector.preview(text)}"
                )
                if (looksReceipt) {
                    logScreenThrottled(
                        "最终页兜底提交 pkg=$packageName reason=${effectiveRecognition.reason} " +
                            "scene=${effectiveRecognition.scene} dir=${effectiveRecognition.direction}"
                    )
                    submitCapture(
                        parser, packageName, className, effectiveRecognition,
                        ScreenTextCollector.refine(packageName, text)
                    )
                    return
                }
                // v1.5.0：用户手动识屏学过的页面——交给学习旁路，不再走截图 OCR 兜底。
                // 这正好覆盖「白名单 App 里的非标准页面」（比如某银行自绘订单页）：
                // 普通规则识别不了，但用户已经用行动表明这个页面值得记。
                if (maybeLearnedAutoCapture(packageName, text)) {
                    logScreenThrottled("已学习页面接管 pkg=$packageName")
                    return
                }
                // 文本稀疏（v1.3.0「只剩支付两字」的现场）或类名像结果页 → 有界重读
                if (!fromPoll &&
                    (sparse || (className.isNotBlank() && PaymentScreenRecognizer.looksLikeResultClass(className)))
                ) {
                    val gen = synchronized(recognitionLock) { ++retryGeneration }
                    scheduleResultRetry(parser, packageName, className, 1, gen)
                }
                // v1.3.12：节点完全读不到（微信账单详情这类自绘 / WebView 页面）时，
                // 重读多少次都是空。退到截图 OCR —— 这是 realme 用户
                // 「自动识别不到订单场景」的唯一可行兜底。
                // v1.3.18：再加上「有文本但没有交易证据」的情况。微信付款记录页外层
                // 常能读到标题和按钮，金额却只画在 WebView 里：文本不稀疏 → 旧逻辑既不
                // 重读也不 OCR，表现为「打开了付款记录却什么都不发生」。
                val hasSignal = PaymentScreenRecognizer.hasTransactionSignal(text)
                val looksLikePaymentPage = PAGE_HINTS.any { text.contains(it) } ||
                    (className.isNotBlank() && PaymentScreenRecognizer.looksLikeResultClass(className))
                if (sparse || text.isBlank() || (!hasSignal && looksLikePaymentPage)) {
                    scheduleScreenshotFallback(parser, packageName, className)
                }
                return
            }
            PaymentScreen.SUCCESS -> Unit
        }
        submitCapture(
            parser, packageName, className, effectiveRecognition,
            ScreenTextCollector.refine(packageName, text)
        )
    }

    /** 所有「不提交」分支也留一条节流日志，用户复制 log 时能看出到底读到了什么。 */
    private fun logScreenThrottled(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastEntryAt < ENTRY_LOG_INTERVAL_MS) return
        lastEntryAt = now
        runCatching {
            com.azu.bookkeeper.core.CaptureLog.forceInfo(applicationContext, "SCREEN", message)
        }
    }

    /**
     * 前台窗口解析：纯选择逻辑在 ForegroundTarget.select（可 JVM 单测），这里只做节点映射。
     * 优先 rootInActiveWindow 对应窗口；SystemUI 面板残留 isActive 不再一票否决前台应用。
     */
    private fun foreground(): Pair<ForegroundTarget.State, AccessibilityNodeInfo?> {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val pkg = root?.let { windowPackage(it) }.orEmpty()
        val metrics = resources.displayMetrics
        val rawWindows = runCatching { windows }.getOrNull().orEmpty()
        val candidates = rawWindows.map { window ->
            val bounds = Rect()
            runCatching { window.getBoundsInScreen(bounds) }
            val type = runCatching { window.type }.getOrDefault(-1)
            val windowPkg = if (root != null && root.windowId == window.id) pkg
                else if (type == AccessibilityWindowInfo.TYPE_APPLICATION) runCatching {
                    window.root?.packageName?.toString()?.let { PaymentScreenRecognizer.normalizePackage(it) }.orEmpty()
                }.getOrDefault("")
                else ""
            ForegroundTarget.WindowCandidate(
                id = window.id,
                packageName = windowPkg,
                isApp = type == AccessibilityWindowInfo.TYPE_APPLICATION,
                isSystem = type == AccessibilityWindowInfo.TYPE_SYSTEM,
                isActive = runCatching { window.isActive }.getOrDefault(false),
                isFocused = runCatching { window.isFocused }.getOrDefault(false),
                width = bounds.width(),
                height = bounds.height(),
                layer = runCatching { window.layer }.getOrDefault(0)
            )
        }
        val selection = ForegroundTarget.select(
            activeRootId = root?.windowId ?: -1,
            activeRootPkg = pkg,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            windows = candidates
        )
        if (selection.state != ForegroundTarget.State.APP) return selection.state to null
        val targetId = selection.windowId
        if (targetId != null && root != null && root.windowId == targetId) return selection.state to root
        val targetWindow = rawWindows.firstOrNull { it.id == targetId }
        val node = targetWindow?.let { w -> runCatching { w.root }.getOrNull() }
            ?: if (root != null && root.windowId == targetId) root else null
        return selection.state to node
    }

    fun foregroundState(): ForegroundTarget.State = runCatching { foreground().first }
        .getOrDefault(ForegroundTarget.State.UNKNOWN)

    private fun activeRoot(): AccessibilityNodeInfo? = runCatching { foreground().second }.getOrNull()

    private fun matchingRoot(pkg: String, windowId: Int): AccessibilityNodeInfo? =
        activeRoot()?.takeIf { BillPagePolicy.matchesWindow(pkg, windowId, windowPackage(it), it.windowId) }

    // 自绘页可能没有 root。仅当系统仍将这个事件的同一应用窗口标为活动时允许空帧兜底。
    // null 表示现场不符，空字符串表示已核实窗口但缺少节点。
    private data class WindowFrame(val id: Int, val text: String)

    private fun windowText(pkg: String, id: Int): String? = windowFrame(pkg, id)?.text

    /** OCR 完成后确认用户仍停留在同一目标 App 窗口（不依赖节点文本逐字相等）。 */
    private fun ocrWindowStillMatches(pkg: String, expectedWindow: Int): Boolean {
        val target = PaymentScreenRecognizer.normalizePackage(pkg)
        val (state, root) = foreground()
        if (state != ForegroundTarget.State.APP) return false
        if (root != null && PaymentScreenRecognizer.normalizePackage(windowPackage(root)) == target) return true
        if (expectedWindow < 0) return false
        val active = runCatching { windows.firstOrNull { it.isActive } }.getOrNull() ?: return false
        return active.id == expectedWindow && active.type == AccessibilityWindowInfo.TYPE_APPLICATION
    }

    private fun windowFrame(pkg: String, id: Int, allowWechatHost: Boolean = false): WindowFrame? {
        val (state, root) = foreground()
        if (state == ForegroundTarget.State.PANEL) return null
        if (root != null) {
            val expected = if (allowWechatHost && pkg == PaymentScreenRecognizer.WECHAT) -1 else id
            if (!BillPagePolicy.matchesWindow(pkg, expected, windowPackage(root), root.windowId)) return null
            return WindowFrame(root.windowId, visibleText(root))
        }
        if (id < 0) return null
        val active = runCatching { windows.firstOrNull { it.isActive } }.getOrNull() ?: return null
        return if (active.id == id && active.type == AccessibilityWindowInfo.TYPE_APPLICATION) WindowFrame(id, "") else null
    }

    private fun visibleText(root: AccessibilityNodeInfo): String {
        val bounds = runCatching { Rect().also { root.getBoundsInScreen(it) } }.getOrNull()
        val dm = resources.displayMetrics
        val screenRect = Rect(0, 0, dm.widthPixels, dm.heightPixels)
        val clip = if (bounds != null && !bounds.isEmpty) {
            Rect(bounds).apply { if (!intersect(screenRect)) setEmpty() }
        } else null
        // 根窗口大半落在物理屏幕之外（ViewPager 相邻页 / 过渡动画残留窗口，如 Rect(1264,0-2528,2780) 或
        // 仅右缘 13% 压屏的 Rect(1095,0-2359,2780)），其露出的右边缘常带列表「待付款」标签，不能拼进当前页文本。
        val rootArea = if (bounds != null && !bounds.isEmpty) bounds.width().toLong() * bounds.height().toLong() else 0L
        val clipArea = if (clip != null && !clip.isEmpty) clip.width().toLong() * clip.height().toLong() else 0L
        if (rootArea > 0L && clipArea * 2L < rootArea) return ""
        val text = ScreenTextCollector.collectVisible(root, clip?.takeUnless { it.isEmpty },
            PaymentScreenRecognizer.normalizePackage(windowPackage(root)) == PaymentScreenRecognizer.WECHAT)
        val pkg = windowPackage(root)
        if (text.isBlank() && PaymentScreenRecognizer.isPaymentPackage(pkg)) {
            val rawLen = runCatching { ScreenTextCollector.collect(root).length }.getOrDefault(-1)
            CaptureLog.i(
                applicationContext, "SCREEN",
                "节点可见文本为空诊断 pkg=$pkg cls=${runCatching { root.className }.getOrNull()} " +
                    "children=${runCatching { root.childCount }.getOrDefault(-1)} " +
                    "无过滤collect字数=$rawLen bounds=$bounds"
            )
        }
        return text
    }

    // 收银台不允许写账，但需要结束上一笔同额支付的静默期。
    private fun observeCashier(pkg: String, text: String) {
        if (!BillPagePolicy.isCashier(pkg, text)) return
        synchronized(recognitionLock) {
            settledPackages.remove(pkg)
            PaymentOrderSession.onEntry(pkg)
        }
    }

    private fun submitCapture(
        parser: AccessibilityCaptureParser,
        packageName: String,
        className: String,
        recognition: PaymentScreenRecognizer.Recognition,
        text: String,
        /** v1.3.26：截图 OCR 的行坐标；节点读屏链路为空。 */
        ocrLines: List<com.azu.bookkeeper.automation.ocr.OcrLine> = emptyList()
    ) {
        if (BillPagePolicy.rejectScreen(packageName, text) || recognition.screen == PaymentScreen.ENTRY ||
            recognition.reason.startsWith("chat")) return
        if (com.azu.bookkeeper.automation.dedup.ScreenRepeatGuard.shared.skip(
                packageName, text, System.currentTimeMillis())) return
        if (BillPagePolicy.needsAmount(text)) {
            // 标题先到、金额后到：不能提前进入静默期，否则完整帧会被当作重复。
            if (ocrLines.isEmpty()) scheduleScreenshotFallback(parser, packageName, className)
            return
        }
        if (!BillPagePolicy.canSubmit(recognition, text, packageName)) return
        // 阶段 B：旧连接会话（已解绑 / 已销毁）的结果一律不得提交账单
        val sid = connectionSessionId
        if (!isSessionAlive(sid)) {
            logScreenThrottled("旧会话结果丢弃（提交前） pkg=$packageName")
            return
        }
        // v1.5.4：提交前最后一道抖音视频流门禁——重读 / OCR 期间用户可能滑到下一屏视频。
        if (DouyinVideoFeedGuard.shouldSkip(packageName, text)) {
            logScreenThrottled("抖音视频流提交前拦下 pkg=$packageName preview=${ScreenTextCollector.preview(text)}")
            return
        }
        // v1.3.34：异步兜底——暂停可能在截图 / 重读排队后发生，提交前再读一次状态，
        // 保证「按了暂停就一笔都不落」，包括已经进入 OCR 回调的那一帧。
        if (com.azu.bookkeeper.core.AutomationPause.isPaused(applicationContext)) return
        // v1.6.0：支付中间页（收银台 / 确认付款）不提交——钱还没扣走，记了就会和成功页/账单页重复
        if (recognition.screen != PaymentScreen.SUCCESS && PaymentEntryGuard.isEntryLike(text)) {
            logScreenThrottled("支付中间页跳过 pkg=$packageName preview=${ScreenTextCollector.preview(text)}")
            return
        }
        val now = System.currentTimeMillis()
        // 阶段 C：去重状态 / 静默期 / 同单会话 / 状态机提交后的读写统一加锁，避免并发任务各提交一次。
        synchronized(recognitionLock) {
        val fingerprint = (packageName + text).hashCode().toLong()
        if (fingerprint == lastSuccessFingerprint && now - lastSuccessAt < SUCCESS_DEDUP_MS) return
        // v1.3.4 核心：同一轮支付成功后，本包名进入静默期。期间成功页/详情页的
        // 所有重试链、事件潮一律不再提交，从源头消灭「同一笔被提交多次 → 命中去重弹重复」。
        // v1.3.5：静默期带金额指纹——金额不同说明是另一笔（用户连续查看消费记录），必须放行。
        // v1.3.11：再加交易时间指纹。账单详情/转账记录页面上写着「支付时间 / 转账时间」，
        // 同一笔反复识屏时间一致 → 继续静默；连续看两笔即使金额相同，时间不同 → 放行。
        // 用户再次进入付款界面（ENTRY）也会解除静默，下一笔照常识别。
        val mark = settledPackages[packageName]
        val money = MoneyKey.keyOf(text)
        val timeKey = ReceiptTimeResolver.transactionTimeKey(text)
        // v1.3.22 问题三方案 A：静默期判定抽成纯函数 SettledQuiet。
        // 旧逻辑「时间串不等就放行」会让转账详情页的时间抖动绕过静默期 → 同一笔收入记两遍。
        // 现在只有双方时间都能解析且确实不同才放行；转账/红包收入静默期与抖音同为 60s。
        val blocked = com.azu.bookkeeper.automation.dedup.SettledQuiet.shouldBlock(
            previous = mark,
            nowMillis = now,
            currentMoney = money,
            currentTimeKey = timeKey,
            scene = recognition.scene
        )
        if (blocked && fingerprint == lastSuccessFingerprint) {
            logScreenThrottled(
                "支付静默期跳过 pkg=$packageName 距上次提交=${now - mark!!.at}ms " +
                    "money=$money time=$timeKey scene=${recognition.scene}"
            )
            return
        }
        // 只压制同一画面的反复投递。不同画面的同额交易交给入账层比较订单号、商户和时间。
        if (fingerprint == lastSuccessFingerprint && timeKey.isBlank() &&
            PaymentOrderSession.shouldBlockSameOrder(packageName, money, now)) {
            logScreenThrottled(
                "同单跨页跳过 pkg=$packageName money=$money scene=${recognition.scene}"
            )
            return
        }
        PaymentOrderSession.markSubmitted(packageName, money, now)
        lastSuccessFingerprint = fingerprint
        lastSuccessAt = now
        settledPackages[packageName] =
            com.azu.bookkeeper.automation.dedup.SettledQuiet.Mark(now, money, timeKey)
        // v1.3.35 D2：提交成功后进入 10s 冷却，禁止旧证据再次触发识别
        runCatching {
            val transition = PaymentSceneArbiter.reduce(
                arbiterState, arbiterMemory, PaymentSceneArbiter.Event.SUBMITTED,
                now, arbiterSensitivity
            )
            arbiterState = transition.state
            arbiterMemory = transition.memory
            com.azu.bookkeeper.core.CaptureLog.forceInfo(
                applicationContext, "SCENE", "arbiter 提交后 →${transition.state.name}"
            )
        }
        }
        val dispatcher = runCatching { deps.ioDispatcher() }.getOrNull() ?: return
        com.azu.bookkeeper.core.CaptureLog.forceInfo(
            applicationContext, "SCREEN",
            "提交识别 pkg=$packageName cls=$className screen=${recognition.screen} " +
                "len=${text.length} reason=${recognition.reason} preview=${ScreenTextCollector.preview(text)}"
        )
        scope.launch {
            try {
                withContext(dispatcher) {
                    // 阶段 B：旧连接会话的结果不得提交账单
                    if (!isSessionAlive(sid) || !automaticCaptureAllowed()) return@withContext
                    parseAndCapture(packageName, recognition, text, now, parser, dispatcher, ocrLines, sid)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                timber.log.Timber.w(t, "accessibility parse failed (service kept alive)")
                runCatching {
                    com.azu.bookkeeper.core.CaptureLog.w(applicationContext, "A11Y", "读屏解析失败", t)
                }
            }
        }
    }

    /**
     * 收银台阶段把「即将支付的金额 / 商户」缓存 5 分钟。
     * 成功页常因为动画节点读不到金额，靠这份缓存补齐，解决「付了却识别失败」。
     */
    private fun rememberPendingPayment(packageName: String, text: String) {
        // v1.3.29：真机日志里 `收银台缓存 fen=4990/990/15801` 来自「秒杀 57.8 / 限时省92.21元 /
        // 券后价」这类促销数字，成功页字段缺失时会被补进账本 → 错账。
        // 只从带明确支付标签（实付 / 应付 / 支付金额 …）的行取金额，拿不到就只缓存商户。
        val money = com.azu.bookkeeper.automation.ocr.UiChromeText
            .paymentAmountFrom(text.lines()).orEmpty()
        // v1.3.31：金额统一走 Money.parse → 分，不再 Double*100 造成口径抖动
        val fen = com.azu.bookkeeper.core.Money.parse(money).takeIf { it != null && it > 0L } ?: 0L
        val merchant = extractMerchantHint(text)
        if (fen > 0L || merchant.isNotBlank()) {
            PendingPaymentCache.remember(packageName, fen, merchant)
            logScreenThrottled("收银台缓存 pkg=$packageName")
        }
    }

    /** 从收银台文案里找「收款方 / 付款给 / 商户」后面的名字，找不到返回空。 */
    private fun extractMerchantHint(text: String): String {
        val labels = listOf("收款方名称", "收款方", "收款人", "商户名称", "付款给", "转账给", "商家", "商户")
        for (line in text.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            for (label in labels) {
                val idx = line.indexOf(label)
                if (idx < 0) continue
                val value = line.substring(idx + label.length).trim().trim('：', ':', ' ')
                if (value.length in 2..24 && value.none { it.isDigit() }) return value
            }
        }
        return ""
    }

    /**
     * v1.3.12：节点读不到时的截图 OCR 兜底。
     *
     * 背景（realme RMX3888 / Android 37 真实日志）：微信账单详情是自绘 / WebView 页面，
     * `rootInActiveWindow` 读不到任何文本，重读 3 次依旧为空 —— 此时只有截图 OCR 能救。
     *
     * 约束，避免耗电与误记账：
     * 1. 只在支付包名内、只在节点文本稀疏 / 为空时触发；
     * 2. 15 秒节流，同一通道失败不重试；
     * 3. 截图后仍走 `PaymentScreenRecognizer.classify`，页面不是支付页就丢弃；
     * 4. 提交后进入常规静默期与去重，不会重复记账。
     */
    private fun scheduleScreenshotFallback(
        parser: AccessibilityCaptureParser,
        packageName: String,
        className: String,
        eventWindowId: Int? = null,
        /** v1.7.9：近白/少字/未加载完成帧的即时重试序号（0 = 普通触发；1..2 = 延迟 1~1.7s 快速重截，绕过 15s 节流）。 */
        quickRetry: Int = 0,
        fromNodeReview: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        // v1.3.34：暂停时连截图都不做——支付密码页一旦被拍下来就有泄露面，必须彻底闭眼
        if (com.azu.bookkeeper.core.AutomationPause.isPaused(applicationContext)) return
        // v1.3.31（P1-3）：连续 OCR 失败时按 15→30→60→120s 退避，成功立刻归零
        // v1.7.9：快速重截轮只守最小间隔，不触发 15s 长退避，避免 WebView 首帧白屏后干等 15 秒。
        val fastLane = quickRetry > 0 || fromNodeReview
        val retryInterval = if (fastLane) QUICK_RETRY_MIN_GAP_MS else OcrFailureBackoff.intervalFor(ocrFailures)
        if (now - lastShotFallbackAt < retryInterval) return
        // v1.3.15：更新包下载期间关闸。截图 + 中文 OCR 会跟单线程下载抢 CPU / IO，
        // 用户看到的「下载越下越慢」有这一份；此时只保留读节点这条零成本路径。
        if (CaptureBudget.isBusy) {
            logScreenThrottled("截图兜底跳过：正在下载更新，先让出 CPU pkg=$packageName")
            return
        }
        val channels = runCatching { deps.channels() }.getOrNull() ?: return
        if (!channels.anyChannelReady()) {
            logScreenThrottled("截图兜底跳过：两条通道都不可用 pkg=$packageName")
            return
        }
        val dispatcher = runCatching { deps.ioDispatcher() }.getOrNull() ?: return
        val sid = connectionSessionId
        if (!isSessionAlive(sid)) return
        val expectedWindow = eventWindowId ?: matchingRoot(packageName, -1)?.windowId ?: -1
        com.azu.bookkeeper.core.CaptureLog.forceInfo(
            applicationContext, "SCREEN",
            "节点为空，转截图 OCR pkg=$packageName cls=$className"
        )
        // 阶段 C：截图 OCR 走统一调度器（合并 + 并发上限），Bitmap 在所有路径 finally 释放。
        recognitionScheduler.submit(
            RecognitionRequest(
                trigger = if (fastLane) RecognitionTrigger.RETRY else RecognitionTrigger.OCR_FALLBACK,
                priority = if (fastLane) RecognitionPriority.HIGH else RecognitionPriority.NORMAL,
                sessionId = sid,
                mergeKey = "ocr:$packageName:rev=$fastLane",
                pageKey = packageName,
                timeoutMs = OCR_TASK_TIMEOUT_MS
            )
        ) {
            var bitmap: android.graphics.Bitmap? = null
            try {
                if (!isSessionAlive(sid)) return@submit
                // 派发到真正截图之间可能刚好开始下载更新，这里再判一次，避免抢资源
                if (CaptureBudget.isBusy) {
                    com.azu.bookkeeper.core.CaptureLog
                        .forceInfo(applicationContext, "SCREEN", "截图兜底放弃：下载更新已开始")
                    return@submit
                }
                if (!automaticCaptureAllowed()) return@submit
                val before = if (fastLane) windowText(packageName, -1).orEmpty()
                    else (windowText(packageName, expectedWindow) ?: return@submit)
                // v1.7.9：截图前只拦密码现场/通知栏/微信非支付页/支付宝首页（blockBeforeScreenshot）；
                // 节点层的「待付款 tab / 列表词」可能来自下层残留节点，放行给截图 OCR 真实像素文本去裁决。
                if (BillPagePolicy.blockBeforeScreenshot(packageName, before) ||
                    DouyinVideoFeedGuard.shouldSkip(packageName, before) || ForegroundShadeGuard.shouldSkip(before)
                ) return@submit
                synchronized(recognitionLock) {
                    val started = System.currentTimeMillis()
                    val minGap = if (fastLane) QUICK_RETRY_MIN_GAP_MS else OcrFailureBackoff.intervalFor(ocrFailures)
                    if (started - lastShotFallbackAt < minGap) return@submit
                    lastShotFallbackAt = started
                }
                val frame = withContext(dispatcher) { channels.capture() }
                val bmp = frame.bitmap
                if (bmp == null) {
                    ocrFailures = OcrFailureBackoff.onFailure(ocrFailures)
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图兜底失败（连续 ${ocrFailures} 次）：" +
                            frame.attempts.joinToString("；").ifBlank { frame.detail }
                    )
                    if (OcrFailureBackoff.shouldNotify(ocrFailures)) {
                        runCatching {
                            CaptureHealthNotifier.notifyUnavailable(
                                applicationContext, "截图 OCR 连续 ${ocrFailures} 次失败"
                            )
                        }
                    }
                    return@submit
                }
                bitmap = bmp
                // v1.3.28：同一屏不重复跑 OCR。用户停在账单页看时，屏没变就不必每 15s 再识一遍；
                // 翻页 / 弹窗 / 金额变化都会让指纹变化，立刻恢复识别。
                val digest = runCatching {
                    com.azu.bookkeeper.automation.capture.FrameSanity.digest(bmp)
                }.getOrDefault(0L)
                if (ScreenDigestGuard.shouldSkip(
                        lastShotDigest, digest, now - lastShotDigestAt
                    )
                ) {
                    com.azu.bookkeeper.core.CaptureLog.forceInfo(
                        applicationContext, "SCREEN",
                        "截图跳过：与上次识别的画面相同（digest=$digest）"
                    )
                    return@submit
                }
                if (!isSessionAlive(sid)) return@submit
                // 阶段 C：OCR 并发限制（信号量），拿不到许可直接放弃本轮，不阻塞队列。
                val ipc = recognitionScheduler.withOcrPermit {
                    withContext(dispatcher) { deps.ocrIpc().recognize(bmp) }
                }
                if (ipc == null) {
                    ocrFailures = OcrFailureBackoff.onFailure(ocrFailures)
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 排队超时或异常（连续 ${ocrFailures} 次）"
                    )
                    if (OcrFailureBackoff.shouldNotify(ocrFailures)) {
                        runCatching {
                            CaptureHealthNotifier.notifyUnavailable(
                                applicationContext, "截图 OCR 连续 ${ocrFailures} 次失败"
                            )
                        }
                    }
                    return@submit
                }
                if (!isSessionAlive(sid) || !isScreenInteractive()) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 结果丢弃：会话失效或屏幕不可交互 pkg=$packageName"
                    )
                    return@submit
                }
                // v1.7.9 修复：原实现要求 OCR 前后节点文本逐字相等（after == before）。
                // 对「节点为空才转 OCR」的场景，after 偶发为 null 或节点树加载出一两个字都会误杀 OCR 结果。
                // 改为核对前台窗口包名/窗口 ID 未切走；仅当截图前节点文本本身非空且非稀疏时才要求文本未变。
                if (!ocrWindowStillMatches(packageName, expectedWindow)) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 结果丢弃：前台窗口已切走 pkg=$packageName"
                    )
                    return@submit
                }
                // v1.7.9：移除 afterText != before 逐字比对丢弃分支——Flutter/自绘/动态加载页面
                // 在 OCR 前后常有非关键文字微变；上方 ocrWindowStillMatches 已核对窗口未切走，
                // 下方再对 OCR 真实像素文本跑完整门禁与 canSubmit，安全不降级。

                /** v1.7.9：近白/少字/空 OCR 帧快速延迟重截（最多 2 次，不锁 digest 指纹）。 */
                fun scheduleQuickOcrRetry(reason: String) {
                    if (quickRetry >= MAX_QUICK_OCR_RETRY) return
                    val delayMs = 1_200L + quickRetry * 600L
                    com.azu.bookkeeper.core.CaptureLog.forceInfo(
                        applicationContext, "SCREEN",
                        "OCR 快速重截 #${quickRetry + 1}（${delayMs}ms 后）：$reason pkg=$packageName"
                    )
                    recognitionScheduler.scheduleDelayed(
                        sessionId = sid,
                        delayMs = delayMs,
                        priority = RecognitionPriority.NORMAL,
                        mergeKey = "ocr-quick:$packageName",
                        pageKey = packageName,
                        timeoutMs = OCR_TASK_TIMEOUT_MS
                    ) {
                        if (!isSessionAlive(sid) || !automaticCaptureAllowed() || !isScreenInteractive()) return@scheduleDelayed
                        if (ocrWindowStillMatches(packageName, expectedWindow)) {
                            scheduleScreenshotFallback(parser, packageName, className, null, quickRetry + 1, fromNodeReview = true)
                        }
                    }
                }

                val ocrText = WechatReceipt.prepare(packageName, ipc.payload?.text.orEmpty())
                if (ocrText.isBlank()) {
                    // 识别失败必须清掉指纹，否则同一屏接下来 2 分钟会被判成「已识别过」而彻底不重试
                    lastShotDigest = 0L
                    lastShotDigestAt = 0L
                    ocrFailures = OcrFailureBackoff.onFailure(ocrFailures)
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 无文本（连续 ${ocrFailures} 次）：${ipc.error ?: "empty"}"
                    )
                    if (OcrFailureBackoff.shouldNotify(ocrFailures)) {
                        runCatching {
                            CaptureHealthNotifier.notifyUnavailable(
                                applicationContext, "截图 OCR 连续 ${ocrFailures} 次无文本"
                            )
                        }
                    }
                    scheduleQuickOcrRetry("无文本")
                    return@submit
                }
                // v1.7.9：少于 20 字且抽不到实付金额的残帧（美团 MTWebView 近白帧仅出 7 字等），
                // 视为「页面未加载全 / 截屏缺内容」，清掉 digest 锁并快速重截，不提交残帧也不锁 120s。
                if (ocrText.filterNot { it.isWhitespace() }.length < 20 &&
                    com.azu.bookkeeper.automation.ocr.PaidAmount.resolved(ocrText) == null
                ) {
                    lastShotDigest = 0L
                    lastShotDigestAt = 0L
                    com.azu.bookkeeper.core.CaptureLog.forceInfo(
                        applicationContext, "SCREEN",
                        "截图 OCR 字数过少疑似残帧 len=${ocrText.length} pkg=$packageName"
                    )
                    scheduleQuickOcrRetry("字数过少疑似残帧")
                    return@submit
                }
                // 读到文本即认为通道恢复，退避归零
                ocrFailures = OcrFailureBackoff.onSuccess()
                // 只有真的读到文本才记指纹
                lastShotDigest = digest
                lastShotDigestAt = now

                // v1.3.34：节点读不到时也会走到截图，OCR 文本里若出现密码 / 付款码输入
                // 现场，同样闭眼，不让任何密码相关文本进入解析与落库链路。
                if (PaymentSceneSilencer.shouldSilence(ocrText)) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 命中支付现场，静默跳过 reason=${PaymentSceneSilencer.reason(ocrText)}"
                    )
                    return@submit
                }
                // v1.3.32：截图 OCR 也可能只拍到下拉通知栏，没有凭据就不进判定链
                if (ForegroundShadeGuard.shouldSkip(ocrText)) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 命中通知栏快照，跳过 preview=${ScreenTextCollector.preview(ocrText)}"
                    )
                    return@submit
                }
                // v1.3.33：OCR 也可能拍到聊天列表，结构门禁与节点链路同口径
                val ocrNonPayment = WechatNonPaymentPageGuard.evaluate(packageName, ocrText)
                if (ocrNonPayment.skip) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 命中微信非交易页面，跳过 reason=${ocrNonPayment.reason} " +
                            "preview=${ScreenTextCollector.preview(ocrText)}"
                    )
                    return@submit
                }
                // v1.5.4：OCR 也可能拍到抖音视频流里的别人订单截图，结构门禁与节点链路同口径
                val ocrDouyinFeed = DouyinVideoFeedGuard.evaluate(packageName, ocrText)
                if (ocrDouyinFeed.skip) {
                    com.azu.bookkeeper.core.CaptureLog.w(
                        applicationContext, "SCREEN",
                        "截图 OCR 命中抖音视频流，跳过 reason=${ocrDouyinFeed.reason} " +
                            "preview=${ScreenTextCollector.preview(ocrText)}"
                    )
                    return@submit
                }
                // v1.3.28：截图链路与节点链路用同一套判定，不再「OCR 出字但没命中词表就丢弃」。
                val base = WechatReceipt.classify(
                    packageName,
                    ForegroundShadeGuard.classNameForRecognition(className, ocrText),
                    ocrText
                )
                if (base.reason.startsWith("chat")) return@submit
                val wechatFinal = packageName == PaymentScreenRecognizer.WECHAT &&
                    WechatPayFinalPageResolver.isFinalPayPage(ocrText)
                val looksReceipt = PaymentScreenRecognizer.looksLikeReceipt(ocrText) || "成功付款" in ocrText
                val recognition = if (wechatFinal &&
                    (base.screen == PaymentScreen.UNKNOWN || base.screen == PaymentScreen.ENTRY)
                ) {
                    base.copy(
                        screen = PaymentScreen.SUCCESS,
                        reason = "ocrWechatFinalPage",
                        confidence = 0.86f,
                        scene = WechatPayFinalPageResolver.scene(ocrText),
                        direction = WechatPayFinalPageResolver.direction(ocrText)
                    )
                } else base
                // v1.7.9：OCR 文本显式复核完整节点门禁（列表/待付款/收银台/退款），命中写日志留证且不提交。
                if (BillPagePolicy.rejectScreen(packageName, ocrText)) {
                    // v1.7.9：OCR 可能是页面切换前截下的旧帧（如拼多多个人中心「待付款」tab），
                    // 清掉 digest 锁并按节奏重截新像素；每次重截仍对真实像素全文过 rejectScreen，真列表照样拦。
                    lastShotDigest = 0L
                    lastShotDigestAt = 0L
                    com.azu.bookkeeper.core.CaptureLog.forceInfo(
                        applicationContext, "SCREEN",
                        "截图 OCR 复核被页面门禁拦截 gate=${BillPagePolicy.rejectScreenReason(packageName, ocrText)} len=${ocrText.length} pkg=$packageName"
                    )
                    scheduleQuickOcrRetry("复核拦截后重截")
                    return@submit
                }
                if (recognition.screen == PaymentScreen.UNKNOWN && !wechatFinal && !looksReceipt) {
                    com.azu.bookkeeper.core.CaptureLog.forceInfo(
                        applicationContext, "SCREEN",
                        "截图 OCR 完成但仍未识别 len=${ocrText.length} " +
                            "preview=${ScreenTextCollector.preview(ocrText)}"
                    )
                    // 消费 App / 购物包 OCR 出了完整页面文字但场景未识别时，快速重试一次以覆盖半加载帧。
                    if (ocrText.length < 250 ||
                        packageName in ConsAppOrderRecognizer.CONS_APP_PACKAGES ||
                        packageName == PaymentScreenRecognizer.DOUYIN
                    ) {
                        lastShotDigest = 0L
                        lastShotDigestAt = 0L
                        scheduleQuickOcrRetry("未识别帧快速重截(len=${ocrText.length})")
                    }
                    return@submit
                }
                com.azu.bookkeeper.core.CaptureLog.forceInfo(
                    applicationContext, "SCREEN",
                    "截图 OCR 识别成功 screen=${recognition.screen} reason=${recognition.reason} " +
                        "len=${ocrText.length} lang=${ipc.payload?.language.orEmpty()} " +
                        "lines=${ipc.payload?.lines?.size ?: 0}"
                )
                if (!isSessionAlive(sid)) return@submit
                submitCapture(
                    parser, packageName, className, recognition,
                    ScreenTextCollector.refine(packageName, ocrText),
                    ocrLines = ipc.payload?.lines.orEmpty()
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                timber.log.Timber.w(t, "screenshot fallback failed (service kept alive)")
            } finally {
                runCatching { bitmap?.recycle() }
            }
        }
    }

    /**
     * 微信空根节点有界重读：150 / 350 / 650ms，最多 3 次。
     * 阶段 D：不再用主线程 Handler 里读节点 —— 交给调度器的延迟任务，在 worker 线程读窗口。
     */
    private fun scheduleResultRetry(
        parser: AccessibilityCaptureParser,
        packageName: String,
        className: String,
        attempt: Int,
        generation: Int = retryGeneration
    ) {
        if (attempt > MAX_RETRY) return
        val expectedWindow = matchingRoot(packageName, -1)?.windowId ?: return
        val delayMs = when (attempt) { 1 -> 150L; 2 -> 350L; else -> 650L }
        val sid = connectionSessionId
        if (!isSessionAlive(sid)) return
        recognitionScheduler.scheduleDelayed(
            sessionId = sid,
            delayMs = delayMs,
            priority = RecognitionPriority.HIGH,
            mergeKey = "retry:$packageName",
            pageKey = packageName,
            timeoutMs = RETRY_TASK_TIMEOUT_MS
        ) {
            // 期间来了新事件 → 旧链作废，避免多条链并行各提交一次
            if (generation != retryGeneration || !automaticCaptureAllowed()) return@scheduleDelayed
            if (!isSessionAlive(sid)) return@scheduleDelayed
            val dispatcher = runCatching { deps.ioDispatcher() }.getOrDefault(Dispatchers.IO)
            withContext(dispatcher) {
                val root = matchingRoot(packageName, expectedWindow) ?: return@withContext
                val text = visibleText(root)
                if (!isSessionAlive(sid) || BillPagePolicy.rejectScreen(packageName, text) ||
                    PaymentSceneSilencer.shouldSilence(text) || ForegroundShadeGuard.shouldSkip(text)
                ) return@withContext
                // v1.3.33：重读期间用户可能已切回聊天列表，提交前再判一次非交易页
                if (WechatNonPaymentPageGuard.shouldSkip(packageName, text)) {
                    return@withContext
                }
                val recognition = WechatReceipt.classify(packageName, className, text)
                com.azu.bookkeeper.core.CaptureLog.forceInfo(
                    applicationContext, "SCREEN",
                    "结果页重读 #$attempt len=${text.length} screen=${recognition.screen} reason=${recognition.reason}"
                )
                if ((recognition.screen == PaymentScreen.SUCCESS ||
                        recognition.screen == PaymentScreen.DETAIL ||
                        (recognition.screen == PaymentScreen.UNKNOWN &&
                            PaymentScreenRecognizer.looksLikeReceipt(text))) &&
                    text.isNotBlank()
                ) {
                    submitCapture(
                        parser, packageName, className, recognition,
                        ScreenTextCollector.refine(packageName, text)
                    )
                } else if (attempt < MAX_RETRY) {
                    scheduleResultRetry(parser, packageName, className, attempt + 1, generation)
                }
            }
        }
    }

    private suspend fun parseAndCapture(
        packageName: String,
        recognition: PaymentScreenRecognizer.Recognition,
        text: String,
        eventTime: Long,
        parser: AccessibilityCaptureParser,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        ocrLines: List<com.azu.bookkeeper.automation.ocr.OcrLine> = emptyList(),
        sessionId: Long = connectionSessionId
    ) {
        if (!isSessionAlive(sessionId)) {
            com.azu.bookkeeper.core.CaptureLog.w(applicationContext, "A11Y", "旧会话结果丢弃（解析前）")
            return
        }
        val eventId = generateEventId(packageName, text)
        val tagger = runCatching { deps.tagger() }.getOrNull()
        val businessTag: BusinessTag = tagger?.let { runCatching { it.tag(packageName, text) }.getOrNull() }
            ?: BusinessTag.NONE
        // v1.3.6：带上收银台缓存的金额/商户，成功页读不全时由协调器补齐
        // 成功页自己读到金额时，与缓存不一致就整条丢弃（P0-4 防上一笔污染）
        val pending = PendingPaymentCache.take(packageName, MoneyKey.fenOf(text))
        val captureEvent = parser.buildEvent(
            eventId = eventId,
            packageName = packageName,
            text = text,
            eventTime = eventTime,
            businessTag = businessTag,
            screen = recognition.screen,
            direction = recognition.direction,
            scene = recognition.scene,
            pendingAmountFen = pending?.amountFen ?: 0L,
            pendingMerchant = pending?.merchant.orEmpty()
        ).copy(ocrLines = ocrLines)
        // 已带进事件，清掉缓存避免污染下一笔
        if (pending != null) PendingPaymentCache.clear(packageName)
        val coordinator = runCatching { deps.coordinator() }.getOrNull() ?: return
        withContext(dispatcher) {
            // 阶段 B：会话在解析期间被解绑 / 销毁 → 结果作废，不提交协调器
            if (!isSessionAlive(sessionId) || !automaticCaptureAllowed()) {
                com.azu.bookkeeper.core.CaptureLog.w(applicationContext, "A11Y", "会话失效或已暂停（协调器前）")
                return@withContext
            }
            coordinator.onCapture(captureEvent)
        }
    }

    /**
     * v1.3.31（P0-2）：条件注册指纹手势。
     *
     * 旧实现几乎无条件 register，用户关掉手势后回调仍常驻，干扰前台操作。
     * 现在只有「用户选了四向指纹 + 系统版本支持 + 控制器可用」才注册；
     * 关闭或不可用时立即 unregister（onServiceConnected 与设置变更都会调用）。
     */
    private fun setupFingerprintGestures() = syncFingerprintGestures()

    private fun syncFingerprintGestures() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val controller = runCatching { fingerprintGestureController }.getOrNull()
        val want = FingerprintGesturePolicy.shouldRegister(
            selectedCode = QuickGestureCache.code,
            sdkInt = Build.VERSION.SDK_INT,
            controllerAvailable = controller != null
        )
        if (!want) {
            runCatching {
                fingerprintCallback?.let { cb ->
                    fingerprintController?.unregisterFingerprintGestureCallback(cb)
                }
            }
            fingerprintCallback = null
            com.azu.bookkeeper.core.CaptureLog.i(
                applicationContext, "GESTURE",
                "指纹手势回调已解绑（未启用或不可用）code=${QuickGestureCache.code}"
            )
            return
        }
        if (fingerprintCallback != null) return // 已注册，避免重复 callback
        val active = controller ?: return
        fingerprintController = active
        val callback = object : FingerprintGestureController.FingerprintGestureCallback() {
            override fun onGestureDetected(gesture: Int) {
                val actual = when (gesture) {
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP -> QuickGestureCodes.FINGER_UP
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN -> QuickGestureCodes.FINGER_DOWN
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT -> QuickGestureCodes.FINGER_LEFT
                    FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_RIGHT -> QuickGestureCodes.FINGER_RIGHT
                    else -> QuickGestureCodes.OFF
                }
                if (actual != QuickGestureCodes.OFF && actual == QuickGestureCache.code) {
                    triggerQuickAdd()
                }
            }

            override fun onGestureDetectionAvailabilityChanged(available: Boolean) {
                if (!available) {
                    // 不能在匿名对象初始化器里引用它自己的变量名，用外层字段
                    runCatching {
                        fingerprintCallback?.let { active.unregisterFingerprintGestureCallback(it) }
                    }
                    fingerprintCallback = null
                }
            }
        }
        fingerprintCallback = callback
        runCatching { active.registerFingerprintGestureCallback(callback, mainHandler) }
            .onFailure {
                fingerprintCallback = null
                com.azu.bookkeeper.core.CaptureLog.w(
                    applicationContext, "GESTURE", "指纹手势注册失败（读屏不受影响）", it
                )
            }
    }

    /**
     * 手势命中 → 打开记一笔表单。
     * 无障碍服务属于系统绑定服务，通常可直接拉起 Activity；若被 ROM 拦下，
     * 退化成一条带「记一笔」按钮的通知，保证手势永远有反馈。
     */
    private fun triggerQuickAdd() {
        val now = System.currentTimeMillis()
        if (now - lastTriggerAt < GESTURE_COOLDOWN_MS) return
        lastTriggerAt = now
        val request = QuickCaptureRequest(entry = QuickEntry.SYSTEM_GESTURE)
        val launched = runCatching {
            startActivity(QuickCaptureLauncher.intent(applicationContext, request))
        }.isSuccess
        if (!launched) runCatching { showGestureFallbackNotification(request) }
    }

    private fun showGestureFallbackNotification(request: QuickCaptureRequest) {
        val channelId = Constants.CHANNEL_AUTO_CAPTURE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (manager?.getNotificationChannel(channelId) == null) {
                manager?.createNotificationChannel(
                    NotificationChannel(channelId, "自动记账", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_quick_add)
            .setContentTitle("手势已触发")
            .setContentText("点这里记一笔")
            .setAutoCancel(true)
            .setContentIntent(QuickCaptureLauncher.pendingIntent(this, request, 2001))
            .build()
        // 手势兜底通知走统一守卫：无障碍服务里抛 SecurityException 的后果最严重——
        // ROM 会直接把读屏服务禁用且不再自动恢复（Orange 7 实测），必须在这里掐断。
        NotifyGuard.safeNotify(this, 2001, notification)
    }

    /** 稳定 eventId：包名 + 文本哈希 + 秒，避免同一完成页连发重复建单（与去重键一致）。 */
    private fun generateEventId(packageName: String, text: String): Long {
        val base = (packageName + text).hashCode().toLong() and 0x7fffffffL
        return (base xor (System.currentTimeMillis() / 1000L)) and Long.MAX_VALUE
    }

    override fun onInterrupt() = Unit

    /**
     * 阶段 B：让当前连接会话立即失效并做幂等清理。
     * onUnbind 和 onDestroy 都会调用；第二次调用因 sessionId 已为 0 直接返回，不重复清理。
     */
    private fun invalidateSession(reason: String) {
        val sid = connectionSessionId
        if (sid == 0L) return
        connectionSessionId = 0L
        sessionInitialized = false
        // 1. 立即作废旧会话：运行时状态、调度器队列与 worker、会话协程
        runCatching { AutomationRuntimeController.onUnbound(sid) }
        runCatching { recognitionScheduler.closeSession(sid) }
        runCatching { initJob?.cancel() }
        runCatching { sensitivityJob?.cancel() }
        initJob = null
        sensitivityJob = null
        // 2. 主线程回调 / 监听清理（幂等）
        runCatching { mainHandler.removeCallbacks(screenPollRunnable) }
        runCatching { mainHandler.removeCallbacks(heartbeatRunnable) }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        runCatching { fingerprintCallback?.let { fingerprintController?.unregisterFingerprintGestureCallback(it) } }
        fingerprintCallback = null
        QuickGestureCache.onCodeChanged = null
        // 3. 取消会话作用域，旧会话在途的异步结果全部作废
        synchronized(scopeLock) {
            runCatching { scope.cancel() }
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
        runCatching {
            FaultTimeline.record(applicationContext, TimelineEvent.SERVICE_UNBOUND, "session=$sid reason=$reason")
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        com.azu.bookkeeper.core.BootTrace.step("A11Y", "onUnbind")
        Log.w(TAG, "无障碍服务被解绑：等待核对开关")
        // 阶段 B：onUnbind 立即标记会话失效（不等 onDestroy），旧会话任务 / 结果全部作废
        invalidateSession("onUnbind")
        com.azu.bookkeeper.core.CaptureLog.w(applicationContext, "A11Y", "服务被解绑")
        val now = System.currentTimeMillis()
        val lifespan = runCatching {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_CONNECTED, 0L)
        }.getOrDefault(0L).let { if (it > 0L) now - it else 0L }
        // 强制落盘：即使识屏日志开关没开，也让用户在调试页能复制到这条现场。
        // 措辞必须准确：解绑后紧接 onDestroy 是「系统撤销授权」的正常生命周期，
        // 不是 App 崩溃 / 进程被杀的证据；v1.2.1 写成「被系统销毁」把排查方向带偏了。
        com.azu.bookkeeper.core.CaptureLog.force(
            applicationContext, "A11Y",
            "无障碍服务被解绑（需核对系统开关） " +
                "存活=${lifespan}ms pid=${Process.myPid()} " +
                "device=${com.azu.bookkeeper.core.RomCompat.displayName()}"
        )
        runCatching {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_DISCONNECTED, now)
                .putLong(KEY_LAST_LIFESPAN, lifespan)
                .apply()
        }
        // v1.4.7：解绑即触发一次守护检测，让「关掉无障碍」当场进入全局提示事件总线。
        // 原来只能等下一次 15s 轮询（FGS 没跑时永远不来）或用户下次打开 App 才提示，
        // 这就是「关闭提示大部分情况下没弹窗」的直接原因。checkNow 内部全 runCatching，
        // 且这里只发事件、不弹窗口，不会因 onUnbind 抛异常导致服务被 ROM 禁用。
        runCatching { A11yWatchdogService.checkNow(applicationContext) }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        com.azu.bookkeeper.core.BootTrace.step("A11Y", "onDestroy")
        // 阶段 B：幂等清理（onUnbind 已做过的话这里不会重复执行）；未走 onUnbind 的直接销毁也兜底
        runCatching { invalidateSession("onDestroy") }
        // v1.3.25：服务销毁必须停掉主动扫描，否则 Handler 会继续持有本实例
        mainHandler.removeCallbacks(screenPollRunnable)
        mainHandler.removeCallbacks(heartbeatRunnable)
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        Log.w(TAG, "无障碍服务已销毁（解绑后的正常销毁）")
        com.azu.bookkeeper.core.CaptureLog.force(
            applicationContext, "A11Y",
            "无障碍服务 onDestroy（解绑后的正常销毁，非崩溃 / 非进程被杀） pid=${Process.myPid()} " +
                "device=${com.azu.bookkeeper.core.RomCompat.displayName()}"
        )
        if (instance === this) instance = null
        // 保留最后一次连接时间：设置页/自检页用它区分「从没连上」与「连上后被杀」
        runCatching {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_DISCONNECTED, System.currentTimeMillis()).apply()
        }
        runCatching {
            fingerprintCallback?.let { fingerprintController?.unregisterFingerprintGestureCallback(it) }
        }
        QuickGestureCache.onCodeChanged = null
        runCatching { scope.cancel() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BookkeeperA11y"
        private const val GESTURE_COOLDOWN_MS = 2_500L
        /** v1.3.0 识屏：成功页内容指纹冷却、付款界面日志节流、空节点重读次数、文本上限。 */
        private const val SUCCESS_DEDUP_MS = 5_000L
        // v1.4.8（C-07）：以下历史常量已无调用，保留取值说明避免后人误当权威值：
        // - SETTLED_QUIET_MS = 12_000 / DOUYIN_QUIET_MS = 60_000：
        //   权威值在 `SettledQuiet.quietMsFor()`（纯函数、可单测）。
        // - SHOT_FALLBACK_INTERVAL_MS = 15_000：已被 `OcrFailureBackoff`（15→120s 退避）取代。
        // - MAX_SCREEN_TEXT = 6000：已被 `ScreenTextCollector.MAX_TEXT_LENGTH` 取代。
        private const val ENTRY_LOG_INTERVAL_MS = 5_000L
        /** v1.3.25：事件不投递时的主动扫描间隔。2.5s 足够覆盖支付结果页停留时间。 */
        private const val SCREEN_POLL_INTERVAL_MS = 2_500L
        /** v1.5.0：已学习页面的非支付 App 事件节流，避免每个节点事件都跑分析与查库。 */
        private const val LEARNED_PROCESS_THROTTLE_MS = 800L
        /** v1.4.7：Pipeline 观察模式旁路节流——对识别零贡献；v1.4.8 放宽到 5 分钟。 */
        private const val PIPELINE_THROTTLE_MS = 300_000L
        private const val MAX_RETRY = 3
        /** 阶段 B：关键依赖初始化最多尝试次数与重试间隔（有限次，失败进入 ERROR）。 */
        private const val INIT_MAX_ATTEMPTS = 2
        private const val INIT_RETRY_DELAY_MS = 1_200L
        /** 阶段 C：调度器单任务超时（超时只作废结果，不假设能中断底层 Binder）。 */
        private const val EVENT_TASK_TIMEOUT_MS = 1_500L
        private const val RETRY_TASK_TIMEOUT_MS = 2_000L
        private const val OCR_TASK_TIMEOUT_MS = 20_000L
        /** v1.7.9：OCR 空帧/残帧快速重截上限与最小间隔（防耗电：最多 2 次，间隔 ≥0.8s）。 */
        private const val MAX_QUICK_OCR_RETRY = 5
        private const val QUICK_RETRY_MIN_GAP_MS = 800L

        /**
         * v1.3.18：页面文案里出现这些词，说明「像交易页面」。
         * 只用来决定「要不要为它多做一次截图 OCR」，不参与记账判定，
         * 所以宁宽勿严：误判只是多截一张图（15 秒节流），漏判则回到「什么都不发生」。
         */
        private val PAGE_HINTS = listOf(
            "支付", "付款", "收款", "转账", "账单", "订单", "红包", "交易", "明细", "记录"
        )
        const val PREFS = "accessibility_service_status"
        const val KEY_LAST_CONNECTED = "last_connected_at"
        const val KEY_LAST_DISCONNECTED = "last_disconnected_at"
        /** v1.6.0：服务存活心跳（30s 一次），用于识别进程被杀后未重绑。 */
        const val KEY_LAST_HEARTBEAT = "last_heartbeat_at"
        private const val HEARTBEAT_INTERVAL_MS = 30_000L
        const val KEY_CAN_SHOT = "can_take_screenshot"
        /** v1.2.2 诊断现场：本次连接存活时长、累计连接次数、连接时 pid、连接时进程已运行时长。 */
        const val KEY_LAST_LIFESPAN = "last_lifespan_ms"
        const val KEY_CONNECT_COUNT = "connect_count"
        const val KEY_CONNECT_PID = "connect_pid"
        const val KEY_PROCESS_AGE = "process_age_at_connect"
        /** 多次连接的 pid 是否变过：不变 = 进程没被杀，后台保活类排查可排除。 */
        const val KEY_PID_CHANGED = "connect_pid_changed"

        /**
         * 当前活着的服务实例。无障碍截屏（API 30+ takeScreenshot）必须由服务实例发起，
         * 摇一摇/自检在别的组件里，通过这里拿实例；服务被杀后自动置空。
         */
        @Volatile
        private var instance: PaymentAccessibilityService? = null

        fun current(): PaymentAccessibilityService? = instance?.takeIf { it.isSessionAlive() }

        /** 阶段 I：开发者高级诊断快照（只含运行计数与状态，不含屏幕原文 / 账单 / 支付凭证）。 */
        data class ServiceDiagnostics(
            val sessionId: Long,
            val initialized: Boolean,
            val scheduler: com.azu.bookkeeper.automation.runtime.SchedulerStats,
            val ocrFailures: Int,
            val retryGeneration: Int,
            val arbiterState: String,
            val pollMisses: Int,
            val lastSuccessAt: Long,
            val canCaptureScreen: Boolean
        )

        fun diagnostics(): ServiceDiagnostics? = runCatching {
            val s = current() ?: return@runCatching null
            ServiceDiagnostics(
                sessionId = s.connectionSessionId,
                initialized = s.sessionInitialized,
                scheduler = s.recognitionScheduler.stats(),
                ocrFailures = s.ocrFailures,
                retryGeneration = s.retryGeneration,
                arbiterState = s.arbiterState.name,
                pollMisses = s.pollMisses,
                lastSuccessAt = s.lastSuccessAt,
                canCaptureScreen = canCaptureScreen()
            )
        }.getOrNull()

        /** 屏幕文本快照：包名 + 拼好的文本 + 文本节点数（诊断用）。 */
        data class ScreenTextSnapshot(
            val packageName: String,
            val text: String,
            val nodeCount: Int
        )

        fun activeWindowKey(): Pair<String, Int>? = runCatching {
            val root = current()?.activeRoot() ?: return@runCatching null
            windowPackage(root) to root.windowId
        }.getOrNull()

        /**
         * 读取当前活动窗口的可见文本。
         *
         * 这是主流记账 App（钱迹等）在 Android 上的通用做法：**不截屏、不做 OCR**，
         * 直接把页面节点树里的 text / contentDescription 读出来再解析。
         *
         * 相比截图 OCR 的优势：
         * - 不需要录屏授权、不依赖 MediaProjection 会话；
         * - 不受目标页面 FLAG_SECURE 影响（读节点和截屏是两套机制）；
         * - 纯粹读 Binder 数据，不会 native 崩溃；
         * - 支付宝/微信支付结果页的「¥xx.xx」「收款方」本来就在节点里。
         *
         * 全程 runCatching：读不到只返回 null，绝不影响服务存活。
         */
        fun readScreenSnapshot(visibleOnly: Boolean = false): ScreenTextSnapshot? = runCatching {
            val service = current() ?: return@runCatching null
            if (visibleOnly) return@runCatching readVisibleSnapshot(service)
            val root = service.activeRoot() ?: return@runCatching null
            val pkg = windowPackage(root)
            val text = ScreenTextCollector.refine(pkg, service.visibleText(root))
            if (text.isBlank()) return@runCatching null
            val count = text.lines().count { it.isNotBlank() }
            ScreenTextSnapshot(pkg, text, count)
        }.getOrNull()

        /**
         * v1.4.6：通知栏识屏专用——只读目标应用的活动窗口，且只采用户可见节点。
         *
         * 与 [readScreenSnapshot] 的差异：
         * - 不合并 `getWindows()` 的多个 root，避免把通知栏 / 输入法 / 浮层 / 背后窗口读进来；
         * - 只选 `TYPE_APPLICATION` 且非 SystemUI / 非本应用的窗口，优先 active / focused；
         * - 节点采集走 [ScreenTextCollector.collectVisible]，按节点可见性与窗口可视区裁剪。
         *
         * 摇一摇 / 自动识屏仍走 [readScreenSnapshot]，行为不变。
         */
        private fun readVisibleSnapshot(service: PaymentAccessibilityService): ScreenTextSnapshot? {
            // 只有通知栏遮挡时才需要寻找下层应用，普通前台应用无文字时不可退到后台账单。
            val (state, active) = service.foreground()
            if (state == ForegroundTarget.State.UNKNOWN) return null
            if (active != null && !ForegroundShadeGuard.isSystemUiPackage(windowPackage(active))) {
                val pkg = windowPackage(active)
                if (pkg.isBlank() || pkg == service.packageName || VisibleWindowPicker.isLauncherPackage(pkg)) return null
                val text = ScreenTextCollector.refine(pkg, service.visibleText(active))
                if (text.isBlank()) return null
                return ScreenTextSnapshot(pkg, text, text.lines().count { it.isNotBlank() })
            }
            val windows = runCatching { service.getWindows() }.getOrNull().orEmpty()
            // 仅检查最上层应用。前台无节点或为桌面时不能取到下层遗留的旧账单。
            val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val topLayer = apps.maxOfOrNull { it.layer } ?: return null
            val candidates = mutableListOf<VisibleWindowPicker.Candidate>()
            for (w in apps) {
                if (w.layer != topLayer) continue
                val node = runCatching { w.root }.getOrNull() ?: continue
                val pkg = windowPackage(node)
                if (pkg.isBlank()) continue
                if (ForegroundShadeGuard.isSystemUiPackage(pkg)) continue
                if (pkg == service.packageName || VisibleWindowPicker.isLauncherPackage(pkg)) continue
                val bounds = Rect()
                val hasBounds = runCatching {
                    w.getBoundsInScreen(bounds)
                    !bounds.isEmpty
                }.getOrDefault(false)
                val text = ScreenTextCollector.refine(
                    pkg,
                    ScreenTextCollector.collectVisible(node, bounds.takeIf { hasBounds },
                        PaymentScreenRecognizer.normalizePackage(pkg) == PaymentScreenRecognizer.WECHAT)
                )
                if (text.isBlank()) continue
                candidates.add(
                    VisibleWindowPicker.Candidate(
                        packageName = pkg,
                        isActive = runCatching { w.isActive }.getOrDefault(false),
                        isFocused = runCatching { w.isFocused }.getOrDefault(false),
                        text = text,
                        layer = runCatching { w.layer }.getOrDefault(0)
                    )
                )
            }
            // v1.5.0：不再「取第一个非 SystemUI 窗口」。通知栏展开时没有 active 应用窗口，
            // 旧逻辑可能选中桌面 / 无关浮层；现在按交易证据与文本量排序，选最像目标页的那一个。
            val picked = VisibleWindowPicker.pick(candidates) ?: return null
            return ScreenTextSnapshot(
                picked.packageName,
                picked.text,
                picked.text.lines().count { it.isNotBlank() }
            )
        }

        /**
         * v1.5.0：通知栏识屏在「面板还没收起」时的兜底探测——只读目标应用窗口的可见节点，
         * 不读 SystemUI，也不推进识别状态机。返回真正的前台应用页面文本；读不到返回 null。
         */
        fun peekVisibleTargetPage(): ScreenTextSnapshot? = runCatching {
            val service = current() ?: return@runCatching null
            readVisibleSnapshot(service)
        }.getOrNull()

        private fun windowPackage(node: AccessibilityNodeInfo): String =
            runCatching { PaymentScreenRecognizer.normalizePackage(node.packageName?.toString().orEmpty()) }
                .getOrDefault("")

        /** 是否具备无障碍截屏能力（API 30+ 且 CAPABILITY_CAN_TAKE_SCREENSHOT）。 */
        fun canCaptureScreen(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val service = current() ?: return false
            return runCatching {
                val caps = service.serviceInfo?.capabilities ?: 0
                caps and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
            }.getOrDefault(false)
        }
    }

    /**
     * 无障碍截屏能力由 XML（canTakeScreenshot="true"）在服务绑定时注册，
     * 运行时不能改 capabilities（Kotlin 侧是只读），这里只做一次日志确认。
     * 若设置页显示「服务已连但无截屏能力」，关掉服务再打开即可重新注册。
     */
    private fun logScreenshotCapability() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        timber.log.Timber.i("a11y connected, canTakeScreenshot=%b", canCaptureScreen())
    }
}

/** 手势开关的惰性依赖入口：不在服务字段注入，避免依赖图异常拖垮读屏服务。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface QuickGestureEntryPoint {
    fun automationSettings(): AutomationSettingsDataStore
}

/** 读屏服务的惰性依赖入口：字段注入会让服务在 ROM 崩溃后自动被禁用。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AccessibilityDepsEntryPoint {
    fun parser(): AccessibilityCaptureParser
    fun tagger(): DouyinBusinessTagger
    fun coordinator(): CaptureCoordinator
    /** v1.3.12：节点读不到时的截图 OCR 兜底。 */
    fun channels(): CaptureChannels
    fun ocrIpc(): OcrIpcClient
    @IoDispatcher fun ioDispatcher(): CoroutineDispatcher

    // v1.4.0：PlatformRegistry 新架构 DAO
    fun platformRegistryDao(): com.azu.bookkeeper.data.local.db.dao.PlatformRegistryDao
    fun pageSignatureDao(): com.azu.bookkeeper.data.local.db.dao.PageSignatureDao
    fun unknownPageDao(): com.azu.bookkeeper.data.local.db.dao.UnknownPageDao

    // v1.5.0：手动识屏页面学习
    fun manualCapturePageDao(): com.azu.bookkeeper.data.local.db.dao.ManualCapturePageDao
    fun learnedAutoCapture(): LearnedAutoCaptureUseCase
}
