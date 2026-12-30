# MAGA — Make Android Great Again

面向小米 HyperOS 的一体化 LSPosed 增强模块，包名 `io.maga.hyperos`，版本 `1.7.0 (11)`。

本版新增第十二大模块 **「跨区互联与风险解除」**：集成原生 ARM64 虚表动态修补库 `libmaga_interconnect.so` 与多进程 Java/DEX 协同 Hook，无需硬编码偏移即可打通 HyperOS 国行与国际版之间的小米互联互通、妙享桌面及小米互传碰一碰，并提供独立可控的 **「禁用 MiTrustService 风险检测」** 开关以解除解锁/Root 设备的妙享投屏限制。现已覆盖桌面分页模糊、横竖屏独立壁纸、平板锁屏时钟位置、平板桌面增强、小白条优化、默认助理与识屏唤醒、通知优先级修复、状态栏信号电量合体、工具箱配色统一、无障碍状态隐匿、VPN 状态隐匿与跨区互联与风险解除十二大功能。通过「模块 / 工具 / 关于」三个页面管理功能、检查运行环境和备份配置。

- **主模块**：Android 14（API 34）及以上，LSPosed API 82+（兼容 LSPosed 1.9 / 1.10 与 2.x，不依赖已废弃的 `xposedsharedprefs`）。
- **平板桌面增强**：另需 ARM64、Android 15（API 35）及以上、KernelSU 和支持 API 3 的 Zygisk Next。配套模块针对 HyperOS 4 Pad 的系统桌面 `com.miui.home` 版本 `801030343`，不作为其他功能的前置条件。

## 实机验证环境

| 设备 | 系统 | Android | 系统桌面版本 |
| --- | --- | --- | --- |
| Xiaomi 17 Pro Max | HyperOS 4（`OS4.0.8.0.XPBCNXM`） | 17 | — |
| Xiaomi 14 | HyperOS 4 国际版（`OS4.0.2.0.XNCMIXM`） | 17 | — |
| Xiaomi Pad | HyperOS 4（`OS4.0.4.0.XAOCNXM`） | 17 | `801030343` |

桌面分页模糊、状态栏信号电量合体、工具箱配色统一、默认助理与识屏唤醒（含超级小爱后台精简）、无障碍状态隐匿、VPN 状态隐匿及跨区互联与风险解除已在上述国行/国际版手机、平板与国行 Windows 电脑跨端实机验证；横竖屏独立壁纸、平板锁屏时钟位置与平板桌面增强已在 HyperOS 4 平板上实机验证。不同 ROM 和系统应用版本的私有接口可能有差异，升级前请备份配置。

## 作用域与功能

