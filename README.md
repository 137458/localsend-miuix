# LocalSend Miuix

LocalSend 协议的 Android 原生客户端，兼容官方及第三方 LocalSend 实现，提供 HyperOS 与 ColorOS 两套界面皮肤。

## 特性

- **设备发现**：融合多播宣告、定向广播与子网并发扫描。附近设备随宣告实时更新，下拉刷新触发重新广播与全网段探测。
- **传输安全**：新安装默认启用 HTTPS，启动时自动生成并持久化 10 年期自签名证书。本机指纹为证书 SHA-256，发送方向按对端指纹固定校验，接收方向支持 PIN 码保护与请求限流。
- **内容来源**：支持系统分享、打开方式、文件与文件夹递归选择、相册媒体、已安装应用提取、纯文本与剪贴板。待发送队列支持图片、视频首帧与应用图标缩略图预览。
- **网页快传**：无需对端安装客户端，通过浏览器预览与下载待发内容。支持图片、音视频、文本与代码在线预览，单文件与整包 ZIP 下载，以及拖拽或粘贴图片回传。
- **完整性校验**：大文件传输支持端到端 SHA-256 校验，摘要不一致时自动丢弃临时文件并标记失败；对端不支持校验扩展时提示「未校验」。
- **通知与实时进度**：按实时进度、接收、接收请求、发送与后台保活划分 5 个独立通知渠道。接收请求以高优先级悬浮提醒，可在通知栏直接接收或拒绝。
- **传输历史**：本地 JSON 持久化记录，支持全部、接收、发送筛选，详情查看、文件打开、一键重发与清空。
- **外观与语言**：支持 HyperOS 与 ColorOS 两套皮肤、6 种主题模式（含莫奈取色）、悬浮与非悬浮两种底栏样式，以及中英双语切换。
- **应用更新**：接入 GitHub Releases，支持后台下载、安装包摘要与体积校验、版本忽略与一键安装。

## 下载与安装

