# 督客 Duko Agent for Android

[![License: MIT](https://img.shields.io/badge/License-MIT-red.svg)](./LICENSE)
[![Release](https://img.shields.io/badge/Release-v3.5.3-cf3e31)](https://github.com/xq5564/duko-agent/releases)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84)](./app/build.gradle)
[![Java](https://img.shields.io/badge/Java-17-ED8B00)](./app/build.gradle)

**督客 Duko（人设：「督可」）** 是一款运行在 Android 端侧的 **AI 个人执行官与自主智能体客户端**。  
采用 Gradle 单仓双渠道（**`direct` 极客版** / **`store` 商店版**）架构，集成了端侧 ARM64 Ubuntu Linux 沙箱、手机 GUI 视觉操控（VirtualDisplay 虚拟屏后台并发）、强督促番茄钟与 FSRS 智能错题本。

---

## APK 下载与双版本对比

前往 **[GitHub Releases](https://github.com/xq5564/duko-agent/releases/latest)** 下载最新预编译安装包：

| 特性 / 渠道 | 极客版 (`direct`) | 商店版 (`store`) |
| :--- | :---: | :---: |
| **安装包文件名** | [`Duko-Android-Direct-v3.5.3.apk`](https://github.com/xq5564/duko-agent/releases/download/v3.5.3/Duko-Android-Direct-v3.5.3.apk) | [`Duko-Android-Store-v3.5.3.apk`](https://github.com/xq5564/duko-agent/releases/download/v3.5.3/Duko-Android-Store-v3.5.3.apk) |
| **Application ID** | `com.duko.app.direct` | `com.duko.app` |
| **支持架构 (ABI)** | `arm64-v8a` | `arm64-v8a` / `armeabi-v7a` |
| **AI 对话、联网搜索与工具调用** | 支持 | 支持 |
| **专注番茄钟 & 待办拆解** | 支持 | 支持 |
| **FSRS 智能错题本 & KaTeX 公式渲染** | 支持 | 支持 |
| **手机 GUI 操控（无障碍 / 无线 ADB / 虚拟屏）** | 支持 | 支持 |
| **端侧 Ubuntu 24.04 (PRoot) Linux 沙箱** | **支持（免 Root）** | 移除（符合应用商店审核规范） |
| **应用内自更新器** | **支持** | 移除 |

---

## 核心能力亮点

1. **端侧免 Root Ubuntu 24.04 沙箱（极客版专属）**
   - 内置 `libproot.so` 与 `libandroid-shmem.so`，无需 Root 权限即可在手机本地挂载并运行 ARM64 Ubuntu 24.04 容器环境，直接执行 Shell / Python / CLI Agent 工具链。
2. **手机 GUI 智能体与虚拟屏并发操控 (`com.duko.app.phone`)**
   - **三级执行通道**：无障碍服务（`DukoA11yService`）+ 本机无线调试自配对（`AdbPairingService` / `DukoAdbManager`）+ Root 增强驱动。
   - **VirtualDisplay 后台虚拟屏（`VirtualDisplayDriver`）**：在独立虚拟显示器中启动并操控目标 App，不抢占用户当前前台屏幕，配合 SoM（Set-of-Mark）视觉框选标注实现精准点击与输入。
3. **FSRS 智能错题本 (`com.duko.app.mistake`)**
   - 支持拍照框选裁剪（`ImageCropHelper`）、AI 题目解析与变式生成、手写演算草稿纸（`SketchPadView`）、离线 KaTeX 数学公式渲染及 **FSRS 间隔重复记忆调度算法（`FsrsEngine`）**。
4. **端侧隐私脱敏与高危操作门禁**
   - `PrivacyMasker` 在文本发送至大模型前自动识别并脱敏 API Key、手机号、身份证号、邮箱与银行卡号。
   - `SafetyGate` 对涉及支付、转账、删除等敏感界面操作执行强制人工确认拦截。

---

## 目录结构

```text
.
├── app/
│   ├── build.gradle                     # 双渠道 ProductFlavors (direct / store) 构建配置
│   └── src/
│       ├── direct/                      # 极客版专属 Manifest 与 ARM64 PRoot 原生动态库 (jniLibs)
│       └── main/
│           ├── java/com/duko/app/       # 核心工作台、流式 Agent 引擎、Ubuntu 沙箱管理器、隐私脱敏
│           │   ├── mistake/             # FSRS 算法引擎、错题数据库、KaTeX 渲染、手写草稿纸
│           │   └── phone/               # 手机 GUI 操控、VirtualDisplay 虚拟屏、无线 ADB 配对、安全门禁
│           └── res/                     # 界面样式、无障碍配置与吉祥物插画资源
├── mistake-tests/                       # FSRS 记忆调度算法单元测试
├── build.gradle                         # 根项目 Gradle 插件声明
└── settings.gradle                      # Maven 仓库与模块配置
```

---

## 本地编译构建

### 环境要求
- **JDK 17+**
- **Android SDK**（`compileSdk 36`，`minSdk 26`）

### 构建命令

可直接用 Android Studio 打开仓库根目录，或在终端通过内置 Gradle Wrapper 构建：

```bash
# 1. 构建极客版 Release APK (app/build/outputs/apk/direct/release/)
./gradlew assembleDirectRelease

# 2. 构建商店合规版 Release APK (app/build/outputs/apk/store/release/)
./gradlew assembleStoreRelease

# 可选：自定义默认云端控制面地址（不传则默认使用本地调试地址，应用内亦可直接配置大模型 API Key 离线独立运行）
./gradlew assembleDirectRelease -PDUKO_SERVER_URL=https://your-server.example.com
```

> Windows PowerShell 请将 `./gradlew` 替换为 `.\gradlew.bat`。

---

## 开源协议

本项目基于 [MIT License](./LICENSE) 开源。欢迎提交 Issue 与 Pull Request！
