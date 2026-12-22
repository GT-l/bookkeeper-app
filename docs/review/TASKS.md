# 整改交接单

基线 v1.6.2，详见[审查报告、复现命令与验收记录](README.md)。**v1.6.3 已逐项整改完成**（JVM 单测与静态门禁见下）；设备验证未执行项已在 README「下一轮设备与集成验收」明确留项。

|状态|编号|建议工作范围|完成判据|
|---|---|---|---|
|[x]|P0 R01|备份页、本地路径和外部文件读取|两种入口可恢复，取消和解密失败保留原数据|
|[x]|P0 R02|备份版本、关联表与附件|财务快照一致，旧包兼容，恢复失败可回滚|
|[x]|P0 R03|BillRepositoryImpl、BillDao|并发改删后余额与流水重算一致|
|[x]|P1 R04|周期编辑、模板和 Worker|非默认账本也按期生成，补跑不重复|
|[x]|P1 R05|导入去重、手动保留、查询键|三项去重验收通过，另补强制保留端到端用例|
|[x]|P1 R06|转账校验、分类缓存|缺目标不可导入，同名收支分类 ID 独立|
|[x]|P1 R07|批次提交、导入报告和重试|501 行故障注入与缺账户用例通过，重试不重复|
|[x]|P1 R08|账单编辑和识别来源|只修改金额后仍可识别来源、查标注和纠错|
|[x]|P1 R09|关键词与上下文分类|打车、药店验收通过，原有分类测试无回退|
|[x]|P1 R10|导出失败处理|查询失败不写空表，真实空表与错误可区分|

## 协作建议

- R01、R02 共用备份仓储，先约定文件格式及兼容边界。R03 和 R05 都可能修改 BillDao，合并时复核查询签名和事务。
- R05–R07 共用导入预览和提交逻辑，建议按编号依次处理，避免重复修改行状态模型。R04 与 R08 共用账单编辑器，保留对方新增字段。
- 先运行报告中的独立验收命令复现，再将修复对应的断言迁入常规测试目录。不要删除失败断言或改成接受错误结果。尚未整改的其他独立用例仍会失败，可按测试类和方法筛选。
- 提交前运行常规单测、静态检查及相关集成测试。对没有执行的设备验证明确留项，勿以 JVM 测试替代。

## 整改结果（v1.6.3）

|编号|状态|改动要点|JVM 验证|设备 / 集成待验证|
|---|---|---|---|---|
|R01|已修复|本地列表恢复改 `onRestoreLocal` 直接只读校验私有路径；外部文件复制到 `backup_import/<uuid>/` 保留原名，校验通过才确认，失败/取消清理临时副本|`BillEditViewModelTest` 不涉及；备份走 `BackupPayloadValidatorTest` + 真机项|同安装环境备份 A→加 B→列表恢复/原名文件恢复只留 A；改名/损坏/取消/不可用密钥不清库不残留（真机）|
|R02|已修复|`BackupPayload` v2：一致读事务快照 + 全部财务/学习表 + 附件清单；恢复前校验主键/外键/余额；v1 兼容不清空新表；恢复单事务回滚|`BackupPayloadValidatorTest` 7 例；`Export` 等旧测试无回退|跨备份点修改报销/还款/预算/附件后恢复核对、模拟恢复中断回滚（真机）|
|R03|已修复|`updateWithBalanceTx`/`deleteWithBalanceTx` 事务内读旧账 + 影响行数=1 + 余额差额；冲突 `E_DB_CONFLICT`|编译通过；纯逻辑 `BalanceMath` 旧测通过|Room 集成并发测试（需设备/instrumented，未执行）|
|R04|已修复|模板与发生记录分离、`Migration_9_10`、`RecurringRepository`、Worker 全账本补跑、`BillEditViewModel.syncFromBill`、编辑页说明|`RecurringScheduleTest` 10 例 + `BillEditViewModelTest` 2 例（同步模板）|可控时钟 Worker 每日/每周/月底/闰日/截止当天/漏跑两天/同日重跑/非默认账本逐笔余额（真机/集成）|
|R05|已修复|`DedupKey` 补方向与转入账户；`forcedKeep` 独立；提交/批量写入不再吞掉手动保留行；未建账户 FNV 临时 id|`BookReviewAcceptanceTest` 3 例去重 + `CommitAcceptanceTest` 强制保留端到端|—|
|R06|已修复|`BillValidation` 共享；预览缺目标/同账户/未解析报错；分类缓存键含账本+方向+规范化名称|`BookReviewAcceptanceTest` / `CommitAcceptanceTest` 转账与同名分类用例|—|
|R07|已修复|`BulkInsertOutcome` 已提交边界；报告 `failures` + `uncommittedRows` + 互斥计数校验；`retryUncommitted` 只重试未提交行|`CommitAcceptanceTest` 501 行故障注入 / 缺账户 / 强制保留|—|
|R08|已修复|`BillEditViewModel` 保存从 `originalBill` 复制识别上下文，校对状态按明确动作更新|`BillEditViewModelTest` 只改金额保留来源并可查标注|真机从标注页复验（留项）|
|R09|已修复|`CategoryKeywordGuesser` 剥离导航文案、多字加权、首行商户加权、单字降权、并列返回 null|`BookReviewAcceptanceTest` 打车 / 药店 + 旧 `CategoryKeywordGuesserTest` 无回退|—|
|R10|已修复|`ExportTableBuilder` 纯函数；查询失败不写表、保留原文件、区分空区间|旧导出测试通过|真机 CSV/XLSX 回读 501 行（含转账/同名分类/重复/错误行，留项）|

复测命令与结果（本机 macOS、JDK 17、Gradle 8.9，离线）：
- `gradle --offline testReleaseUnitTest`：878 例通过，0 失败 / 0 错误 / 0 跳过。
- `python3 scripts/verify_v1_4_2.py`：289/289 通过。
- `gradle --offline assembleRelease`：结果见 CI / 本机记录。
