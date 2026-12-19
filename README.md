# 少花点儿 · Android 记账 App

**纯本地记账应用。** 手动记 / 自动识屏 / 一键补记三条路都能进账，数据用 SQLCipher 加密后只存在这台手机上；只有你在关于页主动点「检查更新」时才会联网读取 GitHub Releases。

当前版本 **v1.5.8**（versionCode 64，Release 包，Android 8.0+）

> 发布包为 release 构建（`debuggable = false`），签名与旧包一致，可直接覆盖安装，账单不丢。

---

## 这一版（v1.5.8）

- **修复底栏闪退**：系统清后台后恢复 App 时点首页 / 预算 / 统计偶发崩溃，改为直接用已知起点路由跳转并加兜底。
- **支付宝转账收款不再记成支出**：新增收款方视角结构判据（收款成功 / 已存入余额 / 付款方 / 收到转账 等），覆盖四个方向汇流点；双方视角共存时不猜、保持原判。
- **标注偶发保存失败已修复**：截图 OCR 拿不到来源包名的页面也能标注落库，空选时给明确提示。
- **减少「被系统杀死」误报**：心跳不再只在亮屏写，超时阈值放到 10 小时，整夜息屏不再误报。

<details>
<summary>往期版本要点（v1.5.7 ~ v1.5.0）</summary>

| 版本 | 要点 |
|---|---|
| v1.5.7 | 标注学习成果重启后从已落库标注自动重建（位置 / 用途词），修复备注 / 商品多选没落库。 |
| v1.5.6 | 标注页按数据库字段分组挑（金额 / 用途文字 / 商品 / 备注 / 用途分类 / 方向），每行带屏幕位置；商品 / 备注多选；位置辅助识别 + 用途文字双向匹配。 |
| v1.5.5 | 其他支出明细自动分类（页面标注 > 历史同类 > 规则 > 分类名）、结果可逐条取消、剩余账单多选加同一用途、现场新建用途、报销单按整时间段 / 整用途批量操作。 |
| v1.5.4 | 标注用途改软件现有分类；被静默杀死后再打开明确提示并复查无障碍；金额候选只留数值（`-5.95` 自动去符号）；主动识屏「上级页 + 当前页」联合判定；抖音视频流整轮跳过。 |
| v1.5.3 | 备注识图结果多选；订单用途匹配用户自建标签；标注页显示并新建用途；Migration 7→8。 |
| v1.5.2 | 「记错了」一步到位（删账 + 负反馈）；逐行标注挂「改一下」；弹窗缩短；已登记订单不再出现在最近三十条；识图结果两列全展示；无障碍纠偏与夜间保活。 |
| v1.5.1 | 识屏失败先截图 OCR；有文字却抽不到金额时逐行标注金额 / 用途 / 备注 / 方向，按页面指纹存为下次识别依据，可导出 JSON 配置；Migration 6→7。 |
| v1.5.0 | 通知栏识屏主动收起面板 / 面板后读取目标窗口；手动识屏页面学习（同页 7 天内 3 次后自动旁路）；Migration 5→6。 |

更早版本（v1.4 及以下）的完整变更见 [Releases](../../releases)。

</details>

---

## 能做什么

- **手动记账**：支出、收入、转账；金额按「分」存储（整数运算，不碰浮点）；按日分组、搜索筛选、周期账单、多账本、分类两级、标签、资产账户与余额联动。
- **自动识别账单**（全部本地处理，不联网）：
  - 无障碍节点读屏（主链路，不怕防截屏）→ 截图 OCR 兜底；
  - 支付通知监听、银行扣款短信；
  - 中英双语 OCR：中文模型为主，混排 / 英文页按行框合并拉丁模型结果；
  - 商户按「居中带 → 金额上溯 → 显式标签」确定性定位，通道名、页脚署名、促销按钮一律排除；
  - 识别不清时弹小卡片确认或转完整表单，**宁可漏记不可错记**。
- **一键记一笔**：桌面快捷方式、桌面小组件、常驻通知按钮、悬浮球（单击记账 / 长按识屏 / 双击收起）、摇一摇（独立前台服务）、可选指纹四向滑动。
- **常驻通知**：今日支出、本月支出、预算剩余、最近一笔、今日笔数；样式与显示项可自选。
- **预算与报表**：总预算未设置时按分类预算求和；预算页有日均可用与超支提醒；7 个统计视图（概览 / 支出 / 收入 / 趋势 / 分类 / 账户 / 标签），图表点击可下钻到账单。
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
- 卸载 App 会连同数据一起删除；重要数据请先用「备份与恢复」导出。
- 权限用途：无障碍用于读取支付页文字（仅在你主动识屏或开启自动记账时工作）、通知使用权与短信用于识别支付通知 / 银行短信、悬浮窗仅用于悬浮球。全部可在系统设置里随时关闭。
- 复制诊断 log 只含本机识别轨迹与预览，不落完整账单隐私。
- 逐行标注与用途标签只存在本机加密数据库；「导出识别标注配置」由你主动触发，App 不联网上传。位置与用途词库只在运行内存参与识别，不写库、不上传。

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
