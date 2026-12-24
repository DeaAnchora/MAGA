package io.maga.hyperos.assistant

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.MagaStyle.Tone
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

internal class AssistantShortcutPanel(private val host: Activity, private val ui: MagaStyle) {
    companion object {
        private val io = Executors.newSingleThreadExecutor()
        private val xiaoAiIo = Executors.newSingleThreadExecutor()
    }

    private val app = host.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var cfg = AssistantShortcutStore.read(app)
    private var systemStatus = AssistantShortcutStore.readSystemStatus(app)
    private var xiaoAiStatus: XiaoAiBackgroundStatus? = null
    private var resumed = false
    private var revision = 0
    private var syncing = false
    private var xiaoAiBusy = false
    private var xiaoAiPendingTarget: Boolean? = null

    private val content = ui.column(16)
    val view = ui.scroll(content)

    private val statusPill = ui.pill("检测中", Tone.NEUTRAL)
    private val hookNote = ui.note("等待系统框架回执")
    private val assistantPill = ui.pill("检测中", Tone.NEUTRAL)
    private val entriesNote = ui.note("")
    private val syncButton: Button
    private val xiaoAiStatusPill = ui.pill("检测中", Tone.NEUTRAL)
    private val xiaoAiSummaryNote = ui.note("正在检测超级小爱后台状态与默认助理护航...")
    private val recalibrateButton: Button

    private val powerToggle = toggle("长按电源键 0.5 秒唤起默认助理", cfg.powerLongPress) {
        change(cfg.copy(powerLongPress = it))
    }
    private val pillLongPressToggle = toggle("长按小白条唤起识屏", cfg.gesturePillLongPress) {
        change(cfg.copy(gesturePillLongPress = it))
    }
    private val pillDoubleTapToggle = toggle("双击小白条唤起默认助理", cfg.gesturePillDoubleTap) {
        change(cfg.copy(gesturePillDoubleTap = it))
    }
    private val restrictXiaoAiToggle = toggle("一键精简超级小爱后台", cfg.restrictXiaoAiBackground) {
        onRestrictXiaoAiChanged(it)
    }
    private val debugToggle = toggle("调试日志 · MAGA/AssistShortcut", cfg.debug) {
        change(cfg.copy(debug = it))
    }

    private val longPressButtons = mutableMapOf<ScreenTriggerAction, Button>()
    private val doubleTapButtons = mutableMapOf<ScreenTriggerAction, Button>()
    private val poll = Runnable { ping() }

