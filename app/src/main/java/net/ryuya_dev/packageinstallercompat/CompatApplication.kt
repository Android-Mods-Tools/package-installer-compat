package net.ryuya_dev.packageinstallercompat

import android.app.Application
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal enum class ConnectionPhase { DISCONNECTED, LOADING, READ_FAILED, CONNECTED, SYNC_FAILED }
internal enum class SaveResult { SAVED, ROLLED_BACK, INCONSISTENT }

internal data class Connection(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val framework: String? = null,
    val allowLowTargetSdk: Boolean = false,
    val explainInstallErrors: Boolean = true,
    val globalSignatureEnabled: Boolean = false,
    val playStoreSignatureUpdateEnabled: Boolean = false,
    val globalDowngradeEnabled: Boolean = false,
    val globalVerificationSkipEnabled: Boolean = false,
    val guardResetEpoch: Long = 0L,
    val blockedGuardHosts: List<String> = emptyList(),
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
) {
    val canEdit get() = phase == ConnectionPhase.CONNECTED && !saving

    fun setting(key: String): Boolean = when (key) {
        Settings.ALLOW_LOW_TARGET_SDK -> allowLowTargetSdk
        Settings.EXPLAIN_INSTALL_ERRORS -> explainInstallErrors
        Settings.GLOBAL_SIGNATURE_ENABLED -> globalSignatureEnabled
        Settings.PLAY_STORE_SIGNATURE_UPDATE -> playStoreSignatureUpdateEnabled
        Settings.GLOBAL_DOWNGRADE_ENABLED -> globalDowngradeEnabled
        Settings.GLOBAL_VERIFICATION_SKIP_ENABLED -> globalVerificationSkipEnabled
        else -> error("不明な設定です")
    }

    fun withSetting(key: String, enabled: Boolean): Connection = when (key) {
        Settings.ALLOW_LOW_TARGET_SDK -> copy(allowLowTargetSdk = enabled)
        Settings.EXPLAIN_INSTALL_ERRORS -> copy(explainInstallErrors = enabled)
        Settings.GLOBAL_SIGNATURE_ENABLED -> copy(globalSignatureEnabled = enabled)
        Settings.PLAY_STORE_SIGNATURE_UPDATE -> copy(playStoreSignatureUpdateEnabled = enabled)
        Settings.GLOBAL_DOWNGRADE_ENABLED -> copy(globalDowngradeEnabled = enabled)
        Settings.GLOBAL_VERIFICATION_SKIP_ENABLED -> copy(globalVerificationSkipEnabled = enabled)
        else -> error("不明な設定です")
    }

    fun syncFailed() = Connection(
        phase = ConnectionPhase.SYNC_FAILED, explainInstallErrors = false,
        guardResetEpoch = guardResetEpoch, blockedGuardHosts = blockedGuardHosts,
    )

    fun finishSave(key: String, enabled: Boolean, result: SaveResult): Connection = when (result) {
        SaveResult.SAVED -> withSetting(key, enabled).copy(saving = false, saveFailed = false)
        SaveResult.ROLLED_BACK -> copy(saving = false, saveFailed = true)
        SaveResult.INCONSISTENT -> syncFailed()
    }
}

/** 失敗した commit でもメモリが変更されるため、確定済みの値を明示的に書き戻す。 */
internal fun saveMirroredSetting(
    previous: Connection,
    key: String,
    enabled: Boolean,
    commit: (Boolean) -> Boolean,
    publish: (Int) -> Boolean,
): SaveResult {
    val oldValue = previous.setting(key)
    fun publishState(state: Connection) = catchNonFatal { publish(RemoteFlags.from(state)) }.getOrDefault(false)
    val committed = catchNonFatal { commit(enabled) }.getOrDefault(false)
    if (committed && publishState(previous.withSetting(key, enabled))) return SaveResult.SAVED

    val restored = catchNonFatal { commit(oldValue) }.getOrDefault(false)
    val fileRestored = !committed || publishState(previous)
    return if (restored && fileRestored) SaveResult.ROLLED_BACK else SaveResult.INCONSISTENT
}

class CompatApplication : Application() {
    internal val connection = MutableLiveData(Connection())
    private val main = Handler(Looper.getMainLooper())
    private val worker = serialWorker()
    private val analysisWorker = serialWorker()
    private var service: XposedService? = null
    private var preferences: SharedPreferences? = null
    @Volatile private var generation = 0L
    private var statusGeneration = 0L
    private val statusRefresh = Runnable { refreshCrashGuardStatus() }

