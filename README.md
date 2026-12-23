# kkwd

Windows 局域网进程监控与控制服务，附带 **Miuix（HyperOS 风格）Android 客户端**。两端通过**自定义加密 TCP 协议**连接；iOS / Web 客户端不在本仓库内。

## 特性

- **加密传输**：Noise `NKpsk2` 握手，X25519 密钥交换 + ChaCha20-Poly1305 + BLAKE2s；配对使用 32 字节预共享密钥（PSK）
- **二进制协议**：所有消息用 postcard 序列化，4 字节长度前缀，无 JSON / HTTP
- 进程列表：PID、父进程、名称、exe、状态、CPU、内存、虚拟内存、启动时间、运行时长、用户
- 整机指标：CPU 总/每核、内存、交换区、开机时长、GPU 使用率 / 显存
- **按需采样**：只有手机请求数据时才刷新系统指标；没有客户端时服务端不后台轮询、不持续唤醒 CPU
- 优雅结束（WM_CLOSE）与强制结束（TerminateProcess）
- CLI 配对 / 后台启动 / 停止 / 状态查询
- 首次运行自动生成密钥，保存在用户目录的 `kkwd/config.toml`
- **Android 客户端**：Kotlin + Jetpack Compose + Miuix，进程 / 性能 / 设置三页，支持本地搜索、排序、收藏，在底部弹窗查看详情和结束进程
- **扫码配对**：电脑终端打印二维码，二维码包含全部局域网地址；App 自动测试每个地址并让用户选择
- **协议代码复用**：Android 端通过 JNI 直接调用 `shared/` 编译出的 64 位 `.so`，不在 Kotlin 里重写加密逻辑

## 性能监控

进程列表和整机指标共用同一份快照。手机保留本次连接最近 60 次采样，折线图按采样顺序排列。关闭自动刷新后可下拉刷新。协议已变更，电脑和手机需要同时更新。

- 基础监控无需额外安装。CPU 卡片中每格显示一个逻辑处理器的占用率和 按 Windows 性能计数器估算的频率。
- GPU 下方按在线物理网卡分别显示上传和下载速度。两条曲线共用纵轴，累计流量来自系统网卡计数器，网卡重启时可能重置。点击卡片标题查看 IP 和 MAC 地址。
- Windows x64 上，NVIDIA 驱动提供的 NVML 可补充整卡显存、核心频率、温度和功耗。按 PCI 地址匹配显卡。其他显卡保留系统提供的使用率。
- CPU 温度和封装功耗可选。Intel 读取封装温度，AMD Zen 读取 Tctl 控制温度。功耗取两次封装能量读数的差值除以间隔。缺少权限、驱动或硬件不支持时隐藏相应读数。

### 启用 CPU 温度和功耗（Windows x64）

