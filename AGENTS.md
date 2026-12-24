# localsend-miuix — Agent 约束入口

本文件是本仓库唯一的工程约束入口。内容覆盖构建验证、架构分工、协议对齐、传输与通知、皮肤规则与提交要求。

改动前先读对应小节。

## 验证口径

环境要求：

- JDK 21（`jvmTarget = JVM_21`、`sourceCompatibility` / `targetCompatibility = 21`）
- Android SDK Platform 37.2（`compileSdk = 37.2`、`targetSdk = 35`、`minSdk = 31`）
- Gradle 9.6.1、Android Gradle Plugin 9.2.1

以下四条命令全部通过，改动才算完成：

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew ktlintCheck
./gradlew :app:lintDebug
```

`app/build.gradle.kts` 中 `ktlint.ignoreFailures = false`，格式不合规直接失败，不做人工豁免。

## 架构分工

- 业务状态与设置持久化只有一处：`manager/LocalSendManager.kt` 与 `manager/SettingsMapping.kt`。界面层只读投影，不另存副本。
- 皮肤分派只有一处：`ui/App.kt` 根部按 `model/UiSkin.kt` 的 `UiSkin` 决定。两套皮肤共用业务状态、路由与设置持久化，切换皮肤只替换视图层。
- 接收自动接受判定只有一处：`util/AcceptPolicy.kt` 的 `AcceptPolicy.shouldAutoAccept()`。普通设备与网页快传回传共用该策略，不另设网页专用配置。

## 协议对齐

- 本仓库是官方 LocalSend 客户端的 Android 重写实现，协议行为以官方 Flutter 实现为准：`E:\project\references\localsend-reference`（v1.18.2 / `1.18.2+64`）。
- 协议常量集中在 `app/src/main/java/org/localsend/miuix/core/Constants.kt`：多播地址 `224.0.0.167`、默认端口 `53317`、协议版本 `2.2` 与 `/api/localsend/v2/*` 路由。
- 协议交互同时兼容官方客户端与第三方实现。私有扩展只出现在 `X-Localsend-Miuix-*` 请求头与 `checksum-commit`、`checksum-reject`、`checksum-status` 路由上，标准字段语义保持不变。
- 校验扩展语义：`ChecksumHeaders.REQUEST` 为 `1` 时只回报摘要，为 `2` 时回报并暂存待确认。待确认条目 60 s 过期（`PENDING_TTL_MS`），确认结果保留 5 min（`RESOLUTION_TTL_MS`）。确认接口幂等，`checksum-status` 供发送方在超时后自愈查询。
- 入站不启用 mTLS 是既定取舍：Ktor Netty 的 `sslConnector` 没有读取客户端证书的入口，强制客户端证书会让未携带证书的对端握手失败。该取舍在文档层说明，`register` 不补请求体指纹校验。

## 网络与 TLS

- 新安装默认启用 HTTPS（`AppSettings.useHttps = true`）。服务端按协议分流：纯 HTTP 用 CIO，HTTPS 用 Netty，原因是 CIO 服务端不支持 TLS。
- 证书在启动时生成并持久化，有效期 10 年。本机指纹即证书 SHA-256，发送方向按对端指纹固定校验。
- `network/SslHelper.kt` 只在 `TlsStore.getKeyManagers()` 非空后缓存客户端 `SSLContext` 与 `SSLSocketFactory`。提前缓存会冻结空密钥管理器，导致后续客户端证书失效。
- 服务端启动失败时监听端口状态归零。证书重生成与服务端重启共用同一互斥锁。

## 传输与吞吐

- 接收写盘走 `transfer/UploadPipe.kt` 的读写分离管道（`RECEIVE_CHUNK_SIZE = 512 KiB`、`RECEIVE_QUEUE_DEPTH = 4`），写盘停顿不阻塞收包。
- 发送并发上限为 `LocalSendManager.SEND_CONCURRENCY = 2`，文件之间不插固定延时。
- 速率口径：会话卡片与通知用全程累计平均；单文件行用 `transfer/TransferRateMeter.kt` 的窗口平滑瞬时值。进度快照按 `SNAPSHOT_PUBLISH_INTERVAL_MS = 200` 节流发布，并发流的瞬时值不相加。
- 传输模型的可变字段（进度、状态、速率）加 `@Volatile`：网络协程写，界面线程读。
- 发现侧子网扫描并发固定为 `Dispatchers.IO.limitedParallelism(32)`，单探针 `SCAN_PROBE_TIMEOUT_MS = 3000`。改动这两个常数需同步更新 `ScanProgressReporter` 的进度口径。

## 通知

- 渠道属性创建后不可修改。改音效、震动或重要性时换新渠道 ID，并在创建后删除旧 ID：`localsend_receive_request_v2` 对应的旧渠道 `localsend_receive_request` 每次启动删除。
- 悬浮横幅由渠道重要性决定。接收请求固定用 `CHANNEL_RECEIVE_REQUEST`（`IMPORTANCE_HIGH`），进度类通知用低优先级渠道保持静默。`setPriority` 对渠道通知无运行时效果。
- 实时通知与提升型常驻通知统一走 `notification/LiveUpdatesCompat.kt` 的 `SDK_INT` 分派：Android 16 及以上用原生 `Notification.ProgressStyle`，低版本用 `NotificationCompat`。调用点直接用该入口，不自行分支。
- `AndroidManifest.xml` 保留 `POST_PROMOTED_NOTIFICATIONS`，系统实时通知授权页依赖该声明。API 36.0 经通知 extras 写入 `android.requestPromotedOngoing`，API 36.1 及以上调用 `setRequestPromotedOngoing(true)`。`canPostPromotedNotifications()` 从 API 36.0 起可用。
- `POST_NOTIFICATIONS` 只在首次启动询问一次，并写 `PreferenceKeys.KEY_NOTIFICATION_ASKED`。其余场景由设置页入口经 `notification/NotificationPermissionPolicy.kt` 判定返回「再问一次」或「直达系统设置」，并在总通知已开启且系统提供权限页时直达实时通知页。该对象保持无 Android 依赖的纯函数，由 `NotificationPermissionPolicyTest` 覆盖。
- 通知动作统一走 `notification/TransferActionReceiver.kt` 与 `core/Constants.kt` 中 `AppActions` 的 `ACTION_*` 常量，隐式广播不再新增。

## UI 与皮肤

- HyperOS 皮肤（`ui/screen/`、`ui/component/`）只用 Miuix 原件（`top.yukonga.miuix.kmp.*`）。
- ColorOS 皮肤（`ui/coui/`）只用 coUI-Kit 原语（`com.itos.coui.*`），库能力缺口按下面的回退规则处理。
- `ui/coui/theme/CouiSkinTheme.kt` 是唯一桥接点：将 `MiuixTheme.colorScheme` 与 `textStyles` 映射到 `CouiColorScheme` 与 `CouiTypography`。`ui/coui/` 其余代码经该桥接取色，危险色统一用 `couiDangerColor()`。

## coUI 回退边界

当前依赖 `com.github.itoseo.coui-kit:coui:0.0.1-alpha22`，库中部分原语要求 API 34，模块 `minSdk = 31`。处理方式固定为「`SDK_INT` 分派 + 同文件低版本平替」，不为使用库抬高 `minSdk`。

- TopAppBar 按钮组（`ui/coui/component/CouiCommonComponents.kt`，`COUI_TOP_BAR_BUTTON_MIN_SDK = 34`）：API 34 及以上用 `TopAppBarButtonGroup` 与 `TopAppBarButton`，低版本用 `CouiIconAction` 与紧凑 `Row`。
- 导航栏（`ui/coui/component/CouiSkinNavigationBar.kt`，`COUI_FLOATING_NAV_BAR_MIN_SDK = 34`）：悬浮样式在 API 34 及以上用库 `NavigationBar`，低版本用同文件 `CouiPlainNavigationBar`；库无非悬浮底栏原语，非悬浮样式统一用同文件 `CouiDockedNavigationBar`。
- 分段控件（`ui/coui/page/CouiHistoryScreen.kt`，`COUI_SEGMENTED_CONTROL_MIN_SDK = 34`）：API 34 及以上用 `SegmentedControl`，低版本用 `CouiPlainFilterTabs`。
- 命中区：库原语视觉尺寸小于触控目标。图标按钮统一用 `CouiMinTouchTargetSize = 48.dp` 与 `Modifier.couiMinTouchTarget()`，视觉圆钮 40 dp，命中区 48 dp。
- 数量角标：库没有 Badge 原语，角标自绘，统一用 `CouiCountBadge`、`CouiBadgedIcon`、`CouiIncomingBadgeAction`。语义色走 accent，危险红只用于危险操作。
- 文本输入：库 `InputDialog` 未暴露键盘类型槽位。数字键盘、多行或带附加内容的输入统一用 `CouiTextInputDialog`（`ui/coui/dialog/CouiDeviceAndInputDialogs.kt`，`keyboardType` 参数与 `CouiDialogTextField`）。
- 嵌套 Scaffold：`ui/coui/` 内嵌在底栏之上的页面显式传 `windowInsets = WindowInsets(0, 0, 0, 0)`，避免重复消费系统栏 inset。独立顶层路由（`CouiUpdateScreen`）保留默认 insets。
- 其余原语优先用库实现：`Switch`、`RadioButton`、`Checkbox`、`Menu`、`couiVerticalScroll`、`rememberCouiOverscrollEffect`。

## 文档与提交

- 活文档只有 `README.md`、本文件与 `CHANGELOG.md`。能力边界与约束写进本文件，仓库不保留时点调研报告、代码审查报告与实施计划。
- README 面向用户：功能、安装、使用、协议兼容与已知限制。本文件面向协作者：口径与约束。两者不互相复制。
- `CHANGELOG.md` 只向顶部「未发布」区块追加条目，历史版本区块保持不变，文档修正不单独开版本条目。写法面向用户感知，不写类名与内部实现细节。
- 中文文档遵循中英文与数字之间加空格、路径与命令用反引号、标题层级不跳级、不使用 Emoji。
- 提交信息用 Conventional Commits 中文描述，不带 Emoji。一个逻辑变更一个提交，只 `git add` 实际改动路径。
