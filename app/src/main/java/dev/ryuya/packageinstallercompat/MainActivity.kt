package dev.ryuya.packageinstallercompat

import android.content.res.Configuration
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
    private val inspector = Executors.newSingleThreadExecutor()
    private var pendingApk: Triple<File, String, String>? = null
    private val chooseApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspectApk(uri)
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
                    val content = FileProvider.getUriForFile(this, "$packageName.apk", apk.first)
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(content, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri("APK", content)
                    }
                    try {
                        startActivity(installIntent)
                    } catch (_: ActivityNotFoundException) {
                        signatureStatus.setText(R.string.signature_update_invalid)
                    } catch (_: SecurityException) {
                        signatureStatus.setText(R.string.signature_update_invalid)
                    }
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
