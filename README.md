# MAGA · Make Android Great Again

面向小米 HyperOS 的一体化 LSPosed 增强模块，包名 `io.maga.hyperos`，版本 `1.0.0 (1)`。

本项目整合了原先独立的桌面分页模糊（v1.4）与小白条优化（v1.1.3），并新增**系统设置通知优先级与重要程度修复**，采用可扩展的「模块 / 工具 / 关于」三栏 HyperOS 卡片工具箱架构，统一管理各项增强功能、组件快捷重启与配置导入导出。

- **最低支持**：Android 14（API 34），LSPosed API 93+。
- **实机验证环境**：Xiaomi 17 Pro Max / HyperOS 4（`OS4.0.8.0.XPBCNXM`，Android 17 / API 37）已实机验证通过；不同 ROM 的私有类实现可能存在差异，请先做好备份。

## 功能与作用域

| 作用域 | 功能 |
| --- | --- |
| `com.miui.miwallpaper` | 1–12 页清晰/模糊页卡、识别页数、预设、模糊半径、平滑压暗与压暗强度、四种过渡曲线、防裁切横移。保留 GLES 插值、锁屏清晰、解锁 VSync 渐入及绘制状态恢复。 |
| `android`、`com.android.systemui` | 小白条按应用手动策略、无障碍底栏检测、批量扫描、在应用边界暂停/继续或停止扫描、搜索筛选、全局回退、键盘恢复与快捷磁贴。 |
| `com.android.settings` | 恢复单应用通知页「优先（在列表顶部显示通知）」开关与普通通知渠道四档「重要程度（紧急 / 高 / 中 / 低）」，分别持久化到 MAGA 置顶白名单与系统原生渠道后端。 |
| `com.android.systemui` | 监听配置变更并实时触发通知列表重建：对同一分区内已置顶应用的通知按优先级置顶；对渠道重要程度为「低（`IMPORTANCE_MIN`）」的通知注入 Ambient 标记，实现**下拉通知栏保留通知卡片、同时隐藏状态栏图标**。 |
| `io.maga.hyperos` | 本模块进程的 LSPosed 激活自检。 |

## 安装和使用

1. 前往 [Releases](https://github.com/DeaAnchora/MAGA/releases) 下载最新 `MAGA-v1.0.0-release.apk` 并安装。
2. 若此前安装过 `HyperOS-Page-Blur` 或 `HyperBarOpt`，请在 LSPosed 中先**停用或卸载两个旧模块**，避免同时 Hook 相同系统方法引发冲突。
3. 在 LSPosed 中启用 **MAGA** 并勾选上表全部五个作用域，随后重启设备（或至少重启系统桌面、系统界面、设置与小米壁纸）。
4. **「模块」页**：顶部查看运行状态与权限，支持关键词/作用域实时搜索，按分类点击对应模块卡片进入独立配置页：
   - **桌面壁纸分页模糊**：按需使用 Root 按钮开启桌面滑动信号并重启小米壁纸，可在页内查询小米壁纸进程回执。
   - **小白条优化**：可通过 Root 授予 `WRITE_SECURE_SETTINGS`（或手动执行 `adb shell pm grant io.maga.hyperos android.permission.WRITE_SECURE_SETTINGS`）；批量扫描会临时启用无障碍服务并显示前台通知，完成或取消后自动恢复原状态。
   - **通知优先级与重要程度**：确认权限与总开关已开启，随后重新进入系统设置中的单应用通知页或普通通知渠道页即可看到并调整「优先」与「重要程度」。仅处理主用户（user 0）及可配置、未关闭、未受保护的非默认非会话渠道，未知私有 API 不强行改写。
5. **「工具」页**：集中提供全部配置 JSON 导出/导入、系统组件（系统界面 / 设置 / 小米壁纸 / 桌面）Root 快捷重启以及权限与环境自检。

## 配置与备份

工具栏支持通过系统文件选择器导入/导出单个 JSON 文件（`format: MAGA`、`version: 1`，包含 `pageBlur`、`hyperBar`、`notifPriority` 三段，大小上限 2 MiB）：

- 导入前会展示内容预览；**覆盖**替换三段配置，**合并**保留本地壁纸与全局开关、已有手动小白条策略，扫描记录按时间择新，置顶包名取并集。
- 兼容直接导入旧版 `HyperBarOpt` 配置文件（包装格式或裸配置），不会清空另外两项设置。
- 备份不包含系统级渠道对象，导入不会批量改写系统渠道重要程度。

| 存储位置 | 用途 |
| --- | --- |
| 模块私有首选项 `maga_page_blur_prefs` | 桌面壁纸分页模糊配置（LSPosed 共享读取 + 定向广播同步） |
| `Settings.Global`：`maga_bar_config`、`maga_bar_runtime` | 小白条按应用策略与运行状态反馈 |
| `Settings.Secure`：`maga_notif_pin_enabled`、`maga_notif_importance_enabled` | 通知置顶与渠道重要程度修复开关（缺省开启） |
| `Settings.Secure`：`maga_notif_pin_v1` | 主用户置顶应用包名 JSON 数组 |

## 工程结构与构建

源码位于 `app/src/main/java/io/maga/hyperos/`：

- `MainActivity.kt` / `AboutActivity.kt`：三栏工具箱主壳（模块 / 工具 / 关于）、二级详情路由与返回栈
- `ui/`：共享设计语言 `MagaStyle`、可扩展模块注册表 `FeatureRegistry`、`ModulesPage`、`ToolsPage`、`AboutPage`、`HyperBarPanel` 与 `BackupActions`
- `pageblur/`：桌面分页模糊渲染、状态恢复策略与设置页
- `core/`、`detect/`、`scan/`、`tile/`：小白条配置、底栏特征检测、后台扫描与快捷磁贴
- `notif/`：通知优先级配置页、持久化存储与纯逻辑策略
- `xposed/`：LSPosed 统一入口 `MagaHookEntry` 及各系统进程 Hook 实现

构建依赖 JDK 17、Android SDK 35、AGP 8.6.1、Kotlin 1.9.24、Material 1.12.0。在仓库根目录执行：

```powershell
$env:JAVA_HOME = '<JDK17_PATH>'
$env:ANDROID_HOME = '<ANDROID_SDK_PATH>'
'sdk.dir=<ANDROID_SDK_PATH_WITH_FORWARD_SLASHES>' | Set-Content local.properties -Encoding ascii
.\gradlew.bat clean :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

Xposed API 82 仅参与编译，不打包进 APK。若未在用户 Gradle 配置中指定发布密钥（`MAGA_STORE_FILE`、`MAGA_STORE_PASSWORD`、`MAGA_KEY_ALIAS`、`MAGA_KEY_PASSWORD`），`assembleRelease` 将回退使用本机调试签名；切换签名构建前请先导出备份配置。

## 回滚与卸载

如需彻底回滚：

1. 在系统设置中按需还原测试渠道的重要程度，并在模块内取消置顶或关闭功能开关。
2. 在 LSPosed 中停用 MAGA 后重启设备。
3. 如需清理残留配置键，可执行 `adb shell settings delete secure maga_notif_pin_v1` 等命令移除对应键值（停用 Hook 不会自动还原已写入系统后端的渠道重要程度）。

## 许可

[DeaAnchora/MAGA](https://github.com/DeaAnchora/MAGA) · [MIT License](LICENSE)。桌面分页模糊 v1.4 与 HyperBarOpt v1.1.3 的源码及单元测试已整合入本仓库。
