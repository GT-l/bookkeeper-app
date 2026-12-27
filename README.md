# 少花点儿 · Android 记账 App

[v1.7.9 真机识屏修复 · 退款按钮误杀、实付跨行、订单号换行、备注清洗](docs/review/RECEIPT_FIX_V179.md)

**纯本地记账应用。** 手动记 / 自动识屏 / 一键补记三条路都能进账，数据用 SQLCipher 加密后只存在这台手机上；只有你在关于页主动点「检查更新」时才会联网读取 GitHub Releases 并下载 APK。

当前版本 **v1.7.9**（versionCode 79，Release 包，Android 8.0+）

> 发布包为 release 构建（`debuggable = false`），签名与旧包一致，可直接覆盖安装，账单不丢。

---

## 这一版（v1.7.9）

**按真机逐 App 实测结果修复购物与消费订单详情的识别漏网、金额误抽与备注噪声**；数据库结构不变（仍为版本 10）。

- **P0 门禁修复**（`RefundPageGuard` / `PaidAmount` / `OrderIdLineJoiner` / `ConsAppOrderRecognizer` / `BillPagePolicy` / `WechatReceipt` / `PaymentAccessibilityService`）：「申请退款」按钮词与退款表单上下文拆开判定，拼多多已完成订单不再被退款守卫误杀（真退款申请表单照拦）；「立即购买」只在没有完成态与订单凭据时拦截（底部推荐模块不再误杀已完成详情）；京东跨「共減¥45.4」行取「合计¥183.6」、唯品会剥「（共减¥10.58）」括号取实付、闲鱼「成交价」跨行取金额、1688「总实付」优先于商品行「实付」；订单号允许跨空行 / 「复制」行拼接，小红书 15~24 位长单号锚点、肯德基「订单详情 / 取餐号 + 实付」锚点放行；节点残留「待付款」不再静默堵死截图复核（密码 / 聊天 / 支付首页仍硬拦），并补齐拒绝原因日志。
- **P1 识别质量**（新 `OrderRemarkResolver` / `ReceiptTimeResolver`，改 `CaptureCoordinator` / `FieldExtractor` / `ScreenRepeatGuard` / `AutoRecordUseCase` / `PaymentTextAnalyzer`）：清洗备注里的 `WebView` 类名、`订单号+复制`、状态栏网速时钟与「快照 / 好评 / 共减」噪声，按店铺行补真实商户与商品标题（原商户干净且商品名为空时保持不乱猜）；金额新增「最高减 / 共减 / 已减」排除词与「在线支付 / 成交价」标签；交易时间只认支付 / 付款 / 下单 / 交易时间标签，排除有效期 / 入住离店 / 星期日期；近白帧 / OCR 不足 20 字自动延迟重截（最多 2 次）；主凭据页优先主链入账，自动入账后 3 分钟内按订单号 / 金额分钟键抑制重复确认卡。
- **真机 ML Kit 兼容与随附修复**：统一 OCR 文本归一（`y`→`¥`、`共滅→共减`、`送迭达→送达`、`編→编` 等），兼容闲鱼「订单缩号」长单号、饿了么单号排在标签上一行与「分钟送达」、无符号「合计183.6」先剥优惠再取金额；`Money.parse` 兼容中文输入法全角句号 `。`；首页滑删粉色「删除」背景不再透过玻璃卡漏底。随本版一并发布微信识屏链路恢复修复（前台窗口优先 activeRoot、SystemUI 残留 isActive 不误判面板、节点预算提至 1600/2.5s、自绘空壳截图兜底后保留节点识别）。
- **验证**：Debug / Release 各 978 项 JVM 单测 0 失败 0 跳过（含真机 OCR 原文回归 `RealReceiptRegressionTest`）；静态门禁 289/289。真机逐 App 实测与清理记录见 [docs/review/RECEIPT_FIX_V179.md](docs/review/RECEIPT_FIX_V179.md)。

<details>
<summary>往期版本要点（v1.7.8 ~ v1.5.0）</summary>

| 版本 | 要点 |
|---|---|
| v1.7.8 | 修复微信账单触发链路与通知栏误判（大面板需宽半屏高 1/3、只发专用收起动作）、高分候选去重事务内一次查重、报表按日汇总与搜索 SQL 分页、识屏日志去屏幕原文与商户（943 例测试通过）。 |
</details>

---

## 能做什么

- **手动记账**：支出、收入、转账；金额按「分」存储（整数运算，不碰浮点）；按日分组、搜索筛选、周期账单、多账本、分类两级、资产账户与余额联动。
- **自动识别账单**（全部本地处理，不联网）：
  - 无障碍节点读屏（主链路，不怕防截屏）→ 截图 OCR 兜底；
  - 支付通知监听、银行扣款短信；
  - 中英双语 OCR：中文模型为主，混排 / 英文页按行框合并拉丁模型结果；
  - 商户按「居中带 → 金额上溯 → 显式标签」确定性定位，通道名、页脚署名、促销按钮一律排除；
  - 识别不清时弹小卡片确认或转完整表单，**宁可漏记不可错记**。
