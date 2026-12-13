package net.ryuya_dev.packageinstallercompat

import android.app.Application
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.MutableLiveData
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class Connection(
    val framework: String? = null,
    val allowLowTargetSdk: Boolean = false,
    val explainInstallErrors: Boolean = true,
    val globalSignatureEnabled: Boolean = false,
    val globalDowngradeEnabled: Boolean = false,
    val globalVerificationSkipEnabled: Boolean = false,
    val guardResetEpoch: Long = 0L,
    val blockedGuardHosts: List<String> = emptyList(),
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
)

class CompatApplication : Application() {
    internal val connection = MutableLiveData(Connection())
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, LinkedBlockingQueue())
        .apply { allowCoreThreadTimeOut(true) }
    private var service: XposedService? = null
    private var preferences: SharedPreferences? = null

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
                main.post {
                    service = bound
                    preferences = null
                    val existingBlocked = connection.value?.blockedGuardHosts.orEmpty()
                    connection.value = Connection(blockedGuardHosts = existingBlocked)
                    worker.execute {
                        val loaded = runCatching {
                            val settings = bound.getRemotePreferences(Settings.GROUP)
                            val resetEpoch = settings.getLong(Settings.GUARD_RESET_EPOCH, 0L)
                            val blocked = runCatching {
                                GuardStatusStore.activeBlockedHosts(
                                    context = this@CompatApplication,
                                    currentModuleVersion = BuildConfig.VERSION_CODE,
                                    currentResetEpoch = resetEpoch,
                                )
                            }.getOrDefault(emptyList())
                            settings to Connection(
                                framework = bound.frameworkName,
                                allowLowTargetSdk = settings.getBoolean(Settings.ALLOW_LOW_TARGET_SDK, false),
                                explainInstallErrors = settings.getBoolean(Settings.EXPLAIN_INSTALL_ERRORS, true),
                                globalSignatureEnabled = settings.getBoolean(Settings.GLOBAL_SIGNATURE_ENABLED, false),
                                globalDowngradeEnabled = settings.getBoolean(Settings.GLOBAL_DOWNGRADE_ENABLED, false),
                                globalVerificationSkipEnabled = settings.getBoolean(
                                    Settings.GLOBAL_VERIFICATION_SKIP_ENABLED, false),
                                guardResetEpoch = resetEpoch,
                                blockedGuardHosts = blocked,
                            )
                        }.getOrNull() ?: return@execute
                        runCatching { RemoteFlags.write(bound, RemoteFlags.from(loaded.second)) }
                        runCatching { DexFeatureCache.syncSystemServerFeatures(bound, this@CompatApplication) }
                        main.post {
                            if (service === bound) {
                                preferences = loaded.first
                                connection.value = loaded.second
                            }
                        }
                    }
                }
            }

            override fun onServiceDied(dead: XposedService) {
                main.post {
                    if (service === dead) {
                        service = null
                        preferences = null
                        val existingBlocked = connection.value?.blockedGuardHosts.orEmpty()
                        connection.value = Connection(blockedGuardHosts = existingBlocked)
                    }
                }
            }
        })
    }

    /** 保存済みのクラッシュ保護ブロック状態を再読込して UI へ反映する。 */
    internal fun refreshCrashGuardStatus() {
        val currentEpoch = connection.value?.guardResetEpoch ?: 0L
        worker.execute {
            val blocked = runCatching {
                GuardStatusStore.activeBlockedHosts(
                    context = this@CompatApplication,
                    currentModuleVersion = BuildConfig.VERSION_CODE,
                    currentResetEpoch = currentEpoch,
                )
            }.getOrDefault(emptyList())
            main.post {
                val latest = connection.value ?: Connection()
                if (latest.blockedGuardHosts != blocked) {
                    connection.value = latest.copy(blockedGuardHosts = blocked)
                }
            }
        }
    }

    internal fun setLowTargetSdkAllowed(enabled: Boolean) = save(Settings.ALLOW_LOW_TARGET_SDK, enabled)

    internal fun setInstallErrorsExplained(enabled: Boolean) = save(Settings.EXPLAIN_INSTALL_ERRORS, enabled)

    internal fun setGlobalBypass(key: String, enabled: Boolean) {
        if (key == Settings.GLOBAL_SIGNATURE_ENABLED ||
            key == Settings.GLOBAL_DOWNGRADE_ENABLED ||
            key == Settings.GLOBAL_VERIFICATION_SKIP_ENABLED) save(key, enabled)
    }

    /** クラッシュ保護解除エポックをリモート設定へ保存し、全ホストの保護ブロックを解除する。 */
    internal fun resetCrashGuard(onComplete: (Boolean) -> Unit) {
        val settings = preferences ?: run {
            onComplete(false)
            return
        }
        val previous = connection.value ?: run {
            onComplete(false)
            return
        }
        if (previous.saving) {
            onComplete(false)
            return
        }
        connection.value = previous.copy(saving = true, saveFailed = false)
        worker.execute {
            var nextEpoch = previous.guardResetEpoch
            val saved = runCatching {
                val prev = settings.getLong(Settings.GUARD_RESET_EPOCH, 0L)
                nextEpoch = maxOf(System.currentTimeMillis(), prev + 1L)
                val committed = settings.edit().putLong(Settings.GUARD_RESET_EPOCH, nextEpoch).commit()
                if (committed) {
                    runCatching { GuardStatusStore.clearAll(this@CompatApplication) }
                }
                committed
            }.getOrDefault(false)
            main.post {
                if (preferences === settings) {
                    connection.value = previous.copy(
                        guardResetEpoch = if (saved) nextEpoch else previous.guardResetEpoch,
                        blockedGuardHosts = if (saved) emptyList() else previous.blockedGuardHosts,
                        saving = false,
                        saveFailed = !saved,
                    )
                }
                onComplete(saved)
            }
        }
    }

    private fun save(key: String, enabled: Boolean) {
        val settings = preferences ?: return
        val bound = service ?: return
        val previous = connection.value ?: return
        if (previous.saving) return
        connection.value = previous.copy(saving = true, saveFailed = false)
        worker.execute {
            val updated = previous.copy(
                allowLowTargetSdk = if (key == Settings.ALLOW_LOW_TARGET_SDK)
                    enabled else previous.allowLowTargetSdk,
                explainInstallErrors = if (key == Settings.EXPLAIN_INSTALL_ERRORS)
                    enabled else previous.explainInstallErrors,
                globalSignatureEnabled = if (key == Settings.GLOBAL_SIGNATURE_ENABLED)
                    enabled else previous.globalSignatureEnabled,
                globalDowngradeEnabled = if (key == Settings.GLOBAL_DOWNGRADE_ENABLED)
                    enabled else previous.globalDowngradeEnabled,
                globalVerificationSkipEnabled = if (key == Settings.GLOBAL_VERIFICATION_SKIP_ENABLED)
                    enabled else previous.globalVerificationSkipEnabled,
            )
            val oldEnabled = when (key) {
                Settings.ALLOW_LOW_TARGET_SDK -> previous.allowLowTargetSdk
                Settings.EXPLAIN_INSTALL_ERRORS -> previous.explainInstallErrors
                Settings.GLOBAL_SIGNATURE_ENABLED -> previous.globalSignatureEnabled
                Settings.GLOBAL_DOWNGRADE_ENABLED -> previous.globalDowngradeEnabled
                else -> previous.globalVerificationSkipEnabled
            }
            var prefsSaved = false
            val saved = runCatching {
                prefsSaved = settings.edit().putBoolean(key, enabled).commit()
                if (!prefsSaved) return@runCatching false
                RemoteFlags.write(bound, RemoteFlags.from(updated))
                true
            }.getOrDefault(false)
            if (prefsSaved && !saved) {
                runCatching { settings.edit().putBoolean(key, oldEnabled).commit() }
                runCatching { RemoteFlags.write(bound, RemoteFlags.from(previous)) }
            }
            main.post {
                if (preferences !== settings) return@post
                connection.value = (if (saved) updated else previous).copy(
                    saving = false, saveFailed = !saved)
            }
        }
    }
}
