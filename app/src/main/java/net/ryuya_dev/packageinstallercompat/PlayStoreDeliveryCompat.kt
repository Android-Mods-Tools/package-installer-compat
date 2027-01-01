package net.ryuya_dev.packageinstallercompat

import android.net.Uri
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Google Play ストアの配信 URL (`/fdfe/delivery`) から異署名アプリ更新時に除去するクエリパラメータ。
 *
 * - `ch`: 現在インストール済み APK の証明書ハッシュ（異署名だとサーバーが ERROR_NOT_FOUND を返す）
 * - `bvc` / `pf` / `bda` / `bf`: 異署名 APK に対する差分パッチ配信要求用パラメータ
 *
 * なお `shh` は Play ストア自身のセルフアップデート用ハッシュのため除去対象に含めない。
 */
internal val PLAY_DELIVERY_STRIP_PARAMS: Set<String> = setOf("ch", "bvc", "pf", "bda", "bf")

/**
 * Google Play ストアのローカル証明書一致チェックで不一致を許可したパッケージを記録するトラッカー。
 *
 * 配信 URL 補正時に「現在インストールされている証明書が本当に不一致と判定されたものか」を照合し、
 * 通常の正規署名アプリへ影響を与えず、かつ更新完了後の古い記録を自己クリーンアップする。
 */
internal class PlayCertMismatchTracker(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val entries = ConcurrentHashMap<String, Set<String>>()

    /** 署名不一致を許可したパッケージと、その時点のインストール済み証明書ハッシュ集合を記録する。 */
    fun recordMismatch(packageName: String?, installedCerts: Collection<String>?) {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return
        val certs = installedCerts?.mapNotNull { it.takeIf(String::isNotBlank) }?.toSet().orEmpty()
        if (certs.isEmpty()) return
        synchronized(entries) {
            if (!entries.containsKey(pkg) && entries.size >= maxEntries) {
                entries.keys.firstOrNull()?.let(entries::remove)
            }
            entries[pkg] = certs
        }
    }

    /**
     * ローカル証明書チェックが正規に一致 (`true`) したときに記録を解除する。
     *
     * Play ストアの証明書チェックメソッドは引数が `null` のときに比較を行わず `true` を返す仕様があるため、
     * 非空の証明書配列で一致した場合のみ既存記録を削除する。
     */
    fun recordMatch(packageName: String?, installedCerts: Collection<String>?) {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return
        val hasCerts = installedCerts?.any { it.isNotBlank() } == true
        if (!hasCerts) return
        entries.remove(pkg)
    }

    /** 指定パッケージの記録を明示的に削除する（署名不一致許可が無効なとき等）。 */
    fun clear(packageName: String?) {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return
        entries.remove(pkg)
    }

    /**
     * 配信リクエストのクエリパラメータを補正すべきか判定する。
     *
     * 記録済みの異署名ハッシュと一致すれば `true` を返す。
     * 記録があるにもかかわらず `certHash` が一致しない場合は既に別署名（正規署名など）へ
     * 入れ替わっているため、古い記録を削除して `false` を返す。
     */
    fun shouldSanitizeDelivery(packageName: String?, certHash: String?): Boolean {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return false
        val hash = certHash?.takeIf { it.isNotBlank() } ?: return false
        val recorded = entries[pkg] ?: return false
        if (hash in recorded) return true
        entries.remove(pkg, recorded)
        return false
    }

    /** ホットリロード引き継ぎ用のスナップショットを作成する。 */
    fun snapshot(): HashMap<String, ArrayList<String>> {
        val out = HashMap<String, ArrayList<String>>()
        for ((pkg, certs) in entries) {
            if (pkg.isNotBlank() && certs.isNotEmpty()) {
                out[pkg] = ArrayList(certs)
            }
        }
        return out
    }

    /** ホットリロード引き継ぎデータから記録を復元する。 */
    fun restore(saved: Map<*, *>?) {
        if (saved.isNullOrEmpty()) return
        for ((rawKey, rawValue) in saved) {
            val pkg = rawKey as? String ?: continue
            val certs = (rawValue as? Collection<*>)?.mapNotNull { it as? String } ?: continue
            recordMismatch(pkg, certs)
        }
    }

    internal fun size(): Int = entries.size

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
    }
}

/** 任意の配列引数から非空の証明書ハッシュ文字列リストを取り出す。 */
internal fun extractCertHashes(raw: Any?): List<String>? {
    val array = raw as? Array<*> ?: return null
    return array.mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }
}

/** 配信 URL クエリに除去対象パラメータが含まれているか判定する。 */
internal fun hasPlayDeliveryStripParam(
    names: Collection<String>,
    stripParams: Set<String> = PLAY_DELIVERY_STRIP_PARAMS,
): Boolean = names.any { it in stripParams }

/**
 * 配信 URL のクエリパラメータ列から異署名・差分パッチ用パラメータだけを除外する。
 * 同一キーの複数値（`fdcf` / `dmcf` / `mn` 等）と並び順はそのまま維持する。
 */
internal fun filterPlayDeliveryQueryParams(
    entries: List<Pair<String, String>>,
    stripParams: Set<String> = PLAY_DELIVERY_STRIP_PARAMS,
): List<Pair<String, String>> = entries.filter { (key, _) -> key !in stripParams }

/**
 * Google Play の配信 `Uri` から異署名更新を阻害するクエリパラメータを除去した `Uri` を返す。
 * 除去対象が含まれない場合は元の `Uri` をそのまま返す。
 */
internal fun sanitizePlayDeliveryUri(
    uri: Uri,
    stripParams: Set<String> = PLAY_DELIVERY_STRIP_PARAMS,
): Uri {
    val names = uri.queryParameterNames
    if (!hasPlayDeliveryStripParam(names, stripParams)) return uri
    val originalEntries = ArrayList<Pair<String, String>>()
    for (name in names) {
        for (value in uri.getQueryParameters(name)) {
            originalEntries.add(name to value)
        }
    }
    val filtered = filterPlayDeliveryQueryParams(originalEntries, stripParams)
    val builder = uri.buildUpon().clearQuery()
    for ((name, value) in filtered) {
        builder.appendQueryParameter(name, value)
    }
    return builder.build()
}

/** Play ストアの配信 URL 構築メソッド（`static Uri (String, DeliveryRequest)`）かを検証する。 */
internal fun validatePlayDeliveryUriMethod(method: Method): Boolean {
    if (!Modifier.isStatic(method.modifiers)) return false
    if (method.returnType != Uri::class.java) return false
    val params = method.parameterTypes
    return params.size == 2 &&
        params[0] == String::class.java &&
        !params[1].isPrimitive &&
        params[1] != String::class.java
}
