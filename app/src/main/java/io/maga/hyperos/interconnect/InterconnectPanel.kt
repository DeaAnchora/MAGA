package io.maga.hyperos.interconnect

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

internal class InterconnectPanel(private val host: Activity, private val ui: MagaStyle) {
    companion object {
        private val io = Executors.newSingleThreadExecutor()
    }

    private data class ServiceSpec(val pkg: String, val label: String, val hasNative: Boolean = false)

    private val services = listOf(
        ServiceSpec(PKG_MI_CONNECT, "mi_connect_service", hasNative = true),
        ServiceSpec(PKG_MILINK, "milink.service"),
        ServiceSpec(PKG_MIRROR, "xiaomi.mirror"),
        ServiceSpec(PKG_MISHARE, "mishare"),
        ServiceSpec(PKG_TRUST_SERVICE, "trustservice"),
    )

    private val app = host.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val realBuildRegion = InterconnectStore.readRealBuildRegion().ifEmpty { "unknown" }

    private var cfg = InterconnectStore.read(app)
    private var resumed = false
    private var destroyed = false
    private var revision = 0
    private var restarting = false
    private var pingGeneration = 0
    private val servicePings = LinkedHashMap<String, Bundle?>()

    private val content = ui.column(16)
    val view = ui.scroll(content)

    private val statusPill = ui.pill("检测中", Tone.NEUTRAL)
    private val regionNote = ui.note("")
    private val serviceStatusNote = ui.note("正在检测各互联与信任服务回执…", 13)
    private val interceptNote = ui.note("累计拦截：0 次", 13)

    private val regionUnlockSwitch: HyperSwitch
    private val mishareTapSwitch: HyperSwitch
    private val disableTrustSwitch: HyperSwitch
    private val debugSwitch: HyperSwitch
    private val modeButtons = LinkedHashMap<String, Button>()
    private val restartButton: Button

    private val poll = Runnable { pingAll() }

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

