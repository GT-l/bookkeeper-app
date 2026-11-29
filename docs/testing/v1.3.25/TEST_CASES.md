# v1.3.25 测试用例

目标：**通用规则替代特调、支持英文商户、事件不投递时仍能自动触发**。

## 一、通用 OCR 归一化（不特调）

新增 `OcrTextNormalizer`，在识别入口一次性做字形归一化：

```
戶→户   狀→状   聞→间   銀→银   態→态   務→务   單→单   號→号
時→时   間→间   額→额   餘→余   錢→钱   費→费   標→标   網→网 …
：→:    ￥→¥    ，→,    ；→;
```

接入点：`PaymentTextAnalyzer.analyze()`、`PaymentMerchantLocator.locateAboveAmount()`、
`WechatPayFinalPageResolver.isFinalPayPage()`。下游词表只维护简体一套。

**不做单字级语义猜测**（例如全局 `闻→间` 会误伤「新闻」）。形近字误识只在固定搭配上做
词组级归一化（`时闻→时间`、`眼务→服务`），集中在一个表里管理，不散落到业务词表。

| 用例 | 输入 | 期望 |
|---|---|---|
| TC-N1 | `商戶全称` | `商户全称` |
| TC-N2 | `当前狀态` | `当前状态` |
| TC-N3 | `支付时闻` | `支付时间` |
| TC-N4 | `中信銀行储蓄卡` | `中信银行储蓄卡` |
| TC-N5 | 归一化两次 | 结果不变（幂等） |

对应单测：`OcrTextNormalizerTest`（3 项）。

上一版硬编码的「商戶全称 / 当前狀态 / 支付时闻 / 商戶」特例词表**已删除**，
静态脚本 `T-ANY-03` 钉住这一点。

## 二、英文商户

- 标签：`Merchant` / `Merchant Name` / `Payee` / `Beneficiary` / `Store`（大小写不敏感）。
- 拆行拼接：金额上方先遇到英文后半段时，自动与前一行英文拼接
  （`Apple Distribution International` + `limited` → 完整名）。
- 短英文渠道标记（如 2~4 字母的 UI/渠道标识）按**长度结构规则**排除，不硬编码具体字符串。

| 用例 | 输入 | 期望商户 |
|---|---|---|
| TC-E1 | `Merchant: Apple Store / ¥6.00 / Payment Method: Visa` | `Apple Store` |
| TC-E2 | `Apple Distribution International / limited / ¥6.00` | `Apple Distribution International limited` |
| TC-E3 | `Payee: Apple Store / ¥6.00` | `Apple Store` |
| TC-E4 | 既有回归：`Apple / -16.00 / … / 商户全称 / Apple Distribution International / limited` | `Apple Distribution International limited` |

对应单测：`PaymentMerchantLocatorTest`、`PaymentTextAnalyzerTest`。

## 三、主动扫描触发（事件不投递时）

真机诊断证据：`今天 1090 条（支付应用 0 条） · 最后一条 com.azu.bookkeeper`。
微信支付页没有投递任何无障碍事件，事件驱动链路收不到。

方案：无障碍服务连接后启动主线程定时扫描（2.5 秒），读 `rootInActiveWindow` 当前窗口文本，
仅当包名命中支付白名单时才交给 `processScreenText()`。

- `processScreenText()` 由事件链路与扫描链路**共用**，判定口径不会漂移；
- 重复提交仍由 `submitCapture()` 的指纹 + 静默期拦截；
- 服务 `onDestroy()` 必须 `removeCallbacks`，避免 Handler 持有实例；
- 不扫描非支付应用，不扩大监听权限。

| 用例 | 验证点 |
|---|---|
| TC-P1 | 服务连接日志出现「主动扫描已启动 间隔=2500ms」 |
| TC-P2 | 微信支付结果页停留 2~3 秒即自动提交，无需摇一摇 |
| TC-P3 | 同一页停留 30 秒只记一笔（指纹 + 静默期） |
| TC-P4 | 打开微信聊天页 / 非支付应用，不产生任何提交 |
| TC-P5 | 关闭无障碍后扫描任务停止，无持续唤醒 |

## 四、回归

- 静态检查 497/497（含 `T-POLL-09` / `T-ZH-08` 冻结哈希）。
- CI 单测全绿；人工回归：
  1. 繁体 OCR 账单页 → `¥21.60 / 聚客互动`，不再出现 `单号` 或 `一21.60`；
  2. 英文商户页 → 商户显示完整英文名；
  3. 微信支付成功页不摇一摇，等待 2~3 秒应自动记账。
