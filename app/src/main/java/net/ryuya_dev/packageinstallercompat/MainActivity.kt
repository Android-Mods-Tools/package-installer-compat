package net.ryuya_dev.packageinstallercompat

import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        insertMaterialYouCard(findViewById(R.id.licenses))
        findViewById<View>(R.id.licenses).setOnClickListener {
            startActivity(android.content.Intent(this, LicensesActivity::class.java))
        }
        val lightBackground = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK !=
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBackground
            isAppearanceLightNavigationBars = lightBackground
        }

        val app = application as CompatApplication
        val scroll = findViewById<View>(R.id.settings_scroll)
        val lowTarget = findViewById<MaterialSwitch>(R.id.low_target_toggle)
        val explainErrors = findViewById<MaterialSwitch>(R.id.explain_errors_toggle)
        val signature = findViewById<MaterialSwitch>(R.id.signature_toggle)
        val playStoreSignature = findViewById<MaterialSwitch>(R.id.play_store_signature_toggle)
        val downgrade = findViewById<MaterialSwitch>(R.id.downgrade_toggle)
        val skipVerification = findViewById<MaterialSwitch>(R.id.skip_verification_toggle)
        val statusCard = findViewById<MaterialCardView>(R.id.status_card)
        val status = findViewById<TextView>(R.id.connection_status)
        val crashGuardCard = findViewById<MaterialCardView>(R.id.crash_guard_card)
        val crashGuardStatus = findViewById<TextView>(R.id.crash_guard_status)
        val resetCrashGuard = findViewById<MaterialButton>(R.id.reset_crash_guard)

        resetCrashGuard.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.crash_guard_reset)
                .setMessage(R.string.crash_guard_reset_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.crash_guard_reset_action) { _, _ ->
                    app.resetCrashGuard { saved ->
                        Snackbar.make(
                            scroll,
                            if (saved) R.string.crash_guard_reset_done else R.string.setting_error,
                            Snackbar.LENGTH_LONG,
                        ).show()
                    }
                }
                .show()
        }

        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val safeArea = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val bars = insets.getInsets(safeArea)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        app.connection.observe(this) { state ->
            bind(lowTarget, state, state.allowLowTargetSdk) { app.setLowTargetSdkAllowed(it) }
            bind(explainErrors, state, state.explainInstallErrors) { app.setInstallErrorsExplained(it) }
            bind(signature, state, state.globalSignatureEnabled, R.string.confirm_signature) {
                app.setGlobalBypass(Settings.GLOBAL_SIGNATURE_ENABLED, it)
            }
            bind(
                view = playStoreSignature,
                state = state,
                enabled = state.playStoreSignatureUpdateEnabled,
                editable = state.canEdit && state.globalSignatureEnabled,
            ) {
                app.setPlayStoreSignatureUpdateEnabled(it)
            }
            bind(downgrade, state, state.globalDowngradeEnabled, R.string.confirm_downgrade) {
                app.setGlobalBypass(Settings.GLOBAL_DOWNGRADE_ENABLED, it)
            }
            bind(skipVerification, state, state.globalVerificationSkipEnabled, R.string.confirm_skip_verification) {
                app.setGlobalBypass(Settings.GLOBAL_VERIFICATION_SKIP_ENABLED, it)
            }
            resetCrashGuard.isEnabled = state.canEdit
            renderConnectionStatus(state, statusCard, status)
            renderCrashGuardStatus(state, crashGuardCard, crashGuardStatus)
        }
    }

    override fun onResume() {
        super.onResume()
        val app = application as CompatApplication
        app.retrySettings()
        app.refreshCrashGuardStatus()
    }

    private fun bind(
        view: MaterialSwitch,
        state: Connection,
        enabled: Boolean,
        confirmation: Int? = null,
        editable: Boolean = state.canEdit,
        save: (Boolean) -> Unit,
    ) {
        view.setOnCheckedChangeListener(null)
        view.isEnabled = editable
        view.isChecked = enabled
        view.setOnCheckedChangeListener { _, checked ->
            if (checked && confirmation != null) {
                bind(view, state, false, confirmation, editable, save)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.confirm_global_title)
                    .setMessage(confirmation)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.enable_global) { _, _ -> save(true) }
                    .show()
            } else {
                save(checked)
            }
        }
    }

    private fun renderConnectionStatus(state: Connection, card: MaterialCardView, text: TextView) {
        val message = when (state.phase) {
            ConnectionPhase.LOADING -> getString(R.string.connection_loading)
            ConnectionPhase.READ_FAILED -> getString(R.string.connection_read_failed)
            ConnectionPhase.SYNC_FAILED -> getString(R.string.connection_sync_failed)
            ConnectionPhase.CONNECTED -> if (state.saveFailed) getString(R.string.setting_error)
                else getString(R.string.framework_connected, state.framework)
            ConnectionPhase.DISCONNECTED -> getString(R.string.connection_required)
        }
        card.setOnClickListener { (application as CompatApplication).retrySettings() }
        card.isClickable = state.phase == ConnectionPhase.READ_FAILED
        card.isFocusable = card.isClickable
        val (containerColor, textColor) = when {
            state.saveFailed || state.phase == ConnectionPhase.READ_FAILED || state.phase == ConnectionPhase.SYNC_FAILED ->
                MaterialR.attr.colorErrorContainer to MaterialR.attr.colorOnErrorContainer
            state.phase == ConnectionPhase.CONNECTED ->
                MaterialR.attr.colorSecondaryContainer to MaterialR.attr.colorOnSecondaryContainer
            else -> MaterialR.attr.colorTertiaryContainer to MaterialR.attr.colorOnTertiaryContainer
        }
        card.setCardBackgroundColor(MaterialColors.getColor(card, containerColor))
        text.setTextColor(MaterialColors.getColor(text, textColor))
        text.text = message
    }

    /** クラッシュ保護のブロック発動状態をカードとステータス表示へ反映する。 */
    private fun renderCrashGuardStatus(state: Connection, card: MaterialCardView, text: TextView) {
        val blocked = state.blockedGuardHosts
        if (blocked.isEmpty()) {
            card.setCardBackgroundColor(MaterialColors.getColor(card, MaterialR.attr.colorSurfaceContainerHighest))
            text.setTextColor(MaterialColors.getColor(text, MaterialR.attr.colorOnSurfaceVariant))
            text.text = getString(R.string.crash_guard_status_ok)
        } else {
            val labels = blocked.map { formatHostLabel(it) }.distinct().joinToString(", ")
            card.setCardBackgroundColor(MaterialColors.getColor(card, MaterialR.attr.colorErrorContainer))
            text.setTextColor(MaterialColors.getColor(text, MaterialR.attr.colorOnErrorContainer))
            text.text = getString(R.string.crash_guard_status_blocked, labels)
        }
    }

    private fun formatHostLabel(host: String): String = when (host) {
        GuardStatusStore.HOST_SYSTEM_SERVER -> getString(R.string.crash_guard_host_system_server)
        GuardStatusStore.HOST_INSTALLER_GOOGLE,
        GuardStatusStore.HOST_INSTALLER_AOSP -> getString(R.string.crash_guard_host_installer)
        GuardStatusStore.HOST_PLAY_STORE -> getString(R.string.crash_guard_host_play_store)
        GuardStatusStore.HOST_GALAXY_STORE -> getString(R.string.crash_guard_host_galaxy_store)
        else -> host
    }
}
