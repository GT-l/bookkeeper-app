package com.azu.bookkeeper.automation.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.azu.bookkeeper.core.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ML Kit 离线文字识别（主架构 §5.3）。
 *
 * 关键点：
 * 1. 用**中文模型**（默认 latin 模型识别不了中文支付页，是识屏一直失败的根因之一）；
 * 2. 不再依赖 EncryptedFileDataSource——之前 OcrEngine 构造要拉起 Keystore，
 *    在前台服务里一旦构造失败，整个「识屏组件」就取不到（用户看到的「识屏组件失败」）；
 * 3. 文件读取兼容历史加密截图：先尝试 fromFilePath，失败再直接解 JPEG；
 * 4. 所有异常按 Throwable 兜底（含 OOM），识别失败返回空结果而不是崩进程。
 */
@Singleton
class OcrEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /**
     * v1.3.17：**必须显式初始化 ML Kit**。
     *
     * 真机日志（realme RMX3888 / Android 37）：`:ocr` 进程里 `TextRecognition.getClient()`
     * 直接抛 `IllegalStateException: MlKitContext has not been initialized` ——
     * 也就是说 ML Kit 自带的 `MlKitInitProvider`（ContentProvider 自动初始化）在这个进程里
     * 没有生效，所有截图 OCR 从第一天起就是失败的，只是以前异常被吞成「0 字」看不出来。
     *
     * `MlKit.initialize(context)` 是幂等的：主进程里 provider 已初始化过时再调也不会报错，
     * 未初始化时它就把 MlKitContext 建起来。
     */
    private val chineseRecognizer by lazy {
        initializeMlKit()
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * v1.3.28：拉丁模型（中英双语识别的第二通道）。
     *
     * 只在中文结果「几乎没有汉字」或 0 字时才创建并调用——纯中文页面永远走不到这里，
     * 不会为国内支付页多付一次推理时间。用例：海外商户小票、`Apple Store` 这类英文名称。
     */
    private val latinRecognizer by lazy {
        initializeMlKit()
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun initializeMlKit() {
        runCatching {
            com.google.mlkit.common.MlKit.initialize(context)
        }.onFailure { e ->
            // v1.3.29 真机日志：主进程的 MlKitInitProvider 已经初始化过时，
            // 再调 initialize 会抛 "MlKitContext is already initialized"。
            // 这是幂等成功，不是故障——以前记成 WARN，日志里看着像「双语初始化失败」。
            if (e is IllegalStateException &&
                e.message?.contains("already initialized", ignoreCase = true) == true
            ) return@onFailure
            // 初始化失败也要留痕：上层拿到的是 MlKitContext 异常，需要能和这里对上
            Timber.w(e, "MlKit.initialize failed")
            com.azu.bookkeeper.core.CaptureLog.w(
                context, "OCR",
                "MlKit 显式初始化失败：${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    /** 识别内存中的 Bitmap；失败返回置信度 0 的空结果，由上层触发校对而非崩溃。 */
    suspend fun recognize(bitmap: Bitmap): OcrResult = withContext(ioDispatcher) {
        runCatching {
            val mean = runCatching { DarkModeOcr.meanLuminance(bitmap) }.getOrDefault(255)
            if (DarkModeOcr.shouldInvert(mean)) {
                // 深色模式截图（白/灰字在黑底上）先反色成黑字白底再喂 ML Kit，大幅提高小字与订单号召回。
                val inv = DarkModeOcr.invert(bitmap)
                try {
                    val res = process(InputImage.fromBitmap(inv, 0))
                    Timber.d("dark mode inverted ocr mean=%d chars=%d", mean, res.rawText.length)
                    res
                } finally {
                    if (!inv.isRecycled) inv.recycle()
                }
            } else {
                process(InputImage.fromBitmap(bitmap, 0))
            }
        }.getOrElse { e ->
            // v1.3.16：异常不能再被吞成「0 字」——那和「页面真的没有文字」在日志里长得一模一样，
            // 用户看到的只有「识别到文字但没找到扣款金额」，真正原因（模型/引擎报错）被抹掉。
            Timber.w(e, "ocr bitmap failed")
            OcrResult(
                rawText = "",
                confidence = 0f,
                blockCount = 0,
                error = "${e.javaClass.simpleName}: ${e.message ?: "无详细消息"}"
            )
        }
    }

    /**
     * 读取截图文件后识别（兼容旧管线：加密截图 / 普通 JPEG 均可）。
     * 文件不存在或解密失败返回空结果，不抛异常。
     */
    suspend fun recognizeFromFile(path: String): OcrResult = withContext(ioDispatcher) {
        val byUri = runCatching {
            process(InputImage.fromFilePath(context, Uri.fromFile(File(path))))
        }.getOrNull()
        if (byUri != null && byUri.rawText.isNotBlank()) return@withContext byUri
        // 老版本是加密落盘的截图，fromFilePath 读不出 → 直接解码失败也没关系，返回空
        val bitmap = runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
            ?: return@withContext byUri ?: OcrResult("", 0f, 0)
        try {
            recognize(bitmap)
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    /**
     * v1.3.28：中英双语识别 —— 不是二选一，而是**按行合并**。
     *
     * 中文模型负责中文页（也能顺带读英文），拉丁模型补英文页和混排页里的英文行。
     * [OcrLanguage.shouldTryLatin] 决定要不要付第二次推理；[OcrLanguage.mergeLines]
     * 按行框配对，只让拉丁模型修「纯英文行」，中文行与坐标一律以中文模型为准。
     */
    private fun process(image: InputImage): OcrResult {
        val zh = read(chineseRecognizer, image, OcrLanguage.ZH)
        if (!OcrLanguage.shouldTryLatin(zh.rawText)) return zh
        val latin = runCatching { read(latinRecognizer, image, OcrLanguage.LATIN) }.getOrNull()
            ?: return zh

        // 整页以中文为主时，只允许「修已有的英文行」，不让拉丁模型的噪声行混进解析文本；
        // 整页几乎没汉字（英文页）时才允许把中文模型漏读的英文行补进来。
        val mostlyChinese = OcrLanguage.countCjk(zh.rawText) >= OcrLanguage.MIN_CJK_FOR_CHINESE
        val mergedLines = OcrLanguage.mergeLines(
            zh.lines, latin.lines, allowAdditions = !mostlyChinese
        )
        if (mergedLines.isEmpty()) {
            // 两份结果都没有行框（极端情况）：退回「谁读得多用谁」，不让双语改造导致 0 字
            val useLatin = OcrLanguage.preferLatin(zh.rawText, latin.rawText)
            com.azu.bookkeeper.core.CaptureLog.i(
                context, "OCR",
                "双语无坐标，择一 ${if (useLatin) "latin" else "zh"} " +
                    "zh=${OcrLanguage.usefulChars(zh.rawText)}字 " +
                    "latin=${OcrLanguage.usefulChars(latin.rawText)}字"
            )
            return if (useLatin) latin else zh
        }
        val mergedText = OcrLanguage.composeText(mergedLines, zh.rawText)
        com.azu.bookkeeper.core.CaptureLog.i(
            context, "OCR",
            "双语合并 zh=${zh.lines.size}行 latin=${latin.lines.size}行 " +
                "结果=${mergedLines.size}行 ${mergedText.length}字"
        )
        return zh.copy(
            rawText = mergedText,
            lines = mergedLines,
            language = OcrLanguage.MERGED
        )
    }

    private fun read(recognizer: TextRecognizer, image: InputImage, language: String): OcrResult {
        val text = Tasks.await(recognizer.process(image))
        val blocks = text.textBlocks
        // ML Kit 的 TextBlock 不暴露置信度，取各 Line 的置信度均值（范围 0~1）。
        val lines = blocks.flatMap { block: Text.TextBlock -> block.lines }
        val confidence = if (lines.isEmpty()) {
            0f
        } else {
            lines.map { line: Text.Line -> line.confidence }.average().toFloat().coerceIn(0f, 1f)
        }
        // v1.3.26：保留行级坐标。微信账单页的商户是「LOGO 下方居中一行」，
        // 没有坐标就只能按行序猜，必然把左对齐的标签值当成商户。
        val positioned = lines.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            OcrLine(
                text = line.text,
                left = box.left,
                top = box.top,
                right = box.right,
                bottom = box.bottom
            )
        }
        val width = runCatching { image.width }.getOrDefault(0)
        val height = runCatching { image.height }.getOrDefault(0)
        // v1.3.30：坐标级忽略区域（Umi-OCR ignore_area 思路）。用真实页面尺寸先切掉
        // 状态栏与页脚。只在「所有行都有 bbox」时才重建 rawText，避免丢掉无框行。
        val canRebuild = positioned.size == lines.size
        val masked = if (canRebuild) OcrPageMask.filter(positioned, width, height) else positioned
        val finalText = if (canRebuild && masked.size != positioned.size) {
            com.azu.bookkeeper.core.CaptureLog.i(
                context, "OCR",
                "忽略区域过滤 ${positioned.size - masked.size} 行（状态栏 / 页脚）"
            )
            OcrPageMask.compose(masked)
        } else text.text
        return OcrResult(
            rawText = finalText,
            confidence = confidence,
            blockCount = blocks.size,
            lines = masked,
            pageWidth = width,
            pageHeight = height,
            language = language
        )
    }

    /** 释放底层识别器（可选，进程退出时系统亦会回收）。 */
    fun close() {
        runCatching { chineseRecognizer.close() }
        runCatching { latinRecognizer.close() }
    }
}
