package dev.ryuya.packageinstallercompat

import android.content.res.Configuration
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private data class DowngradeSelection(
        val file: File,
        val packageName: String,
        val version: String,
        val newSignatureSha256: String?,
    )

    private val inspector = Executors.newSingleThreadExecutor()
    private var pendingApk: Triple<File, String, String>? = null
    private var pendingDowngradeApk: Triple<File, String, String>? = null
    private val chooseApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspectApk(uri)
    }
    private val chooseDowngradeApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspectDowngradeApk(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val lightBackground = nightMode != Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBackground
            isAppearanceLightNavigationBars = lightBackground
        }

        val app = application as CompatApplication
        val scroll = findViewById<View>(R.id.settings_scroll)
        val lowTargetToggle = findViewById<MaterialSwitch>(R.id.low_target_toggle)
        val explainErrorsToggle = findViewById<MaterialSwitch>(R.id.explain_errors_toggle)
        val statusCard = findViewById<MaterialCardView>(R.id.status_card)
        val status = findViewById<TextView>(R.id.connection_status)
        val signatureStatus = findViewById<TextView>(R.id.signature_status)
        val signatureChoose = findViewById<View>(R.id.signature_choose)
        val signatureClear = findViewById<View>(R.id.signature_clear)
        val signatureToggle = findViewById<MaterialSwitch>(R.id.signature_toggle)
        val downgradeStatus = findViewById<TextView>(R.id.downgrade_status)
        val downgradeChoose = findViewById<View>(R.id.downgrade_choose)
        val downgradeClear = findViewById<View>(R.id.downgrade_clear)
        val downgradeToggle = findViewById<MaterialSwitch>(R.id.downgrade_toggle)
        val skipVerificationToggle = findViewById<MaterialSwitch>(R.id.skip_verification_toggle)
        signatureChoose.setOnClickListener {
            if (!packageManager.canRequestPackageInstalls()) {
                startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", packageName, null)))
                signatureStatus.setText(R.string.signature_update_permission)
            } else {
                chooseApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
            }
        }
        signatureClear.setOnClickListener { app.setSignatureTarget(null, null) }
        downgradeChoose.setOnClickListener {
            if (!packageManager.canRequestPackageInstalls()) {
                startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", packageName, null)))
                downgradeStatus.setText(R.string.signature_update_permission)
            } else {
                chooseDowngradeApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
            }
        }
        downgradeClear.setOnClickListener { app.setDowngradeTarget(null, null) }

        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val safeArea = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val bars = insets.getInsets(safeArea)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        app.connection.observe(this) { state ->
            lowTargetToggle.setOnCheckedChangeListener(null)
            lowTargetToggle.isEnabled = state.framework != null && !state.saving
            lowTargetToggle.isChecked = state.allowLowTargetSdk
            lowTargetToggle.setOnCheckedChangeListener { _, enabled ->
                app.setLowTargetSdkAllowed(enabled)
            }
            explainErrorsToggle.setOnCheckedChangeListener(null)
            explainErrorsToggle.isEnabled = state.framework != null && !state.saving
            explainErrorsToggle.isChecked = state.explainInstallErrors
            explainErrorsToggle.setOnCheckedChangeListener { _, enabled ->
                app.setInstallErrorsExplained(enabled)
            }
            renderConnectionStatus(state, statusCard, status)
            signatureChoose.isEnabled = state.framework != null && !state.saving
            signatureClear.isEnabled = state.framework != null && !state.saving && state.signaturePackage != null
            signatureToggle.setOnCheckedChangeListener(null)
            signatureToggle.isEnabled = state.framework != null && !state.saving && state.signaturePackage != null
            signatureToggle.isChecked = state.signatureEnabled
            signatureToggle.setOnCheckedChangeListener { _, enabled -> app.setSignatureEnabled(enabled) }
            downgradeChoose.isEnabled = state.framework != null && !state.saving
            downgradeClear.isEnabled = state.framework != null && !state.saving && state.downgradePackage != null
            downgradeToggle.setOnCheckedChangeListener(null)
            downgradeToggle.isEnabled = state.framework != null && !state.saving && state.downgradePackage != null
            downgradeToggle.isChecked = state.downgradeEnabled
            downgradeToggle.setOnCheckedChangeListener { _, enabled -> app.setDowngradeEnabled(enabled) }
            skipVerificationToggle.setOnCheckedChangeListener(null)
            skipVerificationToggle.isEnabled = state.framework != null && !state.saving &&
                ((state.signatureEnabled && state.signaturePackage != null) ||
                    (state.downgradeEnabled && state.downgradePackage != null))
            skipVerificationToggle.isChecked = state.skipVerification
            skipVerificationToggle.setOnCheckedChangeListener { _, enabled -> app.setSkipVerification(enabled) }
            if (!state.saving) {
                signatureStatus.text = if (state.signaturePackage != null && state.signatureSha256 != null) {
                    getString(R.string.signature_update_selected, state.signaturePackage, state.signatureSha256)
                } else {
                    getString(R.string.signature_update_none)
                }
                val apk = pendingApk
                if (apk != null && state.signatureEnabled && state.signaturePackage == apk.second &&
                    state.signatureSha256 == apk.third && !state.saveFailed) {
                    pendingApk = null
                    openInstaller(apk.first, signatureStatus, R.string.signature_update_invalid)
                }
                downgradeStatus.text = if (state.downgradePackage != null && state.downgradeVersion != null) {
                    getString(R.string.downgrade_selected, state.downgradePackage, state.downgradeVersion)
                } else {
                    getString(R.string.downgrade_none)
                }
                val older = pendingDowngradeApk
                if (older != null && state.downgradeEnabled && state.downgradePackage == older.second &&
                    state.downgradeVersion == older.third && !state.saveFailed) {
                    pendingDowngradeApk = null
                    openInstaller(older.first, downgradeStatus, R.string.downgrade_invalid)
                }
            }
        }
    }

    override fun onDestroy() {
        inspector.shutdown()
        super.onDestroy()
    }

    private fun inspectApk(source: Uri) {
        val status = findViewById<TextView>(R.id.signature_status)
        status.setText(R.string.signature_update_pending)
        inspector.execute {
            val candidate = runCatching {
                val dir = File(cacheDir, "selected-apk").apply { mkdirs() }
                val file = File(dir, "update.apk")
                contentResolver.openInputStream(source)!!.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                val incoming = requireNotNull(packageManager.getPackageArchiveInfo(file.absolutePath, flags))
                val installed = packageManager.getPackageInfo(incoming.packageName, flags)
                require(incoming.packageName != packageName)
                require(installed.applicationInfo!!.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0)
                require(installed.sharedUserId == null && incoming.sharedUserId == null)
                val newSignature = requireNotNull(incoming.signingInfo).apkContentsSigners.single()
                val oldSignature = requireNotNull(installed.signingInfo).apkContentsSigners.single()
                require(!newSignature.toByteArray().contentEquals(oldSignature.toByteArray()))
                Triple(file, incoming.packageName, fingerprint(newSignature))
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                candidate.onSuccess { (file, name, digest) ->
                    pendingApk = Triple(file, name, digest)
                    (application as CompatApplication).setSignatureTarget(name, digest)
                }.onFailure {
                    status.setText(R.string.signature_update_invalid)
                }
            }
        }
    }

    private fun inspectDowngradeApk(source: Uri) {
        val status = findViewById<TextView>(R.id.downgrade_status)
        status.setText(R.string.downgrade_pending)
        inspector.execute {
            val candidate = runCatching {
                val dir = File(cacheDir, "selected-apk").apply { mkdirs() }
                val file = File(dir, "downgrade.apk")
                contentResolver.openInputStream(source)!!.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                val incoming = requireNotNull(packageManager.getPackageArchiveInfo(file.absolutePath, flags))
                val installed = packageManager.getPackageInfo(incoming.packageName, flags)
                require(incoming.packageName != packageName)
                require(installed.applicationInfo!!.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0)
                require(installed.sharedUserId == null && incoming.sharedUserId == null)
                require(isOlderVersion(incoming, installed))
                val newSignature = requireNotNull(incoming.signingInfo).apkContentsSigners.single()
                val oldSignature = requireNotNull(installed.signingInfo).apkContentsSigners.single()
                val newSha256 = if (newSignature.toByteArray().contentEquals(oldSignature.toByteArray())) {
                    null
                } else {
                    fingerprint(newSignature)
                }
                DowngradeSelection(file, incoming.packageName,
                    "${installed.longVersionCode} → ${incoming.longVersionCode}", newSha256)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                candidate.onSuccess { selection ->
                    pendingDowngradeApk = Triple(selection.file, selection.packageName, selection.version)
                    (application as CompatApplication).setDowngradeTarget(
                        selection.packageName, selection.version, selection.newSignatureSha256)
                }.onFailure {
                    status.setText(R.string.downgrade_invalid)
                }
            }
        }
    }

    private fun isOlderVersion(incoming: PackageInfo, installed: PackageInfo): Boolean {
        if (incoming.longVersionCode != installed.longVersionCode) {
            return incoming.longVersionCode < installed.longVersionCode
        }
        if (incoming.baseRevisionCode < installed.baseRevisionCode) return true
        val oldSplits = installed.splitNames ?: return false
        val oldRevisions = installed.splitRevisionCodes ?: return false
        val newSplits = incoming.splitNames ?: return false
        val newRevisions = incoming.splitRevisionCodes ?: return false
        return newSplits.indices.any { index ->
            val oldIndex = oldSplits.indexOf(newSplits[index])
            oldIndex >= 0 && index < newRevisions.size && oldIndex < oldRevisions.size &&
                newRevisions[index] < oldRevisions[oldIndex]
        }
    }

    private fun openInstaller(file: File, status: TextView, error: Int) {
        val content = FileProvider.getUriForFile(this, "$packageName.apk", file)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(content, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("APK", content)
        }
        try {
            startActivity(installIntent)
        } catch (_: ActivityNotFoundException) {
            status.setText(error)
        } catch (_: SecurityException) {
            status.setText(error)
        }
    }

    private fun fingerprint(signature: Signature): String = MessageDigest.getInstance("SHA-256")
        .digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun renderConnectionStatus(state: Connection, card: MaterialCardView, text: TextView) {
        val message = when {
            state.saveFailed -> getString(R.string.setting_error)
            state.framework != null -> getString(R.string.framework_connected, state.framework)
            else -> getString(R.string.connection_required)
        }
        val (containerColor, textColor) = when {
            state.saveFailed -> MaterialR.attr.colorErrorContainer to MaterialR.attr.colorOnErrorContainer
            state.framework != null -> MaterialR.attr.colorSecondaryContainer to MaterialR.attr.colorOnSecondaryContainer
            else -> MaterialR.attr.colorSurfaceContainer to MaterialR.attr.colorOnSurfaceVariant
        }
        card.setCardBackgroundColor(MaterialColors.getColor(card, containerColor))
        text.setTextColor(MaterialColors.getColor(text, textColor))
        text.text = message
    }
}
