# LocalSend Miuix

LocalSend 协议的 Android 原生重写客户端：与官方及第三方 LocalSend 客户端互通，提供 HyperOS（Miuix）与 ColorOS（coUI-Kit）两套界面皮肤，共用同一套业务状态、路由与设置持久化。

## 特性

- **设备发现**：多播 `224.0.0.167:53317` 搭配按白/黑名单过滤网卡的定向广播双向宣告；组播受限时以 `/24` 子网并发扫描兜底（32 并发、单探针 3 s）。
- **传输与安全**：默认启用 HTTPS；Ktor 嵌入式服务端在纯 HTTP 下使用 CIO，HTTPS 下切换至 Netty 并挂载启动时生成的自签名证书（10 年有效期），本机指纹即证书 SHA-256，出站按对端指纹固定校验，并支持接收端 PIN 保护与请求限流。
- **内容来源**：支持系统分享（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）与「打开方式」（`ACTION_VIEW`）、文件与整文件夹递归选择、媒体、已安装应用 APK、纯文本及剪贴板；待发队列展示图片、视频首帧与应用图标缩略图。
- **网页快传**：开启后将待发内容挂载到 `http(s)://<本机 IP>:<端口>/`（附二维码与多网卡地址切换），对端浏览器无需安装客户端即可在线预览（图片、音视频、文本与代码）、单文件或 ZIP 打包下载，以及拖拽或粘贴图片/文本回传。
- **通知与实时进度**：划分 5 个通知渠道（实时进度、接收、接收请求、发送、后台服务），接收请求采用高优先级提醒并支持通知栏直接接收或拒绝；Android 16 及以上接入原生 `Notification.ProgressStyle` 提升型常驻通知（状态栏胶囊与分段进度），低版本回退标准进度通知；通知权限仅首次启动申请一次，后续可在设置页查看状态并按需再次授权或跳转系统设置。
- **传输完整性与吞吐**：可选端到端 SHA-256 校验（经自定义扩展头承载，不改标准协议字段），摘要不一致时自动丢弃临时文件并判为失败，对端不支持时降级提示「未校验」，确认应答丢失时通过 `checksum-status` 自愈；接收端采用读写分离管道（`512 KiB` 分块、4 块缓冲），发送端 2 路并发上传，会话速率取全程累计平均（`200 ms` 节流快照），单文件行保留窗口平滑瞬时速率。
- **传输历史与更新**：支持传输历史本地 JSON 持久化（可在设置中开关）、分类筛选、详情查看、一键重发与清空；应用更新接入 GitHub Releases，进程级四态下载并在安装前校验字节数与摘要，失败按网络、校验、写盘分类提示。
- **外观与双语言**：支持 HyperOS 与 ColorOS 两套界面皮肤、6 种主题模式（跟随系统、浅色、深色、莫奈跟随系统、莫奈浅色、莫奈深色）及中英双语切换；两套皮肤均可在悬浮底栏与非悬浮底栏之间切换，HyperOS 皮肤另配备液态玻璃悬浮底栏、分段条与流光背景。

## 下载与安装

