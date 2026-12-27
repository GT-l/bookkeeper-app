# 少花点儿 · 版本变更记录 — v1.7.10

一款**完全本地离线**的 Android 原生记账应用。支持手动记账与多路自动捕获，数据经 SQLCipher 加密存储在本地，不联网、不上传、不收集任何个人信息。

> 当前 tag `v1.7.10`，versionCode 80，数据库版本 10。功能全景、安装方式、技术栈与隐私说明见 [项目主页 README](../README.md)；App 内以「关于」页为准。

## v1.7.10

修复微信全支付场景真机实测中三个会记错账的问题（转账支出记成收入、零钱提现记成支出、同页重复入账）并补回交易时间的时刻，**数据库版本仍为 10**，不改表结构、不批量改写或删除现有账单。

- **转账支出方向**（`WechatReceipt`）：转出详情页状态行是「对方已收钱」，含收入词「已收钱」，旧支出词表只收「对方已收款」，于是转出被记成一笔收入。现支出词表补齐「对方已收钱」，且「转账时间 + 收款时间」同时出现的转账详情页以带符号金额为方向权威（`+` 收入、`−` 支出），状态词与符号互相兜底。
- **自有账户划转硬门禁**（新 `automation/capture/InternalTransferGuard.kt`，接线 `CaptureCoordinator`）：冻结词表的 `WITHDRAW_HINTS` 只认「零钱提现 / 提现成功 / 提现到账」这类完整词，真机提现帧常只读到「提现 + 到账银行卡 + 金额」，识别器给不出 `NEUTRAL`，同一笔从另一链路按支出落库（实测一笔 2722.40 提现被记成支出）。现按页面结构（强命中词 + 裸「提现」与单据字段共现）在唯一汇流点硬拦，命中只发「已跳过」轻提示；仅对微信 / 支付宝生效，拼多多、抖音等 App 的「提现」收入不受影响。
- **同页重复入账**（新 `automation/capture/DuplicateAutoRecordGuard.kt`，接线 `CaptureCoordinator`）：红包 / 转账领取页不写交易时间，`billTime` 只能落成识屏时刻，`orderLedgerKey` 含分钟、入库层 `ReceiptMatch` 也按时间比对，离开页面几分钟再回来就再记一笔（实测同一 66.00 红包在 13:18:35 与 13:22:04 各记一次）。现对「页面无交易时间」的自动入账按「包名 + 金额 + 展示备注」做 10 分钟冷却，备注为空或金额无效时不启用，避免误伤同价不同单的真实交易。
- **交易时间丢时刻**（`ReceiptTimeResolver` / `DateTimeUtils`）：OCR 常把「日」与时刻连写成 `2026年12月23日20:07:49`，旧正则要求「日」后至少一个空白，时刻整段丢失，账单落成当天 `00:00:00`。现正则允许零空白，`parseFlexible` 补 `yyyy年M月d日HH:mm` / `yyyy年M月d日HH:mm:ss` 两种连写格式。
- **验证**：全量 JVM 单测 1002 项 0 失败 0 跳过（新增 `InternalTransferGuardTest` / `DuplicateAutoRecordGuardTest` / `ReceiptDirectionAndTimeTest`，以及 `DateTimeUtilsTest` 连写格式用例）；静态门禁 289/289；`assembleRelease` 通过。

## v1.7.9

修复真机实测中拼多多 / 京东 / 唯品会 / 闲鱼 / 饿了么 / 小红书 / 淘宝 / 1688 / 携程 / 肯德基 / 抖音订单详情页的漏识、金额误抽与备注噪声，**数据库版本仍为 10**，不改表结构。

- **退款与购买按钮门禁**（`RefundPageGuard` / `BillPagePolicy`）：「申请退款」从强退款词拆出，仅在同时命中退款金额 / 退款原因 / 退款进度等表单上下文时判退款页，真实退款页含「退款申请已提交」「退款金额」照拦；「立即购买」在有完成态 + 订单/实付凭据时不按购买页拒绝；`blockBeforeScreenshot` 区分「节点疑似列表残留」与「密码/聊天/首页硬禁区」，前者放行截图 OCR 复核并记录原因，最终仍对 OCR 全文跑 `rejectScreen`。
- **实付金额口径**（`PaidAmount`）：新增优惠排除词「最高减 / 共减 / 共減 / 已减」，`netFlexValues` 跨纯优惠行向下最多看 3 行（先跳优惠行再解析金额，避免把 `共減¥45.4` 当实付），剥除优惠括号段与标签括号说明支持「成交价（已到达卖家账户）」「（共减…） ¥538.42」；新增 `totalNet`（总实付优先于商品行实付）与受控 `合计 ¥` 兜底。
- **单号与详情锚点**（`OrderIdLineJoiner` / `ConsAppOrderRecognizer` / `BillPagePolicy` / `WechatReceipt`）：单号拼接允许跨空行与独立「复制」行；`ORDER_ID_TOKEN` 允许标签与数字间跨换行；购物页 `hasOrderAnchor` 兼容「订单编号 全部信息」后 12~24 位单号与「订单信息 + 15~24 位长单号」；`WechatReceipt.classify` 购物 `shoppingReceipt` 分支移到 `NEUTRAL` 早退之前；`canSubmit` 放行非购物 `CONS_APP_PACKAGES` 中 `isConsAppOrder` 为 true 的详情页（含肯德基 `keyword:订单详情` 抢先分支）。
- **备注、时间、重截与防并发**（新 `OrderRemarkResolver` / `ReceiptTimeResolver`）：备注清洗 WebView 类名、复制单号、状态栏网速时钟并补店铺与商品（商户干净且商品空时保持空）；交易时间只取交易类时间标签、跳过有效期 / 星期；OCR 空文本或少于 20 字无金额时延迟 1s~1.7s 重截最多 2 次，并移除 OCR 分支 `afterText != before` 微变误丢弃；主凭据页优先主链，`CaptureCoordinator` 以 `recentAutoBillKeys` 对近 3 分钟已自动入账订单抑制重复确认卡。
- **真机 ML Kit 兼容与随附修复**（`OcrTextNormalizer` / `PaidAmount` / `OrderRemarkResolver` / `Money` / `BillList`）：统一归一 `y`→`¥`（含 `y38 v` 无小数整数）、`共滅→共减`、`送迭达→送达`、`編→编`、`分钟送达/准时送达` 状态与乱序单号兼容，无符号「合计」先剥优惠再取值；备注拦截按钮词（`加入购物车` 等）、状态词（`已完成`）与短角标噪声；`Money.parse` 兼容全角句号 `。`；首页滑删背景不再透出粉色「删除」。随本版一并发布微信识屏链路恢复修复（`ForegroundTarget.select` 优先普通应用 activeRoot、面板不误信残留 `isActive`、`NodeBudget` 1600/2.5s、自绘空壳保留节点识别）。
- **验证**：Debug / Release 各 978 项 JVM 单测 0 失败 0 跳过（114 个测试类，含真机 OCR 原文回归 `RealReceiptRegressionTest`）；静态门禁 289/289。详见 `docs/review/RECEIPT_FIX_V179.md`。

## v1.7.8

修复微信账单触发链路与通知栏误判 + 去重 / 报表 / 搜索性能收敛 + 识屏日志隐私收紧，**数据库版本仍为 10**，不改表结构、不批量改写或删除现有账单。

