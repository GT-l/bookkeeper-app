#!/usr/bin/env python3
"""v1.4.2 静态一致性测试：PlatformRegistry + PageSignature 白名单架构。

覆盖：版本号同步、Migration 2→3、3 Entity/3 DAO 注册、Pipeline 四道闸门、
全局黑名单、PageSignatureMatcher forbidden→required_all AND、PipelineParser
体系、TransactionValidator、种子签名 verified=false/autoCommit=false、
冻结文件 PaymentScreenRecognizer SHA 不变、旁路 Pipeline 调用在 classify 之前。
"""
import os, sys, re, hashlib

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

def sha256(path):
    return hashlib.sha256(read(path).encode("utf-8")).hexdigest()

# ============================================================
# 0. 冻结文件 PaymentScreenRecognizer SHA 钉住（v1.3.40 不变）
# ============================================================
_FREEZE = "app/src/main/java/com/azu/bookkeeper/automation/capture/PaymentScreenRecognizer.kt"
_FREEZE_SHA_EXPECTED = "a3ed66f6ba4968407e4555c9f36c15972b426490bf6682183ffd8c0cc93cef5a"
_freeze_sha = sha256(_FREEZE)
check("T-FROZEN-01 PaymentScreenRecognizer SHA 钉住", _freeze_sha == _FREEZE_SHA_EXPECTED,
      f"expected {_FREEZE_SHA_EXPECTED}, got {_freeze_sha}")

# ============================================================
# 1. 版本号 / Migration 同步
# ============================================================
gradle = read("app/build.gradle.kts")
workflow = read(".github/workflows/android.yml")
constants = read("app/src/main/java/com/azu/bookkeeper/core/Constants.kt")
db = read("app/src/main/java/com/azu/bookkeeper/data/local/db/BookkeeperDatabase.kt")
db_module = read("app/src/main/java/com/azu/bookkeeper/core/di/DatabaseModule.kt")
migrations_kt = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migrations.kt")

check("T-VER-01 versionCode 80", "versionCode = 80" in gradle)
check("T-VER-02 versionName 1.7.10", 'versionName = "1.7.10"' in gradle)
check("T-VER-03 Release tag v1.7.10", "tag_name: v1.7.10" in workflow)
check("T-VER-04 Release name 1.7.10", "少花点儿 v1.7.10" in workflow)
check("T-VER-05 DATABASE_VERSION 10", "DATABASE_VERSION = 10" in constants)
check("T-VER-11 Migration 7→8 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_7_8.kt"))
m78 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_7_8.kt")
check("T-VER-12 Migration 7→8 只加用途标签两列",
      "ADD COLUMN purpose_tag_id" in m78 and "ADD COLUMN purpose_tag_name" in m78
      and "DROP TABLE" not in m78)
check("T-VER-13 Migration 7→8 已注册", "MIGRATION_7_8" in db_module)
check("T-VER-14 Migration 8→9 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_8_9.kt"))
m89 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_8_9.kt")
check("T-VER-15 Migration 8→9 清空标签数据且已注册",
      "DELETE FROM tags" in m89 and "DELETE FROM bill_tag_cross_ref" in m89
      and "tag_ids_json = '[]'" in m89 and "MIGRATION_8_9" in db_module)
check("T-VER-06 Migration 2→3 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_2_3.kt"))
check("T-VER-07 Migration 4→5 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_4_5.kt"))
check("T-VER-08 Migration 5→6 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_5_6.kt"))
m56 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_5_6.kt")
check("T-VER-09 Migration_5_6 只新增 manual_capture_pages",
      "CREATE TABLE IF NOT EXISTS manual_capture_pages" in m56
      and "ALTER TABLE" not in m56 and "DROP TABLE" not in m56)
check("T-VER-10 Migration_5_6 已注册",
      "MIGRATION_5_6" in db_module and "MIGRATION_5_6" in read(
          "app/src/main/java/com/azu/bookkeeper/core/di/DatabaseModule.kt"))

check("T-VER-16 Migration 9→10 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_9_10.kt"))
m910 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_9_10.kt")
check("T-VER-17 Migration 9→10 只新增周期模板/发生记录且已注册",
      "CREATE TABLE IF NOT EXISTS recurring_templates" in m910
      and "CREATE TABLE IF NOT EXISTS recurring_occurrences" in m910
      and "ALTER TABLE" not in m910 and "DROP TABLE" not in m910
      and "MIGRATION_9_10" in db_module)
check("T-163-R02 备份快照版本 2 且覆盖财务关联表",
      "BACKUP_VERSION = 2" in read("app/src/main/java/com/azu/bookkeeper/data/repository/BackupRepositoryImpl.kt")
      and "refunds" in read("app/src/main/java/com/azu/bookkeeper/data/repository/BackupRepositoryImpl.kt")
      and "validate(payload" in read("app/src/main/java/com/azu/bookkeeper/data/repository/BackupRepositoryImpl.kt"))
check("T-163-R01 外部备份保留原文件名并支持丢弃临时副本",
      "discardImportCandidate" in read("app/src/main/java/com/azu/bookkeeper/data/local/file/EncryptedFileDataSource.kt")
      and "discardIncomingBackup" in read("app/src/main/java/com/azu/bookkeeper/data/local/file/BackupDataSource.kt"))
