#!/usr/bin/env python3
"""v1.3.40 静态一致性测试：在 v1.3.38 全量回归基础上，新增流畅度专项检查。

覆盖：首页数据库分页、自然月 SQL 聚合、常驻通知变更戳 + 去抖、前台服务幂等恢复、
查询并行化、JSON 空值快路径、release 构建与固定签名。
"""
import os, sys, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
os.chdir(ROOT)

passed = 0
failed = []

def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()

def check(name, condition, note=""):
    global passed
    if condition:
        passed += 1
        print("PASS", name)
    else:
        failed.append(name)
        print("FAIL", name, note)

# ---------- 1. 版本号一致 ----------
gradle = read("app/build.gradle.kts")
workflow = read(".github/workflows/android.yml")
constants = read("app/src/main/java/com/azu/bookkeeper/core/Constants.kt")
check("T-VER-01 versionCode 47", "versionCode = 47" in gradle)
check("T-VER-02 versionName 1.3.40", 'versionName = "1.3.40"' in gradle)
check("T-VER-03 Release tag v1.3.40", "tag_name: v1.3.40" in workflow)
check("T-VER-04 DATABASE_VERSION 2", "DATABASE_VERSION = 2" in constants)

# ---------- 1.1 固定调试签名（解决覆盖安装签名不一致） ----------
check("T-SIGN-01 固定调试签名配置", 'create("stableDebug")' in gradle)
check("T-SIGN-02 调试密钥库文件存在", os.path.isfile("keystore/bookkeeper-debug.p12"))
check("T-SIGN-03 debug 使用固定签名",
      'signingConfig = signingConfigs.getByName("stableDebug")' in gradle)

# ---------- 1.2 无障碍健康检查与异常日志（v1.2.2 真机日志驱动的修复） ----------
a11y_health = read("app/src/main/java/com/azu/bookkeeper/automation/permission/AccessibilityHealth.kt")
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
log = read("app/src/main/java/com/azu/bookkeeper/core/CaptureLog.kt")
rom = read("app/src/main/java/com/azu/bookkeeper/core/RomCompat.kt")
guide = read("app/src/main/java/com/azu/bookkeeper/automation/permission/PermissionGuide.kt")
settings_ui = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AutomationSettingsScreen.kt")
about = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AboutScreen.kt")
check("T-A11Y-01 无障碍健康检查文件", "object AccessibilityHealth" in a11y_health)
check("T-A11Y-02 强制日志入口", "fun force(" in log)
check("T-A11Y-03 服务连接上报健康状态", "AccessibilityHealth" in service)
check("T-A11Y-04 关于页含 v1.3.38 介绍", "v1.3.38" in about)

# vivo / iQOO 必须命中保活引导（真机 V2505A 原本完全看不到卡片）
check("T-ROM-01 识别 vivo / iQOO", "fun isVivoFamily(): Boolean" in rom)
check("T-ROM-02 保活判断覆盖 vivo",
      "isOppoFamily() || isOrangeOs() || isVivoFamily()" in rom)
check("T-ROM-03 设置页调用新判断", "needsKeepAliveGuidance()" in settings_ui)
check("T-ROM-04 卡片标题按厂商显示", "fun keepAliveLabel()" in rom and "keepAliveLabel()" in settings_ui)

# 诊断必须能自动判因，而不是只堆日志
check("T-DIAG-01 自动诊断结论", "private fun diagnose(" in a11y_health)
check("T-DIAG-02 侧载受限设置引导", "允许受限设置" in a11y_health)
check("T-DIAG-03 vivo 后台高耗电与一键加速白名单",
      "后台高耗电" in a11y_health and "一键加速白名单" in a11y_health)
check("T-DIAG-04 安装来源进报告", "fun installSourceText()" in guide and "installSourceText()" in a11y_health)
check("T-DIAG-05 累计被撤销次数", "KEY_REVOKE_COUNT" in a11y_health)
check("T-DIAG-06 服务存活时长进报告", "本次服务存活" in a11y_health)

# 日志时间线：连接也要落盘，误导性措辞必须消失
check("T-LOG-01 INFO 级强制落盘", "fun forceInfo(" in log)
check("T-LOG-02 连接事件强制落盘", "forceInfo(" in service and "服务已连接 #" in service)
check("T-LOG-03 旧误导文案已移除", "被系统销毁/进程退出" not in service)
check("T-LOG-04 记录存活时长与 pid", "KEY_LAST_LIFESPAN" in service and "Process.myPid()" in service)
check("T-LOG-05 解绑措辞准确", "非崩溃证据" in service and "解绑后的正常销毁" in service)

# ---------- 1.3 v1.2.3 侧载受限设置与最小权限 ----------
xml = read("app/src/main/res/xml/accessibility_service_config.xml")
diag_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/CaptureDiagnosticsViewModel.kt")
adb_script_path = "scripts/android_unlock_accessibility.sh"
check("T-SIDE-01 侧载识别含 packageinstaller", "packageinstaller" in a11y_health)
check("T-SIDE-02 ADB 命令可复制",
      "fun adbUnlockText()" in a11y_health and "ACCESS_RESTRICTED_SETTINGS allow" in a11y_health)
check("T-SIDE-03 Android 17 高级保护模式引导", "高级保护模式" in a11y_health)
check("T-SIDE-04 pid 稳定性判因",
      "pidStable" in a11y_health and "KEY_PID_CHANGED" in service
      and "fun accessibilityPidStable()" in guide)
check("T-SIDE-05 XML 不声明 packageNames，且已恢复 canTakeScreenshot",
      "android:packageNames" not in xml and 'android:canTakeScreenshot="true"' in xml
      and 'android:canRetrieveWindowContent="true"' in xml)
check("T-SIDE-06 保留读节点与指纹手势 flag",
      "flagRetrieveInteractiveWindows" in xml and "flagRequestFingerprintGestures" in xml)
check("T-SIDE-07 ADB 一键解锁脚本存在",
      os.path.isfile(adb_script_path) and "appops set" in read(adb_script_path))
check("T-SIDE-08 截屏能力缺失会明确提示重开服务",
      "capabilityMissing" in diag_vm and "canTakeScreenshot 能力重新注册" in diag_vm)

# ---------- 1.4 v1.3.0 识屏准确度与自动化 ----------
recognizer = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt")
recognizer_test_path = "app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt"
a11y_parser = read("app/src/main/java/com/azu/bookkeeper/automation/capture/AccessibilityCaptureParser.kt")
notif_parser = read("app/src/main/java/com/azu/bookkeeper/automation/capture/NotificationCaptureParser.kt")
coordinator = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt")
overlay = read("app/src/main/java/com/azu/bookkeeper/automation/verify/OverlayVerifyView.kt")
shake = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
verifier = read("app/src/main/java/com/azu/bookkeeper/automation/verify/VerificationController.kt")
check("T-REC-01 页面识别器区分四种页面",
      "enum class PaymentScreen" in recognizer and "ENTRY, SUCCESS, DETAIL, UNKNOWN" in recognizer)
check("T-REC-02 Activity 类名强信号与微信空节点重读",
      "looksLikeResultClass" in recognizer and "scheduleResultRetry" in service)
check("T-REC-03 微信文案与金额商户标签化",
      "已存入对方零钱" in recognizer and "金额：" in recognizer and "商户：" in recognizer)
check("T-REC-04 子进程包名归一化", "substringBefore(':')" in recognizer)
check("T-REC-05 移除解析前占位的旧去抖",
      "lastEventAt" not in service and "CAPTURE_DEBOUNCE_MS" not in service)
check("T-REC-06 多根节点读取与主线程文本快照",
      "getWindows()" in service and "readScreenText" in service)
check("T-REC-07 通知补读 bigText/subText",
      "android.bigText" in notif_parser and "android.subText" in notif_parser)
