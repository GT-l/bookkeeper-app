package com.azu.bookkeeper.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * F2：日志静态加密（AES/GCM + Android Keystore）。
 *
 * 设计取舍（如实说明）：
 * - API 23+ 用 Keystore 生成 AES/GCM 密钥，密钥永不导出到文件，密文带 GCM tag 完整性校验；
 * - 每次加密生成 12 字节安全随机 IV，绝不复用；IV 前缀写入密文头部，解密时取回；
 * - Keystore 不可用（极少 ROM / 测试环境）时降级：返回 null，调用方用仅脱敏明文 + 混淆文件名，
 *   不绕过 Redactor 与总开关；
 * - 只在用户主动导出时解密（CaptureLog.export），内存不长期保留明文。
 */
object LogCrypto {

    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "bookkeeper_log_key"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /**
     * v1.4.7：缓存 Keystore 句柄。旧实现每次加密都走 KeyStore.getInstance + load +
     * getEntry（TEE/Keymaster binder 往返），是最贵的一步；密钥别名固定、进程内不变，
     * 缓存后只有在首次或失败时才访问 Keystore。
     */
    @Volatile private var cachedKey: SecretKey? = null

    private fun key(): SecretKey? {
        cachedKey?.let { return it }
        val resolved = runCatching {
            val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: run {
                    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
                    gen.init(
                        KeyGenParameterSpec.Builder(
                            ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                        )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256)
                            .build()
                    )
                    gen.generateKey()
                }
        }.getOrNull()
        if (resolved != null) cachedKey = resolved
        return resolved
    }

    fun available(context: Context): Boolean = key() != null

    /** 加密：IV(12) + ciphertext+tag。失败返回 null（调用方降级）。 */
    fun encrypt(context: Context, plain: ByteArray): ByteArray? {
        val secret = key() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(
                "${KeyProperties.KEY_ALGORITHM_AES}/${KeyProperties.BLOCK_MODE_GCM}/${KeyProperties.ENCRYPTION_PADDING_NONE}"
            )
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain)
            iv + ct
        }.getOrNull()
    }

    /** 解密：从头部取 IV，GCM 校验失败返回 null。 */
    fun decrypt(context: Context, blob: ByteArray): String? {
        val secret = key() ?: return null
        return runCatching {
            if (blob.size <= IV_BYTES) return@runCatching null
            val iv = blob.copyOfRange(0, IV_BYTES)
            val ct = blob.copyOfRange(IV_BYTES, blob.size)
            val cipher = Cipher.getInstance(
                "${KeyProperties.KEY_ALGORITHM_AES}/${KeyProperties.BLOCK_MODE_GCM}/${KeyProperties.ENCRYPTION_PADDING_NONE}"
            )
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }
}