check("T-163-R04 周期模板/发生记录与仓储已接线",
      "RecurringTemplateEntity" in read("app/src/main/java/com/azu/bookkeeper/data/local/db/BookkeeperDatabase.kt")
      and "syncFromBill" in read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditViewModel.kt"))
check("T-163-R08 编辑账单保留识别上下文",
      "originalBill" in read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditViewModel.kt")
      and "sourcePackage" in read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditViewModel.kt"))
check("T-163-R09 分类关键词剥离导航文案",
      "CHROME_PHRASES" in read("app/src/main/java/com/azu/bookkeeper/automation/classify/CategoryKeywordGuesser.kt"))
check("T-163-R10 导出查询失败不写表",
      "ExportTableBuilder" in read("app/src/main/java/com/azu/bookkeeper/ui/export/ExportViewModel.kt")
      and os.path.isfile("app/src/main/java/com/azu/bookkeeper/ui/export/ExportTable.kt"))

m23 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_2_3.kt")
check("T-MIG-01 Migration_2_3 创建 platform_registry",
      "CREATE TABLE IF NOT EXISTS platform_registry" in m23 or "CREATE TABLE platform_registry" in m23)
check("T-MIG-02 Migration_2_3 创建 page_signatures",
      "CREATE TABLE IF NOT EXISTS page_signatures" in m23 or "CREATE TABLE page_signatures" in m23)
check("T-MIG-03 Migration_2_3 创建 unknown_pages",
      "CREATE TABLE IF NOT EXISTS unknown_pages" in m23 or "CREATE TABLE unknown_pages" in m23)
check("T-MIG-04 Migration 2→3 已被 DatabaseModule 引用",
      "MIGRATION_2_3" in db_module)
check("T-MIG-05 Migration 2→3 注册到 BookkeeperDatabase",
      "MIGRATION_2_3" in db_module and "addMigrations" in db_module)
check("T-MIG-06 Migration 2→3 被 DatabaseModule 引用",
      "import com.azu.bookkeeper.data.local.db.MIGRATION_2_3" in db_module)

# ============================================================
# 2. 3 Entity + 3 DAO 注册
# ============================================================
for ent in ["PlatformEntity", "PageSignatureEntity", "UnknownPageEntity"]:
    fname = f"app/src/main/java/com/azu/bookkeeper/data/local/db/entity/{ent}.kt"
    check(f"T-ENT-{ent} 文件存在", os.path.isfile(fname))
    content = read(fname)
    check(f"T-ENT-{ent} @Entity 注解", "@Entity" in content)

for dao in ["PlatformRegistryDao", "PageSignatureDao", "UnknownPageDao"]:
    fname = f"app/src/main/java/com/azu/bookkeeper/data/local/db/dao/{dao}.kt"
    check(f"T-DAO-{dao} 文件存在", os.path.isfile(fname))
    content = read(fname)
    check(f"T-DAO-{dao} @Dao 注解", "@Dao" in content)

check("T-DB-ENT-01 BookkeeperDatabase 注册 PlatformEntity",
      "PlatformEntity::class" in db)
check("T-DB-ENT-02 BookkeeperDatabase 注册 PageSignatureEntity",
      "PageSignatureEntity::class" in db)
check("T-DB-ENT-03 BookkeeperDatabase 注册 UnknownPageEntity",
      "UnknownPageEntity::class" in db)
check("T-DB-DAO-01 BookkeeperDatabase 有 platformRegistryDao()",
      "fun platformRegistryDao()" in db)
check("T-DB-DAO-02 BookkeeperDatabase 有 pageSignatureDao()",
      "fun pageSignatureDao()" in db)
check("T-DB-DAO-03 BookkeeperDatabase 有 unknownPageDao()",
      "fun unknownPageDao()" in db)

check("T-DB-PROV-01 DatabaseModule providePlatformRegistryDao",
      "fun providePlatformRegistryDao" in db_module)
check("T-DB-PROV-02 DatabaseModule providePageSignatureDao",
      "fun providePageSignatureDao" in db_module)
check("T-DB-PROV-03 DatabaseModule provideUnknownPageDao",
      "fun provideUnknownPageDao" in db_module)

# ============================================================
# 3. Pipeline 核心文件
# ============================================================
BASE = "app/src/main/java/com/azu/bookkeeper/automation/pipeline"
pipeline_files = [
    "PlatformRegistrySeeds.kt",
    "BlacklistRules.kt",
    "PageSignatureMatcher.kt",
    "PipelineOrchestrator.kt",
    "ParsedTransaction.kt",
    "PipelineParser.kt",
    "AbstractParser.kt",
    "ParserRegistry.kt",
    "TransactionValidator.kt",
    "Parsers.kt",
]
for fname in pipeline_files:
    check(f"T-PIPE-{fname} 存在", os.path.isfile(os.path.join(BASE, fname)))

seeds = read(os.path.join(BASE, "PlatformRegistrySeeds.kt"))
check("T-SEED-01 PlatformRegistrySeeds 有 platforms()", "fun platforms()" in seeds)
check("T-SEED-02 PlatformRegistrySeeds 有 signatures()", "fun signatures()" in seeds)
check("T-SEED-03 种子签名全部 verified=false",
      seeds.count("verified = false") >= 10, "至少 10 个签名 verified=false")
check("T-SEED-04 种子签名全部 autoCommit=false",
      seeds.count("autoCommit = false") >= 10)
check("T-SEED-05 种子平台 enabled=true", seeds.count("enabled = true") >= 5)
check("T-SEED-06 种子签名 enabled=false（观察模式）",
      "enabled = false" in seeds)
# 签名片段里不应有 enabled = true（只有 platforms() 里的 enabled=true 是允许的）
_signatures_block = seeds.split("fun signatures()")[1] if "fun signatures()" in seeds else seeds
check("T-SEED-07 signatures() 块内无 enabled=true",
      "enabled = true" not in _signatures_block)

# ============================================================
# 4. 全局黑名单（至少 20 关键词）
# ============================================================
blacklist = read(os.path.join(BASE, "BlacklistRules.kt"))
FORBIDDEN_MIN = 20
blist_count = blacklist.count('"') // 2  # 每个关键词一个开引号一个闭引号
check("T-BL-01 全局黑名单至少 20 关键词", blist_count >= FORBIDDEN_MIN,
      f"只找到 ~{blist_count // 2} 个关键词")
check("T-BL-02 黑名单包含付款码", '"付款码"' in blacklist)
check("T-BL-03 黑名单包含密码输入", '"请输入支付密码"' in blacklist or '"请输入密码"' in blacklist)
check("T-BL-04 黑名单包含确认付款", '"确认付款"' in blacklist)
check("T-BL-05 黑名单包含账单列表", '"账单列表"' in blacklist or '"交易记录"' in blacklist)
check("T-BL-06 黑名单包含聊天转账卡片", '"转账卡片"' in blacklist)
check("T-BL-07 黑名单优先级高于签名",
      "优先级" in blacklist and "高于所有 PageSignature" in blacklist)

# ============================================================
# 5. PageSignatureMatcher 匹配引擎
# ============================================================
matcher = read(os.path.join(BASE, "PageSignatureMatcher.kt"))
check("T-MATCH-01 Step1 forbidden_any 优先", "forbidden" in matcher and "REJECT" in matcher)
check("T-MATCH-02 Step2 required_all 三类 AND",
      "requiredStatusJson" in matcher and "requiredAmountJson" in matcher and "requiredStructureJson" in matcher)
check("T-MATCH-03 Step3 未命中静默返回", "recordUnknown" not in matcher and "Miss" in matcher)
check("T-MATCH-04 MatchResult.Hit 带 confidence", "confidence" in matcher)
check("T-MATCH-05 MatchResult.Forbidden 返回关键词",
      "data class Forbidden(val keyword: String)" in matcher)

# ============================================================
# 6. PipelineOrchestrator 四道闸门
# ============================================================
orch = read(os.path.join(BASE, "PipelineOrchestrator.kt"))
check("T-ORCH-01 Gate1 包名白名单 PlatformRegistry",
      "platformDao.findByPackage(pkg)" in orch)
check("T-ORCH-02 Gate2 全局黑名单立即 REJECT",
      "BlacklistRules.check(text)" in orch)
check("T-ORCH-03 Gate3 PageSignature 匹配",
      "PageSignatureMatcher.match" in orch)
check("T-ORCH-04 未命中写 unknown_pages",
      "recordUnknown" in orch and "unknownDao.insert" in orch)
check("T-ORCH-05 签名未验证观察模式",
      "verified" in orch and "观察模式" in orch)
check("T-ORCH-06 textPreview 限 200 字", "200" in orch and "SHORT_PREVIEW" in orch)
check("T-ORCH-07 同 hash 只入一次", "countByHash" in orch)

# ============================================================
# 7. Pipeline 旁路调用在 PaymentScreenRecognizer.classify 之前
# ============================================================
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
receipt_classifier = read("app/src/main/java/com/azu/bookkeeper/automation/capture/WechatReceipt.kt")
classify_pos = service.find("WechatReceipt.classify(")
pipeline_pos = service.find("PipelineOrchestrator.evaluate(")
check("T-SVC-01 Pipeline 旁路调用存在", pipeline_pos > 0)
check("T-SVC-02 Pipeline 在 classify 之前",
      pipeline_pos > 0 and classify_pos > 0 and pipeline_pos < classify_pos,
      f"pipeline={pipeline_pos}, classify={classify_pos}")
check("T-SVC-03 旁路用 IO dispatcher", "Dispatchers.IO" in service or "ioDispatcher()" in service)
check("T-SVC-04 EntryPoint 扩展 3 DAO",
      "platformRegistryDao()" in service and "pageSignatureDao()" in service
      and "unknownPageDao()" in service)
check("T-SVC-05 runCatching 包裹旁路", "runCatching" in service and "PipelineOrchestrator" in service)
check("T-SVC-06 首帧、重读和截图经过同一入口，并先调用原支付页分类器",
      service.count("WechatReceipt.classify(") >= 3
      and "val raw = PaymentScreenRecognizer.classify(pkg, cls, text)" in receipt_classifier
      and "PaymentScreenRecognizer.classify(" not in service)

# ============================================================
# 8. TransactionValidator
# ============================================================
validator = read(os.path.join(BASE, "TransactionValidator.kt"))
check("T-VAL-01 direction ∈ {expense,income,neutral}",
      '"expense", "income", "neutral"' in validator)
check("T-VAL-02 金额下限 100 分（1 元）", "MIN_AMOUNT_FEN = 100L" in validator)
check("T-VAL-03 confidence >= 0.55", "MIN_CONFIDENCE = 0.55f" in validator)
check("T-VAL-04 方向冲突拒绝自动入账",
      "expenseHit > 0 && incomeHit > 0" in validator)
check("T-VAL-05 verified && autoCommit 双闸",
      "signature.verified && signature.autoCommit" in validator)
check("T-VAL-06 ParsedTransaction 用 Long 金额分",
      "amountFen: Long" in read(os.path.join(BASE, "ParsedTransaction.kt")))

# ============================================================
# 9. PipelineParser 体系
# ============================================================
registry = read(os.path.join(BASE, "ParserRegistry.kt"))
check("T-PARSER-REG-01 ParserRegistry 存在", "object ParserRegistry" in registry)
check("T-PARSER-REG-02 WechatPaymentParser 注册",
      "WechatPaymentParser" in registry)
check("T-PARSER-REG-03 AlipayPaymentParser 注册",
      "AlipayPaymentParser" in registry)
check("T-PARSER-REG-04 MeituanOrderParser 注册",
      "MeituanOrderParser" in registry)

parsers_kt = read(os.path.join(BASE, "Parsers.kt"))
check("T-PARSER-IMPL-01 WechatPaymentParser", "class WechatPaymentParser" in parsers_kt)
check("T-PARSER-IMPL-02 AlipayPaymentParser", "class AlipayPaymentParser" in parsers_kt)
check("T-PARSER-IMPL-03 UnionPayParser", "class UnionPayParser" in parsers_kt)
check("T-PARSER-IMPL-04 MeituanOrderParser", "class MeituanOrderParser" in parsers_kt)
check("T-PARSER-IMPL-05 全部 needsReviewReason",
      parsers_kt.count("needsReviewReason = if (!signature.verified)") >= 5)

# ============================================================
# 10. CI / Release 同步
# ============================================================
check("T-CI-01 静态测试脚本路径 v1.4.2",
      "verify_v1_4_2.py" in workflow)
check("T-CI-02 Release body 含通知栏识屏修复说明",
      "通知栏" in workflow and "识屏" in workflow and "VisibleWindowPicker" in workflow)
check("T-CI-03 Release body 含页面学习说明",
      "页面学习" in workflow and "manual_capture_pages" in workflow)
check("T-CI-04 Release body 含数据库迁移说明",
      "Migration 5→6" in workflow and "数据库版本 5→6" in workflow)
check("T-CI-05 Release 已恢复发布",
      "if: success()\n        uses: softprops/action-gh-release" in workflow)

# ============================================================
# 11. 安全硬原则检查
# ============================================================
# 黑名单里没有模糊关键词放行（"转账"、"红包" 这些不能单独出现当放行条件）
forbidden_fuzzy = ["\"转账\"", "\"红包\"", "\"订单\"", "\"支付\"", "\"消费\"", "\"金额\""]
for kw in forbidden_fuzzy:
    check(f"T-SAFE-NOFUZZY-{kw}", kw not in blacklist,
          f"黑名单里出现模糊关键词 {kw}——不应单独作为放行条件")

# Pipeline 代码里没有"扩大正则"迹象
orchestrator_code = orch + matcher + validator
check("T-SAFE-01 optionalBoost 仅辅助 confidence，不代替 required_all",
      "boostBonus" in matcher and "confidence" in matcher and
      "statusHit != null && amountHit != null && structureHit != null" in matcher)
check("T-SAFE-02 没有方向模糊判断",
      "neutral" in validator and "expense" in validator and "income" in validator)

# ============================================================
# 12. 既有不破坏
# ============================================================
old_identifiers = [
    "PaymentEvidence", "DuplicateDetector", "AmountTimeDedup",
    "ForegroundShadeGuard", "PaymentScreenRecognizer",
    "WechatNonPaymentPageGuard", "OcrPageMask", "ScreenDigestGuard",
]
for ident in old_identifiers:
    # 这些类必须还存在于源码中
    found = False
    for root, dirs, files in os.walk("app/src/main/java"):
        for f in files:
            if f.endswith(".kt"):
                try:
                    content = read(os.path.join(root, f))
                    if f"object {ident}" in content or f"class {ident}" in content:
                        found = True
                        break
                except Exception:
                    pass
        if found:
            break
    check(f"T-COMPAT-{ident} 存在", found, f"旧组件 {ident} 被删除或改名")


# ============================================================
# 13. v1.4.2 识别纠错与自适应反馈闭环
# ============================================================
check("T-FB-01 页面指纹纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/feedback/PageFingerprint.kt"))
check("T-FB-02 自适应判定策略存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/feedback/FeedbackAdaptionPolicy.kt"))
policy = read("app/src/main/java/com/azu/bookkeeper/automation/feedback/FeedbackAdaptionPolicy.kt")
check("T-FB-03 滑动窗口常量", "WINDOW_SIZE" in policy and "20" in policy)
check("T-FB-04 分层处置三态", "REQUIRE_CONFIRM" in policy and "SUPPRESS" in policy and "NONE" in policy)
check("T-FB-05 连续误报阈值", "RECENT_WRONG_STREAK" in policy and "3" in policy)
check("T-FB-06 抑制可恢复", "SUPPRESS_MS" in policy and "expire" in policy)
check("T-FB-07 置信度惩罚纯函数", "fun confidencePenalty" in policy)
fingerprint = read("app/src/main/java/com/azu/bookkeeper/automation/feedback/PageFingerprint.kt")
check("T-FB-08 指纹归一化", "fun normalize" in fingerprint and "SafeRegex.of" in fingerprint)
check("T-FB-09 禁用裸正则", "Regex(" not in fingerprint and "\\s" not in fingerprint)

