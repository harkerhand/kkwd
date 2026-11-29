# kkwd

Windows 局域网进程监控与控制服务。手机端（Android / iOS / Web）不在本仓库内，通过**自定义加密 TCP 协议**连接。

## 特性

- **加密传输**：Noise `NKpsk2` 握手，X25519 密钥交换 + ChaCha20-Poly1305 + BLAKE2s；配对使用 32 字节预共享密钥（PSK）
- **二进制协议**：所有消息用 postcard 序列化，4 字节长度前缀，无 JSON / HTTP
- 进程列表：PID、父进程、名称、exe、状态、CPU、内存、虚拟内存、启动时间、运行时长、用户
- 整机指标：CPU 总/每核、内存、交换区、开机时长、GPU 使用率 / 显存
- 搜索、排序、分页；批量结束
- 优雅结束（WM_CLOSE）与强制结束（TerminateProcess）
- CLI 配对 / 后台启动 / 停止 / 状态查询
- 首次运行自动生成密钥，保存在 `~/.kkwd.toml`

## 快速开始

```bash
cargo build --release -p kkwd

# 1. 查看配对信息（首次运行会生成 ~/.kkwd.toml 和密钥）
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
  地址  : 192.168.1.5:9876
  令牌  : kkwd1_AQkxMC40Mi4w...
```

手机端保存地址和令牌即可连接。自定义配置路径：

```bash
kkwd --config D:\kkwd\config.toml start
# 或
set KKWD_CONFIG=D:\kkwd\config.toml
```

## 配置文件

默认 `~/.kkwd.toml`，首次运行自动生成：

```toml
[server]
bind = "0.0.0.0"
port = 9876
interval_ms = 1000

[crypto]
private_key = "2BUZTRSMQwl7SOdcWIk9TNqgh8ughhYnZLhgJ2Gy9Ao="
public_key  = "ycsD0uqGH/eMQQaxp0uWW3Vnc4nezVn5AQEb61IYXiA="
pairing_psk = "YOwGhgPaG2hjvJF18ywBZpz7F9sLF7LSq0cVxP2gsSo="
```

- `private_key` / `public_key`：服务器 Noise 静态密钥（X25519）
- `pairing_psk`：配对预共享密钥
- `bind` 必须是 IP 地址，`0.0.0.0` 表示监听所有网卡
- PID 文件与日志文件与配置文件同目录：`~/.kkwd.pid`、`~/.kkwd.log`
- 删除配置文件会重新生成密钥，所有手机端需要重新配对

也可以手动替换密钥：用任意 32 字节随机数的 base64 填充三个字段（公钥必须对应私钥）。

## 配对与安全

- 配对令牌 `kkwd1_...` 包含服务器地址、公钥和 PSK。**它等同于管理员口令**，任何拿到令牌的设备都能控制这台电脑，请勿泄露。
- 传输层由 Noise 加密并认证；PSK 错误或缺失的客户端无法完成握手。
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

`start` 会以脱离控制台的后台进程启动 `run`，输出重定向到 `~/.kkwd.log`。`stop` 只会结束可执行文件名与当前 kkwd 一致的进程，避免 PID 复用误杀。

## 协议

实现见 `shared/`（crate 名 `kkwd-shared`）。

### 1. 连接

手机端根据配对信息连接 `host:port`，使用：

- Noise 协议名：`Noise_NKpsk2_25519_ChaChaPoly_BLAKE2s`
- PSK：配对令牌中的 `psk`（32 字节）
- 服务器静态公钥：配对令牌中的 `server_public_key`（32 字节）
- 客户端（发起方）不需要静态密钥

握手共 2 条消息，之后进入 transport 模式。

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
    Processes(ProcessQuery),   // q / sort / order / limit / offset
    Stop { pid: u32 },         // WM_CLOSE
    Kill { pid: u32 },         // TerminateProcess
    Batch(BatchRequest),       // action: stop|kill, pids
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
Cargo.toml        workspace（members: shared、server）
shared/           跨端共享层：消息类型、配对令牌、Noise 加密传输
  src/lib.rs
  src/transport.rs
  src/error.rs
server/           Windows 服务端与 CLI
  src/main.rs     CLI 入口、启动流程
  src/config.rs   ~/.kkwd.toml 读写与密钥生成
  src/daemon.rs   后台启动、PID 文件、stop/status
  src/collector.rs sysinfo 采集
  src/server.rs   TCP 服务端、请求分发、进程操作
  src/win.rs      WM_CLOSE / TerminateProcess
  tests/e2e.rs    启动真实服务进程的端到端测试
```

## 测试

```bash
cargo test --workspace                 # 共享层加密/分块测试 + 端到端测试
cargo test --workspace -- --ignored    # 额外验证 GUI 进程的 WM_CLOSE
```

## 已知限制

- 结束进程的逻辑仅 Windows 实现。
- `stop`（优雅结束）只对带顶层窗口的 GUI 进程有效；控制台 / 服务进程只能 `kill`。
- 结束受保护进程需要管理员权限。
- GPU 数据依赖驱动和 sysinfo 后端，个别字段可能缺失或为 0。
- 所有手机端共享同一 PSK；协议本身没有设备级权限模型。