- **微信账单触发**（`PaymentAccessibilityService` / `ScreenTextCollector` / `WechatReceipt`）：微信窗口事件及空闲后的内容变化提前安排一次轮询，连续事件不再反复推迟；微信事件可读取同包当前前台宿主窗口，截图前后仍检查真实窗口与文本；一次遍历生成常规文本与微信补充文本，只允许可见、非密码的无坐标节点补齐单笔已支付详情或含转账 + 收款时间的已收款页，冲突金额 / 聊天线索 / 退款保留原判断，已有坐标且落在窗口外的节点不参与，合并文本达 400 行或 6000 字符即停；金额与状态合并在同一无障碍描述也能识别，只剩导航与字段名时仅在已授权截图通道可用时尝试 OCR，空壳无入账资格。
- **通知栏与前台判定**（新 `automation/capture/ForegroundTarget.kt`，改 `QuickScreenCaptureRunner` / `PaymentAccessibilityService`）：前台应用、展开的系统面板、窗口未知分开判定；活动或聚焦的系统窗口需宽至少半屏、高至少三分之一屏才算大面板候选，窄状态栏不能遮蔽聚焦应用；Android 12 起只调用专用收起动作 `GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE`，不再发送全局返回；主动入口只探测最上层应用，无法确认窗口时停止并提示检查连接。
- **去重与写入**（`CaptureCoordinator` / `ReceiptLookup` / `ReceiptMatch`）：高分候选只在余额事务中查重一次；需校对的候选在提示前查重，已入账静默结束，同额存疑交用户判断。
- **报表与查询**（`StatsEnhanceCalculator` / 新 `domain/model/ReportEntry.kt` / `BillDao` / `BillRepositoryImpl` / `ProfileViewModel` / `CalendarStatsScreen` / `TagRepositoryImpl`）：日历取所选月和前 12 个月、末端截止次月第一刻之前，按日汇总一次并复用于热力图、同比、环比；个人页改用精简列，分类改名独立刷新；常驻通知与桌面组件一条 SQL 汇总本月 / 今日支出与今日笔数（排除余额校准、零元、收入、转账）；默认搜索走 SQL 分页、同秒按账单 ID 排序；标签支持单元素数组，删除只更新匹配账单的标签列。
- **日志与应用锁**（`CaptureLog` / `CaptureLogActivity` / `core/AppLockPolicy.kt` / `AppLockViewModel`）：识屏日志去掉屏幕预览原文、商品行与商户日志；密钥不可用时日志只留内存，清空后旧快照不得回写；诊断页异步核实应用锁，状态读取失败拒绝展示及复制。
- **验证**：Debug / Release 各 943 项 JVM 单测 0 失败 0 跳过（111 个测试类）；静态门禁 289/289；新增 `scripts/verify_data_paths.py` 数据路径 SQLite 回归通过；Lint Debug 0 错误；`assembleRelease` 通过。详见 `docs/review/SYSTEM_AUDIT_V177.md`。

## v1.7.7

拦截支付宝首页误记与同单重复 + 修复微信四类账单的金额 / 备注 / 方向 + 主动识屏 16 秒总期限，**数据库版本仍为 10**，不改表结构。

- **支付宝首页拦截**（新 `automation/capture/AlipayHomeGuard.kt`）：按导航、常用功能和消息摘要识别首页，卡片内的付款文案不再触发记账；`BillPagePolicy` / `CaptureCoordinator` 同链路接入。
- **微信账单识别**（`WechatReceipt` / `ReceiptDetails` / `PaymentTextAnalyzer` / `PaidAmount`）：按四张用户截图脱敏样本回归——微信小店、速通卡（北京速通科技 · 高速通行费）、对方昵称已收款、你已收款存入零钱；状态栏网速不计入金额；恢复换行单号；「在此商户的交易」「发起群收款」等操作入口不当作商户名；转账与收款时间同时存在时按收款主体定方向；识别本人收款为收入并忽略「零钱余额」入口；真正退款成功仍拦截。
- **同单重复治理**（新 `automation/dedup/ScreenRepeatGuard.kt`，改 `ReceiptMatch` / `ReceiptLookup` / `BillDao` / `BillRepositoryImpl`）：已开启去重时完整订单号在自动与确认写入两条路径都过事务复核，长页面保留尾部单号；快捷入口遇到单号跳过同商户同价预提示，交给写入事务核对；确定重复的自动事件不再单独弹卡；详情分步加载导致首帧时间错误时，额外核对最近 64 行同账本 / 同来源 / 同金额 / 同方向的近期记录；不同单号、方向或账本均保留；已有重复账单不自动清理。
- **校对与反馈**（`ReportMisrecordUseCase` / `VerificationController` / `CaptureCoordinator` / `LearnedAutoCaptureUseCase`）：「记错了」立即在本进程内暂停该交易自动触发 10 分钟；持久化反馈达到抑制条件时静默丢弃，要求核对的反馈才显示校对卡；重复校对卡按账本 + 交易标识限频 90 秒。
- **主动识屏超时**（新 `ui/quick/CaptureDeadline.kt`，改 `LightweightCapture` / `QuickScreenCaptureRunner` / `ShakeQuickAddService` / `CaptureProgressNotifier`）：读屏与 OCR 共用 16 秒总期限，迟到结果不入账；通知栏入口另有面板收起等待与写入前复核；失败保留可标注文字，成功卡无法展示时用系统短提示；页面只给「全部账单」等导航节点时仅在已有可用截图通道时尝试 OCR，不绕过系统禁截屏。
- **验证**：Debug / Release 各 932 项 JVM 单测 0 失败 0 跳过（新增 14 项，重点 `PaymentPageReplayTest`）；静态门禁 289/289；`assembleRelease` 通过。详见 `docs/review/PAYMENT_PAGE_REPLAY.md`。

## v1.7.6

统一订单与实付识别 + 补齐微信金额页 + 跨应用去重并入记账事务 + 辅助学习与通知 / 短信通道修复，**数据库版本仍为 10**，不改表结构。

