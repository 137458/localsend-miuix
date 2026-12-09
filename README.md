# LocalSend Miuix

LocalSend 协议的 Android 原生客户端。兼容官方与第三方 LocalSend 客户端。界面提供 HyperOS 与 ColorOS 两套皮肤。

## 特性

- 设备发现：多播宣告、定向广播与子网扫描同时工作。附近设备随宣告实时更新，下拉刷新会重新广播并扫描子网。
- 传输安全：默认启用 HTTPS，启动时生成并持久化自签名证书。本机指纹即证书 SHA-256，发送方向按对端指纹固定校验，接收方向支持 PIN 保护与请求限流。
- 内容来源：系统分享、打开方式、文件与文件夹递归选择、相册媒体、已安装应用、纯文本与剪贴板。待发送队列显示图片、视频首帧与应用图标缩略图。
- 网页快传：在浏览器中预览与下载待发内容，无需安装客户端。支持图片、音视频、文本与代码预览，单文件与整包 ZIP 下载，以及拖拽或粘贴回传。
- 传输完整性：可选端到端 SHA-256 校验，摘要不一致时丢弃临时文件并判定失败；对端不支持时提示「未校验」。
- 通知与实时进度：5 个通知渠道分别承载实时进度、接收、接收请求、发送与后台服务。接收请求以高优先级悬浮提醒，可直接在通知栏接收或拒绝。
- 传输历史：本地 JSON 持久化，支持全部、接收、发送筛选，详情查看，一键重发与清空。
- 外观与语言：HyperOS 与 ColorOS 两套皮肤、6 种主题模式、中英双语，两套皮肤均支持悬浮与非悬浮底栏。
- 应用更新：接入 GitHub Releases，支持检查、下载、校验与安装，可忽略指定版本。

## 下载与安装

