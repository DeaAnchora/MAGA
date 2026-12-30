package io.maga.hyperos

import android.content.Intent
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import io.maga.hyperos.notif.NotifPriorityStore
import io.maga.hyperos.notif.NotificationPanel
import io.maga.hyperos.pageblur.ui.WallpaperPanel
import io.maga.hyperos.dualwallpaper.DualWallpaperPanel
import io.maga.hyperos.lockclock.LockscreenClockPanel
import io.maga.hyperos.dualwallpaper.WallpaperOrientation
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import io.maga.hyperos.ui.AboutPage
import io.maga.hyperos.ui.BackupActions
import io.maga.hyperos.ui.FeatureDescriptor
import io.maga.hyperos.ui.FeatureRegistry
import io.maga.hyperos.ui.HyperBarPanel
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.ModulesPage
import io.maga.hyperos.ui.ToolboxEnvironment
import io.maga.hyperos.ui.ToolsPage
import io.maga.hyperos.ui.showMagaContent

class MainActivity : AppCompatActivity() {
    private lateinit var ui: MagaStyle
    private lateinit var root: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var nav: BottomNavigationView
    private lateinit var navContainer: LinearLayout
    private lateinit var modules: ModulesPage
    private lateinit var tools: ToolsPage
    private lateinit var hyperBar: HyperBarPanel
    private lateinit var backup: BackupActions
    private var toolbox: io.maga.hyperos.toolbox.ToolboxThemePanel? = null
    private var statusBarCluster: io.maga.hyperos.statusbar.StatusBarClusterPanel? = null
    private var tablet: io.maga.hyperos.home.TabletHomePanel? = null
    private var dual: DualWallpaperPanel? = null
    private var lockscreenClock: LockscreenClockPanel? = null
    private var assistantShortcut: io.maga.hyperos.assistant.AssistantShortcutPanel? = null
    private var a11yHide: io.maga.hyperos.a11yhide.AccessibilityHidePanel? = null
    private var vpnHide: io.maga.hyperos.vpnhide.VpnHidePanel? = null
    private var interconnect: io.maga.hyperos.interconnect.InterconnectPanel? = null
    private lateinit var portraitPicker: ActivityResultLauncher<Array<String>>
    private lateinit var landscapePicker: ActivityResultLauncher<Array<String>>
    private fun dualPanel() = dual ?: DualWallpaperPanel(this,ui) { o ->
        (if (o == WallpaperOrientation.PORTRAIT) portraitPicker else landscapePicker).launch(arrayOf("image/*"))
    }.also { dual = it }
    private var wallpaper: WallpaperPanel? = null
    private var notifications: NotificationPanel? = null
    private val about by lazy { AboutPage(this, ui).build() }
    private var tab = Tab.MODULES
    private var detail: FeatureDescriptor? = null
    private var resumed = false
    private var observingNotifications = false
    private val noticeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (resumed) refreshScreens() }
    }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeDetail()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        portraitPicker = registerForActivityResult(OpenDocument()) { uri ->
            uri?.let { dualPanel().import(WallpaperOrientation.PORTRAIT,it) }
        }
        landscapePicker = registerForActivityResult(OpenDocument()) { uri ->
            uri?.let { dualPanel().import(WallpaperOrientation.LANDSCAPE,it) }
        }
        ui = MagaStyle(this)
        hyperBar = HyperBarPanel(this, ui, savedInstanceState, ::refreshScreens)
        backup = BackupActions(this, ui, hyperBar, savedInstanceState, ::refreshScreens)
        val environment = ToolboxEnvironment(this, ::refreshScreens)
        modules = ModulesPage(ui, environment, savedInstanceState?.getString(STATE_QUERY).orEmpty(), ::openFeature)
        tools = ToolsPage(this, ui, environment, backup, hyperBar)
        tab = Tab.entries.firstOrNull { it.name == savedInstanceState?.getString(STATE_TAB) } ?: Tab.MODULES
        detail = if (savedInstanceState != null) FeatureRegistry.byId(savedInstanceState.getString(STATE_DETAIL))
            else if (intent.getBooleanExtra(EXTRA_SCAN, false)) FeatureRegistry.byId(FeatureRegistry.HYPER_BAR) else null
        if (detail != null) tab = Tab.MODULES

        root = ui.column()
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = createNavigation()
        navContainer = ui.column().apply {
            setBackgroundColor(ui.card)
            addView(View(this@MainActivity).apply { setBackgroundColor(ui.stroke) }, LinearLayout.LayoutParams(-1, ui.dp(1)))
            addView(nav, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(navContainer, LinearLayout.LayoutParams(-1, -2))
        onBackPressedDispatcher.addCallback(this, back)
        renderRoute()
        showMagaContent(root, ui, navContainer)
    }

    private fun createNavigation() = BottomNavigationView(this).apply {
        background = null
        elevation = 0f
        minimumHeight = ui.dp(64)
        labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        isItemHorizontalTranslationEnabled = false
        itemIconSize = ui.dp(23)
        val colors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(ui.accentText, ui.secondary))
        itemIconTintList = colors
        itemTextColor = colors
        itemActiveIndicatorColor = ColorStateList.valueOf(ui.accentSoft)
        setItemActiveIndicatorEnabled(true)
        for (item in Tab.entries) menu.add(0, item.itemId, item.ordinal, item.label).setIcon(item.icon)
        selectedItemId = tab.itemId
        setOnItemSelectedListener { item ->
            val next = Tab.entries.firstOrNull { it.itemId == item.itemId } ?: return@setOnItemSelectedListener false
            if (next != tab || detail != null) changeRoute(next, null)
            true
        }
    }

    private fun openFeature(feature: FeatureDescriptor) = changeRoute(Tab.MODULES, feature)

    private fun closeDetail() = changeRoute(Tab.MODULES, null)

    private fun changeRoute(nextTab: Tab, nextDetail: FeatureDescriptor?) {
        if (tab == nextTab && detail == nextDetail) return
        WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
        currentFocus?.clearFocus()
        if (resumed) pauseDetail()
        tab = nextTab
        detail = nextDetail
        renderRoute()
        if (resumed) resumeDetail()
        refreshScreens()
    }

    private fun renderRoute() {
        val current = detail
        navContainer.visibility = if (current == null) View.VISIBLE else View.GONE
        nav.menu.findItem(tab.itemId).isChecked = true
        back.isEnabled = current != null
        body.removeAllViews()
        if (current == null) {
            val page = when (tab) {
                Tab.MODULES -> modules.view
                Tab.TOOLS -> tools.view
                Tab.ABOUT -> about
            }
            body.addView(page, FrameLayout.LayoutParams(-1, -1))
        } else {
            val page = when (current.id) {
                FeatureRegistry.TOOLBOX_THEME -> (toolbox ?: io.maga.hyperos.toolbox.ToolboxThemePanel(this, ui).also { toolbox = it }).view
                FeatureRegistry.TABLET_HOME -> (tablet ?: io.maga.hyperos.home.TabletHomePanel(this, ui).also { tablet = it }).view
                FeatureRegistry.DUAL_WALLPAPER -> dualPanel().view
                FeatureRegistry.LOCKSCREEN_CLOCK -> (lockscreenClock ?: LockscreenClockPanel(this, ui).also { lockscreenClock = it }).view
                FeatureRegistry.WALLPAPER_BLUR -> (wallpaper ?: WallpaperPanel(this).also { it.build(); wallpaper = it }).view
                FeatureRegistry.STATUSBAR_CLUSTER -> (statusBarCluster ?: io.maga.hyperos.statusbar.StatusBarClusterPanel(this, ui).also { statusBarCluster = it }).view
                FeatureRegistry.HYPER_BAR -> hyperBar.view
                FeatureRegistry.ASSISTANT_SHORTCUT -> (assistantShortcut ?: io.maga.hyperos.assistant.AssistantShortcutPanel(this, ui).also { assistantShortcut = it }).view
                FeatureRegistry.A11Y_HIDE -> (a11yHide ?: io.maga.hyperos.a11yhide.AccessibilityHidePanel(this, ui).also { a11yHide = it }).view
                FeatureRegistry.VPN_HIDE -> (vpnHide ?: io.maga.hyperos.vpnhide.VpnHidePanel(this, ui).also { vpnHide = it }).view
                FeatureRegistry.INTERCONNECT -> (interconnect ?: io.maga.hyperos.interconnect.InterconnectPanel(this, ui).also { interconnect = it }).view
                FeatureRegistry.NOTIF_PRIORITY -> (notifications ?: NotificationPanel(this, ui).also { notifications = it }).view
                else -> error("No detail page for ${current.id}")
            }
            (page.parent as? ViewGroup)?.removeView(page)
            val container = ui.column().apply {
                addView(ui.topBar(current.title, back = ::closeDetail))
                addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            body.addView(container, FrameLayout.LayoutParams(-1, -1))
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun refreshScreens() {
        if (isDestroyed || !::modules.isInitialized || !::tools.isInitialized) return
        if (detail == null) when (tab) {
            Tab.MODULES -> modules.refresh()
            Tab.TOOLS -> tools.refresh()
            Tab.ABOUT -> Unit
        }
    }

    private fun resumeDetail() {
        when (detail?.id) {
            FeatureRegistry.TOOLBOX_THEME -> toolbox?.resume()
            FeatureRegistry.STATUSBAR_CLUSTER -> statusBarCluster?.resume()
            FeatureRegistry.TABLET_HOME -> tablet?.resume()
            FeatureRegistry.DUAL_WALLPAPER -> dual?.resume()
            FeatureRegistry.LOCKSCREEN_CLOCK -> lockscreenClock?.resume()
            FeatureRegistry.ASSISTANT_SHORTCUT -> assistantShortcut?.resume()
            FeatureRegistry.A11Y_HIDE -> a11yHide?.resume()
            FeatureRegistry.VPN_HIDE -> vpnHide?.resume()
            FeatureRegistry.INTERCONNECT -> interconnect?.resume()
            FeatureRegistry.WALLPAPER_BLUR -> wallpaper?.onResume()
            FeatureRegistry.NOTIF_PRIORITY -> notifications?.resume()
        }
    }

    private fun pauseDetail() {
        when (detail?.id) {
            FeatureRegistry.TABLET_HOME -> tablet?.pause()
            FeatureRegistry.DUAL_WALLPAPER -> dual?.pause()
            FeatureRegistry.LOCKSCREEN_CLOCK -> lockscreenClock?.pause()
            FeatureRegistry.ASSISTANT_SHORTCUT -> assistantShortcut?.pause()
            FeatureRegistry.A11Y_HIDE -> a11yHide?.pause()
            FeatureRegistry.VPN_HIDE -> vpnHide?.pause()
            FeatureRegistry.INTERCONNECT -> interconnect?.pause()
            FeatureRegistry.WALLPAPER_BLUR -> wallpaper?.onPause()
            FeatureRegistry.NOTIF_PRIORITY -> notifications?.pause()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SCAN, false)) FeatureRegistry.byId(FeatureRegistry.HYPER_BAR)?.let(::openFeature)
    }

    override fun onStart() {
        super.onStart()
        hyperBar.start()
        runCatching {
            for (key in listOf(NotifPriorityStore.LIST, NotifPriorityStore.PIN, NotifPriorityStore.IMPORTANCE)) {
                contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, noticeObserver)
                observingNotifications = true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        resumeDetail()
        hyperBar.resume()
        refreshScreens()
    }

    override fun onPostResume() {
        super.onPostResume()
        backup.resume()
    }

    override fun onPause() {
        pauseDetail()
        hyperBar.pause()
        backup.pause()
        resumed = false
        super.onPause()
    }

    override fun onStop() {
        hyperBar.stop()
        if (observingNotifications) {
            contentResolver.unregisterContentObserver(noticeObserver)
            observingNotifications = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        backup.destroy()
        hyperBar.destroy()
        tablet?.destroy()
        a11yHide?.destroy()
        vpnHide?.destroy()
        interconnect?.destroy()
        wallpaper?.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, tab.name)
        outState.putString(STATE_DETAIL, detail?.id)
        outState.putString(STATE_QUERY, modules.query)
        hyperBar.saveState(outState)
        backup.saveState(outState)
    }

    private enum class Tab(val itemId: Int, val label: String, val icon: Int) {
        MODULES(101, "模块", R.drawable.ic_nav_modules),
        TOOLS(102, "工具", R.drawable.ic_nav_tools),
        ABOUT(103, "关于", R.drawable.ic_nav_about),
    }

    private companion object {
        const val STATE_TAB = "toolbox.tab"
        const val STATE_DETAIL = "toolbox.feature"
        const val STATE_QUERY = "toolbox.query"
        const val EXTRA_SCAN = "scan"
    }
}