- **购物订单与支付详情**：`Constants` 购物白名单补淘宝 / 天猫 / 京东 / 拼多多 / 1688 / 闲鱼 / 唯品会 / 小红书 / 快手；`ConsAppOrderRecognizer` / `BillPagePolicy` 要求单笔详情或订单号 + 已支付 / 履约证据 + 明确成交金额，拦截收银台、待付款、取消、失败、营销页与多笔列表。
- **微信金额页**（新 `automation/capture/WechatReceipt.kt`）：补转账、红包、群收款、支付收款、零钱明细正负号；区分付款方与收款方，`AutoRecordUseCase` 按收支类型选分类；聊天报价、余额、收款码、自有账户划转不直接记收支，退款交退款管理。
- **实付金额优先**（`PaidAmount` / `PaymentTextAnalyzer` / `FieldExtractor` / `MoneyKey`）：先找实际支付或实扣，再找交易金额与带正负号明细；剔除原价、优惠、余额等干扰；多个冲突实付值或零实付不自动取原价。
- **备注字段组合**（新 `automation/ocr/ReceiptDetails.kt`）：优先读店铺、交易对方、商品名称、用途，组合「商户 · 商品」，过滤物流单号等噪声；只给收款金额的部分通知用平台收款名兜底。
- **手动标注与学习**（`TextAnnotationPolicy` / `LightweightCapture` / `ManualPageLearningPolicy` / `ManualPageLearningUseCase` / `LearnedAutoCaptureUseCase`）：标注只从当前页重新取金额，不复用旧值；快捷识别在实际写入成功后才累计成功样本，三个样本须在同一七天周期内；失败不触发已学习页面冷却。
- **跨应用去重**（新 `automation/dedup/ReceiptMatch.kt`、`data/local/db/dao/ReceiptLookup.kt`）：保留同屏限流，在自动写账 + 余额变更的同一 Room 事务内复查；按账本 + 方向 + 金额分组，完整订单号可跨天匹配，同应用不同订单号放行；短时间多渠道同商户等强证据判重，仅同额弱证据时转人工校对（`BillRepositoryImpl` / `BillDao` / `ReceiptMatch.Decision`）。
- **通知通道**（`PaymentNotificationListenerService` / `NotificationCaptureParser` / `PermissionGuide`）：读取展开文本、最新消息与通知行，过滤聚合摘要、验证码、预扣款；区分通知编号复用；区分授权与连接，断开或返回设置时按频率限制请求系统重绑。
- **短信通道**（`AndroidManifest.xml` / `SmsBroadcastReceiver` / `BankSmsRule` / `SmsCaptureParser`）：接收器允许持有系统 `BROADCAST_SMS` 权限的发送方投递，仅申请 `RECEIVE_SMS`；接收器启停与设置同步，同一次广播按发件人合并长短信；同银行多卡优先匹配卡尾，缺省账本未设置时查询实际默认账本；仅传递结构化摘要。
- **验证**：Debug / Release 各 918 项 JVM 单测 0 失败 0 跳过（新增 24 项：`RecognitionRegressionTest` / `ReceiptIntegrationTest`）；静态门禁 289/289；`assembleRelease` 通过。详见 `docs/review/RECOGNITION_V175.md`。

## v1.7.5

修复「极光玻璃全部退化成白色、开关无反应」，**数据库版本仍为 10**，识别 / 记账 / 备份核心逻辑未改。

- **根因**：`MainActivity.kt` 根内容自 Initial commit 起为默认不透明 `Surface(fillMaxSize())`（`LightSurface = 0xFFFFFFFF`），叠加在 `Theme.kt` 的 `CuteBackdrop` 之上，将极光背景完全遮挡；`SoftCard` 白色玻璃渐变（alpha 0.78 → 0.46）与白描边叠纯白底后视觉恒为纯白；原「极光动效」开关只驱动 `CuteBackdrop` 动静态与动效组件，`SoftCard` / `AuroraDialog` 未订阅该状态，静态色块还额外衰减 alpha。
- **修复（8 文件）**：
  - `MainActivity.kt`：根 `Surface` 改透明 `Box`，放开极光背景。
  - `CommonComponents.kt` `SoftCard`：读 `rememberAuroraEnabled()`——开启用原型 0.64 → 0.34 半透玻璃 + 高光白边 + 薰衣草/主色柔光 `Modifier.shadow`；关闭用实色 `surface` + `outlineVariant` 描边；`tint` 语义卡两态保留。
  - `AuroraDialog.kt`：改响应式 `rememberAuroraEnabled()`；开启时浅色 0.88 → 0.82 粉紫玻璃底（dark 0.88 → 0.82 深紫玻璃），关闭近实色；`crownAlpha` 与描边随开关变化；布局尺寸与紧凑按钮不变。
  - `CuteDecor.kt`：`StaticBlob` 去掉外层额外 alpha 衰减，浓度对齐动态极光团（core 0.88 / mid 0.42），关动效只停漂移。
  - `SettingsScreen.kt`：开关标题改「极光玻璃效果」，副标题明确两态效果。
  - `BudgetScreen.kt` / `BillDetailScreen.kt` / `Theme.kt`：预算页 2 张裸 `Surface` 白卡改 `SoftCard`；预算 / 账单详情底栏改 `Color.Transparent` 且 `tonalElevation = 0.dp`；窗口与状态/导航栏底色改 `AuroraPalette.LightBgTop` / `DarkBgTop`。
- **验证**：静态门禁 289/289；JVM 单测 894 例 0 失败 0 跳过；`assembleRelease` 通过。真机极光透色与开关切换待安装后确认。

## v1.7.4

弹窗全站重做 + 设置页二级页面重做 + 饼图配色极光粉彩化，**数据库版本仍为 10**，识别 / 记账 / 备份核心逻辑未改。

- **弹窗外观重做（尺寸不增大）**：清除 9 处 `containerColor = MaterialTheme.colorScheme.surface` / `shape` 覆盖（此前玻璃渐变被盖成纯白卡的根因）。`ui/common/AuroraDialog.kt` 改为暖紫半透明遮罩 + 28dp 圆角玻璃卡 + 顶部 54dp 极光晕染**叠加在卡片背景上不占布局高度** + 标题左侧玫瑰粉竖条 + 0.92→1 spring 回弹与 180ms 淡入；外层水平边距 24dp、高度上限 640dp 与 v1.7.3 一致，内容区 470dp 滚动、按钮固定底部；典型确认弹窗约 176dp < v1.7.3 的约 180dp。
- **弹窗按钮单行与紧凑化**：弹窗内 28 处裸 `TextButton` 全换 `CutePrimaryButton / CuteOutlinedButton`，新增 `AuroraDialogConfirm / AuroraDialogDismiss` 便捷组件与 `LocalAuroraDialogCompact`（`CommonComponents.kt` 中按钮自动切 14dp × 8dp 内边距、40dp 高度上限，不影响普通页面按钮）；全站 44 处弹窗按钮 `Text` 加 `maxLines = 1, softWrap = false`；`ui/debug/CaptureLogActivity.kt` 原生 `AlertDialog` 换零依赖 framework 极光玻璃弹窗，冠带改叠加、按钮 `isSingleLine = true`。
- **设置页二级页面 7 个全量重做**：新增 `ui/settings/SettingsAurora.kt`（`SettingsHero` / `SettingsGroup` / `SettingsSwitchRow` / `SettingsTipCard`），覆盖 `SettingsScreen`、`NotificationSettingsScreen`、`QuickGestureSettingsScreen`、`AutomationSettingsScreen`、`CaptureDiagnosticsScreen`、`StorageAuditScreen`、`AboutScreen`；清理裸 `Card` / `Surface` / `TextButton` / 裸 `Switch`，统一极光渐变页头、玻璃分组与依次入场动效。
- **饼图配色**（`ui/stats/component/PieChartView.kt`）：`ChartPalette` 弃用 Tailwind 500 高饱和色板，换与 `AuroraPalette` 同源的柔和粉彩 13 色（首色 `#E88AAE` 玫瑰粉，呼应粉 / 薰衣草 / 薄荷 / 蜜桃四团极光），相邻色相拉开；趋势图语义色同步调柔为支出 `#E0564E` / 收入 `#149E83`。
- **验证**：静态门禁 289/289；JVM 单测 894 例 0 失败 0 跳过；`assembleRelease` 通过。真机视觉与弹窗手感待安装后反馈。

## v1.7.3

首页去重 + 全站极光玻璃弹窗 + 统一入场动效 + 旧组件清零，**数据库版本仍为 10**，识别 / 记账 / 备份核心逻辑未改。

