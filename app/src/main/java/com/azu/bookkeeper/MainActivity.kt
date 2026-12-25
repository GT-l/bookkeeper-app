package com.azu.bookkeeper
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton

import com.azu.bookkeeper.ui.common.AuroraDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.fragment.app.FragmentActivity
import androidx.navigation.compose.rememberNavController
import com.azu.bookkeeper.automation.permission.A11yAlertBus
import com.azu.bookkeeper.automation.permission.AccessibilityAnomaly
import com.azu.bookkeeper.automation.permission.AccessibilityHealth
import com.azu.bookkeeper.automation.permission.PermissionGuide
import com.azu.bookkeeper.automation.service.AutoCaptureForegroundService
import com.azu.bookkeeper.automation.verify.VerificationDialogHost
import com.azu.bookkeeper.data.local.datastore.AutomationSettingsDataStore
import com.azu.bookkeeper.core.CrashGuard
import com.azu.bookkeeper.core.DatabaseErrorClassifier
import com.azu.bookkeeper.core.DbFailureKind
import com.azu.bookkeeper.core.SafeMode
import com.azu.bookkeeper.core.QuickGestureCodes
import com.azu.bookkeeper.domain.model.QuickCaptureRequest
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.bill.ObserveBillChangeTicksUseCase
import com.azu.bookkeeper.ui.navigation.AppEntryRouter
import com.azu.bookkeeper.ui.navigation.AppNavHost
import com.azu.bookkeeper.ui.debug.CaptureLogActivity
import com.azu.bookkeeper.ui.navigation.Screen
import com.azu.bookkeeper.ui.quick.QuickBallService
import com.azu.bookkeeper.ui.quick.ShakeQuickAddService
import com.azu.bookkeeper.ui.quick.QuickCaptureLauncher
import com.azu.bookkeeper.ui.theme.BookkeeperTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