| 功能 | LSPosed 作用域 | 用途 |
| --- | --- | --- |
| 桌面分页模糊 | `com.miui.miwallpaper`、`android` | 小米壁纸渲染与系统框架协同处理滑动和屏幕状态。 |
| 横竖屏独立壁纸 | `com.miui.miwallpaper` | 为竖屏和横屏分别设置桌面壁纸，提供 GLES 3.0 旋转过渡与 Direct Boot 开机直启预热。 |
| 平板锁屏时钟位置 | `com.android.systemui` | 在平板锁屏独立调节竖屏与横屏时钟位置，支持拖拽预览、九宫格预设与实时生效。 |
| 平板桌面增强 | `android` | 系统框架通过 WMS 与运行在 `com.miui.home` 中的配套模块联动。 |
| 小白条优化 | `android`、`com.android.systemui` | 按应用控制手势提示线及背景。 |
| 通知优先级与重要程度修复 | `com.android.settings`、`com.android.systemui` | 恢复设置入口，调整通知排序和状态栏显示。 |
| 工具箱配色统一 | `com.miui.securitycenter` | 统一视频工具箱、游戏工具箱与侧边栏材质（深色磨砂 / 液态毛玻璃）。 |
| 状态栏信号电量合体 | `com.android.systemui` | 将双卡蜂窝信号、网络制式/Wi-Fi 与环形电量合并为一枚紧凑图标，覆盖主状态栏、锁屏与控制中心。 |
| 默认助理与识屏唤醒 | `android` | 拦截电源键 0.5 秒长按、小白条长按与双击手势，改唤默认数字助理（如 Gemini）或 Google 圈选搜索，自动修复国行 `voice_interaction_service` 漂移，并提供可逆的一键超级小爱后台精简与默认助理护航。 |
| 无障碍状态隐匿 | `android` | 纯系统框架服务端按应用屏蔽无障碍服务、`UiAutomation` 标志、窗口连接、包查询与 `Settings.Secure` 无障碍键值，并针对 Android 17 ART 内联提供三层防线与 `deoptimizeMethod` 加固。 |
| VPN 状态隐匿 | `android` | 纯系统框架服务端按应用屏蔽 `ConnectivityService` / `VpnManagerService` 中的 `TRANSPORT_VPN` 与活跃 VPN 状态查询，无需向目标应用注入代码。 |
| 跨区互联与风险解除 | `com.xiaomi.mi_connect_service`、`com.milink.service`、`com.xiaomi.mirror`、`com.miui.mishare.connectivity`、`com.xiaomi.trustservice` | 通过 ARM64 原生 `libmicontinuity.so` 虚表修补与多进程 Java/DEX 拦截解除国行/国际版小米互联互通与互传碰一碰限制，并独立提供禁用 `MiTrustService` 风险检测。 |
| 模块自检 | `io.maga.hyperos` | 检测 MAGA 自身的 LSPosed 激活状态。 |

### 桌面分页模糊

可为 1–12 页桌面逐页选择清晰或模糊，支持「仅首页清晰」「全部模糊」「全部清晰」预设，以及超出配置页数时的默认策略。滑动时通过 GLES 实时插值，可调节模糊半径、过渡曲线和压暗强度。

竖屏时可开启「锁定壁纸防横移」，固定壁纸裁切位置。屏幕旋转后，分页过渡保持连续。锁屏、息屏和息屏显示（AOD）期间防止误触发模糊；解锁时与 VSync 同步渐入。

### 横竖屏独立壁纸

为平板等支持旋转桌面的设备分别设置竖屏与横屏壁纸，直接接管小米原生壁纸进程 `com.miui.miwallpaper` 的 OpenGL ES 3.0 渲染通道，无需独立后台常驻服务；画面静止时为 0 FPS，切入应用、锁屏或息屏后自动释放 GPU 资源。

- **旋转过渡动画**：内置「液态流光溶解」「柔焦旋流过渡」「静谧光晕渐变」「即时无动画」四种风格，可自定义过渡时长（350–1600 ms）、流动强度（20–160%）与柔焦峰值（20–150%）。
- **视口与分页模糊兼容**：适配 HyperOS `FLAG_SCALED` 视口裁切与原厂压暗/饱和度曲线，与桌面分页模糊协同渲染无黑屏或异常缩放。
- **开机直启预热**：本地缓存图与精简配置快照保存在壁纸进程的设备保护存储区（Direct Boot / DE），重启未解锁前即按当前方向优先解码预热，进桌面首帧即可显示模块壁纸。

### 平板锁屏时钟位置

允许在平板锁屏界面分别为竖屏和横屏自定义时钟位置，默认仅在平板宽度设备（`sw >= 600dp`）生效，可在面板中按需关闭限制。

- **交互预览与快捷定位**：内置按方向比例绘制的锁屏预览画布（可选显示已导入的横竖屏壁纸底图），支持手指直接拖拽并附带吸附辅助线与触感反馈、3×3 九宫格快捷预设，以及 X（`-45%`～`+45%`）和 Y（`-20%`～`+65%`）双向滑块微调。
- **双层同步与免重启生效**：通过布局偏移同步移动锁屏主时钟容器与前景日期/农历层，兼容 HyperOS 4 液态玻璃折射效果与原厂 Folme 过渡动画，保存后即时同步至 `com.android.systemui`，无需重启系统界面。

### 平板桌面增强

