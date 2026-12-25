package net.ryuya_dev.packageinstallercompat

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/** ロックの取得に失敗した場合は、排他なしで更新せず呼び出し側に失敗を返す。 */
internal fun <T> File.withStateLock(action: () -> T): T {
    val directory = requireNotNull(absoluteFile.parentFile)
    check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    return FileOutputStream(File(directory, "$name.lock")).use { stream ->
        stream.channel.lock().use { action() }
    }
}

/** 同じディレクトリに同期してから置換する。保存や置換に失敗した場合も一時ファイルを残さない。 */
internal fun File.storeAtomically(properties: Properties) {
    val destination = absoluteFile
    val directory = requireNotNull(destination.parentFile)
    check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    val temporary = File.createTempFile("pic-", ".tmp", directory)
    var published = false
    try {
        temporary.outputStream().use { stream ->
            properties.store(stream, null)
            stream.flush()
            stream.fd.sync()
        }
        published = temporary.renameTo(destination)
        check(published)
    } finally {
        if (!published) temporary.delete()
    }
}

/** ホストに回復可能な失敗を伝播させず、仮想マシン自体の異常は握りつぶさない。 */
internal inline fun <T> catchNonFatal(action: () -> T): Result<T> = try {
    Result.success(action())
} catch (error: Throwable) {
    if (error is VirtualMachineError) throw error
    Result.failure(error)
}
