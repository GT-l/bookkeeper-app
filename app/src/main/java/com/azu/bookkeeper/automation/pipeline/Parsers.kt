package com.azu.bookkeeper.automation.pipeline

import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity

// ---------- 微信 ----------
class WechatPaymentParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.WechatPaymentParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "wx-1.0",
            confidence = 0.7f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 支付宝 ----------
class AlipayPaymentParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.AlipayPaymentParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "alipay-1.0",
            confidence = 0.7f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 云闪付 ----------
class UnionPayParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.UnionPayParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "unionpay-1.0",
            confidence = 0.65f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 美团 ----------
class MeituanOrderParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.MeituanOrderParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "meituan-1.0",
            confidence = 0.7f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 饿了么 ----------
class ElemeOrderParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.ElemeOrderParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "eleme-1.0",
            confidence = 0.7f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 滴滴 ----------
class DidiRideParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.DidiRideParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "didi-1.0",
            confidence = 0.7f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 高德 ----------
class GaodeRideParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.GaodeRideParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "gaode-1.0",
            confidence = 0.68f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 携程 ----------
class CtripOrderParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.CtripOrderParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "ctrip-1.0",
            confidence = 0.68f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 肯德基 ----------
class KfcOrderParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.KfcOrderParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "kfc-1.0",
            confidence = 0.68f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}

// ---------- 银行 ----------
class BankExpenseParser : AbstractParser() {
    override val parserName = "com.azu.bookkeeper.automation.pipeline.BankExpenseParser"
    override fun parse(pkg: String, text: String, signature: PageSignatureEntity): ParsedTransaction? {
        val amountFen = extractAmountFen(text) ?: return null
        val status = extractStatus(text) ?: return null
        val direction = detectDirection(text, signature.direction)
        return ParsedTransaction(
            platformId = signature.platformId, scene = signature.scene,
            direction = direction, amountFen = amountFen,
            merchantName = extractMerchantName(text),
            productName = extractProductName(text),
            transactionTime = extractTransactionTime(text),
            paymentMethod = null,
            platformOrderId = extractOrderId(text),
            merchantOrderId = null,
            transactionStatus = status,
            sourcePackage = pkg,
            pageSignatureId = signature.signatureId,
            parserVersion = "bank-1.0",
            confidence = 0.6f,
            rawTextPreview = text.take(500),
            needsReviewReason = if (!signature.verified) "签名未验证，观察模式" else null
        )
    }
}
