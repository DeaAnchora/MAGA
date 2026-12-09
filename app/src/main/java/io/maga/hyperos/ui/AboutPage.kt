package io.maga.hyperos.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.RelativeCornerSize
import io.maga.hyperos.BuildConfig
import io.maga.hyperos.R

internal class AboutPage(private val host: Activity, private val ui: MagaStyle) {
    private val profileAddress = "github.com/DeaAnchora"
    private val profileUrl = "https://$profileAddress"
    private val repoUrl = "$profileUrl/MAGA"

    fun build(): ScrollView {
        val content = ui.column(16)
        with(ui.card(content, 0)) {
            addView(ImageView(host).apply {
                setImageResource(R.mipmap.ic_launcher)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
            ui.stack(this, ui.heading(host.getString(R.string.about_app_name), 22), 12)
            ui.stack(this, ui.pill(host.getString(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), MagaStyle.Tone.ACCENT), 8, -2)
            ui.stack(this, ui.note(host.getString(R.string.about_description)), 12)
        }
        with(ui.card(content)) {
            ui.stack(this, ui.heading(host.getString(R.string.about_github)))
            ui.stack(this, profileRow(), 12)
            ui.stack(this, ui.note(host.getString(R.string.about_github_repo), 12), 14)
            ui.stack(this, ui.text(repoUrl, 14, ui.accentText).apply { textDirection = View.TEXT_DIRECTION_LTR }, 5)
            ui.stack(this, ui.note(host.getString(R.string.about_license), 12), 12)
            ui.stack(this, ui.text(host.getString(R.string.about_license_value), 14), 5)
            ui.stack(this, ui.button(host.getString(R.string.about_open_repo), ui.accentSoft, ui.accentText) {
                open(repoUrl, R.string.about_github_repo, R.string.about_no_browser_repo)
            }, 12)
            ui.stack(this, ui.button(host.getString(R.string.about_copy_repo)) {
                copy(repoUrl, R.string.about_github_repo, R.string.about_copied_repo)
            }, 6)
        }
        with(ui.card(content)) {
            ui.stack(this, ui.heading("快速开始"))
            ui.stack(this, ui.note("1. 在 LSPosed 启用 MAGA，按「工具」中的推荐列表选择作用域，然后重启设备。"), 9)
            ui.stack(this, ui.note("2. 在「模块」或「工具」中授予系统设置写入权限；没有 Root 时可在电脑上运行 ADB 授权命令。"), 8)
            ui.stack(this, ui.note("3. 打开模块卡片配置功能。壁纸可检测回执，小白条可按应用扫描，通知选项在系统通知设置中调整。"), 8)
        }
        return ui.scroll(content).apply { id = R.id.about_scroll }
    }

    private fun profileRow() = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ui.dp(60)
        setPaddingRelative(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
        background = ui.ripple(ui.inner, 16, ui.stroke)
        addView(ShapeableImageView(host).apply {
            setImageResource(R.drawable.avatar_deaanchora)
            scaleType = ImageView.ScaleType.CENTER_CROP
            shapeAppearanceModel = shapeAppearanceModel.toBuilder().setAllCornerSizes(RelativeCornerSize(.5f)).build()
            strokeColor = ColorStateList.valueOf(ui.stroke)
            strokeWidth = ui.px(1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        addView(ui.text(profileAddress, 14, ui.accentText, bold = true).apply {
            textDirection = View.TEXT_DIRECTION_LTR
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(12) })
        addView(ui.icon(R.drawable.ic_chevron_right), LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
        isFocusable = true
        isScreenReaderFocusable = true
        setOnClickListener { open(profileUrl, R.string.about_github_profile_name, R.string.about_no_browser_profile) }
    }

    private fun open(url: String, label: Int, fallback: Int) {
        try {
            host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            copy(url, label, fallback)
        }
    }

    private fun copy(url: String, label: Int, message: Int) {
        host.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(host.getString(label), url))
        Toast.makeText(host, message, Toast.LENGTH_SHORT).show()
    }
}