- **首页顶部只留柱状图**（`ui/home/HomeScreen.kt`）：删除与统计页重复的 `OverviewCard`（本月支出 / 收入 / 结余及今日小结相关旧逻辑），顶部唯一卡片为近 7 日支出柱状图 `WeekBarCard`，补 `auroraSheen()` 流光与 `auroraEnter()` 入场。
- **全站极光玻璃弹窗**（`ui/common/AuroraDialog.kt` 新增）：替换 23 处 Material `AlertDialog`（含 `ConfirmDialog` 复用），玻璃渐变背景 + 1dp 高光描边 + spring 0.92→1 回弹 + 180ms 淡入；`usePlatformDefaultWidth = false`、`heightIn(max = 640.dp)` 与 `verticalScroll` 保护，小屏 / 长内容可滚动不溢出。
- **统一入场与状态动效**（`ui/common/AuroraMotion.kt`、`ui/common/CommonComponents.kt`）：新增 `Modifier.auroraEnter(delayMillis, offsetY, enabled)`（320ms 淡入 + 上移 + 0.98→1 缩放，跟随极光开关），应用到 `AppTopBar`、`BillList`、`BookManageScreen`、`HomeScreen`、`BudgetScreen`；预算超支预警卡改 `Animatable` 阻尼抖动；`SoftCard` 新增 `tint` 语义色参数，替换自动化设置 / 自检页的裸 `Card`；`TrendChartView` 加 `animateY(720, Easing.EaseOutCubic)`。
- **旧组件清零**：`FilterChip` → `AuroraSelectPill`（`AuroraComponents.kt` 增 `maxLines`）、`OutlinedButton / Button` → `CuteOutlinedButton / CutePrimaryButton`、可编辑 `OutlinedTextField` → `CuteTextField`、`LinearProgressIndicator` → `AuroraLinearProgress`；保留 5 处下拉菜单锚点与 `CaptureLogActivity` 原生 `Button`。
- **验证**：静态门禁 289/289；JVM 单测 894 例 0 失败 0 跳过；`assembleRelease` 通过。真机视觉与弹窗手感待安装后反馈。

## v1.7.2

全界面补齐极光玻璃风格 + 短信识别修复 + 成功浮层错位修复，**数据库版本仍为 10**，识别 / 记账 / 备份核心逻辑未改。

- **界面全量补齐**（38 个文件）：v1.7.0 仅覆盖 5 个核心页，本轮把剩余页面统一换成极光组件——搜索筛选（`SearchScreen`）、年度预算（`AnnualBudgetScreen`）、账单详情（`BillDetailScreen`）、日历趋势（`CalendarStatsScreen`）、资金往来 6 页（`FinanceHubScreen` / `ReimbursementsScreen` / `RefundsScreen` / `DebtsScreen` / `InstallmentsScreen` / `BatchAddScreen`）、`BookManageScreen` / `CategoryManageScreen` / `AccountListScreen` / `AccountEditScreen`、设置类（`NotificationSettingsScreen` / `AutomationSettingsScreen` / `CaptureDiagnosticsScreen` / `PermissionStatusCard` / `QuickGestureSettingsScreen`）、`ExportScreen` / `BackupScreen` / `AppLockScreen` / `ImportWizardScreen` 及 5 个步骤、`QuickConfirmActivity` / `TextAnnotationActivity`。全部改用 `SoftCard` 玻璃卡、`AuroraSelectPill` 渐变胶囊、`AnimatedMoney` 金额滚动、`AuroraLinearProgress` 进度生长与 `auroraSheen` 流光。
- **方案缺项补齐**：首页新增「近 7 日支出」柱状条（`WeekBarCard`，入场逐根生长）；记一笔选中分类后展示「本月同类累计 / 占本月支出」进度条（`BillEditViewModel.refreshCategoryStats` 读当月真实账单）；轻确认弹窗换极光玻璃卡。
- **成功浮层错位修复**（`OverlayVerifyView`）：粒子层在 `WRAP_CONTENT` 悬浮窗里用 `MATCH_PARENT` 被量成整屏高，把成功卡顶到屏幕上方；改为卡片容器显式 `LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)` + `SparkleBurstView.onMeasure` 跟随卡片尺寸。
- **短信漏识别修复**（`BankSmsRule.kt`、`SmsCaptureParser.kt`、`AutomationSettingsViewModel.kt`）
  - 开关联动：单独开「短信识别」时自动联动打开「启用自动记账」，避免接收器被总开关静默拦截。
  - 白名单扩容：补广发 / 兴业 / 光大 / 华夏 / 北京 / 上海 / 宁波 / 浙商 / 渤海 / 恒丰 10 家短号；发件人 `+86 / 0086 / 86` 前缀归一；支持 `ICBC` / `CMBCHK` 等字母代码；`1069` 通道号仅正文点出银行名时放行。
  - 关键词：新增「动账 / 转支 / 代扣 / 扣费 / 划扣 / 取现 / 取款 / 付款 / 透支 / 预授权」，移除「积分」硬排除（信用卡消费常附积分）。
  - 金额：`labelledAmountRegex` 支持无小数与「元」后缀，新增 `yuanSuffixRegex` 兜底无标签的「xx 元」写法。
- **验证**：`SmsCaptureParserTest` 新增 6 例（动账金额、国家码前缀、1069 通道校验、新增银行短号与无小数金额、积分不误杀、元后缀兜底）；全量单测 894 例 0 失败 0 跳过；静态门禁 289/289；真机视觉与短信实机链路待安装后验证。

## v1.7.1

无障碍识屏可靠性修复（合并 `fix/accessibility-bill-detection`，5a68cf2），**数据库版本仍为 10**，界面 / 动效同 v1.7.0，识别 / 记账 / 备份逻辑未改。

- **扫描停摆**（`runtime/ScreenRecognitionScheduler.kt`、`service/PaymentAccessibilityService.kt`）：队列满时高优先级事件挤掉排队中的扫描后扫描标记未释放，后续扫描一直被拒；子任务取消可能让常驻协程退出。改为分别释放占位、隔离任务取消，旧会话结束回调不能关闭新会话。
- **重绑误报**（`permission/AccessibilityHealth.kt`、`permission/PermissionGuide.kt`、`runtime/AutomationRuntimeController.kt`、`service/A11yWatchdogService.kt`、`ui/settings/CaptureDiagnosticsViewModel.kt`）：服务初始化、截图可用性与学习缓存 / 指纹手势分开判断；解绑与进程启动留 15 秒重绑观察期；「恢复识屏」重新尝试初始化或补排扫描，用户已暂停时保持暂停；诊断文案去掉「系统撤销授权 / 被撤销 N 次」等无依据归因。
- **活动窗口隔离**（`capture/BillPagePolicy.kt` 新增、`service/PaymentAccessibilityService.kt`、`ui/quick/LightweightCapture.kt`、`ui/quick/QuickScreenCaptureRunner.kt`、`ui/quick/ShakeQuickAddService.kt`）：自动轮询 / 事件 / 重读只取活动窗口可见文本并核对事件包名与窗口编号；自绘页无根节点时仅当系统核实活动应用窗口与事件编号一致才允许截图 OCR 兜底；切窗口后丢弃过期结果；快捷识屏不再混合前后两页文字。
- **实付金额**（`ocr/PaidAmount.kt` 新增、`dedup/MoneyKey.kt`、`ocr/PaymentTextAnalyzer.kt`）：实付 / 实际支付 / 实际扣款等标签只绑定紧跟的数字（最多跨一个换行），解析与去重统一优先取明确实付；零实付或多笔不同实付不自动入账、不猜原价。
- **否定信号优先**（`capture/BillPagePolicy.kt`）：待付款 / 支付失败 / 已取消 / 聊天 / 通知栏 / 多笔列表等否定信号不能被付款结果类名或订单字段单独覆盖；标题晚于金额加载时不提前占用去重窗口；快捷入口缺凭据保留人工确认。
- **验证**：新增 `BillPagePolicyTest` / `PaidAmountTest` / `ReaderRecoveryTest` 共 10 例；JVM 全量 105 类 888 例通过（0 失败 0 跳过）；Android Lint 0 错误 / 82 警告；真机验收清单见 `docs/review/ACCESSIBILITY_RECHECK.md`（未连真机，待实测）。

