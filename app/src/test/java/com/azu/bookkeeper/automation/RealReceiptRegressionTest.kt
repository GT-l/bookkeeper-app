package com.azu.bookkeeper.automation

import com.azu.bookkeeper.automation.capture.BillDirection
import com.azu.bookkeeper.automation.capture.BillPagePolicy
import com.azu.bookkeeper.automation.capture.ConsAppOrderRecognizer
import com.azu.bookkeeper.automation.capture.PaymentScreen
import com.azu.bookkeeper.automation.capture.RefundPageGuard
import com.azu.bookkeeper.automation.capture.WechatReceipt
import com.azu.bookkeeper.automation.ocr.OrderRemarkResolver
import com.azu.bookkeeper.automation.ocr.PaidAmount
import com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.7.9：全部取自 2026-12-27 真机（realme RMX3888 / Android 17）OCR 原文的回归测试。
 * 覆盖购物/消费 App 详情页金额、商户商品备注、单号、提交门禁，以及列表页/退款表单/待付款负向拦截。
 */
class RealReceiptRegressionTest {
    private val analyzer = PaymentTextAnalyzer()

    private val PDD = """
0.84 5G
5G
00:06
回
oU
KB/S
交易成功
荀先生 175****1574w 沙河镇恒大城7号
已签收
院1号楼2905
夕Polaroid
百亿补贴•宝丽来 品牌＞
百亿补贴
国行宝丽来
秒杀
品牌
¥149
×1
i-Type型白框彩色相纸Polaroid相...
Color
E-Type
Film
i-Type，i型白框彩色相纸双包（16张）
套装白盒
老斆包装
退货包运费保障中〉
正品险
7天价保〉
分享商品
联系商家
申请退款
实付：¥149
（免运费）
复制
订单编号：261205-117618829710067
商品快照：发生交易争议时，可作为判断依据〉
查看更多订单信息～
polaroid
i-Type
白框彩色单包相纸
Samisk
Colo
Creator
Hyo
Film
V3o
I
51268
A2
pol
国行正品
现货速发|保质期一年内
品质保障
0元试用
【闪迪】创作者2
品牌 宝丽来
国行Pol
品牌 闪迪
先用后付
即将售罄
周销量飙升超1倍 食先用后付
券后¥152.1
已抢270件
已抢4677件
大促价¥69.29
（源溫
（中华老米号
小黄油拿铁
评价得0.5元微信打款×
更多
查看物流
再次拼单
评价返现
""".trimIndent()

    private val JD = """
3.00 5G
5G
00:17
1001
•1
KB/S
3
完成
••
<
已签收
您的订单已签收，可对快递员的服务进行评价或
打赏哦~
联系Ta
打赏Ta
张亮
包裹详细位置
查看代收照
清华东路与静淑苑路交叉口南60米宝源大
厦学生公寓A1
X
郭潭 182****9233
日品
添加旧机，获取至高1000元换机补贴
订单已享受专享换新补贴，26天后失效
绿联 （UGREEN） 京东自营旗⋯.
自营
进店＞
近90天10万好评
近期超100万人下单
绿联
①到手¥183.6
绿联【2026新国标⋯
薄至0.86cm 裸机般手感
15W无线充！苹果同源电芯
¥229
数量×1，【薄至
支持7天无理由退货•7天价保
◎ 针刺、酵压不起火
229 双码溯源可上飞机高铁
40京豆
评价晒单
Ai 使用说明
退款/售后
实付款
共減¥45.4
合计¥183.6
订单编号
3721463008910246|复制
支付方式
银行卡支付〉
40京豆
更多
评价晒单
补充保障
再次购买
""".trimIndent()

    private val VIP = """
5G
回O
00:32
100
•••
<
已完成
分享
100%正品•官方自营•中国人保承保
唯品会自营IASICS>
ASICS 亚瑟士GT-2000
优惠后 ¥539
•。
¥549
米色（尺码偏小，建议拍大
X1
半码或一码）；43.5
7天无理由退换（需满足政策）
安心购
539颗唯爱心〉
Q 商品已下架，为您找到相似款
去看看〉
实付
（共减¥10.58） ¥538.42
订单编号 全部信息丶
复制
25121050049023
安心购服务
查看服务＞
◎破损无忧
更多服务＞
客户服务
优惠券会退回吗
如何重开/补开发票
在哪里填写
专属权益
开通超级VIP
唯爱心
限时赠40元券〉
价值约0.54元〉
Casics
删除订单
客服
""".trimIndent()

