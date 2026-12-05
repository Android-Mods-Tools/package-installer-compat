package net.ryuya_dev.packageinstallercompat

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.textview.MaterialTextView
import java.io.IOException

class LicensesActivity : AppCompatActivity() {
    private data class Document(val title: String, val asset: String)

    private val documents by lazy {
        listOf(
            Document(getString(R.string.license_reader_application), "APP_LICENSE.txt"),
            Document(getString(R.string.license_reader_notices), "THIRD_PARTY_NOTICES.txt"),
            Document("Apache License 2.0", "Apache-2.0.txt"),
        )
    }
    private lateinit var toolbar: MaterialToolbar
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private var selected = -1
    private var listOffset = 0
    private val detailBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            selected = -1
            render(listOffset)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val surface = MaterialColors.getColor(window.decorView, MaterialR.attr.colorSurface)
        val frame = FrameLayout(this).apply { setBackgroundColor(surface) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(column, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL))
        frame.addOnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
            val available = right - left - view.paddingLeft - view.paddingRight
            val width = if (available > dp(704)) dp(704) else -1
            val params = column.layoutParams
            if (params.width != width) {
                params.width = width
                column.layoutParams = params
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        toolbar = MaterialToolbar(this).apply {
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationContentDescription(R.string.license_reader_back)
            setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        column.addView(toolbar, LinearLayout.LayoutParams(-1, -2))
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(20), dp(12), dp(20), dp(28))
        }
        scroll = ScrollView(this).apply { addView(content) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(frame)
        ViewCompat.requestApplyInsets(frame)
        val light = ColorUtils.calculateLuminance(surface) > 0.5
        WindowCompat.getInsetsController(window, frame).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        onBackPressedDispatcher.addCallback(this, detailBack)
        selected = savedInstanceState?.getInt("document", -1) ?: -1
        listOffset = savedInstanceState?.getInt("listOffset") ?: 0
        render(savedInstanceState?.getInt("scrollOffset") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("document", selected)
        outState.putInt("listOffset", listOffset)
        outState.putInt("scrollOffset", scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun render(offset: Int = 0) {
        val entry = documents.getOrNull(selected)
        detailBack.isEnabled = entry != null
        toolbar.title = entry?.title ?: getString(R.string.licenses)
        toolbar.menu.clear()
        content.removeAllViews()
        if (entry == null) {
            documents.forEachIndexed { index, document ->
                val row = MaterialTextView(this).apply {
                    text = document.title
                    setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleMedium)
                    minHeight = dp(56)
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
                    val background = android.util.TypedValue()
                    if (theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
                        setBackgroundResource(background.resourceId)
                    }
                    isFocusable = true
                    setOnClickListener {
                        listOffset = scroll.scrollY
                        selected = index
                        render()
                    }
                }
                content.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
        } else {
            val original = try {
                assets.open(entry.asset).bufferedReader().use { it.readText() }
            } catch (_: IOException) {
                null
            }
            if (original != null) {
                toolbar.menu.add(android.R.string.copy).apply {
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    setOnMenuItemClickListener {
                        getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText(entry.title, original))
                        true
                    }
                }
            }
            content.addView(MaterialTextView(this).apply {
                text = original ?: getString(R.string.license_reader_error)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyLarge)
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextIsSelectable(original != null)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val shown = selected
        scroll.post { if (selected == shown) scroll.scrollTo(0, offset) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
