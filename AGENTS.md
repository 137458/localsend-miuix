# localsend-miuix 工程约束

本文件是本仓库唯一的工程约束入口，面向协作者说明验证口径、架构分工、协议对齐、网络传输、通知适配、皮肤回退边界与文档提交规则。改动前先阅读对应章节。

## 验证口径

构建环境：

- JDK 21（`jvmTarget = JVM_21`、`sourceCompatibility` 与 `targetCompatibility = 21`）
- Android SDK Platform 37.2（`compileSdk = 37.2`、`targetSdk = 35`、`minSdk = 31`）
- Gradle 9.6.1、Android Gradle Plugin 9.5.3

每次代码改动完成后，以下四条命令必须全部通过：

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew ktlintCheck
./gradlew :app:lintDebug
```

`app/build.gradle.kts` 中 `ktlint.ignoreFailures = false`，格式违规直接导致构建失败，不做人工豁免。发版时额外执行 `./gradlew assembleRelease`，仅上传使用正式密钥签名、经过 R8 混淆与资源压缩的 Release APK。

## 架构分工

- **状态与持久化单一入口**：业务状态与设置持久化集中在 `manager/LocalSendManager.kt` 与 `manager/SettingsMapping.kt`。界面层只读投影，不另存状态副本。
- **皮肤与样式枚举**：皮肤分派仅在 `ui/App.kt` 根部按 `model/UiSkin.kt` 的 `UiSkin` 执行，两套皮肤共用业务状态、路由与设置持久化，切换皮肤仅替换视图层。皮肤与底栏样式持久化序号统一分别经 `UiSkin.fromIndex()` 与 `model/BottomBarStyle.kt` 的 `BottomBarStyle.fromIndex()` 映射，避免裸整数越界或魔法数散落。
- **接收策略单一入口**：自动接收判定仅在 `util/AcceptPolicy.kt` 的 `AcceptPolicy.shouldAutoAccept()`。普通设备与网页快传回传共用该策略，不另设网页专用配置。

## 协议对齐

- 本仓库是官方 LocalSend 客户端的 Android 重写实现，协议行为以官方 Flutter 实现为准：`E:\project\references\localsend-reference`（v1.18.2 / `1.18.2+64`）。
- 协议常量集中在 `app/src/main/java/org/localsend/miuix/core/Constants.kt`：多播地址 `224.0.0.167`、默认端口 `53317`、协议版本 `2.2` 与 `/api/localsend/v2/*` 路由。
- 协议交互同时兼容官方客户端与第三方实现。私有扩展仅出现在 `X-Localsend-Miuix-*` 请求与响应头，以及 `checksum-commit`、`checksum-reject`、`checksum-status` 路由上，标准字段语义保持不变。
- 校验扩展语义：`ChecksumHeaders.REQUEST` 为 `1` 时仅回报摘要，为 `2` 时回报并暂存待确认。待确认条目 60 s 过期（`PENDING_TTL_MS`），确认结果保留 5 min（`RESOLUTION_TTL_MS`）。确认接口幂等，`checksum-status` 供发送方在超时后自愈查询。
- 入站不启用 mTLS 是既定取舍：Ktor Netty 的 `sslConnector` 没有读取客户端证书的入口，强制客户端证书会导致未携带证书的对端握手失败。该取舍在文档层说明，`register` 不补请求体指纹校验。

## 网络与 TLS

- 新安装默认启用 HTTPS（`AppSettings.useHttps = true`）。服务端按协议分流：纯 HTTP 使用 CIO，HTTPS 使用 Netty（CIO 服务端不支持 TLS）。
- 自签名证书在启动时生成并持久化，有效期 10 年。本机指纹为证书 SHA-256，发送方向按对端指纹固定校验。
- `network/SslHelper.kt` 中 `SslHelper` 与 `FingerprintTrust` 均只在 `TlsStore.getKeyManagers()` 非空后才缓存 `SSLContext`，且仅在对应 `SSLContext` 已成功缓存后才同步缓存 `SSLSocketFactory`。提前缓存会冻结空密钥管理器，导致先走纯 HTTP 后客户端证书失效。
- 服务端启动失败（`boundPort <= 0`）时，监听端口状态必须归零。
- 证书重生成与服务端重启共用 `LocalSendManager.serverRestartMutex`；启用 HTTPS 且存在活跃接收会话时，拒绝重生成证书，与修改端口和 HTTPS 开关保持同一保护口径。
- 向离线收藏设备发送与历史记录一键重发时，均先经 `probeAndTrustDevice()` 主动探测对端最新协议与证书指纹，再钉选指纹发起上传。

## 传输与吞吐

- 接收写盘走 `transfer/UploadPipe.kt` 的读写分离管道（`RECEIVE_CHUNK_SIZE = 512 KiB`、`RECEIVE_QUEUE_DEPTH = 4`），写盘停顿不阻塞收包。
- 发送并发上限为 `LocalSendManager.SEND_CONCURRENCY = 2`，文件之间不插固定延时。
- 发送会话结束后经 `transfer/PendingSendQueue.kt` 结算待发送列表：仅移除已成功传输的条目，失败或取消项保留以便重试。
- 速率口径：会话卡片与通知使用全程累计平均；单文件行使用 `transfer/TransferRateMeter.kt` 的窗口平滑瞬时值。进度快照按 `SNAPSHOT_PUBLISH_INTERVAL_MS = 200` 节流发布，并发流的瞬时值不相加。
- 传输模型的可变字段（进度、状态、速率）需标注 `@Volatile`：网络协程写，界面线程读。
- 发现侧子网扫描并发固定为 `Dispatchers.IO.limitedParallelism(32)`，单探针 `SCAN_PROBE_TIMEOUT_MS = 3000`。修改这两个常数需同步更新 `ScanProgressReporter` 的进度口径。

## 通知

- 通知渠道属性创建后不可修改。变更音效、震动、重要性或锁屏可见性时需更换渠道 ID，并在创建后删除旧 ID。当前接收请求使用 `localsend_receive_request_v3`，接收、发送与实时进度分别使用 `localsend_receive_v2`、`localsend_send_v2` 与 `localsend_live_channel_v2`；启动时清理对应的旧渠道。传输详情默认使用 `VISIBILITY_PRIVATE`，锁屏不公开文件名与文本内容。
- 悬浮横幅由渠道重要性决定。接收请求固定使用 `CHANNEL_RECEIVE_REQUEST`（`IMPORTANCE_HIGH`），进度类通知使用低优先级渠道保持静默。`setPriority` 对渠道通知无运行时效果。
- 实时通知与提升型常驻通知统一走 `notification/LiveUpdatesCompat.kt` 的 `SDK_INT` 分派：Android 16 及以上使用原生 `Notification.ProgressStyle`，低版本使用 `NotificationCompat`。调用点直接复用该入口，不自行分支。
- `AndroidManifest.xml` 保留 `POST_PROMOTED_NOTIFICATIONS`，系统实时通知授权页依赖该声明。API 36.0 经通知 extras 写入 `android.requestPromotedOngoing`，API 36.1 及以上调用 `setRequestPromotedOngoing(true)`。
- 实时通知最低 API 门槛统一引用 `NotificationPermissionPolicy.PROMOTED_NOTIFICATIONS_MIN_SDK`（`36`），`canPostPromotedNotifications()` 自 API 36.0 起可用。
- `POST_NOTIFICATIONS` 仅在首次启动询问一次，并写入 `PreferenceKeys.KEY_NOTIFICATION_ASKED`。其余场景由设置页入口经 `notification/NotificationPermissionPolicy.kt` 的纯函数判定：`entryAction()` 决定「再问一次」或「直达系统设置」；`settingsTarget()` 仅在应用总通知已开启、系统提供权限页且实时通知尚未开启时返回 `PROMOTION`，其余返回 `APP`，避免总通知关闭时误跳实时通知子页。该对象保持无 Android 依赖，由 `NotificationPermissionPolicyTest` 覆盖。
- 通知动作统一走 `notification/TransferActionReceiver.kt` 与 `core/Constants.kt` 中 `AppActions` 的 `ACTION_*` 常量，不新增隐式广播。

## UI 与皮肤

- HyperOS 皮肤（`ui/screen/`、`ui/component/`）仅使用 Miuix 原件（`top.yukonga.miuix.kmp.*`）。
- ColorOS 皮肤（`ui/coui/`）仅使用 coUI-Kit 原语（`com.itos.coui.*`），库能力缺口按下方回退边界处理。
- `ui/coui/theme/CouiSkinTheme.kt` 是唯一主题桥接点：将 `MiuixTheme.colorScheme` 与 `textStyles` 映射到 `CouiColorScheme` 与 `CouiTypography`。`ui/coui/` 其余代码经该桥接取色，危险色统一调用 `couiDangerColor()`。

## coUI 回退边界

当前依赖 `com.github.itoseo.coui-kit:coui:17.0.4-alpha1`，库中部分原语要求 API 34，而模块 `minSdk = 31`。统一采用「`SDK_INT` 分派 + 同文件低版本平替」，不为使用库抬高 `minSdk`。

- **面板与加载提示**：传输面板统一复用 `rememberCouiDialogPlacement()`，窗口宽度达到 600 dp 时居中。子网扫描与应用列表加载使用库 `LoadingIndicator`。
- **TopAppBar 按钮组**（`ui/coui/component/CouiCommonComponents.kt`，`COUI_TOP_BAR_BUTTON_MIN_SDK = 34`）：API 34 及以上使用 `TopAppBarButtonGroup` 与 `TopAppBarButton`，低版本使用 `CouiIconAction` 与紧凑 `Row`。
- **导航栏**（`ui/coui/component/CouiSkinNavigationBar.kt`，`COUI_FLOATING_NAV_BAR_MIN_SDK = 34`）：悬浮样式在 API 34 及以上使用库 `NavigationBar`，低版本使用同文件 `CouiPlainNavigationBar`；库无非悬浮底栏原语，非悬浮样式统一使用同文件 `CouiDockedNavigationBar`。非悬浮底栏仅消费 `navigationBars` 与 `displayCutout` 的水平与底部 inset，避免软键盘弹出时被 `ime` 顶起。
- **分段控件**（`ui/coui/page/CouiHistoryScreen.kt`，`COUI_SEGMENTED_CONTROL_MIN_SDK = 34`）：API 34 及以上使用 `SegmentedControl`，低版本使用 `CouiPlainFilterTabs`。
- **命中区**：库原语视觉尺寸小于触控目标。图标按钮统一使用 `CouiMinTouchTargetSize = 48.dp` 与 `Modifier.couiMinTouchTarget()`（视觉圆钮 40 dp，命中区 48 dp）。
- **触感与凝光**：在用户操作回调中触发系统触感，避免与库内置反馈重复。自绘控件经 `Modifier.couiSpotlight()` 接入跟手光，API 33 以下保留按压反馈。非悬浮底栏在 API 34 及以上从正文采样，渲染器不可用时回退至纯色背景。
- **数量角标**：库没有 Badge 原语，角标自绘，统一使用 `CouiCountBadge`、`CouiBadgedIcon` 与 `CouiIncomingBadgeAction`。语义色走 accent，危险红仅用于危险操作。
- **文本输入**：库 `InputDialog` 未暴露键盘类型槽位。数字键盘、多行或带附加内容的输入统一使用 `CouiTextInputDialog`（`ui/coui/dialog/CouiDeviceAndInputDialogs.kt`，`keyboardType` 参数与 `CouiDialogTextField`）。
- **嵌套 Scaffold**：`ui/coui/` 内嵌在底栏之上的页面显式传 `windowInsets = WindowInsets(0, 0, 0, 0)`，避免重复消费系统栏 inset。独立顶层路由（`CouiUpdateScreen`）保留默认 insets。
- **其余原语**：优先使用库实现，包括 `Switch`、`RadioButton`、`Checkbox`、`Menu`、`couiVerticalScroll` 与 `rememberCouiOverscrollEffect`。

## 文档与提交

- 活文档只有 `README.md`、本文件与 `CHANGELOG.md`。能力边界与约束写入本文件，仓库不保留时点调研报告、代码审查报告与实施计划。
- `README.md` 面向用户：功能、安装、使用、协议兼容与已知限制；本文件面向协作者：口径与约束。两者不互相复制。
- `CHANGELOG.md` 仅在顶部「未发布」或新版本区块维护，历史版本区块保持不变；文档修正不单独开版本条目。写法面向用户感知，不写类名与内部实现细节。
- 中文文档遵循中英文与数字之间加空格、路径与命令使用反引号、标题层级不跳级、不使用 Emoji。
- 提交信息使用 Conventional Commits 中文描述，不带 Emoji。一个逻辑变更一个提交，仅 `git add` 实际改动路径。
