package net.ryuya_dev.packageinstallercompat

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** 一度の登録で取得した APK 情報を、クラッシュ保護と各機能のキャッシュで共用する。 */
internal class ApkSnapshot(path: String, version: Long, splits: List<String>, fingerprint: String, sdk: Int) {
    private val base = describe(path, "|")
    val signature = "$fingerprint|$sdk|$version|${base ?: path}|${splitSignature(splits)}"

    // キャッシュだけで登録できた場合は読み取り権限の追加照会を行わない。
    val readable by lazy { base != null && File(path).canRead() }

    companion object {
        private fun describe(path: String, separator: String): String? = catchNonFatal {
            val info = Files.readAttributes(File(path).toPath(), BasicFileAttributes::class.java)
            if (info.isRegularFile) {
                "$path$separator${info.size()}$separator${info.lastModifiedTime().toMillis()}"
            } else null
        }.getOrNull()

        fun splitSignature(splits: List<String>): String =
            splits.filter { it.isNotBlank() }.sorted().joinToString(",") { describe(it, ":") ?: it }
    }
}