    private fun row(parent: LinearLayout, gap: Int = 10) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        ui.stack(parent, this, gap)
    }

    private fun LinearLayout.cell(child: View) = addView(
        child,
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (childCount > 0) marginStart = ui.dp(6)
        },
    )

    private fun toggle(label: String, initial: Boolean, action: (Boolean) -> Unit) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        cell(ui.heading(label, 15))
        addView(HyperSwitch(ui, initial, label, action))
    }

    init {
        with(ui) {
            // Card 1: System framework heartbeat & default assistant status
            val statusCard = card(content, 0)
            row(statusCard, 0).apply {
                cell(heading("系统框架回执"))
                addView(statusPill)
            }
            stack(statusCard, hookNote, 8)
            row(statusCard, 12).apply {
                cell(heading("默认数字助理", 15))
                addView(assistantPill)
            }
            stack(
                statusCard,
                button("打开系统默认助理设置", accentSoft, accentText) { openAssistantSettings() },
                10,
            )
            stack(statusCard, entriesNote, 10)
            syncButton = button("一键同步系统入口开关", accentSoft, accentText) { syncEntries() }
            stack(statusCard, syncButton, 10)

            // Card 2: Trigger entries
            val triggersCard = card(content)
            stack(triggersCard, heading("触发入口设置"))
            stack(triggersCard, powerToggle, 12)
            stack(
                triggersCard,
                note("替换长按电源键 0.5 秒的小爱同学为默认助理（Gemini），不影响长按 3 秒关机与重启菜单。"),
                6,
            )

            stack(triggersCard, pillLongPressToggle, 14)
            stack(
                triggersCard,
                note("拦截长按小白条（及三键长按主页键）的超级小爱识屏，不干扰侧滑悬停记忆球。"),
                6,
            )
            val longPressRow = row(triggersCard, 8)
            for (action in listOf(ScreenTriggerAction.CIRCLE_TO_SEARCH, ScreenTriggerAction.GEMINI_OVERLAY)) {
                val btn = button(action.label) { change(cfg.copy(pillLongPressAction = action)) }
                longPressButtons[action] = btn
                longPressRow.cell(btn)
            }
            stack(
                triggersCard,
                note("「画圈搜索」通过 omni.entry_point 唤起 Google 画圈搜索并自动同步 LPNH/LPH 标志；「Gemini 浮层」打开 Gemini 屏幕上下文浮层。"),
                6,
            )

            stack(triggersCard, pillDoubleTapToggle, 14)
            stack(
                triggersCard,
                note("拦截双击小白条的小爱同学入口，改为唤起 Gemini 浮层或画圈搜索。"),
                6,
            )
            val doubleTapRow = row(triggersCard, 8)
            for (action in listOf(ScreenTriggerAction.GEMINI_OVERLAY, ScreenTriggerAction.CIRCLE_TO_SEARCH)) {
                val btn = button(action.label) { change(cfg.copy(pillDoubleTapAction = action)) }
                doubleTapButtons[action] = btn
                doubleTapRow.cell(btn)
            }

            // Card 3: XiaoAi background restriction & default assistant protection
            val backgroundCard = card(content)
            row(backgroundCard, 0).apply {
                cell(heading("后台省电与助理护航"))
                addView(xiaoAiStatusPill)
            }
            stack(backgroundCard, restrictXiaoAiToggle, 12)
            stack(backgroundCard, xiaoAiSummaryNote, 8)
            stack(
                backgroundCard,
                note("不卸载也不冻结小爱包，完整保留电源键与小白条触发；关闭开关将按开启前快照原样还原。"),
                6,
            )
            recalibrateButton = button("立即重新校准", accentSoft, accentText) {
                recalibrateXiaoAiBackground()
            }
            stack(backgroundCard, recalibrateButton, 10)

            // Card 4: Live test & debugging
            val testCard = card(content)
            stack(testCard, heading("实机测试与调试"))
            row(testCard, 10).apply {
                cell(button("测试 Gemini 浮层", accentSoft, accentText) { runTest(ScreenTriggerAction.GEMINI_OVERLAY) })
                cell(button("测试画圈搜索", accentSoft, accentText) { runTest(ScreenTriggerAction.CIRCLE_TO_SEARCH) })
            }
            stack(testCard, debugToggle, 12)

            stack(
                content,
                note("复用 android（系统框架）作用域，无需额外勾选 LSPosed。首次更新需重启系统框架生效，之后所有开关即时生效。"),
                12,
            )
        }
        render()
    }

    private fun render() {
        (powerToggle.getChildAt(1) as HyperSwitch).setChecked(cfg.powerLongPress)
        (pillLongPressToggle.getChildAt(1) as HyperSwitch).setChecked(cfg.gesturePillLongPress)
        (pillDoubleTapToggle.getChildAt(1) as HyperSwitch).setChecked(cfg.gesturePillDoubleTap)
        (restrictXiaoAiToggle.getChildAt(1) as HyperSwitch).apply {
            setChecked(xiaoAiPendingTarget ?: cfg.restrictXiaoAiBackground)
            isEnabled = !xiaoAiBusy
        }
        (debugToggle.getChildAt(1) as HyperSwitch).setChecked(cfg.debug)

        fun highlight(button: Button, active: Boolean) {
            if (button.tag == active) return
            button.tag = active
            button.isSelected = active
            button.background = ui.ripple(if (active) ui.accent else ui.inner, 14)
            button.setTextColor(if (active) ui.primaryButtonText else ui.primary)
        }
        longPressButtons.forEach { (action, button) -> highlight(button, action == cfg.pillLongPressAction) }
        doubleTapButtons.forEach { (action, button) -> highlight(button, action == cfg.pillDoubleTapAction) }

        val st = systemStatus
        when {
            st.isGoogleAssistant && st.voiceInteractionAligned ->
                ui.setPill(assistantPill, "Google / Gemini（已绑定）", Tone.OK)
            st.isGoogleAssistant ->
                ui.setPill(assistantPill, "语音服务被重置", Tone.WARN)
            else ->
                ui.setPill(assistantPill, "未设为 Google", Tone.WARN)
        }

        val lines = buildList {
            if (st.isGoogleAssistant) {
                add("语音交互服务：${if (st.voiceInteractionAligned) "已对齐" else "偏移（点击下方同步修复）"}")
            }
            add("电源键长按入口：${formatEntryState(st.powerEntryReady, st.longPressPowerKey)}")
            add("小白条长按入口：${formatEntryState(st.pillLongPressEntryReady, st.navLongPress)}")
            add("小白条双击入口：${formatEntryState(st.pillDoubleTapEntryReady, st.navDoubleClick)}")
            if (needsOmniSettings(cfg)) {
                val omni = if (st.omniFlagsReady) "已就绪" else "未就绪（LPNH/LPH 需同步）"
                add("画圈搜索系统标志：$omni")
            }
        }
        entriesNote.text = lines.joinToString("\n")
        syncButton.visibility = if (AssistantShortcutStore.hasSyncableGaps(st, cfg)) View.VISIBLE else View.GONE
        syncButton.isEnabled = !syncing
        renderXiaoAiBackground()
    }

    private fun renderXiaoAiBackground() {
        val st = xiaoAiStatus
        when {
            xiaoAiBusy -> ui.setPill(xiaoAiStatusPill, "执行中", Tone.ACCENT)
            st == null -> ui.setPill(xiaoAiStatusPill, "检测中", Tone.NEUTRAL)
            !st.hasRoot -> ui.setPill(xiaoAiStatusPill, "需 Root 权限", Tone.WARN)
            cfg.restrictXiaoAiBackground && st.needsRecalibration ->
                ui.setPill(xiaoAiStatusPill, "需重新校准", Tone.WARN)
            cfg.restrictXiaoAiBackground || st.xiaoAiFullyRestricted ->
                ui.setPill(xiaoAiStatusPill, "已精简省电", Tone.OK)
            else -> ui.setPill(xiaoAiStatusPill, "未限制", Tone.NEUTRAL)
        }

        xiaoAiSummaryNote.text = when {
            st == null -> "正在检测超级小爱后台状态与默认助理护航..."
            !st.hasRoot -> "未检测到 Root 权限，暂无法读取或精简超级小爱后台策略。"
            else -> {
                val proc = st.runningProcesses
                val procLine = if (proc.processCount == 0) {
                    "超级小爱常驻：0 个进程（0 MB）"
                } else {
                    "超级小爱常驻：${proc.processCount} 个进程（约 ${proc.totalRssMb} MB）"
                }
                val vtLabel = if (st.voiceTriggersDisabled) "已关闭" else "开启中"
                val bgLabel = if (st.voiceAssistRestricted) "已限制" else "未限制"
                val policyLine = "语音唤醒：$vtLabel · 小爱后台策略：$bgLabel"
                val assistantPkg = st.protectedAssistantPackage
                val guardLine = when {
                    assistantPkg == null -> "默认助理护航：当前未设为第三方助理"
                    !st.protectedAssistantInstalled -> "${formatAssistantLabel(assistantPkg)} 自启与白名单：未检测到已安装"
                    st.protectedAssistantGuarded -> "${formatAssistantLabel(assistantPkg)} 自启与白名单：已护航"
                    else -> "${formatAssistantLabel(assistantPkg)} 自启与白名单：未护航"
                }
                listOf(procLine, policyLine, guardLine).joinToString("\n")
            }
        }

        val showRecalibrate = cfg.restrictXiaoAiBackground && st?.needsRecalibration == true
        recalibrateButton.visibility = if (showRecalibrate) View.VISIBLE else View.GONE
        recalibrateButton.isEnabled = !xiaoAiBusy
    }

    private fun formatAssistantLabel(pkg: String): String =
        if (pkg == PKG_GOOGLE_SEARCH) "Google" else pkg

    private fun onRestrictXiaoAiChanged(enabled: Boolean) {
        if (xiaoAiBusy || enabled == cfg.restrictXiaoAiBackground) {
            render()
            return
        }
        xiaoAiBusy = true
        xiaoAiPendingTarget = enabled
        render()
        xiaoAiIo.execute {
            val result = if (enabled) {
                XiaoAiBackgroundController.applyRestriction(app)
            } else {
                XiaoAiBackgroundController.restoreFromSnapshot(app)
            }
            if (result.ok) {
                io.execute {
                    val next = AssistantShortcutStore.read(app).copy(restrictXiaoAiBackground = enabled)
                    val saved = runCatching { AssistantShortcutStore.write(app, next) }.getOrDefault(false)
                    val refreshedSystem = AssistantShortcutStore.readSystemStatus(app)
                    main.post {
                        xiaoAiBusy = false
                        xiaoAiPendingTarget = null
                        if (result.status != null) xiaoAiStatus = result.status
                        systemStatus = refreshedSystem
                        if (saved) {
                            revision++
                            cfg = next
                            Toast.makeText(app, result.message, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                app,
                                if (enabled) "后台精简已执行，但保存开关状态失败，请检查权限"
                                else "后台策略已恢复，但保存开关状态失败，请检查权限",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        render()
                        if (resumed) ping()
                    }
                }
            } else {
                main.post {
                    xiaoAiBusy = false
                    xiaoAiPendingTarget = null
                    if (result.status != null) xiaoAiStatus = result.status
                    render()
                    Toast.makeText(app, result.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun recalibrateXiaoAiBackground() {
        if (xiaoAiBusy) return
        xiaoAiBusy = true
        render()
        xiaoAiIo.execute {
            val result = XiaoAiBackgroundController.applyRestriction(app)
            main.post {
                xiaoAiBusy = false
                if (result.status != null) xiaoAiStatus = result.status
                render()
                val msg = if (result.ok) {
                    if (result.status?.protectedAssistantGuarded == true) {
                        "已重新校准超级小爱后台与默认助理护航"
                    } else {
                        "已重新校准超级小爱后台策略"
                    }
                } else {
                    result.message
                }
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshXiaoAiStatus() {
        xiaoAiIo.execute {
            val st = runCatching { XiaoAiBackgroundController.inspect(app) }.getOrNull()
            main.post {
                if (!resumed || xiaoAiBusy) return@post
                if (st != null) {
                    xiaoAiStatus = st
                    render()
                }
            }
        }
    }

    private fun formatEntryState(ready: Boolean, rawValue: String): String = when {
        ready -> "已就绪"
        rawValue.isBlank() || rawValue.equals("none", ignoreCase = true) -> "未开启"
        else -> "当前绑定为 $rawValue（不自动覆盖）"
    }

    private fun openAssistantSettings() {
        val opened = runCatching {
            host.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            true
        }.getOrElse {
            runCatching {
                host.startActivity(Intent(Settings.ACTION_SETTINGS))
                true
            }.getOrDefault(false)
        }
        if (!opened) {
            Toast.makeText(app, "无法打开系统默认助理设置", Toast.LENGTH_SHORT).show()
        }
    }

    private fun change(next: AssistantShortcutConfig) {
        if (next == cfg) return
        val id = ++revision
        cfg = next
        render()
        io.execute {
            val ok = runCatching { AssistantShortcutStore.write(app, next) }.getOrDefault(false)
            if (ok && next.anyEnabled()) {
                val status = AssistantShortcutStore.readSystemStatus(app)
                if (status.isGoogleAssistant && !status.voiceInteractionAligned) {
                    runCatching { AssistantShortcutStore.syncVoiceInteractionService(app) }
                }
                if (needsOmniSettings(next) && !status.omniFlagsReady) {
                    runCatching { AssistantShortcutStore.syncOmniFlags(app) }
                }
            }
            val refreshedStatus = AssistantShortcutStore.readSystemStatus(app)
            main.post {
                if (id != revision) return@post
                systemStatus = refreshedStatus
                if (!ok) {
                    cfg = AssistantShortcutStore.read(app)
                    Toast.makeText(app, "写入失败，请检查系统设置写入权限或 Root 授权", Toast.LENGTH_SHORT).show()
                }
                render()
                if (resumed) ping()
            }
        }
    }

    private fun syncEntries() {
        if (syncing) return
        syncing = true
        syncButton.isEnabled = false
        val currentCfg = cfg
        io.execute {
            val ok = runCatching { AssistantShortcutStore.syncSystemEntries(app, currentCfg) }.getOrDefault(false)
            val refreshedStatus = AssistantShortcutStore.readSystemStatus(app)
            main.post {
                syncing = false
                systemStatus = refreshedStatus
                render()
                Toast.makeText(
                    app,
                    if (ok) "已同步系统入口开关" else "同步失败，请检查系统写入权限或 Root 授权",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun runTest(action: ScreenTriggerAction) {
        AssistantShortcutStore.sendTest(app, action) { bundle ->
            val msg = when {
                bundle == null -> "未收到系统框架回执，请确认作用域已启用并重启系统框架"
                bundle.getBoolean("dispatched") ->
                    "已触发${action.label}（${bundle.getString("method").orEmpty()}）"
                else ->
                    "触发失败（${bundle.getString("method").orEmpty()}），请确认默认助理已设为 Google"
            }
            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
            if (resumed) ping()
        }
    }

    private fun ping() {
        main.removeCallbacks(poll)
        AssistantShortcutStore.ping(app) reply@{ b ->
            if (!resumed) return@reply
            ui.setPill(statusPill, if (b == null) "未连接" else "运行中", if (b == null) Tone.WARN else Tone.OK)
            hookNote.text = if (b == null) {
                "请确认 LSPosed 已勾选「系统框架（android）」并重启生效"
            } else {
                val powerState = if (b.getBoolean("powerHookReady")) "已就绪" else "未就绪"
                val serviceState = if (b.getBoolean("serviceHookReady")) "已就绪" else "未就绪"
                val repairs = b.getInt("visRepairCount", 0)
                val repairSuffix = if (repairs > 0) " · 自动防重置 ${repairs} 次" else ""
                val lastTrigger = b.getString("lastTrigger").orEmpty()
                val lastLine = if (lastTrigger.isEmpty()) {
                    "最近触发：暂无记录"
                } else {
                    val lastAction = b.getString("lastAction").orEmpty()
                    val lastMethod = b.getString("lastMethod").orEmpty()
                    val statusLabel = if (b.getBoolean("lastOk")) "成功" else "失败"
                    val lastAt = b.getLong("lastAt", 0L)
                    val timeText = if (lastAt > 0L) {
                        SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(lastAt))
                    } else {
                        ""
                    }
                    val target = if (lastAction.isNotEmpty()) "$lastTrigger → $lastAction" else lastTrigger
                    val suffix = listOf(statusLabel, lastMethod, timeText).filter { it.isNotEmpty() }.joinToString(" · ")
                    "最近触发：$target（$suffix）"
                }
                "电源键钩子：$powerState · 手势服务钩子：$serviceState$repairSuffix\n$lastLine"
            }
            main.removeCallbacks(poll)
            main.postDelayed(poll, 3000)
        }
    }

    fun resume() {
        resumed = true
        val id = revision
        io.execute {
            val currentCfg = AssistantShortcutStore.read(app)
            val currentStatus = AssistantShortcutStore.readSystemStatus(app)
            main.post {
                if (resumed && revision == id) {
                    cfg = currentCfg
                    systemStatus = currentStatus
                    render()
                }
            }
        }
        refreshXiaoAiStatus()
        ping()
    }

    fun pause() {
        resumed = false
        main.removeCallbacks(poll)
    }
}