    private val XY = """
2.00 5G
0@o
1001
00:45
KB/S
<
•••
交易成功、
交易愉快
③ 本次交易体验满意吗？？
济南万象城停车缴费，停
¥16.00
车券出场前10分钟联系
济南万象城
份数：4小时
停车费代缴
10分钟发货
描述不符全额退
成交价（已到达卖家账户）
¥16.00
订单编号
复制
3316017867800009099
服务保障
10分钟发货
描述不符全额退〉
承诺按时发货，超时将.
若描述不符，买家可申…
品牌特卖
年终大牌清1折起
送无门槛券|7天无理由|假货包赔 抢〉
为你推荐
15
交易快照
删除订单
查看钱款
去评价
联系卖家
""".trimIndent()

    private val ELE = """
58.9 50
100，
a 5G
00:50 30回o
<>
B/S
•••
个
客服
已提前3分钟送达〉
送至 恒大城7号院1号楼1号楼2905 郭潭 18253809233
E
再买一单 评价 联系商家 联系骑士 打赏骑士 更多
评价得1元红包
闪购 饺子首领•东北大馅水饺（高教园店）＞
闪购专送
共2件
价格明细～
总优惠¥40.6 实付¥20.4
未添加开票信息>
发票
订单号
8041966245555610061 复制
订单信息～
安心权益 4项服务保障中
查看全部〉
食无忧
去申请〉
超20分钟免单 商家赠送
如有异物变质或引起
订单已准时送达，服
务保障已结束
就医，可申请理赔
已完成
吐司
""".trimIndent()

    private val XHS = """
00:40
回O
100
<
已完成
已发货|请尽快确认发货内容
美味小福星-柏视的店＞
必胜客 披萨意面超值双人餐6件套 ¥38
披萨意面6件套
×1
不支持无理由退换 极速退款＞
申请退换
再买一单
实付
¥38～
P801216363691312081 |复制
订单信息~
◎ 平台服务保障
展开＜
遇到的问题
如何查询物流信息？
如何申请退换货？更多＞
官方客服
联系卖家
L0
投诉/纠纷/其他
商品/物流/售后
你对本次在小红书电商的购物体验满意吗？
非常不满意 不满意
满意
非常满意
一般
评价
更多
晒单
""".trimIndent()

    private val CTRIP = """
5G
5G
2.00
100
01:00
al
KB/S
<
订单号1128143092925066 V 白银
分享
客服
已完成>
入园必读：闭馆公告|谢绝宠物 |其他限制2项详情
本单专享
立享9.2折
最高减¥50
。
白
接送机/站新客
租车新客
云冈石窟门票成人票-当日出行凭证及地址信息
最高50积分
点评赚积分，好礼兑不停
超预期
很差
云冈石窟门票成人票-当日X1（已使用）
随时退：已使用不支持退订 退改规则
菌 2026-01-02星期五
自当日
费用明细
在线支付￥100
查看加密信息
预订信息
2 郭潭
申请退订
再次预订
我要发票
更多（2）
""".trimIndent()

    private val KFC = """
01:02
含100
<
订单详情
订单已完成
准备中
请取餐
已完成
查看〉
本单预计获得
⑦690，两个工作日内到账
◎
沙河恒大餐厅＞
收藏门店 门店指引
（无糖
］鲜柠气泡水（无糖）
¥6.9
惠
¥14
x1
共优惠 ¥7.1 合计 ¥6.9
订单信息
取餐门店
沙河恒大餐厅
昌平区高教园北四街7号院13号楼-1
取餐位置
层B161号、B160号及北京市昌平区
高教园
取餐号
A0132
x单老庖消息通知，及时获取订单进度及优惠_
9
去开启
在线客服
开发票
再来一单
""".trimIndent()