- **一键记一笔**：桌面快捷方式、桌面小组件、常驻通知按钮、悬浮球（单击记账 / 长按识屏 / 双击收起）、摇一摇（独立前台服务）、可选指纹四向滑动。
- **常驻通知**：今日支出、本月支出、预算剩余、最近一笔、今日笔数；样式与显示项可自选。
- **预算与报表**：总预算未设置时按分类预算求和；预算页有日均可用与超支提醒；6 个统计视图（概览 / 支出饼图 / 收入饼图 / 趋势图 / 分类明细 / 账户分析），图表点击可下钻到账单。
- **数据进出**：CSV / XLSX 导入向导、CSV / Excel 导出、本地加密备份与恢复、存储排查与一键整理数据库。

标准 Android 沙盒内做不到的（全局交易事件、被强杀后无条件自启）没有实现；识别不到时用「记一笔」补记即可。

## 下载安装

从 [Releases](../../releases) 下载最新 `bookkeeper-debug.apk`（Android 8.0+ / API 26+）：

```bash
adb install -r bookkeeper-debug.apk
```

每次 push 到 `main`，GitHub Actions 会自动构建、跑单元测试，并把 APK 更新到对应的 Release。

> 签名说明：v1.2.1 起 CI 使用仓库内固定密钥（`keystore/bookkeeper-debug.p12`，仅用于自用、不能上架）。所有后续版本可直接覆盖安装，账单不丢。覆盖安装后系统可能撤销无障碍授权，重新打开一次开关即可。

## 技术栈

Kotlin + Jetpack Compose（Material3 / Navigation）、MVVM + UseCase + Repository、Hilt（KSP）、Room + SQLCipher、DataStore、EncryptedFile、Coroutines / Flow、WorkManager、ML Kit 离线 OCR（中文 + 拉丁模型）、Glance 小组件、MPAndroidChart、Apache POI。构建环境：JDK 17、Android SDK Platform 35、Gradle 8.9。

```bash
./gradlew assembleRelease      # 构建（CI 同款，带固定签名）
./gradlew testReleaseUnitTest  # 单元测试
python3 scripts/verify_v1_4_2.py  # 静态一致性测试
```

ADB 一键解除受限设置 / 自动恢复见 [`scripts/android_unlock_accessibility.sh`](scripts/android_unlock_accessibility.sh)（`unlock` / `grant` / `restore`）。

## 项目结构

```
app/src/main/java/com/azu/bookkeeper/
├── core/          常量、工具、安全正则、崩溃探针、遗留清理、DI
├── data/          Room / DAO / DataStore / 加密文件 / Repository 实现
├── domain/        模型、Repository 契约、UseCase
├── automation/    识屏管线、权限引导、无障碍服务、前台服务、OCR、去重
├── ui/            Compose 页面（home / profile / bill / stats / budget / settings …）
└── worker/        WorkManager 定时任务
```

金额、静默期、缓存、指纹策略、订单号、OCR 退避、轮询间隔、通知栏隔离等规则全部抽成纯函数并有 JVM 单测；CI 每次全量执行静态检查 + 单元测试。冻结的 `PaymentScreenRecognizer` 词表与主判定不随业务迭代改动，新规则放在调用方。

## 数据与隐私

- 账本、账单、账户全部存在本机 `bookkeeper.db`（SQLCipher 加密），密钥由 Android Keystore 保管的 EncryptedSharedPreferences 托管。
- 没有账号体系、没有服务端、不采集任何统计信息。
- 卸载 App 会连同数据一起删除；重要数据请先用「备份与恢复」导出。备份文件用本机密钥加密，只支持在当前安装环境恢复——卸载重装或更换设备后无法解密。
- 权限用途：无障碍用于读取支付页文字（仅在你主动识屏或开启自动记账时工作）、通知使用权与短信用于识别支付通知 / 银行短信、悬浮窗仅用于悬浮球。全部可在系统设置里随时关闭。
- 复制诊断 log 只含本机识别轨迹与预览，不落完整账单隐私。
- 逐行标注与用途分类只存在本机加密数据库；「导出识别标注配置」由你主动触发，App 不联网上传。位置与用途词库只在运行内存参与识别，不写库、不上传。

## 已知限制

- 固定密钥库签名（`keystore/bookkeeper-debug.p12`），仅供自己安装使用，未上架任何应用市场。
- 部分支付页面会拦截截屏（FLAG_SECURE），此时走无障碍读屏；两者都拿不到时会直接开表单让你手填。
- 各厂商 ROM 对后台与无障碍服务的限制不同；覆盖安装 / 侧载后授权可能被系统撤销，App 会在前台体检并以系统真实状态刷新开关。真机兼容自检清单见 [`docs/05_QA_SELF_CHECK.md`](docs/05_QA_SELF_CHECK.md)。
- 无 `原文=` 日志支撑的版式不写猜测规则；找不到明确标签的商品信息会留空待确认。

## 文档索引

| 文档 | 用途 |
|---|---|
| [README.md](README.md) | 项目主页：能力、安装、技术栈、隐私（本文件） |
| [docs/RELEASE_NOTES.md](docs/RELEASE_NOTES.md) | 功能全景 + 逐版变更记录 |
| [docs/05_QA_SELF_CHECK.md](docs/05_QA_SELF_CHECK.md) | 主流 ROM 真机兼容自检矩阵 |

完整历史变更以 [GitHub Releases](../../releases) 和 App「关于」页为准。