1. 前往 [GitHub Releases](https://github.com/137458/localsend-miuix/releases) 下载最新的 `.apk`。
2. 在 Android 设备上安装。系统提示时允许安装未知来源应用。
3. 升级说明：自 `v1.24.0` 起沿用同一应用签名（证书 SHA-256 `48fba404bc562e7287a90a2f932cbdb0a54141b8e642ee5489f4f681d3434909`）。`v1.24.0` 及以后版本可直接覆盖安装；从 `v1.23.0` 及更早版本升级需先卸载旧版，卸载会清除本地数据。

## 系统要求

- Android 12（API 31）及以上。
- Android 16（API 36）及以上提供实时通知胶囊与原生分段进度。
- ColorOS 皮肤的部分原生组件需要 Android 14（API 34）及以上；Android 12 与 13 自动改用平替组件。

## 使用说明

| 页面 | 职责 |
|---|---|
| 首页 | 显示本机名称与地址、正在接收的会话、待发送内容、收藏设备与附近设备 |
| 传输历史 | 按全部、接收、发送筛选，查看详情、重发内容与清空记录 |
| 设置 | 通用、接收、网络与安全、高级网络、关于五组配置 |
| 软件更新 | 检查新版本、查看更新说明、下载并安装 |

主要流程：

- 发送：在首页添加文件、文件夹、媒体、应用或文本，选择附近设备或手动输入 IP，对端确认后开始传输。
- 接收：收到请求时选择接收或拒绝。开启快速保存后按策略自动接收。
- 网页快传：在首页打开「网页快传」，共享选中内容后用浏览器访问提示的地址，或扫描二维码。回传内容与普通设备共用同一接收策略。

## 协议兼容与扩展

| 能力 | 实现 | 说明 |
|---|---|---|
| 发现 | 多播与广播宣告、`/api/localsend/v2/register` 回执、子网扫描 | 忽略本机自发宣告，收到宣告直接登记 |
| 元信息 | `/api/localsend/v2/info`，兼容 `/api/localsend/v1/info` | 协议版本 `2.2` |
| 发送 | `prepare-upload`、`upload`、`cancel` | 支持 PIN 校验、限流与逐项确认 |
| 接收 | `prepare-download`、`download`、`download-zip` | 支持单文件下载与整包 ZIP 下载 |
| 网页快传 | `GET /` 返回本地渲染的页面 | 预览、下载、拖拽与粘贴上传 |
| 校验扩展 | `X-Localsend-Miuix-Checksum`、`X-Localsend-Miuix-Sha256`、`X-Localsend-Miuix-Pending`、`X-Localsend-Miuix-Checksum-State` 与 `checksum-commit`、`checksum-reject`、`checksum-status` 路由 | 私有扩展不改标准字段；待确认暂存 60 s，结果保留 5 min |

## 已知限制

- 入站不启用双向 TLS：HTTPS 监听不要求客户端证书，`register` 仅信任请求体声明的指纹。Ktor Netty 的 `sslConnector` 没有读取客户端证书的入口，强制客户端证书会让未携带证书的对端握手失败。发送方向仍按对端指纹校验证书。
- 跨网段不可自动发现：多播与子网扫描限定在本机所在子网，跨网段设备需手动输入 IP。
- 系统版本差异：Android 16 之前只有标准进度通知；Android 12 与 13 下的 ColorOS 皮肤使用同模块平替组件，视觉与 API 34 原语存在差异。
- 端到端校验范围：`X-Localsend-Miuix-*` 校验扩展仅在两端均为本应用时生效，与官方或第三方客户端传输时提示「未校验」。

## 许可

本项目基于 [Apache License 2.0](LICENSE) 开源，协议原文见 [Apache 官网](https://www.apache.org/licenses/LICENSE-2.0)。

## 源码构建

环境要求：

- JDK 21
- Android SDK Platform 37.2（`compileSdk = 37.2`、`targetSdk = 35`、`minSdk = 31`）
- Gradle 9.6.1
- Android Gradle Plugin 9.2.1

```bash
./gradlew assembleDebug        # 调试包：app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # 单元测试
./gradlew ktlintCheck          # 代码风格检查
./gradlew :app:lintDebug       # Android Lint
```

目录结构：

| 路径 | 内容 |
|---|---|
| `app/src/main/java/org/localsend/miuix/core/` | 协议常量、JSON 编解码与文件存储基类 |
| `app/src/main/java/org/localsend/miuix/discovery/` | 附近设备目录与收藏设备持久化 |
| `app/src/main/java/org/localsend/miuix/history/` | 传输历史持久化 |
| `app/src/main/java/org/localsend/miuix/manager/` | 传输会话编排、设置映射、已安装应用索引与更新入口 |
| `app/src/main/java/org/localsend/miuix/model/` | 设置、设备、会话、文件、路由与皮肤数据模型 |
| `app/src/main/java/org/localsend/miuix/network/` | 设备发现、HTTP 与 HTTPS 服务端及客户端、TLS 证书与指纹绑定、限流、网页渲染 |
| `app/src/main/java/org/localsend/miuix/notification/` | 通知渠道、实时通知适配、权限策略与动作接收 |
| `app/src/main/java/org/localsend/miuix/service/` | 传输前台保活服务 |
| `app/src/main/java/org/localsend/miuix/transfer/` | 读写分离管道、速率计算、剩余时间估算与上传完整性校验 |
| `app/src/main/java/org/localsend/miuix/ui/` | 主界面框架、HyperOS 皮肤页面、共享组件、动效与流光背景 |
| `app/src/main/java/org/localsend/miuix/ui/coui/` | ColorOS 皮肤主题桥接、页面、组件与弹窗 |
| `app/src/main/java/org/localsend/miuix/updates/` | GitHub Releases 下载状态机、安装包摘要与完整性校验 |
| `app/src/main/java/org/localsend/miuix/util/` | 接收策略、多语言、网络过滤、保存路径、SHA-256 与缩略图工具 |
| `app/src/main/java/org/localsend/miuix/webshare/` | 网页快传多语言文案 |
| `app/src/test/java/org/localsend/miuix/` | 55 个单元测试文件，覆盖协议一致性、校验、速率、皮肤与权限策略 |
