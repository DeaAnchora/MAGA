package io.maga.hyperos.ui

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.SoftwareKeyboardControllerCompat
import androidx.core.widget.doAfterTextChanged
import io.maga.hyperos.R
import io.maga.hyperos.core.ConfigStore
import io.maga.hyperos.notif.NotifPriorityStore
import io.maga.hyperos.notif.SecurePrefs
import io.maga.hyperos.pageblur.PageBlurStore
import io.maga.hyperos.scan.BatchScanState
import io.maga.hyperos.ui.MagaStyle.Tone

internal class ModulesPage(
    private val ui: MagaStyle,
    private val environment: ToolboxEnvironment,
    initialQuery: String,
    private val openFeature: (FeatureDescriptor) -> Unit,
) {
    private val context = ui.context
    private val content = ui.column(16).apply {
        isFocusableInTouchMode = true
        descendantFocusability = LinearLayout.FOCUS_BEFORE_DESCENDANTS
    }
    val view = ui.scroll(content)
    private val hookPill = ui.pill("", Tone.NEUTRAL)
    private val permissionPill = ui.pill("", Tone.NEUTRAL)
    private val activePill = ui.pill("", Tone.ACCENT)
    private val grant = ui.button("一键 Root 授权", ui.accentSoft, ui.accentText, click = environment::grant)
    private val catalog = ui.column()
    private val rows = mutableMapOf<String, Card>()
    private var snapshot: Snapshot? = null
    var query = initialQuery
        private set

    init {
        ui.stack(content, ui.heading("MAGA", 34), 4)
        ui.stack(content, ui.note("Make Android Great Again"), 4)
        with(ui.card(content, 16)) {
            ui.stack(this, ui.heading("全局状态"))
            ui.stack(this, hookPill, 10, -2)
            ui.stack(this, permissionPill, 6, -2)
            ui.stack(this, activePill, 6, -2)
            ui.stack(this, grant, 8)
        }
        ui.stack(content, searchField(), 12)
        ui.stack(content, catalog)
        renderCatalog()
        refresh()
    }

    private fun searchField() = AppCompatEditText(context).apply {
        hint = "搜索模块、功能或作用域"
        contentDescription = hint
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        isSingleLine = true
        textSize = 15f
        setTextColor(ui.primary)
        setHintTextColor(ui.secondary)
        minimumHeight = ui.dp(52)
        background = ui.shape(ui.card, 26, ui.stroke)
        backgroundTintList = null
        setPaddingRelative(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
        setText(query)
        doAfterTextChanged {
            query = it?.toString().orEmpty()
            renderCatalog()
        }
        setOnEditorActionListener { field, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                SoftwareKeyboardControllerCompat(field).hide()
                field.clearFocus()
                true
            }
        }
    }

    private fun renderCatalog() {
        catalog.removeAllViews()
        rows.clear()
        val sections = FeatureRegistry.filterAndGroup(FeatureRegistry.features, query)
        if (sections.isEmpty()) {
            ui.stack(ui.card(catalog), ui.note("未找到匹配的模块。试试功能名称或作用域。"))
            return
        }
        sections.forEach { section ->
            ui.stack(catalog, ui.heading(section.category.title, 16), 18)
            section.features.forEach { feature ->
                val row = buildFeatureCard(feature)
                rows[feature.id] = row
                ui.stack(catalog, row.view, 8)
            }
        }
        snapshot?.let(::bindCards)
    }

    private fun buildFeatureCard(feature: FeatureDescriptor): Card {
        val summary = ui.note(feature.subtitle, 13)
        val pill = ui.pill("", Tone.NEUTRAL)
        val row = object : LinearLayout(context) {
            override fun getAccessibilityClassName() = Button::class.java.name
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(ui.dp(12), ui.dp(12), ui.dp(10), ui.dp(12))
            background = ui.ripple(ui.card, 20, ui.stroke)
            addView(ui.icon(feature.iconRes, ui.accentText).apply {
                background = ui.shape(ui.accentSoft, 14)
            }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
            addView(ui.column().apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                ui.stack(this, ui.text(feature.title, 17, bold = true))
                ui.stack(this, summary, 5)
                ui.stack(this, pill, 7, -2)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(12); marginEnd = ui.dp(8) })
            addView(ui.icon(R.drawable.ic_chevron_right), LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
            isFocusable = true
            setOnClickListener { openFeature(feature) }
        }
        return Card(feature, row, summary, pill)
    }

    fun refresh() {
        val next = readSnapshot()
        if (next == snapshot) return
        snapshot = next
        ui.setPill(hookPill, if (next.hooked) "LSPosed 自检：已注入" else "LSPosed 自检：未注入（可选）", if (next.hooked) Tone.OK else Tone.WARN)
        ui.setPill(permissionPill, if (next.allowed) "WRITE_SECURE_SETTINGS：已授权" else "WRITE_SECURE_SETTINGS：未授权", if (next.allowed) Tone.OK else Tone.WARN)
        ui.setPill(activePill, "已开启模块 ${next.modules.values.count { it?.status?.active == true }} / ${FeatureRegistry.features.size}", Tone.ACCENT)
        grant.visibility = if (next.allowed) View.GONE else View.VISIBLE
        grant.isEnabled = !next.granting
        bindCards(next)
    }

    private fun bindCards(state: Snapshot) = rows.forEach { (id, row) ->
        val live = state.modules[id]
        val status = live?.status ?: Status.UNKNOWN
        val summary = live?.summary ?: row.feature.subtitle
        row.summary.text = summary
        ui.setPill(row.pill, status.label, status.tone)
        row.view.contentDescription = "${row.feature.title}，${status.label}，$summary"
    }

    private fun readSnapshot(): Snapshot {
        val wallpaper = runCatching { PageBlurStore.read(context) }.getOrNull()
        val bar = runCatching { ConfigStore.read(context).model }.getOrNull()
        val priority = runCatching {
            val pinsEnabled = SecurePrefs.on(context, NotifPriorityStore.PIN)
            val tiersEnabled = SecurePrefs.on(context, NotifPriorityStore.IMPORTANCE)
            val count = runCatching { SecurePrefs.pins(context).size }.getOrNull()
            val pins = count?.let { "置顶 $it 个应用" } ?: "置顶列表无法读取"
            Live(when {
                pinsEnabled && tiersEnabled -> Status.ON
                pinsEnabled || tiersEnabled -> Status.PARTIAL
                else -> Status.OFF
            }, "$pins · 四档重要程度${if (tiersEnabled) "已开启" else "未开启"}")
        }.getOrNull()
        val scan = BatchScanState.current()
        return Snapshot(environment.selfHooked, environment.hasWritePermission, environment.granting, mapOf(
            FeatureRegistry.WALLPAPER_BLUR to wallpaper?.let {
                Live(if (it.enabled) Status.ON else Status.OFF,
                    "${it.configuredPages} 页 · ${it.pageBlurStates.count { state -> state == '1' }} 页模糊 · 最大半径 ${it.maxRadius}")
            },
            FeatureRegistry.DUAL_WALLPAPER to runCatching {
                val dual = io.maga.hyperos.dualwallpaper.DualWallpaperStore.read(context)
                val count = listOf(dual.portraitVersion,dual.landscapeVersion).count { it.isNotEmpty() }
                Live(if (dual.enabled) Status.ON else Status.OFF, "已自定义 $count / 2 · ${dual.style.label}")
            }.getOrNull(),
            FeatureRegistry.LOCKSCREEN_CLOCK to runCatching {
                val clock = io.maga.hyperos.lockclock.LockscreenClockStore.read(context)
                Live(if (clock.enabled) Status.ON else Status.OFF, clock.summaryText())
            }.getOrNull(),
            FeatureRegistry.TOOLBOX_THEME to runCatching {
                val theme = io.maga.hyperos.toolbox.ToolboxThemeStore.read(context)
                Live(if (theme.mode() == 0) Status.OFF else Status.ON, theme.label())
            }.getOrNull(),
            FeatureRegistry.TABLET_HOME to bar?.let {
                val count = listOf(it.tabletHomeBigSingleIcon, it.tabletHomeFolderFreeResize).count { on -> on }
                Live(when (count) { 2 -> Status.ON; 1 -> Status.PARTIAL; else -> Status.OFF }, "已配置 $count / 2 项 · 需 HYOS 模块")
            },
            FeatureRegistry.HYPER_BAR to bar?.let {
                Live(if (it.enabled) Status.ON else Status.OFF, if (scan.running) "扫描进行中 · ${scan.completed}/${scan.total}"
                    else "手动 ${it.manualModes.size} 项 · 自动扫描 ${it.autoCache.size} 项")
            },
            FeatureRegistry.ASSISTANT_SHORTCUT to runCatching {
                val assist = io.maga.hyperos.assistant.AssistantShortcutStore.read(context)
                Live(if (assist.anyFeatureEnabled()) Status.ON else Status.OFF, assist.summaryText())
            }.getOrNull(),
            FeatureRegistry.NOTIF_PRIORITY to priority,
            FeatureRegistry.STATUSBAR_CLUSTER to runCatching {
                val cluster = io.maga.hyperos.statusbar.StatusBarClusterStore.read(context)
                Live(if (cluster.enabled) Status.ON else Status.OFF, "${cluster.style.label} · ${cluster.scalePercent}%")
            }.getOrNull(),
            FeatureRegistry.A11Y_HIDE to runCatching {
                val hide = io.maga.hyperos.a11yhide.AccessibilityHideStore.read(context)
                val status = when {
                    hide.isActive() -> Status.ON
                    hide.enabled -> Status.PARTIAL
                    else -> Status.OFF
                }
                Live(status, hide.summaryText())
            }.getOrNull(),
            FeatureRegistry.VPN_HIDE to runCatching {
                val vpn = io.maga.hyperos.vpnhide.VpnHideStore.read(context)
                val status = when {
                    vpn.isActive() -> Status.ON
                    vpn.enabled -> Status.PARTIAL
                    else -> Status.OFF
                }
                Live(status, vpn.summaryText())
            }.getOrNull(),
            FeatureRegistry.INTERCONNECT to runCatching {
                val ic = io.maga.hyperos.interconnect.InterconnectStore.read(context)
                Live(if (ic.anyEnabled()) Status.ON else Status.OFF, ic.summaryText())
            }.getOrNull(),
        ))
    }

    private class Card(val feature: FeatureDescriptor, val view: View, val summary: TextView, val pill: TextView)
    private data class Snapshot(val hooked: Boolean, val allowed: Boolean, val granting: Boolean, val modules: Map<String, Live?>)
    private data class Live(val status: Status, val summary: String)
    private enum class Status(val label: String, val tone: Tone, val active: Boolean = false) {
        ON("已启用", Tone.OK, true), OFF("未开启", Tone.NEUTRAL),
        PARTIAL("部分开启", Tone.WARN, true), UNKNOWN("状态未知", Tone.WARN),
    }
}