## v1.7.0

极光玻璃界面改版（方案 B 落地），**数据库版本仍为 10**，识别 / 记账 / 备份逻辑未动。

- **全局极光背景**（`ui/common/CuteDecor.kt`、`ui/theme/Aurora.kt`）：奶油白 → 淡粉 → 淡紫三段底 + 4 团极光（`#FFC4D8` / `#D6C6FF` / `#AEEADE` / `#FFD9BB`）13~18s 漂移缩放 + 4 颗浮尘；深色主题深紫灰底 + 低透明极光；径向渐变到透明代替高斯模糊（API 26~30 零 RenderEffect 依赖）。
- **玻璃卡片**（`SoftCard`）：白到半透的斜向渐变（0.78 → 0.46 alpha）+ 1dp 高光白描边 + 2dp 抬升；深色主题半透明深紫底。
- **玻璃底栏**（`CuteBottomBar`）：悬浮胶囊（左右 14dp 间距、28dp 圆角、白底 0.76 alpha + 1dp 高光描边），内层 `NavigationBar` 关闭自带 inset 避免与 `navigationBarsPadding()` 叠加。
- **动效基础组件**（`ui/common/AuroraMotion.kt`、`ui/common/AuroraComponents.kt`）：`AnimatedMoney`（0..1 进度插值 Long 运算，避免 Float 分单位 > ¥16.7 万掉尾数，520ms）、`AuroraLinearProgress`（入场生长 720ms）、`AuroraRingProgress`（环形 900ms）、`Modifier.auroraSheen`（5.6s 斜向流光）、`rememberBounceScale`（spring 阻尼 0.45，峰值 1.06）、`AuroraSelectPill`（渐变选中胶囊）。
- **核心页面**：首页概览卡（流光 + 金额滚动）；预算页主卡改环形进度 + 超支预警条卡片 + 分类进度条生长；统计页环形图 900ms 扫过 + 排行占比条生长 + 净结余卡流光/滚动；「我的」主卡流光/滚动 + 占比条生长；记一笔类型 / 分类换胶囊、金额输入弹跳（`CuteAmountField`）。
- **识屏成功浮层**（`OverlayVerifyView`）：`showConfirm` 新增 `celebrate` 参数，成功卡 0.90 → 1 `OvershootInterpolator(1.35)` 回弹 + 新增 `SparkleBurstView`（14 颗粒子放射 620ms，原生 `ValueAnimator`，不依赖 Compose，悬浮窗结构不变）。
- **降级开关**：`AuroraEffects`（SharedPreferences `aurora_effects/enabled`，默认开）+ 设置页「外观 → 极光动效」；关闭后背景静态、动效直接落终态。
- **验证**：静态门禁见 Actions；JVM 全量单测以 Actions 结果为准；真机视觉走查未执行。

## v1.6.3

按 v1.6.2 功能审查清单 R01–R10 逐项整改；数据库版本 9→10（只新增 `recurring_templates` / `recurring_occurrences` 两张表及索引，不改既有表结构）。

- **备份与恢复（R01 / R02）**
  - 本地备份列表「恢复」直接走只读校验（`inspectBackup`），不再把绝对路径交给 ContentResolver 导入；路径必须位于应用私有 `backups/` 或 `backup_import/` 目录内。
  - 外部文件复制到独立临时目录 `backup_import/<uuid>/` 并保留原始文件名（`EncryptedFile` 以 `File.getName()` 为 AAD，旧版改名 `restored_...` 导致同一设备也解密失败）；校验失败 / 取消 / 恢复结束后 `discardImportedBackup` 清理临时副本。
  - 备份格式 v2：同一 Room 读事务生成一致快照；新增账单标签关联、退款、报销、债务与还款、分期与还款记录、年度预算、周期模板与发生记录，以及平台注册表、页面签名、未知页面、识别反馈、手动识屏页面、页面文字标注；新增附件清单（路径 / 存在性 / 大小）。
  - 恢复前校验：版本范围、主键重复、外键引用完整、每个账户 `balanceFen == initialBalanceFen + Σ流水净变动`；失败直接返回，不改数据库。
  - 恢复在单事务内执行，异常整体回滚；v1 旧包兼容——只替换原有 12 张表，v2 新增表保持现状并在确认框与恢复结果中列出 `preservedSections`。备份只支持当前安装环境恢复（换机 / 卸载重装无法解密），确认框与关于页、README 已同步说明。
- **账单编辑 / 删除与余额（R03）**：`updateWithBalanceTx` / `deleteWithBalanceTx` 在事务内读取旧账 + 条件写（影响行数必须为 1）+ 调整余额，冲突抛 `ConcurrentModificationException` 并映射为 `E_DB_CONFLICT`；`BillDao.update` 与 `deleteById` 返回受影响行数。
- **周期账单（R04）**
  - 新增 `RecurringTemplateEntity` / `RecurringOccurrenceEntity` / `RecurringDao` / `RecurringRepository(Impl)` / `RecurringSchedule`（纯本地日历推算）与 `Migration_9_10`（旧 `cycle_type != 0` 账单迁为停用模板）。
  - `BillEditViewModel.save()` 成功后调用 `syncFromBill`；0 表示无截止日期；编辑页补充周期说明。
  - `RecurringBillWorker` 改为调用 `generateDue`，扫描全部账本、按模板锚点补齐缺失日期、`(template_id, occurrence_date)` 唯一保证同日重跑不重复，生成账单 `cycleType=NONE`，失败写 `lastError` 并 `WorkResult.retry()`。
- **导入（R05 / R06 / R07）**
  - `DedupKey` 增加 `billType` 与 `accountTo`，`Bill.dedupKey().asString()`、`BillDao.findDuplicate`、预览与提交统一字段；`ImportRow.forcedKeep` 与自动 `duplicate` 分离，提交 / 批量写入不再二次吞掉手动保留行。
  - `BillValidation` 共享手动与导入校验；预览对转账缺目标 / 同账户 / 未解析账户报错不可导入。
  - 提交分类缓存键含账本 + 方向 + 规范化名称；批量写入返回 `BulkInsertOutcome`（已提交边界），`ImportReport` 增加 `failures`（带原始行号）与 `uncommittedRows`；`ImportViewModel.retryUncommitted()` 只重试未提交行，`confirmImport` 防整批重放；报告四类计数互斥且总和等于源行数（自检 `check`）。
- **编辑保留识别来源（R08）**：`BillEditViewModel` 保存旧账单时从 `originalBill` 复制不可编辑字段（`sourcePackage` / `ocrRawText` / `captureType` / `captureImagePath` / `ocrConfidence` / `createAt` / 标签等），`verifyStatus` 仅在原为 `AUTO_PASSED` 且用户主动编辑后更新为 `USER_CORRECTED`。
- **关键词分类（R09）**：`CategoryKeywordGuesser` 剥离导航文案、多字词计长度×2、单字计 1、首行商户 +2，并列最高返回 null。
- **导出（R10）**：新增纯函数 `ExportTableBuilder`；`ExportViewModel` 查询失败返回并设置 `error`，不调用 `writeTable`；空区间提示已导出 0 条；`ExportScreen` 展示错误。
- **测试**：新增 `RecurringScheduleTest`（10）、`BackupPayloadValidatorTest`（7）、`BillEditViewModelTest`（2），迁移 `docs/review/cases` 两项验收测试入常规源集并补强制保留端到端用例；全量 878 例通过。仍未执行的设备验证（Room 并发集成、真机备份往返 / 失败回滚、可控时钟 Worker）列在 `docs/review/README.md`。

