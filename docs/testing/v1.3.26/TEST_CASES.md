# v1.3.26 测试用例

依据工单《微信账单界面全面重做适配》与真机诊断：
主动扫描已启动但零识别（微信节点为空直接返回，未走截图 OCR）。

## 一、主动扫描空转修复

| 问题 | 修复 |
|---|---|
| 扫描命中微信后读节点为空就返回 | `processScreenText` 不再对空文本早退，交给 UNKNOWN 分支触发截图 OCR |
| 截图 OCR 结果没有坐标 | `submitCapture(ocrLines=…)` → `CaptureEvent.ocrLines` → 协调器 → 解析器 |
| 扫描与事件判定不一致 | 两者都调用同一个 `processScreenText` |

## 二、OCR 行坐标

`OcrLine(text, left, top, right, bottom)`，`centerX = (left+right)/2`。
`OcrEngine` 从 ML Kit `Text.Line.boundingBox` 填充，`OcrResult` / `OcrIpcPayload` 透传，
`pageWidth/pageHeight` 来自 `InputImage`。

## 三、版面解析优先级（受微信账单适配模块约束）

| 优先级 | 条件 | 规则 |
|---|---|---|
| P0-a | 有坐标 | 取宽度 W，筛 `|cx - W/2| < 0.15W` 的居中行，按 y 升序，跳过状态/金额/时间/标签/黑名单 |
| P0-b | 无坐标或居中带无命中 | 金额行为锚点，先上溯 4 行，再下探 2 行（遇标签行停），同一套跳过规则 |
| P1 | 上两条都失败 | `商户全称 / 商家 / 店铺名称`：同行有值取同行，否则向下 ≤3 行 |
| P2 | 全部失败 | 留空 + `needsReview=true`，**不回填任何通道名** |

通道黑名单：财付通、网联、银联、微信支付、支付宝、快钱、易宝、拉卡拉、通联、汇付天下、
含「银行」的名称、支付服务、安全支付、支付机构、收单机构。

额外字段：`merchantFullName`（商户全称备用）、`paymentChannel`（支付方式）、
`merchantSource`（centerBand / aboveAmount / labelFallback / none）。

## 四、用例（工单样本）

| 用例 | 版式 | 期望 |
|---|---|---|
| TC-1（样本1） | `喜茶`（居中，y 最小）→ 支付成功 → -¥28.00 → 标签行 | name=喜茶, fullName=深圳喜茶餐饮管理有限公司, channel=招商银行储蓄卡(1234) |
| TC-2（样本2） | 支付成功 → -¥15.00 → 蜜雪冰城 → 商户全称 | name=蜜雪冰城 |
| TC-3（样本3） | 支付成功 → -¥99.00 → 财付通 → 商户全称 美团外卖 | name=美团外卖（财付通被黑名单跳过） |
| TC-4（样本4） | 居中「支付成功」→ 居中「-¥42.00」→ 居中「瑞幸咖啡」 | name=瑞幸咖啡 |
| TC-5 | 居中 `Apple Store` | name=Apple Store |
| TC-6 | 居中 `Apple Distribution International` + `limited` | 拼接为完整名 |
| TC-7 | 只有财付通 / 微信支付 / 储蓄卡 | name 空，needsReview=true |
| TC-8 | `-¥21.60` / `一21.60` / `21.60` | 都识别为金额行；`交易单号` 不是 |

对应单测：`WechatBillParserTest`（7 项）。

## 五、回归

- 静态检查 517/517（`T-BILL-20` 冻结哈希）。
- 待支付 / 付款码 / AA 发起页仍判 ENTRY，不记账（`NonFinalPageGuardTest`）。
- 同一笔转账仍由金额 + 页面时间静默期去重（`SettledQuietTest`）。
- 人工回归：打开微信账单详情，2~3 秒内应自动识别；日志出现
  `merchantSource=centerBand` 或 `aboveAmount`，商户为真实门店名。