check("T-FB-10 反馈表实体存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/entity/RecognitionFeedbackEntity.kt"))
check("T-FB-11 反馈表DAO存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/dao/RecognitionFeedbackDao.kt"))
check("T-FB-12 Migration 3→4 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_3_4.kt"))
mig = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_3_4.kt")
check("T-FB-13 迁移只加表", "CREATE TABLE IF NOT EXISTS recognition_feedback" in mig
      and "ALTER TABLE" not in mig)
check("T-FB-14 迁移已注册", "MIGRATION_3_4" in read("app/src/main/java/com/azu/bookkeeper/core/di/DatabaseModule.kt"))
check("T-FB-15 反馈DAO已注册",
      "recognitionFeedbackDao()" in read("app/src/main/java/com/azu/bookkeeper/data/local/db/BookkeeperDatabase.kt"))

check("T-FB-16 记错上报UseCase存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/feedback/ReportMisrecordUseCase.kt"))
check("T-FB-17 成功卡片带纠错按钮",
      "记错了" in read("app/src/main/java/com/azu/bookkeeper/automation/verify/OverlayVerifyView.kt"))
controller = read("app/src/main/java/com/azu/bookkeeper/automation/verify/VerificationController.kt")
check("T-FB-18 控制器接线反馈", "pageAction" in controller and "reportMisrecord" in controller)
coord = read("app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt")
check("T-FB-19 自动入账前区分静默拒绝和人工校对",
      0 < coord.find("verifier.pageAction(candidate)") < coord.find("FeedbackAdaptionPolicy.Action.SUPPRESS")
      < coord.find("feedback_suppressed") < coord.find("FeedbackAdaptionPolicy.Action.REQUIRE_CONFIRM")
      < coord.find("billRepository.addWithBalanceTx"))
