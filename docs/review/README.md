# 少花点儿功能审查与整改清单

[最新复查 · v1.7.7 基线、微信触发、通知栏、大账本实验与后续整改](SYSTEM_AUDIT_V177.md)

[支付宝首页与重复记账、微信四类账单回归及真机验收](PAYMENT_PAGE_REPLAY.md)

[v1.7.6 改动说明 · 自动识别、辅助学习、跨应用去重与短信通知排查](RECOGNITION_V175.md)

[查看可分派的整改交接单](TASKS.md)

## 历史记录 · v1.6.2

审查基线为 `a86e56d`（68）。范围是 README 第 3、11–22、48–61 行的用户承诺和直接影响账目正确性的路径。下文 Kotlin 路径相对 `app/src/main/java/com/azu/bookkeeper/`。本轮仅增加测试与文档。**建议先解决恢复和余额一致性问题，再发布涉及账目写入的版本。**

## 功能对照

|介绍中的能力|代码核查结果|仍需验证或整改|
|---|---|---|
|手动收支、转账、账户余额、周期、多账本|有编辑器、金额工具、余额事务及定时任务。周期选项可选，但正常新增的模板不会被执行|R03、R04、R08。多账本需验证切换后原账本仍按期入账|
|无障碍、OCR、通知、短信、纠错与打车分类|有 PaymentAccessibilityService、PaymentNotificationListenerService、SmsBroadcastReceiver 和两条链路共享的词表|R08、R09。服务连接、系统截图限制与 OCR 实际准确率未做真机结论|
|快捷记账、常驻通知与预算|有 QuickCaptureWidget、ShakeQuickAddService、NotificationWorker。Budget.effectiveTotalLimitFen 优先显式总额，否则合计正值分类额度，通知和组件均引用|实测权限撤销、熄屏、跨月和分类预算更新后的显示同步。四向指纹只在支持手势的设备验证|
|报表与筛选|StatisticsScreen.kt:211 起有概览、两张分类饼图、趋势、分类明细和账户分析分支|用相同账本和时间范围对账，验证转账不虚增收支、饼图点击明细合计与圆心一致|
|CSV / XLSX 导入和导出|预览、批量入账、两种输出格式入口均存在|R05–R07、R10。单测传入解码后的表格，不覆盖真实文件解析和系统文件选择器|
|本地加密备份、恢复与存储整理|可生成加密文件，恢复入口和快照完整性有缺陷。StorageAuditViewModel 有清理路径|R01、R02。验证清理后仍可查看附件、恢复备份|
|本地存储与用户发起更新|AboutViewModel.checkForUpdate 调用 GitHub 检查和下载。README 已明确不保证被强制停止后自启|未做网络抓包，无法仅凭源码证明运行期零额外请求。README 第 3 行还应说明更新时会下载 APK|

## P0 · 可能无法恢复或产生错误余额

### R01 两个恢复入口没有可靠的读取路径（代码和依赖字节码核查）

- 本地列表在 `ui/backup/BackupScreen.kt:206` 将绝对路径交给 `BackupViewModel.kt:88–109`。它和文件选择器共用 importBackupFile，最终 `data/local/file/BackupDataSource.kt:31–40` 用 ContentResolver 打开无 URI scheme 的路径。应让本地列表直接进入确认，校验私有备份路径，不做外部导入。
- 外部文件导入把密文改成 restored_随机前缀的名称。`EncryptedFileDataSource.kt:38–55` 通过 AndroidX EncryptedFile 读写。核对当前 security-crypto 1.1.0-alpha06 的 classes.jar 可见读写均把 File.getName() 作为关联数据。改名后即使同一设备也可能无法解密。外部文件应在独立临时目录保留原始文件名，验证可解密、格式和版本后才提示覆盖，取消或失败时清除临时副本。不要承诺卸载重装或换机后能用原设备密钥恢复。
- 验收用一次性测试账本，备份 A 后新增 B，分别从列表和同安装环境分享出的原名文件恢复，确认只有 A。再试改名、损坏、取消、不可用密钥，均不得清库或残留伪备份。尚未在 Android 设备执行。

### R02 快照范围小于数据库范围（静态核查）

`data/repository/BackupRepositoryImpl.kt:44–128` 与 `data/local/db/BookkeeperDatabase.kt:56–84` 对照，退款、报销、债务、还款、分期、年度预算、标注与反馈等未进入快照。恢复只替换部分表，恢复前后的关联可能混用。BillImageEntity 仅存路径，文件缺失时不能靠该快照恢复图片。创建时逐表读取也没有同一读事务，可能抓到不同时间点的账单和余额。

