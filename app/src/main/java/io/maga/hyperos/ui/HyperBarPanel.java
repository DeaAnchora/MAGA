package io.maga.hyperos.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import io.maga.hyperos.core.ConfigModel;
import io.maga.hyperos.core.ConfigModel.Mode;
import io.maga.hyperos.core.ConfigStore;
import io.maga.hyperos.core.MagaModuleProbe;
import io.maga.hyperos.core.RuntimeState;
import io.maga.hyperos.scan.BatchScanService;
import io.maga.hyperos.scan.BatchScanState;
import io.maga.hyperos.scan.ScanPolicy;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import android.widget.Button;
import io.maga.hyperos.R;

/** Owns the HyperBar detail UI and the existing scan orchestration. */
public final class HyperBarPanel {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService packageReader = Executors.newSingleThreadExecutor();
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { if (started) reload(); }
    };
    private final Runnable ticker = new Runnable() {
        @Override public void run() { if (started && !observing) { reload(); main.postDelayed(this, 6000); } }
    };
    private ConfigModel config = ConfigModel.defaults();
    private RuntimeState runtime = RuntimeState.empty();
    private String revision = "", query = "", migrationAttemptedRevision = "";
    private boolean started, observing, binding, writing, showSystem, loading = true, loadFailed;
    private int filter, bootCount;
    private List<App> installed = List.of(), shown = List.of();
    private List<ScanPolicy.Target> scanTargets = List.of();
    private boolean resumed, scanStarting, cleaningDetector, cleanupAttempted, restoringScanConfig, scanRestoreAttempted;
    private ArrayList<String> permissionPackages;
    private boolean permissionCloseApps, permissionSkipManual;
    private final BatchScanState.Listener scanListener = this::onScanStateChanged;

    private void onScanStateChanged(BatchScanState state) {
        scanStarting = false;
        renderScan();
        if (!state.running) reload();
        else onChanged.run();
        showScanSummary();
    }

    private Apps adapter;
    private LinearLayout header;
    private TextView status, permission, detector, live, count, scanProgress;
    private Button grant, fallback, scanButton, stopScan, pauseScan, closeDetector;
    private MaterialSwitch enabled, auto, ime;
    private record App(ApplicationInfo info, String label, boolean system, boolean launchable,
                       boolean game, boolean landscapeLauncher) { String pkg() { return info.packageName; } }

    private final AppCompatActivity host;
    private final MagaStyle ui;
    private final Runnable onChanged;
    private final RecyclerView view;
    private boolean appsRequested;
    private final ActivityResultLauncher<String> notificationPermission;

    public HyperBarPanel(AppCompatActivity host, MagaStyle ui, Bundle state, Runnable onChanged) {
        this.host = host;
        this.ui = ui;
        this.onChanged = onChanged;
        if (state != null) {
            permissionPackages = state.getStringArrayList("scanPermissionPackages");
            permissionCloseApps = state.getBoolean("scanPermissionCloseApps", true);
            permissionSkipManual = state.getBoolean("scanPermissionSkipManual", true);
        }
        notificationPermission = host.registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            ArrayList<String> packages = permissionPackages;
            permissionPackages = null;
            if (packages == null) return;
            if (!granted) Toast.makeText(host, "通知未授权，仍可在模块界面停止扫描", Toast.LENGTH_SHORT).show();
            startScan(packages, permissionCloseApps, permissionSkipManual);
        });
        view = new RecyclerView(host);
        view.setLayoutManager(new LinearLayoutManager(host));
        view.setClipToPadding(false);
        view.setPadding(0, 0, 0, dp(16));
        view.setItemAnimator(null);
        header = buildHeader();
        adapter = new Apps();
        view.setAdapter(adapter);
    }

    public View getView() {
        if (!appsRequested) {
            appsRequested = true;
            loadApps();
        }
        reload();
        return view;
    }

    public void start() {
        started = true;
        BatchScanState.addListener(scanListener);
        renderScan();
        observing = ConfigStore.observeAppSettings(host, observer);
        if (observing) reload();
        else main.post(ticker);
    }

    public void resume() {
        resumed = true;
        reload();
        if (!cleanupAttempted && !BatchScanState.current().running && ConfigStore.tempDetectorActive(host)) {
            cleanupAttempted = true;
            closeIdleDetector(true);
        }
        showScanSummary();
    }

    public void pause() { resumed = false; }

    public void saveState(Bundle out) {
        out.putStringArrayList("scanPermissionPackages", permissionPackages);
        out.putBoolean("scanPermissionCloseApps", permissionCloseApps);
        out.putBoolean("scanPermissionSkipManual", permissionSkipManual);
    }

    public void stop() {
        started = false;
        BatchScanState.removeListener(scanListener);
        main.removeCallbacks(ticker);
        if (observing) {
            observing = false;
            host.getContentResolver().unregisterContentObserver(observer);
        }
    }

    public void destroy() { packageReader.shutdownNow(); }

    public void refresh() { reload(); }

    public boolean isWriting() { return writing; }

    public boolean isScanBusy() {
        return scanStarting || restoringScanConfig || permissionPackages != null || BatchScanState.current().running;
    }

    private LinearLayout buildHeader() {
        LinearLayout all = column(16);
        all.setPadding(dp(16), 0, dp(16), dp(12));
        all.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
        LinearLayout dash = ui.card(all, 4);
        status = title("模块状态", 16); dash.addView(status);
        permission = ui.pill("", MagaStyle.Tone.NEUTRAL);
        ui.stack(dash, permission, 10, ViewGroup.LayoutParams.WRAP_CONTENT);
        grant = button("一键 Root 授权", v -> perform(() -> ConfigStore.grantWithRoot(host), "授权成功"));
        withGap(dash, grant, 4);
        detector = text("", 14); withGap(dash, detector, 10);
        closeDetector = ui.action("立即关闭无障碍服务", MagaStyle.Tone.ERROR, v -> closeIdleDetector(false));
        withGap(dash, closeDetector, 4);
        scanButton = button("一键自动扫描适配", v -> chooseScan());
        withGap(dash, scanButton, 4);
        scanProgress = text("", 14);
        withGap(dash, scanProgress, 4);
        stopScan = button("停止扫描", v -> requestScanStop());
        pauseScan=button("暂停 / 继续扫描",v->{if(BatchScanState.current().running)host.startService(new Intent(host,BatchScanService.class).setAction(BatchScanService.ACTION_PAUSE));});
        withGap(dash,pauseScan,4);withGap(dash, stopScan, 4);
        live = text("", 14); withGap(dash, live, 8);
        LinearLayout controls = card(all);
        controls.addView(title("全局设置", 17));
        enabled = toggle(controls, "启用小白条优化", (c, value) -> c.controls(value, c.autoEnabled, c.fallbackModeWithoutA11y, c.imeRestore));
        auto = toggle(controls, "自动识别底部栏", (c, value) -> c.controls(c.enabled, value, c.fallbackModeWithoutA11y, c.imeRestore));
        ime = toggle(controls, "键盘弹出时恢复正常", (c, value) -> c.controls(c.enabled, c.autoEnabled, c.fallbackModeWithoutA11y, value));
        fallback = button("", v -> chooseFallback()); withGap(controls, fallback, 4);
        LinearLayout maintenance = card(all);
        maintenance.addView(title("维护", 17));
        withGap(maintenance, button("清空自动识别缓存", v -> confirmClearCache()), 6);
        withGap(maintenance, ui.note("平时无需开启无障碍。可在控制中心添加「小白条模式」，切换当前或最近前台应用的策略。锁屏、分屏和三键导航不做优化。", 13), 8);
        withGap(all, title("应用配置", 20), 20);
        TextInputLayout searchBox = new TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        searchBox.setHint("搜索应用名称或包名"); searchBox.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);
        searchBox.setBoxCornerRadii(dp(18), dp(18), dp(18), dp(18));
        searchBox.setBoxStrokeColor(ui.getAccent());
        searchBox.setBoxBackgroundColor(ui.getCard());
        searchBox.setDefaultHintTextColor(ColorStateList.valueOf(ui.getSecondary()));
        TextInputEditText edit = new TextInputEditText(searchBox.getContext()); edit.setSingleLine();
        searchBox.addView(edit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        withGap(all, searchBox, 8);
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { query = s.toString().trim().toLowerCase(Locale.ROOT); filterApps(); }
            @Override public void afterTextChanged(Editable e) {}
        });
        ChipGroup chips = new ChipGroup(host); chips.setSingleSelection(true); chips.setSelectionRequired(true);
        Chip first = chip("全部"), manual = chip("已手动配置"), detected = chip("已自动识别");
        chips.addView(first); chips.addView(manual); chips.addView(detected); chips.check(first.getId());
        chips.setOnCheckedStateChangeListener((group, ids) -> {
            if (!ids.isEmpty()) filter = ids.get(0) == manual.getId() ? 1 : ids.get(0) == detected.getId() ? 2 : 0;
            filterApps();
        });
        all.addView(chips, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout filterRow = new LinearLayout(host);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        Chip system = chip("显示系统应用");
        system.setOnCheckedChangeListener((v, checked) -> { showSystem = checked; filterApps(); });
        filterRow.addView(system, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        count = text("正在读取应用列表…", 13); muted(count);
        count.setGravity(Gravity.END);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        countLp.setMarginStart(dp(12));
        filterRow.addView(count, countLp);
        withGap(all, filterRow, 2);
        return all;
    }
    private void loadApps() {
        packageReader.execute(() -> {
            var pm = host.getPackageManager();
            List<App> apps = new ArrayList<>();
            List<ApplicationInfo> applications;
            try {
                applications = pm.getInstalledApplications(0);
            } catch (RuntimeException e) {
                main.post(() -> {
                    if (host.isDestroyed()) return;
                    loading = false;
                    loadFailed = true;
                    filterApps();
                    renderScan();
                });
                return;
            }
            for (ApplicationInfo info : applications) {
                if (Thread.currentThread().isInterrupted()) return;
                String label;
                try { label = pm.getApplicationLabel(info).toString(); } catch (RuntimeException e) { label = info.packageName; }
                boolean system = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean game = info.category == ApplicationInfo.CATEGORY_GAME || (info.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                boolean launchable = false, landscapeLauncher = false;
                if (!system) try {
                    var launch = pm.getLaunchIntentForPackage(info.packageName);
                    launchable = launch != null && launch.getComponent() != null;
                    if (launchable) {
                        var resolved = pm.resolveActivity(launch, 0);
                        landscapeLauncher = resolved != null && resolved.activityInfo != null
                                && ScanPolicy.isLandscapeOrientation(resolved.activityInfo.screenOrientation);
                    }
                } catch (RuntimeException ignored) { }
                apps.add(new App(info, label, system, launchable, game, landscapeLauncher));
            }
            Collator zh = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);
            apps.sort((a,b) -> { int comp = zh.compare(a.label(), b.label()); return comp == 0 ? a.pkg().compareTo(b.pkg()) : comp; });
            List<ScanPolicy.Target> targets = new ArrayList<>();
            for (App app : apps) targets.add(new ScanPolicy.Target(app.pkg(), app.system(), app.launchable(),
                    app.game(), app.landscapeLauncher()));
            main.post(() -> {
                if (host.isDestroyed()) return;
                installed = apps;
                scanTargets = targets;
                loading = false;
                filterApps();
                renderScan();
            });
        });
    }
    private int bootCount() {
        if (bootCount <= 0) bootCount = ConfigStore.currentBootCount(host);
        return bootCount;
    }
    private void reload() {
        if (host.isDestroyed() || status == null) return;
        try {
            ConfigStore.Snapshot snap = ConfigStore.read(host);
            RuntimeState next = ConfigStore.runtime(host);
            boolean changed = !revision.equals(snap.revision);
            boolean newDecision = !next.sameDecision(runtime) || next.systemServerHookActive != runtime.systemServerHookActive;
            revision = snap.revision; config = snap.model; runtime = next;
            boolean active = runtime.activeNow(System.currentTimeMillis(), bootCount());
            status.setText(active ? "系统框架 Hook 已激活" : "尚未收到系统框架心跳");
            boolean authorized = ConfigStore.hasWritePermission(host);
            if (authorized && snap.needsSchemaMigration && !snap.revision.equals(migrationAttemptedRevision)) {
                migrationAttemptedRevision = snap.revision;
                var app = host.getApplicationContext();
                ConfigStore.APP_WRITER.execute(() -> {
                    try {
                        if (ConfigStore.persistSchemaMigration(app)) main.post(this::reload);
                    } catch (RuntimeException e) { android.util.Log.w("HyperBarOpt", "无法持久化配置迁移", e); }
                });
            }
            recoverScanConfigIfIdle();
            ui.setPill(permission, authorized ? "配置写入权限：已授权" : "配置写入权限：未授权",
                    authorized ? MagaStyle.Tone.OK : MagaStyle.Tone.WARN);
            grant.setVisibility(authorized ? View.GONE : View.VISIBLE);
            renderScan();
            String self = "\n应用自检：" + (MagaModuleProbe.isSelfHooked() ? "已注入" : "未注入（此作用域可选）");
            if (!active) live.setText("请在 LSPosed 中勾选「系统框架」和「系统界面」并重启手机。" + self);
            else if (runtime.foregroundPkg.isEmpty()) live.setText("等待前台应用状态" + self);
            else live.setText("当前或最近前台：" + labelFor(runtime.foregroundPkg) + " · " + runtime.effectiveMode.label + "\n" + runtime.reason + self);
            binding = true;
            try {
                enabled.setChecked(config.enabled); auto.setChecked(config.autoEnabled); ime.setChecked(config.imeRestore);
                fallback.setText("未扫描应用默认策略：" + config.fallbackModeWithoutA11y.label);
            } finally { binding = false; }
            if (changed) filterApps(true);
            else if (newDecision && adapter != null && !shown.isEmpty()) adapter.notifyItemRangeChanged(1, shown.size());
        } catch (RuntimeException e) { status.setText("无法读取全局配置"); }
        onChanged.run();
    }
    private void recoverScanConfigIfIdle() {
        if (BackupActions.isImportWriting() || restoringScanConfig || scanStarting || BatchScanState.current().running) return;
        if (!ConfigStore.hasTempScanDisabled(host)) {
            scanRestoreAttempted = false;
            return;
        }
        if (scanRestoreAttempted) return;
        restoringScanConfig = scanRestoreAttempted = true;
        var app = host.getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            boolean restored;
            try { restored = BatchScanService.restoreIdleScanConfig(app); }
            catch (RuntimeException e) { restored = false; }
            boolean ok = restored;
            main.post(() -> {
                restoringScanConfig = false;
                if (host.isDestroyed()) return;
                reload();
                if (!ok) Toast.makeText(host, "未能恢复扫描前的模块状态，请检查写入权限后重新打开应用", Toast.LENGTH_LONG).show();
            });
        });
    }
    private String labelFor(String pkg) {
        try { var pm = host.getPackageManager(); return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); }
        catch (Exception e) { return pkg; }
    }
    private void filterApps() { filterApps(false); }
    private void filterApps(boolean rebindRows) {
        if (adapter == null) return;
        List<App> next = new ArrayList<>();
        for (App a : installed) {
            boolean manual = config.manualModes.containsKey(a.pkg());
            if (!showSystem && a.system() && !manual) continue;
            if (filter == 1 && !manual || filter == 2 && (manual || !config.autoCache.containsKey(a.pkg()))) continue;
            if (!query.isEmpty() && !a.label().toLowerCase(Locale.ROOT).contains(query) && !a.pkg().toLowerCase(Locale.ROOT).contains(query)) continue;
            next.add(a);
        }
        List<App> previous = shown;
        // Include the permanent header at position 0 in both snapshots.
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return previous.size() + 1; }
            @Override public int getNewListSize() { return next.size() + 1; }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                if (oldPos == 0 || newPos == 0) return oldPos == newPos;
                return previous.get(oldPos - 1).pkg().equals(next.get(newPos - 1).pkg());
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                return oldPos == 0 || (!rebindRows && previous.get(oldPos - 1) == next.get(newPos - 1));
            }
        }, false); // Filtering keeps the original sort order.
        shown = next;
        diff.dispatchUpdatesTo(adapter);
        count.setText(loading ? "正在读取应用列表…" : loadFailed ? "无法读取应用列表"
                : next.isEmpty() ? "没有符合条件的应用" : "共 " + next.size() + " 个应用");
    }
    private void renderScan() {
        BatchScanState state = BatchScanState.current();
        boolean busy = state.running || scanStarting;
        List<String> launchable = ScanPolicy.targets(scanTargets, config, false, false);
        int cached = 0;
        for (String pkg : launchable) if (config.autoCache.containsKey(pkg)) cached++;
        boolean detectorOn = ConfigStore.detectorEnabled(host);
        detector.setText((loading ? "底部栏识别：正在读取可启动用户应用…" : loadFailed ? "底部栏识别：无法读取应用列表"
                : "底部栏识别：已缓存 " + cached + " / " + launchable.size() + " 个可启动用户应用（平时无需开启无障碍）")
                + (detectorOn && !busy ? "\n检测到无障碍服务仍处于开启状态" : ""));
        closeDetector.setVisibility(detectorOn && !busy ? View.VISIBLE : View.GONE);
        closeDetector.setEnabled(!cleaningDetector);
        scanButton.setVisibility(busy ? View.GONE : View.VISIBLE);
        scanButton.setEnabled(!loading && !loadFailed && !launchable.isEmpty() && !cleaningDetector
                && !restoringScanConfig && !BackupActions.isImportWriting() && permissionPackages == null);
        enabled.setEnabled(!busy && !restoringScanConfig);
        scanProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        scanProgress.setText(state.running ? "已完成 " + state.completed + "/" + state.total
                + (state.currentLabel.isEmpty() ? "" : " · " + state.currentLabel) + "\n" + state.stageText : "正在启动扫描…");
        stopScan.setVisibility(state.running ? View.VISIBLE : View.GONE);
        stopScan.setEnabled(!state.cancelling);pauseScan.setVisibility(stopScan.getVisibility());pauseScan.setEnabled(!state.cancelling);
    }
    private void closeIdleDetector(boolean onlyIfTemporary) {
        if (cleaningDetector || scanStarting || BatchScanState.current().running) return;
        cleaningDetector = true;
        renderScan();
        var app = host.getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            boolean ok;
            try { ok = BatchScanService.closeIdleDetector(app, onlyIfTemporary); }
            catch (RuntimeException e) { ok = false; }
            boolean closed = ok;
            main.post(() -> {
                cleaningDetector = false;
                if (host.isDestroyed()) return;
                reload();
                if (!closed || !onlyIfTemporary) Toast.makeText(host, closed ? "无障碍检测服务已关闭"
                        : "无障碍服务未能关闭，请检查 Root 授权或在系统设置中关闭", Toast.LENGTH_LONG).show();
            });
        });
    }
    private void chooseScan() {
        if (BackupActions.isImportWriting() || scanStarting || BatchScanState.current().running || cleaningDetector || restoringScanConfig) return;
        BottomSheetDialog dialog = new BottomSheetDialog(host);
        LinearLayout body = column(20);
        body.addView(title("一键自动扫描适配", 21));
        withGap(body, text("逐个启动应用，临时开启无障碍检测。需要 Root；建议保持屏幕解锁，扫描时不要切换应用。", 14), 8);
        withGap(body, text("已自动排除横屏游戏/横屏应用；扫描期间会临时恢复系统默认状态检测，结束后自动还原。", 14), 6);
        withGap(body, text("逐个确认页面是否稳定；遇到隐私弹窗、登录页或未进入主页时保持系统默认。关闭「跳过已手动配置的应用」会清除被扫描应用的手动配置。", 14), 6);
        MaterialSwitch close = new MaterialSwitch(host), skip = new MaterialSwitch(host);
        close.setText("扫描完立即关闭应用（保留原最近任务与前台服务）");
        skip.setText("跳过已手动配置的应用");
        close.setChecked(true);
        skip.setChecked(true);
        withGap(body, close, 8);
        withGap(body, skip, 4);
        Button fresh = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.targets(scanTargets, config, skip.isChecked(), true), close.isChecked(), skip.isChecked());
        });
        Button custom = button("自选应用扫描…", v -> {
            dialog.dismiss();
            chooseScanApps(ScanPolicy.targets(scanTargets, config, skip.isChecked(), false), close.isChecked(), skip.isChecked());
        });
        Button all = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.targets(scanTargets, config, skip.isChecked(), false), close.isChecked(), skip.isChecked());
        });
        Button retry = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.retryTargets(scanTargets, config, skip.isChecked()), close.isChecked(), skip.isChecked());
        });
        Runnable updateCounts = () -> {
            int n = ScanPolicy.targets(scanTargets, config, skip.isChecked(), true).size();
            int m = ScanPolicy.targets(scanTargets, config, skip.isChecked(), false).size();
            fresh.setText("仅扫描未识别的用户应用（" + n + " 个）\n推荐 · 支持断点续扫");
            all.setText("重新扫描全部用户应用（" + m + " 个）");
            fresh.setEnabled(n > 0);
            all.setEnabled(m > 0);
            custom.setEnabled(m > 0);
            int k = ScanPolicy.retryTargets(scanTargets, config, skip.isChecked()).size();
            retry.setText("重试未进入主页的应用（" + k + " 个）");
            retry.setEnabled(k > 0);
            retry.setVisibility(ScanPolicy.retryTargets(scanTargets, config, false).isEmpty() ? View.GONE : View.VISIBLE);
        };
        skip.setOnCheckedChangeListener((v, checked) -> updateCounts.run());
        updateCounts.run();
        withGap(body, fresh, 8);
        withGap(body, retry, 4);
        withGap(body, custom, 4);
        withGap(body, all, 4);
        android.widget.ScrollView scroll = new android.widget.ScrollView(host);
        scroll.addView(body);
        dialog.setContentView(scroll);
        dialog.show();
    }
    private void chooseScanApps(List<String> targets, boolean closeApps, boolean skipManual) {
        var eligible = new java.util.HashSet<>(targets);
        List<App> apps = new ArrayList<>();
        for (App app : installed) if (eligible.contains(app.pkg())) apps.add(app);
        CharSequence[] labels = new CharSequence[apps.size()];
        boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i).label() + "\n" + apps.get(i).pkg();
        var dialog = new MaterialAlertDialogBuilder(host).setTitle("自选应用扫描")
                .setMultiChoiceItems(labels, checked, (d, i, selected) -> {
                    checked[i] = selected;
                    boolean any = false;
                    for (boolean value : checked) any |= value;
                    ((androidx.appcompat.app.AlertDialog) d).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(any);
                }).setNegativeButton("取消", null).setPositiveButton("开始扫描", (d, w) -> {
                    List<String> selected = new ArrayList<>();
                    for (int i = 0; i < apps.size(); i++) if (checked[i]) selected.add(apps.get(i).pkg());
                    confirmPermissionsAndScan(selected, closeApps, skipManual);
                }).show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }
    private void confirmPermissionsAndScan(List<String> targets, boolean closeApps, boolean skipManual) {
        if (targets.isEmpty() || BackupActions.isImportWriting() || scanStarting || cleaningDetector || restoringScanConfig
                || permissionPackages != null || BatchScanState.current().running) return;
        ArrayList<String> packages = new ArrayList<>(targets);
        if (Build.VERSION.SDK_INT >= 33 && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionPackages = packages;
            permissionCloseApps = closeApps;
            permissionSkipManual = skipManual;
            renderScan();
            Toast.makeText(host, "允许通知可查看进度并停止扫描；拒绝也能继续", Toast.LENGTH_SHORT).show();
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else startScan(packages, closeApps, skipManual);
    }
    private void startScan(ArrayList<String> packages, boolean closeApps, boolean skipManual) {
        if (host.isDestroyed() || BackupActions.isImportWriting() || scanStarting || restoringScanConfig || BatchScanState.current().running) return;
        Intent intent = new Intent(host, BatchScanService.class).setAction(BatchScanService.ACTION_START)
                .putStringArrayListExtra(BatchScanService.EXTRA_PACKAGES, packages)
                .putExtra(BatchScanService.EXTRA_CLOSE_NEW_APPS, closeApps)
                .putExtra(BatchScanService.EXTRA_SKIP_MANUAL, skipManual);
        try {
            host.startForegroundService(intent);
            scanStarting = true;
        } catch (RuntimeException e) {
            Toast.makeText(host, "系统未允许启动扫描，请回到主界面后重试", Toast.LENGTH_LONG).show();
        }
        renderScan();
    }
    private void requestScanStop() {
        if (!BatchScanState.current().running) return;
        try { host.startService(new Intent(host, BatchScanService.class).setAction(BatchScanService.ACTION_STOP)); }
        catch (RuntimeException e) { Toast.makeText(host, "无法停止扫描，请重试", Toast.LENGTH_SHORT).show(); }
    }
    private void showScanSummary() {
        if (!resumed || host.isFinishing() || host.isDestroyed()) return;
        BatchScanState result = BatchScanState.takeSummary();
        if (result == null) return;
        StringBuilder message = new StringBuilder(result.stageText).append(" · 已完成 ").append(result.completed).append('/').append(result.total)
                .append("\n隐藏小白条：").append(result.hideBarCount)
                .append("\n隐藏白条背景：").append(result.transparentBgCount)
                .append("\n保持正常（已适配/SDK35+ 等）：").append(result.normalCount)
                .append("\n未检测或未进入主页（保持系统默认）：").append(result.keepDefaultCount);
        if (result.skippedCount > 0) message.append("\n跳过：").append(result.skippedCount);
        message.append('\n');
        if (result.detectorWasEnabled) message.append("无障碍检测服务在扫描前已开启，本次未更改；可在运行概览中关闭。");
        else if (result.detectorClosedCleanly) message.append("无障碍检测服务已自动关闭（或未开启）。");
        else message.append("无障碍检测服务未能确认关闭，请检查运行概览。");
        if (!result.error.isEmpty()) message.append("\n\n").append(result.error);
        List<BatchScanState.ItemResult> details = new ArrayList<>(result.results);
        details.sort(java.util.Comparator.comparingInt(item -> item.mode() == null ? 0 : item.keepDefault() ? 1 : 2));
        int limit = Math.min(8, details.size());
        for (int i = 0; i < limit; i++) {
            var item = details.get(i);
            message.append("\n\n").append(item.label()).append(" · ")
                    .append(item.mode() == null ? "跳过" : item.keepDefault() ? "保持系统默认" : item.mode().label)
                    .append('\n').append(item.detail());
        }
        if (details.size() > limit) message.append("\n\n另有 ").append(details.size() - limit).append(" 条结果。");
        new MaterialAlertDialogBuilder(host).setTitle("自动扫描完成").setMessage(message).setPositiveButton("关闭", null).show();
    }
    private void confirmClearCache() {
        new MaterialAlertDialogBuilder(host).setTitle("清空自动识别缓存？")
                .setMessage("手动配置会保留。可通过一键自动扫描重新识别底部栏。")
                .setNegativeButton("取消", null).setPositiveButton("清空", (d, w) -> {
                    if (isScanBusy()) Toast.makeText(host, "请先结束扫描", Toast.LENGTH_SHORT).show();
                    else mutate(ConfigModel::clearCache);
                }).show();
    }

    private void chooseFallback() {
        Mode[] choices = {Mode.TRANSPARENT_BG, Mode.HIDE_BAR, Mode.NORMAL};
        int selected = java.util.Arrays.asList(choices).indexOf(config.fallbackModeWithoutA11y);
        new MaterialAlertDialogBuilder(host).setTitle("未扫描应用默认策略")
                .setSingleChoiceItems(new String[]{choices[0].label, choices[1].label, choices[2].label}, selected, (d, i) -> {
                    d.dismiss(); mutate(c -> c.controls(c.enabled, c.autoEnabled, choices[i], c.imeRestore));
                }).setNegativeButton("取消", null).show();
    }
    private void chooseMode(App app, String summary) {
        BottomSheetDialog dialog = new BottomSheetDialog(host);
        LinearLayout body = column(20);
        body.addView(title(app.label(), 21));
        TextView p = text(app.pkg(), 13); muted(p); withGap(body, p, 2);
        if (summary != null && !summary.isEmpty()) {
            TextView note = text(summary, 12); muted(note); withGap(body, note, 4);
        }
        Mode current = config.configuredMode(app.pkg());
        for (Mode choice : Mode.values()) {
            Button action = button(choice.label + (current == choice ? "（当前）" : ""), v -> {
                dialog.dismiss(); mutate(c -> c.withMode(app.pkg(), choice));
            });
            withGap(body, action, 4);
        }
        dialog.setContentView(body); dialog.show();
    }
    private void mutate(UnaryOperator<ConfigModel> change) { perform(() -> ConfigStore.mutate(host, change), "配置已保存"); }
    private void perform(BooleanSupplier action, String success) {
        if (writing || BackupActions.isImportWriting()) { reload(); Toast.makeText(host, "正在保存，请稍候", Toast.LENGTH_SHORT).show(); return; }
        writing = true;
        ConfigStore.APP_WRITER.execute(() -> {
            boolean ok;
            try { ok = action.getAsBoolean(); } catch (RuntimeException e) { ok = false; }
            boolean saved = ok;
            main.post(() -> {
                writing = false;
                if (host.isDestroyed()) return;
                reload(); Toast.makeText(host, saved ? success : "操作未完成，请检查 Root 授权或系统写入权限", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private class Apps extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override public int getItemCount() { return shown.size() + 1; }
        @Override public int getItemViewType(int position) { return position == 0 ? 0 : 1; }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup group, int kind) {
            if (kind == 0) return new RecyclerView.ViewHolder(header) {};
            return new Row();
        }
        @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof Row row) row.bind(shown.get(position - 1));
        }
    }
    private final class Row extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, pkg, badge, detail;
        Row() {
            super(new LinearLayout(host));
            LinearLayout card = (LinearLayout) itemView;
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(14), dp(10), dp(14), dp(10));
            card.setBackground(ui.ripple(ui.getCard(), 18, ui.getStroke()));
            card.setFocusable(true);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(16), dp(4), dp(16), dp(4)); card.setLayoutParams(lp);
            icon = new ImageView(host);
            card.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            LinearLayout lines = column(0);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rl.setMarginStart(dp(12));
            card.addView(lines, rl);
            LinearLayout topRow = new LinearLayout(host);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            name = title("", 15);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            topRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            badge = text("", 11);
            badge.setMaxLines(1);
            badge.setPadding(dp(8), dp(3), dp(8), dp(3));
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bl.setMarginStart(dp(8));
            topRow.addView(badge, bl);
            lines.addView(topRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            pkg = text("", 12); muted(pkg);
            pkg.setMaxLines(1);
            pkg.setEllipsize(android.text.TextUtils.TruncateAt.END);
            withGap(lines, pkg, 2);
            detail = text("", 12); muted(detail);
            detail.setMaxLines(2);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            withGap(lines, detail, 3);
        }
        void bind(App a) {
            try { icon.setImageDrawable(a.info().loadIcon(host.getPackageManager())); } catch (RuntimeException e) { icon.setImageResource(R.mipmap.ic_launcher); }
            name.setText(a.label()); pkg.setText(a.pkg());
            Mode manual = config.configuredMode(a.pkg());
            ConfigModel.AutoCacheEntry cached = config.autoCache.get(a.pkg());
            boolean keepDefault = cached != null && cached.keepDefault;
            boolean current = runtime.matches(a.pkg(), System.currentTimeMillis(), bootCount()) && revision.equals(runtime.configRevision);
            var preview = ScanPolicy.preview(config, a.pkg(), a.info().targetSdkVersion);
            Mode display = keepDefault ? Mode.NORMAL : manual != Mode.AUTO ? manual : current ? runtime.effectiveMode : preview.mode;
            badge.setText((keepDefault || manual == Mode.AUTO ? "自动 · " : "手动 · ") + (display == Mode.TRANSPARENT_BG ? "隐藏背景" : display == Mode.NORMAL ? "正常" : display.label));
            MagaStyle.Tone tone = display == Mode.HIDE_BAR ? MagaStyle.Tone.OK
                    : display == Mode.TRANSPARENT_BG ? MagaStyle.Tone.ACCENT : MagaStyle.Tone.NEUTRAL;
            ui.setPill(badge, badge.getText().toString(), tone);
            String reason = keepDefault ? preview.reason : current ? runtime.reason : manual != Mode.AUTO ? "手动指定" : "预判：" + preview.reason;
            String fullDetail = reason + (cached == null || cached.detail.isEmpty() ? "" : " · " + cached.detail);
            detail.setText(fullDetail);
            itemView.setOnClickListener(v -> chooseMode(a, fullDetail));
        }
    }
    private int dp(int value) { return ui.dp(value); }
    private TextView text(String label, int size) { return ui.text(label, size); }
    private TextView title(String label, int size) { return ui.heading(label, size); }
    private void muted(TextView v) { v.setTextColor(ui.getSecondary()); }
    private LinearLayout column(int padding) { return ui.column(padding); }
    private void withGap(LinearLayout parent, View child, int gap) { ui.stack(parent, child, gap); }
    private LinearLayout card(LinearLayout parent) { return ui.card(parent); }
    private Button button(String label, View.OnClickListener click) { return ui.action(label, click); }
    private Chip chip(String label) {
        Chip chip = new Chip(host);
        chip.setId(View.generateViewId());
        chip.setText(label);
        chip.setCheckable(true);
        int[][] states = { {android.R.attr.state_checked}, {} };
        chip.setChipBackgroundColor(new ColorStateList(states, new int[]{ui.getAccentSoft(), ui.getInner()}));
        chip.setTextColor(new ColorStateList(states, new int[]{ui.getAccentText(), ui.getSecondary()}));
        chip.setChipStrokeColor(ColorStateList.valueOf(ui.getStroke()));
        chip.setChipStrokeWidth(dp(1));
        return chip;
    }
    private interface ToggleChange { ConfigModel apply(ConfigModel c, boolean checked); }
    private MaterialSwitch toggle(LinearLayout parent, String label, ToggleChange change) {
        MaterialSwitch sw = new MaterialSwitch(host); sw.setText(label); sw.setMinHeight(dp(48));
        sw.setTextColor(ui.getPrimary());
        int[][] states = {{-android.R.attr.state_enabled}, {android.R.attr.state_checked}, {}};
        sw.setTrackTintList(new ColorStateList(states, new int[]{ui.getInner(), ui.getAccent(), ui.getSwitchOff()}));
        sw.setThumbTintList(ColorStateList.valueOf(android.graphics.Color.WHITE));
        sw.setOnCheckedChangeListener((v, checked) -> { if (!binding) mutate(c -> change.apply(c, checked)); });
        parent.addView(sw, new LinearLayout.LayoutParams(-1, -2)); return sw;
    }
}