1. 前往 [GitHub Releases](https://github.com/137458/localsend-miuix/releases) 页面下载最新正式版 `.apk` 安装包。
2. 在 Android 设备上按系统提示允许安装未知来源应用，点击安装包完成安装。
3. **升级说明**：自 `v1.24.0` 起沿用同一应用签名（证书 SHA-256：`48fba404bc562e7287a90a2f932cbdb0a54141b8e642ee5489f4f681d3434909`）。`v1.24.0` 及以上版本可直接覆盖升级；从 `v1.23.0` 及更早版本升级需先卸载旧版，卸载会清除本地数据，请提前备份重要设置。

## 系统要求

- Android 12（API 31）及以上版本。
- 传输双方需处于同一局域网。
- 实时通知胶囊与原生分段进度条需 Android 16（API 36）及以上系统并开启对应系统授权。
- ColorOS 皮肤的部分原生组件需要 Android 14（API 34）及以上版本；Android 12 与 Android 13 会自动切换为低版本平替组件。

## 使用说明

| 页面 | 主要职责 |
|---|---|
| 首页 | 展示本机名称与地址、正在接收的会话、待发送队列、快捷选择、收藏设备与附近设备 |
| 传输历史 | 按全部、接收、发送筛选，查看传输详情、打开或重发文件、单条删除与清空记录 |
| 设置 | 通用、接收、网络与安全、高级网络、关于五组配置 |
| 软件更新 | 检查新版本、查看更新说明、后台下载与校验安装 |

核心操作流程：

- **发送**：在首页添加文件、文件夹、媒体、应用或文本，选择附近设备或手动输入目标 IP，对端确认后开始传输。发送结束后自动移除已成功项，失败项保留在队列中以便重试。
- **接收**：收到请求时可选择接收或拒绝；开启「快速保存」后按策略自动接收，也可限定仅对收藏设备自动接收。
- **网页快传**：在首页打开「网页快传」，共享已选内容后使用浏览器访问页面地址或扫描二维码。浏览器回传与普通设备共用同一接收策略。
- **收藏与重发**：常用设备可收藏置顶；向离线收藏设备发起发送或在历史记录中一键重发时，应用会自动探测对端最新协议与证书指纹。

## 协议兼容与扩展

| 能力 | 实现路径 | 说明 |
|---|---|---|
| 设备发现 | 多播与广播宣告、`/api/localsend/v2/register`、子网扫描 | 忽略本机自发宣告，收到宣告直接登记 |
| 设备信息 | `/api/localsend/v2/info`（兼容 `/api/localsend/v1/info`） | 协议版本 `2.2` |
| 发送传输 | `prepare-upload`、`upload`、`cancel` | 支持 PIN 校验、限流与逐项确认 |
| 接收下载 | `prepare-download`、`download`、`download-zip` | 支持单文件与整包 ZIP 下载 |
| 网页快传 | `GET /` | 返回本地渲染页面，支持预览、下载、拖拽与粘贴上传 |
| 校验扩展 | `X-Localsend-Miuix-*` 请求与响应头及 `checksum-commit`、`checksum-reject`、`checksum-status` | 仅使用私有扩展字段，不修改标准协议语义；待确认条目 60 s 过期，结果保留 5 min |

## 已知限制

- **入站不启用双向 TLS**：HTTPS 监听不强制要求客户端证书，`register` 仅信任请求体声明的指纹。发送方向仍按对端指纹严格校验证书。
- **跨网段不可自动发现**：多播与子网扫描仅覆盖本机所在子网，跨网段传输需手动输入目标 IP。
- **系统版本差异**：Android 16 之前仅展示标准进度通知；Android 12 与 Android 13 下的 ColorOS 皮肤使用同模块平替组件，视觉细节与 Android 14 及以上原生原语存在差异。
- **端到端校验范围**：`X-Localsend-Miuix-*` 校验扩展仅在收发双方均为本应用时生效，与官方或第三方客户端传输时显示「未校验」。

## 许可

本项目基于 [Apache License 2.0](LICENSE) 开源，协议全文见 [Apache 官网](https://www.apache.org/licenses/LICENSE-2.0)。

---

## 源码构建（可选，面向开发者）

环境要求：

- JDK 21
- Android SDK Platform 37.2（`compileSdk = 37.2`、`targetSdk = 35`、`minSdk = 31`）
- Gradle 9.6.1
- Android Gradle Plugin 9.5.3

常用命令：

```bash
./gradlew assembleDebug        # 构建调试包
./gradlew assembleRelease      # 构建混淆压缩后的正式包
./gradlew testDebugUnitTest    # 运行单元测试
./gradlew ktlintCheck          # 执行代码风格检查
./gradlew :app:lintDebug       # 执行 Android Lint
```

Release 包仅在完整配置 `LOCALSEND_RELEASE_STORE_FILE`、`LOCALSEND_RELEASE_STORE_PASSWORD`、`LOCALSEND_RELEASE_KEY_ALIAS` 与 `LOCALSEND_RELEASE_KEY_PASSWORD` 四个环境变量时签名。四项均未配置时生成未签名 APK，部分配置时构建失败，不会使用 Android 调试证书。发布或覆盖升级必须使用与既有版本相同的正式签名密钥。

目录结构：

| 路径 | 职责 |
|---|---|
| `app/src/main/java/org/localsend/miuix/core/` | 协议常量、JSON 编解码与文件存储基类 |
| `app/src/main/java/org/localsend/miuix/discovery/` | 附近设备目录与收藏设备持久化 |
| `app/src/main/java/org/localsend/miuix/history/` | 传输历史持久化 |
| `app/src/main/java/org/localsend/miuix/manager/` | 传输会话编排、设置映射、已安装应用索引与更新入口 |
| `app/src/main/java/org/localsend/miuix/model/` | 设置、设备、会话、文件、路由、皮肤与底栏样式数据模型 |
| `app/src/main/java/org/localsend/miuix/network/` | 设备发现、HTTP/HTTPS 服务端与客户端、TLS 证书与指纹绑定、限流与网页渲染 |
| `app/src/main/java/org/localsend/miuix/notification/` | 通知渠道、实时通知适配、权限策略与动作接收 |
| `app/src/main/java/org/localsend/miuix/service/` | 传输前台保活服务 |
| `app/src/main/java/org/localsend/miuix/transfer/` | 读写分离管道、待发送队列结算、速率计算、剩余时间估算与上传完整性校验 |
| `app/src/main/java/org/localsend/miuix/ui/` | 主界面框架、HyperOS 皮肤页面、共享组件、动效与流光背景 |
| `app/src/main/java/org/localsend/miuix/ui/coui/` | ColorOS 皮肤主题桥接、页面、组件与弹窗 |
| `app/src/main/java/org/localsend/miuix/updates/` | GitHub Releases 下载状态机、安装包摘要与完整性校验 |
| `app/src/main/java/org/localsend/miuix/util/` | 接收策略、多语言、网络过滤、保存路径、SHA-256 与缩略图工具 |
| `app/src/main/java/org/localsend/miuix/webshare/` | 网页快传多语言文案 |
| `app/src/test/java/org/localsend/miuix/` | 单元测试与回归测试，覆盖协议一致性、校验、队列结算、速率、皮肤与权限策略 |