    // 設定ワーカーだけが参照する。復元できなかったインスタンスのメモリ値を再採用しない。
    private var unreliablePreferences: SharedPreferences? = null

    private fun serialWorker() =
        ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }

    override fun onCreate() {
        super.onCreate()
        DexFeatureCache.configureModule(applicationInfo)
        val options = DynamicColorsOptions.Builder()
            .setPrecondition { _, _ -> isMaterialYouEnabled(this) }
            .build()
        DynamicColors.applyToActivitiesIfAvailable(this, options)
        refreshCrashGuardStatus()
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(bound: XposedService) {
                main.post { loadSettings(bound) }
            }

            override fun onServiceDied(dead: XposedService) {
                main.post {
                    if (service !== dead) return@post
                    generation++
                    service = null
                    preferences = null
                    connection.value = Connection(blockedGuardHosts = connection.value?.blockedGuardHosts.orEmpty())
                    refreshCrashGuardStatus()
                }
            }
        })
    }

    internal fun retrySettings() {
        if (connection.value?.phase == ConnectionPhase.READ_FAILED) service?.let(::loadSettings)
    }

    private fun loadSettings(bound: XposedService) {
        val expected = ++generation
        service = bound
        preferences = null
        val previous = connection.value ?: Connection()
        connection.value = Connection(
            phase = ConnectionPhase.LOADING, blockedGuardHosts = previous.blockedGuardHosts,
            guardResetEpoch = previous.guardResetEpoch,
        )
        worker.execute {
            if (expected != generation) return@execute
            val loaded = catchNonFatal {
                val settings = bound.getRemotePreferences(Settings.GROUP)
                settings to Connection(
                    phase = ConnectionPhase.CONNECTED,
                    framework = bound.frameworkName,
                    allowLowTargetSdk = settings.getBoolean(Settings.ALLOW_LOW_TARGET_SDK, false),
                    explainInstallErrors = settings.getBoolean(Settings.EXPLAIN_INSTALL_ERRORS, true),
                    globalSignatureEnabled = settings.getBoolean(Settings.GLOBAL_SIGNATURE_ENABLED, false),
                    playStoreSignatureUpdateEnabled = settings.getBoolean(Settings.PLAY_STORE_SIGNATURE_UPDATE, false),
                    globalDowngradeEnabled = settings.getBoolean(Settings.GLOBAL_DOWNGRADE_ENABLED, false),
                    globalVerificationSkipEnabled = settings.getBoolean(Settings.GLOBAL_VERIFICATION_SKIP_ENABLED, false),
                    guardResetEpoch = settings.getLong(Settings.GUARD_RESET_EPOCH, 0L),
                )
            }.getOrNull()
            if (loaded == null) {
                main.post {
                    if (expected == generation) connection.value = connection.value?.copy(phase = ConnectionPhase.READ_FAILED)
                }
                return@execute
            }
            if (expected != generation) return@execute
            val (settings, state) = loaded
            val synced = settings !== unreliablePreferences && catchNonFatal {
                RemoteFlags.write(bound, RemoteFlags.from(state)) &&
                    (!settings.getBoolean(Settings.SYNC_BLOCKED, false) ||
                        settings.edit().putBoolean(Settings.SYNC_BLOCKED, false).commit())
            }.getOrDefault(false)
            if (!synced) suspendSettings(bound, settings)
            main.post {
                if (expected != generation) return@post
                val latest = connection.value ?: Connection()
                if (!synced) {
                    connection.value = latest.syncFailed()
                    return@post
                }
                preferences = settings
                connection.value = state.copy(blockedGuardHosts = latest.blockedGuardHosts)
                refreshCrashGuardStatus()
                // 接続表示と設定保存を解析の完了待ちにしない。
                analysisWorker.execute {
                    if (expected == generation) catchNonFatal {
                        DexFeatureCache.syncSystemServerFeatures(bound, this@CompatApplication) { expected == generation }
                    }.onFailure { Log.w("PackageInstallerCompat", "DEXKIT_SYSTEM_SYNC_FAILED", it) }
                }
            }
        }
    }

    /** どちらかが書き込めない場合にも、残る経路で標準判定への復帰を要求する。 */
    private fun suspendSettings(bound: XposedService, settings: SharedPreferences) {
        unreliablePreferences = settings
        val blocked = catchNonFatal { settings.edit().putBoolean(Settings.SYNC_BLOCKED, true).commit() }
            .getOrDefault(false)
        val cleared = RemoteFlags.write(bound, 0)
        if (!blocked || !cleared) Log.w("PackageInstallerCompat", "SETTINGS_SYNC_FAILED")
    }

    /** プロバイダの呼び出し元スレッドからの連続通知をまとめる。 */
    internal fun onGuardStatusChanged() {
        main.removeCallbacks(statusRefresh)
        main.post(statusRefresh)
    }

    internal fun refreshCrashGuardStatus() {
        val request = ++statusGeneration
        val epoch = connection.value?.guardResetEpoch ?: 0L
        worker.execute {
            val blocked = catchNonFatal {
                GuardStatusStore.activeBlockedHosts(this@CompatApplication, BuildConfig.VERSION_CODE, epoch)
            }.getOrNull() ?: return@execute
            main.post {
                val latest = connection.value ?: return@post
                if (request == statusGeneration && latest.guardResetEpoch == epoch && latest.blockedGuardHosts != blocked) {
                    connection.value = latest.copy(blockedGuardHosts = blocked)
                }
            }
        }
    }

    internal fun setLowTargetSdkAllowed(enabled: Boolean) = save(Settings.ALLOW_LOW_TARGET_SDK, enabled)

    internal fun setInstallErrorsExplained(enabled: Boolean) = save(Settings.EXPLAIN_INSTALL_ERRORS, enabled)

    internal fun setPlayStoreSignatureUpdateEnabled(enabled: Boolean) =
        save(Settings.PLAY_STORE_SIGNATURE_UPDATE, enabled)

    internal fun setGlobalBypass(key: String, enabled: Boolean) {
        if (key == Settings.GLOBAL_SIGNATURE_ENABLED ||
            key == Settings.GLOBAL_DOWNGRADE_ENABLED ||
            key == Settings.GLOBAL_VERIFICATION_SKIP_ENABLED) save(key, enabled)
    }

    /** 古い通知はエポックで除外する。解除と同時に届いた新しい通知は消去しない。 */
    internal fun resetCrashGuard(onComplete: (Boolean) -> Unit) {
        val settings = preferences
        val bound = service
        val previous = connection.value
        if (settings == null || bound == null || previous == null || !previous.canEdit) {
            onComplete(false)
            return
        }
        val expected = generation
        connection.value = previous.copy(saving = true, saveFailed = false)
        worker.execute {
            val nextEpoch = maxOf(System.currentTimeMillis(), previous.guardResetEpoch + 1L)
            fun commit(epoch: Long) = catchNonFatal {
                settings.edit().putLong(Settings.GUARD_RESET_EPOCH, epoch).commit()
            }.getOrDefault(false)
            val current = expected == generation
            val saved = current && commit(nextEpoch)
            val restored = !current || saved || commit(previous.guardResetEpoch)
            if (!restored) suspendSettings(bound, settings)
            if (saved && !catchNonFatal { GuardStatusStore.recordReset(this@CompatApplication, nextEpoch) }
                    .getOrDefault(false)) {
                Log.w("PackageInstallerCompat", "GUARD_RESET_STATUS_SAVE_FAILED")
            }
            main.post {
                val latest = connection.value
                if (expected != generation || latest == null) {
                    onComplete(false)
                    return@post
                }
                connection.value = when {
                    !restored -> latest.syncFailed()
                    saved -> latest.copy(guardResetEpoch = nextEpoch, blockedGuardHosts = emptyList(), saving = false)
                    else -> latest.copy(saving = false, saveFailed = true)
                }
                if (saved) refreshCrashGuardStatus()
                onComplete(saved)
            }
        }
    }

    private fun save(key: String, enabled: Boolean) {
        val settings = preferences ?: return
        val bound = service ?: return
        val previous = connection.value ?: return
        if (!previous.canEdit || previous.setting(key) == enabled) return
        val expected = generation
        connection.value = previous.copy(saving = true, saveFailed = false)
        worker.execute {
            if (expected != generation) return@execute
            val result = saveMirroredSetting(
                previous, key, enabled,
                commit = { settings.edit().putBoolean(key, it).commit() },
                publish = { RemoteFlags.write(bound, it) },
            )
            if (result == SaveResult.INCONSISTENT) suspendSettings(bound, settings)
            main.post {
                if (expected != generation) return@post
                connection.value = connection.value?.finishSave(key, enabled, result)
            }
        }
    }
}