    private fun toggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): Pair<LinearLayout, HyperSwitch> {
        val sw = HyperSwitch(ui, initial, label, onChange)
        val container = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            cell(ui.heading(label, 15))
            addView(sw)
        }
        return container to sw
    }

    init {
        val (regionRow, regionSw) = toggleRow("跨区小米互联互通", cfg.regionUnlockEnabled) { checked ->
            changeConfig(cfg.copy(regionUnlockEnabled = checked))
        }
        regionUnlockSwitch = regionSw

        val (tapRow, tapSw) = toggleRow("放行小米互传碰一碰机型/区域限制", cfg.mishareTapUnlockEnabled) { checked ->
            changeConfig(cfg.copy(mishareTapUnlockEnabled = checked))
        }
        mishareTapSwitch = tapSw

        val (trustRow, trustSw) = toggleRow("禁用 MiTrustService 风险检测", cfg.disableTrustRiskEnabled) { checked ->
            changeConfig(cfg.copy(disableTrustRiskEnabled = checked))
        }
        disableTrustSwitch = trustSw

        val (debugRow, debugSw) = toggleRow("调试日志 · MAGA/Interconnect", cfg.debug) { checked ->
            changeConfig(cfg.copy(debug = checked))
        }
        debugSwitch = debugSw

        restartButton = ui.button("重启互联与信任服务使配置立即生效", ui.accentSoft, ui.accentText) {
            restartServices()
        }

        with(ui) {
            // Card 1: Live service status & region telemetry
            val statusCard = card(content, 0)
            row(statusCard, 0).apply {
                cell(heading("服务实时状态"))
                addView(statusPill)
            }
            stack(statusCard, regionNote, 8)
            stack(statusCard, serviceStatusNote, 8)
            stack(statusCard, interceptNote, 8)

            // Card 2: Cross-region Interconnectivity & MiShare
            val regionCard = card(content)
            stack(regionCard, heading("跨区互联与小米互传"))
            stack(regionCard, regionRow, 12)
            stack(
                regionCard,
                note("仅伪装 ro.miui.build.region 与原生 libmicontinuity GetBuildRegion()，保持 ro.miui.region 与 GetDeviceRegion() 原样以避免断连与 ANR。", 13),
                4,
            )

            stack(regionCard, heading("目标伪装区域", 14), 12)
            val modeRow = row(regionCard, 8)
            val modeOptions = listOf(
                InterconnectConfig.MODE_AUTO to "自动翻转",
                InterconnectConfig.MODE_CN to "伪装国行 (cn)",
                InterconnectConfig.MODE_GLOBAL to "伪装国际 (global)",
            )
            for ((mode, label) in modeOptions) {
                val btn = button(label, size = 12, side = 4) {
                    changeConfig(cfg.copy(regionTargetMode = mode))
                }
                modeButtons[mode] = btn
                modeRow.cell(btn)
            }

            stack(regionCard, tapRow, 14)
            stack(
                regionCard,
                note("动态扫描小米互传 DEX，绕过国际版碰一碰机型白名单与地区限制（需同时开启跨区小米互联互通）。", 13),
                4,
            )

            // Card 3: Disable MiTrustService Risk Detection (independent)
            val trustCard = card(content)
            stack(trustCard, heading("互联安全风险解除"))
            stack(trustCard, trustRow, 12)
            stack(
                trustCard,
                note(
                    "解除解锁/Root 后互联投屏、妙享桌面拦截，国行与国际版均可独立开启。" +
                        "通过 MiTrustService 双层拦截与客户端兜底将风险状态修正为正常（4），不触碰认证与生物识别接口。",
                    13,
                ),
                4,
            )

            // Card 4: Restart, debug & scope guidance
            val opsCard = card(content)
            stack(opsCard, heading("生效与调试"))
            stack(opsCard, restartButton, 12)
            stack(opsCard, debugRow, 12)
            stack(
                opsCard,
                note(
                    "LSPosed 作用域说明：\n" +
                        "• 跨区互联：勾选 com.xiaomi.mi_connect_service、com.milink.service、com.xiaomi.mirror、com.miui.mishare.connectivity\n" +
                        "• 禁用风险检测：勾选 com.xiaomi.trustservice（建议同时勾选 com.xiaomi.mirror 与 com.milink.service 获得双端兜底）\n" +
                        "勾选或修改开关后，点击上方按钮重启服务即可生效。",
                    13,
                ),
                8,
            )
        }

        renderControls()
        renderServiceTelemetry()
    }

    private fun renderControls() {
        regionUnlockSwitch.setChecked(cfg.regionUnlockEnabled)
        mishareTapSwitch.setChecked(cfg.mishareTapUnlockEnabled)
        disableTrustSwitch.setChecked(cfg.disableTrustRiskEnabled)
        debugSwitch.setChecked(cfg.debug)

        val currentMode = InterconnectConfig.normalizeRegionMode(cfg.regionTargetMode)
        modeButtons.forEach { (mode, btn) ->
            val active = mode == currentMode
            if (btn.tag != active) {
                btn.tag = active
                btn.isSelected = active
                btn.background = ui.ripple(if (active) ui.accent else ui.inner, 14)
                btn.setTextColor(if (active) ui.primaryButtonText else ui.primary)
            }
        }

        val effectiveTarget = InterconnectPolicy.resolveTargetRegion(realBuildRegion, currentMode)
        regionNote.text = if (cfg.regionUnlockEnabled) {
            "本机区域：$realBuildRegion · 生效目标：$effectiveTarget（${cfg.modeLabel()}）"
        } else {
            "本机区域：$realBuildRegion · 跨区伪装未启用（开启后目标：$effectiveTarget）"
        }

        restartButton.isEnabled = !restarting
        restartButton.text = if (restarting) {
            "正在重启互联与信任服务…"
        } else {
            "重启互联与信任服务使配置立即生效"
        }
    }

    private fun renderServiceTelemetry() {
        var connected = 0
        var totalIntercepts = 0
        var latestChannel = ""
        var latestAt = 0L

        val lines = ArrayList<String>(services.size)
        for (spec in services) {
            val b = servicePings[spec.pkg]
            if (b == null) {
                lines += "• ${spec.label}：未连接 / 未运行"
            } else {
                connected++
                val count = b.getInt("interceptCount", 0)
                totalIntercepts += count
                val ts = b.getLong("lastAt", 0L)
                val ch = b.getString("lastChannel").orEmpty()
                if (ts >= latestAt && ch.isNotEmpty()) {
                    latestAt = ts
                    latestChannel = ch
                }
                val procCount = b.getInt("processCount", 1)
                val extra = when {
                    spec.pkg == PKG_MI_CONNECT || spec.hasNative -> {
                        val nativePatched = b.getBoolean("nativePatched", false)
                        val nativeStat = b.getString("nativeStatus").orEmpty()
                        val nativeLabel = when {
                            !cfg.regionUnlockEnabled -> if (nativePatched) "已恢复原区域" else "跨区未启"
                            nativePatched -> "原生已补丁"
                            nativeStat.startsWith("unloaded") -> "待加载 libmicontinuity"
                            nativeStat.isNotEmpty() -> nativeStat
                            else -> "就绪"
                        }
                        "已连接（${procCount} 进程 · $nativeLabel）"
                    }
                    spec.pkg == PKG_TRUST_SERVICE -> {
                        val l1 = b.getBoolean("trustOnTransactReady", false)
                        val l2 = b.getBoolean("trustDirectBackstopReady", false)
                        val layers = listOfNotNull(
                            if (l1) "IPC" else null,
                            if (l2) "直调" else null,
                        ).joinToString("+").ifEmpty { "就绪" }
                        "已连接（$layers）"
                    }
                    else -> {
                        val dexHooks = b.getInt("dexHookCount", 0)
                        if (dexHooks > 0) "已连接（DEX $dexHooks 项）" else "已连接"
                    }
                }
                lines += "• ${spec.label}：$extra"
            }
        }

        when {
            connected == services.size -> ui.setPill(statusPill, "全部运行中 ($connected/${services.size})", Tone.OK)
            connected > 0 -> ui.setPill(statusPill, "已连接 $connected/${services.size}", Tone.ACCENT)
            else -> ui.setPill(statusPill, "未连接", Tone.WARN)
        }

        serviceStatusNote.text = lines.joinToString("\n")
        interceptNote.text = if (latestChannel.isEmpty()) {
            "累计拦截：$totalIntercepts 次 · 暂无拦截记录"
        } else {
            val timeText = if (latestAt > 0L) {
                SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(latestAt))
            } else {
                ""
            }
            val detail = listOf(latestChannel, timeText).filter { it.isNotEmpty() }.joinToString(" · ")
            "累计拦截：$totalIntercepts 次\n最近拦截：$detail"
        }
    }

    private fun changeConfig(nextRaw: InterconnectConfig) {
        val next = nextRaw.normalized()
        if (next == cfg) return
        val id = ++revision
        cfg = next
        renderControls()
        io.execute {
            val ok = runCatching { InterconnectStore.write(app, next) }.getOrDefault(false)
            main.post {
                if (destroyed || host.isDestroyed || id != revision) return@post
                if (!ok) {
                    cfg = InterconnectStore.read(app)
                    renderControls()
                    Toast.makeText(app, "写入失败，请检查系统设置写入权限或 Root 授权", Toast.LENGTH_SHORT).show()
                }
                if (resumed) pingAll()
            }
        }
    }

    private fun restartServices() {
        if (restarting) return
        restarting = true
        renderControls()
        io.execute {
            val stopped = InterconnectStore.forceStopInterconnectServices()
            main.post {
                restarting = false
                if (destroyed || host.isDestroyed) return@post
                renderControls()
                val msg = if (stopped > 0) {
                    "已重启 $stopped/${INTERCONNECT_SCOPE_PACKAGES.size} 个服务，配置将在服务拉起后立即生效"
                } else {
                    "重启失败，请检查 Root 授权"
                }
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                if (resumed) {
                    main.removeCallbacks(poll)
                    main.postDelayed(poll, 1200L)
                }
            }
        }
    }

    private fun pingAll() {
        main.removeCallbacks(poll)
        val gen = ++pingGeneration
        var pending = services.size
        for (spec in services) {
            InterconnectStore.pingPackage(app, spec.pkg) reply@{ bundle ->
                if (!resumed || destroyed || host.isDestroyed || gen != pingGeneration) return@reply
                servicePings[spec.pkg] = bundle
                pending--
                if (pending <= 0) {
                    renderServiceTelemetry()
                    main.removeCallbacks(poll)
                    main.postDelayed(poll, 3000L)
                }
            }
        }
    }

    fun resume() {
        resumed = true
        val id = revision
        io.execute {
            val fresh = InterconnectStore.read(app)
            main.post {
                if (destroyed || host.isDestroyed || !resumed || revision != id) return@post
                cfg = fresh
                renderControls()
            }
        }
        pingAll()
    }

    fun pause() {
        resumed = false
        main.removeCallbacks(poll)
    }

    fun destroy() {
        destroyed = true
        resumed = false
        main.removeCallbacks(poll)
    }
}