1. 安装 [PawnIO 官方签名版](https://pawnio.eu/)，使用默认安装目录。
2. 重启 kkwd 服务。启动日志中 `PawnIO=true` 表示模块已加载，`NVML=true` 表示显卡监控库已初始化。具体读数取决于硬件支持。

服务端已内置 [PawnIO.Modules 0.2.12](server/vendor/pawnio/) 的 IntelMSR 和 AMDFamily17 签名模块，无需单独下载。手动放入 `%ProgramFiles%\PawnIO\modules` 的同名模块优先加载。

## 快速开始

请同步更新电脑和手机。首次启动新版 Android 客户端会清除旧的明文设置（包括配对、收藏和刷新偏好）。电脑端可保留现有配置，运行 kkwd pair 后重新扫码。

```bash
cargo build --release -p kkwd

# 1. 查看配对信息（首次运行会生成 ~/kkwd/config.toml 和密钥）
./target/release/kkwd.exe pair

# 2. 后台启动
./target/release/kkwd.exe start

# 3. 查看状态 / 停止
./target/release/kkwd.exe status
./target/release/kkwd.exe stop

# 调试时前台运行
./target/release/kkwd.exe run
```

`pair` 输出示例：

```
kkwd 配对信息（令牌包含密钥，请勿泄露）
  配置  : C:\Users\me\kkwd\config.toml
  地址  :
    [1] 以太网       192.168.1.5:9876
        令牌: kkwd_AgkxMC40Mi4w...
    [2] WLAN         10.0.0.2:9876
        令牌: kkwd_Ag...
  （终端中还会打印包含以上全部地址的二维码）
```

手机端直接扫码：二维码包含电脑的全部局域网地址（会过滤 Docker / WSL / 虚拟机等通常不可达的虚拟网卡），App 会逐个执行加密握手测试并让用户选择。自定义配置路径：

```bash
kkwd --config D:\kkwd\config.toml start
# 或
set KKWD_CONFIG=D:\kkwd\config.toml
```

## Android 客户端

`android/` 是 Miuix（HyperOS）风格的 Android 客户端，支持 Android 8.0+，只打包 64 位 ABI（`arm64-v8a`、`x86_64`）。

功能：

- **进程**：模糊搜索、按 CPU、内存、名称、PID 或运行时长排序、单个进程优雅结束 / 强制结束
- **收藏**：长按进程或手动输入可执行文件名关键词，包含匹配的进程置顶显示；刷新时保持滚动位置
- **设置**：电脑主机名 / 系统版本与连接状态、多服务器切换、扫码添加 / 移除配对、修改服务器地址与端口、自动刷新与间隔；深浅色固定跟随系统
- **弹窗**：统一居中显示，不使用底部弹出样式
- **扫码**：CameraX + ZXing 自绘扫码界面，不依赖 Google Play 服务；扫码后自动测试所有地址并展示结果
- **悬浮底栏**：Miuix 液态玻璃悬浮导航栏，支持点击和拖动切换。支持运行时着色器的 Android 13 及以上设备显示背景折射和动态高光
- 前后台生命周期感知：退到后台自动断开，回到前台重新连接并刷新

### 复用 Rust 协议核心

Android 端不在 Kotlin 中重写 Noise 握手，而是：

```
android/rust  ──依赖──>  shared/（Rust）
     │
     └── cargo-ndk ──> libkkwd_core.so（arm64-v8a / x86_64）
                             │ JNI
android/protocol ────────────┘  只负责 postcard 编解码与连接包装
     │
android/app ────────────────> Miuix UI
```

这样加密、分块、配对令牌解析与消息类型始终与服务端保持一致。

### 构建

需要：JDK 17+、Gradle 9.1+、Android SDK Platform 37.2、Build-Tools 37.0.0、NDK `28.2.13676358`、Rust Android 目标与 `cargo-ndk`。

```bash
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked

cd android
# local.properties 中写入 sdk.dir=/path/to/Android/Sdk
gradle :protocol:test          # Kotlin postcard + JNI ↔ Rust 互通测试
gradle :app:assembleDebug      # 产物：app/build/outputs/apk/debug/app-debug.apk
gradle :app:assembleRelease    # R8 + 资源裁剪，产物约 3.5 MB（两个 ABI）
```

Gradle 构建会自动执行 `cargo ndk`，把 `libkkwd_core.so` 放进 APK。详细说明见 [`android/README.md`](android/README.md)。

### 使用

1. 在电脑上运行 `kkwd pair`，终端会列出所有局域网地址并打印二维码；
2. 打开 Android 客户端，点击“扫描电脑上的二维码”；
3. App 会逐个测试二维码中的地址，展示每个地址的连接结果；
4. 选择一个可用的地址即可开始使用。配对只支持扫码，不提供手动粘贴令牌的入口。

## 配置文件

默认 `~/kkwd/config.toml`（Windows 为 `%USERPROFILE%\kkwd\config.toml`），首次运行自动生成：

```toml
[server]
bind = "0.0.0.0"
port = 9876

[crypto]
private_key = "2BUZTRSMQwl7SOdcWIk9TNqgh8ughhYnZLhgJ2Gy9Ao="
public_key  = "ycsD0uqGH/eMQQaxp0uWW3Vnc4nezVn5AQEb61IYXiA="
pairing_psk = "YOwGhgPaG2hjvJF18ywBZpz7F9sLF7LSq0cVxP2gsSo="
```

- `private_key` / `public_key`：服务器 Noise 静态密钥（X25519）
- `pairing_psk`：配对预共享密钥
- `bind` 必须是 IP 地址，`0.0.0.0` 表示监听所有网卡
- 服务端按需采样：只有手机请求系统 / 进程数据时才刷新 sysinfo；没有客户端时不会后台轮询
- PID 文件与日志文件与配置文件同目录：`~/kkwd/kkwd.pid`、`~/kkwd/kkwd.log`
- `run` 和 `start` 都会追加运行日志，记录启动、握手、连接异常及进程操作结果；日志时间戳为 Unix 毫秒，达到 5 MiB 时滚动并保留一份 kkwd.log.1
- 不读取旧路径 `~/.kkwd.toml`；使用新配置后需重新配对手机
- 删除配置文件会重新生成密钥，所有手机端需要重新配对

也可以手动替换密钥：用任意 32 字节随机数的 base64 填充三个字段（公钥必须对应私钥）。

## 配对与安全

- 配对令牌 `kkwd_...` 包含服务器地址、公钥和 PSK。**它等同于管理员口令**，任何拿到令牌的设备都能控制这台电脑，请勿泄露。
- `kkwd pair` 打印的二维码内容是 `kkwdb_...` 多地址配对包：只保存一份公钥 / PSK，附带所有局域网地址；App 会为每个地址生成标准 `kkwd_` 令牌并逐个测试。二维码同样包含管理员凭据，请勿截图分享。
- 传输层由 Noise 加密并认证；服务端在首条加密请求通过验证后确认客户端持有 PSK。
- 每次连接使用临时 X25519 密钥，具备前向保密；重放不能通过 Noise nonce 校验。
- 当前所有手机端共享同一个 PSK，没有按设备区分权限。需要更强隔离时可以轮换 PSK（删除配置重新生成）。
- 只适合可信局域网，不要将端口暴露到公网。
- 首次启动请在 Windows 防火墙中允许“专用网络”；结束管理员 / 系统进程需要以管理员身份运行 kkwd。

## CLI

```text
kkwd [--config <PATH>] <COMMAND>

run      前台运行服务（调试用）
start    后台启动服务
stop     停止后台服务
status   查看运行状态
pair     显示手机端配对信息
```

`start` 会以脱离控制台的后台进程启动 `run`，日志写入 `~/kkwd/kkwd.log`。`stop` 只会结束可执行文件名与当前 kkwd 一致的进程，避免 PID 复用误杀。

## 协议

实现见 `shared/`（crate 名 `kkwd-shared`）。

### 1. 连接

手机端根据配对信息连接 `host:port`，使用：

- Noise 协议名：`Noise_NKpsk2_25519_ChaChaPoly_BLAKE2s`
- PSK：配对令牌中的 `psk`（32 字节）
- 服务器静态公钥：配对令牌中的 `server_public_key`（32 字节）
- 客户端（发起方）不需要静态密钥

双方使用固定的 Noise prologue（ASCII 字符串 kkwd）。握手共 2 条消息，之后进入 transport 模式。

### 2. 帧格式

TCP 流上的每条 Noise 消息：

```
+----------------+---------------------------+
| u32 LE length  |  Noise message bytes      |
+----------------+---------------------------+
```

握手阶段为明文 Noise 握手消息；握手完成后为密文（含 16 字节认证标签）。

### 3. 应用消息

应用消息（`Request` / `Response`）先用 postcard 二进制序列化，再按 32 KiB 分块。每块作为一个 Noise transport message 发送，其明文格式：

```
+-------+----------------------+
| flags | serialized chunk     |
+-------+----------------------+
  1 字节   flags bit0 = 最后一块
```

接收端按顺序拼接分块，直到最后一块，再整体 postcard 反序列化。单条消息上限 8 MiB。同一连接上的请求 / 响应严格串行；需要并发时开多条连接。

### 4. 消息类型

```rust
enum Request {
    ServerInfo,
    System,
    Processes,                 // 完整快照
    Stop(ProcessId),           // WM_CLOSE
    Kill(ProcessId),           // TerminateProcess
    Batch(BatchRequest),       // action: stop|kill, targets
    Ping,
}

enum Response {
    ServerInfo(ServerInfo),
    System(SystemResponse),
    Processes(ProcessListResponse),
    Action(ActionResult),
    Batch(BatchResponse),
    Pong,
    Error(String),
}
```

手机在本地搜索、排序和置顶收藏。每次刷新替换完整快照。单个和批量操作都携带 PID 与 Windows 原始 FILETIME 创建时间。无法读取创建时间的进程仅供查看。

完整字段见 `shared/src/lib.rs`。

### 5. Rust 客户端示例

```rust
use kkwd_shared::{EncryptedConnection, PairingInfo, Request, Response};
use std::net::TcpStream;

let pairing = PairingInfo::decode(token)?;
let stream = TcpStream::connect((pairing.host.as_str(), pairing.port))?;
let mut conn = EncryptedConnection::connect_with_pairing(stream, &pairing)?;

match conn.request(&Request::Ping)? {
    Response::Pong => println!("连接正常"),
    other => println!("{other:?}"),
}
```

手机端如果是 Rust（Tauri 2 mobile 等），直接依赖 `shared/` 即可同时复用加密、分块、序列化和消息类型；其他语言需要按上面的协议实现，或考虑用 Rust 写协议核心再通过 FFI 暴露。

> Windows 的 `.dll` 无法在 Android / iOS 上加载，所以“共享代码”的正确形态是共享**源码 crate + 协议**，而不是动态库。

## 目录结构

```
Cargo.toml        workspace（members: shared、server、android/rust）
shared/           跨端共享层：消息类型、配对令牌、Noise 加密传输
  src/lib.rs
  src/transport.rs
  src/error.rs
server/           Windows 服务端与 CLI
  src/main.rs     CLI 入口、启动流程
  src/config.rs   ~/kkwd/config.toml 读写与密钥生成
  src/daemon.rs   后台启动、PID 文件、stop/status
  src/collector.rs sysinfo 采集
  src/server.rs   TCP 服务端、请求分发、进程操作
  src/win.rs      WM_CLOSE / TerminateProcess
  tests/e2e.rs    启动真实服务进程的端到端测试
android/
  rust/           JNI 协议核心（cdylib），直接复用 shared/
  protocol/       纯 Kotlin：postcard 编解码、JNI 包装、与 Rust 的互通测试
  app/            Miuix UI、连接轮询、DataStore 设置
  README.md       Android 客户端构建与架构说明
```

## 测试

```bash
cargo test --workspace                 # 共享层加密/分块测试 + 端到端测试
cargo test --workspace -- --ignored    # 额外验证 GUI 进程的 WM_CLOSE

cd android
gradle :protocol:test                  # postcard 向量 + 多地址二维码 + JNI ↔ Rust 互通

cargo test -p kkwd qr::tests           # 终端二维码可被真实解码器读取
```

## 已知限制

- 结束进程的逻辑仅 Windows 实现。
- `stop`（优雅结束）只对带顶层窗口的 GUI 进程有效；控制台 / 服务进程只能 `kill`。
- 结束受保护进程需要管理员权限。
- GPU 数据依赖驱动和 sysinfo 后端，个别字段可能缺失或为 0。
- 所有手机端共享同一 PSK；协议本身没有设备级权限模型。
- Android 客户端仅支持 64 位 ABI，不支持 Android 7.x 及更早版本。
- 配对只支持扫描二维码；没有相机或拒绝相机权限时无法完成首次配对。
- 配对令牌经 Android Keystore 管理的 AES-GCM 密钥加密后写入 DataStore，且已禁用系统备份；请勿在已 root 或不可信设备上使用。