先定义财务必备表、可选学习数据和缓存清单。用一致性读事务生成版本化快照，附件带清单和完整性检查，恢复前验证外键引用及余额，旧包明确列出缺失范围，避免盲目清空新表。验收须跨备份点修改报销、还款、预算和附件，恢复后核对每条关联与余额，模拟恢复中断确认整笔回滚。

### R03 并发编辑或删除可重复调整余额（静态时序分析）

`data/repository/BillRepositoryImpl.kt:99–122` 在事务外读旧账，`data/local/db/dao/BillDao.kt:252–255` 更新和删除不返回影响行数。若两次删除均先读到同一笔 100 元支出，第二次删除即使影响 0 行，仍会再加回 100 元。编辑与删除交错也存在类似风险。

将读取、条件写入及余额差额合并放入同一 Room 事务，要求影响恰好一行，否则返回冲突且不调整余额。用两个协程同步发起删除、改额与删除、跨账户修改，验收以期初余额加全量流水重算为准。此项需 Room 集成测试，未声称已在真机复现。

## P1 · 用户操作与结果不一致

### R04 周期账单在普通创建路径上无法生效

`ui/bill/BillEditViewModel.kt:299,320–334` 只设置 cycleType，`domain/model/Bill.kt:24` 默认 cycleEndTime 为 0，`worker/RecurringBillWorker.kt:30–52` 要求截止时间大于当前时间，且只扫描默认账本。直接放宽条件还会让复制出的账单继续携带周期属性，成为新的模板。

明确 0 表示无截止日期或要求选择有效截止日期。模板与发生记录分离，按模板 ID 和发生日期唯一入账，按账本补跑缺失周期，失败可重试。按本地日历从原始锚点计算，避免固定 24 小时和 1 月 31 日逐月漂移。验收每日、每周、月底、闰日、截止当天、后台漏跑两天、同日重跑和非默认账本，逐笔核对余额。

### R05 导入去重会吞掉有效流水和用户选择

`domain/usecase/importflow/PreviewImportUseCase.kt:109–126` 无条件进行文件内去重。相同秒、账户、金额和备注的收支以及向不同账户的转账共用键，`domain/model/Bill.kt:46–72` 与 `BillDao.kt:146–150` 均未区分方向和转入账户。预览点“仍然导入这一行”只清除 duplicate 标记，提交时 CommitImportUseCase:97–105 与 BulkInsertBillsUseCase 重新过滤。

将自动检测、用户强制保留、跳过设为独立状态。统一预览、提交和数据库查询的判重字段，未建账户使用稳定临时身份。按下文用例验证关闭检测保留两条，同秒同额一收一支净额为零，两个转入账户各收一次，手动保留的重复行仅增加选中的一条。

### R06 转账缺少目标仍可入账，同名分类可能跨方向复用

PreviewImportUseCase:99–107 将空转入账户设成转出账户，绕过 `domain/usecase/bill/AddBillUseCase.kt:38–45` 的手动校验。BalanceMath 对同账户先减再加，净额为零。CommitImportUseCase:169–190 的分类缓存只用名称，收入和支出新建同名分类会复用首个 ID。

导入和手动入口共享转账校验。目标为空、相同或未解析时阻止提交并要求补全。分类键至少含账本、方向和规范化名称。验收检查账户余额和分类 ID，不能只看成功行数。

### R07 导入失败报告与实际入账不一致

BulkInsertBillsUseCase 分批调用 BillRepositoryImpl:125–139，各批独立提交。第 501 条失败时，CommitImportUseCase:106–125 报全部失败，ImportViewModel:495 起仍按成功结果显示。另有账户或分类解析失败在第 79 行附近被 mapNotNull 丢弃，未计入失败。用户按报告重试可能重复入账。

按原始行号记录已提交批次和失败原因，报告部分成功并只允许重试未提交行，或明确采用整单原子提交。确保成功、失败、重复、跳过互斥且总和等于源行数。验证 501 行第二批失败、账户解析失败、重试及余额守恒。

### R08 编辑自动账单会丢失识别上下文

BillEditViewModel:170–174 依赖原文和包名查标注，但在 320–345 行重新构造 Bill，未带回 sourcePackage、ocrRawText、captureType、截图路径与校对状态。UpdateBillUseCase 和 BillRepositoryImpl 仅保留部分时间字段。建议从旧记录复制允许编辑的字段，校对状态由明确动作更新。自动入账后只改金额，重新打开应仍可调出原标注并纠错。

