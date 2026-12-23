# kkwd

![Platform](https://img.shields.io/badge/platform-Windows%20%7C%20Android-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-1.85%2B-orange?logo=rust)
![UI](https://img.shields.io/badge/UI-Miuix-ff6900)

**在 Android 上远程查看并管理 Windows 进程与性能。**

kkwd 由 Windows 常驻服务和 Miuix 风格 Android 客户端组成。电脑端负责系统采集与加密通信，手机端通过局域网查看进程、CPU / GPU / 网卡状态，并可以结束进程。

## 截图

| 进程 | 性能 | 网卡 | 设置 |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/process.jpg" width="200"> | <img src="docs/screenshots/performance.jpg" width="200"> | <img src="docs/screenshots/network.jpg" width="200"> | <img src="docs/screenshots/settings.jpg" width="200"> |

## 功能

### Android 客户端

- **进程管理**：查看 PID、用户、CPU、内存、路径等详情，支持优雅结束与强制结束。
- **智能排序**：根据账户、路径、父进程和持续负载自动分组并平滑排名，减少每秒刷新造成的列表跳动。
- **进程聚合**：同一应用或同一路径下的多进程合并展示，可展开单独操作。
- **搜索与收藏**：按名称 / 路径 / 用户本地搜索；长按进程或手动输入可执行文件名关键词收藏，命中项置顶。
- **应用图标**：服务端从进程 exe 提取图标，经加密通道传输到手机显示。
- **性能面板**：CPU 总体 / 分核占用、频率、温度和功耗；内存；GPU 使用率、频率、温度、功耗和显存；按物理网卡显示上下行速率、IP 和 MAC。
- **界面**：Miuix 液态玻璃底栏、模糊顶栏和玻璃弹窗；切换页面带横向滑动动画；深浅色跟随系统。
- **扫码配对**：识别电脑终端上的多地址二维码，逐个测试连接后由用户选择地址；支持多服务器管理。
- **按需刷新**：前台自动刷新，退到后台主动断开；刷新间隔可调。

### Windows 服务端

- **按需采样**：只有手机请求数据时才刷新系统指标，没有客户端时不会在后台持续轮询。
- **进程控制**：支持 `WM_CLOSE` 优雅结束和 `TerminateProcess` 强制结束，并校验 PID 与创建时间，避免 PID 复用误杀。
- **系统采集**：进程、CPU、内存、GPU、网卡和内存条规格。
- **可选传感器**：CPU 温度 / 封装功耗和 NVIDIA 显卡频率 / 温度 / 功耗，缺少依赖时自动隐藏对应读数。
- **常驻服务**：`pair` / `start` / `stop` / `status` 命令行，首次运行自动生成密钥，日志自动滚动。

## 关键技术

- **Rust 共享核心**：协议、Noise 加密和消息类型集中在 `shared/`，Windows 服务端直接依赖，Android 端通过 `cargo-ndk` 编译成 `libkkwd_core.so` 并经 JNI 调用。
- **加密传输**：Noise `NKpsk2` 握手（X25519 + ChaCha20-Poly1305 + BLAKE2s），配对使用 32 字节预共享密钥；消息采用 postcard 二进制编码，支持大消息分块。
- **Android**：Kotlin + Jetpack Compose + [Miuix](https://github.com/compose-miuix-ui/miuix)，CameraX + ZXing 扫码，DataStore 保存设置，敏感配置由 Android Keystore 加密。
- **本地优先**：搜索、排序、收藏和进程聚合在手机端完成，服务端只负责采集和控制。

## 快速开始

> 电脑端与 Android 客户端请使用同一版本；协议升级不保证向后兼容。

### 1. 电脑端

需要 Rust 1.85+ 和 Windows 构建环境：

```bash
cargo build --release -p kkwd

# 运行后生成 %USERPROFILE%\kkwd\config.toml 和通信密钥
./target/release/kkwd.exe pair
./target/release/kkwd.exe start

./target/release/kkwd.exe status
./target/release/kkwd.exe stop
```

首次启动请在 Windows 防火墙中允许“专用网络”。结束管理员或系统进程需要以管理员身份运行。

### 2. Android 客户端

支持 Android 8.0+，只打包 64 位 ABI（`arm64-v8a`、`x86_64`）。

```bash
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked

cd android
# 在 local.properties 中写入 sdk.dir=/path/to/Android/Sdk
gradle :app:assembleRelease
```

产物为 `android/app/build/outputs/apk/release/app-release.apk`。更完整的构建、签名与架构说明见 [`android/README.md`](android/README.md)。

### 3. 配对与使用

1. 在电脑上运行 `kkwd pair`，终端会列出所有可用局域网地址并打印二维码。
2. 打开 Android 客户端，扫描终端二维码。
3. App 会逐个测试二维码中的地址，选择可用地址后即可开始使用。

## 可选硬件传感器

基础监控无需安装任何额外软件。

- **CPU 温度 / 功耗**：安装 [PawnIO](https://pawnio.eu/) 官方签名版后重启 kkwd。服务端已内置 IntelMSR 和 AMDFamily17 签名模块，缺失权限或硬件不支持时自动隐藏。
- **NVIDIA 显卡传感器**：驱动提供 NVML 时自动启用，用于补充核心频率、温度、功耗等信息。

## 安全

- 配对令牌和二维码等同于管理员口令，任何拿到它的设备都可以控制这台电脑；请勿截图分享。
- 传输层使用 Noise 加密并认证，每次连接使用临时 X25519 密钥，具备前向保密。
- 手机端配对信息由 Android Keystore 管理的 AES-GCM 密钥加密后保存，且已禁用系统备份。
- 所有手机端共享同一个 PSK，没有按设备区分权限；建议只在本机受信任的局域网中使用，不要将端口暴露到公网。
- 删除配置文件会重新生成密钥，所有手机端都需要重新配对。

## 开发

```bash
# Rust：共享层加密/分块测试、协议向量、服务端测试
cargo test --workspace

# Android：postcard 固定向量、JNI ↔ Rust 互通测试
cd android
gradle :protocol:test
gradle :app:assembleDebug
```

## 项目结构

```text
shared/    跨端共享的 Rust 协议、配对令牌与加密传输
server/    Windows 服务端、系统采集、进程控制与 CLI
android/   Android 客户端（Kotlin / Compose / Miuix）与 Rust JNI 核心
docs/      README 使用的截图
```

## 已知限制

- 服务端只支持 Windows；结束进程的逻辑仅针对 Windows 实现。
- 优雅结束只对带顶层窗口的 GUI 进程有效，控制台 / 服务进程通常只能强制结束。
- 所有客户端共享同一 PSK，没有设备级权限模型。
- CPU 温度 / 功耗和 NVIDIA 传感器依赖 PawnIO / NVML，缺失时对应读数不会显示。
- Android 客户端仅支持 64 位 ABI，配对必须使用相机扫码。