check("T-FB-20 不存页面原文保护隐私",
      "text_preview" not in read("app/src/main/java/com/azu/bookkeeper/data/local/db/entity/RecognitionFeedbackEntity.kt"))
for name, path in [
    ("T-FB-T1", "app/src/test/java/com/azu/bookkeeper/automation/feedback/PageFingerprintTest.kt"),
    ("T-FB-T2", "app/src/test/java/com/azu/bookkeeper/automation/feedback/FeedbackAdaptionPolicyTest.kt"),
    ("T-FB-T3", "app/src/test/java/com/azu/bookkeeper/automation/feedback/FeedbackLoopModuleTest.kt"),
    ("T-FB-T4", "app/src/test/java/com/azu/bookkeeper/domain/usecase/feedback/ReportMisrecordUseCaseTest.kt"),
]:
    check(f"{name} {os.path.basename(path)} 存在", os.path.isfile(path))


# v1.4.2+ 退款误判修复（本轮不升版本，断言先落在当前脚本供后续发版继承）
check("T-FB-21 退款门禁纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/capture/RefundPageGuard.kt"))
guard = read("app/src/main/java/com/azu/bookkeeper/automation/capture/RefundPageGuard.kt")
check("T-FB-22 退款门禁在入账汇流点生效",
      "RefundPageGuard.shouldSkipAutoRecord" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt"))
check("T-FB-23 冻结词表未被改动", _freeze_sha == _FREEZE_SHA_EXPECTED)
check("T-FB-24 退款门禁有单测", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/RefundPageGuardTest.kt"))

# ============================================================
# 14. v1.4.3：无障碍误报修复 + 首页「又记错了！」
# ============================================================
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
check("T-A11Y-01 不再用事件沉默判定关闭",
      "silentMinutes" not in watchdog and "事件已沉默" not in watchdog)
check("T-A11Y-02 开关为开直接判健康",
      "guide.isAccessibilityEnabled()" in watchdog and "CaptureHealthNotifier.clear(app)" in watchdog)
perm = read("app/src/main/java/com/azu/bookkeeper/automation/permission/PermissionGuide.kt")
check("T-A11Y-03 提供真实绑定状态",
      "fun isAccessibilityServiceBound" in perm and "PaymentAccessibilityService.current()" in perm)
health = read("app/src/main/java/com/azu/bookkeeper/automation/permission/AccessibilityHealth.kt")
check("T-A11Y-04 解绑判定要求服务未绑定", "!guide.isAccessibilityServiceBound()" in health)
check("T-A11Y-05 去开启后 onResume 会重新体检",
      "A11yWatchdogService.checkNow" in read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt"))

home_screen = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeScreen.kt")
check("T-HOME-01 删除弹窗含「又记错了！」", "又记错了" in home_screen)
check("T-HOME-02 纠错调用 ViewModel 方法", "deleteBillAsMisrecord" in home_screen)
home_vm = read("app/src/main/java/com/azu/bookkeeper/ui/home/HomeViewModel.kt")
check("T-HOME-03 ViewModel 复用 ReportMisrecordUseCase",
      "ReportMisrecordUseCase" in home_vm and "reportMisrecord(" in home_vm)
check("T-HOME-04 不另起记录",
      "@Entity" not in home_vm and "CREATE TABLE" not in home_vm and "MisrecordRequest" in home_vm)
bill_model = read("app/src/main/java/com/azu/bookkeeper/domain/model/Bill.kt")
bill_entity = read("app/src/main/java/com/azu/bookkeeper/data/local/db/entity/BillEntity.kt")
mapper = read("app/src/main/java/com/azu/bookkeeper/data/mapper/EntityMappers.kt")
mig45 = read("app/src/main/java/com/azu/bookkeeper/data/local/db/Migration_4_5.kt")
check("T-HOME-05 Bill 含 sourcePackage", "val sourcePackage" in bill_model)
check("T-HOME-06 BillEntity 含 source_package", 'name = "source_package"' in bill_entity)
check("T-HOME-07 映射透传 sourcePackage", mapper.count("sourcePackage = sourcePackage") >= 2)
check("T-HOME-08 Migration 4→5 只加列",
      "ALTER TABLE bills ADD COLUMN source_package" in mig45 and "CREATE TABLE" not in mig45)
check("T-HOME-09 Migration 4→5 已注册", "MIGRATION_4_5" in db_module)
check("T-HOME-10 自动入账落来源包名", "sourcePackage = candidate.packageName" in coord)
check("T-HOME-11 校对入账落来源包名", "sourcePackage = candidate.packageName" in controller)

# ============================================================
# 15. v1.4.3 增量：确认弹窗「记错了」+ 通知栏一键识屏
# ============================================================
feedback_usecase = read("app/src/main/java/com/azu/bookkeeper/domain/usecase/feedback/ReportMisrecordUseCase.kt")
check("T-MIS-01 未入账纠错只写反馈", "deleteRecordedBill" in feedback_usecase
      and "request.billId > 0L" in feedback_usecase)
overlay_view = read("app/src/main/java/com/azu/bookkeeper/automation/verify/OverlayVerifyView.kt")
check("T-MIS-02 确认卡支持记错了", "misrecordLabel" in overlay_view
      and "onMisrecord" in overlay_view)
verify_ctrl = read("app/src/main/java/com/azu/bookkeeper/automation/verify/VerificationController.kt")
check("T-MIS-03 悬浮确认走同一负反馈", "reportMisrecordFromConfirm" in verify_ctrl
      and "deleteRecordedBill = false" in verify_ctrl)
verify_dialog = read("app/src/main/java/com/azu/bookkeeper/automation/verify/VerificationDialog.kt")
check("T-MIS-04 前台确认弹窗含记错了", "记错了" in verify_dialog
      and "onMisrecord" in verify_dialog)
shake = read("app/src/main/java/com/azu/bookkeeper/ui/quick/ShakeQuickAddService.kt")
check("T-MIS-05 摇一摇确认/成功卡含记错了", "misrecordLabel" in shake
      and "reportRecordedMisrecord" in shake and "reportUnrecordedMisrecord" in shake)
quick_confirm = read("app/src/main/java/com/azu/bookkeeper/ui/quick/QuickConfirmActivity.kt")
check("T-MIS-06 兜底确认页含记错了", "记错了" in quick_confirm
      and "reportMisrecord" in quick_confirm)
light = read("app/src/main/java/com/azu/bookkeeper/ui/quick/LightweightCapture.kt")
check("T-MIS-07 识屏结果带来源包名", "packageName" in light and "pagePackage" in light)

notif_layout = read("app/src/main/res/layout/notification_quick_content.xml")
check("T-NOTIF-01 通知含识屏记账按钮", "nf_capture_now" in notif_layout)
service = read("app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt")
check("T-NOTIF-02 通知按钮走前台服务", "nf_capture_now" in service
      and "ACTION_CAPTURE_NOW" in service and "getForegroundService" in service)
runner_path = "app/src/main/java/com/azu/bookkeeper/ui/quick/QuickScreenCaptureRunner.kt"
check("T-NOTIF-03 识屏执行器存在", os.path.isfile(runner_path))
runner = read(runner_path)
check("T-NOTIF-04 先等通知栏收起（v1.5.0 自动收起 / 面板后读取）",
      "awaitTargetPageReady" in runner and "ForegroundShadeGuard" in runner
      and "peekVisibleTargetPage" in runner)
check("T-NOTIF-05 前台核实后才识屏", re.search(
      r"awaitTargetPageReady\(service\).*?if \(ready != true\).*?return@launch.*?capture\.captureIntoForm", runner, re.S)
      and "service.foregroundState()" in runner and "ForegroundTarget.State.APP" in runner
      and "rootInActiveWindow" in read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt"))
check("T-NOTIF-06 不再用 Activity 抢焦点",
      not os.path.isfile("app/src/main/java/com/azu/bookkeeper/ui/quick/QuickScreenCaptureActivity.kt")
      and "QuickScreenCaptureActivity" not in service)
check("T-NOTIF-07 等待 10-15 秒", "SHADE_TIMEOUT_MS = 12_000L" in runner)
check("T-NOTIF-08 面板仍在时提示上滑", "请上滑收起通知栏，收起后会自动识别" in runner)
check("T-NOTIF-09 无依据放行分支已删除", "NO_A11Y_SETTLE_MS" not in runner
      and "delay(NO_A11Y_SETTLE_MS)" not in runner)
check("T-NOTIF-10 通知路径启用可见性过滤",
      "visibleOnly = true" in runner
      and "readScreenSnapshot(visibleOnly)" in light
      and "collectVisible" in read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt"))
check("T-NOTIF-11 窗口级过滤只选应用窗口",
      "readVisibleSnapshot" in read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
      and "TYPE_APPLICATION" in read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
      and "isVisibleToUser" in read("app/src/main/java/com/azu/bookkeeper/automation/capture/ScreenTextCollector.kt"))

# ============================================================
# 16. v1.4.7：耗电优化 + 退款补漏 + 无障碍关闭提示
# ============================================================
capture_log = read("app/src/main/java/com/azu/bookkeeper/core/CaptureLog.kt")
a11y_service = read("app/src/main/java/com/azu/bookkeeper/automation/service/PaymentAccessibilityService.kt")
check("T-PWR-01 日志后台批量刷盘", "scheduleWithFixedDelay" in capture_log and "dirty = true" in capture_log)
check("T-PWR-02 Keystore 密钥句柄缓存", "cachedKey" in read("app/src/main/java/com/azu/bookkeeper/core/LogCrypto.kt"))
check("T-PWR-03 SCENE 帧日志节流", "lastSceneLogAt" in a11y_service and "1_000L" in a11y_service)
check("T-PWR-04 Pipeline 旁路节流", "PIPELINE_THROTTLE_MS" in a11y_service and "lastPipelineEvaluateAt" in a11y_service)
check("T-PWR-05 非支付包扫描降频 30s", "IDLE_SLOW_MS = 30_000L" in read(
    "app/src/main/java/com/azu/bookkeeper/automation/capture/PollIntervalPolicy.kt"))
check("T-PWR-06 事件计数落盘 30s", "FLUSH_INTERVAL_MS = 30_000L" in read(
    "app/src/main/java/com/azu/bookkeeper/core/AccessibilityEventStats.kt"))
check("T-PWR-07 通知摘要 5 分钟刷新", "SUMMARY_REFRESH_EVERY_N_TICKS = 20" in read(
    "app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt"))

guard = read("app/src/main/java/com/azu/bookkeeper/automation/capture/RefundPageGuard.kt")
check("T-RFD-01 强退款词优先收款 UI 词",
      "if (STRONG_REFUND_HINTS.any" in guard and "if (COLLECT_UI_HINTS" not in guard)
check("T-RFD-02 裸退款收入词共现判定", "INCOME_HINTS" in guard and "mention.contains(\"退款\")" in guard)
check("T-RFD-03 OCR 归一化对齐", "OcrTextNormalizer.normalize" in guard and "\\u00A0" in guard)
check("T-RFD-04 通知栏链路补守卫", "RefundPageGuard" in runner and "readScreenSnapshot(visibleOnly = false)" in runner)
check("T-RFD-05 自动入账最终兜底", "E_AUTO_REFUND" in read(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt"))
check("T-RFD-06 退款单测覆盖补漏", "裸退款加已到账共现必须拦住" in read(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/RefundPageGuardTest.kt"))

bus = read("app/src/main/java/com/azu/bookkeeper/automation/permission/A11yAlertBus.kt")
main = read("app/src/main/java/com/azu/bookkeeper/MainActivity.kt")
watchdog = read("app/src/main/java/com/azu/bookkeeper/automation/service/A11yWatchdogService.kt")
health = read("app/src/main/java/com/azu/bookkeeper/automation/permission/AccessibilityHealth.kt")
check("T-A11Y-06 全局提示事件总线", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/permission/A11yAlertBus.kt")
      and "MutableSharedFlow" in bus and "replay = 1" in bus)
check("T-A11Y-07 主界面全局 AlertDialog 订阅", "A11yAlertBus.events.collect" in main and "AlertDialog" in main)
check("T-A11Y-08 主界面不再丢弃 detect 结果", "?.let { A11yAlertBus.publish(it) }" in main)
check("T-A11Y-09 detect 改纯查询", "不再用 wasEnabled 翻转作前提" in health)
check("T-A11Y-10 展示后才去重", "fun markReported" in health and "AccessibilityHealth.markReported" in main)
check("T-A11Y-11 守护改用事件总线不再用 Overlay",
      "A11yAlertBus.publish(anomaly)" in watchdog and "overlay.showConfirm" not in watchdog)
check("T-A11Y-12 服务解绑当场触发检测", "onUnbind" in a11y_service
      and "A11yWatchdogService.checkNow(applicationContext)" in a11y_service)

# ============================================================
# 17. v1.5.0：通知栏识屏修复 + 手动识屏页面学习
# ============================================================
check("T-150-WIN-01 VisibleWindowPicker 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/capture/VisibleWindowPicker.kt"))
picker = read("app/src/main/java/com/azu/bookkeeper/automation/capture/VisibleWindowPicker.kt")
check("T-150-WIN-02 按交易证据与 active 排序",
      "hasPaymentEvidence" in picker and "isActive" in picker and "hasTransactionSignal" in picker)
check("T-150-WIN-03 桌面包名重罚 + 层级主信号",
      "isLauncherPackage" in picker and "-= 100_000" in picker and "candidate.layer" in picker)
check("T-150-WIN-04 空文本淘汰", "Int.MIN_VALUE" in picker)
check("T-150-WIN-05 窗口选择接入无障碍服务",
      "VisibleWindowPicker.pick" in a11y_service)

check("T-150-SHADE-01 主动收起面板", "GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE" in runner
      and "GLOBAL_ACTION_BACK" not in runner and "ForegroundTarget.State.PANEL" in runner
      and "MAX_COLLAPSE_ATTEMPTS" in runner)
check("T-150-SHADE-02 面板后读取兜底", "peekVisibleTargetPage" in runner
      and "hasPaymentEvidence" in runner and "hasTransactionSignal" in runner)
check("T-150-SHADE-03 立即反馈", "正在识别屏幕上这一笔" in runner)
check("T-150-SHADE-04 面板后探测仍在无障碍服务",
      "fun peekVisibleTargetPage" in a11y_service)

check("T-150-ENT-01 手动识屏页面实体存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/entity/ManualCapturePageEntity.kt"))
check("T-150-ENT-02 实体不保存页面原文",
      "raw_text" not in read(
          "app/src/main/java/com/azu/bookkeeper/data/local/db/entity/ManualCapturePageEntity.kt")
      and "text_preview" not in read(
          "app/src/main/java/com/azu/bookkeeper/data/local/db/entity/ManualCapturePageEntity.kt"))
check("T-150-DAO-01 页面学习 DAO 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/data/local/db/dao/ManualCapturePageDao.kt"))
check("T-150-DB-01 数据库注册学习实体", "ManualCapturePageEntity::class" in db)
check("T-150-DB-02 数据库暴露学习 DAO", "fun manualCapturePageDao()" in db)
check("T-150-DB-03 DatabaseModule 提供学习 DAO", "provideManualCapturePageDao" in db_module)

check("T-150-LEARN-01 学习策略存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningPolicy.kt"))
learn_policy = read("app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningPolicy.kt")
check("T-150-LEARN-02 门槛 3 次 / 7 天活跃窗口",
      "MIN_SAMPLES = 3" in learn_policy and "RESET_AFTER_MS" in learn_policy)
check("T-150-LEARN-03 学习后不自动关闭", "learned = previous.learned" in learn_policy)
check("T-150-TRIG-01 触发策略存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/LearnedAutoCapturePolicy.kt"))
trigger_policy = read("app/src/main/java/com/azu/bookkeeper/automation/learning/LearnedAutoCapturePolicy.kt")
check("T-150-TRIG-02 同笔 10 分钟 / 全局 6 秒冷却",
      "SAME_ITEM_COOLDOWN_MS" in trigger_policy and "GLOBAL_COOLDOWN_MS" in trigger_policy)
check("T-150-TRIG-03 商户噪声过滤", "isUsableMerchant" in trigger_policy
      and "NOISE_MERCHANTS" in trigger_policy)
check("T-150-CACHE-01 进程内学习缓存存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningCache.kt"))
cache = read("app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningCache.kt")
check("T-150-CACHE-02 只缓存已学习页面", "isLearned" in cache and "isWatchedPackage" in cache)

check("T-150-UC-01 学习写入 UseCase 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningUseCase.kt"))
learning_uc = read("app/src/main/java/com/azu/bookkeeper/automation/learning/ManualPageLearningUseCase.kt")
check("T-150-UC-02 指纹与反馈共用 PageFingerprint",
      "PageFingerprint.of" in learning_uc)
check("T-150-UC-03 有界清理", "deleteStaleBefore" in learning_uc)
check("T-150-UC-04 自动触发 UseCase 存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/LearnedAutoCaptureUseCase.kt"))
trigger_uc = read("app/src/main/java/com/azu/bookkeeper/automation/learning/LearnedAutoCaptureUseCase.kt")
check("T-150-UC-05 反馈抑制后停止自动触发",
      "FeedbackAdaptionPolicy.Action.NONE" in trigger_uc and "pageFeedback.actionFor" in trigger_uc)
check("T-150-UC-06 退款 / 列表页门禁",
      "RefundPageGuard.shouldSkipAutoRecord" in trigger_uc and "UiChromeText.isBillListPage" in trigger_uc)
check("T-150-UC-07 写库走 AutoRecordUseCase 单一入口",
      "autoRecord(" in trigger_uc and "CaptureType.ACCESSIBILITY_TEXT" in trigger_uc)
# 旧的 24 小时同商户同金额预查会吞掉新订单，现由自动记账共用事务完成去重。
receipt_repo = read("app/src/main/java/com/azu/bookkeeper/data/repository/BillRepositoryImpl.kt")
receipt_tx = receipt_repo.split("override suspend fun addWithBalanceTx", 1)[-1].split("override suspend fun updateWithBalanceTx", 1)[0]
tx_steps = [receipt_tx.find(token) for token in (
    "database.withTransaction", "billDao.receiptDecision(", "return@withTransaction 0L",
    "billDao.insert(", "applyDeltas(")]
check("T-150-UC-08 已学习页面经自动入账事务判重，重复不写账单与余额",
      "autoRecord(" in trigger_uc and "billId == null || billId <= 0L" in trigger_uc
      and "hasRecentDuplicate" not in trigger_uc and min(tx_steps) >= 0
      and tx_steps == sorted(tx_steps) and "ReceiptMatch.Decision.NEW" in receipt_tx
      and "ReceiptMatch.Decision.SAME -> Result.Error" in receipt_tx
      and "ReceiptMatch.Decision.REVIEW -> Result.Error" in receipt_tx)
check("T-150-UC-09 失败静默不弹表单", "openForm" not in trigger_uc)

feedback_eval = read("app/src/main/java/com/azu/bookkeeper/automation/feedback/PageFeedbackEvaluator.kt")
check("T-150-FB-01 反馈评估抽成独立入口", "class PageFeedbackEvaluator" in feedback_eval
      and "actionFor" in feedback_eval)
check("T-150-FB-02 控制器复用同一评估入口",
      "pageFeedback.actionFor" in verify_ctrl and "feedbackDao" not in verify_ctrl)

check("T-150-LIGHT-01 手动识屏记录学习页面",
      "manualPageLearning.record" in light and "AUTO_LEARN_CONFIDENCE" in light)
check("T-150-LIGHT-02 只学节点读屏结果",
      "CaptureType.ACCESSIBILITY_TEXT" in light and "LEARN_NOISE_MERCHANTS" in light)
check("T-150-SVC-01 监控已学习包名",
      "isWatchedPackage" in a11y_service and "processLearnedPageOnly" in a11y_service)
check("T-150-SVC-02 支付 App 内的已学习页面接管",
      "maybeLearnedAutoCapture" in a11y_service)
check("T-150-SVC-03 连接时装载学习缓存",
      "ManualPageLearningCache.update" in a11y_service and "manualCapturePageDao().learnedPages" in a11y_service)
check("T-150-SVC-04 EntryPoint 暴露学习依赖",
      "fun manualCapturePageDao()" in a11y_service and "fun learnedAutoCapture()" in a11y_service)
check("T-150-SVC-05 暂停识屏时不再自动触发",
      "AutomationPause.isPaused" in a11y_service)
check("T-150-DUP-01 非消费式重复查询", "suspend fun hasRecentDuplicate" in read(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt"))

for name, path in [
    ("T-150-T1", "app/src/test/java/com/azu/bookkeeper/automation/capture/VisibleWindowPickerTest.kt"),
    ("T-150-T2", "app/src/test/java/com/azu/bookkeeper/automation/learning/ManualPageLearningPolicyTest.kt"),
    ("T-150-T3", "app/src/test/java/com/azu/bookkeeper/automation/learning/LearnedAutoCapturePolicyTest.kt"),
]:
    check(f"{name} {os.path.basename(path)} 存在", os.path.isfile(path))


# ============================================================
# v1.5.3：备注多选 / 用途标签匹配 / 关于页与文档同步
# ============================================================
annotation_entity = read("app/src/main/java/com/azu/bookkeeper/data/local/db/entity/PageTextAnnotationEntity.kt")
annotation_activity = read("app/src/main/java/com/azu/bookkeeper/ui/quick/TextAnnotationActivity.kt")
bill_edit_vm = read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditViewModel.kt")
about = read("app/src/main/java/com/azu/bookkeeper/ui/settings/AboutScreen.kt")
readme = read("README.md")
check("T-153-ANNOT-01 标注实体带用途标签列",
      "purpose_tag_id" in annotation_entity and "purpose_tag_name" in annotation_entity)
check("T-154-ANNOT-02 标注页列出并新建软件现有用途（分类）",
      "categoryRepository.observeByBook" in annotation_activity
      and "categoryRepository.insert" in annotation_activity
      and "添加用途" in annotation_activity)
check("T-153-REMARK-01 备注识图结果多选",
      "toggleRemarkAnnotationLine" in bill_edit_vm
      and "joinToString(\" · \")" in bill_edit_vm)
check("T-153-PURPOSE-01 用途匹配纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/classify/PurposeTagResolver.kt"))
check("T-153-PURPOSE-02 自动入账链路消费用途标签",
      "PurposeTagResolver.match" in read(
          "app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt")
      and "PurposeTagResolver.match" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/capture/CaptureCoordinator.kt"))
check("T-153-DOC-01 关于页标到 v1.7.10",
      "v1.7.10 · 最新" in about and "v1.7.9 · 最新" not in about and "v1.7.8 · 最新" not in about)
check("T-153-DOC-02 README 标到 v1.7.10",
      "当前版本 **v1.7.10**" in readme and "versionCode 80" in readme)
check("T-153-DOC-03 README 静态门禁命令已更新",
      "python3 scripts/verify_v1_4_2.py" in readme
      and "python3 scripts/verify_v1_3_39.py" not in readme)

# ============================================================
# v1.5.4：标注用途改分类 / 静默杀死复查 / 金额去符号 / 相邻页联判 / 抖音视频门禁
# ============================================================
check("T-154-GUARD-01 抖音视频流门禁纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/capture/DouyinVideoFeedGuard.kt"))
dy_guard = read("app/src/main/java/com/azu/bookkeeper/automation/capture/DouyinVideoFeedGuard.kt")
check("T-154-GUARD-02 视频结构判据优先于订单凭据",
      "feedTabs >= 2" in dy_guard and "hasOrderEvidence(text)" in dy_guard
      and "PaymentScreenRecognizer.DOUYIN" in dy_guard)
check("T-154-GUARD-03 三条链路都接了抖音门禁",
      "DouyinVideoFeedGuard" in a11y_service
      and "DouyinVideoFeedGuard" in read(
          "app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/AutoRecordUseCase.kt")
      and "DouyinVideoFeedGuard" in light)
check("T-154-GUARD-04 抖音门禁单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/capture/DouyinVideoFeedGuardTest.kt"))

check("T-154-AMT-01 金额候选只保留数值",
      "fun amountDigits" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/learning/TextAnnotationPolicy.kt")
      and "amountCandidates" in bill_edit_vm and "applyAmountCandidate" in bill_edit_vm)
check("T-154-AMT-02 金额候选 chip 用纯数值",
      "state.amountCandidates" in read("app/src/main/java/com/azu/bookkeeper/ui/bill/BillEditScreen.kt"))

check("T-154-ADJ-01 相邻页联判纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/AdjacentPagePolicy.kt"))
check("T-154-ADJ-02 跟踪器记录当前页与上级页",
      "fun observe" in read("app/src/main/java/com/azu/bookkeeper/automation/learning/AdjacentPageTracker.kt")
      and "AdjacentPageTracker" in a11y_service and "AdjacentPageTracker" in light)
