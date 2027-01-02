<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="108" alt="Arch for Android Icon" />
</p>

<h1 align="center">Arch for Android</h1>

<p align="center">
  轻滑一下，即享桌面级标签页管理。<br />
  灵感源自 macOS 版 Arch 的轻量级原生 Android Arc 风格浏览器。
</p>

<p align="center">
  <a href="README.md">日本語</a> | <a href="README.en.md">English</a> | <strong>简体中文</strong>
</p>

<p align="center">
  <a href="https://github.com/tndd/arch-android/actions/workflows/build.yml"><img src="https://github.com/tndd/arch-android/actions/workflows/build.yml/badge.svg" alt="Build CI" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-17-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <a href="https://github.com/tndd/arch-android/releases"><img src="https://img.shields.io/badge/Release-latest-0A84FF?logo=github&logoColor=white" alt="Latest Release" /></a>
</p>

---

## 简介

**Arch for Android** 是一款基于 Android 系统 WebView 构建的 Arc 风格浏览器。  
从屏幕边缘向右滑动即可唤出侧边栏，在手机上流畅管理 **空间（Spaces）、收藏夹、暂存/固定标签页（Stock）、文件夹与命令栏**。

> **当前状态**：正式版（`1.0` / 包名：`ai.muse.archproto`）\
> **运行要求**：Android 8.0 (API 26) 及以上（实机验证设备：Galaxy Z Fold）

## 主要特性

- **Arc 风格侧边栏与空间管理**
  - 向右滑动唤出侧边栏，按空间整理标签页、收藏夹网格、固定/暂存标签页（Stock）与文件夹
- **命令栏（Arc 风格）**
  - 新建标签页或输入网址时，快速查看按空间分组的标签页列表与搜索建议
  - 在命令栏上从左向右滑动即可平滑返回上一个标签页
- **直观的拖放与滑动操作**
  - 长按标签页、文件夹或收藏后移动即可排序；直接移动则滚动列表。长按文件夹后不移动直接松开可打开编辑菜单
  - 支持在标签列表、收藏夹网格与 Stock 栏之间拖放移动
  - 在网页自身使用横向滑动的区域（图片浏览、横向列表等）优先交给网页；从屏幕左右边缘开始的滑动仍用于应用操作
  - 左/右滑动行即可固定、重命名或归档标签页
- **历史记录导航**
  - 滑动地址胶囊栏即可快速打开或关闭历史记录页面
  - 连续访问同一域名的记录合并为一行；点击展开，右滑删除
- **通行密钥（WebAuthn）支持**
  - 通过 `androidx.webkit` 与 Android Credential Manager 支持 WebView 内的通行密钥认证
- **广告拦截与深色模式**
  - 内置规则列表广告拦截（包括 Google 搜索的赞助广告），以及应用自带的网页深色模式（反转页面颜色），两者均可按网站切换
- **自适应图标（Adaptive Icon）**
  - 延续 macOS 版 Arch 的图标设计，并适配 Android 各启动器遮罩形状（圆形、圆角矩形等）

## 安装与更新

每次推送至 `main` 分支后，通过启动冒烟测试的 APK 会自动创建标签 `v1.1.N` 和正式 GitHub Release（N 为 v1.0.346 之后主线的第一父提交数，versionCode 为全部提交数），并发布 `arch-1.1.N.apk`。每个版本的 APK 都会保留，发布说明记录变更内容、APK 的 SHA256 和构建来源提交。

### 方式一：直接下载安装
1. 在手机上打开 [Releases 页面](https://github.com/tndd/arch-android/releases) 的最新版本（Latest）
2. 下载并点击 `arch-<版本>.apk` 直接安装（无需解压 ZIP）

### 方式二：使用 Obtainium 自动更新（推荐）
在 Android 应用 [Obtainium](https://github.com/ImranR98/Obtainium) 中添加本仓库地址（`https://github.com/tndd/arch-android`），即可接收新版本通知并一键覆盖更新。  
CI 使用共享 debug 密钥签名，覆盖安装时会完整保留原有应用数据。

> [!NOTE]
> 如果仓库为私有仓库，请在 Obtainium 设置中填入只读权限的 GitHub Personal Access Token (PAT)。

## 开发与构建

### 环境要求
- JDK 17
- Android SDK（`compileSdk 34` / `minSdk 26`）
- Gradle（使用项目自带的 `./gradlew`）

### 本地构建

```bash
./gradlew assembleDebug
```

产物位置：`app/build/outputs/apk/debug/app-debug.apk`

覆盖安装到模拟器或已连接设备：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### CI 与测试流水线

[.github/workflows/build.yml](.github/workflows/build.yml) 会在每次 push / PR 时自动执行。PR 只运行 `assemble`，其余任务在推送到 `main` 和手动运行时执行。合并前请在本地用 `bash scripts/run-local-tests.sh 1 Arch5021 测试名...` 运行与改动相关的仪器测试；全部测试在合并后由 CI 运行：

| 任务 | 说明 |
| :--- | :--- |
| `assemble` | 运行单元测试并一次性构建两个 APK，检查版本、签名和 SHA-256 |
| `instrumentation` | 在五个独立的 API 34 模拟器上分担全部仪器测试，检查安装包摘要、启动、测试 ID 和 JUnit 结果 |
| `build` | 汇总确认全部测试通过后上传已验证的 APK |
| `release` | 所有验证通过后才发布同一个签名 APK。PR 不触发发布，过时的 main 构建不会发布，重复运行也不会产生重复发布 |

> [!TIP]
> 对于无法启动 Gradle 守护进程的环境，仓库内还保留了备用手动构建脚本 [manual-build.sh](manual-build.sh)（`aapt2 → kotlinc → d8 → zipalign → apksigner`），详见脚本顶部注释。

## 项目结构

```text
app/src/main/
├── AndroidManifest.xml
├── java/ai/muse/archproto/
│   ├── MainActivity.kt                       # 启动、生命周期与返回操作
│   ├── MainActivity*.kt                      # 各界面的显示与交互（侧边栏、命令栏、设置、历史、拖拽等）
│   ├── UiParts.kt / ThemePalette.kt          # 通用组件、尺寸与配色
│   ├── BrowserState*.kt / StateStore.kt      # 标签页、空间、收藏夹与历史的状态和保存
│   ├── CommandSearch.kt                      # 命令栏搜索与建议引擎
│   ├── WebViewPoolManager.kt / Tab*Client.kt # WebView 管理与页面回调
│   ├── AdBlocker.kt / WebDarkModeEngine.kt   # 广告拦截与网页深色化
│   ├── Media*.kt / PipMediaController.kt     # 音视频后台播放与画中画
│   └── FaviconCache.kt                       # 站点图标获取与缓存
└── res/
    ├── drawable/            # Adaptive Icon 背景
    ├── mipmap-anydpi-v26/   # Adaptive Icon XML 定义
    └── mipmap-*/            # 各分辨率应用图标位图
```
