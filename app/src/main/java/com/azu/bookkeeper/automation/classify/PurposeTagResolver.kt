package com.azu.bookkeeper.automation.classify

import com.azu.bookkeeper.domain.model.Tag

/**
 * v1.5.3：订单用途匹配。
 *
 * 用户的「用途」就是 App 里自己建的标签（Tag）。识别出的商户 / 商品 / 页面原文里
 * 只要出现某个标签名，就把它当作这笔订单的用途标签；标注页明确选过的标签优先。
 *
 * 纯函数，不读库、不联网：
 * - 只用 longest-match 避免「餐」抢掉「餐厅」这类短词误配；
 * - 少于 2 个字的标签不参与文本包含匹配（但标注明确选中时仍可用），否则满屏都是单字命中；
 * - 标签名大小写 / 首尾空白归一化，中文不受影响。
 */
object PurposeTagResolver {

    fun normalize(name: String): String = name.trim().lowercase()

    /**
     * @param tags 当前账本里用户创建的标签
     * @param text 商户 + 商品 + 页面原文
     * @param preferredTagName 标注页明确选过的用途标签名；非空时优先精确 / 包含匹配
     */
    fun match(tags: List<Tag>, text: String, preferredTagName: String = ""): Tag? {
        if (tags.isEmpty()) return null
        val haystack = normalize(text)
        val preferred = normalize(preferredTagName)
        if (preferred.isNotEmpty()) {
            // 用户教过这个页面一次，下次同页面即使抽取文本有噪声也沿用同一个标签。
            tags.firstOrNull { normalize(it.name) == preferred }?.let { return it }
        }
        if (haystack.isEmpty()) return null
        return tags
            .filter { it.name.trim().length >= 2 }
            .filter { haystack.contains(normalize(it.name)) }
            .maxByOrNull { it.name.trim().length }
    }

    /** 用途标签名是否命中某个分类名；用于把标签直接映射到用户自己的分类。 */
    fun categoryIdByName(tagName: String, categories: List<Pair<Long, String>>): Long? {
        val name = normalize(tagName)
        if (name.isEmpty()) return null
        return categories.firstOrNull { normalize(it.second).contains(name) || name.contains(normalize(it.second)) }
            ?.first
    }
}
