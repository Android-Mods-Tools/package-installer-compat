package dev.ryuya.packageinstallercompat

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Modifier

class HookEntry : XposedModule() {
    private var hostLoader: ClassLoader? = null
    private var installerLoader: ClassLoader? = null
    private val preparingSignaturePackage = ThreadLocal<String>()
    @Volatile private var preferences: SharedPreferences? = null

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        register(param.classLoader)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.isFirstPackage && param.packageName == INSTALLER_PACKAGE &&
            Application.getProcessName() == INSTALLER_PACKAGE) {
            registerInstallerUi(param.classLoader)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = hostLoader ?: installerLoader ?: return false
        param.setSavedInstanceState(loader)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        val loader = param.savedInstanceState as? ClassLoader ?: return
        val ready = if (param.isSystemServer) register(loader)
            else if (param.processName == INSTALLER_PACKAGE) registerInstallerUi(loader)
            else false
        if (ready) {
            param.oldHookHandles.forEach { it.unhook() }
            Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
        }
    }

    private fun allowsLowTargetSdk(): Boolean = runCatching {
        val settings = preferences ?: getRemotePreferences(Settings.GROUP).also { preferences = it }
        settings.getBoolean(Settings.ALLOW_LOW_TARGET_SDK, false)
    }.getOrDefault(false)

    private fun selectedPackage(): String? = runCatching {
        val settings = preferences ?: getRemotePreferences(Settings.GROUP).also { preferences = it }
        if (!settings.getBoolean(Settings.SIGNATURE_ENABLED, false)) return null
        settings.getString(Settings.SIGNATURE_PACKAGE, null)
    }.getOrNull()

    private fun explainsInstallErrors(): Boolean = runCatching {
        val settings = preferences ?: getRemotePreferences(Settings.GROUP).also { preferences = it }
        settings.getBoolean(Settings.EXPLAIN_INSTALL_ERRORS, true)
    }.getOrDefault(true)

    private fun registerInstallerUi(loader: ClassLoader): Boolean {
        val modern = runCatching { registerModernErrorUi(loader) }.getOrElse {
            Log.w(TAG, "Modern installer error layout unsupported", it)
            false
        }
        val legacy = runCatching { registerLegacyErrorUi(loader) }.getOrElse {
            Log.w(TAG, "Legacy installer error layout unsupported", it)
            false
        }
        if (modern || legacy) installerLoader = loader
        return modern || legacy
    }

    private fun registerModernErrorUi(loader: ClassLoader): Boolean {
        val fragment = loader.loadClass("com.android.packageinstaller.v2.ui.fragments.InstallationFragment")
        val stage = loader.loadClass("com.android.packageinstaller.v2.model.InstallStage")
        val failed = loader.loadClass("com.android.packageinstaller.v2.model.InstallFailed")
        check(stage.isAssignableFrom(failed))
        val update = fragment.getDeclaredMethod("updateUI")
        check(update.returnType == Void.TYPE)
        val current = fragment.getDeclaredMethod("getCurrentInstallStage")
        check(stage.isAssignableFrom(current.returnType))
        val legacyCode = failed.getDeclaredField("legacyCode").apply { isAccessible = true }
        val statusMessage = failed.getDeclaredField("message").apply { isAccessible = true }
        check(legacyCode.type == Int::class.javaPrimitiveType && statusMessage.type == String::class.java)
        val dialog = fragment.getDeclaredField("mDialog").apply { isAccessible = true }
        val messageView = fragment.getDeclaredField("mCustomMessageTextView").apply { isAccessible = true }
        check(Dialog::class.java.isAssignableFrom(dialog.type))
        check(TextView::class.java.isAssignableFrom(messageView.type))

        hook(update).setId("explain-modern-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                if (explainsInstallErrors()) runCatching {
                    val instance = chain.thisObject ?: return@runCatching
                    val failure = current.invoke(instance)?.takeIf { failed.isInstance(it) }
                        ?: return@runCatching
                    val view = messageView.get(instance) as? TextView ?: return@runCatching
                    val popup = dialog.get(instance) as? Dialog ?: return@runCatching
                    val reason = explain(view.context, legacyCode.getInt(failure),
                        statusMessage.get(failure) as? String) ?: return@runCatching
                    popup.setTitle(reason.first)
                    view.text = reason.second
                    view.visibility = View.VISIBLE
                }.onFailure { Log.w(TAG, "Could not display install failure reason", it) }
                result
            }
        Log.i(TAG, "INSTALL_ERROR_UI_READY modern")
        return true
    }

    private fun registerLegacyErrorUi(loader: ClassLoader): Boolean {
        val activityClass = loader.loadClass("com.android.packageinstaller.InstallFailed")
        check(Activity::class.java.isAssignableFrom(activityClass))
        val create = activityClass.getDeclaredMethod("onCreate", Bundle::class.java)
        check(create.returnType == Void.TYPE)
        val dialog = activityClass.getDeclaredField("mDialog").apply { isAccessible = true }
        check(Dialog::class.java.isAssignableFrom(dialog.type))

        hook(create).setId("explain-legacy-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                if (explainsInstallErrors()) runCatching {
                    val activity = chain.thisObject as? Activity ?: return@runCatching
                    val popup = dialog.get(activity) as? Dialog ?: return@runCatching
                    val code = activity.intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", -110)
                    val raw = activity.intent.getStringExtra("android.content.pm.extra.STATUS_MESSAGE")
                    val reason = explain(activity, code, raw) ?: return@runCatching
                    val context = popup.context
                    val ids = listOf("install_failed", "install_failed_blocked",
                        "install_failed_conflict", "install_failed_incompatible", "install_failed_invalid_apk")
                    val views = ids.mapNotNull { name ->
                        context.resources.getIdentifier(name, "id", context.packageName)
                            .takeIf { it != 0 }?.let { popup.findViewById<TextView>(it) }
                    }
                    val text = views.firstOrNull() ?: return@runCatching
                    views.forEach { it.visibility = View.GONE }
                    popup.setTitle(reason.first)
                    text.text = reason.second
                    text.visibility = View.VISIBLE
                }.onFailure { Log.w(TAG, "Could not display legacy install failure reason", it) }
                result
            }
        Log.i(TAG, "INSTALL_ERROR_UI_READY legacy")
        return true
    }

    private fun explain(context: Context, code: Int, raw: String?): Pair<String, String>? {
        if (code >= 0) return null
        val module = context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
        val reason = InstallErrorReason.fromLegacyCode(code)
        val title = module.getString(reason.title)
        val detail = module.getString(reason.detail)
        val system = raw?.replace(Regex("\\s+"), " ")?.trim()?.take(180)
        val body = buildString {
            append(detail)
            append("\n\n")
            append(module.getString(R.string.error_code, code))
            if (!system.isNullOrEmpty()) {
                append("\n")
                append(module.getString(R.string.error_system_detail, system))
            }
        }
        return title to body
    }

    @SuppressLint("BlockedPrivateApi", "SoonBlockedPrivateApi")
    private fun register(loader: ClassLoader): Boolean {
        val lowTargetReady = runCatching { registerLowTargetSdk(loader) }.getOrElse {
            Log.w(TAG, "Low target SDK layout unsupported", it)
            false
        }
        val signatureReady = runCatching { registerSignatureUpdate(loader) }.getOrElse {
            Log.w(TAG, "Signature update layout unsupported", it)
            false
        }
        if (lowTargetReady || signatureReady) hostLoader = loader
        return lowTargetReady || signatureReady
    }

    private fun registerLowTargetSdk(loader: ClassLoader): Boolean {
        val request = loader.loadClass("com.android.server.pm.InstallRequest")
        val helper = loader.loadClass("com.android.server.pm.InstallPackageHelper")
        val prepare = listOf("preparePackage", "preparePackageLI").firstNotNullOfOrNull { name ->
            runCatching { helper.getDeclaredMethod(name, request) }.getOrNull()
        } ?: error("Unrecognized package preparation method")
        check(prepare.returnType == Void.TYPE)
        val args = request.getDeclaredField("mInstallArgs").apply { isAccessible = true }
        check(args.type.name == "com.android.server.pm.InstallArgs")
        val flags = args.type.getDeclaredField("mInstallFlags").apply { isAccessible = true }
        check(flags.type == Int::class.javaPrimitiveType && !Modifier.isFinal(flags.modifiers))
        val lowTargetMask = PackageManager::class.java
            .getDeclaredField("INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK")
            .apply { isAccessible = true }.getInt(null)
        val scopedFlag = TemporaryInstallFlag(args, flags, lowTargetMask)

        hook(prepare).setId("legacy-sdk-package-prepare")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (!allowsLowTargetSdk()) return@intercept chain.proceed()
                val change = runCatching { scopedFlag.addTo(chain.getArg(0)) }.getOrNull()
                try {
                    chain.proceed()
                } finally {
                    if (change != null) runCatching { change.close() }.onFailure {
                        Log.w(TAG, "Could not restore the scoped install flag", it)
                    }
                }
            }
        Log.i(TAG, "INSTALL_COMPAT_HOOK_READY ${prepare.name}")
        return true
    }

    private fun registerSignatureUpdate(loader: ClassLoader): Boolean {
        val request = loader.loadClass("com.android.server.pm.InstallRequest")
        val helper = loader.loadClass("com.android.server.pm.InstallPackageHelper")
        val prepare = listOf("preparePackage", "preparePackageLI").firstNotNullOfOrNull { name ->
            runCatching { helper.getDeclaredMethod(name, request) }.getOrNull()
        } ?: error("Unrecognized package preparation method")
        check(prepare.returnType == Void.TYPE)
        val packageLiteField = request.getDeclaredField("mPackageLite").apply { isAccessible = true }
        check(packageLiteField.type.name == "android.content.pm.parsing.PackageLite")
        val getPackageName = packageLiteField.type.getDeclaredMethod("getPackageName")
        check(getPackageName.returnType == String::class.java)

        val packageSetting = loader.loadClass("com.android.server.pm.PackageSetting")
        val sharedUser = loader.loadClass("com.android.server.pm.SharedUserSetting")
        val signingDetails = loader.loadClass("android.content.pm.SigningDetails")
        val verifier = loader.loadClass("com.android.server.pm.PackageManagerServiceUtils")
            .getDeclaredMethod("verifySignatures", packageSetting, sharedUser, packageSetting,
                signingDetails, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType)
        check(verifier.returnType == Boolean::class.javaPrimitiveType)
        val packageNameField = packageSetting.getDeclaredField("mName").apply { isAccessible = true }
        check(packageNameField.type == String::class.java)
        val capability = signingDetails.getDeclaredMethod("checkCapability", signingDetails,
            Int::class.javaPrimitiveType)
        check(capability.returnType == Boolean::class.javaPrimitiveType)

        hook(capability).setId("selected-signature-capability")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (preparingSignaturePackage.get() == null || chain.getArg(1) != 1) {
                    return@intercept chain.proceed()
                }
                val result = chain.proceed()
                if (result == false) true else result
            }

        hook(prepare).setId("selected-signature-package-prepare")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val selected = selectedPackage()
                val packageLite = packageLiteField.get(chain.getArg(0))
                val candidate = packageLite?.let { getPackageName.invoke(it) as? String }
                if (selected == null || candidate != selected) return@intercept chain.proceed()
                val prior = preparingSignaturePackage.get()
                preparingSignaturePackage.set(selected)
                try {
                    chain.proceed()
                } finally {
                    if (prior == null) preparingSignaturePackage.remove()
                    else preparingSignaturePackage.set(prior)
                }
            }

        hook(verifier).setId("selected-signature-update")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val selected = selectedPackage()
                val eligible = selected != null && chain.getArg(1) == null &&
                    chain.getArg(2) == null &&
                    packageNameField.get(chain.getArg(0)) == selected
                if (!eligible) return@intercept chain.proceed()
                try {
                    chain.proceed()
                } catch (failure: Throwable) {
                    val cause = if (failure is java.lang.reflect.InvocationTargetException) failure.targetException else failure
                    val error = runCatching {
                        cause.javaClass.getDeclaredField("error").apply { isAccessible = true }.getInt(cause)
                    }.getOrNull()
                    if (error != UPDATE_INCOMPATIBLE) throw failure
                    Log.w(TAG, "Allowing selected signature update for $selected")
                    false
                }
            }

        Log.i(TAG, "SIGNATURE_UPDATE_HOOK_READY")
        return true
    }

    private companion object {
        const val TAG = "PackageInstallerCompat"
        const val UPDATE_INCOMPATIBLE = -7
        const val INSTALLER_PACKAGE = "com.google.android.packageinstaller"
    }
}