    private val DOUYIN = """
③0回0
00:38
100
<
交易完成
⑦ 已签收
详情〉
已放至【家门口】，请确认商品无误
◎ 北沙河西三路恒大城7号院1号楼2905
郭事 182****9233 号码保护中
G 鹰眼推荐＞
洁美芬洁芬洗护清洁专卖店 ◎品牌〉
13斤洁美芬山茶花香氛洗衣液. ¥16.99
山茶花洗衣液13斤*1瓶
X1
已享明日达7天无理由退货〉
分享商品
再买一单
申请售后
实付
¥16.99
订单编号
6920667909173095464 |复制
交易快照
回发生争议时可作为判断依据＞
更多信息
展开〈
④ 联系商家
服务保障
查看〉
◎ 运费险 退换货自动理赔
查看>
◎ 7天无理由退货 服务已失效
查看>
◎号码保护 隐藏手机号，保护隐私
Q米
更多
查看物流
评价领2元券
再买一单
""".trimIndent()

    private val A1688 = """
5G
00:26
4.00 5G
100
KB/S
•••
交易成功
WVUCWebView
查看物流详情
邗江区晨梦馨玩具厂〉
POPMART泡泡玛特
实付¥28.00
¥30.00
LABUBU前方高能-隐藏款-
本我ID
×1
7天无理由退货〉
加采购车
共1种1件
共优惠¥5.00
总实付¥28.50
1688有保障
退货包运费
上门取件，自动减免首重运费
48小时发货
订单承诺限时发货，延迟可理赔
旺旺联系
物流/售后咨询
订单号
复制
2615848358226327894
支付方式
支付宝〉
：更多
找相似
查看评价
查看物流
""".trimIndent()

    private val PDD_LIST = """
5.00 5G
回
00:48
sll sd
100
KB/S
我的订单
全部
拼团中
打包中
待收货
评
待付款
限时秒杀 送5元券
立即领取
¥5
限量抢5元无门槛券
百亿补贴•宝丽来 品牌＞
待评价
¥149
百亿补贴
品牌 国行宝丽来i-Type
型白框彩色相纸Polaroid相纸胶..
×1
Color
EType
Filn
i-Type，i型白框彩色相纸双包（16张）
套装白盒
老款包装
两种包装随机发货
退货包运费保障中
正品险
7天价保
两梓悠装只是包装不同，糖好期为拿看正器，不去找指定发货。
实付：¥149（免运费）
秒杀送你下单福利
秒
评价得0.5元微信打款×
更多
评价返现
申请退款
再次拼单
评价得0.5元微信打款
女女女女你
莱芬配件店＞
交易成功
Laifen徕芬T1 Pro剃须刀长须刀
¥95.46
T1 Pro 长须刀头组件
【吊組表
头组件直线往复式免安装【配..
×1
徕芬T1Pro 【长须刀头】，银色 兔...
免费送货上楼
退货包运费保障中
实付：¥95.46（免运费）
即将售罄
更多
申请退款
追加评价
再次拼单
URZM旗舰店
旗舰店
交易成功
>
Urzm
URZM适用大疆Pocket3保护壳
¥29.76
可收纳滤锫防核屏莫保护翻羔
×1
""".trimIndent()

    private val JD_LIST = """
5G
5G
110
00:44
回
100
KB/S
搜索我的订单
••
<
外卖
健康））
秒送
服务
全部
购物
待付款
待收货
待使用
已完成
筛选
七鲜超市6元券 最快30分钟送达
去使用
限时福利 仅剩
23
15
46
JD 保障服务
完成
30天复购补贴
点这里，复购满80返20元品类E
¥0.00
卡（3C数码配件）
共1件
30天
删除订单
绿联 （UGREEN） 京东自营旗舰店＞
完成
自营
三
已已签收
签收照片
您的订单已签收，可对快递员的服务进行评…
绿联
绿联【2026新国标充电宝3C
薄至0.86cm 裸机般手感
15W无线充|苹果同源电芯
¥183.60
【薄至8.6mm】5000mAh| 白，
【2026新国标3C认证】
共1件
支持7天无理由退货 7天价保
：229x④ 双码溯源可上飞机高铁
去复购＞
复购补贴
手慢无！20元品类卡待领取
40京豆
补充保障
再次购买
评价晒单
更多
我的常购
X
理前右管吃
然本山
（宁 春）
咖啡卤肉饭
先创”
「枸杞桑葚原浆鲜榨 不添加」
NA TIE
红枸杞原 +桑 原浆1200mLTOP品牌
LU ROU
FAN
""".trimIndent()