## v1.6.2

微信转账截图兜底与打车订单分类修复，数据库结构未变（仍为版本 9）。

- **微信转账等自绘页读屏无文字时的截图 OCR 兜底**：
  - 新增 `CaptureChannels.accessibilityAttemptable()`：无障碍截屏只要「服务已连 + API 30+ + 开关开启 + 未熔断」就尝试 `takeScreenshot`，不再把 `serviceInfo.capabilities` 当硬门槛（旧版本升级 / 系统缓存旧 ServiceInfo 时该标记可能缺失，导致兜底永远不跑）；
  - `AccessibilityScreenshotSource` 对 capability 未注册 / 权限被收回的 `SecurityException` 给出可操作提示（到设置→无障碍把少花点儿关掉再打开一次）；
  - `CaptureChannels.unavailableSummary()` 汇总两条通道不可用的具体原因；`LightweightCapture` 失败时保留真实原因（`SECURE_WINDOW` / `BLACK_FRAME` / `NO_CHANNEL` / `CHANNEL_DISABLED` / `ACCESSIBILITY_NOT_CONNECTED`），不再一律压成 `OCR_EMPTY`，并在 Toast 里直接说明「截屏开关关了 / 会话失效 / 页面禁止截屏」；
  - 读屏无文字且两条通道都不可用时返回 `NO_CHANNEL`，摇一摇入口的「拉起媒体投影授权」兜底重新生效（旧版 reason 被压成 OCR 失败，授权引导永远不触发）；
  - 设置页无障碍截屏说明改为真实口径：默认开启，异常自动熔断可在自检页恢复。
- **打车订单归「交通」而非「其他支出」**：
  - 新增纯函数 `CategoryKeywordGuesser`：按页面文字（商户 / 用途 / 原文）粗归类为交通 / 餐饮 / 购物 / 娱乐 / 医疗 / 生活，再对应用户现有分类名；交通词表补齐滴滴 / 打车 / 出租 / 网约车 / 顺风车 / 出行 / 高德 / 花小猪 / 曹操 / 首汽 / T3出行 / 神州专车 / 阳光出行 / 享道 / 如祺 / 快车 / 专车 / 拼车 / 地铁 / 公交 / 高铁 / 火车 / 加油 / 停车 / 航空 / 机票 / 高速 / 过路费 / ETC / 共享单车 / 哈啰 / 青桔；
  - `CaptureCoordinator` 在规则命中（`categoryId>0`）之后、标签 / 默认分类之前接入关键词归类——种子通用规则（滴滴 / 高德 / 美团…）的 `categoryId` 都是 0 不参与规则命中，旧版自动识屏因此直接落到默认「其他支出」；
  - `AutoRecordUseCase` 改与自动识屏共用同一份词表，消除两套分类词表漂移。
- **测试**：新增 `CategoryKeywordGuesserTest` 6 例，全量 843 例通过；静态门禁 281/281。

## v1.6.1

服务稳定性整改 + Lint 清理，**不靠加保活频率、不靠无限重启**，数据库结构未变（仍为版本 9）。

- **进程退出诊断**：新增 `ProcessExitDiagnostics`，Android 11+ 读取 `getHistoricalProcessExitReasons()` 并分类为 Java 崩溃 / Native 崩溃 / ANR / 低内存回收 / 用户主动停止 / 自身退出 / 权限变化 / 应用更新 / 初始化失败 / 系统信号 / 依赖终止 / 冻结 / 未知；记录进程名、PID、退出时间、reason/status、importance、PSS/RSS（KB）、版本与本次进程启动时间；历史记录去重；用单调时钟算进程年龄；Android 8~10 无系统记录时如实说明原因未知，不再把心跳中断说成「被系统杀死」。
- **统一故障时间线**：新增 `FaultTimeline`（进程启动、无障碍授权变化、系统绑定 / 解绑、初始化开始 / 完成 / 失败、扫描开始 / 停止、识屏失败、前台服务启动 / 停止、恢复请求 / 结果、上次进程退出），48KB / 400 行上限，写入前脱敏。
- **运行时状态模型**：新增 `AutomationRuntimeController` + 纯函数 `RuntimeStateReducer`：9 个维度（用户开启、系统授权、已绑定、初始化完成、初始化失败、退避、用户暂停、前台服务、OCR 可用、页面可读）汇总为 10 个显示态；`BOUND` 与 `READY` 分离，`onServiceConnected` 不再在初始化未成功时报告恢复；旧会话异步结果不得提交账单（每次连接生成 sessionId / generation）。
- **识屏统一调度**：新增 `ScreenRecognitionScheduler`：有界队列（16）、重复事件合并、优先级（支付事件 HIGH）、并发上限（2 worker + OCR 信号量 1）、主动扫描单飞、事件节流、旧页面任务作废、单任务超时、队列 / 耗时 / 失败统计；状态机与去重段加锁；`scheduleResultRetry` 不再在主线程 Handler 读节点；`AccessibilityNodeInfo` / `Bitmap` 在异常 / 取消 / 超时路径释放。
- **恢复协调**：新增 `ServiceRecoveryCoordinator` + 纯函数 `RecoveryPolicy`：开机 / 闹钟 / Worker / 用户操作统一入口，5 秒去重，指数退避 1m→5m→15m→30m→60m 最多 6 次，区分后台启动受限 / 通知异常 / 依赖初始化失败 / 服务崩溃；启动失败**不再自动关闭用户自动化开关**；`START_REQUESTED` 不等于进入前台，需前台确认；用户主动停止后不自动重启；`stopService` 与 `ACTION_STOP` 语义区分。
- **无障碍与权限**：停用 `WRITE_SECURE_SETTINGS` 自动摘除 / 写回无障碍组件（`tryRestore` / `tryRebind` 标记弃用、恒 false，仅保留诊断）；新增 `AccessibilityStateClassifier` 13 类细分情境与精确组件匹配；只有 `READY` 才撤掉异常提示；授权变化等待 15 秒系统重绑宽限；前台服务改为轻量纯文本通知先行、重量级通知下沉 IO，失败返回 `START_NOT_STICKY`。
- **数据库安全（P0）**：`CrashGuard` 删除按 SQLite / Room / corrupt 等关键词自动搬库与重建；新增 `DatabaseErrorClassifier` 按异常类型 / SQLite 错误码分类（损坏 / 密钥或格式 / 迁移 / 磁盘满 / 锁定 / IO / SQL 错误 / 未知）；崩溃日志只记录待用户确认的恢复请求；新增 `backupDatabase`（db + WAL + SHM + journal 整组复制并校验长度）与 `performConfirmedRecovery`（先备份，成功后整组移走）；主界面新增确认弹窗，用户明确确认才执行，取消则不改任何文件。
- **自检页与 UI**：简单状态卡（运行正常 / 正在连接 / 等待授权 / 识屏已暂停 / 识屏服务失效 / 服务暂时不可用）+ 最近一次识屏 + 上次进程退出原因 + 非 READY 时「恢复识屏」按钮；高级诊断折叠区（PID、会话 ID、队列长度、任务数、OCR 成败、时间线、系统退出记录、崩溃栈）一键复制；崩溃弹窗与退出原因弹窗改用系统退出记录优先的文案。
- **Lint 清理（12 项既有错误）**：通知投递统一走 `NotifyGuard.safeNotify`（Android 13+ 显式检查 `POST_NOTIFICATIONS`）；Manifest 移除签名级 `BIND_NOTIFICATION_LISTENER_SERVICE` / `BIND_ACCESSIBILITY_SERVICE` 的 `uses-permission`（仅保留在 service 的 `android:permission`）并声明 `android.hardware.telephony` 非必需；主题 `windowLightNavigationBar` 标注 `tools:targetApi="27"`；`AutoBackupWorker` / `RecurringBillWorker` 改用 `isSuccess` 属性避免 `RestrictedApi` 误报。
- **测试**：新增 6 个测试文件 59 例（`ProcessExitClassifierTest` 12、`RuntimeStateReducerTest` 9、`SchedulerPolicyTest` 15、`RecoveryPolicyTest` 7、`AccessibilityStateClassifierTest` 8、`DatabaseErrorClassifierTest` 8）；全量 837 例通过；静态门禁 281/281。
- 说明：真机 ROM 实测与长时间稳定性测试尚未执行，详见 `deliverables/SERVICE_DEVICE_QA.md`。

