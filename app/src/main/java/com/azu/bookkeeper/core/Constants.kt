package com.azu.bookkeeper.core

/** 全局常量：数据库、DataStore、导入批处理、自动化默认值。 */
object Constants {

    // ---------- 数据库 ----------
    const val DATABASE_NAME = "bookkeeper.db"
    /**
     * v1.4.0 从 2 → 3：Migration_2_3 新建 platform_registry / page_signatures / unknown_pages
     * 三张表（PlatformRegistry + PageSignature + UnknownPage 新架构）。
     * 只加表，不改既有表结构，用户已有账单完全不受影响。
     *
     * v1.4.2 从 3 → 4：Migration_3_4 新建 recognition_feedback 表，持久化误报反馈（按
     * page_hash / signature_id / event_time 建索引，刻意不存 textPreview：隐私 + 体积）。
     * 同样只加表，不改既有表结构。
     *
     * v1.4.3 从 4 → 5：Migration_4_5 给 bills 增加 source_package 列（默认空串），
     * 让首页「又记错了！」能对齐识屏入账时的页面指纹；不重建表、不动既有列。
     *
     * v1.4.4 不涉及数据库结构：确认弹窗的负反馈复用 recognition_feedback，
     * 通知栏一键识屏复用现有账单 / 识屏表。
     *
     * v1.4.5 同样不涉及数据库结构：只把通知栏一键识屏从透明 Activity 改到
     * 常驻前台服务，先等通知栏收起再识屏。
     *
     * v1.4.6 同样不涉及数据库结构：只调整通知栏识屏的等待策略，并为这条路径
     * 增加窗口级 / 节点级可见性过滤。
     *
     * v1.5.0 从 5 → 6：Migration_5_6 只新建 manual_capture_pages 表，
     * 记录「用户手动识屏的页面指纹 + 次数」，用于学习后在原页面自动触发记账。
     * 不改既有列、不重建表，账单与反馈数据完全不受影响。
     * v1.6.3 从 9 → 10：Migration_9_10 新建 recurring_templates / recurring_occurrences，
     * 把周期模板与发生账单分离（R04）；旧周期账单迁为 disabled 模板，不改 bills 结构。
     */
    const val DATABASE_VERSION = 10
    const val DATABASE_KEY_PREF = "bk_db_key_prefs"
    const val DATABASE_KEY_ENTRY = "passphrase"

    // ---------- DataStore ----------
    const val SETTINGS_DATASTORE = "bookkeeper_settings"
    const val AUTOMATION_DATASTORE = "automation_settings"

    // ---------- 文件目录 ----------
    const val DIR_CAPTURES = "captures"
    const val DIR_BACKUPS = "backups"
    /** R01：外部备份文件先复制到独立临时目录并保留原文件名（EncryptedFile 以文件名为 AAD）。 */
    const val DIR_BACKUP_IMPORT = "backup_import"
    const val DIR_IMPORTS = "imports"
    const val MAX_IMPORT_FILE_BYTES = 10L * 1024L * 1024L

    // ---------- 导入 / 批量 ----------
    const val IMPORT_BATCH_SIZE = 500
    const val MAX_TAGS_PER_BILL = 10
    const val MAX_IMAGES_PER_BILL = 9

    // ---------- 自动化默认值 ----------
    const val DEFAULT_OCR_THRESHOLD = 0.75f
    const val MIN_OCR_THRESHOLD = 0.5f
    const val MAX_OCR_THRESHOLD = 0.95f
    const val CAPTURE_DEBOUNCE_MS = 1500L
    const val SERVICE_RESTART_INTERVAL_MIN = 15L

    /** 短信源容差去重窗口（秒），DataStore 可配 0~600；仅短信源启用。 */
    const val SMS_DEDUP_TOLERANCE_SEC = 180L

    /**
     * v1.4.7+（短信暂存）：短信自动入账阈值上限。
     * 短信是银行下发的**结构化摘要**（无 OCR 误差），但商户常是「银行扣款-XX」兜底串、
     * 分类规则命中不了，六因子里分类项 0 分 → 典型得分 0.725，卡在默认 0.75 之下，
     * 每笔都转人工校对、不写库。短信源封顶 0.70：比用户可配阈值更宽松，但仍高于
     * MIN(0.5)，字段缺失 / 去重 / 自适应闸门照常拦，不会放进明显的脏数据。
     */
    const val SMS_AUTO_THRESHOLD_CAP = 0.70f

