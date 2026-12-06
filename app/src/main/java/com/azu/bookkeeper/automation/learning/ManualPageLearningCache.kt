package com.azu.bookkeeper.automation.learning

import com.azu.bookkeeper.automation.capture.PaymentScreenRecognizer

/**
 * v1.5.0：已学习页面的进程内缓存。
 *
 * 无障碍服务每 2~3 秒轮询一次，不能每次都查 Room；学习结果在手动识屏时写入，
 * 同一个主进程内立即刷新这里。进程重启后由无障碍服务连接时从数据库重新装载。
 *
 * 只缓存「已学习」的页面指纹与包名——未达门槛的页面天然不会被自动触发。
 */
object ManualPageLearningCache {

    @Volatile
    private var learnedHashes: Set<String> = emptySet()

    @Volatile
    private var watchedPackages: Set<String> = emptySet()

    @Synchronized
    fun update(learnedPages: List<Pair<String, String>>) {
        learnedHashes = learnedPages
            .asSequence()
            .map { it.first }
            .filter { it.isNotBlank() }
            .toSet()
        watchedPackages = learnedPages
            .asSequence()
            .map { PaymentScreenRecognizer.normalizePackage(it.second) }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun isLearned(pageHash: String): Boolean =
        pageHash.isNotBlank() && pageHash in learnedHashes

    /** 该包名是否因为「有页面被学习」而需要额外参与轮询。 */
    fun isWatchedPackage(packageName: String): Boolean {
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        return pkg.isNotBlank() && pkg in watchedPackages
    }

    fun learnedHashCount(): Int = learnedHashes.size

    fun watchedPackageCount(): Int = watchedPackages.size

    @Synchronized
    fun clear() {
        learnedHashes = emptySet()
        watchedPackages = emptySet()
    }
}