## v1.6.0

- 修复支付宝同一笔订单在「支付页面 / 支付成功页 / 账单详情页」各记一次：
  - 新增 `PaymentEntryGuard`：无完成态证据但含「确认付款 / 立即支付 / 付款方式 / 收银台」等收银台字段的页面不提交（节点读屏、截图 OCR、重试链统一在 `submitCapture` 拦截，`CaptureCoordinator` 入口再兜一层）。
  - 新增 `PaymentOrderSession`：收银台（ENTRY）记录新一轮付款起点；同一付款 App 在两次收银台之间同金额只提交一次（10 分钟窗口），覆盖「成功页 → 几分钟后点开账单页」超出旧 12s / 60s 静默期的情况；不同金额或新一轮收银台后正常放行。
  - `DuplicateDetector.isSameOrderAcrossPages`：库级跨页同单去重（同账本 + 同付款 App 包名 + 同金额 + 同收支类型，±10 分钟窗口），`CaptureCoordinator` 去重分支接入；新一轮收银台之后创建的旧账单不再参与拦截。
- 修复「软件被系统杀死后无障碍开关仍开着但功能不可用、没有任何提示」：
  - `PaymentAccessibilityService` 每 30 秒写存活心跳 `last_heartbeat_at`；
  - `PermissionGuide.isAccessibilityEnabledButDead()`：开关开着 + 曾经连上过 + 当前进程未绑定 + 已过 15 秒启动宽限期；
  - `A11yWatchdogService.checkNow` 在「开关开着但服务失效」时尝试 `AccessibilityHealth.tryRebind` 自动重绑，并推送通知 + 发布全局弹窗（10 分钟节流）；服务重连后 `onRestored` 清节流并撤掉提示；
  - `AccessibilityHealth.detect` 的 unbound 判据加入进程年龄，标题 / 文案改为「无障碍开关还开着，但服务已失效」；
  - `MainActivity` 展示异常前只在「开关开着且服务已绑定」时才丢弃；`onResume` 宽限期后再复查一次；摇一摇与主动识屏入口同样识别服务失效并明确提示。
- 重做支出 / 收入统计页：
  - `PieChartView` 改为环形图（浅色底轨、扇区间细缝、圆心显示总额 / 笔数），`ChartPalette.colorAt` 统一扇区与排行配色；
  - `CategoryPieTab` 顶部展示类别数 / 笔数徽标与「最大项」条，排行行 `PieRankRow` 使用同款分类色点与占比条，并显示金额、百分比、笔数；
  - 保留 `rememberGraphicsLayer` 整块截图与扇区 / 排行点击下钻。
- 单测新增：`PaymentOrderSessionTest`（7 例）、`PaymentEntryGuardTest`（5 例）、`DuplicateDetectorTest` 跨页同单回归（4 例）。
- 数据库结构未变（仍为版本 9）；关于页、README、Release 正文同步到 v1.6.0。

## v1.5.9

- 修复统计页趋势图柱状 / 折线切换无反应：`AndroidView` 的 factory 不随 `mode` 重建导致永远停在 `BarChart`；改用 `key(mode)` 在切换时创建对应类型图表（`LineChart` / `BarChart`）。
- 统计页「自定义」时间范围可用了：点击弹出 `CustomRangeDialog`，开始 / 结束日期支持文本输入 `yyyy-MM-dd` 或系统日历选择；校验格式与先后顺序，按跨度自动选天 / 周 / 月粒度。
- 饼图截图改为整块带页面底色：`CategoryPieTab` 用 `rememberGraphicsLayer` 录制「饼图 + 排行」滚动内容整列导出；饼图从 MPAndroidChart 改为纯 Compose Canvas 绘制（`PieChartView`），保留点击扇区下钻。
- 重选饼图配色：`ChartPalette.colors` 改用 Tailwind CSS v3 500 档（rose / indigo / teal / amber / fuchsia / sky / orange / violet / emerald / cyan / pink / blue / lime），趋势图改用 `expenseColor` 珊瑚红 / `incomeColor` 青绿。
- 彻底下线标签功能：删除 `TagManageScreen` / `TagManageViewModel`、`Screen.Tags`、我的页标签管理入口、统计页「标签统计」页签、账单编辑标签选择、导出 `tags` 字段、导入 `TAG_NAMES`；Migration 8→9 清空 `tags`、`bill_tag_cross_ref` 并把 `bills.tag_ids_json` 重置为 `[]`（数据库版本 8→9）。
- 修复普通支出被识别成收入：`TransferIncomeGuard` 的 `INCOME_HINTS` 去掉「付款方 / 到账金额 / 入账金额 / 收款提醒 / 收款通知」等宽泛字段；新增 `EXPENSE_STRONG_HINTS`（支付成功 / 付款成功 / 已支付 / 扣款成功 / 消费成功 …）优先返回 `EXPENSE` 否决 `looksLikeIncome` 误报；提现 / 充值 / 余额宝等 `NEUTRAL_HINTS` 不覆盖；四个方向汇流点同步支持 `EXPENSE` 分支；单测补 5 例。
- 错误 / 提示卡片右上角将装饰 ✦ 改为可点击的 ✕ 关闭按钮；时长整体缩短（成功 2.2s / 可纠正 4.5s / 纯提示 2.0s / 确认 6.0s），各处错误提示 4~4.5s 收到 2.6~3.2s。
- 关于页、README、Release 正文同步到 v1.5.9。

## v1.5.8