    /**
     * 支付类 + 消费类应用包名白名单，T5 的读屏 / 通知捕获共用。
     *
     * v1.3.40：新增消费 App（美团、饿了么、滴滴、高德、携程、肯德基）。
     * 这些 App **自己不做支付**——下单后调起微信/支付宝/云闪付扣款，再回到消费 App 的
     * 「订单详情页」展示金额、订单号、商户、支付状态一整套信息。识别链路与支付 App 不同：
     * - 入口不是「支付确认页」而是「订单详情页」，识别锚点是订单号 + 金额 + 已完成状态
     * - 去重依赖 AmountTimeDedup（金额+秒级时间）与支付 App 成功页自动对齐，避免两边都记
     * 详见 PaymentScreenRecognizer / ConsAppOrderRecognizer / AmountTimeDedup 注释。
     */
    val PAYMENT_PACKAGES = listOf(
        // —— 支付 App ——
        "com.tencent.mm",
        "com.eg.android.AlipayGphone",
        // v1.3.8：云闪付——市面记账 App 的三大主力场景之一，之前完全不在白名单
        "com.unionpay",
        "com.chinapay.pay",
        "com.icbc",
        "com.ccb",
        "com.android.bankccc",
        // 抖音免密支付（T6：packageName + 种子规则，不新增 captureType 枚举）
        "com.ss.android.ugc.aweme",
        // —— v1.3.40：消费 App（订单详情页识别链路） ——
        "com.sankuai.meituan",          // 美团主 App
        "com.sankuai.meituan.takeoutnew", // 美团外卖（独立 App）
        "me.ele",                        // 饿了么
        "com.sdu.didi.psnger",           // 滴滴出行（乘客端）
        "com.autonavi.minimap",          // 高德地图（内含高德打车）
        "ctrip.android.view",            // 携程
        "com.yek.android.kfc.activitys", // 肯德基
        "com.taobao.taobao", "com.tmall.wireless", "com.jingdong.app.mall",
        "com.xunmeng.pinduoduo", "com.alibaba.wireless", "com.taobao.idlefish",
        "com.achievo.vipshop", "com.xingin.xhs", "com.smile.gifmaker"
    )

    /**
     * 支付完成态关键词（兼容旧调用点）。
     * v1.3.0 起实际判定统一走 `PaymentScreenRecognizer`（分平台词表 + Activity 类名），
     * 这里保留并补齐常见变体，避免其它模块仍按旧常量判断时漏词。
     */
    val PAYMENT_SUCCESS_KEYWORDS = listOf(
        "支付成功", "付款成功", "交易成功", "转账成功", "已支付", "支付完成",
        "扣款成功", "支付已完成", "付款完成", "已付款", "支付完毕", "成功支付",
        "微信支付", "已完成", "已存入对方零钱", "转账已发出", "已收款"
    )

    /**
     * 捕获 / 记账来源字符串协议（T5/T6/T7 消费）。
     * 与 BillSource 的 code 并列：sms / douyin / quick_manual 为本次新增预留，
     * 其中 douyin 是捕获渠道标识（走 packageName + 种子规则），不落为 BillSource 枚举值。
     */
    object CaptureSources {
        const val MANUAL = "manual"
        const val IMPORT = "import"
        const val AUTO_CAPTURE = "auto_capture"
        const val SMS = "sms"
        const val DOUYIN = "douyin"
        const val QUICK_MANUAL = "quick_manual"

        val ALL: List<String> = listOf(MANUAL, IMPORT, AUTO_CAPTURE, SMS, DOUYIN, QUICK_MANUAL)
    }

    // ---------- 通知渠道 ----------
    const val CHANNEL_AUTO_CAPTURE = "channel_auto_capture"
    const val CHANNEL_VERIFY = "channel_verify"
    const val CHANNEL_REMINDER = "channel_reminder"
    /** v1.3.8：识屏不可用提醒（非常驻，恢复后自动撤掉）。 */
    const val CHANNEL_CAPTURE_HEALTH = "channel_capture_health"

    /** 静态快捷方式 / 小组件跳转时携带的 intent extra，用于打开表单预填。 */
    const val EXTRA_QUICK_ADD = "com.azu.bookkeeper.extra.QUICK_ADD"

    /** 低置信度校对通知 → MainActivity → BillEdit 的预填 JSON extra。 */
    const val EXTRA_VERIFY_PREFILL = "com.azu.bookkeeper.extra.VERIFY_PREFILL"

    /** 自动化通知 ID 与前台服务 ID。 */
    const val FOREGROUND_SERVICE_ID = 1001
    const val VERIFY_NOTIFICATION_ID = 1002
    const val AUTO_BILL_NOTIFICATION_ID = 1003
    /** v1.3.8：识屏不可用提醒（与 1004「自动化已关闭」区分开，便于用户单独关掉）。 */
    const val CAPTURE_HEALTH_NOTIFICATION_ID = 1005
}