### R09 泛词优先导致误分类

CaptureCoordinator:293,375–381 拼接商户、备注与全页文字。CategoryKeywordGuesser 先按组再按子串返回，“页面”的“面”会抢在滴滴之前，“药店”的“店”会抢在医疗之前。优先商户和明确业务词，降低单字权重，清除导航文案，冲突时交给用户确认。验收同时保留原有外卖和无关键词用例。

### R10 读取失败可能导出空表并提示成功

`ui/export/ExportViewModel.kt:149–164` 把查询错误降级为空列表。区分查询失败和正常空区间，读取失败时不调用 writeTable，保留原目标文件，显示可重试错误。分别模拟错误、空账本及含逗号换行的真实流水，验证 CSV 和 XLSX 回读金额、方向和行数。

## 验证记录与复测方法

在仓库根目录执行，环境为 Linux、JDK 17、Android SDK 35、Gradle 8.9。仅运行 JVM 测试与静态核查，未安装 APK 或连接真机。Gradle 对 AGP 8.5.2 配合 SDK 35 发出兼容性提示，本次编译成功。

|命令|本次结果|用途|
|---|---|---|
|`bash gradlew testReleaseUnitTest`|849 项通过，0 失败，0 跳过|常规套件，含新增 6 项|
|`python3 scripts/verify_v1_4_2.py`|281/281 通过|旧版静态一致性检查，不代表运行时功能完整|
|`bash gradlew -I docs/review/reproduce.gradle testReleaseUnitTest --tests '*AcceptanceTest'`|9 项断言失败，0 执行错误，0 跳过|单独复现下列未整改行为，退出码 1|

普通回归测试在 `app/src/test/java/com/azu/bookkeeper/domain/usecase/importflow/`，覆盖混合收支与异常行、毫秒和空白归一化、库内重复检测开关、不同备注和金额、跨批顺序、跳过和重复行不写入。测试调用生产用例，仓储用 MockK 模拟，批次写入仅记录模拟调用。验收用例位于 [cases](cases/)，仅通过 [reproduce.gradle](reproduce.gradle) 显式加入测试源集。修复后将对应方法移入常规源集，避免长期脱离 CI。两条 Gradle 命令共用结果目录，需在下一次运行前保存 XML。

|编号|验收用例|期望|基线实测|
|---|---|---|---|
|R05|disablingDedupKeepsIdenticalRowsWithinFile|关闭检测后有效 2 行|1 行|
|R05|equalIncomeAndExpenseAreNotDuplicates|同额收支保留 2 行|1 行|
|R05|differentTransferDestinationsRemainDistinct|向两个不同账户转账保留 2 行|1 行|
|R06|transferWithoutDestinationRequiresCorrection|缺目标须修正|可直接导入|
|R06|sameCategoryNameInDifferentDirectionsUsesSeparateIds|分类 ID 为 11、12|11、11|
|R07|partialFailureReportsRowsAlreadyCommitted|第二批失败后成功 500 行|写入模拟记录 500，报告 0|
|R07|missingAccountIsReportedInsteadOfSilentlyDropped|未解析账户计 1 行失败|失败 0 行|
|R09|pageChromeDoesNotOverrideTaxiMerchant|滴滴出行含“查看订单页面”归交通|餐饮|
|R09|pharmacyIsMedicalDespiteGenericStoreSuffix|平安药店归医疗|购物|

### 下一轮设备与集成验收

**v1.6.3 整改后状态**：R01–R10 的 JVM 可测部分已修复并通过单测（见 TASKS.md 整改结果）；以下设备与集成验收项仍未执行，不作「已在真机验证」结论。

仅用临时账本和合成凭证。记录系统版本、构建号、触发步骤、入账前后流水数与余额差，诊断材料中去掉真实账号和截图。

1. R01–R03 优先做同安装环境备份往返、失败不覆盖和并发写入测试。用独立连接重新查询落库结果，不能仅依据界面提示判定。
2. R04 用可控时钟触发 Worker，覆盖连续两次执行和跨账本切换。R08 对同一笔自动账单做金额编辑，再从标注页验证来源。
3. 对同一笔模拟支付依次发出节点、通知、短信，期待只入账一次。对相同金额不同订单期待两笔。Android 11 以上分别禁用截图、断开服务、模拟空白帧，核对原因提示和摇一摇授权入口。防截屏页面不应静默生成账单。
4. 用同一份 501 行数据分别生成 CSV、XLSX，包含转账、同名分类、重复行与错误行，核对报告、流水和账户余额。按 R10 对导出结果重新解析比对。
