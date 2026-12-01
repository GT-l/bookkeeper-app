package com.azu.bookkeeper.domain.model

/**
 * 自然月收支合计（v1.3.39）。
 *
 * 首页概览卡曾经用「已加载账单」在内存里求和：账单是分页的，往下翻会把上个月甚至更早的
 * 金额滚进来，于是「本月支出」会残留上月数字。现在由数据库按
 * `startOfMonth..endOfMonth` 聚合，口径与「我的」/统计页一致：
 * 排除 0 值占位、余额校准（ADJUSTMENT）与转账（按 bill_type 区分）。
 */
data class MonthTotals(
    val incomeFen: Long = 0L,
    val expenseFen: Long = 0L
)