check("T-154-ADJ-03 联判单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/automation/learning/AdjacentPagePolicyTest.kt"))

check("T-154-LIVE-01 进程存活心跳存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/core/ProcessLivenessGuard.kt"))
check("T-154-LIVE-02 冷启动复查接线",
      "ProcessLivenessGuard.onColdStart" in read("app/src/main/java/com/azu/bookkeeper/BookkeeperApp.kt")
      and "ProcessLivenessGuard.consumeKillNotice" in main)
check("T-154-LIVE-03 心跳写入前台服务",
      "ProcessLivenessGuard.beat" in read(
          "app/src/main/java/com/azu/bookkeeper/automation/service/AutoCaptureForegroundService.kt"))
check("T-154-LIVE-04 心跳单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/core/ProcessLivenessGuardTest.kt"))

# ============================================================
# v1.5.5：其他支出自动分类 / 快速添加用途 / 报销单快速操作
# ============================================================
purpose_policy = read(
    "app/src/main/java/com/azu/bookkeeper/automation/classify/PurposeReclassifyPolicy.kt")
purpose_use = read(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/bill/PurposeReclassifyUseCase.kt")
stats_vm_new = read(
    "app/src/main/java/com/azu/bookkeeper/ui/stats/StatisticsViewModel.kt")
stats_screen_new = read(
    "app/src/main/java/com/azu/bookkeeper/ui/stats/StatisticsScreen.kt")
reimburse_screen_new = read(
    "app/src/main/java/com/azu/bookkeeper/ui/finance/ReimbursementsScreen.kt")
reimburse_policy = read(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/finance/ReimburseQuickSelectPolicy.kt")
annotation_use_new = read(
    "app/src/main/java/com/azu/bookkeeper/automation/learning/PageTextAnnotationUseCase.kt")

check("T-155-AUTO-01 自动分类纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/automation/classify/PurposeReclassifyPolicy.kt"))
check("T-155-AUTO-02 识别优先级完整（页面标注 > 历史同类 > 规则 > 分类名）",
      "REASON_PAGE" in purpose_policy and "REASON_HISTORY" in purpose_policy
      and "REASON_RULE" in purpose_policy and "REASON_NAME" in purpose_policy)
check("T-155-AUTO-03 自动分类用例接入统计页",
      "PurposeReclassifyUseCase" in stats_vm_new
      and "runAutoClassify" in stats_vm_new and "applyAcceptedSuggestions" in stats_vm_new
      and "runAutoClassify" in stats_screen_new)
check("T-155-AUTO-04 结果可单条取消", "toggleSuggestion" in stats_vm_new
      and "toggleSuggestion" in stats_screen_new
      and "cancelAllSuggestions" in stats_vm_new)
check("T-155-AUTO-05 用户标注落页面标注表",
      "rememberPurpose" in annotation_use_new
      and "rememberPurpose" in purpose_use
      and "purpose_tag_id > 0" in read(
          "app/src/main/java/com/azu/bookkeeper/data/local/db/dao/PageTextAnnotationDao.kt"))
check("T-155-QUICK-01 剩余账单多选批量添加同一用途",
      "remainingBills" in stats_vm_new and "applyBatchPurpose" in stats_vm_new
      and "添加到同一用途" in stats_screen_new)
check("T-155-QUICK-02 支持现场新建用途分类",
      "createAndApplyPurpose" in stats_vm_new
      and "新建用途" in stats_screen_new
      and "categoryRepository.insert" in stats_vm_new)
check("T-155-QUICK-03 自动分类与快速添加单测存在",
      os.path.isfile("app/src/test/java/com/azu/bookkeeper/automation/classify/PurposeReclassifyPolicyTest.kt"))

check("T-155-REIMB-01 报销单快速选择纯函数存在", os.path.isfile(
    "app/src/main/java/com/azu/bookkeeper/domain/usecase/finance/ReimburseQuickSelectPolicy.kt"))
check("T-155-REIMB-02 报销单列表按时间段与用途圈选",
      "ReimburseQuickSelectPolicy.select" in reimburse_screen_new
      and "ReimburseTimeRange" in reimburse_screen_new
      and "setTimeRange" in reimburse_screen_new
      and "setPurposeFilter" in reimburse_screen_new)
check("T-155-REIMB-03 报销单批量操作接线",
      "batchSubmit" in reimburse_screen_new and "batchReceive" in reimburse_screen_new
      and "batchReject" in reimburse_screen_new and "batchDelete" in reimburse_screen_new)
check("T-155-REIMB-04 报销单快速选择单测存在", os.path.isfile(
    "app/src/test/java/com/azu/bookkeeper/domain/usecase/finance/ReimburseQuickSelectPolicyTest.kt"))

# ============================================================
# 汇总
# ============================================================
total = passed + len(failed)
print(f"\n{'='*60}")
print(f"v1.4.2 静态一致性测试: {passed}/{total} PASS, {len(failed)} FAIL")
if failed:
    print("FAIL 清单:")
    for f in failed:
        print(f"  - {f}")
    print(f"\n退出码 1 —— 请修复后再推送。")
    sys.exit(1)
else:
    print("\n全部通过。Pipeline 旁路运行，不阻塞旧识屏链路。")
    print("冻结文件 PaymentScreenRecognizer SHA 已钉住。")
    print("种子签名全部 verified=false、autoCommit=false，观察模式零风险。")