- **单应用图标**：从首帧起将桌面顶层的 1×1 单应用图标统一放大至与 1×1 文件夹相同的尺寸，可选择「保留完整应用名」或「隐藏应用名」。不影响文件夹内图标、底部常驻栏和小部件。修改大小或名称显示方式后，在下次桌面重新加载或屏幕旋转时生效。
- **文件夹占格**：双指捏合或长按桌面空白处进入编辑模式，直接拖动文件夹边角手柄调整占格，支持 1×1、2×1、1×2、2×2、4×2。未拖动的文件夹保持原状，不强制改为 4 格。
- **应用图标玻璃质感边框**：仅应用于已放大的桌面单应用图标，可选「磨砂微透」「文件夹玻璃框」或「精致玻璃描边」。更改后请重启桌面。
- **统一圆角大小**：统一大文件夹、小文件夹与桌面单应用图标的圆角半径，可在 10–36 dp 内调节，下次桌面重载或屏幕旋转时生效。

WMS 与 HYOS 均使用协议 v2。升级主模块时，请同时更新配套模块 `MAGA-Home-HYOS-v1.2.0.zip` 并重启设备。

### 小白条优化

支持按应用设置策略、无障碍底栏检测、批量扫描、结果筛选、全局回退、键盘恢复与快捷设置磁贴。批量扫描可暂停、继续或停止；扫描期间临时启用无障碍服务并显示前台通知，完成或取消后恢复原状态。

运行状态通过 `BOOT_COUNT` 会话校验与纯事件驱动写入同步，应用停留、锁屏及息屏期间零定时心跳写库；`SystemUI` 侧将配置、运行状态与导航模式监听彻底拆离并迁移至后台线程，避免重复反序列化完整应用扫描缓存。

### 通知优先级与重要程度修复

- **应用通知置顶**：在系统设置的单应用通知页开启「优先」，系统界面在同一通知分区内优先显示该应用的通知。
- **渠道重要程度**：在普通通知渠道页选择「紧急 / 高 / 中 / 低」。低优先级（`IMPORTANCE_MIN`）通知仅在下拉通知栏中显示卡片，状态栏隐藏图标。仅处理主用户下可编辑的普通渠道，不强制修改默认、会话、已关闭或受保护的渠道。

### 工具箱配色统一

深色磨砂模式使侧边栏应用条与视频、游戏工具箱的材质一致，可选择将普通侧边栏一并切换为深色磨砂。液态毛玻璃模式将视频与游戏工具箱的主卡片统一为侧边栏同款液态毛玻璃，普通侧边栏保留原有材质。

### 状态栏信号电量合体

整合双卡蜂窝信号、网络制式/Wi-Fi 与环形电量，默认关闭，须手动启用。提供四种风格（B1 镜像阶梯微柱、B2 同心弧形刻度、B3 渐进斜点 + 胶囊、B4 精工双层微胶囊）与两种外观比例（紧致椭圆 · A、宽幅大字 · C）。默认使用 B3、紧致椭圆、自适应配色和合并 Wi-Fi，也可切换常绿配色。

支持整体缩放（85–120%），并可对电量数字、网络制式 / Wi-Fi、电量环与信号图标分别独立调节粗细与大小，全部 8 项滑块均以默认视觉效果作为正中点 `100%`，并按需自动扩展画布防止边缘裁切。拖动时实时预览，保存后同步至主状态栏、锁屏和控制中心，无需重启。兼容超级岛：系统为超级岛隐藏原电量槽时，聚合图标随之隐藏。

### 默认助理与识屏唤醒

面向已将系统默认数字助理设为第三方助理（如 Google / Gemini）的 HyperOS 国行设备，默认全部关闭，须按需手动开启：

