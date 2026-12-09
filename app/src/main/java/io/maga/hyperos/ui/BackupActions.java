package io.maga.hyperos.ui;

import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.maga.hyperos.BuildConfig;
import io.maga.hyperos.core.ConfigBackup;
import io.maga.hyperos.core.ConfigBackup.ImportMode;
import io.maga.hyperos.core.MagaConfigBackup.Snapshot;
import io.maga.hyperos.core.MagaConfigBackup;
import io.maga.hyperos.core.BackupStorage;
import io.maga.hyperos.core.ConfigModel;
import io.maga.hyperos.core.ConfigStore;
import io.maga.hyperos.scan.BatchScanState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Document pickers, previews, and serialized backup I/O for the Tools tab. */
public final class BackupActions {
    private static final String EXPORT_CONFIG = "导出全部配置";
    private static final String IMPORT_CONFIG = "导入全部配置";
    private static final String IMPORT_BLOCKED = "请先停止正在进行的扫描后再导入配置";
    private static final String EXPORT_BLOCKED = "请先停止正在进行的扫描并恢复模块状态后再导出配置";
    private static final String WRITE_FAILED = "无法写入系统设置，请检查 Root 授权、系统写入权限或配置大小";
    // A confirmed write outlives this Activity; also guard scan entry after recreation.
    private static boolean importWriting;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService backupIo = Executors.newSingleThreadExecutor();
    private boolean backupPickerOpen, backupFileBusy;
    private Snapshot pendingBackup;
    private AlertDialog importPreview;
    private final AppCompatActivity host;
    private final MagaStyle ui;
    private final HyperBarPanel hyperBar;
    private final Runnable onImported;
    private boolean resumed;
    private final ActivityResultLauncher<String> createBackup;
    private final ActivityResultLauncher<String[]> openBackup;