- 修复点底栏偶发闪退：系统清后台后恢复、Navigation 图未就绪时 `NavGraph.findStartDestination()` 对空序列调 `last()` 抛 `NoSuchElementException`；改为直接用已知的 `startDestination` 字符串路由 `popUpTo`，不读图内部状态，外层 try/catch 兜底。
- 修复支付宝转账收款被记成支出：冻结词表 `directionOf` 转出优先（「转账成功」是中性词），新增纯函数 `TransferIncomeGuard` 按收款方视角结构词（收款成功 / 已存入余额 / 付款方 / 收到转账 …）覆盖方向；付款方视角词命中或双方视角共存时不覆盖，保持原判。接入 CaptureCoordinator / LightweightCapture / LearnedAutoCaptureUseCase / NotificationCaptureParser 四个方向汇流点，并补 9 个 JVM 用例。
- 修复标注偶发保存失败：截图 OCR 兜底路径 `pagePackage` 为空导致 `save()` 直接 return false；用固定哨兵 `ANONYMOUS_PACKAGE` 兜底（save / findForPage / rememberPurpose 同口径），空选时给出明确提示。save 外层加异常兜底。
- 修复「被系统杀死」误报：心跳原受 `isScreenInteractive()` 门控，整夜息屏一次都不写，3 分钟超时后次日冷启动必然误报。心跳改为常写（SharedPreferences.apply 异步、开销可忽略），`STALE_MS` 从 3 分钟提到 10 小时只捕获真·整夜未活动；更新心跳单测（新增「整夜不误报」用例）。
- 关于页更新介绍精简为「最新小版本 + 大版本里程碑」（v1.5 / v1.4 / v1.3 / v1.2 / v1.0-1.1），不再逐版堆列表。
- 数据库结构未变（仍为版本 8）。

## v1.5.7

- 修复 v1.5.6 的关键缺陷：位置先验与用途反向词库原为纯进程内存、重启即清，无法「逐渐优化」。新增 `PageTextAnnotationUseCase.rebuildRuntimeCache()`，App 冷启动时从已落库 `page_text_annotations` 重建这两层学习成果。
- 位置不新增数据库字段：由落库的 `amount_line / purpose_line / remark_line` 在 `raw_text` 中的行号用 `indexOf` 反推（纯函数 `restoreLineRoles`，含空串守卫避免误标首行）。
- 用途词库从落库的 `purpose_line`（用途文字行）+ `remark_line`（备注 / 商品行）+ `purpose_tag_name`（分类）重建，重启后仍能反查用户教过的词。
- 修复 `normalizeLine` 不支持拼接串导致备注 / 商品多选落库为空的 bug：新增 `normalizeLineList`（逐段校验、保序去重），save 时商品行并入 `remark_line` 持久化。
- 数据库结构未变（仍为版本 8）。

## v1.5.6

- 标注页从「逐行贴标签」改为「按数据库关键字段选行」：金额、用途文字、商品、备注、用途分类、收支方向分组展示，每行标注屏幕位置。
- 商品与备注支持多选（按勾选顺序拼接），金额 / 用途文字 / 用途分类 / 收支方向单选。
- 位置辅助识别：标注时记住每行对应的字段，页面文案微调、原文对不上时按位置兜底抽取。
- 用途识别新增文字双向优化：`PurposeTagResolver.matchBidirectional` 把正向分类名匹配与反向「用户标注过的用途词反查原文」两路加权投票；自动入账链路消费双向匹配，旧单向 `match` 语义保留。
- 数据库结构未变（仍为版本 8）。

## v1.5.5

- 统计 → 其他支出明细新增「自动分类」：按当前学到的页面标注、历史同类（同商户历史分类）、关键词规则和分类名称重新识别之前未识别到的用途。
- 识别结果逐条列出，可单条取消错误建议；确认后应用并写回页面标注（记住用户标注），下次同页面识屏与后续自动分类继续沿用。
- 剩余未识别到用途的账单支持多选后快速添加到同一用途，并同样学习为页面标注与历史样本。
- 用途选择面板支持「＋ 新建用途」：现场创建本账本没有的支出分类并直接归类，同名分类自动复用。
- 报销管理列表新增勾选与「快速操作」：按整时间段（今日 / 本周 / 本月 / 全部）、整用途快速圈选，批量标记已提交 / 已到账 / 驳回 / 删除；列表行展示用途与发生时间。
- 数据库结构未变（仍为版本 8）。

## v1.5.4

- 标注页用途改为软件里已有的支出分类，可现场新增；页面认不出用途时按标注分类归类。
- 编辑页金额候选只保留数值，识别成 `-5.95` 的负数去掉符号后可直接填入。
- 主动识屏改用「上级页 + 当前页」联合指纹判定，同一个通用页在不同入口不再混为一类；内容大部分对得上才自动判定。
- 抖音推荐 / 关注 / 同城等视频流页面按结构判据整轮跳过，别人晒的订单截图不会自动记账；自己的订单详情页不受影响。
- 后台被系统静默杀死后再打开会明确提示并当场复查无障碍，不需要用户强杀重进。
- 数据库结构未变（仍为版本 8）。

## v1.5.3

- 编辑备注时识屏文字可多选，点选顺序即拼接顺序。
- 订单用途识别接入用户自建用途标签：标注优先 → 标签名匹配 → 同标签历史分类 → 关键词 → 默认 / 其他。
- 标注页显示当前账本的用途标签，可现场新建并选中；选中结果写进标注导出（schemaVersion 2）。
- Migration 7→8 只加两列，旧数据不动。

更早版本（v1.5.2 及以下）的变更见 [GitHub Releases](../../releases)。

---

## 能力边界（如实说明）

标准 Android 沙盒内**做不到**以下能力，本项目未实现，也不宣称支持：

- **强杀后无条件自启动**：Android 3.1+ 系统限制，只能引导用户加入厂商电池白名单，无法保证 100% 存活。
- **锁屏界面直接识别并自动付款**：标准 API 无法读锁屏界面内容，只能读锁屏通知。
- **iOS 上的所有后台自动化能力**：沙盒隔离，完全不可行（本项目仅 Android）。
- **抖音免密支付的「真无感」实时检测**：当无通知、无 UI、无短信时，标准 Android 没有任何全局交易事件可供监听。本项目通过「读屏 + 通知 + 银行短信 + 快捷补记」四路兜底，**存在延迟与漏记可能**。

任何声称「全自动无感记账」的宣传在这个技术前提下都不成立。上述降级方案已在设置页以固定文案如实告知用户。

---

## 已知限制与注意事项

- 发布包是 **Release 构建**（`debuggable=false`，固定密钥签名，R8 未开启）；资产名仍叫 `bookkeeper-debug.apk` 是为了让 App 内检查更新能找到附件，内容不是 debug 包。
- 四路自动捕获依赖用户主动授予对应权限，不同厂商 ROM 的后台保活策略不同，实际效果因机型而异；真机自检清单见 [05_QA_SELF_CHECK.md](05_QA_SELF_CHECK.md)。
- 部分国产 ROM 即使授予全部权限，系统仍可能拒绝悬浮窗显示、后台常驻或通知常驻；此时请改用「记一笔」快捷补记。
- XLSX 导入使用 POI DOM 方式 + 10 MB 文件上限，超大文件真流式（SAX）解析未实现。
- 自动备份为本地文件，未接入云端同步。

---

## 构建信息

- **构建方式**：GitHub Actions 云端自动构建（`.github/workflows/android.yml`）。
- **触发条件**：每次 push 到 `main` 分支或手动 workflow_dispatch。
- **验证**：CI 每次执行 `assembleRelease`、`testReleaseUnitTest` 与静态一致性检查（`python3 scripts/verify_v1_4_2.py`）；具体用例数以关联 Actions run 的 artifact 名为准。
- **源码**：<https://github.com/GT-l/bookkeeper-app>。

## 反馈

使用中遇到问题，欢迎在仓库提交 Issue，附上机型、Android 版本与复现步骤。