- **长按电源键 0.5 秒唤醒默认助理**：接管小米 `power_long_press` 唤醒小爱路径，改走系统默认数字助理浮层，保留 3 秒关机/重启菜单并吞掉抬手尾随事件。
- **长按小白条（及三键长按主页）识屏 / 助理**：拦截超级小爱识屏触发，可选「Google 圈选搜索（Circle to Search）」或「默认助理浮层（Gemini）」，自动同步手势识屏相关安全标志并采用兼容 Android 17 国行框架的 `showSessionForActiveService` 会话通道。
- **双击小白条唤醒**：拦截双击导航提示线小爱入口，可选「默认助理浮层（Gemini）」或「Google 圈选搜索」。
- **国行 `voice_interaction_service` 自动修复**：针对国行 HyperOS 重启后即使已设 Google 为默认助理仍将 `voice_interaction_service` 改回小爱的问题，提供事件驱动与启动/解锁自愈对齐，并在面板中展示当前同步状态与一键修复按钮。
- **一键精简超级小爱后台（可逆，需 Root）**：开启前自动保存所有相关包与设置键的原始快照，一键关闭语音唤醒键、移出 Doze 白名单、限制超级小爱及 `com.miui.voicetrigger` 等后台/自启并立即释放常驻进程（绝不卸载或冻结包，完整保留手势触发），同时为当前非小爱默认助理（如 Google）放行自启动与 Doze 白名单；关闭开关即按快照原样还原。

### 无障碍状态隐匿

面向需要同时使用无障碍/自动化工具（如 GKD、截屏助手）与严苛检测无障碍状态的银行/金融应用的场景，默认关闭，须按需勾选目标应用：

- **纯 `system_server` 服务端隐匿（零进程注入）**：仅复用 `android`（系统框架）作用域，**无需在 LSPosed 中勾选目标银行应用或设置存储**，不在目标应用进程内注入任何代码，避免触发银行反注入检测。
- **全通道覆盖与 Android 17 三层防线**：
  - 在 `AccessibilityManagerService`、`AccessibilityWindowManager`、`PackageManager/ComputerEngine` 与 `ContentProvider$Transport`（`SettingsProvider`）按调用方 UID 屏蔽无障碍服务、`UiAutomation` 标志、窗口访问连接、第三方无障碍服务查询、事件分发与快捷入口，并将 `Settings.Secure` 中的无障碍相关键值（含 `accessibility_enabled`、`enabled_accessibility_services`、`touch_exploration_enabled`、`com.xiaomi.aicr.ACCESSIBILITY_STATUS` 等）伪装为关闭状态且绕过全局代际缓存。
  - 针对 Android 17 ART 运行时 JIT 内联可能绕过单点 Hook 的问题，对全部关键方法及上游调用者启用 `XposedBridge.deoptimizeMethod`，并为 `getEnabledAccessibilityServiceList` 与 `addClient` 建立外层 `IAccessibilityManager$Stub.onTransact` + 中层 `AMS` + 内层 `AccessibilityUserState` / `UiAutomationManager` 三层独立兜底。
- **实时回执与便捷管理**：面板内置系统框架回执、实时拦截计数、应用搜索与勾选列表及「强停已勾选应用使其立即生效」快捷按钮；仅对选中应用隐藏，不影响无障碍工具在其他应用正常使用。

### VPN 状态隐匿

面向需要在开启传统系统 VPN（`VpnService` / `tun0`）时对指定应用屏蔽系统层 VPN 状态查询的场景，默认关闭，须按需勾选目标应用：