/**
 * 唯一 Activity，全部页面由 Navigation Compose 承载；继承 FragmentActivity 以承载 BiometricPrompt。
 *
 * T7：四个快捷入口（Shortcut / Widget / 悬浮球 / FGS 通知）与 T5 校对通知的 Intent
 * 统一由 [QuickCaptureLauncher.resolve] 归一化，冷启动作为 startDestination，
 * 热启动（singleTop → onNewIntent）通过 SharedFlow 触发 NavHost 导航，两条路径都落到 BillEdit(quickPrefill)。
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var automationSettings: AutomationSettingsDataStore
    @Inject lateinit var permissionGuide: PermissionGuide
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var observeBillTicks: ObserveBillChangeTicksUseCase

    /**
     * replay=1 很关键：热启动时 onNewIntent 可能早于 Compose 的 LaunchedEffect 订阅，
     * 普通 SharedFlow 会把这次事件丢掉，表现为「点通知/摇一摇后 App 起来了但停在首页」。
     */
    private val quickCaptureEvents = MutableSharedFlow<QuickCaptureRequest>(
        replay = 1, extraBufferCapacity = 4
    )

    /** 普通页面落地（如常驻通知点击 → 自动化设置页）；热启动时转发给 NavHost。 */
    private val destinationEvents = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)

    /** 悬浮球兜底恢复用；随 Activity 销毁取消，避免泄漏。 */
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.azu.bookkeeper.core.BootTrace.step("APP", "MainActivity.onCreate", "startDest 解析前")
        val startDestination = QuickCaptureLauncher.resolve(intent)
            ?.let { Screen.billEdit(prefill = it.toPrefill()) }
            ?: AppEntryRouter.resolveBillEditRoute(intent)
            ?: AppEntryRouter.resolve(intent)
            ?: Screen.Home.route
        observeTodayExpenseForNotification()
        setContent {
            BookkeeperTheme {
                // 注意：这里必须透明，不能再套默认不透明 Surface——否则会把 BookkeeperTheme 里的极光背景整屏盖住
                Box(modifier = Modifier.fillMaxSize()) {
                    val navController = rememberNavController()
                    AppNavHost(navController = navController, startDestination = startDestination)

                    // 启动即检查：上次是否闪退过。崩过就把栈直接摆到用户眼前并支持一键复制。
                    // 为什么放这里而不是自检页：自检页本身可能就是崩的那一环，藏在里面等于没写。
                    var crashReport by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(Unit) {
                        crashReport = runCatching {
                            com.azu.bookkeeper.core.CrashReportGate.pending(this@MainActivity)
                        }.getOrNull()
                    }
                    crashReport?.let { report ->
                        AuroraDialog(
                            onDismissRequest = {
                                runCatching {
                                    com.azu.bookkeeper.core.CrashReportGate.markShown(this@MainActivity)
                                }
                                crashReport = null
                            },
                            title = { Text("上次闪退了，已抓到崩溃栈") },
                            text = {
                                Text(
                                    report.take(1200),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            },
                            confirmButton = {
                                CutePrimaryButton(onClick = {
                                    runCatching {
                                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                                            as? ClipboardManager
                                        clipboard?.setPrimaryClip(
                                            ClipData.newPlainText("崩溃栈", report)
                                        )
                                        com.azu.bookkeeper.core.CrashReportGate.markShown(this@MainActivity)
                                    }
                                    crashReport = null
                                    Toast.makeText(
                                        this@MainActivity, "崩溃栈已复制，粘贴发我即可", Toast.LENGTH_LONG
                                    ).show()
                                    runCatching {
                                        startActivity(
                                            Intent(this@MainActivity, CaptureLogActivity::class.java)
                                        )
                                    }
                                }) { Text("复制并看详情", maxLines = 1, softWrap = false) }
                            },
                            dismissButton = {
                                CuteOutlinedButton(onClick = {
                                    runCatching {
                                        com.azu.bookkeeper.core.CrashReportGate.markShown(this@MainActivity)
                                    }
                                    crashReport = null
                                }) { Text("知道了", maxLines = 1, softWrap = false) }
                            }
                        )
                    }

                    // 阶段 A：冷启动若发现上次异常退出（系统退出记录优先，心跳仅辅助），
                    // 当场复查无障碍并如实告知原因，不再把「心跳中断」谎称成系统杀进程。
                    var exitNotice by remember { mutableStateOf<com.azu.bookkeeper.core.ProcessExitNotice?>(null) }
                    LaunchedEffect(Unit) {
                        val notice = runCatching {
                            // 旧接口已由 consumeExitNotice 取代（仅保留兼容说明，不再作为 UI 判据）：
                            // com.azu.bookkeeper.core.ProcessLivenessGuard.consumeKillNotice(this@MainActivity)
                            com.azu.bookkeeper.core.ProcessLivenessGuard.consumeExitNotice(this@MainActivity)
                        }.getOrNull()
                        if (notice != null) {
                            // 当场复查：服务在后台退出时无障碍可能被一起撤销，这里立刻跑一次。
                            runCatching {
                                com.azu.bookkeeper.automation.service.A11yWatchdogService.checkNow(this@MainActivity)
                            }
                            val anomaly = runCatching {
                                com.azu.bookkeeper.automation.permission.AccessibilityHealth.detect(
                                    this@MainActivity, permissionGuide
                                )
                            }.getOrNull()
                            if (anomaly != null) A11yAlertBus.publish(anomaly)
                            exitNotice = notice
                        }
                    }
                    exitNotice?.let { notice ->
                        AuroraDialog(
                            onDismissRequest = { exitNotice = null },
                            title = { Text(notice.title) },
                            text = {
                                Text(
                                    notice.detail +
                                        if (notice.lastBeatAt > 0L) {
                                            "\n\n最后一次心跳：${com.azu.bookkeeper.core.DateTimeUtils.format(notice.lastBeatAt)}"
                                        } else "",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            confirmButton = {
                                CutePrimaryButton(onClick = { exitNotice = null }) { Text("知道了", maxLines = 1, softWrap = false) }
                            }
                        )
                    }

                    // 阶段 G：数据库异常恢复必须由用户明确确认（绝不在启动时静默搬库/建空库）。
                    // 只有崩溃日志被分类为数据库相关问题时才出现；确认后先做一致性备份，
                    // 备份校验通过才移走原库；取消则保留原库与现有状态，不做任何修改。
                    var dbRecoveryKind by remember { mutableStateOf<DbFailureKind?>(null) }
                    var dbRecoveryBusy by remember { mutableStateOf(false) }
                    val uiScope = rememberCoroutineScope()
                    LaunchedEffect(Unit) {
                        dbRecoveryKind = runCatching {
                            CrashGuard.pendingDbRecovery(this@MainActivity)
                        }.getOrNull()
                    }
                    dbRecoveryKind?.let { kind ->
                        AuroraDialog(
                            onDismissRequest = {
                                if (!dbRecoveryBusy) {
                                    CrashGuard.clearPendingDbRecovery(this@MainActivity)
                                    dbRecoveryKind = null
                                }
                            },
                            title = { Text("检测到数据库异常") },
                            text = {
                                Text(
                                    "异常类型：${kind.name}\n${DatabaseErrorClassifier.userMessage(kind)}\n\n" +
                                        "是否执行安全恢复？\n" +
                                        "· 先把数据库（含 WAL 等关联文件）完整备份到应用私有目录 crash_backup/ 并校验；\n" +
                                        "· 备份成功后才移走原库，由应用新建空库；备份文件保留，不会删除；\n" +
                                        "· 备份失败立即中止，原数据不动；\n" +
                                        "· 选择「暂不恢复」则什么都不改，稍后可在自检页处理。",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            confirmButton = {
                                CutePrimaryButton(
                                    enabled = !dbRecoveryBusy,
                                    onClick = {
                                        dbRecoveryBusy = true
                                        uiScope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    CrashGuard.performConfirmedRecovery(
                                                        this@MainActivity, "用户确认恢复：${kind.name}"
                                                    )
                                                }.getOrNull()
                                            }
                                            dbRecoveryBusy = false
                                            dbRecoveryKind = null
                                            if (result?.success == true) {
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "已备份到 crash_backup 并重置数据库，应用将重新启动",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                                runCatching { finishAffinity() }
                                                Runtime.getRuntime().exit(0)
                                            } else {
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "恢复未完成：${result?.error ?: "未知错误"}（原数据未改动）",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                ) { Text(if (dbRecoveryBusy) "处理中…" else "备份并恢复", maxLines = 1, softWrap = false) }
                            },
                            dismissButton = {
                                CuteOutlinedButton(
                                    enabled = !dbRecoveryBusy,
                                    onClick = {
                                        CrashGuard.clearPendingDbRecovery(this@MainActivity)
                                        dbRecoveryKind = null
                                    }
                                ) { Text("暂不恢复", maxLines = 1, softWrap = false) }
                            }
                        )
                    }

                    // v1.4.7：无障碍关闭提示——全局事件总线订阅。
                    // 旧实现只在「设置页 / 自检页」打开时才检测并弹窗，用户在别的 App 付款时
                    // 发现识屏失效，根本不会来这两页；守护的 Overlay 提示又因服务关闭时
                    // canShow() 必 false 而弹不出来。现在检测方统一 publish，这里用系统
                    // AlertDialog 弹出，不需要无障碍窗口 / 悬浮窗权限，也不依赖当前页面。
                    var a11yAnomaly by remember { mutableStateOf<AccessibilityAnomaly?>(null) }
                    LaunchedEffect(Unit) {
                        A11yAlertBus.events.collect { anomaly ->
                            // v1.5.2：清空哨兵 —— 用户已经处理过，不能因为 replay 再弹一次
                            if (anomaly.signature == A11yAlertBus.CLEAR_SIGNATURE) {
                                a11yAnomaly = null
                                return@collect
                            }
                            // 展示前复核实时状态：开关开了**并且服务真的绑定着**才丢弃。
                            // v1.6.0：旧逻辑只看开关，开关开着但服务已失效（进程被杀后未重绑）
                            // 的异常会被当成误报直接吞掉，用户永远看不到提示。
                            if (permissionGuide.isAccessibilityEnabled() &&
                                permissionGuide.isAccessibilityServiceReady()
                            ) {
                                a11yAnomaly = null
                                runCatching {
                                    com.azu.bookkeeper.automation.service.CaptureHealthNotifier.clear(
                                        this@MainActivity
                                    )
                                }
                                return@collect
                            }
                            a11yAnomaly = anomaly
                            // 真正展示后才去重 / 计数，避免检测的竞争消费问题
                            runCatching { AccessibilityHealth.markReported(this@MainActivity, anomaly) }
                        }
                    }
                    a11yAnomaly?.let { anomaly ->
                        AuroraDialog(
                            onDismissRequest = {
                                a11yAnomaly = null
                                A11yAlertBus.clear()
                            },
                            title = { Text(anomaly.title) },
                            text = {
                                Text(
                                    anomaly.detail + "\n\n" + anomaly.advice,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            confirmButton = {
                                CutePrimaryButton(onClick = {
                                    a11yAnomaly = null
                                    A11yAlertBus.clear()
                                    runCatching {
                                        startActivity(permissionGuide.accessibilitySettingsIntent())
                                    }
                                }) { Text("去开启", maxLines = 1, softWrap = false) }
                            },
                            dismissButton = {
                                CuteOutlinedButton(onClick = {
                                    a11yAnomaly = null
                                    A11yAlertBus.clear()
                                }) { Text("知道了", maxLines = 1, softWrap = false) }
                            }
                        )
                    }

                    // v1.3.34：更新完成后复查无障碍授权。ROM 升级常会重置它，
                    // 静默失败会让用户以为「自动记账坏了」。只在更新过且确实未开启时弹一次。
                    var needA11yRecheck by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        if (com.azu.bookkeeper.core.UpdateA11yRecheck.consumePending(this@MainActivity)) {
                            needA11yRecheck = !permissionGuide.isAccessibilityEnabled()
                        }
                    }
                    if (needA11yRecheck) {
                        AuroraDialog(
                            onDismissRequest = { needA11yRecheck = false },
                            title = { Text("更新完成，请重新开启无障碍") },
                            text = {
                                Text(
                                    "系统可能在更新后撤销了「少花点儿」的识屏授权。" +
                                        "当前自动记账不会触发，请到系统设置里重新打开；" +
                                        "手动记账不受影响。"
                                )
                            },
                            confirmButton = {
                                CutePrimaryButton(onClick = {
                                    needA11yRecheck = false
                                    runCatching {
                                        startActivity(permissionGuide.accessibilitySettingsIntent())
                                    }
                                }) { Text("去开启", maxLines = 1, softWrap = false) }
                            },
                            dismissButton = {
                                CuteOutlinedButton(onClick = { needA11yRecheck = false }) { Text("稍后", maxLines = 1, softWrap = false) }
                            }
                        )
                    }

                    LaunchedEffect(Unit) {
                        quickCaptureEvents.collect { request ->
                            navController.navigate(Screen.billEdit(prefill = request.toPrefill())) {
                                launchSingleTop = true
                            }
                        }
                    }

                    LaunchedEffect(Unit) {
                        destinationEvents.collect { route ->
                            navController.navigate(route) { launchSingleTop = true }
                        }
                    }

                    // 前台低置信度校对弹窗（悬浮窗/通知由 VerificationController 降级处理）
                    VerificationDialogHost()
                }
            }
        }
    }

    /** singleTop 热启动：新 Intent 不重建 Activity，必须在此转发给 NavHost。 */
    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        QuickCaptureLauncher.resolve(newIntent)?.let { request ->
            quickCaptureEvents.tryEmit(request)
            return
        }
        // 常驻通知（→ 自动化设置页）等普通页面入口：走独立事件流，避免和记账表单混淆。
        AppEntryRouter.resolveBillEditRoute(newIntent)
            ?.let { route -> destinationEvents.tryEmit(route) }
            ?: AppEntryRouter.resolve(newIntent)?.let { route -> destinationEvents.tryEmit(route) }
    }

    /**
     * 回到前台时兜底恢复：
     * 1) 悬浮球：开关已开 + 已授权 + 球没在跑 → 补拉起；
     * 2) 常驻通知：自动化开关已开时恢复 / 刷新前台服务（见 [AutoCaptureForegroundService.ensureRunning]）。
     *    Android 13+ 在未授权 POST_NOTIFICATIONS 期间投递的前台通知会被系统直接丢弃且不补发，
     *    用户事后去系统设置授权也不会自动出现 → 必须在这里再 startForeground 一次刷出来，
     *    否则就表现为「明明开了通知权限，通知栏却一直没有常驻通知」。
     * 覆盖「进程被系统杀掉后重新打开 App」和「刚从一个页面切回来」两种场景，
     * 是 START_NOT_STICKY（避免崩溃循环）下的主要恢复手段。
     */
    override fun onResume() {
        super.onResume()
        uiScope.launch {
            // 安全模式：上次启动崩溃过就不再自动拉起悬浮层服务，
            // 否则「拉起→崩溃→重启→再拉起」会形成永远打不开的死循环。
            val safeMode = runCatching { SafeMode.isActive(this@MainActivity) }.getOrDefault(false)
            if (!safeMode) {
                runCatching {
                    val enabled = automationSettings.floatingBallEnabled.first()
                    if (enabled && !QuickBallService.isRunning && permissionGuide.canDrawOverlays()) {
                        QuickBallService.start(this@MainActivity)
                    }
                }
            }
            // 阶段 B/E：回到前台先按真实设置与系统授权刷新运行时维度，再走统一恢复协调器对账
            // （ensureRunning 内部委托 ServiceRecoveryCoordinator.reconcile，按进程会话确认前台服务）。
            runCatching {
                val enabled = automationSettings.enabled.first()
                com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.setUserEnabled(enabled)
                com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.setPaused(
                    com.azu.bookkeeper.core.AutomationPause.isPaused(this@MainActivity)
                )
                com.azu.bookkeeper.automation.runtime.AutomationRuntimeController.setPermissionGranted(
                    permissionGuide.isAccessibilityEnabled()
                )
            }
            runCatching {
                AutoCaptureForegroundService.ensureRunning(this@MainActivity, automationSettings)
            }
            // v1.3.13：每次回到前台都体检一次无障碍。
            // 覆盖安装 APK 后系统会撤销无障碍授权（日志 source=com.android.packageinstaller），
            // 以前只有自动记账前台服务在跑时才会被守护发现；没开自动化的用户
            // 打开 App 也看不到任何提示，误以为「识屏坏了」。
            // 这里主动检查：有 WRITE_SECURE_SETTINGS 就自动写回，没有就发一条通知。
            runCatching {
                com.azu.bookkeeper.automation.service.A11yWatchdogService.checkNow(this@MainActivity)
            }
            // v1.3.31：回到前台先读系统真实授权再刷新本地状态，
            // 覆盖安装后系统撤销授权时，开关不会停留在「已开启」的假状态。
            // v1.4.7：detect 改为纯查询后，把发现的异常发布到全局总线触发 Dialog——
            // 旧实现丢弃返回值，等于检测到了却没人展示（这正是「关闭提示不弹窗」主因）。
            runCatching {
                AccessibilityHealth.detect(this@MainActivity, permissionGuide)
                    ?.let { A11yAlertBus.publish(it) }
            }
            // 摇一摇走独立前台服务：与悬浮层安全模式无关，回到前台时按设置恢复
            runCatching {
                if (automationSettings.quickGesture.first() == QuickGestureCodes.SHAKE) {
                    ShakeQuickAddService.start(this@MainActivity)
                }
            }
            // v1.6.0：冷启动前 15s 是系统重新绑定无障碍的宽限期，立即检查会漏判
            // 「开关开着但服务没绑定」。宽限期过后再复查一次，确保一定会提示。
            runCatching {
                launch {
                    kotlinx.coroutines.delay(16_000L)
                    runCatching {
                        com.azu.bookkeeper.automation.service.A11yWatchdogService.checkNow(this@MainActivity)
                    }
                    runCatching {
                        com.azu.bookkeeper.automation.runtime.AutomationRuntimeController
                            .setPermissionGranted(permissionGuide.isAccessibilityEnabled())
                    }
                    runCatching {
                        AccessibilityHealth.detect(this@MainActivity, permissionGuide)
                            ?.let { A11yAlertBus.publish(it) }
                    }
                }
            }
        }
    }

    /**
     * 常驻通知上的「今日支出」跟随账单实时刷新。
     *
     * 为什么需要它：用户从常驻通知点「记一笔」→ 表单保存 → popBackStack 回到首页，
     * 整个过程 Activity 没有 pause/resume，onCreate 只跑一次，通知上的金额会一直是旧值。
     *
     * v1.3.39：改为订阅「账单变更戳」而不是整本账单。
     * 旧实现把账本全部账单读进内存（每行两次 JSON 解析）只为了在变化后触发一次刷新，
     * 账本越记越厚，这一路的分配与 GC 就越明显；变更戳只有一行 COUNT 查询。
     * 再加 400ms 去抖：批量导入 / 连续记账只刷新最后一次通知。
     *
     * 只更新「已经存在的常驻通知」，不拉起服务、不新建通知，异常全部吞掉记日志，
     * 记账功能绝不因为通知刷新失败受影响。
     */
    @OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    private fun observeTodayExpenseForNotification() {
        uiScope.launch {
            runCatching {
                settings.defaultBookId
                    .flatMapLatest { bookId ->
                        if (bookId <= 0L) flowOf(Unit) else observeBillTicks(bookId)
                    }
                    .debounce(NOTIFICATION_REFRESH_DEBOUNCE_MS)
                    .catch { e ->
                        Timber.w(e, "observe bill change ticks failed")
                        emit(Unit)
                    }
                    .collect {
                        // 账单有任何变动就让服务重新取数并刷新通知（含今日/本月/预算等用户勾选项）
                        AutoCaptureForegroundService.refreshNow(this@MainActivity)
                    }
            }.onFailure { Timber.w(it, "today expense collector stopped") }
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private companion object {
        /** 连续记账 / 批量导入时，把常驻通知刷新合并到最后一次写库之后（v1.3.39）。 */
        const val NOTIFICATION_REFRESH_DEBOUNCE_MS = 400L
    }
}
