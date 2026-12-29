package io.maga.hyperos.a11yhide

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.maga.hyperos.R
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.MagaStyle.Tone
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

internal class AccessibilityHidePanel(private val host: Activity, private val ui: MagaStyle) {
    companion object {
        private val io = Executors.newSingleThreadExecutor()
    }

    private data class AppEntry(
        val pkg: String,
        val label: String,
        val info: ApplicationInfo?,
        val system: Boolean,
        val installed: Boolean,
    )

    private val app = host.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val packageReader = Executors.newSingleThreadExecutor()
    private val iconLoader = Executors.newFixedThreadPool(2)
    private val iconCache = LruCache<String, Drawable>(160)
    private val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)

    private var cfg = AccessibilityHideStore.read(app)
    private var resumed = false
    private var destroyed = false
    private var revision = 0
    private var forceStopping = false

    private var appsRequested = false
    private var loadingApps = true
    private var loadFailed = false
    private var installedApps: List<AppEntry> = emptyList()
    private var shownApps: List<AppEntry> = emptyList()

    private var query = ""
    private var onlyChecked = false
    private var showSystem = false

    private val statusPill = ui.pill("检测中", Tone.NEUTRAL)
    private val hookNote = ui.note("等待系统框架回执")
    private val countText = ui.note("正在读取应用列表…", 13)
    private val forceStopButton: Button

    private val enabledSwitch: HyperSwitch
    private val hideInstalledSwitch: HyperSwitch
    private val debugSwitch: HyperSwitch

    private val header: LinearLayout
    private val adapter = AppAdapter()
    val view: RecyclerView = RecyclerView(host).apply {
        layoutManager = LinearLayoutManager(host)
        clipToPadding = false
        setPadding(0, 0, 0, ui.dp(16))
        itemAnimator = null
    }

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

    private fun toggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): Pair<LinearLayout, HyperSwitch> {
        val sw = HyperSwitch(ui, initial, label, onChange)
        val container = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            cell(ui.heading(label, 15))
            addView(sw)
        }
        return container to sw
    }

    private fun chip(label: String): Chip = Chip(host).apply {
        id = View.generateViewId()
        text = label
        isCheckable = true
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        chipBackgroundColor = ColorStateList(states, intArrayOf(ui.accentSoft, ui.inner))
        setTextColor(ColorStateList(states, intArrayOf(ui.accentText, ui.secondary)))
        chipStrokeColor = ColorStateList.valueOf(ui.stroke)
        chipStrokeWidth = ui.dp(1).toFloat()
    }

    init {
        val (enabledRow, enabledSw) = toggleRow("启用无障碍状态隐匿", cfg.enabled) { checked ->
            changeConfig(cfg.copy(enabled = checked), resort = false)
        }
        enabledSwitch = enabledSw

        val (hideInstalledRow, hideInstalledSw) = toggleRow("同时隐藏已安装第三方无障碍服务", cfg.hideInstalledThirdParty) { checked ->
            changeConfig(cfg.copy(hideInstalledThirdParty = checked), resort = false)
        }
        hideInstalledSwitch = hideInstalledSw

        val (debugRow, debugSw) = toggleRow("调试日志 · MAGA/A11yHide", cfg.debug) { checked ->
            changeConfig(cfg.copy(debug = checked), resort = false)
        }
        debugSwitch = debugSw

        forceStopButton = ui.button("强停已勾选应用使其立即生效", ui.accentSoft, ui.accentText) {
            forceStopSelected()
        }

        header = ui.column(16).apply {
            setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(10))
            layoutParams = RecyclerView.LayoutParams(-1, -2)

            // Card 1: System framework receipt & telemetry
            val statusCard = ui.card(this, 0)
            row(statusCard, 0).apply {
                cell(ui.heading("系统框架回执"))
                addView(statusPill)
            }
            ui.stack(statusCard, hookNote, 8)

            // Card 2: Switches, policy & force-stop action
            val policyCard = ui.card(this)
            ui.stack(policyCard, ui.heading("隐匿开关与策略"))
            ui.stack(policyCard, enabledRow, 12)
            ui.stack(policyCard, hideInstalledRow, 12)
            ui.stack(
                policyCard,
                ui.note("防止部分银行应用扫描已安装的 GKD、自动点击器等无障碍包，系统自带无障碍服务保持可见。", 13),
                4,
            )
            ui.stack(policyCard, debugRow, 12)
            ui.stack(policyCard, forceStopButton, 12)
            ui.stack(
                policyCard,
                ui.note(
                    "纯系统框架（android）零注入模式：无需在 LSPosed 勾选银行等目标应用，避免注入检测；" +
                        "同时覆盖标准无障碍服务与 UiAutomation（如 GKD Root/Shizuku 模式），其他应用正常使用不受影响。",
                    13,
                ),
                10,
            )

            // Section 3: App picker controls
            ui.stack(this, ui.heading("选择要屏蔽的应用", 20), 20)

            val searchBox = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
                hint = "搜索应用名称或包名"
                endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
                val r = ui.dp(18).toFloat()
                setBoxCornerRadii(r, r, r, r)
                boxStrokeColor = ui.accent
                boxBackgroundColor = ui.card
                defaultHintTextColor = ColorStateList.valueOf(ui.secondary)
            }
            val searchInput = TextInputEditText(searchBox.context).apply {
                isSingleLine = true
                setTextColor(ui.primary)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        query = s?.toString().orEmpty().trim().lowercase(Locale.ROOT)
                        filterApps(rebindRows = false)
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                })
            }
            searchBox.addView(searchInput, LinearLayout.LayoutParams(-1, -2))
            ui.stack(this, searchBox, 8)

            val chips = ChipGroup(host).apply {
                isSingleSelection = true
                isSelectionRequired = true
            }
            val chipAll = chip("全部")
            val chipSelected = chip("已勾选")
            chips.addView(chipAll)
            chips.addView(chipSelected)
            chips.check(chipAll.id)
            chips.setOnCheckedStateChangeListener { _, checkedIds ->
                if (checkedIds.isNotEmpty()) {
                    onlyChecked = checkedIds[0] == chipSelected.id
                    filterApps(rebindRows = false)
                }
            }
            ui.stack(this, chips, 6)

            val filterRow = LinearLayout(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                val systemChip = chip("显示系统应用").apply {
                    setOnCheckedChangeListener { _, checked ->
                        showSystem = checked
                        filterApps(rebindRows = false)
                    }
                }
                addView(systemChip, LinearLayout.LayoutParams(-2, -2))
                countText.gravity = Gravity.END
                addView(
                    countText,
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(12) },
                )
            }
            ui.stack(this, filterRow, 2)
        }

        view.adapter = adapter
        renderControls()
    }

    private fun renderControls() {
        enabledSwitch.setChecked(cfg.enabled)
        hideInstalledSwitch.setChecked(cfg.hideInstalledThirdParty)
        debugSwitch.setChecked(cfg.debug)
        val selectedCount = cfg.packages.size
        forceStopButton.visibility = if (selectedCount > 0) View.VISIBLE else View.GONE
        forceStopButton.isEnabled = !forceStopping && selectedCount > 0
        forceStopButton.text = if (forceStopping) {
            "正在强停已勾选应用…"
        } else {
            "强停已勾选应用使其立即生效（$selectedCount 个）"
        }
        updateCountText()
    }

    private fun updateCountText() {
        val selectedCount = cfg.packages.size
        countText.text = when {
            loadingApps -> "正在读取应用列表…"
            loadFailed -> "无法读取应用列表"
            shownApps.isEmpty() -> if (onlyChecked && selectedCount == 0) "尚未勾选任何应用" else "没有符合条件的应用"
            else -> "共 ${shownApps.size} 个 · 已选 $selectedCount 个"
        }
    }

    private fun loadAppsIfNeeded() {
        if (appsRequested) return
        appsRequested = true
        packageReader.execute {
            val pm = app.packageManager
            val rawApps = runCatching { pm.getInstalledApplications(0) }.getOrNull()
            if (rawApps == null) {
                main.post {
                    if (destroyed || host.isDestroyed) return@post
                    loadingApps = false
                    loadFailed = true
                    filterApps(rebindRows = false)
                }
                return@execute
            }

            val entries = ArrayList<AppEntry>(rawApps.size)
            for (info in rawApps) {
                if (Thread.currentThread().isInterrupted) return@execute
                val pkg = info.packageName ?: continue
                if (!AccessibilityHideConfig.isAllowedPackage(pkg)) continue
                val label = runCatching { pm.getApplicationLabel(info).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: pkg
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                entries.add(AppEntry(pkg = pkg, label = label, info = info, system = isSystem, installed = true))
            }
            entries.sortWith { a, b ->
                val cmp = collator.compare(a.label, b.label)
                if (cmp != 0) cmp else a.pkg.compareTo(b.pkg)
            }

            main.post {
                if (destroyed || host.isDestroyed) return@post
                installedApps = entries
                loadingApps = false
                loadFailed = false
                filterApps(rebindRows = true)
            }
        }
    }

    private fun filterApps(rebindRows: Boolean) {
        val selected = cfg.packages
        val installedByPkg = HashSet<String>(installedApps.size)
        val filtered = ArrayList<AppEntry>()

        for (entry in installedApps) {
            installedByPkg.add(entry.pkg)
            val checked = entry.pkg in selected
            if (!showSystem && entry.system && !checked) continue
            if (onlyChecked && !checked) continue
            if (query.isNotEmpty() &&
                !entry.label.lowercase(Locale.ROOT).contains(query) &&
                !entry.pkg.lowercase(Locale.ROOT).contains(query)
            ) {
                continue
            }
            filtered.add(entry)
        }

        // Preserve visibility of selected packages that may not currently be installed (e.g. restored backup).
        if (!loadingApps && !loadFailed) {
            for (pkg in selected) {
                if (pkg in installedByPkg) continue
                if (query.isNotEmpty() && !pkg.lowercase(Locale.ROOT).contains(query)) continue
                filtered.add(AppEntry(pkg = pkg, label = "$pkg（未安装）", info = null, system = false, installed = false))
            }
        }

        // Checked apps first, then Collator order by label, then package name.
        filtered.sortWith { a, b ->
            val aChecked = a.pkg in selected
            val bChecked = b.pkg in selected
            if (aChecked != bChecked) {
                if (aChecked) -1 else 1
            } else {
                val cmp = collator.compare(a.label, b.label)
                if (cmp != 0) cmp else a.pkg.compareTo(b.pkg)
            }
        }

        val previous = shownApps
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = previous.size + 1
            override fun getNewListSize(): Int = filtered.size + 1
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                if (oldPos == 0 || newPos == 0) return oldPos == newPos
                return previous[oldPos - 1].pkg == filtered[newPos - 1].pkg
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                if (oldPos == 0) return true
                return !rebindRows && previous[oldPos - 1] == filtered[newPos - 1]
            }
        }, true)

        shownApps = filtered
        diff.dispatchUpdatesTo(adapter)
        updateCountText()
    }

    private fun onToggleApp(entry: AppEntry, checked: Boolean) {
        val next = cfg.withPackage(entry.pkg, checked)
        if (next == cfg) return
        // When filtering to "已勾选", unchecking removes the item immediately;
        // in "全部" keep row position stable while tapping multiple apps.
        changeConfig(next, resort = onlyChecked && !checked)
    }

    private fun changeConfig(nextRaw: AccessibilityHideConfig, resort: Boolean) {
        val next = nextRaw.normalized()
        if (next == cfg) return
        val id = ++revision
        cfg = next
        renderControls()
        if (resort) {
            filterApps(rebindRows = true)
        }
        io.execute {
            val ok = runCatching { AccessibilityHideStore.write(app, next) }.getOrDefault(false)
            main.post {
                if (destroyed || host.isDestroyed || id != revision) return@post
                if (!ok) {
                    cfg = AccessibilityHideStore.read(app)
                    renderControls()
                    filterApps(rebindRows = true)
                    Toast.makeText(app, "写入失败，请检查系统设置写入权限或 Root 授权", Toast.LENGTH_SHORT).show()
                }
                if (resumed) ping()
            }
        }
    }

    private fun forceStopSelected() {
        val targets = cfg.packages
        if (forceStopping || targets.isEmpty()) return
        forceStopping = true
        renderControls()
        io.execute {
            val stopped = AccessibilityHideStore.forceStopPackages(targets)
            main.post {
                forceStopping = false
                if (destroyed || host.isDestroyed) return@post
                renderControls()
                val msg = if (stopped > 0) {
                    "已强停 $stopped 个应用，重新打开即生效"
                } else {
                    "强停失败，请检查 Root 授权"
                }
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun ping() {
        main.removeCallbacks(poll)
        AccessibilityHideStore.ping(app) reply@{ b ->
            if (!resumed || destroyed || host.isDestroyed) return@reply
            if (b == null) {
                ui.setPill(statusPill, "未连接", Tone.WARN)
                hookNote.text = "未收到系统框架回执，请确认 LSPosed 已勾选「系统框架（android）」并重启生效"
            } else {
                val amsReady = b.getBoolean("amsReady", false)
                val awmReady = b.getBoolean("awmReady", false)
                val settingsReady = b.getBoolean("settingsReady", false)
                val pmReady = b.getBoolean("pmReady", false)
                val allReady = amsReady && awmReady && settingsReady && pmReady
                ui.setPill(statusPill, if (allReady) "运行中" else "部分就绪", if (allReady) Tone.OK else Tone.WARN)

                val amsLabel = if (amsReady) "已就绪" else "未就绪"
                val awmLabel = if (awmReady) "已就绪" else "未就绪"
                val settingsLabel = if (settingsReady) "已就绪" else "未就绪"
                val pmLabel = if (pmReady) "已就绪" else "未就绪"
                val count = b.getInt("interceptCount", 0)
                val lastPkg = b.getString("lastPackage").orEmpty()
                val lastChannel = b.getString("lastChannel").orEmpty()
                val lastAt = b.getLong("lastAt", 0L)

                val lastLine = if (lastPkg.isEmpty()) {
                    "累计隐匿拦截：$count 次 · 暂无拦截记录"
                } else {
                    val timeText = if (lastAt > 0L) {
                        SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(lastAt))
                    } else {
                        ""
                    }
                    val detail = listOf(lastChannel, timeText).filter { it.isNotEmpty() }.joinToString(" · ")
                    val suffix = if (detail.isNotEmpty()) "（$detail）" else ""
                    "累计隐匿拦截：$count 次\n最近拦截：$lastPkg$suffix"
                }
                hookNote.text = "无障碍服务：$amsLabel · 窗口隔离：$awmLabel\n系统设置：$settingsLabel · 包查询：$pmLabel\n$lastLine"
            }
            main.removeCallbacks(poll)
            main.postDelayed(poll, 3000L)
        }
    }

    fun resume() {
        resumed = true
        loadAppsIfNeeded()
        val id = revision
        io.execute {
            val fresh = AccessibilityHideStore.read(app)
            main.post {
                if (destroyed || host.isDestroyed || !resumed || revision != id) return@post
                val changed = fresh != cfg
                cfg = fresh
                renderControls()
                if (changed || !loadingApps) {
                    filterApps(rebindRows = true)
                }
            }
        }
        ping()
    }

    fun pause() {
        resumed = false
        main.removeCallbacks(poll)
    }

    fun destroy() {
        destroyed = true
        resumed = false
        main.removeCallbacks(poll)
        packageReader.shutdownNow()
        iconLoader.shutdownNow()
    }

    private inner class AppAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount(): Int = shownApps.size + 1
        override fun getItemViewType(position: Int): Int = if (position == 0) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) object : RecyclerView.ViewHolder(header) {}
            else AppRowViewHolder()

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is AppRowViewHolder) {
                holder.bind(shownApps[position - 1])
            }
        }
    }

    private inner class AppRowViewHolder : RecyclerView.ViewHolder(LinearLayout(host)) {
        private val iconView = ImageView(host)
        private val nameView = ui.heading("", 15)
        private val pkgView = ui.note("", 12)
        private val toggle: HyperSwitch
        private var boundEntry: AppEntry? = null

        init {
            val card = itemView as LinearLayout
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(10))
            card.background = ui.ripple(ui.card, 18, ui.stroke)
            card.isFocusable = true
            card.layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                setMargins(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4))
            }

            iconView.scaleType = ImageView.ScaleType.FIT_CENTER
            iconView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            card.addView(iconView, LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))

            val lines = ui.column()
            nameView.maxLines = 1
            nameView.ellipsize = TextUtils.TruncateAt.END
            pkgView.maxLines = 1
            pkgView.ellipsize = TextUtils.TruncateAt.END
            ui.stack(lines, nameView)
            ui.stack(lines, pkgView, 2)
            card.addView(
                lines,
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = ui.dp(12)
                    marginEnd = ui.dp(8)
                },
            )

            toggle = HyperSwitch(ui, false, "") { checked ->
                boundEntry?.let { onToggleApp(it, checked) }
            }
            card.addView(toggle, LinearLayout.LayoutParams(-2, -2))
            card.setOnClickListener { toggle.performClick() }
        }

        fun bind(entry: AppEntry) {
            boundEntry = entry
            val checked = entry.pkg in cfg.packages
            nameView.text = if (entry.system) "${entry.label} · 系统" else entry.label
            pkgView.text = entry.pkg
            toggle.contentDescription = "对 ${entry.label} 隐匿无障碍状态"
            toggle.setChecked(checked, animate = false)

            iconView.tag = entry.pkg
            val cached = iconCache.get(entry.pkg)
            if (cached != null) {
                iconView.setImageDrawable(cached)
            } else if (entry.info == null) {
                iconView.setImageResource(R.mipmap.ic_launcher)
            } else {
                iconView.setImageResource(R.mipmap.ic_launcher)
                val info = entry.info
                val targetPkg = entry.pkg
                iconLoader.execute {
                    val loaded = runCatching { info.loadIcon(app.packageManager) }.getOrNull() ?: return@execute
                    iconCache.put(targetPkg, loaded)
                    main.post {
                        if (!destroyed && iconView.tag == targetPkg) {
                            iconView.setImageDrawable(loaded)
                        }
                    }
                }
            }
        }
    }
}