- **纯 `system_server` 服务端隐匿（零进程注入）**：仅复用 `android`（系统框架）作用域，拦截 `ConnectivityService` 与 `VpnManagerService`，按调用方 UID 清除 `NetworkCapabilities` 中的 `TRANSPORT_VPN` 并补回 `NET_CAPABILITY_NOT_VPN`、隐藏底层 VPN 网络与连接信息，且不干扰实际网络路由。
- **能力边界提示**：对于直接读取底层 `/proc/net/dev`、`/proc/net/route` 或 `netlink` 枚举 `tun0` 虚拟网卡的深度检测应用，建议搭配无 `tun0` 的内核级透明代理模块 [HyperTProxy](https://github.com/DeaAnchora/HyperTProxy) 使用。

### 跨区互联与风险解除

面向国行与国际版（Global / EEA 等）HyperOS 设备之间需要互相发现、跨端互联、妙享桌面投屏及小米互传碰一碰的场景，包含两个相互独立的开关，默认关闭：

- **跨区小米互联互通（含小米互传碰一碰）**：
  - **ARM64 原生虚表动态修补**：模块内置 16 KB 对齐、无 STL 依赖的 `libmaga_interconnect.so`，仅在 `com.xiaomi.mi_connect_service` 主进程加载，通过 ELF/RTTI 自动定位并修补 `libmicontinuity.so` 中 `DeviceModuleImpl`、`DeviceInfoImpl`、`MiDeviceBase` 三张虚表的 `GetBuildRegion()`（保持 `GetDeviceRegion()` 原值不变，兼容 Clang Machine Outliner 尾调用优化），避免硬编码偏移随 ROM 升级失效。
  - **多进程 Java 与 DEX 协同拦截**：在 `com.xiaomi.mi_connect_service`、`com.milink.service`、`com.xiaomi.mirror` 与 `com.miui.mishare.connectivity` 同步处理 `ro.miui.build.region`、`DevRepoNative.getStringProperty`、`addServiceInfo` 的 `skuOpen` 标志位、`NfcTransportReceiver` 及动态 DEX 扫描定位的 `MIShareGlobal` 碰一碰白名单；支持「自动翻转 / 伪装国行 (`cn`) / 伪装国际 (`global`)」三种模式，并可独立开关互传碰一碰放行。
  - **部署建议**：跨区设备间只需在**单侧**开启跨区互联（通常在国际版设备上开启自动翻转伪装为 `cn`），请勿在国行与国际版两端同时开启翻转；若国行对端设备此前已运行过互联服务，其 `com.xiaomi.mirror` 内存缓存可能残留旧地区判定结果，强停一次对端 `com.xiaomi.mirror` 或重启对端设备即可立即显示。
- **禁用 MiTrustService 风险检测（国行 / 国际版通用）**：
  - 在 `com.xiaomi.trustservice` 服务端建立 `IMiDeviceStatusService$Stub.onTransact` + `remoteService.onBind` 双层拦截，并在 `com.xiaomi.mirror` 与 `com.milink.service` 客户端提供 DEX 扫描兜底，将设备风险等级 `1`（高风险）映射为 `4`（安全），不触碰生物识别、密钥库或支付认证服务。
  - **解锁设备双向投屏建议**：国际版设备开启「跨区小米互联互通」+「禁用 MiTrustService 风险检测」；已解锁的国行设备保持跨区开关关闭、仅开启「禁用 MiTrustService 风险检测」，即可双向使用妙享桌面与投屏。
- **状态自检与一键重载**：面板提供本机真实 `ro.miui.build.region` 展示、5 个目标进程实时回执（含原生 `vtable` 修补计数与 `trustL1` 命中状态）以及一键强停互联与信任服务按钮。

## 安装与使用

### 从独立模块迁移

先备份原配置，再在 LSPosed 中停用或卸载 `HyperOS-Page-Blur` 和 `HyperBarOpt`，避免重复 Hook 同一系统进程。安装 MAGA 后，可在「工具」中导入旧版 `HyperBarOpt` 备份。原 `HyperOS-Page-Blur` 用户请参照原设置重新配置分页与过渡参数。

### 主模块（LSPosed）

1. 从 [Releases](https://github.com/DeaAnchora/MAGA/releases) 下载并安装 `MAGA-v1.7.0-release.apk`。
2. 在 LSPosed 中启用 **MAGA**，勾选上表所列推荐作用域（如需使用跨区互联与风险解除，须勾选 `com.xiaomi.mi_connect_service`、`com.milink.service`、`com.xiaomi.mirror`、`com.miui.mishare.connectivity`、`com.xiaomi.trustservice`），重启设备。
3. 在「模块」页检查激活状态与权限。需要写入系统设置时，可通过 Root 授权，或执行 `adb shell pm grant io.maga.hyperos android.permission.WRITE_SECURE_SETTINGS`。
4. 进入相应功能页启用所需选项。若分页模糊未收到滑动信号，可在页面内开启滑动信号、重启小米壁纸并检查回执。通知功能开启后，请重新进入系统通知设置页。

### 平板配套模块（可选）

1. 核对平板系统、架构与桌面版本，确保主模块已勾选系统框架（`android`）。桌面进程由配套模块接入，无需额外勾选 `com.miui.home`。
2. 在 KernelSU 中安装并启用支持 API 3 的 Zygisk Next，再刷入同一发布页的 `MAGA-Home-HYOS-v1.2.0.zip`，重启设备。
3. 打开「模块 → 平板桌面」，确认 WMS 和 HYOS 均在线，并检查桌面版本支持状态。WMS 不可用时检查系统框架作用域；未收到 HYOS 心跳时检查配套模块及 Zygisk Next 是否启用。

## 配置与备份

「工具」页通过系统文件选择器导出或导入 JSON（`format: MAGA`、`version: 1`，上限 2 MiB）。`pageBlur` 保存壁纸分页模糊配置，`dualWallpaper` 保存横竖屏壁纸参数（不含图片文件），`lockscreenClock` 保存平板锁屏时钟偏移配置，`hyperBar` 包含小白条策略与平板桌面选项，`notifPriority` 保存通知开关及置顶应用列表，`toolboxTheme` 保存工具箱材质模式与普通侧边栏同步开关，`statusBarCluster` 保存状态栏合体的开关、样式和调节参数，`assistantShortcut` 保存默认助理与识屏唤醒及小爱后台精简开关，`accessibilityHide` 保存无障碍状态隐匿开关、策略与目标应用名单，`vpnHide` 保存 VPN 状态隐匿开关与目标应用名单，`interconnect` 保存跨区互联与 MiTrustService 风险解除开关及地区模式。

- 导入前可预览内容。「覆盖」替换对应配置；「合并」保留本地壁纸与全局开关，补充手动策略，按时间更新扫描记录，合并置顶应用、无障碍隐匿与 VPN 隐匿应用名单。横竖屏壁纸参数、锁屏时钟位置、工具箱、状态栏合体、默认助理与跨区互联配置仅在「覆盖」且备份包含对应段时更新；缺少对应段时保留本地配置（覆盖导入横竖屏壁纸参数时会保留本地已导入的图片版本）。
- 旧版 `HyperBarOpt` 备份支持封装格式和裸配置，不替换壁纸与通知配置。
- 备份不包含系统通知渠道对象。导入不会批量改写渠道重要程度。

| 存储位置 | 用途 |
| --- | --- |
| 模块私有首选项 `maga_page_blur_prefs`、`Settings.Global`（`maga_page_blur_config`、`maga_page_blur_lock_pan`）及壁纸进程 DE 缓存 `maga_page_blur/` | 桌面分页模糊配置与开机直启快照（通过 UID 鉴权 ContentProvider 与有序广播同步） |
| 模块私有首选项 `maga_dual_wallpaper_prefs`、`Settings.Global`（`maga_dual_wallpaper_config`）及壁纸进程 DE 缓存 `maga_dual_wp/` | 横竖屏独立壁纸配置、开机直启快照与本地壁纸缓存（通过 UID 鉴权 ContentProvider 与有序广播同步） |
| `Settings.Global`：`maga_lockscreen_clock_pos` | 平板锁屏时钟偏移配置（JSON） |
| `Settings.Global`：`maga_bar_config`、`maga_bar_runtime` | 应用策略、平板桌面配置及运行状态 |
| `Settings.Secure`：`maga_notif_pin_enabled`、`maga_notif_importance_enabled` | 通知置顶与渠道重要程度修复开关 |
| `Settings.Secure`：`maga_notif_pin_v1` | 按用户保存的置顶应用包名列表 |
| `Settings.Global`：`maga_toolbox_mode`、`maga_toolbox_normal_sidebar` | 工具箱材质模式及普通侧边栏同步开关 |
| `Settings.Global`：`maga_statusbar_cluster` | 状态栏合体配置（JSON） |
| `Settings.Global`：`maga_assistant_shortcut` | 默认助理与识屏唤醒配置（JSON） |
| `Settings.Global`：`maga_a11y_hide_config` | 无障碍状态隐匿开关、策略与目标应用名单（JSON） |
| `Settings.Global`：`maga_vpn_hide_config` | VPN 状态隐匿开关与目标应用名单（JSON） |
| `Settings.Global`：`maga_interconnect_config` | 跨区互联模式、互传碰一碰与 MiTrustService 风险解除配置（JSON） |

## 工程结构与构建

主模块源码位于 `app/src/main/java/io/maga/hyperos/`。`ui/` 管理功能注册与页面，`pageblur/`、`dualwallpaper/`、`lockclock/`、`home/`、`notif/`、`toolbox/`、`statusbar/`、`assistant/`、`a11yhide/`、`vpnhide/`、`interconnect/` 分别实现壁纸分页模糊、横竖屏独立壁纸、平板锁屏时钟位置、平板桌面、通知、工具箱配色统一、状态栏信号电量合体、默认助理与识屏唤醒、无障碍状态隐匿、VPN 状态隐匿及跨区互联与风险解除；`core/`、`detect/`、`scan/`、`tile/` 负责配置、检测、扫描与磁贴。LSPosed 统一入口为 `xposed/MagaHookEntry`。跨区互联的 ARM64 原生修补库位于 `app/src/main/cpp/interconnect/`；平板原生代码和安装模板分别位于 `hyos-home/src/`、`hyos-home/module/`。

### APK 与单元测试

准备 JDK 17、Android SDK 35、NDK `27.3.13750724` 与 CMake `3.22.1`，设置 `JAVA_HOME`、`ANDROID_HOME`。项目使用 AGP 8.6.1、Kotlin 1.9.24。在仓库根目录执行：

```powershell
.\gradlew.bat clean :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

APK 输出到 `app/build/outputs/apk/`。Xposed API 82 仅用于编译。生产签名通过用户 Gradle 属性 `MAGA_STORE_FILE`、`MAGA_STORE_PASSWORD`、`MAGA_KEY_ALIAS`、`MAGA_KEY_PASSWORD` 配置；未指定生产密钥时，Release 使用本地调试签名。切换签名前请先导出配置。

### 平板配套模块

在 Windows 上通过 SDK Manager 安装 NDK `27.3.13750724` 与 CMake `3.22.1`。在仓库根目录用 PowerShell 执行以下任一命令：

```powershell
# 默认读取 ANDROID_HOME，未设置时读取 ANDROID_SDK_ROOT
.\hyos-home\build_hyos_module.ps1

# 或显式指定 SDK 根目录
.\hyos-home\build_hyos_module.ps1 -Sdk '<ANDROID_SDK_PATH>'
```

脚本使用 Ninja 构建 ARM64 原生库，检查 `zn_module` 导出并生成 `dist/MAGA-Home-HYOS-v1.2.0.zip`。Zygisk Next API 3 所需的库位于包内 `lib/arm64-v8a.so`，不使用 `zygisk/` 目录。

## 回滚与卸载

1. 按需在系统设置中还原通知渠道重要程度，在 MAGA 中取消置顶并关闭功能。停用模块不会自动撤销已写入系统的渠道设置。
2. 如已安装平板配套模块，先在平板桌面页面重置选项，再在 KernelSU 中停用或卸载 MAGA Home HYOS。
3. 在 LSPosed 中停用 MAGA，重启设备。确认无需保留配置后再卸载应用。

## 许可与致谢

[DeaAnchora/MAGA](https://github.com/DeaAnchora/MAGA) · [MIT License](LICENSE)。原桌面分页模糊 v1.4 与 HyperBarOpt v1.1.3 的源码及单元测试已并入本仓库。跨区小米互联的 HyperOS 4 `libmicontinuity.so` RTTI 虚表识别思路参考了开源项目 [KOWX712/interconnectivity-unlocker](https://github.com/KOWX712/interconnectivity-unlocker)（MIT License）。