    private val VIP_LIST = """
00:53
61001
0回〇
搜索订单
<
工具
账单
全部
待付款
待收货 已完成 退换/售后
已取消
我的常购
再买价优
筛选 了
去开通
超级VIP 超V年卡限时降至69元，再赠40元券
已完成
唯品会自营 | ASICS>
订单编号 25121050049023
ASICS 亚瑟士GT-2000 12专业减.
米色（尺码偏小，建议拍大半码或一
码）；43.5
7天无理由退换（需满足政策）
539颗唯爱心
共1件商品
实付 ¥538.42
发票详情
找不到订单？试试查看帮助
哇~叠穿出天鹅颈
TONLION 唐狮
# 选购指南
女生内搭上衣
唐狮4折封顶
集结全网热销单品
700+上新
""".trimIndent()

    private val ELE_LIST = """
••
〇 搜订单
个
待评价
全部订单
待收货/使用
退款
12月 支出¥103.93
已送达
饺子首领⋅东北大馅水饺（高教园店）＞
接受预订中
FRESH
¥20.4
共2件
DUMPLINGS
开发票
评价
再买一单
更多
盂妈妈•炖汤排骨
已送达
孟妈妈炖汤排骨（昌平店）＞
接受预订中
孟妈妈 炖汤推除
盂妈妈糖
¥30.79
共2件
评价
再买一单
更多
开效漿
已送达
京膳兴北京烤鸭（于辛庄店）＞
京膳些
48减1
返2元红包
集点返3元
招牌~正宗北京烤鸭•单人餐（含⋯.
¥19.8
共1件
400克
食品安全理赔 慢必赔
开发票
更多
再买一单
""".trimIndent()

