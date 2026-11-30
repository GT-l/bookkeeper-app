# 少花点儿 · Android 记账 App

**纯本地记账应用。** 手动记 / 自动识屏 / 一键补记三条路都能进账，数据用 SQLCipher 加密后只存在这台手机上；只有你在关于页主动点「检查更新」时才会联网读取 GitHub Releases。

当前版本 **v1.3.32**（versionCode 39，Debug APK，Android 8.0+）

---

## 这一版（v1.3.32）改了什么

- **看视频时消息弹窗不再误触发**：下拉通知栏 / 状态栏节点被单独隔离——没有「支付成功 / 交易单号 / 商户全称 / 当前状态」等单笔凭据时整轮跳过，也不会再拿旧窗口的转账详情类名硬判成功页。
- 顺带继承 v1.3.31 的金额分口径统一、指纹手势条件注册、账单详情 60s 静默、收银台缓存防污染、OCR 失败退避、轮询自适应与主线程减负。

### 上一版（v1.3.31）已有

金额统一经 `Money.parse` 归到「分」，抖音订单不再反复提交；指纹回调仅在用户选择时注册，关闭即解绑；微信账单详情静默 60 秒；收银台缓存按包名 + 短窗 + 金额冲突防串账；严格订单号只认「标签 + 长数字」；群收款完成态支持但发起态拦截；OCR 连续失败 15/30/60/120s 退避并推送可感知通知；主动扫描与节点遍历下沉 IO，滑动更顺。

### 更早的 v1.3 系列

- **v1.3.30**：OCR 坐标级忽略区域，按真实页面尺寸切掉状态栏与页脚。
- **v1.3.29**：按真机日志修掉「账单已存在 / 仍记该笔 / 秒杀」被当商户的脏账；账单列表页不自动记账。
- **v1.3.28**：微信账单页点开不触发的结构性修复；OCR 中英双语按行合并；抖音订单页只认「实付」并补齐商品信息。
- **v1.3.27**：数据库空闲页回收（VACUUM）、页面装饰行过滤、无交易时间页的同屏守卫。
- **v1.3.26 及以前**：微信账单「LOGO 下方居中标题行」版面解析、通用 OCR 归一化、主动扫描兜底、转账 / 红包场景、静默入账与轻卡片提示。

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

> 签名说明：v1.2.1 起 CI 使用仓库内固定 debug 密钥（`keystore/bookkeeper-debug.p12`，仅用于调试，不能上架）。从 v1.2.1 起的所有后续版本可直接覆盖安装，账单不丢。覆盖安装后系统可能撤销无障碍授权，重新打开一次开关即可。

## 技术栈

Kotlin + Jetpack Compose（Material3 / Navigation）、MVVM + UseCase + Repository、Hilt（KSP）、Room + SQLCipher、DataStore、EncryptedFile、Coroutines / Flow、WorkManager、ML Kit 离线 OCR（中文 + 拉丁模型）、Glance 小组件、MPAndroidChart、Apache POI。

构建环境：JDK 17、Android SDK Platform 35、Gradle 8.9。

测试记录见 [`docs/testing/`](docs/testing/)（按版本目录）；静态一致性测试可执行 `python3 scripts/verify_v1_3_32.py`。ADB 一键解除受限设置 / 自动恢复见 [`scripts/android_unlock_accessibility.sh`](scripts/android_unlock_accessibility.sh)（`unlock` / `grant` / `restore`）。

```bash
./gradlew assembleDebug        # 构建
./gradlew testDebugUnitTest    # 单元测试
```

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
- 权限用途：无障碍用于读取支付页文字（仅在你主动识屏或开启自动记账时工作）、通知使用权与短信用于识别支付通知/银行短信、悬浮窗仅用于悬浮球。全部可在系统设置里随时关闭。
- 复制诊断 log 只含本机识别轨迹与预览，不落完整账单隐私。

## 已知限制

- Debug 签名，仅供自己安装使用，未上架任何应用市场。
- 部分支付页面会拦截截屏（FLAG_SECURE），此时走无障碍读屏；两者都拿不到时会直接开表单让你手填。
- 各厂商 ROM 对后台与无障碍服务的限制不同；覆盖安装 / 侧载后授权可能被系统撤销，App 会在前台体检并以系统真实状态刷新开关。
- 无 `原文=` 日志支撑的版式不写猜测规则；找不到明确标签的商品信息会留空待确认。