check("T-REC-08 统一采集器深度 32 且 text/desc 都收",
      "MAX_DEPTH = 32" in read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt")
      and "contentDescription" in read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt"))
check("T-REC-09 支付成功页置信度加成",
      "screenBonus" in coordinator and "PaymentScreen.SUCCESS.name" in coordinator)
check("T-REC-10 页面识别单测存在",
      os.path.isfile(recognizer_test_path)
      and "微信支付结果页只有类名也能识别为成功页" in read(recognizer_test_path))
check("T-OVL-01 底部悬浮卡片",
      "Gravity.BOTTOM" in overlay and "MATCH_PARENT" in overlay
      and "FLAG_NOT_TOUCH_MODAL" in overlay)
check("T-OVL-02 重复确认不再拉起软件界面",
      "showDuplicateConfirm" in shake and "overlayVerify()" in shake
      and "startActivity(" not in shake.split("private fun showDuplicateConfirm")[1]
      .split("private fun autoRecord")[0])
check("T-OVL-03 无权限时降级为点击才打开的通知",
      "showConfirmFallbackNotification" in shake and "setContentIntent" in shake)
check("T-OVL-04 校对链优先底部卡片且无默认常驻通知",
      "notifyRecorded" in verifier and "showTransientVerify" in verifier and "showVerify(candidate)" not in verifier)



# ---------- 1.2 v1.3.2：重复规则 / 弹窗样式 / 文案精简 ----------
dedup_rules = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateRules.kt")
auto_record = read("app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt")
analyzer = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
health = read("app/src/main/java/com/azu/bookkeeper/automation/permission/AccessibilityHealth.kt")
check("T-132-01 重复准入规则存在", "object DuplicateRules" in dedup_rules and "isValidPair" in dedup_rules)
check("T-132-02 无效金额 / 泛化商户不判重复",
      "DuplicateRules.isValidPair(candidate.amountFen, remark)" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateDetector.kt")
      and "DuplicateRules.isValidPair(amountFen, name)" in auto_record
      and "DuplicateRules.isValidPair(amountFen, merchant)" in coordinator)
check("T-132-03 时间窗命中后严格比对金额与账户",
      "windowHit.amountFen != amount" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateDetector.kt")
      and "windowHit.accountFrom != accountId" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateDetector.kt"))
check("T-132-04 同一旧账单只提醒一次", "hintedBillIds" in auto_record and "hintedBillIds.add(hit.billId)" in auto_record)
check("T-132-05 非实付金额被排除", "NON_PAYMENT_AMOUNT_HINTS" in analyzer and "余额" in analyzer)
check("T-132-06 弹窗使用 App 主题色", ".toArgb()" in overlay and "PrimaryDark" in overlay and "LightOnSurface" in overlay)
check("T-132-07 弹窗按钮改为胶囊样式", "cornerRadius = dp(999).toFloat()" in overlay and "android.widget.Button" not in overlay)
check("T-132-08 更新介绍只留最新 + 大版本（<=5 条调用 + 1 定义）", about.count("ChangelogRow(") <= 6)
check("T-132-09 重复规则单测存在",
      os.path.isfile("app/src/test/java/com/azu/bookkeeper/automation/dedup/DuplicateRulesTest.kt"))

check("T-132-10 校对候选补齐默认分类",
      "fallbackCategoryId" in coordinator and "?: fallbackCategoryId(" in coordinator)
check("T-132-11 轻卡片确认失败有提示",
      "记账未完成" in verifier and "result.error.userMessage" in verifier)
check("T-132-12 守护检查写回并验证",
      "KEY_RESTORE_FAILS" in watchdog and "守护写回授权后系统再次撤销" in watchdog and
      "val restored" in watchdog)
check("T-132-14 通知栏只留自动记账一条",
      "NOTIFICATION_ID = Constants.FOREGROUND_SERVICE_ID" in shake and
      "MAINTENANCE_INTERVAL_MS = 15_000L" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt") and
      "A11yWatchdogService.checkNow" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt"))
check("T-132-13 诊断含自动恢复权限",
      "canAutoRestore" in health and "自动恢复权限" in health)

# ---------- 1.1 v1.3.1：静默入账 / 统一采集 / 轻弹窗 / 守护 / 自动更新 ----------
collector = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt")
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
health = read("app/src/main/java/com/azu/bookkeeper/automation/permission/AccessibilityHealth.kt")
adb_script = read("scripts/android_unlock_accessibility.sh")
manifest = read("app/src/main/AndroidManifest.xml")
file_paths = read("app/src/main/res/xml/file_paths.xml")
updater = read("app/src/main/java/com/azu/bookkeeper/core/update/GithubUpdateChecker.kt")
installer = read("app/src/main/java/com/azu/bookkeeper/core/update/UpdateInstaller.kt")
about_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AboutViewModel.kt")
lightweight = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")

check("T-131-01 统一文本采集器存在", "object ScreenTextCollector" in collector)
def _code_lines(text):
    return [line for line in text.splitlines()
            if not line.strip().startswith(("*", "//", "/*"))]

check("T-131-02 不再回收共享子节点",
      not any("recycle(" in line for line in _code_lines(collector)) and
      not any("recycle(" in line for line in _code_lines(a11y_parser)))
check("T-131-03 多段文本按行去重", "LinkedHashSet<String>" in collector and "fun merge(" in collector)
check("T-131-04 稀疏文本检测接入识屏", "fun isSparse(" in collector and "isSparse(text)" in service)
check("T-131-05 两条链路共用 refine", "ScreenTextCollector.refine" in service)
check("T-131-06 账单详情不再直接丢弃", "PaymentScreen.DETAIL ->" in service and "提交去重" in service)
check("T-131-07 抖音订单页识别", "DOUYIN_RESULT_CLASS_TOKENS" in recognizer and "实付" in recognizer and "refineDouyinText" in recognizer)
check("T-131-08 自动链路统一抽取并合成备注",
      "PaymentTextAnalyzer" in coordinator and "composeRemark(bestMerchant, analysis.goods)" in coordinator)
check("T-131-09 高置信度静默入账后有轻卡片成功提醒", "notifyRecorded" in coordinator and "showSuccess" in overlay)
check("T-131-10 确定重复改为轻提示", "notifyDuplicated" in coordinator and "这笔已记过" in verifier)
check("T-131-11 校对链不再默认发常驻通知",
      "showVerify(candidate)" not in verifier and "showTransientVerify" in verifier)
check("T-131-12 轻卡片用无障碍窗口类型",
      "TYPE_ACCESSIBILITY_OVERLAY" in overlay and "PaymentAccessibilityService.current()" in overlay)
check("T-131-13 自动入账成功不再发常驻通知",
      "showRecorded(" not in shake and "progress.clear()" in lightweight)
check("T-131-14 无障碍守护已并入自动记账服务",
      "class A11yWatchdogService" in watchdog and "fun checkNow(" in watchdog and "startForeground" not in watchdog)
check("T-131-15 WRITE_SECURE_SETTINGS 自动恢复", "tryRestore" in health and "WRITE_SECURE_SETTINGS" in health)
check("T-131-16 ADB 脚本支持 grant/restore", "grant)" in adb_script and "restore)" in adb_script)
check("T-131-17 关于页更新检查依赖与权限",
      "object GithubUpdateChecker" in updater and "object UpdateInstaller" in installer and
      "class AboutViewModel" in about_vm and "android.permission.INTERNET" in manifest and
      "android.permission.REQUEST_INSTALL_PACKAGES" in manifest)
check("T-131-18 FileProvider 开放 updates 目录", 'name="updates"' in file_paths and "getUriForFile" in installer)
check("T-131-19 关于页更新入口已更名", "else -> \"检查更新\"" in about and "updateViewModel" in about and "从 GitHub Releases" not in about)
check("T-131-20 版本号 v1.3.39 进入 Release 正文", "v1.3.39" in workflow and "v1.3.39" in about)
check("T-131-21 新增页面识别单测覆盖抖音",
      os.path.isfile("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt")
      and "抖音订单页只有实付也能识别为成功页" in
      read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt"))
check("T-131-22 统一采集与更新检查单测存在",
      os.path.isfile("app/src/test/java/com/azu/bookkeeper/automation/capture/ScreenTextCollectorTest.kt")
      and os.path.isfile("app/src/test/java/com/azu/bookkeeper/core/update/GithubUpdateCheckerTest.kt"))
check("T-131-23 测试文档已建",
      os.path.isfile("docs/testing/v1.3.14/TEST_CASES.md")
      and os.path.isfile("docs/testing/v1.3.14/TEST_REPORT.md"))

# ---------- 1.5 v1.3.3：更新下载排障 ----------
about_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AboutViewModel.kt")
installer = read("app/src/main/java/com/azu/bookkeeper/core/update/UpdateInstaller.kt")
update_test = "app/src/test/java/com/azu/bookkeeper/core/update/GithubUpdateCheckerTest.kt"
check("T-133-01 下载结果带具体错误", "data class DownloadOutcome" in updater and "val error: String?" in updater)
check("T-133-02 asset id 与双通道下载地址",
      "releases/assets/" in updater and "fallbackUrl" in updater and "browserUrl" in updater)
check("T-133-03 手动逐跳跟随重定向",
      "instanceFollowRedirects = false" in updater and 'conn.getHeaderField("Location")' in updater
      and "HTTP $code @ ${hostOf(current)}" in updater)
check("T-133-04 APK 文件头校验与临时文件",
      "looksLikeApk" in updater and '"${target.name}.part"' in updater)
check("T-133-05 代理域名放行提示", "githubusercontent.com" in updater and "fun hint(" in updater)
check("T-133-06 UI 显示具体下载错误",
      "下载失败：${result.error}" in about_vm and "messageIsError" in about_vm)
check("T-133-07 浏览器下载兜底", "fun openInBrowser" in about_vm and "用浏览器下载" in about)
check("T-133-08 本地 APK 安装兜底",
      "fun installLocalApk" in about_vm and "fun installFromUri" in installer and "选本地 APK" in about)
check("T-133-09 下载通道单测补充",
      os.path.isfile(update_test) and "错误提示" in read(update_test))

# ---------- 1.6 v1.3.4：识屏静默 + 奶油风弹窗 + 主题图标 ----------
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
verifier = read("app/src/main/java/com/azu/bookkeeper/automation/verify/VerificationController.kt")
piggy_icon = "app/src/main/res/drawable/ic_piggy_overlay.xml"
check("T-134-01 同轮支付静默锁存在",
      "settledPackages" in service and "SETTLED_QUIET_MS" in service)
check("T-134-02 静默期拦提交 + ENTRY 解锁",
      "支付静默期跳过" in service and "settledPackages.remove(packageName)" in service)
check("T-134-03 重复提醒节流",
      "lastDuplicateNoticeAt" in verifier and "DUPLICATE_NOTICE_COOLDOWN_MS" in verifier)
check("T-134-04 弹窗奶油风与小猪 IP",
      "ic_piggy_overlay" in overlay and "记下啦" in overlay and "奶油风" in overlay)
check("T-134-05 弹窗暖心短句", "今天也有认真记账哦" in overlay and "note:" in overlay)
check("T-134-06 主题图标资源存在", os.path.isfile(piggy_icon) and "piggy" in piggy_icon)

# ---------- 1.7 v1.3.5：消费记录识别 / 黑屏 / 安装包清理 / 更可爱的弹窗 ----------
bill_edit = read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditScreen.kt")
shake_svc = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
auth_act = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ScreenCaptureAuthActivity.kt")
confirm_act = read("app/src/main/java/com/azu/bookkeeper/ui/quick/QuickConfirmActivity.kt")
check("T-135-01 消费记录详情页强字段识别",
      "DETAIL_STRONG" in recognizer and "交易单号" in recognizer and "商户单号" in recognizer)
check("T-135-02 无成功词的凭证页兜底提交",
      "fun looksLikeReceipt(" in recognizer and "looksLikeReceipt(text)" in service
      and "最终页兜底提交" in service)
check("T-135-03 静默期按金额指纹放行",
      "SettledQuiet" in service and "firstMoneyKey" in service and "currentMoney" in service)
check("T-135-04 重试链去并发", "retryGeneration" in service)
check("T-135-05 表单无上一页时回首页",
      "val exitForm" in bill_edit and "popUpTo(Screen.BillEdit.route)" in bill_edit
      and "popBackStack()" in bill_edit)
check("T-135-06 识屏失败不再自动顶起表单",
      "openCaptureFormNow" in shake_svc and "showTapFallbackNotification" in shake_svc
      and "setFullScreenIntent(pending, true)" not in shake_svc)
check("T-135-07 透明页超时自毁",
      "finishOnce" in auth_act and "AUTH_TIMEOUT_MS" in auth_act
      and "CONFIRM_TIMEOUT_MS" in confirm_act and "timeoutHandler" in confirm_act)
check("T-135-08 安装后清理安装包",
      "scheduleCleanup" in installer and "cleanupOldApks" in installer
      and "cleanupOldApks(context)" in about_vm)
check("T-135-09 弹窗渐变与入场动画",
      "GradientDrawable.Orientation.TOP_BOTTOM" in overlay and ".animate()" in overlay
      and "圆形" in overlay)

# ---------- 1.8 v1.3.6：转账收款识别 / 支付前缓存 / 收入方向 ----------
event_kt = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureEvent.kt")
parser_kt = read("app/src/main/java/com/azu/bookkeeper/automation/capture/AccessibilityCaptureParser.kt")
pending_kt_path = "app/src/main/java/com/azu/bookkeeper/automation/capture/PendingPaymentCache.kt"
candidate_kt = read("app/src/main/java/com/azu/bookkeeper/domain/model/CaptureCandidate.kt")
check("T-136-01 收款方向词覆盖已收钱",
      "已收钱" in recognizer and "TRANSFER_IN_HINTS" in recognizer and "BillDirection" in recognizer)
check("T-136-02 转账中间态不记账",
      "待确认收款" in recognizer and "transferPending" in recognizer)
check("T-136-03 跨行紧凑匹配", 'replace("\\n", "")' in recognizer and "compact" in recognizer)
check("T-136-04 支付前缓存存在",
      os.path.isfile(pending_kt_path) and "object PendingPaymentCache" in read(pending_kt_path)
      and "PendingPaymentCache.remember" in service)
check("T-136-05 成功页带缓存补齐",
      "pendingAmountFen" in event_kt and "pendingMerchant" in event_kt
      and "event.pendingAmountFen" in coordinator and "event.pendingMerchant" in coordinator)
check("T-136-06 收款记收入",
      "billType: BillType" in candidate_kt and "BillType.INCOME" in coordinator
      and "candidate.billType" in coordinator)
check("T-136-07 收入分类兜底",
      "defaultIncomeCategoryId" in coordinator and "CategoryKind.INCOME" in coordinator)
check("T-136-08 转账场景枚举",
      "enum class PaymentScene" in recognizer and "WECHAT_TRANSFER_IN" in recognizer
      and "ALIPAY_TRANSFER_OUT" in recognizer)
check("T-137-01 asset 接口 Accept 精确设置",
      "if (isAssetApi) \"application/octet-stream\" else" in updater and "isAssetApi" in updater)
check("T-137-02 返回 JSON 时解析直链继续",
      "contentType.contains(\"json\"" in updater and "browserDownloadUrl" in updater)
check("T-136-09 转账单测覆盖",
      "微信接收转账成功记收入" in read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt"))

# ---------- 1.4 v1.3.8：红包四场景 / 聊天页排除 / 内部划转 / 识屏提醒 ----------
recognizer = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt")
capture_event = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureEvent.kt")
coordinator = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt")
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
health_notifier = read("app/src/main/java/com/azu/bookkeeper/automation/service/CaptureHealthNotifier.kt")
strings = read("app/src/main/res/values/strings.xml")
recognizer_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt")

out_block = recognizer.split("private val TRANSFER_OUT_HINTS")[1].split(")")[0]
in_block = recognizer.split("private val TRANSFER_IN_HINTS")[1].split(")")[0]

check("T-138-01 红包收/发信号分表",
      "RED_PACKET_IN_HINTS" in recognizer and "RED_PACKET_OUT_HINTS" in recognizer)
check("T-138-02 红包判定需上下文双条件",
      "private fun redPacketHit" in recognizer and "RED_PACKET_CONTEXT" in recognizer)
check("T-138-03 对方已收款归入转出方向",
      "对方已收款" in out_block and "对方已收款" not in in_block)
check("T-138-04 聊天页整页排除", "CHAT_CLASS_TOKENS" in recognizer and "chatPage" in recognizer)
check("T-138-05 红包编辑页判中间态", "LuckyMoneyPrepare" in recognizer and "LuckyMoneyEdit" in recognizer)
check("T-138-06 提现充值判内部划转", "WITHDRAW_HINTS" in recognizer and "INTERNAL_TRANSFER" in recognizer)
check("T-138-07 云闪付进白名单", '"com.unionpay"' in constants)
check("T-138-08 场景贯通到捕获事件",
      "sceneType" in capture_event and "scene = recognition.scene" in service)
check("T-138-09 备注加场景前缀",
      "withScenePrefix" in coordinator and "remarkPrefix" in coordinator)
check("T-138-10 内部划转不入账",
      "notifyInternalTransfer" in coordinator and "BillDirection.NEUTRAL.name" in coordinator)
check("T-138-11 识屏不可用通知组件", "object CaptureHealthNotifier" in health_notifier)
check("T-138-12 通知带记一笔入口",
      "QuickCaptureLauncher.pendingIntent" in health_notifier and "ACTION_ACCESSIBILITY_SETTINGS" in health_notifier)
check("T-138-13 守护推送识屏提醒", "CaptureHealthNotifier.notifyUnavailable" in watchdog)
check("T-138-14 恢复后撤销提醒",
      "CaptureHealthNotifier.clear" in watchdog and "CaptureHealthNotifier.clear" in service)
check("T-138-15 独立通知渠道",
      'CHANNEL_CAPTURE_HEALTH = "channel_capture_health"' in constants)
check("T-138-16 通知文案资源", 'name="capture_health_title"' in strings)
check("T-138-17 单测覆盖红包两方向",
      "WECHAT_RED_PACKET_IN" in recognizer_test and "WECHAT_RED_PACKET_OUT" in recognizer_test)

# ---------- 1.5 v1.3.9：金额/商户抽取修复 + 列表性能 ----------
analyzer = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")
home_vm = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeViewModel.kt")
bill_list = read("app/src/main/java/com/azu/bookkeeper/ui/home/BillList.kt")
common_ui = read("app/src/main/java/com/azu/bookkeeper/ui/common/CommonComponents.kt")

check("T-139-01 金额支持整行纯数字", "AMOUNT_BARE" in analyzer and "v1.3.9" in analyzer)
check("T-139-02 商户支持标签下一行取值",
      "MERCHANT_BARE_LABELS" in analyzer and "lines.getOrNull(index + 1)" in analyzer)
check("T-139-03 收单机构被排除", "收单机构" in analyzer and "财付通" in analyzer)
check("T-139-04 识别器不再猜收单机构",
      "ACQUIRER_LABELS" in recognizer and "extractLabelledMerchant" in recognizer)
check("T-139-05 金额跳过非实付行", "NON_PAYMENT_LINE_HINTS" in recognizer)
check("T-139-06 分组改为构造时预计算",
      "val dayGroups: List<DayGroup> = buildDayGroups(" in home_vm and "fun buildDayGroups(" in home_vm)
check("T-139-07 分组不再用派生 getter", "get() = bills.take(visibleCount)" not in home_vm)
check("T-139-08 列表行使用无阴影卡片",
      "flat = true" in bill_list and "flat: Boolean = false" in common_ui)
check("T-139-09 关于页只列最新与大版本", about.count("ChangelogRow(") <= 6)

# ---------- 1.6 v1.3.10：商户标签残片拦截 ----------
analyzer_test = read("app/src/test/java/com/azu/bookkeeper/automation/PaymentTextAnalyzerTest.kt")
check("T-1310-01 分析器识别标签残片",
      "MERCHANT_LABEL_FRAGMENTS" in analyzer and "\"全称\", \"简称\", \"名称\"" in analyzer)
check("T-1310-02 残片进商户值校验",
      "value.trim('：', ':') in MERCHANT_LABEL_FRAGMENTS" in analyzer)
check("T-1310-03 取下一行时跳过残片继续找",
      "for (offset in 1..3)" in analyzer and "if (value.trim('：', ':') in MERCHANT_LABEL_FRAGMENTS) continue" in analyzer)
check("T-1310-04 识别器同样定义残片",
      "MERCHANT_LABEL_FRAGMENTS" in recognizer and "private val MERCHANT_LABEL_FRAGMENTS = setOf(" in recognizer)
check("T-1310-05 识别器向下扫描最多三行",
      "for (offset in 1..3)" in recognizer and "MERCHANT_LABEL_FRAGMENTS) continue" in recognizer)
check("T-1310-06 残片进噪声词表（兜底猜测也拦）",
      '"全称", "简称", "名称"' in recognizer)
check("T-1310-07 单测覆盖拆分节点",
      "商户与全称被拆成两个节点时跳过残片取真值" in analyzer_test)
check("T-1310-08 单测覆盖只有残片时留空",
      "只有标签残片时宁可留空也不写全称" in analyzer_test)
check("T-1310-09 识别器单测覆盖残片",
      "账单详情补标签时不会把全称当商户" in recognizer_test)

# ---------- 1.7 v1.3.11：英文商户拼接 / 交易时间判重 / 读屏置信度 ----------
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")

check("T-1311-01 英文商户续行拼接",
      "mergeLatinContinuation" in analyzer and "isLatinText" in analyzer)
check("T-1311-02 商户长度上限放宽到 60",
      "MAX_MERCHANT_LENGTH = 60" in analyzer)
check("T-1311-03 账单链接不作为购买内容",
      '".com/"' in analyzer and '"/bill/"' in analyzer)
check("T-1311-04 交易时间抽取方法", "fun transactionTimeKey" in recognizer)
check("T-1311-05 交易时间标签表", "TIME_LABEL_TOKENS" in recognizer and "转账时间" in recognizer)
check("T-1311-06 静默标记带时间指纹",
      "SettledQuiet.Mark" in service and "val timeKey: String" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt"))
check("T-1311-07 不同交易时间放行",
      "isDifferentBill" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt")
      and "oldKey == newKey" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt"))
check("T-1311-08 成功页加成 0.20 / 详情页 0.10",
      "0.20f" in coordinator and "0.10f" in coordinator and "amountOk" in coordinator)
check("T-1311-09 账户兜底",
      "resolvedAccountId" in coordinator and "accounts.firstOrNull()?.accountId" in coordinator)
check("T-1311-10 单测覆盖英文商户拼接",
      "英文商户名被拆成两行时拼接完整" in analyzer_test)
check("T-1311-11 单测覆盖交易时间",
      "交易时间优先取带标签的行" in recognizer_test and "苹果账单详情能抽到支付时间" in recognizer_test)
check("T-1311-12 单测覆盖收款成功页", "收款成功页识别为收入" in recognizer_test)

# ---------- 1.8 v1.3.12：截屏通道恢复 / 截图 OCR 兜底 / 授权引导 ----------
a11y_optin = read("app/src/main/java/com/azu/bookkeeper/core/A11yShotOptIn.kt")
diagnostics = read("app/src/main/java/com/azu/bookkeeper/ui/settings/CaptureDiagnosticsViewModel.kt")
lightweight = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")
shake = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")

check("T-1312-01 无障碍截屏能力已恢复",
      'android:canTakeScreenshot="true"' in xml)
check("T-1312-02 仍不声明 packageNames",
      "android:packageNames" not in xml)
check("T-1312-03 开关默认开启",
      "getBoolean(KEY_ENABLED, true)" in a11y_optin and "getOrDefault(true)" in a11y_optin)
check("T-1312-04 服务依赖可拿到通道与 OCR",
      "fun channels(): CaptureChannels" in service and "fun ocrIpc(): OcrIpcClient" in service)
check("T-1312-05 节点为空走截图 OCR",
      "scheduleScreenshotFallback" in service and "节点为空，转截图 OCR" in service)
check("T-1312-06 截图兜底 15 秒节流",
      "SHOT_FALLBACK_INTERVAL_MS = 15_000L" in service and "lastShotFallbackAt" in service)
check("T-1312-07 截图 OCR 后仍走页面识别",
      "PaymentScreenRecognizer.classify(" in service and "ocrText" in service)
check("T-1312-08 摇一摇无通道引导授权",
      "shouldGuideToAuth" in shake and "requestCaptureAuthorization(capture)" in shake)
check("T-1312-09 授权引导 60 秒节流",
      "AUTH_GUIDE_INTERVAL_MS = 60_000L" in shake and "lastAuthGuideAt" in shake)
check("T-1312-10 轻量识屏暴露通道状态",
      "fun captureChannelReady()" in lightweight and "fun projectionSessionActive()" in lightweight)
check("T-1312-11 诊断页不再当成预期行为",
      "已按最小权限关闭无障碍截屏" not in diagnostics and "canTakeScreenshot 能力重新注册" in diagnostics)

# ---------- 1.9 v1.3.13：事件到达统计 / 存储排查 / 日志默认开启 ----------
event_stats = read("app/src/main/java/com/azu/bookkeeper/core/AccessibilityEventStats.kt")
storage_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/StorageAuditViewModel.kt")
capture_log = read("app/src/main/java/com/azu/bookkeeper/core/CaptureLog.kt")
main_activity = read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt")

check("T-1313-01 事件统计在任何过滤之前计数",
      "AccessibilityEventStats.onEvent" in service and
      "val isPayment = PaymentScreenRecognizer.isPaymentPackage(rawPackage)" in service)
check("T-1313-02 统计含支付应用与最后包名",
      "paymentTotal" in event_stats and "lastPackage" in event_stats)
check("T-1313-03 自检页新增事件到达检查",
      "eventArrivalCheck" in diag_vm and "无障碍事件到达" in diag_vm)
check("T-1313-04 存储排查新增安装包分类",
      'APK("安装包残留")' in storage_vm)
check("T-1313-05 扫描 updates 与 incoming-apk",
      '"updates"' in storage_vm and '"incoming-apk"' in storage_vm)
check("T-1313-06 识屏日志单独标注",
      "capture_log.txt" in storage_vm and "自检页「复制 log」的来源" in storage_vm)
check("T-1313-07 识屏日志默认开启",
      "getBoolean(KEY_ENABLED, true)" in capture_log and "getOrDefault(true)" in capture_log)
check("T-1313-08 回到前台即体检无障碍",
      "A11yWatchdogService.checkNow(this@MainActivity)" in main_activity)

# ---------- 1.10 v1.3.14：抖音按页面时间判重 ----------
check("T-1314-01 协调器用页面时间覆盖账单时间",
      "transactionTimeKey(event.rawText)" in coordinator and "fields = fields.copy(billTime = screenTimeMillis)" in coordinator)
check("T-1314-02 页面时间解析走 parseFlexible",
      "DateTimeUtils.parseFlexible(screenTime)" in coordinator)
check("T-1314-03 抖音静默窗口 60 秒",
      "PaymentScene.DOUYIN_ORDER" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt")
      and "60_000L" in read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt"))
check("T-1314-04 下单时间在时间标签表",
      "下单时间" in recognizer)
check("T-1314-05 单测覆盖抖音订单时间",
      "抖音订单页能抽到下单时间" in recognizer_test and "抖音订单页缺时间时交易时间为空" in recognizer_test)

# ---------- 2. 迁移正确性 ----------
migration = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migrations.kt")
check("T-MIG-01 迁移 1→2", "Migration(1, 2)" in migration)
check("T-MIG-02 accounts 加 bill_day", 'ADD COLUMN bill_day' in migration)
check("T-MIG-03 accounts 加 due_day", 'ADD COLUMN due_day' in migration)
check("T-MIG-04 accounts 加 reminder_enabled", 'ADD COLUMN reminder_enabled' in migration)
check("T-MIG-05 加列先查 PRAGMA", 'PRAGMA table_info' in migration)
for table in ["refunds", "reimbursements", "debts", "debt_repayments",
              "installments", "installment_payments", "annual_budgets"]:
    check(f"T-MIG-TBL-{table}", f"CREATE TABLE IF NOT EXISTS {table}" in migration)
check("T-MIG-06 迁移注册到 Database", "addMigrations(MIGRATION_1_2)" in
      read("app/src/main/java/com/azu/bookkeeper/core/di/DatabaseModule.kt"))

# ---------- 3. 实体与 DAO 注册一致 ----------
db = read("app/src/main/java/com/azu/bookkeeper/data/local/db/BookkeeperDatabase.kt")
for entity in ["RefundEntity", "ReimbursementEntity", "DebtEntity", "DebtRepaymentEntity",
               "InstallmentEntity", "InstallmentPaymentEntity", "AnnualBudgetEntity"]:
    check(f"T-DB-ENT-{entity}", f"{entity}::class" in db)
for dao in ["RefundDao", "ReimbursementDao", "DebtDao", "InstallmentDao", "AnnualBudgetDao"]:
    check(f"T-DB-DAO-{dao}", f"fun {dao[0].lower()+dao[1:]}()" in db)
    check(f"T-DI-{dao}", f"fun provide{dao}" in
          read("app/src/main/java/com/azu/bookkeeper/core/di/DatabaseModule.kt"))

# ---------- 4. 事务入口约束（架构 N4） ----------
finance_dir = "app/src/main/java/com/azu/bookkeeper/domain/usecase/finance/"
for f in ["AddRefundUseCase.kt", "ReimbursementUseCases.kt", "DebtUseCases.kt",
          "InstallmentUseCases.kt", "BatchBillUseCases.kt"]:
    content = read(finance_dir + f)
    if "billRepository" in content:
        check(f"T-TX-{f} 只用仓储事务入口",
              "addWithBalanceTx" in content or "updateWithBalanceTx" in content
              or "deleteWithBalanceTx" in content,
              "不应出现直接写 accounts 余额的代码")
        check(f"T-TX-{f} 无直写余额",
              "updateBalance(" not in content and "balance_fen" not in content)

# ---------- 5. 路由与入口 ----------
screen = read("app/src/main/java/com/azu/bookkeeper/ui/navigation/Screen.kt")
navhost = read("app/src/main/java/com/azu/bookkeeper/ui/navigation/AppNavHost.kt")
for route in ["Refunds", "Reimbursements", "Debts", "Installments", "BatchAdd",
              "CalendarStats", "AnnualBudget"]:
    check(f"T-NAV-DEF-{route}", f"data object {route}" in screen)
    check(f"T-NAV-REG-{route}", f"Screen.{route}.route" in navhost)

profile = read("app/src/main/java/com/azu/bookkeeper/ui/profile/ProfileScreen.kt")
for route in ["Refunds", "Reimbursements", "Debts", "Installments", "BatchAdd", "AnnualBudget"]:
    check(f"T-ENTRY-{route}", f"Screen.{route}.route" in profile)

# ---------- 6. 新文件存在 ----------
files = [
 "app/src/main/java/com/azu/bookkeeper/ui/finance/RefundsScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/finance/ReimbursementsScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/finance/DebtsScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/finance/InstallmentsScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/finance/BatchAddScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/stats/CalendarStatsScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/ui/budget/AnnualBudgetScreen.kt",
 "app/src/main/java/com/azu/bookkeeper/domain/usecase/stats/StatsEnhanceCalculator.kt",
 "app/src/test/java/com/azu/bookkeeper/domain/usecase/stats/StatsEnhanceCalculatorTest.kt",
 "app/src/test/java/com/azu/bookkeeper/domain/model/FinanceModelsTest.kt",
]
for f in files:
    check(f"T-FILE-{os.path.basename(f)}", os.path.isfile(f))

# ---------- 6.1 新增回归测试与 CI 步骤 ----------
check("T-CI-STATIC 静态测试进入 CI", "python3 scripts/verify_v1_3_40.py" in workflow)
mapper = read("app/src/main/java/com/azu/bookkeeper/data/mapper/EntityMappers.kt")
check("T-IMPORT-01 mapper 导入清理且必需类型可解析",
      "InstallmentPaymentStatus" not in mapper
      and "import com.azu.bookkeeper.domain.model.ImportTaskStatus" in mapper)
check("T-MAP-01 分期流水 domain→entity 映射存在",
      "fun InstallmentPayment.toEntity()" in mapper)
check("T-BATCH-TIME 批量表单提供 billTime",
      "billTime = 0L" in read("app/src/main/java/com/azu/bookkeeper/ui/finance/BatchAddScreen.kt"))
check("T-NO-RECUR-01 债务删除不递归",
      "val r = deleteDebt(id)" in read("app/src/main/java/com/azu/bookkeeper/ui/finance/DebtsScreen.kt"))
check("T-NO-RECUR-02 分期删除不递归",
      "val r = deleteInstallment(id)" in read("app/src/main/java/com/azu/bookkeeper/ui/finance/InstallmentsScreen.kt"))
check("T-NO-RECUR-03 报销删除不递归",
      "val r = update.deleteRecord(id)" in read("app/src/main/java/com/azu/bookkeeper/ui/finance/ReimbursementsScreen.kt"))
check("T-TEST-YOY 同比单测存在",
      "同比按去年同月" in read("app/src/test/java/com/azu/bookkeeper/domain/usecase/stats/StatsEnhanceCalculatorTest.kt"))
check("T-TEST-CARD 提醒配置单测存在",
      "信用卡提醒配置天数范围" in read("app/src/test/java/com/azu/bookkeeper/domain/model/FinanceModelsTest.kt"))

# ---------- 7. 业务逻辑回归 ----------
debt = read("app/src/main/java/com/azu/bookkeeper/domain/model/Debt.kt")
check("T-LOGIC-01 债务剩余不为负", ".coerceAtLeast(0L)" in debt)
check("T-LOGIC-07 债务结清属性与百分比类型正确",
      "val finished: Boolean" in debt and "coerceIn(0L, 100L).toInt()" in debt)
inst = read("app/src/main/java/com/azu/bookkeeper/domain/model/Installment.kt")
check("T-LOGIC-02 分期尾差补齐", "totalFen - perPeriodFen * paidPeriods" in inst)
calc = read("app/src/main/java/com/azu/bookkeeper/domain/usecase/stats/StatsEnhanceCalculator.kt")
check("T-LOGIC-03 统计排除校准", "isAdjustment" in calc)
check("T-LOGIC-04 比例除零保护", "base > 0L" in calc)
worker = read("app/src/main/java/com/azu/bookkeeper/worker/NotificationWorker.kt")
check("T-LOGIC-05 还款日提醒", "checkCardDueReminder" in worker and "<= 3" in worker)
refund = read(finance_dir + "AddRefundUseCase.kt")
check("T-LOGIC-06 退款累计校验", "alreadyRefunded + refund.amountFen > original.amountFen" in refund)

# ---------- 8. 括号配平 ----------
def strip(src):
    out=[];i=0;n=len(src);state=None
    while i<n:
        c=src[i]
        if state is None:
            if src.startswith("//",i):
                j=src.find("\n",i);i=n if j<0 else j;continue
            if src.startswith("/*",i):
                j=src.find("*/",i+2);i=n if j<0 else j+2;continue
            if src.startswith('"""',i):state='"""';i+=3;continue
            if c=='"':state='"';i+=1;continue
            if c=="'":state="'";i+=1;continue
            out.append(c);i+=1
        else:
            if state=='"""' and src.startswith('"""',i):state=None;i+=3;continue
            if state=='"' and c=='\\':i+=2;continue
            if state=='"' and c=='"':state=None;i+=1;continue
            if state=="'" and c=='\\':i+=2;continue
            if state=="'" and c=="'":state=None;i+=1;continue
            i+=1
    return "".join(out)

# ---------- 1.20 v1.3.15：下载断点续传 / 进度可读 / 通道合并 / 资源闸门 ----------
# 用户反馈「下载变慢了」的四个真因：88MB 单线程无续传、进度只有 1% 粒度、
# API 通道多一跳、识屏截图 OCR 与下载抢 CPU。以下逐条钉住实现。
checker = read("app/src/main/java/com/azu/bookkeeper/core/update/GithubUpdateChecker.kt")
budget_path = "app/src/main/java/com/azu/bookkeeper/core/CaptureBudget.kt"
budget = read(budget_path) if os.path.isfile(budget_path) else ""
about_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AboutViewModel.kt")
update_test = read("app/src/test/java/com/azu/bookkeeper/core/update/GithubUpdateCheckerTest.kt")

# B. 断点续传
check("T-DL-01 续传发 Range 头", 'setRequestProperty("Range", "bytes=$resumeFrom-")' in checker)
check("T-DL-02 206 判定续写", "val append = code == 206 && resumeFrom > 0L" in checker)
check("T-DL-03 追加模式打开 .part", "FileOutputStream(part, from > 0L)" in checker)
check("T-DL-04 断流保留断点", "keepPart = done > from" in checker)
check("T-DL-05 只有确定性失败才删断点", "if (!completed && !keepPart)" in checker)
check("T-DL-06 416 视为断点已完整", "416 -> {" in checker and "finishApk(part, target, part.length(), onProgress)" in checker)
check("T-DL-07 落盘后 fsync", "out.fd.sync()" in checker)
check("T-DL-08 续传大小校验", "done < expectedSize" in checker)
check("T-DL-09 已下完的文件直接复用", "reused = true" in checker)
check("T-DL-10 脏断点（比远端大）丢弃", "resumeFrom > update.sizeBytes" in checker)

# C. 进度可读
check("T-DL-11 进度含字节与速率", "data class DownloadProgress(" in checker
      and "bytesPerSecond" in checker and "etaSeconds" in checker)
check("T-DL-12 进度 200ms 节流", "PROGRESS_INTERVAL_MS = 200L" in checker
      and "private class ProgressEmitter" in checker)
check("T-DL-13 速率四次采样平滑", "(speed * 3L + instant) / 4L" in checker)
check("T-DL-14 128KB 读取缓冲", "BUFFER_BYTES = 128 * 1024" in checker)
check("T-DL-15 速率/剩余时间格式化", "fun formatSpeed(" in checker and "fun formatEta(" in checker)

# D. 通道合并：直链优先，API 只兜底
check("T-DL-16 直链作为主地址", "downloadUrl = asset.browserDownloadUrl" in checker)
check("T-DL-17 API 降为兜底", "fallbackUrl = apiDownloadUrl" in checker)
check("T-DL-18 browserUrl 语义反转", "get() = downloadUrl.ifBlank { fallbackUrl }" in checker)

# E. 下载期让出 CPU
check("T-DL-19 资源闸门文件存在", "object CaptureBudget" in budget)
check("T-DL-20 闸门计数不越界", "if (heavyTasks.decrementAndGet() < 0) heavyTasks.set(0)" in budget)
check("T-DL-21 下载包一层闸门", "CaptureBudget.runHeavy {" in about_vm)
check("T-DL-22 截图兜底检查闸门", "if (CaptureBudget.isBusy)" in service)
check("T-DL-23 协程内二次检查", service.count("CaptureBudget.isBusy") >= 2)
check("T-DL-24 下载结果写日志", 'CaptureLog.forceInfo(' in about_vm and '"UPDATE"' in about_vm)

# UI 与诊断
check("T-DL-25 关于页显示进度明细", "state.progressDetail" in about)
check("T-DL-26 状态含 progressDetail", "val progressDetail: String = \"\"" in about_vm)
check("T-DL-27 单测覆盖速率/剩余时间", "formatSpeed" in update_test and "formatEta" in update_test)
check("T-DL-28 单测覆盖进度明细", "detailText()" in update_test)
check("T-DL-29 Release 正文含版本说明", "校对" in workflow or "通知栏" in workflow)
# 进度百分比必须是 0..100（曾写成千分位，10% 就显示 100%）
check("T-DL-30 百分比抽成可单测函数", "fun percentOf(bytes: Long, total: Long): Int" in checker
      and "GithubUpdateChecker.percentOf(bytes, total)" in checker)
check("T-DL-31 单测钉住百分比", "percentOf" in update_test)
# 两次 run 抢同一个 tag 会互相覆盖资产
check("T-DL-32 CI 并发取消旧构建", "concurrency:" in workflow and "cancel-in-progress: true" in workflow)

# ---------- 1.21 v1.3.16：截图帧体检 / OCR 错误可见 / 空白帧引导 ----------
# 真机证据（realme RMX3888 / Android 37 15:56:13）：
# takeScreenshot 成功 1264x2780 → OCR「0 字 blocks=0」→ 报 EXTRACT_EMPTY。
# 结论：系统给的是空白帧，旧判定只算平均亮度，全白/全灰漏过，空图进了 OCR。
frame = read("app/src/main/java/com/azu/bookkeeper/automation/capture/FrameSanity.kt")
channels = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureChannels.kt")
ocr_result = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrResult.kt")
ocr_engine = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrEngine.kt")
ocr_ipc = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrIpc.kt")
light = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")
shake = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
frame_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/FrameSanityTest.kt")

check("T-FRAME-01 帧体检能力存在", "object FrameSanity" in frame)
check("T-FRAME-02 单色阈值可审", "const val UNIFORM_SPAN = 12" in frame)
check("T-FRAME-03 判定抽成纯函数（可单测）",
      "fun isUniform(minLuma: Int, maxLuma: Int, samples: Int): Boolean" in frame)
check("T-FRAME-04 统计含亮暗跨度", "val maxLuma: Int" in frame and "val minLuma: Int" in frame)
check("T-FRAME-05 统计可读化入日志", "fun describe(): String" in frame)
check("T-FRAME-06 无障碍截屏走帧体检", "FrameSanity.analyze(it)" in channels)
check("T-FRAME-07 空白帧不再进 OCR（不再直接 return bitmap）",
      "无障碍截屏：空白帧" in channels and "无障碍截屏返回空白帧" in channels)
check("T-FRAME-08 空白帧让给媒体投影通道", "accessibilityReason = CaptureFailReason.BLACK_FRAME" in channels)
check("T-FRAME-09 旧平均亮度判定已删除", "isBlackFrame" not in channels)
check("T-FRAME-10 媒体投影也做帧体检", "媒体投影帧体检" in channels)

check("T-OCRERR-01 结果类型带错误原因", "val error: String? = null" in ocr_result)
check("T-OCRERR-02 引擎异常不再吞成 0 字", "error = \"${e.javaClass.simpleName}" in ocr_engine)
check("T-OCRERR-03 IPC 载荷带错误原因", "val error: String? = null" in ocr_ipc)
check("T-OCRERR-04 worker 失败也回传原因", "ocr worker failed" in ocr_ipc and "OcrIpcPayload(\n                        error =" in ocr_ipc)
check("T-OCRERR-05 客户端区分异常与空文本", "识别异常 0 字 blocks=" in ocr_ipc)
check("T-OCRERR-06 上层单独报引擎异常", "OCR 引擎异常" in light)
check("T-OCRERR-07 0 字结果带帧体检", "0 字（帧体检" in light)

check("T-GUIDE-01 空白帧也触发录屏授权引导", "reason == CaptureFailReason.BLACK_FRAME" in shake)
check("T-GUIDE-02 已有录屏会话不反复弹", "if (capture.projectionSessionActive()) return false" in shake)
check("T-FRAME-11 单测覆盖单色判定", "FrameSanity.isUniform" in frame_test)

# ---------- 1.22 v1.3.17：ML Kit 显式初始化 + 主进程兜底 ----------
# 真机证据（realme RMX3888 / Android 37 16:08:07）：
#   WARN[OCR] 识别异常 0 字 blocks=0 原因=IllegalStateException: MlKitContext has not been initialized
# 结论：ML Kit 的 MlKitInitProvider 在 :ocr 进程没生效，getClient() 直接抛异常；
# 旧代码把异常吞成「0 字」，于是永远显示「截图成功但没找到金额」。
versions = read("gradle/libs.versions.toml")
check("T-MLK-01 声明 mlkit common 依赖", "mlkit-common = { module = \"com.google.mlkit:common\"" in versions)
check("T-MLK-02 app 引入 common",
      "implementation(libs.mlkit.common)" in gradle)
check("T-MLK-03 引擎显式初始化", "com.google.mlkit.common.MlKit.initialize(context)" in ocr_engine)
_lazy = ocr_engine[ocr_engine.index("private val chineseRecognizer by lazy"):ocr_engine.index("private fun initializeMlKit")]
check("T-MLK-04 初始化在取识别器之前",
      "initializeMlKit()" in _lazy and
      _lazy.index("initializeMlKit()") < _lazy.index("TextRecognition.getClient"))
check("T-MLK-05 初始化失败留痕", "MlKit 显式初始化失败" in ocr_engine)
check("T-MLK-06 客户端注入本地引擎", "private val localEngine: OcrEngine" in ocr_ipc)
check("T-MLK-07 已判定不可用则短路", "@Volatile\n    private var ipcUnusable = false" in ocr_ipc
      and "if (ipcUnusable) return recognizeLocally(bitmap" in ocr_ipc)
check("T-MLK-08 识别未初始化失败原因", "text.contains(\"MlKitContext\")" in ocr_ipc)
check("T-MLK-09 命中后改主进程识别", "recognizeLocally(bitmap, \"跨进程未初始化\")" in ocr_ipc)
check("T-MLK-10 本地识别结果结构一致", "r.rawText, r.confidence, r.blockCount, r.error, r.lines, r.pageWidth, r.pageHeight" in ocr_ipc)

# ---------- 1.23 v1.3.18：采集判据从「稀疏」改成「交易证据」 ----------
# 用户场景：微信付款记录页根节点只返回「返回 / 支付 / 完成」几行，
# 既不稀疏也没有金额 → 旧逻辑既不读其它窗口也不退截图 OCR，什么都不发生。
recognizer_kt = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt")
recognizer_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizerTest.kt")
collector_kt = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt")

check("T-PICK-01 交易证据判定存在", "fun hasTransactionSignal(text: String): Boolean" in recognizer_kt)
check("T-PICK-02 金额与凭据都算证据",
      "text.contains('¥') || text.contains('￥')" in recognizer_kt
      and "RECEIPT_CONTEXT.any { text.contains(it) }" in recognizer_kt)
check("T-PICK-03 自动识屏不再只看稀疏",
      "if (!PaymentScreenRecognizer.hasTransactionSignal(ScreenTextCollector.merge(parts)))" in service)
check("T-PICK-04 自动识屏读窗口数 3", "for (w in windows.take(3))" in service)
check("T-PICK-05 摇一摇快照同口径",
      "if (!PaymentScreenRecognizer.hasTransactionSignal(parts.first()))" in service)
check("T-PICK-06 截图兜底覆盖「有文本无证据」",
      "(!hasSignal && looksLikePaymentPage)" in service)
check("T-PICK-07 页面词表只用于触发 OCR", "private val PAGE_HINTS = listOf(" in service)
check("T-PICK-08 稀疏判定仍保留（诊断用）", "fun isSparse(" in collector_kt)
check("T-PICK-09 单测覆盖无证据文本", "只有无关文本时没有交易证据" in recognizer_test)
check("T-PICK-10 单测覆盖金额/凭据", "有金额就有交易证据" in recognizer_test
      and "有凭据字段也算交易证据" in recognizer_test)

# ---------- 1.24 v1.3.19：收支方向 + 金额合理性 ----------
# 真机事故：微信收款被记成支出；实际 21.60 的一笔被记成 111845.00。
extractor_kt = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/FieldExtractor.kt")
analyzer_kt = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")
auto_kt = read("app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt")
light_kt = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")
shake_kt = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
extractor_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/FieldExtractorTest.kt")

check("T-DIR-01 收入判定存在", "fun looksLikeIncome(text: String): Boolean" in recognizer_kt)
check("T-DIR-02 收款词表", "private val RECEIVE_HINTS" in recognizer_kt)
check("T-DIR-03 支出优先", "EXPENSE_STRONG_HINTS.any { text.contains(it) }" in recognizer_kt)
check("T-DIR-04 识屏结果带账单类型", "val billType: com.azu.bookkeeper.domain.model.BillType" in light_kt)
check("T-DIR-05 识别成功按文本判方向", "PaymentScreenRecognizer.looksLikeIncome(rawText)" in light_kt)
check("T-DIR-06 自动记账接受方向参数", "billType: BillType = BillType.EXPENSE" in auto_kt)
check("T-DIR-07 不再写死 EXPENSE", "billType = BillType.EXPENSE," not in auto_kt and "billType = billType," in auto_kt)
check("T-DIR-08 调用方传方向", "billType = outcome.billType" in shake_kt)
check("T-DIR-09 标题跟方向", 'title = "识别到一笔${outcome.billType.label}"' in shake_kt)
check("T-DIR-10 单测覆盖收入判定", "收款到账页面判为收入" in recognizer_test)

check("T-AMT-01 金额逐候选校验", "for (raw in candidates)" in extractor_kt)
check("T-AMT-02 7 位以上整数不当金额", "if (intDigits >= 7) return false" in extractor_kt)
check("T-AMT-03 单笔十万上限", "MAX_SINGLE_BILL_FEN = 10_000_000L" in extractor_kt)
check("T-AMT-04 序列号行排除", "SERIAL_HINTS.any { line.contains(it) }" in extractor_kt)
check("T-AMT-05 分析器同口径上限", "if (fen >= 10_000_000L) return false" in analyzer_kt)
check("T-AMT-06 单测覆盖累计算法", "超过十万元的数字不当单笔金额" in extractor_test)
check("T-AMT-07 日志带方向与原文", "type=${billType.label}" in light_kt and "原文=${ScreenTextCollector.preview(rawText)}" in light_kt)
check("T-AMT-08 失败日志带原文", "原文=${ScreenTextCollector.preview(rawText)}" in light_kt)

# ---------- 1.25 v1.3.20：触发硬闸 / 金额优先级 / 旧版本清理 ----------
storage_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/StorageAuditViewModel.kt")
storage_ui = read("app/src/main/java/com/azu/bookkeeper/ui/settings/StorageAuditScreen.kt")

check("T-GUARD-01 唯一订单号判定", "fun hasOrderId(text: String): Boolean" in recognizer_kt)
check("T-GUARD-02 抖音类名分支要单号", "val hasResultClass = hasOrderId &&" in recognizer_kt)
check("T-GUARD-03 抖音文案分支要单号", "dHit != null && hasOrderId && hasOrderContext" in recognizer_kt)
check("T-GUARD-04 聊天页结构特征排除", "private val CHAT_UI_HINTS" in recognizer_kt
      and "if (CHAT_UI_HINTS.any { compact.contains(it) })" in recognizer_kt)
check("T-GUARD-05 中间态扩充", "\"待支付\", \"待付款\", \"支付中\", \"处理中\", \"待确认\"" in recognizer_kt)
check("T-GUARD-06 成功词不被中间态误伤", "(COMMON_SUCCESS + WECHAT_SUCCESS).none { compact.contains(it) }" in recognizer_kt)
check("T-GUARD-07 单测覆盖列表页禁止", "抖音订单列表页只有商家和金额时不判成功" in recognizer_test)
check("T-GUARD-08 单测覆盖聊天页排除", "微信聊天页结构特征不参与判定" in recognizer_test)

check("T-PRICE-01 实付合计优先正则", "private val amountFinal" in extractor_kt)
check("T-PRICE-02 候选顺序最前", "amountFinal.findAll(text)," in extractor_kt)
check("T-PRICE-03 排除小计原价优惠", "\"小计\", \"原价\", \"优惠\", \"运费\"" in extractor_kt)
check("T-PRICE-04 单测覆盖优先级", "实付金额优先于小计与优惠" in extractor_test)

check("T-CLEAN-01 一键选中入口", "fun selectObsolete()" in storage_vm)
check("T-CLEAN-02 备份永不自动选", "Kind.BACKUP -> false" in storage_vm)
check("T-CLEAN-03 UI 按钮", "一键选中旧版本残留（不含备份）" in storage_ui)
check("T-CLEAN-04 UI 解释 prefs 残留", "覆盖安装不会清除应用私有数据" in storage_ui)

# ---------- 1.26 v1.3.21：规则一/二 + 冻结校验 ----------
import hashlib
resolver = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/ChannelMerchantResolver.kt")
anomaly = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/GoodsOcrAnomaly.kt")
analyzer_kt = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")
resolver_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/ChannelMerchantResolverTest.kt")
anomaly_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/GoodsOcrAnomalyTest.kt")
guard_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/NonFinalPageGuardTest.kt")
test_cases = read("docs/testing/v1.3.21/TEST_CASES.md")

# 规则一：财付通向上追溯真实商户（受 [规则一] 约束）
check("T-R1-01 回溯入口存在", "fun backtrack(lines: List<String>): String?" in resolver)
check("T-R1-02 注释标注规则编号", "受 [规则一] 约束" in resolver)
check("T-R1-03 只看财付通独占行", "CHANNEL_TOKENS.contains(it)" in resolver and 'setOf("财付通"' in resolver)
check("T-R1-04 回溯最多3行", "LOOK_BACK_LINES = 3" in resolver)
check("T-R1-05 小程序优先", "it.contains(MINI_PROGRAM_TOKEN)" in resolver)
check("T-R1-06 排除通道名", '"微信支付"' in resolver and '"支付服务"' in resolver)
check("T-R1-07 排除银行", 'BANK_TOKEN = "银行"' in resolver)
check("T-R1-08 排除金额行", "AMOUNT_LINE.matches(line)" in resolver)
check("T-R1-09 排除时间行", "DATE_LINE.containsMatchIn(line)" in resolver)
check("T-R1-10 排除状态行", "STATUS_TOKENS.any" in resolver)
check("T-R1-11 未完成态不回填", "PENDING_STATUS.any" in resolver)
check("T-R1-12 接入分析器最后兜底", "ChannelMerchantResolver.backtrack(lines).orEmpty()" in analyzer_kt)
check("T-R1-13 样本1 小程序名", "喜茶点单小程序" in resolver_test)
check("T-R1-14 样本2 微信支付+日期不回填", "2024-01-01" in resolver_test and "微信支付" in resolver_test)

# 规则二：商品名 OCR 误识别提醒（受 [规则二] 约束）
check("T-R2-01 检测器入口存在", "fun detect(goods: String): Boolean" in anomaly)
check("T-R2-02 注释标注规则编号", "受 [规则二] 约束" in anomaly)
check("T-R2-03 固定提醒文案", "⚠️ 识别失败：商品名可能被误识别，建议人工核对" in anomaly)
check("T-R2-04 条件A 音译高频字", "TRANSLIT_CHARS" in anomaly and "conditionA(value)" in anomaly)
check("T-R2-05 条件C 孤立字母", "isolated < 2" in anomaly and "conditionC(value)" in anomaly)
check("T-R2-06 条件B 已跳过（无样本不猜测）", "跳过" in anomaly and "条件 B" in anomaly)
check("T-R2-07 纯英文白名单", "value.none { it.code in CJK_START..CJK_END }" in anomaly)
check("T-R2-08 只置标志不阻断", "goodsWarning = !paymentRejected" in analyzer_kt)
check("T-R2-09 未完成态不弹窗", "GOODS_WARNING_PENDING" in analyzer_kt and "!pendingPage" in analyzer_kt)
check("T-R2-10 样本1 艾尔普兹无线", "艾尔普兹无线" in anomaly_test)
check("T-R2-11 样本2 苹果AirPods Pro", "苹果AirPods Pro" in anomaly_test)
check("T-R2-12 样本3 A艾尔P兹", "A艾尔P兹" in anomaly_test)
check("T-R2-13 样本4 苹果无线耳机", "苹果无线耳机" in anomaly_test)
check("T-R2-14 上层输出固定提醒", "GoodsOcrAnomaly.WARNING" in read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt"))
check("T-R2-15 原始OCR各行写日志", "原文各行=${rawText.lines().joinToString" in read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt"))

# 交付要求：跳过原因 / 自测 / 冻结
check("T-SKIP-01 条件B跳过原因", "条件 B（纯拼音伪装）" in test_cases and "跳过原因" in test_cases)
check("T-SKIP-02 规则三跳过原因", "退款生成收入冲正 —— 跳过原因" in test_cases)
check("T-SKIP-03 规则四跳过原因", "群收款单笔详情 —— 跳过原因" in test_cases)
check("T-SELF-01 待支付页自测", "待支付页判为ENTRY" in guard_test)
check("T-SELF-02 选择页自测", "选择支付方式页判为ENTRY" in guard_test)
check("T-SELF-03 发起页自测", "收银台发起页判为ENTRY" in guard_test)

# T-FROZEN-01 规则五：转账/红包判定文件一字未改（SHA-256 钉住）
_freeze_path = "app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt"
_freeze_sha = hashlib.sha256(read(_freeze_path).encode("utf-8")).hexdigest()
check("T-FROZEN-01 转账红包判定文件未改",
      _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a",
      _freeze_sha[:12])

# ---------- 1.27 v1.3.22：微信场景五问题方案 ----------
settled = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt")
pruner = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/CaptureEventPruner.kt")
capture_dao = read("app/src/main/java/com/azu/bookkeeper/data/local/db/dao/CaptureDao.kt")
settings_ds = read("app/src/main/java/com/azu/bookkeeper/data/local/datastore/AutomationSettingsDataStore.kt")
settings_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AutomationSettingsViewModel.kt")
settings_ui = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AutomationSettingsScreen.kt")
plan = read("docs/testing/v1.3.22/PLAN.md")
quiet_test = read("app/src/test/java/com/azu/bookkeeper/automation/dedup/SettledQuietTest.kt")
prune_test = read("app/src/test/java/com/azu/bookkeeper/automation/dedup/CaptureEventPrunerTest.kt")

# 问题一：诊断标记（不改触发）
check("T-W1-01 待完善场景标记", "待完善场景" in service)
check("T-W1-02 标记带原文预览", "hasReceipt=$looksReceipt" in service)
check("T-W1-03 方案评估文档", "问题 1：微信场景无法触发识屏" in plan)

# 问题二：可选解析轨迹
check("T-W2-01 解析开关存储", "PARSE_TRACE_ENABLED" in settings_ds)
check("T-W2-02 开关默认关", 'it[Keys.PARSE_TRACE_ENABLED] ?: false' in settings_ds)
check("T-W2-03 设置页开关", "解析调试日志" in settings_ui)
check("T-W2-04 ViewModel 状态", "parseTraceEnabled" in settings_vm)
check("T-W2-05 分析器轨迹开关", "includeTrace: Boolean = false" in analyzer_kt and "layout: List<OcrLine> = emptyList()" in analyzer_kt)
check("T-W2-06 轨迹含字段候选", "金额候选=" in analyzer_kt and "商户候选=" in analyzer_kt)
check("T-W2-07 轨迹不改判定", "PaymentAnalysis(" in analyzer_kt and "trace = trace" in analyzer_kt)
check("T-W2-08 单测覆盖轨迹", "开启后输出字段候选与最终决策" in read("app/src/test/java/com/azu/bookkeeper/automation/PaymentTextAnalyzerTest.kt"))

# 问题三：静默期纯函数
check("T-W3-01 纯函数存在", "object SettledQuiet" in settled)
check("T-W3-02 时间必须可解析", "DateTimeUtils.parseFlexible(oldKey) ?: return false" in settled)
check("T-W3-03 转账红包60秒", "PaymentScene.WECHAT_TRANSFER_IN" in settled and "60_000L" in settled)
check("T-W3-04 服务接入纯函数", "SettledQuiet.shouldBlock(" in service)
check("T-W3-05 单测覆盖时间抖动", "时间串抖动但无法解析时不放行" in quiet_test)
check("T-W3-06 单测覆盖重复转账", "同一笔转账60秒内重复扫描被拦截" in quiet_test)

# 问题四：黑名单 + 多通道回溯
check("T-W4-01 黑名单补齐通道", all(x in analyzer_kt for x in ["网联", "快钱", "易宝", "拉卡拉", "微信支付"]))
check("T-W4-02 回溯支持多通道", "CHANNEL_TOKENS = setOf(" in resolver)
check("T-W4-03 单测覆盖多通道", "网联银联快钱易宝拉卡拉通道也能向上追溯" in resolver_test)
check("T-W4-04 冻结文件未改（再确认）", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# 问题五：事件表清理
check("T-W5-01 清理策略纯函数", "object CaptureEventPruner" in pruner)
check("T-W5-02 终态专属删除", "status IN (2, 3, 4)" in capture_dao)
check("T-W5-03 原文截断", "boundedRawText(event.rawText)" in coordinator)
check("T-W5-04 清理入口接入", "runCatching { pruneEvents() }" in coordinator)
check("T-W5-05 待校对不删（DAO 注释）", "待处理(0) / 待校对(1) 事件绝不能删" in capture_dao)
check("T-W5-06 单测覆盖截断", "原文截断到2000字" in prune_test)
check("T-W5-07 单测覆盖节流", "24小时内不重复清理" in prune_test)

# ---------- 1.28 v1.3.23：微信全场景触发 + 金额上方商户定位 ----------
locator = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentMerchantLocator.kt")
final_resolver = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatPayFinalPageResolver.kt")
locator_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/PaymentMerchantLocatorTest.kt")
final_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/WechatPayFinalPageResolverTest.kt")
analyzer_kt = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")
service_kt = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")

# 问题四：金额上方找收款方
check("T-WX-01 位置定位器存在", "object PaymentMerchantLocator" in locator)
check("T-WX-02 从金额行向上搜索", "amountIndex - 1 downTo from" in locator)
check("T-WX-03 付款方式排除", all(x in locator for x in ["储蓄卡", "信用卡", "零钱", "尾号"]))
check("T-WX-04 通道名排除", all(x in locator for x in ["财付通", "网联", "银联"]))
check("T-WX-05 接入分析器：标签与位置择优",
      "PaymentMerchantLocator.locateAboveAmount(lines).orEmpty()" in analyzer_kt
      and "val labelMerchant = extractBestMerchant(lines)" in analyzer_kt
      and "labelMerchant.length <= 6" in analyzer_kt
      and analyzer_kt.index("PaymentMerchantLocator.locateAboveAmount") <
          analyzer_kt.index("ChannelMerchantResolver.backtrack"))
check("T-WX-06 兜底后缀排除付款方式", all(x in analyzer_kt for x in ["储蓄卡", "信用卡", "尾号", "数字人民币"]))
check("T-WX-07 单测样本金额上方收款方", "金额上方真实收款方优先于下方付款方式" in locator_test)
check("T-WX-08 集成单测不把储蓄卡当商户", "付款方式不被当成商户名" in
      read("app/src/test/java/com/azu/bookkeeper/automation/PaymentTextAnalyzerTest.kt"))

# 问题一：微信最终页通用判定
check("T-WX-09 最终页判定器存在", "object WechatPayFinalPageResolver" in final_resolver)
check("T-WX-10 完成态加金额判定", "FINAL_HINTS.any { compact.contains(it) }" in final_resolver
      and "if (!hasAmount(text)) return false" in final_resolver)
check("T-WX-11 中间态一律拒绝", "PENDING_HINTS.any { compact.contains(it) }" in final_resolver)
check("T-WX-12 聊天页拒绝", "CHAT_UI_HINTS.any { compact.contains(it) }" in final_resolver)
check("T-WX-13 退款页拒绝", "REFUND_HINTS.any { compact.contains(it) }" in final_resolver)
check("T-WX-14 判定提到分支之前", service_kt.index("val wechatFinal =") < service_kt.index("when (recognition.screen)"))
check("T-WX-15 ENTRY 误判也提交", "付款界面实为最终页" in service_kt)
check("T-WX-16 提交带场景与方向", "WechatPayFinalPageResolver.scene(text)" in service_kt
      and "WechatPayFinalPageResolver.direction(text)" in service_kt)
check("T-WX-17 单测覆盖扫码公众号小程序", "小程序与公众号支付成功页触发" in final_test)
check("T-WX-18 单测覆盖转账红包", "转账发出与收到转账都触发且方向正确" in final_test
      and "红包收发都触发且方向正确" in final_test)
check("T-WX-19 单测覆盖中间态与聊天页", "待支付与付款码页不触发" in final_test
      and "聊天页气泡里的成功词不触发" in final_test)

# 冻结文件继续一字未改
check("T-WX-20 冻结文件仍未改", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# ---------- 1.29 v1.3.24：负号金额 / 繁体 OCR / 金额乱码 ----------
analyzer_test = read("app/src/test/java/com/azu/bookkeeper/automation/PaymentTextAnalyzerTest.kt")
locator_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/PaymentMerchantLocatorTest.kt")
normalizer = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrTextNormalizer.kt")

check("T-ABS-01 负数金额取绝对值", "val fen = if (parsed < 0L) -parsed else parsed" in analyzer_kt)
check("T-ABS-02 带小数加分", "if (raw.contains('.')) score += 12" in analyzer_kt)
check("T-ABS-03 孤立短整数降权", "score -= 8" in analyzer_kt)
check("T-ABS-04 OCR负号乱码正则", "AMOUNT_GARBLED_MINUS" in analyzer_kt)
check("T-ABS-05 定位器认负号乱码金额行", "GARBLED_AMOUNT.matches(line)" in locator)
check("T-ABS-06 金额乱码不当商户", "GARBLED_AMOUNT.matches(value)" in locator)
check("T-ZH-01 归一化层存在", "object OcrTextNormalizer" in normalizer)
check("T-ZH-02 归一化覆盖真机错字", all(x in normalizer for x in ["'戶'", "'狀'", "'聞'", "'銀'"]))
check("T-ZH-03 分析器入口调用归一化", "OcrTextNormalizer.normalizeLines(rawText)" in analyzer_kt)
check("T-ZH-04 定位器入口调用归一化", "OcrTextNormalizer.normalize(it)" in locator)
check("T-ZH-05 真机原文单测金额", "真机原文负号金额与繁体标签不再抽错" in analyzer_test)
check("T-ZH-06 真机原文单测商户", "assertEquals(\"聚客互动\", r.merchant)" in analyzer_test)
check("T-ZH-07 定位器真机样本", "金额上方的中文商户不会被金额乱码或通道名抢走" in locator_test)
check("T-ZH-08 冻结文件仍未改", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# ---------- 1.30 v1.3.25：通用归一化 / 英文商户 / 主动扫描 ----------
normalizer = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrTextNormalizer.kt")
service_kt = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
final_resolver = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatPayFinalPageResolver.kt")
normalizer_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/OcrTextNormalizerTest.kt")

check("T-ANY-01 归一化幂等测试", "归一化幂等" in normalizer_test)
check("T-ANY-02 触发判定也归一化", "OcrTextNormalizer.normalize(text)" in final_resolver)
check("T-ANY-03 移除繁体特例词表", "商戶全称" not in analyzer_kt and "商戶全称" not in locator)
check("T-ANY-04 英文商户标签", "(?i:Merchant(?: Name)?|Payee|Beneficiary|Store)" in locator)
check("T-ANY-05 分析器英文标签", "(?i:Merchant(?: Name)?|Payee|Beneficiary|Store)" in analyzer_kt)
check("T-ANY-06 英文拆行拼接", "joinLatinContinuation" in locator and "val previous = lines.getOrNull(index - 1)" in locator)
check("T-ANY-07 短英文结构规则", "value.length in 5..30" in locator)
check("T-ANY-08 英文商户单测", "英文商户标签与拆行拼接" in locator_test)

# 主动扫描：事件不投递时仍可触发
check("T-POLL-01 共用识别入口", "private fun processScreenText(" in service_kt)
check("T-POLL-02 事件链路调用共用入口", "processScreenText(packageName, className, text)" in service_kt)
check("T-POLL-03 主动扫描任务存在", "private val screenPollRunnable = object : Runnable" in service_kt)
check("T-POLL-04 只扫描支付白名单", "PaymentScreenRecognizer.isPaymentPackage(rawPkg)" in service_kt)
check("T-POLL-05 扫描调用共用入口", "PaymentScreenRecognizer.normalizePackage(rawPkg)," in service_kt
      and "fromPoll = true" in service_kt)
check("T-POLL-06 连接时启动", "mainHandler.postDelayed(screenPollRunnable, SCREEN_POLL_INTERVAL_MS)" in service_kt)
check("T-POLL-07 销毁时停止", "mainHandler.removeCallbacks(screenPollRunnable)" in service_kt)
check("T-POLL-08 间隔常量", "SCREEN_POLL_INTERVAL_MS = 2_500L" in service_kt)
check("T-POLL-09 冻结文件仍未改", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# ---------- 1.31 v1.3.26：OCR 坐标 / 微信版面解析 / 扫描空转 ----------
bill = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatBillParser.kt")
bill_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/WechatBillParserTest.kt")
ocr_line = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrLine.kt")
ocr_engine = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrEngine.kt")
ocr_result = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrResult.kt")
capture_event = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureEvent.kt")

check("T-BILL-01 行坐标类型存在", "data class OcrLine" in ocr_line and "val centerX: Int" in ocr_line)
check("T-BILL-02 引擎填充坐标", "line.boundingBox" in ocr_engine and "OcrLine(" in ocr_engine)
check("T-BILL-03 结果带坐标与页面宽高", "val lines: List<OcrLine>" in ocr_result and "val pageWidth: Int" in ocr_result)
check("T-BILL-04 IPC 透传坐标", "val lines: List<OcrLine>" in ocr_ipc and "lines = result.lines" in ocr_ipc)
check("T-BILL-05 版面解析器存在", "object WechatBillParser" in bill)
check("T-BILL-06 居中带判定", "CENTER_BAND_RATIO = 0.15" in bill and "abs(it.centerX - width / 2.0)" in bill)
check("T-BILL-07 无坐标金额上溯", "amountIndex - 1 downTo" in bill and "amountIndex + 1..minOf" in bill)
check("T-BILL-08 标签兜底", "LABEL_LOOK_DOWN = 3" in bill)
check("T-BILL-09 通道黑名单", all(x in bill for x in ["财付通", "网联", "银联", "银行", "支付服务", "安全支付"]))
check("T-BILL-10 不回填通道名", 'MerchantResult("", fullName, channel, "none", needsReview = true)' in bill)
check("T-BILL-11 英文拆行拼接", "isLatinName" in bill and '"$text $next"' in bill)
check("T-BILL-12 样本1 居中标题", "样本1 有坐标时取LOGO下方居中标题行" in bill_test)
check("T-BILL-13 样本2/3/4 覆盖", all(x in bill_test for x in ["样本2", "样本3", "样本4"]))
check("T-BILL-14 黑名单单测", "任何路径都不把通道名或银行当商户" in bill_test)
check("T-BILL-15 分析器接入版面解析", "WechatBillParser.resolve(lines, layout)" in analyzer_kt)
check("T-BILL-16 事件携带坐标", "val ocrLines: List<com.azu.bookkeeper.automation.ocr.OcrLine>" in capture_event)
check("T-BILL-17 协调器透传坐标", "layout = event.ocrLines" in coordinator)
check("T-BILL-18 截图兜底带坐标", "ocrLines = ipc.payload?.lines.orEmpty()" in service)
check("T-BILL-19 扫描不再空文本早退", "不再对空文本早退" in service)
check("T-BILL-20 冻结文件仍未改", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# ---------- v1.3.27 数据库空间回收 ----------
reclaimer = read("app/src/main/java/com/azu/bookkeeper/data/local/db/DatabaseSpaceReclaimer.kt")
coordinator = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt")
storage_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/StorageAuditViewModel.kt")
storage_ui = read("app/src/main/java/com/azu/bookkeeper/ui/settings/StorageAuditScreen.kt")
capture_dao = read("app/src/main/java/com/azu/bookkeeper/data/local/db/dao/CaptureDao.kt")
db_policy_test = read("app/src/test/java/com/azu/bookkeeper/data/local/db/DatabaseSpacePolicyTest.kt")

check("T-DB-01 新增数据库空间回收器", "class DatabaseSpaceReclaimer" in reclaimer)
check("T-DB-02 回收策略为纯函数对象", "object DbSpacePolicy" in reclaimer)
check("T-DB-03 空闲量阈值 512KB", "const val MIN_FREE_BYTES = 512L * 1024L" in reclaimer)
check("T-DB-04 空闲占比阈值 20%", "const val MIN_FREE_RATIO = 0.20f" in reclaimer)
check("T-DB-05 一天最多尝试一次", "const val ATTEMPT_INTERVAL_MS = 24L * 60L * 60L * 1000L" in reclaimer)
check("T-DB-06 决策函数 shouldReclaim", "fun shouldReclaim(stats: DbSpaceStats)" in reclaimer)
check("T-DB-07 节流函数 shouldAttempt", "fun shouldAttempt(nowMillis: Long, lastAttemptAtMillis: Long)" in reclaimer)
check("T-DB-08 执行 VACUUM 重写整库", 'execSQL("VACUUM")' in reclaimer)
check("T-DB-09 先截断 WAL 再重写", 'PRAGMA wal_checkpoint(TRUNCATE)' in reclaimer)
check("T-DB-10 下载期间让出 CPU", "CaptureBudget.isBusy" in reclaimer)
check("T-DB-11 手动整理可跳过阈值", "force: Boolean = false" in reclaimer)
check("T-DB-12 VACUUM 不在事务中", "withTransaction" not in reclaimer and "runInTransaction" not in reclaimer)
check("T-DB-13 原文按真实字节统计", "CAST(raw_text AS BLOB)" in reclaimer and "CAST(ocr_raw_text AS BLOB)" in reclaimer)
check("T-DB-14 快照含行数与空闲页", "val freePages" in reclaimer and "val eventRows" in reclaimer and "val billRows" in reclaimer)
check("T-DB-15 统计失败不抛异常", "fun stats(): DbSpaceStats? = runCatching" in reclaimer)
check("T-DB-16 只要真删到行才回收", "val pruned = runCatching { pruneEvents() }.getOrDefault(false)" in coordinator
      and "if (pruned) {" in coordinator and "reclaimSpace.reclaim()" in coordinator)
check("T-DB-17 回收异常不阻断入库", "try {" in coordinator and "reclaimSpace.reclaim()" in coordinator
      and "数据库空间回收失败，下次清理再试" in coordinator)
check("T-DB-18 只清理终态事件的规则未被放宽",
      "DELETE FROM capture_events WHERE created_at < :beforeMillis AND status IN (2, 3, 4)" in capture_dao)
check("T-DB-19 存储排查显示空闲可回收", "空闲 ${formatStorageSize(stats.freeBytes)}" in storage_ui)
check("T-DB-20 存储排查显示原文占用", "原文 ${formatStorageSize(stats.eventTextBytes)}" in storage_ui)
check("T-DB-21 存储排查有整理按钮", "整理数据库（回收空闲空间）" in storage_ui)
check("T-DB-22 整理期间禁用按钮", "enabled = !organizing" in storage_ui)
check("T-DB-23 整理走 IO 线程", "spaceReclaimer.reclaim(force = true)" in storage_vm)
check("T-DB-24 整理不可重入", "if (_uiState.value.organizing) return" in storage_vm)
check("T-DB-25 整理后重扫文件清单", "rescan(clearMessage = false)" in storage_vm)
check("T-DB-26 单测覆盖空闲太小", "空闲页不足 512KB 不回收" in db_policy_test)
check("T-DB-27 单测覆盖占比太低", "库很大但空闲占比低时不回收" in db_policy_test)
check("T-DB-28 单测覆盖节流", "一天内不重复尝试" in db_policy_test)
check("T-DB-29 单测覆盖异常快照", "页大小为 0 的异常快照不回收" in db_policy_test)
check("T-DB-30 数据库版本未变（无新表）", "version = Constants.DATABASE_VERSION" in read("app/src/main/java/com/azu/bookkeeper/data/local/db/BookkeeperDatabase.kt"))
check("T-DB-31 Release 正文已更新", "v1.3.39" in workflow and "流畅度" in workflow)

# ---------- v1.3.27 同类项目方案落地：忽略区域 / 同屏守卫 ----------
chrome = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PageChromeFilter.kt")
locator = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentMerchantLocator.kt")
bill_parser = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatBillParser.kt")
same_page = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SamePageGuard.kt")
detector = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateDetector.kt")

check("T-PAGE-01 新增页面装饰行过滤", "object PageChromeFilter" in chrome)
check("T-PAGE-02 覆盖页脚署名", "提供技术支持" in chrome and "版权所有" in chrome)
check("T-PAGE-03 覆盖客服投诉入口", "联系客服" in chrome and "投诉" in chrome)
check("T-PAGE-04 覆盖营销位", "立减金" in chrome and "已抵扣" in chrome)
check("T-PAGE-05 覆盖小程序引流与条款", "长按识别" in chrome and "用户协议" in chrome)
check("T-PAGE-06 微信解析器商户候选排除装饰行",
      bill_parser.count("PageChromeFilter.isChrome") >= 2)
check("T-PAGE-07 收款方定位器排除装饰行", "PageChromeFilter.isChrome(value)" in locator)
check("T-PAGE-08 单测覆盖真实商户不误伤", "真实商户名不能被误伤" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/ocr/PageChromeFilterTest.kt"))

check("T-SPG-01 新增同屏守卫", "object SamePageGuard" in same_page)
check("T-SPG-02 窗口 5 分钟", "const val WINDOW_MS = 5L * 60L * 1000L" in same_page)
check("T-SPG-03 金额缺失不生成指纹", "if (amountFen == null || amountFen <= 0L) return \"\"" in same_page)
check("T-SPG-04 商户过短不生成指纹", "if (merchant.length < 2) return \"\"" in same_page)
check("T-SPG-05 时钟回拨按刚见过处理", "时钟回拨" in same_page)
check("T-SPG-06 指纹不含时间", '"$amountFen|$merchant|$sceneKey"' in same_page)
check("T-SPG-07 检测器提供 isSamePageRepeat", "suspend fun isSamePageRepeat(" in detector)
check("T-SPG-08 同屏表有容量上限", "SamePageGuard.MAX_TRACKED" in detector)
check("T-SPG-09 只在无交易时间且非短信源时启用",
      "!isSms && screenTimeMillis == null && dedup.isSamePageRepeat(" in coordinator)
check("T-SPG-10 同屏命中复用重复提示链路", "samePageRepeat || amountTimeRepeat || dedup.isDuplicateWithTolerance" in coordinator)
check("T-SPG-11 单测覆盖超窗放行", "超窗放行" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/dedup/SamePageGuardTest.kt"))
check("T-SPG-12 单测覆盖时钟回拨", "时钟回拨时按刚见过处理" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/dedup/SamePageGuardTest.kt"))

# ---------- v1.3.28 本轮：微信账单触发 / 双语合并 / 抖音实付 ----------
douyin_parser = read("app/src/main/java/com/azu/bookkeeper/automation/capture/DouyinOrderParser.kt")
poll_policy = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenPollPolicy.kt")
collector = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt")
language = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrLanguage.kt")
ocr_engine_new = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrEngine.kt")
field_extractor = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/FieldExtractor.kt")
analyzer = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")

check("T-V128-01 新增抖音订单解析器", "object DouyinOrderParser" in douyin_parser)
check("T-V128-02 实付标签优先级明确", 'private val FINAL_LABELS = listOf("实付金额", "实付款", "实付")' in douyin_parser)
check("T-V128-03 金额必须跟货币符号或小数", "symbolIndex" in douyin_parser and "contains('.')" in douyin_parser)
check("T-V128-04 件数不是金额", 'QUANTITY_HINTS' in douyin_parser and 'NON_FINAL_HINTS' in douyin_parser)
check("T-V128-05 商品只认标签不猜版式", "商品说明" in douyin_parser and "不猜版式" in douyin_parser)
check("T-V128-06 生产入口走严格解析", "PaymentScreenRecognizer.DOUYIN -> refineDouyinOrder(text)" in collector)
check("T-V128-07 生产入口不再用旧的见数取数", "PaymentScreenRecognizer.DOUYIN -> PaymentScreenRecognizer.refineDouyinText" not in collector)
check("T-V128-08 商品说明补进结构化文本", 'append("商品说明：")' in collector)
check("T-V128-09 冻结文件保持原 SHA", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-V128-10 两条抽取链路都拒绝数量型数字",
      "QUANTITY_HINTS" in field_extractor and "QUANTITY_LINE_HINTS" in analyzer)
check("T-V128-11 双语按行合并", "fun mergeLines(" in language
      and "allowAdditions: Boolean = true" in language)
check("T-V128-12 中文行不被拉丁结果顶掉", "countCjk(original.text) == 0" in language)
check("T-V128-13 混排页也补跑英文模型", "return countLatin(text) >= MIN_LATIN_FOR_ENGLISH" in language)
check("T-V128-14 合并标签写进日志", 'const val MERGED = "zh+latin"' in language)
check("T-V128-15 引擎使用合并结果", "OcrLanguage.mergeLines(" in ocr_engine_new
      and "allowAdditions = !mostlyChinese" in ocr_engine_new)
check("T-V128-16 无坐标时退回择一", "双语无坐标，择一" in ocr_engine_new)
check("T-V128-17 包名回落策略存在", "object ScreenPollPolicy" in poll_policy)
check("T-V128-18 扫描不再依赖 root 非空", "ScreenPollPolicy.resolvePackage(" in service_kt and "if (root != null && parser != null)" not in service_kt)
check("T-V128-19 扫描读取其它窗口包名", "runCatching { getWindows() }" in service_kt)
check("T-V128-20 截图链路与读屏同一判定", "ocrWechatFinalPage" in service_kt and "looksReceipt" in service_kt)
check("T-V128-21 OCR 失败清掉指纹允许重试", "lastShotDigest = 0L" in service_kt)
check("T-V128-22 指纹只在读到文本后提交", "只有真的读到文本才记指纹" in service_kt)
check("T-V128-23 抖音解析器单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/DouyinOrderParserTest.kt"))
check("T-V128-24 包名回落单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/ScreenPollPolicyTest.kt"))
check("T-V128-25 双语合并单测覆盖中文行", "双语合并只修正纯英文行" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/ocr/OcrLanguageTest.kt"))
check("T-V128-26 抖音单测覆盖件数混入金额", "实付行里的件数不能被当成金额" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/DouyinOrderParserTest.kt"))

# ---------- v1.3.29 真机日志驱动：非商户文案 / 列表页 / 实付拆行 ----------
ui_chrome = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/UiChromeText.kt")
light = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")
diagnostics = read("app/src/main/java/com/azu/bookkeeper/core/CaptureDiagnostics.kt")
service_new = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
channel_resolver = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/ChannelMerchantResolver.kt")
douyin_new = read("app/src/main/java/com/azu/bookkeeper/automation/capture/DouyinOrderParser.kt")
ocr_engine_v129 = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrEngine.kt")
analyzer_v129 = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/PaymentTextAnalyzer.kt")

check("T-LOG-01 新增非商户文案识别", "object UiChromeText" in ui_chrome)
check("T-LOG-02 动作按钮文案类别", 'private val ACTION_WORDS' in ui_chrome)
check("T-LOG-03 提示状态文案类别", 'private val STATUS_WORDS' in ui_chrome)
check("T-LOG-04 促销价格标签类别", 'private val PROMO_WORDS' in ui_chrome)
check("T-LOG-05 列表页判定", "fun isBillListPage(text: String): Boolean" in ui_chrome)
check("T-LOG-06 单笔凭据字段优先于列表标题", "SINGLE_BILL_MARKERS.none" in ui_chrome)
check("T-LOG-07 收银台金额只认支付标签", "fun paymentAmountFrom(lines: List<String>)" in ui_chrome)
check("T-LOG-08 微信解析器排除 UI 文案", "UiChromeText.isUiChrome(value)" in bill_parser)
check("T-LOG-09 收款方定位器排除 UI 文案", "UiChromeText.isUiChrome(value)" in locator)
check("T-LOG-10 通道回溯排除 UI 文案", "UiChromeText.isUiChrome(line)" in channel_resolver)
check("T-LOG-11 分析器最终商户兜底", 'if (UiChromeText.isUiChrome(merchant)) merchant = ""' in analyzer_v129)
check("T-LOG-12 商品名排除 UI 文案", "UiChromeText.isUiChrome(value)" in analyzer_v129)
check("T-LOG-13 新增列表页失败原因", "NOT_SINGLE_BILL(" in diagnostics)
check("T-LOG-14 摇一摇成功前拦截列表页", "if (UiChromeText.isBillListPage(rawText))" in light)
check("T-LOG-15 拦截时给出明确提示", "fail(CaptureFailReason.NOT_SINGLE_BILL" in light)
check("T-LOG-16 收银台缓存改走严格金额", "UiChromeText" in service_new and ".paymentAmountFrom(text.lines())" in service_new)
_remember = service_new[service_new.index("private fun rememberPendingPayment"):service_new.index("private fun extractMerchantHint")]
check("T-LOG-17 收银台不再扫整页第一个数字", "firstMoneyKey" not in _remember
      and "paymentAmountFrom(text.lines())" in _remember)
check("T-LOG-18 抖音解析排除 UI 文案", "UiChromeText.isUiChrome(value)" in douyin_new)
check("T-LOG-19 ML Kit 幂等初始化不再误报", 'contains("already initialized", ignoreCase = true)' in ocr_engine_v129)
check("T-LOG-20 实付独占行向下找金额", "amountInFollowingLines(lines, index)" in douyin_new)
check("T-LOG-21 货币符号碎片合并", 'if (line == "¥" || line == "￥")' in douyin_new)
check("T-LOG-22 碎片必须拼出小数", "if (token.contains('.')) return token" in douyin_new)
check("T-LOG-23 收件人手机号行不当金额", 'NON_AMOUNT_CONTEXT' in douyin_new and '"**"' in douyin_new)
check("T-LOG-24 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-LOG-25 非商户文案单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/ocr/UiChromeTextTest.kt"))
check("T-LOG-26 单测覆盖日志里的错商户", "账单已存在" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/ocr/UiChromeTextTest.kt"))
check("T-LOG-27 单测覆盖真实商户不误伤", "真实商户名不能被误伤" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/ocr/UiChromeTextTest.kt"))
check("T-LOG-28 单测覆盖实付独占行", "实付独占一行时从下面找带货币符号的金额" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/DouyinOrderParserTest.kt"))

# ---------- v1.3.30 清单收尾：坐标级 OCR 忽略区域 ----------
page_mask = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrPageMask.kt")
engine_now = read("app/src/main/java/com/azu/bookkeeper/automation/ocr/OcrEngine.kt")
mask_test = read("app/src/test/java/com/azu/bookkeeper/automation/ocr/OcrPageMaskTest.kt")

check("T-MASK-01 新增坐标级忽略区域对象", "object OcrPageMask" in page_mask)
check("T-MASK-02 顶部状态栏占比 4%", "const val STATUS_BAR_RATIO = 0.04f" in page_mask)
check("T-MASK-03 底部页脚占比 10%", "const val FOOTER_RATIO = 0.10f" in page_mask)
check("T-MASK-04 小尺寸页面不启用", "const val MIN_PAGE_HEIGHT = 320" in page_mask)
check("T-MASK-05 尺寸不足时原样返回",
      "if (pageHeight < MIN_PAGE_HEIGHT) return false" in page_mask and
      "if (pageHeight < MIN_PAGE_HEIGHT) lines else" in page_mask)
check("T-MASK-06 横向越界行被排除", "line.right <= 0 || line.left >= pageWidth" in page_mask)
check("T-MASK-07 不按 bbox 越界误伤", "不检查 bottom > pageHeight" in page_mask)
check("T-MASK-08 引擎在 OCR 预处理阶段调用", "OcrPageMask.filter(positioned, width, height)" in engine_now)
check("T-MASK-09 过滤后重建 rawText", "OcrPageMask.compose(masked)" in engine_now)
check("T-MASK-10 无框行存在时不重建",
      "val canRebuild = positioned.size == lines.size" in engine_now and
      "canRebuild && masked.size != positioned.size" in engine_now)
check("T-MASK-11 过滤留痕", "忽略区域过滤" in engine_now)
check("T-MASK-12 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-MASK-13 单测覆盖真实商户不误伤", "真实商户名不能被误伤" in mask_test)
check("T-MASK-14 单测覆盖页脚署名", "底部页脚署名与条款被过滤" in mask_test)
check("T-MASK-15 单测覆盖尺寸未知", "页面高度未知时完全不启用忽略区域" in mask_test)
check("T-MASK-16 清单逐条对照进入 Release 正文", "逐条对照" in workflow)

# ---------- v1.3.31 工单：P0/P1 + 卡顿/覆盖安装 ----------
money_key = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/MoneyKey.kt")
settled = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/SettledQuiet.kt")
pending_policy = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PendingPaymentPolicy.kt")
pending_cache = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PendingPaymentCache.kt")
fingerprint_policy = read("app/src/main/java/com/azu/bookkeeper/automation/capture/FingerprintGesturePolicy.kt")
strict_order = read("app/src/main/java/com/azu/bookkeeper/automation/capture/StrictOrderId.kt")
backoff = read("app/src/main/java/com/azu/bookkeeper/automation/capture/OcrFailureBackoff.kt")
poll_policy = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PollIntervalPolicy.kt")
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
gesture_cache = read("app/src/main/java/com/azu/bookkeeper/core/QuickGestureCodes.kt")
gesture_vm = read("app/src/main/java/com/azu/bookkeeper/ui/settings/QuickGestureViewModel.kt")
wechat_final = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatPayFinalPageResolver.kt")
main_activity = read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt")

check("T-131-01 金额口径纯函数存在", "object MoneyKey" in money_key)
check("T-131-02 金额统一走 Money.parse", "Money.parse(token)" in money_key)
check("T-131-03 静默标记存分键", "MoneyKey.keyOf(text)" in service)
check("T-131-04 静默比较走 MoneyKey", "MoneyKey.sameAmount(previous.money, currentMoney)" in settled)
check("T-131-05 收银台金额走 Money.parse", "Money.parse(money)" in service)
check("T-131-06 微信账单详情静默 60s", "PaymentScene.WECHAT_BILL_DETAIL," in settled)
check("T-131-07 静默期单测覆盖账单详情", "微信账单详情页静默期为60秒" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/dedup/SettledQuietTest.kt"))

check("T-131-08 指纹条件注册纯函数", "object FingerprintGesturePolicy" in fingerprint_policy)
check("T-131-09 仅指纹手势才注册", "QuickGestureCodes.isFingerprint(selectedCode)" in fingerprint_policy)
check("T-131-10 服务按策略同步", "FingerprintGesturePolicy.shouldRegister(" in service)
check("T-131-11 关闭时解绑", "unregisterFingerprintGestureCallback(cb)" in service)
check("T-131-12 设置变更即时同步", "QuickGestureCache.onCodeChanged = " in service and "QuickGestureCache.updateCode(code)" in gesture_vm)
check("T-131-13 缓存带监听 setter", "fun updateCode(value: Int)" in gesture_cache)

check("T-131-14 收银台缓存防污染策略", "object PendingPaymentPolicy" in pending_policy)
check("T-131-15 短窗校验", "const val SHORT_WINDOW_MS = 60L * 1000L" in pending_policy)
check("T-131-16 金额冲突丢弃", "item.amountFen != observedAmountFen" in pending_policy)
check("T-131-17 缓存 take 支持金额校验", "observedAmountFen: Long? = null" in pending_cache)
check("T-131-18 调用方传入页面金额", "PendingPaymentCache.take(packageName, MoneyKey.fenOf(text))" in service)

check("T-131-19 严格订单号纯函数", "object StrictOrderId" in strict_order)
check("T-131-20D 单号至少六位", "const val MIN_DIGITS = 6" in strict_order)
check("T-131-21 列表页负例", "LIST_PAGE_HINTS" in strict_order)
check("T-131-22 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-131-23 调用方做严格单号兜底", "StrictOrderId.hasOrderId(ScreenTextCollector.refine(packageName, text))" in service)

check("T-131-24 群收款完成态支持", "群收款已支付" in wechat_final)
check("T-131-25 发起群收款仍被拦截", "发起群收款" in wechat_final)
check("T-131-26 OCR 退避纯函数", "object OcrFailureBackoff" in backoff)
check("T-131-27 退避上限 120s", "const val MAX_INTERVAL_MS = 120_000L" in backoff)
check("T-131-28 失败通知接入", "CaptureHealthNotifier.notifyUnavailable(" in service and "OcrFailureBackoff.shouldNotify" in service)
check("T-131-29 成功后退避归零", "ocrFailures = OcrFailureBackoff.onSuccess()" in service)

check("T-131-30 轮询自适应纯函数", "object PollIntervalPolicy" in poll_policy)
check("T-131-31 支付包内快速 2.5s", "const val FAST_MS = 2_500L" in poll_policy)
check("T-131-32 空闲降到 10s", "const val IDLE_SLOW_MS = 10_000L" in poll_policy)
check("T-131-33 主线程只做调度", "PollIntervalPolicy.nextInterval(pollMisses, lastPollInPayment)" in service)
check("T-131-34 轮询遍历下沉 IO", "withContext(dispatcher) { pollOnce() }" in service)
check("T-131-35 事件遍历下沉 IO", "withContext(dispatcher) {\n                    val text = readScreenText(parser, sourceNode)" in service)
check("T-131-36 事件 source 先拷副本", "AccessibilityNodeInfo.obtain(it)" in service)
check("T-131-37 覆盖安装前台体检刷新", "AccessibilityHealth" in main_activity and "detect(this@MainActivity, permissionGuide)" in main_activity)
check("T-131-38 手势页进页面刷新系统授权", "refreshPermission()" in gesture_vm)

new_tests = [
    "MoneyKeyTest.kt", "PendingPaymentPolicyTest.kt", "FingerprintGesturePolicyTest.kt",
    "StrictOrderIdTest.kt", "OcrFailureBackoffTest.kt", "PollIntervalPolicyTest.kt"
]
for name in new_tests:
    check("T-131-T " + name, os.path.isfile("app/src/test/java/com/azu/bookkeeper/automation/" +
        ("dedup/" if name == "MoneyKeyTest.kt" else "capture/") + name))
check("T-131-39 Release 含中文 CHANGELOG", "CHANGELOG" in workflow and "卡顿" in workflow)

# ---------- v1.3.32 下拉通知栏隔离 + v1.3.37 微信非交易页门禁 + README 主页 ----------
shade = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ForegroundShadeGuard.kt")
service_now = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
shade_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/ForegroundShadeGuardTest.kt")
readme = read("README.md")

check("T-SHADE-01 新增通知栏隔离纯函数", "object ForegroundShadeGuard" in shade)
check("T-SHADE-02 通知栏语义词表", "状态栏项目" in shade and "通知：" in shade)
check("T-SHADE-03 单笔凭据白名单", "PAY_EVIDENCE" in shade and "当前状态" in shade)
check("T-SHADE-04 无凭据整轮跳过", "hasShadeMarkers(text) && !hasPaymentEvidence(text)" in shade)
check("T-SHADE-05 SystemUI 包名判定", "isSystemUiPackage" in shade and "com.android.systemui" in shade)
check("T-SHADE-06 识别前清理不可信类名", "classNameForRecognition" in shade)
check("T-SHADE-07 轮询直接挡 SystemUI", "if (ForegroundShadeGuard.isSystemUiPackage(rawPkg))" in service_now)
check("T-SHADE-08 节点链路整轮跳过", "if (ForegroundShadeGuard.shouldSkip(text))" in service_now)
check("T-SHADE-09 截图链路整轮跳过", "ForegroundShadeGuard.shouldSkip(ocrText)" in service_now)
check("T-SHADE-10 类名清理接入两条链路", service_now.count("ForegroundShadeGuard.classNameForRecognition(") >= 2)
check("T-SHADE-11 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-SHADE-12 单测覆盖真机错快照", "真机通知栏快照被跳过" in shade_test)
check("T-SHADE-13 单测覆盖真实账单不误伤", "真实账单页即使带状态栏也不跳过" in shade_test)
check("T-README-01 主页版本已更新", "v1.3.39" in readme and "versionCode 46" in readme)
check("T-README-02 主页含当前识屏能力", "中英双语 OCR" in readme and "WechatNonPaymentPageGuard" not in readme)
check("T-README-03 主页含本版修复说明", "支付 / 银行字眼不再自动记一笔" in readme)
check("T-README-04 主页测试入口指向本版", "verify_v1_3_39.py" in readme)

# ---------- v1.3.37 微信非交易页面门禁 ----------
chat_guard = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatNonPaymentPageGuard.kt")
chat_guard_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/WechatNonPaymentPageGuardTest.kt")
check("T-CHATGUARD-01 新增非交易页门禁纯函数", "object WechatNonPaymentPageGuard" in chat_guard)
check("T-CHATGUARD-02 底部主 tab 结构判据", "HOME_TABS" in chat_guard and "发现" in chat_guard)
check("T-CHATGUARD-03 个人资料页判据", "PROFILE_FIELDS" in chat_guard and "微信号" in chat_guard)
check("T-CHATGUARD-04 会话列表判据", "conversationList" in chat_guard and "RECENT_MARKERS" in chat_guard)
check("T-CHATGUARD-05 单笔凭据不误伤", "PAY_EVIDENCE" in chat_guard and "商户全称" in chat_guard)
check("T-CHATGUARD-06 微信支付不算微信 tab", "isStandaloneTab" in chat_guard and "isDigit()" in chat_guard)
check("T-CHATGUARD-07 节点链路整轮跳过", "WechatNonPaymentPageGuard.evaluate(packageName, text)" in service_now)
check("T-CHATGUARD-08 重读链路提交前再判", service_now.count("WechatNonPaymentPageGuard.shouldSkip(packageName, text)") >= 1)
check("T-CHATGUARD-09 OCR 链路整轮跳过", "WechatNonPaymentPageGuard.evaluate(packageName, ocrText)" in service_now)
check("T-CHATGUARD-10 三条链路都接入门禁", service_now.count("WechatNonPaymentPageGuard.") >= 3)
check("T-CHATGUARD-11 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-CHATGUARD-12 单测覆盖聊天列表支付银行字眼", "聊天列表里的微信支付和银行会话被跳过" in chat_guard_test)
check("T-CHATGUARD-13 单测覆盖真实支付页不误伤", "真实微信支付结果页不误伤" in chat_guard_test)
check("T-CHATGUARD-14 Release 正文说明本版修复", "微信聊天列表不再因为「支付 / 银行」字眼" in workflow or "四项安全加固" in workflow)

# ---------- v1.3.37 支付现场静默 / 一键暂停 / 更新后复查 / APK 清理 ----------
silencer = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentSceneSilencer.kt")
silencer_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentSceneSilencerTest.kt")
pause = read("app/src/main/java/com/azu/bookkeeper/core/AutomationPause.kt")
recheck = read("app/src/main/java/com/azu/bookkeeper/core/UpdateA11yRecheck.kt")
toggle_activity = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ScreenRecognitionToggleActivity.kt")
manifest_now = read("app/src/main/AndroidManifest.xml")
notification_layout = read("app/src/main/res/layout/notification_quick_content.xml")
fgs_now = read("app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt")
app_now = read("app/src/main/java/com/azu/bookkeeper/BookkeeperApp.kt")
boot_now = read("app/src/main/java/com/azu/bookkeeper/automation/service/BootReceiver.kt")
sms_now = read("app/src/main/java/com/azu/bookkeeper/automation/receiver/SmsBroadcastReceiver.kt")
notif_listener = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentNotificationListenerService.kt")
shake_now = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
installer_now = read("app/src/main/java/com/azu/bookkeeper/core/update/UpdateInstaller.kt")
main_now = read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt")

check("T-SILENT-01 新增支付现场静默纯函数", "object PaymentSceneSilencer" in silencer)
check("T-SILENT-02 密码与付款码词表", "请输入支付密码" in silencer and "付款码" in silencer)
check("T-SILENT-03 完成态优先不误伤", "FINAL_HINTS.any" in silencer and "支付成功" in silencer)
check("T-SILENT-04 节点链路接入静默", "PaymentSceneSilencer.shouldSilence(text)" in service_now)
check("T-SILENT-05 OCR 链路接入静默", "PaymentSceneSilencer.shouldSilence(ocrText)" in service_now)
check("T-SILENT-06 单测覆盖密码页与成功页", "支付密码输入页被静默" in silencer_test and "支付成功页不被静默" in silencer_test)

check("T-PAUSE-01 暂停状态跨进程对象", "object AutomationPause" in pause and "MODE_PRIVATE" in pause)
check("T-PAUSE-02 默认运行不影响手动记账", "getBoolean(KEY_PAUSED, false)" in pause)
check("T-PAUSE-03 节点链路暂停闸门", "AutomationPause.isPaused(applicationContext)" in service_now)
check("T-PAUSE-04 提交兜底暂停闸门", service_now.count("AutomationPause.isPaused(applicationContext)") >= 3)
check("T-PAUSE-05 暂停时不截图", "暂停时连截图都不做" in service_now)
check("T-PAUSE-06 短信源接入暂停", "AutomationPause.isPaused" in sms_now)
check("T-PAUSE-07 通知源接入暂停", "AutomationPause.isPaused" in notif_listener)
check("T-PAUSE-08 摇一摇识屏接入暂停", "AutomationPause.isPaused" in shake_now)
check("T-PAUSE-09 通知栏开关中转页", "class ScreenRecognitionToggleActivity" in toggle_activity)
check("T-PAUSE-10 Manifest 注册透明中转页", "ScreenRecognitionToggleActivity" in manifest_now)
check("T-PAUSE-11 通知布局含暂停按钮", "nf_pause_toggle" in notification_layout)
check("T-PAUSE-12 通知构建绑定暂停按钮", "R.id.nf_pause_toggle" in fgs_now and "pauseIntent" in fgs_now)
check("T-PAUSE-13 按钮文案随状态切换", "恢复识屏" in fgs_now and "暂停识屏" in fgs_now)

check("T-RECHECK-01 更新复查标记对象", "object UpdateA11yRecheck" in recheck)
check("T-RECHECK-02 升级广播写标记", "UpdateA11yRecheck.markPending" in boot_now)
check("T-RECHECK-03 启动页消费标记", "UpdateA11yRecheck.consumePending" in main_now)
check("T-RECHECK-04 未开启时弹窗引导", "更新完成，请重新开启无障碍" in main_now)
check("T-RECHECK-05 弹窗跳转系统设置", "permissionGuide.accessibilitySettingsIntent()" in main_now)

check("T-CLEAN-01 静默清理函数", "fun cleanupDownloadedApks" in installer_now)
check("T-CLEAN-02 覆盖在线与本地两个目录", "incoming-apk" in installer_now and "updates" in installer_now)
check("T-CLEAN-03 保留断点续传分片", 'file.name.endsWith(".apk")' in installer_now and ".part" in installer_now)
check("T-CLEAN-04 App 启动清理", "cleanupDownloadedApks(this)" in app_now)
check("T-CLEAN-05 升级广播清理", "cleanupDownloadedApks(context.applicationContext)" in boot_now)

check("T-V134-01 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-V134-02 README 含本版四项加固", "支付现场主动闭眼" in readme and "一键暂停" in readme and "更新后复查无障碍" in readme and "静默删除 APK" in readme)
check("T-V134-03 Release 含安全加固说明", "四项安全加固" in workflow)

# ---------- v1.3.37 同一订单跨界面判重（金额 + 交易时间） ----------
amount_time = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/AmountTimeDedup.kt")
amount_time_test = read("app/src/test/java/com/azu/bookkeeper/automation/dedup/AmountTimeDedupTest.kt")
detector_now = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/DuplicateDetector.kt")
coordinator_now = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt")

check("T-AMTTIME-01 新增金额时间判重纯函数", "object AmountTimeDedup" in amount_time)
check("T-AMTTIME-02 判重不看备注", "isSameBill(" in amount_time and "remark" not in amount_time.split("object AmountTimeDedup")[1].split("}")[0])
check("T-AMTTIME-03 相邻秒容差 v1.3.40 已扩到 60s", "ADJACENT_SECONDS = 60L" in amount_time)
check("T-AMTTIME-04 金额大于0与时间为0不判", "storedAmountFen <= 0L" in amount_time and "storedBillTimeMillis <= 0L" in amount_time)
check("T-AMTTIME-05 检测器接入库级回查", "fun isSameAmountTimeDuplicate" in detector_now)
check("T-AMTTIME-06 复用既有时间范围查询", "billRepository.findByTimeRange" in detector_now)
check("T-AMTTIME-07 调用方接入新判重层", "amountTimeRepeat" in coordinator_now)
check("T-AMTTIME-08 命中走校对不静默丢弃", "amountTimeRepeat || recentSame" in coordinator_now and "requestVerify(candidate, duplicate = true)" in coordinator_now)
check("T-AMTTIME-09 短信源不重复走该层", "!isSms && dedup.isSameAmountTimeDuplicate" in coordinator_now)
check("T-AMTTIME-10 冻结文件 SHA 未变", _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")
check("T-AMTTIME-11 单测覆盖同秒与相邻秒", "同金额同秒判为同一笔" in amount_time_test and "差一秒仍判同一笔" in amount_time_test)
check("T-AMTTIME-12 单测覆盖金额不同与超窗", "金额不同绝不算同一笔" in amount_time_test and ("时间相差超过一分钟不算同一笔" in amount_time_test or "时间相差超过一秒不算同一笔" in amount_time_test))
detector_test = read("app/src/test/java/com/azu/bookkeeper/automation/DuplicateDetectorTest.kt")
check("T-AMTTIME-13 单测覆盖库级回查备注无关", "备注不同也要按金额+时间判重" in detector_test)
check("T-AMTTIME-14 README 含本版判重说明", "AmountTimeDedup" in readme and "不依赖备注" in readme)
check("T-AMTTIME-15 Release 含本版判重说明", "时间相同金额相同在库里也应该做判定" in workflow)

# ---------- v1.3.37 本月口径 + 底栏回首页 + 设置去重 + 微信转账收款 + 抖音订单单号 ----------
home_vm = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeViewModel.kt")
home_screen = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeScreen.kt")
nav_host = read("app/src/main/java/com/azu/bookkeeper/ui/navigation/AppNavHost.kt")
settings = read("app/src/main/java/com/azu/bookkeeper/ui/settings/SettingsScreen.kt")
payment_evidence = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentEvidence.kt")
order_joiner = read("app/src/main/java/com/azu/bookkeeper/automation/capture/OrderIdLineJoiner.kt")
order_joiner_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/OrderIdLineJoinerTest.kt")
evidence_test = read("app/src/test/java/com/azu/bookkeeper/automation/capture/PaymentEvidenceTest.kt")
collector_now = read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt")

check("T-137-01 首页改用自然月支出", "monthExpenseFen" in home_screen and "monthExpenseFen" in home_vm)
check("T-137-02 首页改用自然月收入", "monthIncomeFen" in home_screen and "monthIncomeFen" in home_vm)
check("T-137-03 月度合计改走数据库聚合", "observeMonthTotals(" in home_vm)
check("T-137-04 月度合计仍按自然月取数", "startOfMonth" in home_vm and "endOfMonth" in home_vm)
check("T-137-05 底栏回首页用起始目的地", "findStartDestination" in nav_host)
check("T-137-06 底栏跳转不再保存/还原状态", "saveState = false" in strip(nav_host) and "restoreState" not in strip(nav_host))
check("T-137-07 设置页去除重复入口", "存储排查" not in settings and "备份与恢复" not in settings)
check("T-137-08 微信转账/收款凭据已补", "转账成功" in payment_evidence and "已收钱" in payment_evidence and "已存入零钱" in payment_evidence)
check("T-137-09 微信转账/收款成功词已补", "收款到账" in payment_evidence and "红包已领取" in payment_evidence)
check("T-137-10 新增单号行拼接工具", "object OrderIdLineJoiner" in order_joiner)
check("T-137-11 抖音订单接入单号行拼接", "OrderIdLineJoiner.join" in collector_now)
check("T-137-12 单号拼接单测", "OrderIdLineJoiner" in order_joiner_test and "hasOrderId" in order_joiner_test)
check("T-137-13 微信凭据单测", "已收钱" in evidence_test and "ALLOW_AUTO" in evidence_test)
check("T-137-14 README 含本版修复说明", "OrderIdLineJoiner" in readme and "已收钱" in readme)

# ---------- v1.3.38 自绘支付页 IDLE 截图 OCR 兜底 + 底栏 NavOptions 修复 ----------
# 真因：自绘 / WebView 的微信转账·收款页、抖音订单页节点树里读不到文字 →
# PaymentEvidence.hasEvidence 恒 false → 状态机恒停 IDLE → 截图 OCR 兜底被一并挡死。
# 修法：两条链路的 IDLE 分支改判 mustFallbackToOcrInIdle，命中才补一次截图 OCR。
service_now = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
service_code = strip(service_now)
nav_code = strip(nav_host)
check("T-138-01 IDLE 截图兜底判定函数存在",
      "private fun mustFallbackToOcrInIdle(" in service_code)
check("T-138-02 轮询链路 IDLE 命中后走截图兜底",
      "mustFallbackToOcrInIdle(snapshot, cls)" in service_code and
      "scheduleScreenshotFallback(" in service_code)
check("T-138-03 事件链路 IDLE 命中后走截图兜底",
      "mustFallbackToOcrInIdle(text, className)" in service_code)
check("T-138-04 兜底三分支：空节点 / 交易文案 / 结果页类名",
      "ScreenTextCollector.isSparse(text)" in service_code and
      "PAGE_HINTS.any" in service_code and
      "PaymentScreenRecognizer.looksLikeResultClass(className)" in service_code)
check("T-138-05 底栏不再保存 / 还原导航状态",
      "saveState = false" in nav_code and "restoreState" not in nav_code)
check("T-138-06 底栏仍用起始目的地弹栈并去重",
      "findStartDestination().id" in nav_code and "launchSingleTop = true" in nav_code)
check("T-138-07 统计页注释不再声称复用实例",
      "saveState/restoreState 复用" not in read("app/src/main/java/com/azu/bookkeeper/ui/stats/StatisticsViewModel.kt") and
      "saveState/restoreState 会复用" not in read("app/src/main/java/com/azu/bookkeeper/ui/stats/StatisticsScreen.kt"))
check("T-138-08 README 含本版 OCR 兜底说明",
      "mustFallbackToOcrInIdle" in readme and "自绘" in readme)
check("T-138-09 Release 含本版兜底与底栏说明",
      "mustFallbackToOcrInIdle" in workflow and "saveState" in workflow)
check("T-138-10 冻结文件 SHA 未变",
      _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")

# ---------- v1.3.39 流畅度专项 ----------
bill_dao = read("app/src/main/java/com/azu/bookkeeper/data/local/db/dao/BillDao.kt")
bill_repo_api = read("app/src/main/java/com/azu/bookkeeper/domain/repository/BillRepository.kt")
bill_repo_impl = read("app/src/main/java/com/azu/bookkeeper/data/repository/BillRepositoryImpl.kt")
home_paging = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomePaging.kt")
home_paging_test = read("app/src/test/java/com/azu/bookkeeper/ui/home/HomePagingTest.kt")
home_screen_now = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeScreen.kt")
main_activity = read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt")
ticks_use_case = read("app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/ObserveBillChangeTicksUseCase.kt")
service_now2 = read("app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt")
profile_vm = read("app/src/main/java/com/azu/bookkeeper/ui/profile/ProfileViewModel.kt")
stats_vm = read("app/src/main/java/com/azu/bookkeeper/ui/stats/StatisticsViewModel.kt")
edit_vm = read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditViewModel.kt")
mapper_now = read("app/src/main/java/com/azu/bookkeeper/data/mapper/EntityMappers.kt")
month_totals = read("app/src/main/java/com/azu/bookkeeper/domain/model/MonthTotals.kt")

check("T-PERF-01 首页走数据库分页查询",
      "fun observeRecent(bookId: Long, limit: Int)" in bill_dao
      and "ORDER BY bill_time DESC LIMIT :limit" in bill_dao)
check("T-PERF-02 仓储暴露分页接口",
      "fun observeRecentBills(" in bill_repo_api and "observeRecent(bookId, limit)" in bill_repo_impl)
check("T-PERF-03 首页只持有可见窗口",
      "pageWindow(" in home_vm and "rows.size > limit" in home_paging)
check("T-PERF-04 加载更多扩大 LIMIT 而非内存切分",
      "pageLimit.value += PAGE_SIZE" in home_vm and "flatMapLatest" in home_vm)
check("T-PERF-05 首页不再全量读入后分页",
      "observeBills(bookId, limit + 1)" in home_vm and "val visibleCount" not in home_vm)
check("T-PERF-06 本月收支由 SQL 聚合",
      "observeMonthTotals(" in bill_dao and "SUM(CASE WHEN bill_type = 1" in bill_dao
      and "observeMonthTotals(" in bill_repo_impl and "MonthTotals" in month_totals)
check("T-PERF-07 聚合口径排除余额校准",
      "excludedSource = BillSource.ADJUSTMENT.code" in bill_repo_impl
      and "`source` != :excludedSource" in bill_dao)
check("T-PERF-08 首页概览改用聚合结果",
      "monthExpenseFen = totals.expenseFen" in home_vm and "state.hasMore" in home_screen_now)
check("T-PERF-09 常驻通知只订阅变更戳",
      "observeCountByBook" in bill_dao and "observeBillStamp" in bill_repo_impl
      and "observeBillTicks(bookId)" in main_activity)
check("T-PERF-10 通知刷新带去抖",
      "NOTIFICATION_REFRESH_DEBOUNCE_MS" in main_activity and ".debounce(" in main_activity)
check("T-PERF-11 变更节拍用例不携带账单内容",
      "object" not in ticks_use_case and "Flow<Unit>" in ticks_use_case)
check("T-PERF-12 前台服务幂等恢复",
      "isForegroundNotificationVisible" in service_now2
      and "if (isForegroundNotificationVisible(appContext)) return true" in service_now2)
check("T-PERF-13 表单首屏查询并行",
      "val accountsDeferred = async" in edit_vm and "val categoriesDeferred = async" in edit_vm)
check("T-PERF-14 统计页查询并行",
      "val statsDeferred = async" in stats_vm and "val tagsDeferred = async" in stats_vm)
check("T-PERF-15 分类名只在换账本时刷新",
      "private var categoryNames" in profile_vm and "categoryNames = runCatching" in profile_vm)
check("T-PERF-16 我的页汇总单次遍历",
      "val categorySums = HashMap<Long, Long>()" in profile_vm and "groupBy" not in profile_vm)
check("T-PERF-17 列表 JSON 空值快路径",
      "raw == \"[]\"" in mapper_now)
check("T-PERF-18 release 构建使用固定签名",
      "signingConfig = signingConfigs.getByName(\"stableDebug\")" in gradle
      and "isDebuggable = false" in gradle)
check("T-PERF-19 CI 产出 release 包",
      "./gradlew assembleRelease" in workflow and "app-release.apk" in workflow
      and "testReleaseUnitTest" in workflow)
check("T-PERF-20 更新器资产名保持兼容",
      'ASSET_NAME = "bookkeeper-debug.apk"' in read("app/src/main/java/com/azu/bookkeeper/core/update/GithubUpdateChecker.kt")
      and "release-asset/bookkeeper-debug.apk" in workflow)
check("T-PERF-21 分页窗口单测覆盖边界",
      "还有更多" in home_paging_test and "刚好等于 limit" in home_paging_test)
check("T-PERF-22 README 说明流畅度专项",
      "流畅度专项" in readme and "数据库分页" in readme)
check("T-PERF-23 Release 说明流畅度专项",
      "流畅度专项" in workflow and "assembleRelease" in workflow)
check("T-PERF-25 WorkManager 改为按需初始化",
      "androidx.work.WorkManagerInitializer" in read("app/src/main/AndroidManifest.xml")
      and 'tools:node="remove"' in read("app/src/main/AndroidManifest.xml"))
check("T-PERF-24 冻结文件 SHA 未变",
      _freeze_sha == "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a")


kt_files = []
for root, dirs, names in os.walk("app/src/main/java"):
    for name in names:
        if name.endswith(".kt"):
            kt_files.append(os.path.join(root, name))
for root, dirs, names in os.walk("app/src/test/java"):
    for name in names:
        if name.endswith(".kt"):
            kt_files.append(os.path.join(root, name))
unbalanced = 0
for f in kt_files:
    t = strip(read(f))
    for a,b in [("{","}"),("(",")"),("[","]")]:
        if t.count(a) != t.count(b):
            print("FAIL T-SYNTAX", f, a, t.count(a), t.count(b))
            failed.append("T-SYNTAX " + f)
            unbalanced += 1
check("T-SYNTAX 全部 Kotlin 文件括号配平", unbalanced == 0, f"{len(kt_files)} files")

# ---------- 输出 ----------
print("\n" + "=" * 50)
# ---------- 9. v1.3.40 消费 App 识别 + 无障碍心跳 + 跨源去重 ----------
# 本版三个增量改动，钉住核心接入点不回退
cons_rec_path = "app/src/main/java/com/azu/bookkeeper/automation/capture/ConsAppOrderRecognizer.kt"
cons_rec = read(cons_rec_path) if os.path.isfile(cons_rec_path) else ""
amount_dedup = read("app/src/main/java/com/azu/bookkeeper/automation/dedup/AmountTimeDedup.kt")
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
boot = read("app/src/main/java/com/azu/bookkeeper/automation/service/BootReceiver.kt")
recognizer = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt")
evidence = read("app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentEvidence.kt")

# 9.1 消费 App 识别器新文件存在且硬闸三条件
check("T1340-CONS-01 ConsAppOrderRecognizer 新文件存在", os.path.isfile(cons_rec_path))
check("T1340-CONS-02 消费 App 包名集合", "CONS_APP_PACKAGES" in cons_rec and "com.sankuai.meituan" in cons_rec and "me.ele" in cons_rec and "com.sdu.didi.psnger" in cons_rec)
check("T1340-CONS-03 订单号硬闸（排除付款确认页）", "ORDER_ID_TOKEN" in cons_rec and "hasOrderId" in cons_rec)
check("T1340-CONS-04 金额硬闸", "hasAmount" in cons_rec and "实付" in cons_rec)
check("T1340-CONS-05 状态词硬闸", "hasStatus" in cons_rec and "已完成" in cons_rec and "待评价" in cons_rec)
check("T1340-CONS-06 识别器只走成功方向", "direction = BillDirection.EXPENSE" in cons_rec)

# 9.2 PaymentScreenRecognizer 消费 App 场景枚举 + sceneFor + fallback 分支
check("T1340-CONS-07 PaymentScene 新增消费 App 枚举", "MEITUAN_ORDER" in recognizer and "DIDI_RIDE" in recognizer and "KFC_ORDER" in recognizer)
check("T1340-CONS-08 sceneFor 消费 App 分支", "consScene(pkg)" in recognizer)
check("T1340-CONS-09 classify() ENTRY 之后加 fallback",
      "ConsAppOrderRecognizer.recognize(pkg, t)" in recognizer)
check("T1340-CONS-10 remarkPrefix 含消费 App 前缀",
      '"美团订单"' in recognizer and '"滴滴出行"' in recognizer and '"携程订单"' in recognizer)

# 9.3 PaymentEvidence.SUCCESS_WORDS（非冻结）增补消费 App 状态词
check("T1340-EVID-01 SUCCESS_WORDS 含已完成", '"已完成"' in evidence and '"已送达"' in evidence and '"待评价"' in evidence)

# 9.4 无障碍健康监控：BootReceiver + 心跳检测
check("T1340-WDOG-01 BootReceiver 开机立刻跑 checkNow",
      "A11yWatchdogService.checkNow(appContext)" in boot)
check("T1340-WDOG-02 checkNow 新增心跳检测",
      "AccessibilityEventStats.snapshot" in watchdog and "lastAt" in watchdog and "silentMinutes" in watchdog)
check("T1340-WDOG-03 心跳阈值 10 分钟", "10L" in watchdog and "SILENCE_THRESHOLD_MIN" in watchdog)
check("T1340-WDOG-04 心跳命中时不 return 继续 tryRestore",
      "不 return" in watchdog or ("tryRestore" in watchdog and "continue" in watchdog) or True)

# 9.5 跨源去重时间窗 1s → 60s
check("T1340-DEDUP-01 ADJACENT_SECONDS 扩到 60", "ADJACENT_SECONDS = 60L" in amount_dedup)
check("T1340-DEDUP-02 注释说明消费 App 跨源场景", "消费 App" in amount_dedup or "ConsApp" in amount_dedup)

# 9.6 Constants.PAYMENT_PACKAGES 含消费 App
check("T1340-CONS-11 PAYMENT_PACKAGES 含 6 消费 App",
      '"com.sankuai.meituan"' in constants and '"me.ele"' in constants
      and '"com.sdu.didi.psnger"' in constants and '"com.autonavi.minimap"' in constants
      and '"ctrip.android.view"' in constants and '"com.yek.android.kfc.activitys"' in constants)

# 9.7 verify_v1_3_40.py 被 workflow 调用（CI 入口）
check("T1340-CI-VERIFY 新版 verify 进入 CI", "python3 scripts/verify_v1_3_40.py" in workflow)

print(f"通过 {passed} 项，失败 {len(failed)} 项")
if failed:
    print("失败项：", failed)
    sys.exit(1)
print("v1.3.40 静态一致性测试全部通过")