    @Test
    fun `拼多多订单详情含申请退款按钮不被退款守卫误杀且金额备注正确`() {
        assertFalse(RefundPageGuard.isRefundPage(PDD))
        val c = WechatReceipt.classify("com.xunmeng.pinduoduo", "", PDD)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, PDD, "com.xunmeng.pinduoduo"))
        assertEquals(14900L, PaidAmount.resolved(PDD))
        val a = analyzer.analyze(PDD)
        assertEquals(14900L, a.amountFen)
        assertEquals("宝丽来", a.merchant)
        assertFalse(a.goods.contains("快照"))
    }

    @Test
    fun `真退款申请表单含申请退款与退款金额仍被退款守卫拦截`() {
        val form = "退款申请\n申请退款原因\n不想要了\n退款金额\n¥25.00\n申请退款"
        assertTrue(RefundPageGuard.isRefundPage(form))
        assertFalse(BillPagePolicy.canSubmit(WechatReceipt.classify("com.xunmeng.pinduoduo", "", form), form, "com.xunmeng.pinduoduo"))
    }

    @Test
    fun `京东跨共减行取合计实付且备注干净`() {
        assertTrue(BillPagePolicy.shoppingReceipt(JD))
        assertEquals(18360L, PaidAmount.resolved(JD))
        assertEquals(18360L, analyzer.analyze(JD).amountFen)
        assertEquals("3721463008910246", ConsAppOrderRecognizer.extractOrderId(JD))
        val a = analyzer.analyze(JD)
        assertFalse(a.merchant.contains("5G"))
        assertEquals("绿联 （UGREEN）", a.merchant)
    }

    @Test
    fun `唯品会订单编号隔全部信息与14位单号可识别且金额正确`() {
        assertTrue(BillPagePolicy.shoppingReceipt(VIP))
        val c = WechatReceipt.classify("com.achievo.vipshop", "", VIP)
        assertTrue(BillPagePolicy.canSubmit(c, VIP, "com.achievo.vipshop"))
        assertEquals(53842L, PaidAmount.resolved(VIP))
        val a = analyzer.analyze(VIP)
        assertEquals(53842L, a.amountFen)
        assertFalse(a.goods.contains("已下架"))
    }

    @Test
    fun `闲鱼成交价带括号说明金额正确且不误抓成交价标签当商品`() {
        val c = WechatReceipt.classify("com.taobao.idlefish", "", XY)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, XY, "com.taobao.idlefish"))
        assertEquals(1600L, PaidAmount.resolved(XY))
        assertFalse(analyzer.analyze(XY).goods.contains("成交价"))
    }

    @Test
    fun `闲鱼订单号被OCR误读为订单缩号时仍能凭长单号锚点提交`() {
        val t = XY.replace("订单编号", "订单缩号 | 3316017867800009099")
        val t2 = t.replace("3316017867800009099\n", "")
        val text = "交易成功\n成交价(已到达卖家账户)\n¥16.00\n订单缩号 | 3316017867800009099\n济南万象城"
        assertTrue(BillPagePolicy.shoppingReceipt(text))
        val c = WechatReceipt.classify("com.taobao.idlefish", "", text)
        assertTrue(BillPagePolicy.canSubmit(c, text, "com.taobao.idlefish"))
        assertEquals(1600L, PaidAmount.resolved(text))
        assertTrue(t2.isNotBlank())
    }

    @Test
    fun `唯品会去看看按钮噪声被商户清洗拦截`() {
        assertEquals("", OrderRemarkResolver.cleanMerchant("去着看》"))
        assertEquals("", OrderRemarkResolver.cleanMerchant("去看看＞"))
        assertEquals("", OrderRemarkResolver.cleanMerchant("相似款"))
    }

    @Test
    fun `饿了么订单号跨行识别且实付金额正确`() {
        val t = ELE.replace("订单号\n8041966245555610061", "订单号\n8041966245555610061")
        assertTrue(t.contains("订单号\n8041966245555610061"))
        assertEquals("8041966245555610061", ConsAppOrderRecognizer.extractOrderId(t))
        val c = WechatReceipt.classify("me.ele", "", t)
        assertEquals(PaymentScreen.SUCCESS, c.screen)
        assertTrue(BillPagePolicy.canSubmit(c, t, "me.ele"))
        assertEquals(2040L, PaidAmount.resolved(t))
        assertTrue(analyzer.analyze(t).merchant.contains("饺子首领"))
    }

    @Test
    fun `小红书长单号锚点识别且商品备注正确`() {
        val c = WechatReceipt.classify("com.xingin.xhs", "", XHS)
        assertTrue(BillPagePolicy.canSubmit(c, XHS, "com.xingin.xhs"))
        assertEquals(3800L, PaidAmount.resolved(XHS))
        val a = analyzer.analyze(XHS)
        assertEquals("美味小福星-柏视的店", a.merchant)
        assertEquals("必胜客 披萨意面超值双人餐6件套", a.goods)
    }

    @Test
    fun `携程在线支付100元且不抽最高减50不用有效期做交易时间`() {
        val c = WechatReceipt.classify("ctrip.android.view", "", CTRIP)
        assertTrue(BillPagePolicy.canSubmit(c, CTRIP, "ctrip.android.view"))
        assertEquals(10000L, PaidAmount.resolved(CTRIP))
        assertEquals(10000L, analyzer.analyze(CTRIP).amountFen)
        val time = com.azu.bookkeeper.automation.capture.ReceiptTimeResolver.transactionTimeMillis(CTRIP)
        assertNotEquals(null, if (time == null) Unit else null)
        assertEquals(null, time)
        assertFalse(analyzer.analyze(CTRIP).goods.contains("最高减"))
        assertFalse(analyzer.analyze(CTRIP).goods.contains("立享"))
    }

    @Test
    fun `肯德基订单详情无数字单号但有订单详情与取餐号可提交金额6点9`() {
        val c = WechatReceipt.classify("com.yek.android.kfc.activitys", "", KFC)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, KFC, "com.yek.android.kfc.activitys"))
        assertEquals(690L, PaidAmount.resolved(KFC))
        val a = analyzer.analyze(KFC)
        assertEquals(690L, a.amountFen)
        assertEquals("沙河恒大餐厅", a.merchant)
        assertFalse(a.goods.contains("门店指引"))
    }

    @Test
    fun `抖音完成页金额1699备注清洗订单号与复制`() {
        val c = WechatReceipt.classify("com.ss.android.ugc.aweme", "", DOUYIN)
        assertTrue(BillPagePolicy.canSubmit(c, DOUYIN, "com.ss.android.ugc.aweme"))
        val a = analyzer.analyze(DOUYIN)
        assertEquals(1699L, a.amountFen)
        assertFalse(a.merchant.contains("复制"))
        assertFalse(a.merchant.contains("692066"))
        assertFalse(a.goods.contains("复制"))
    }

    @Test
    fun `1688总实付优先于商品实付且WebView商户被清洗为店铺名`() {
        assertTrue(BillPagePolicy.shoppingReceipt(A1688))
        assertEquals(2850L, PaidAmount.resolved(A1688))
        assertEquals("2615848358226327894", ConsAppOrderRecognizer.extractOrderId(A1688))
        val a = analyzer.analyze(A1688)
        assertEquals(2850L, a.amountFen)
        assertFalse(a.merchant.contains("WVUCWebView", ignoreCase = true))
        assertEquals("邗江区晨梦馨玩具厂", a.merchant)
    }

    @Test
    fun `订单列表页与待付款页一律拒绝提交且节点门禁不误放截图`() {
        for (t in listOf(PDD_LIST, JD_LIST, VIP_LIST, ELE_LIST)) {
            assertTrue(BillPagePolicy.rejectScreen("com.xunmeng.pinduoduo", t))
            assertFalse(BillPagePolicy.shoppingReceipt(t))
        }
        // 残留节点带「待付款」：blockBeforeScreenshot=false 允许截图复核，但 rejectScreen(原文) 仍为 true
        val residual = "全部订单\n待付款\n待发货"
        assertTrue(BillPagePolicy.rejectScreen("com.taobao.taobao", residual))
        assertFalse(BillPagePolicy.blockBeforeScreenshot("com.taobao.taobao", residual))
        // 密码页 / 聊天页绝不允许截图兜底
        assertTrue(BillPagePolicy.blockBeforeScreenshot("com.eg.android.AlipayGphone", "输入支付密码"))
        assertTrue(BillPagePolicy.blockBeforeScreenshot("com.tencent.mm", "按住说话\n输入消息"))
        val unpaid = "待付款\n立即支付\n¥99.00\n订单号123456789012345"
        assertFalse(BillPagePolicy.shoppingReceipt(unpaid))
    }
    private val XY_MLKIT = """
く
交易成功、
固评价一下让更多人了解宝贝吧
交易愉快
济南万象城停车缴费,停16.00
车券出场前10分钟联系
济南万象城
|份数:4小时
停车费代缴
10分钟发货描述不符全额退)
成交价(已到达卖家账戶)
y16.00
订单編号
3316017867800009099 复制
服务保障
描述不符金額退
10分钟发货
承诺接时发货,超时将. .
|若描述不符,买家可申..
品牌特卖
年经大牌清仓1折起
送无门槛券17天无理由1假货包赠抢>
O为你荐"""
    private val JD_MLKIT = """
©完成
已签收
您的汀单己签收,可对快递员的服务进行评价或
打赏哦~
|张亮
|联系Ta 打赏Ta
包裹详细位置
查看代收照
清华东路与静淑苑路交叉口南60米宝源大
厦学生公寓A1
郭漳 182*大大9233
添加旧机,获取至高1000元换机补贴
订单己享受专享換新补贴,26天后夫效
|绿联(UGREEN)京东自营旗...
进店>
近90天10万好评近期超100万人下单
0到手¥183.6
联
绿联【2026新国标..
里于於
¥229
数量x1,【薄至
支持7天无理由退货·7天价保
40A
Ai使用说明 退款/售后
评价晒单
实付款
|共滅¥45.4合计183.6
订单编号
37214630089102461复制
银行卡支付>
支付方式"""
    private val ELE_MLKIT = """
←
客服
已堤前3分钟送迭达>
送至恒大城7号院1号楼1号楼2905 郭潭18253809233
|再买一单
评价
联系商家联系骑士打赏骑士
更多
|评价得1元红包
闪购饺子首领·东北大馅水饺(高教园店)>
闪购专送
共2件
|总优惠¥40.6 实付¥20.4
价格明细
未添加开票信息>
发票
8041966245555610061 复制,
订单号
订单信息、
|查看全部>
安心极益 4项服务保降中
食无优
去申请>
超20分钟免单 商家赠送
如有异物变质或引起
订单已准时送达,服
|就医,可清理赔
务保障己纪结束
吐司益"""

    @Test
    fun `真机MLKit闲鱼y当人民币符号与订单编号繁体时金额16元可提交`() {
        assertEquals(1600L, PaidAmount.resolved(XY_MLKIT))
        val c = WechatReceipt.classify("com.taobao.idlefish", "", XY_MLKIT)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, XY_MLKIT, "com.taobao.idlefish"))
        assertTrue(BillPagePolicy.shoppingReceipt(XY_MLKIT))
    }

    @Test
    fun `真机MLKit京东共减误读为共滅且合计无货币符号时取183点6不取45点4`() {
        assertEquals(18360L, PaidAmount.resolved(JD_MLKIT))
        val c = WechatReceipt.classify("com.jingdong.app.mall", "", JD_MLKIT)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, JD_MLKIT, "com.jingdong.app.mall"))
        val a = analyzer.analyze(JD_MLKIT)
        assertEquals(18360L, a.amountFen)
        assertFalse(a.merchant.contains("好评"))
    }

    @Test
    fun `真机MLKit饿了么送达被读成送迭达且号码在标签上一行时识别为消费订单20点4`() {
        assertEquals(2040L, PaidAmount.resolved(ELE_MLKIT))
        val c = com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer.classify("me.ele", "", ELE_MLKIT)
        assertEquals(PaymentScreen.SUCCESS, c.screen)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(ConsAppOrderRecognizer.isConsAppOrder("me.ele", ELE_MLKIT))
        assertTrue(BillPagePolicy.canSubmit(c, ELE_MLKIT, "me.ele"))
        assertTrue(analyzer.analyze(ELE_MLKIT).merchant.contains("饺子首领"))
    }

    private val XHS_MLKIT = """
く
已完成
8已发货 请尽快确认发货内容
(a美味小小福星-柏视的店>
必胜容 披萨意面超值双人餐6件套38
按萨意面6件套
x1
不支持无理由退換 极速退款>
再买一单,
|申请退换
实付
y38 v
订单信息v
P801216363691312081 复制
©哈服务保障
展开く
週到的问题
如何查询物流信息? 如何申请退換货?更多>
0官方客服
联系卖家
|商品/物流/售后
|投诉/纠纷/其他
X
你对本次在小红书电商的购物体验滿意吗?"""

    @Test
    fun `真机MLKit小红书y38无小数带尾字母v时金额38可提交且商品干净`() {
        assertEquals(3800L, PaidAmount.resolved(XHS_MLKIT))
        val c = WechatReceipt.classify("com.xingin.xhs", "", XHS_MLKIT)
        assertEquals(BillDirection.EXPENSE, c.direction)
        assertTrue(BillPagePolicy.canSubmit(c, XHS_MLKIT, "com.xingin.xhs"))
        assertTrue(BillPagePolicy.shoppingReceipt(XHS_MLKIT))
    }

    private val DY_MLKIT_DETAIL = """目88
く
交易完成
园己签收
|详情>
已放至【家门ロ】,请确认商品无误
⊙北沙河西三路恒大城7号院1号楼2905
郭郭 182*女大*9233 号码保护中
鹰眼推荐!
洁美芬沽芬选妒清洁专卖店 O品牌
13斤洁关芬山茶花香氛洗衣液. ¥16.99
山茶花洗衣液13斤*1瓶
K1
已享明日达7天无理由退货>
分享商品 |再买一单
申请售后
16.99
实付
订单编号
|6920667909173095464 复制
回发生争议时可作为判断依据>
交易快照
更多信息
|展开v
@联系商家
服务保
©运费险 退換货自动理赔
查看>
査看>
7天无理由退货 服务已失效
0号码保护 隐藏手机号,保护隐私
查看>
grosfairy
棉致"""

    private val KFC_MLKIT_DETAIL = """订单详情
订单己完成
|准备中
请取餐
已完成
本单预计获得 ①, 两个工作日內到账
查看>
。沙河恒大餐厅>
|收藏门店 门店指引
團鮮柠气泡水(无糖)
¥6.9
14
共优惠¥7.1合计¥6.9
订单信息
取餐门店
沙河恆大餐厅
昌平区高数园北四街7号院13号楼-1
|取餐位置
层B161号、B160号及北京市昌平区
高数园
取餐号
A0132
开启消息通知,及时狭取订单进度及优患,去开启 9
X信息"""

    private val CTRIP_MLKIT_DETAIL = """く 订单号1128143092925066 V白银
分享 客服
已完成
入园必读:闭馆公告|谢绝宏物其他限制 2项详情
|本单专享
最高减¥50
立享9.2折
|接送机/站新客
|租车新客
云冈石窟门票成人票-当日出行凭证及地址信息
|昂最高50积分
点评赚积分,好礼兑不停
很差
超预期
云冈石窟门票成人票-当日X1(已使用)
随时退: 已便用不支持退订 退改规则
扁2026-01-02星期五
咱当日
费用明细
在线支付¥100
预订信息
0查看加密信息
呂郭潭"""

    private val TB_MLKIT_DETAIL = """交易成功
0已签收恒大城7号院1号楼2905
苟先生86-182****9233
足力健配件旗舰店
进店逛逛>
88VIP好评率98%,客服满意度91%
足カ健光脚神器鞋垫女款乳胶.. v ¥19.8
43;柱花养脚款#1双装 【光脚可穿.
X1
光脚神器
退货宝15天价保极速退款〉
实付价¥13.8 价格明细>
加入购物车
申清售后
闲鱼转卖
实付款
共减¥6¥13.8 明细<
优惠解析官方限时朴貼抵¥6
订单信息共8项v
3317194848008018281 复制
订单保障共6项
凭据:11月9日下单交易快照>
|換一换C
凸搭配推荐鞋垫。后跟贴
天猫防磨脚军训专用隐形脚
隐形防磨贴
极連退款
哪磨贴哪
母“贴脚很舒服,走一整天都不磨
|脚”
¥13.67
Q脚趾防磨贴
立即购买"""

    @Test
    fun `真机MLKit抖音详情角标噪声目88被丢弃且备注落到店铺或洗衣液`() {
        val a = analyzer.analyze(DY_MLKIT_DETAIL)
        assertEquals(1699L, a.amountFen)
        val all = a.merchant + a.goods
        for (bad in listOf("复制", "692066", "目88", "日88")) {
            assertFalse("dirty in remark: " + all, all.contains(bad))
        }
        assertTrue("expected shop or goods in " + all, all.contains("洗衣液") || all.contains("洁"))
    }

    @Test
    fun `真机MLKit肯德基详情已完成不落入备注且保留餐厅或气泡水`() {
        val a = analyzer.analyze(KFC_MLKIT_DETAIL)
        assertEquals(690L, a.amountFen)
        val all = a.merchant + a.goods
        assertFalse("status leaked: " + all, all.contains("已完成"))
        assertFalse("ui guide leaked: " + all, all.contains("门店指引"))
        assertTrue("expected restaurant or drink in " + all, all.contains("恒大") || all.contains("柠"))
    }

    @Test
    fun `真机MLKit携程详情金额100且推广位接送机新客不落入备注`() {
        val a = analyzer.analyze(CTRIP_MLKIT_DETAIL)
        assertEquals(10000L, a.amountFen)
        val all = a.merchant + a.goods
        assertFalse("promo leaked: " + all, all.contains("接送机") || all.contains("新客"))
        assertTrue("expected ticket title in " + all, all.contains("云冈石窟") || all.contains("门票"))
    }

    @Test
    fun `真机MLKit淘宝详情跨共减取13点8且加入购物车按钮不落入备注`() {
        val a = analyzer.analyze(TB_MLKIT_DETAIL)
        assertEquals(1380L, a.amountFen)
        val all = a.merchant + a.goods
        for (bad in listOf("加入购物车", "再买一单", "331719", "复制")) {
            assertFalse("ui leaked: " + all, all.contains(bad))
        }
        assertTrue("expected product in " + all, all.contains("鞋垫") || all.contains("足"))
    }
}
