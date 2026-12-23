# kkwd Android 客户端

Miuix（HyperOS / MIUI 风格）Android 客户端，通过局域网连接 Windows 上的 `kkwd` 服务。

## 功能

- **进程**：模糊搜索、按 CPU / 内存 / 名称 / PID / 运行时长本地排序、单个进程优雅结束 / 强制结束
- **进程详情**：长字段单行显示，可横向滚动查看；结束操作并排显示
- **收藏**：长按进程或手动输入可执行文件名关键词，包含匹配的进程置顶；搜索、排序后列表回到顶部
- **切换动画**：进程 / 设置标签切换使用横向滑动过渡
- **扫码配对**：CameraX + ZXing 扫码；二维码包含电脑全部局域网地址
- **连接测试**：扫码后逐个执行 Noise 握手 + ServerInfo 请求，展示每个地址的可连接状态，由用户选择
- **设置**：电脑主机名 / 系统版本与连接状态、多服务器切换、扫码添加 / 移除配对、修改服务器地址与端口、自动刷新开关与间隔；小屏可滚动查看全部条目
- **弹窗**：全部使用居中样式，不使用底部弹出
- **悬浮底栏**：参考 KernelSU 的悬浮导航，支持点击、横向拖动和弹性回位。Android 13 及以上在支持运行时着色器时启用液态玻璃和渐进模糊顶栏，其他设备使用半透明底栏。
- **生命周期**：前台自动轮询，退到后台主动断开，回到前台重连
- **Material 无关**：界面使用 [Miuix](https://github.com/compose-miuix-ui/miuix) 0.9.5-rc06；深浅色固定跟随系统

## 架构

```
android/
├── rust/                JNI 协议核心（Cargo crate: kkwd-android-core）
│   ├── src/lib.rs       JNI 入口：connect / request / close
│   └── src/bin/         interop_server（仅 JVM 测试用）
├── protocol/            纯 Kotlin/JVM
│   ├── Postcard.kt      postcard 编解码（请求编码、响应解析）
│   ├── Pairing.kt       配对令牌编解码
│   ├── NativeKkwdClient JNI 绑定与 .so 加载
│   └── KkwdClient       连接包装、请求串行化
└── app/                 Android + Miuix UI
    ├── MainViewModel    界面状态与设置
    ├── ConnectionManager 连接、重试和请求调度
    ├── ProcessList.kt   本地搜索、排序与收藏置顶
    ├── data/            DataStore 设置
    └── ui/              进程 / 设置 / 配对页
```

**加密传输由 Rust 负责。** `android/rust` 直接依赖仓库根目录的 `shared/`，用 `cargo-ndk` 编译成 `libkkwd_core.so`：

```
Kotlin UI
   ↓ StateFlow / ViewModel
KkwdClient（Kotlin）
   ↓ postcard 请求字节
JNI ──> libkkwd_core.so ──> shared::EncryptedConnection
                               ├─ Noise NKpsk2 握手
                               ├─ X25519 / ChaCha20-Poly1305 / BLAKE2s
                               ├─ postcard 序列化
                               └─ 32 KiB 分块与 4 字节长度帧
   ↑ postcard 响应字节
Kotlin postcard 读取器 ──> UI 模型
```

JNI 只暴露三个函数：

- `nativeConnect(token, timeoutMs, readTimeoutMs) -> handle`：令牌解析、TCP 连接、加密握手
- `nativeRequest(handle, requestBytes) -> responseBytes`：postcard 请求 / 响应
- `nativeClose(handle)`：释放连接

连接句柄保存在 Rust 侧的全局表里；同一句柄上的请求由互斥锁串行化。

### 扫码配对流程

1. 电脑执行 `kkwd pair`，枚举所有可用局域网地址，打印每个地址的 `kkwd_` 令牌，并在终端显示内容为 `kkwdb_` 多地址配对包的二维码。
2. App 用 CameraX 预览、ZXing 解码（设置 `ALSO_INVERTED`，兼容深色/浅色终端），不依赖 Google Play 服务。
3. App 解析配对包，为每个地址重新生成标准 `kkwd_` 令牌。
4. 对每个地址执行完整的 Noise 握手并请求 `ServerInfo`，展示“可连接 / 无法连接”及服务器名称。
5. 用户选择地址后保存令牌；之后可在设置中修改主机 / 端口，密钥保持不变，令牌会重新编码。

Android 没有提供能直接返回扫码结果的系统 Intent；Google Code Scanner 依赖 Play 服务。因此这里选择 CameraX + ZXing 的自绘 Miuix 界面。

## 构建

### 环境要求

| 工具 | 版本 |
|---|---|
| JDK | 17+ |
| Gradle | 9.1+（本项目使用系统 Gradle） |
| Android SDK Platform | 37.2 |
| Android Build-Tools | 37.0.0 |
| Android NDK | 28.2.13676358 |
| Rust | 1.85+（edition 2024） |
| cargo-ndk | 4.x |
| 扫码依赖 | CameraX 1.7.0、ZXing Core 3.5.4 |

```bash
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
```

在 `android/local.properties` 中指定 SDK：

```properties
sdk.dir=/path/to/Android/Sdk
```

Gradle 会从 `sdk.dir`（或 `ANDROID_HOME`）推出 NDK 路径，并设置给 `cargo-ndk`。

### 常用命令

```bash
cd android

gradle :protocol:test          # postcard 固定向量 + JNI ↔ Rust 互通测试
gradle :app:assembleDebug      # Debug APK
gradle :app:assembleRelease    # R8 + 资源裁剪
gradle :app:lintDebug          # Android Lint
```

产物：

```
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release.apk   # 配置签名后
```

Release 包含原生库和扫码组件（含两个 ABI 的 `libkkwd_core.so` 以及 CameraX / ZXing）。

### Release 签名

签名凭据只从 `android/local.properties` 或环境变量读取；该文件已被 gitignore，请勿提交。

```properties
KEYSTORE_PATH=/home/harkerhand/Android/keys/kkwd-release.p12
KEYSTORE_PASSWORD=******
KEY_ALIAS=kkwd
KEY_PASSWORD=******
```

四项齐全时 `gradle :app:assembleRelease` 会自动使用 v2 + v3 签名；缺失时输出未签名包。

当前密钥库位于 `~/Android/keys/kkwd-release.p12`，别名 `kkwd`，RSA 4096 位，有效期 10000 天。**密钥库和 `local.properties` 必须一起备份**，否则后续版本无法覆盖安装或升级。

### ABI

只打包 64 位：

- `arm64-v8a`：绝大多数 Android 真机
- `x86_64`：模拟器 / ChromeOS

原生库由 NDK r28 构建，`LOAD` 段按 **16 KB** 页对齐，满足 Android 15+ 的要求。

## 依赖与构建脚本说明

- 使用 **AGP 9.5.3** 的内置 Kotlin，不再应用 `org.jetbrains.kotlin.android`。
- 顶层已声明 `org.jetbrains.kotlin.jvm` / `org.jetbrains.kotlin.plugin.compose` 2.4.21，Gradle 会把内置 Kotlin Gradle 插件对齐到 2.4.21。
- `compileSdk` 使用 AGP 9 的新 DSL：`release(37) { minorApiLevel = 2 }`；依赖（Compose 1.12、AndroidX、Miuix）要求 API 37。
- `:app:cargoNdkBuild` 任务在 `preBuild` 前执行，把 `.so` 输出到 `app/build/rustJniLibs/`，再作为 `jniLibs` 源目录打包。
- R8 通过 `proguard-rules.pro` 保留 `NativeKkwdClient` 类名和三个 native 方法名。
- 扫码使用 `androidx.camera` + `com.google.zxing:core`，不引入 GMS / ML Kit；配对只支持扫码，没有相机或拒绝权限时无法完成首次配对。

## 测试

`:protocol:test` 包含：

1. **Postcard 向量**：Rust 端生成固定字节，Kotlin 编码请求 / 解码响应后逐字段比对；
2. **配对令牌**：Kotlin 解码与重新编码结果必须与 Rust 完全一致；
3. **多地址二维码**：Rust 生成固定配对包向量，Kotlin 解码并校验为每个地址生成的令牌；
4. **JNI 互通**：启动真实 Rust 测试服务端，走完整 Noise 握手，然后收发：
   - Ping / ServerInfo / System / Processes
   - Stop / Kill / Batch（10,000 个 PID，覆盖请求分块）
   - 超长 CPU 型号字符串（覆盖响应分块与重组）

服务端程序只在 `interop-server` feature 下编译，Android 构建不会包含它。

服务端另有 `qr::tests::ansi_qr_is_actually_decodable`：把终端 ANSI 半块字符还原成模块矩阵，再用 `rqrr` 解码，验证二维码的黑白极性、静默区和内容都正确。

## 安全

- 配对令牌等同于管理员口令，由 Android Keystore 管理的 AES-GCM 密钥加密后保存在应用私有 DataStore 中；界面不展示完整令牌。
- `allowBackup=false`，并通过 `data_extraction_rules.xml` 排除云备份与设备迁移。
- 传输层由 Noise `NKpsk2` 加密并认证，客户端每次连接生成临时 X25519 密钥。
- 令牌以明文存储于应用私有目录，未使用 Android Keystore 二次加密；已 root 设备上不保证安全。
- 所有客户端共享同一个 PSK，服务端没有按设备区分权限。

## 已知限制

- 仅支持 64 位 ABI 与 Android 8.0+。
- 配对只支持扫码；没有相机或拒绝权限时无法添加新服务器。
- 进程操作依赖 Windows 服务端实现：`stop` 仅对带顶层窗口的 GUI 进程有效。
- Miuix 仍处于实验阶段，升级版本时 API 可能变化。