1. 前往 [GitHub Releases](https://github.com/137458/localsend-miuix/releases) 页面下载最新的 `.apk` 正式安装包。
2. 在 Android 设备上直接安装（如需安装未知来源应用，按系统提示授权即可）。
3. 升级说明：自 `v1.24.0` 起沿用同一应用签名（证书 SHA-256 `48fba404bc562e7287a90a2f932cbdb0a54141b8e642ee5489f4f681d3434909`），`v1.24.0` 及以后版本可直接覆盖安装；从 `v1.23.0` 及更早版本升级需先卸载旧版，卸载会清除应用本地数据。

## 系统要求

- Android 12（API 31）及以上。
- 实时通知胶囊与原生分段进度样式需 Android 16（API 36）及以上系统与相应系统授权；ColorOS 皮肤部分原生组件依赖 Android 14（API 34）及以上，Android 12–13 自动使用同模块内的平替实现。

## 页面结构

| 页面 | 关键实现 | 职责 |
|---|---|---|
| 主架构 | `MiuixTheme` / `CouiSkinTheme`、`NavDisplay`、`LiquidGlassBottomBar` / `CouiSkinNavigationBar` | 在 `ui/App.kt` 根部按 `UiSkin` 切换皮肤；底部三页（首页、传输历史、设置）与全局弹窗宿主 |
| 首页 | `TopAppBar`、`SectionCard`、`PullToRefresh`、`TransferSessionCard` | 本机名称与 IP、接收中会话与实时进度、待发送队列、快速选择、收藏设备、附近设备；下拉刷新与子网扫描 |
| 传输历史 | `LiquidGlassSegmentedBar` / `SegmentedControl`（`CouiPlainFilterTabs`）、`HistoryStore` | 全部 / 接收 / 发送筛选，卡片增删动效，详情含文本内容与文件列表，重新发送与二次确认清空 |
| 设置 | `ArrowPreference`、`SwitchPreference`、`WindowDropdownPreference` / `Coui*` 设置组件 | 通用（别名、语言、设备类型、主题、皮肤、通知状态）、接收、网络与安全（端口、HTTPS、PIN、指纹）、高级网络（白/黑名单、组播、超时）、关于 |
| 软件更新 | `BgEffectBackground`、`MarkdownText`、`UpdateDialog` / `CouiUpdateScreen` | 检查 Releases、Markdown 更新日志、进程级四态下载与安装、忽略此版本、HyperOS 3 流光开关 |
| 弹窗体系 | `WindowDialog` / `WindowBottomSheet`、`Coui*` 弹窗 | 改名、端口、手动 IP、纯文本发送、PIN、证书指纹、接收请求、添加内容、APK 选择器、历史详情、网页快传 |

ColorOS 皮肤位于 `app/src/main/java/org/localsend/miuix/ui/coui/`，完整覆盖首页、传输历史、设置、软件更新四页与全套弹窗；业务状态与协议逻辑与 HyperOS 皮肤完全共享。

## 协议兼容与扩展

| 能力 | 实现 | 备注 |
|---|---|---|
| 发现 | 多播与广播宣告、`/api/localsend/v2/register` 回执、子网扫描 | 忽略本机自发宣告；收到对端 announce 直接登记 |
| 元信息 | `/api/localsend/v2/info`，兼容 `/api/localsend/v1/info` | 协议版本 `2.2` |
| 发送 | `prepare-upload`、`upload`、`cancel` | 支持 PIN 校验、限流与逐项选择接收 |
| 接收 | `prepare-download`、`download`、`download-zip` | 支持逐文件下载与整包 ZIP 下载 |
| 网页快传 | `GET /` 返回本地渲染的 HTML | 支持在线预览、下载、拖拽与剪贴板上传，对端无需安装应用 |
| 校验扩展 | `X-Localsend-Miuix-Checksum`（`1` 仅回报、`2` 回报并暂存待确认）、`X-Localsend-Miuix-Sha256`、`X-Localsend-Miuix-Pending`、`X-Localsend-Miuix-Checksum-State`、`/api/localsend/v2/checksum-commit`、`checksum-reject`、`checksum-status` | 私有扩展不修改标准协议字段；待确认暂存 60 s，结果保留 5 min |

## 已知限制

- **入站不启用双向 TLS**：HTTPS 监听端不要求客户端证书，`/register` 仅信任请求体声明的指纹；原因是 Ktor Netty 的 `sslConnector` 没有读取客户端证书的入口，且强制客户端证书会让未携带证书的旧版与第三方客户端直接握手失败。出站方向仍按对端指纹固定校验证书。
- **跨网段不可自动发现**：多播与子网扫描都限定在本机所在子网，跨网段设备需通过手动输入 IP 连接。
- **系统版本差异**：Android 16 之前仅提供标准进度通知，不提供原生提升型焦点胶囊；Android 12–13 下的 ColorOS 皮肤使用同文件平替控件，视觉与 Android 14 及以上原语存在差异。
- **端到端校验范围**：`X-Localsend-Miuix-*` 摘要校验扩展仅在两端均为本应用时生效，与官方或第三方客户端传输时提示「未校验」。

---

## 源码构建（面向开发者）

构建环境要求：JDK 21、Android SDK Platform 37.2（`compileSdk = 37.2`、`targetSdk = 35`、`minSdk = 31`）、Gradle 9.6.1、Android Gradle Plugin 9.2.1。

```bash
./gradlew assembleDebug        # 构建调试包（app/build/outputs/apk/debug/app-debug.apk）
./gradlew testDebugUnitTest    # 运行全部单元测试
./gradlew ktlintCheck          # 代码风格检查（ignoreFailures = false）
./gradlew :app:lintDebug       # 运行 Android Lint
```

## 目录结构

| 路径 | 内容 |
|---|---|
| `app/src/main/java/org/localsend/miuix/core/` | 协议常量、JSON 编解码与文件存储基类 |
| `app/src/main/java/org/localsend/miuix/discovery/` | 附近设备目录与收藏设备持久化 |
| `app/src/main/java/org/localsend/miuix/history/` | 传输历史记录持久化 |
| `app/src/main/java/org/localsend/miuix/manager/` | 传输会话编排、设置映射、已安装应用索引与更新入口 |
| `app/src/main/java/org/localsend/miuix/model/` | 设置、设备、会话、文件、路由与皮肤数据模型 |
| `app/src/main/java/org/localsend/miuix/network/` | 设备发现、HTTP/HTTPS 服务端与客户端、TLS 证书与指纹绑定、限流、网页渲染 |
| `app/src/main/java/org/localsend/miuix/notification/` | 通知渠道管理、提升型实时通知适配、权限策略与动作广播接收 |
| `app/src/main/java/org/localsend/miuix/service/` | 传输前台保活服务 |
| `app/src/main/java/org/localsend/miuix/transfer/` | 读写分离管道、速率计算、剩余时间估算与上传完整性校验 |
| `app/src/main/java/org/localsend/miuix/ui/` | 主界面框架、HyperOS 皮肤页面、共享组件、动效与流光背景 |
| `app/src/main/java/org/localsend/miuix/ui/coui/` | ColorOS 皮肤主题桥接、页面、组件与弹窗 |
| `app/src/main/java/org/localsend/miuix/updates/` | GitHub Releases 下载状态机、安装包摘要与完整性校验 |
| `app/src/main/java/org/localsend/miuix/util/` | 接收策略、多语言、网络过滤、保存路径、SHA-256 与缩略图工具 |
| `app/src/main/java/org/localsend/miuix/webshare/` | 网页快传多语言文案生成 |
| `app/src/test/java/org/localsend/miuix/` | 55 个单元测试文件，覆盖协议一致性、校验、速率、皮肤与权限策略 |

## 许可

本项目基于 [Apache License 2.0](LICENSE) 开源（[协议原文](https://www.apache.org/licenses/LICENSE-2.0)）。