    public BackupActions(AppCompatActivity host, MagaStyle ui, HyperBarPanel hyperBar, Bundle state,
                         Runnable onImported) {
        this.host = host;
        this.ui = ui;
        this.hyperBar = hyperBar;
        this.onImported = onImported;
        if (state != null) backupPickerOpen = state.getBoolean("backupPickerOpen");
        createBackup = host.registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::exportBackup);
        openBackup = host.registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::readBackup);
    }

    public static boolean isImportWriting() { return importWriting; }

    public void resume() {
        resumed = true;
        showPendingBackup();
    }

    public void pause() { resumed = false; }

    public void saveState(Bundle out) { out.putBoolean("backupPickerOpen", backupPickerOpen); }

    public void destroy() {
        if (importPreview != null) importPreview.dismiss();
        pendingBackup = null;
        backupIo.shutdown();
    }

    private boolean backupActionAvailable() {
        if (!backupPickerOpen && !backupFileBusy && !importWriting && pendingBackup == null && importPreview == null) return true;
        backupToast("正在处理配置备份，请稍候");
        return false;
    }

    private boolean importBlockedOnMain() {
        if (!hyperBar.isWriting() && !importWriting && !hyperBar.isScanBusy()) return false;
        backupToast(IMPORT_BLOCKED);
        return true;
    }

    public void chooseExport() {
        if (!backupActionAvailable()) return;
        if (hyperBar.isScanBusy()) { backupToast(EXPORT_BLOCKED); return; }
        backupPickerOpen = true;
        try { createBackup.launch(ConfigBackup.defaultFileName(System.currentTimeMillis()).replace("HyperBarOpt", "MAGA")); }
        catch (RuntimeException e) {
            backupPickerOpen = false;
            backupToast("导出失败：无法打开系统文件选择器");
        }
    }

    public void chooseImport() {
        if (importBlockedOnMain() || !backupActionAvailable()) return;
        backupPickerOpen = true;
        try { openBackup.launch(new String[]{"application/json", "text/plain", "application/octet-stream", "*/*"}); }
        catch (RuntimeException e) {
            backupPickerOpen = false;
            backupToast("导入失败：无法打开系统文件选择器");
        }
    }

    private void exportBackup(Uri uri) {
        backupPickerOpen = false;
        if (uri == null) return;
        backupFileBusy = true;
        var app = host.getApplicationContext();
        backupIo.execute(() -> {
            String message;
            try {
                ConfigModel snapshot;
                synchronized (ConfigStore.class) {
                    // Don't export a temporarily disabled global switch from a scan in progress.
                    if (BatchScanState.current().running || ConfigStore.hasTempScanDisabled(app)) {
                        throw new IllegalArgumentException(EXPORT_BLOCKED);
                    }
                    snapshot = ConfigStore.read(app).model;
                }
                byte[] bytes = BackupStorage.export(app,snapshot, BuildConfig.VERSION_NAME, System.currentTimeMillis())
                        .getBytes(StandardCharsets.UTF_8);
                try (var out = app.getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("无法打开文件");
                    out.write(bytes);
                }
                message = "配置已导出";
            } catch (IllegalArgumentException e) { message = "导出失败：" + e.getMessage(); }
            catch (SecurityException e) { message = "导出失败：没有读取配置或写入所选文件的权限"; }
            catch (IOException | RuntimeException e) { message = "导出失败：无法保存备份文件，请重新选择保存位置"; }
            String result = message;
            main.post(() -> {
                backupFileBusy = false;
                backupToast(result);
            });
        });
    }

    private void readBackup(Uri uri) {
        backupPickerOpen = false;
        if (uri == null || importBlockedOnMain()) return;
        backupFileBusy = true;
        var resolver = host.getApplicationContext().getContentResolver();
        backupIo.execute(() -> {
            Snapshot parsed = null;
            String error = null;
            try (var stream = resolver.openInputStream(uri)) {
                if (stream == null) throw new IOException("无法打开文件");
                parsed = MagaConfigBackup.parse(readBackupText(stream));
            } catch (IllegalArgumentException e) { error = e.getMessage(); }
            catch (CharacterCodingException e) { error = "备份文件不是有效的 UTF-8 文本"; }
            catch (SecurityException e) { error = "没有读取所选文件的权限"; }
            catch (IOException | RuntimeException e) { error = "无法读取所选文件，请重新选择"; }
            Snapshot backup = parsed;
            String reason = error;
            main.post(() -> {
                backupFileBusy = false;
                if (host.isDestroyed() || host.isFinishing()) return;
                if (reason != null) backupToast("导入失败：" + reason);
                else {
                    pendingBackup = backup;
                    showPendingBackup();
                }
            });
        });
    }

    private static String readBackupText(InputStream stream) throws IOException {
        var bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int remaining = ConfigBackup.MAX_BACKUP_BYTES + 1;
        while (remaining > 0) {
            int read = stream.read(buffer, 0, Math.min(remaining, buffer.length));
            if (read < 0) break;
            if (read == 0) {
                int value = stream.read();
                if (value < 0) break;
                if (--remaining == 0) throw new IllegalArgumentException("备份文件超过 2 MB");
                bytes.write(value);
            } else {
                remaining -= read;
                if (remaining == 0) throw new IllegalArgumentException("备份文件超过 2 MB");
                bytes.write(buffer, 0, read);
            }
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    }

    private void showPendingBackup() {
        if (!resumed || pendingBackup == null || host.isDestroyed() || host.isFinishing()) return;
        Snapshot backup = pendingBackup;
        pendingBackup = null;
        if (importBlockedOnMain()) return;
        ConfigModel incoming = backup.config();
        String source = backup.description();
        String appVersion = backup.appVersion().trim();
        if (!appVersion.isEmpty()) source += " · 应用版本 " + appVersion.substring(0, Math.min(appVersion.length(), 80));
        String time = backup.exportedAt() == 0 ? "" : "\n导出时间："
                + java.text.DateFormat.getDateTimeInstance().format(new Date(backup.exportedAt()));
        LinearLayout body = ui.column(24);
        body.addView(ui.text("来源：" + source + time + "\n\n总开关：" + onOff(incoming.enabled)
                + "\n自动识别：" + onOff(incoming.autoEnabled) + "\n键盘恢复：" + onOff(incoming.imeRestore)
                + "\n回退策略：" + incoming.fallbackModeWithoutA11y.label
                + "\n\n手动配置：" + incoming.manualModes.size() + " 项\n自动扫描记录：" + incoming.autoCache.size() + " 项", 14));
        ui.stack(body, ui.note("合并保留本地壁纸、全局开关与手动策略，置顶列表取并集，扫描记录按时间择新。覆盖替换文件包含的配置段；旧文件只替换小白条。", 14), 12);
        ui.stack(body, ui.action("合并导入（保留本地手动）", v -> confirmImport(backup, ImportMode.MERGE_KEEP_LOCAL)), 12);
        ui.stack(body, ui.action("覆盖全部", v -> confirmImport(backup, ImportMode.REPLACE)), 4);
        var scroll = new android.widget.ScrollView(host);
        scroll.addView(body);
        importPreview = new MaterialAlertDialogBuilder(host).setTitle("预览导入配置").setView(scroll)
                .setNegativeButton("取消", null).create();
        importPreview.setOnDismissListener(d -> importPreview = null);
        importPreview.show();
    }

    private void confirmImport(Snapshot backup, ImportMode mode) {
        if (importPreview == null) return;
        importPreview.dismiss();
        if (importBlockedOnMain()) return;
        importWriting = true;
        hyperBar.refresh();
        var app = host.getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            String message;
            boolean success = false;
            try {
                // Keep read/apply/write atomic with respect to the scanner and quick-settings tile.
                synchronized (ConfigStore.class) {
                    if (BatchScanState.current().running) message = IMPORT_BLOCKED;
                    else if (ConfigStore.hasTempScanDisabled(app)) message = "导入失败：扫描前的模块状态尚未恢复";
                    else {
                        ConfigModel next = ConfigBackup.apply(ConfigStore.read(app).model, backup.config(), mode);
                        success = BackupStorage.apply(app,backup,mode);
                        message = success ? "配置已导入：手动 " + next.manualModes.size() + " 项，自动扫描记录 "
                                + next.autoCache.size() + " 项" : "导入失败：" + WRITE_FAILED;
                    }
                }
            } catch (RuntimeException e) {
                android.util.Log.w("HyperBarOpt", "无法导入配置到系统设置", e);
                message = "导入失败：" + WRITE_FAILED;
            }
            String result = message;
            boolean saved = success;
            main.post(() -> {
                importWriting = false;
                if (host.isDestroyed() || host.isFinishing()) return;
                if (saved && backup.getPage() != null && mode == ImportMode.REPLACE) {
                    backupToast(result);
                    host.recreate();
                    return;
                }
                hyperBar.refresh();
                if (saved) onImported.run();
                backupToast(result);
            });
        });
    }

    private static String onOff(boolean value) { return value ? "开启" : "关闭"; }

    private void backupToast(String message) {
        if (!host.isDestroyed() && !host.isFinishing()) Toast.makeText(host, message, Toast.LENGTH_LONG).show();
    }
}
