//! kkwd 服务端与客户端共用的协议、加密与传输层。
//!
//! - [`transport::EncryptedConnection`]：基于 Noise 协议（X25519 + ChaCha20-Poly1305）
//!   的自定义 TCP 加密通道，负责握手、分块、加解密。
//! - [`Request`] / [`Response`]：应用层请求与响应，使用 postcard 二进制序列化。
//! - [`PairingInfo`]：手机端配对所需的地址、服务器公钥和预共享密钥，编码为
//!   `kkwd1_...` 令牌。
//!
//! 手机端如果是 Rust（例如 Tauri 2 mobile），直接依赖本 crate 即可同时获得
//! 加密、传输和消息类型；其他语言按本文件的类型定义实现等价协议。

pub mod error;
pub mod transport;

pub use error::ProtocolError;
pub use transport::EncryptedConnection;

use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};

/// 协议版本。消息布局或握手参数发生不兼容变化时递增。
pub const PROTOCOL_VERSION: u32 = 1;

/// 配对令牌前缀。
pub const PAIRING_PREFIX: &str = "kkwd1_";

/// 多地址配对二维码前缀。二维码里放一个紧凑的 [`PairingBundle`]，
/// App 解码后为每个地址生成独立的 `kkwd1_` 令牌并逐个测试连接。
pub const PAIRING_BUNDLE_PREFIX: &str = "kkwdb1_";

/// 多地址配对包版本。
pub const PAIRING_BUNDLE_VERSION: u32 = 1;

/// 配对信息。手机端通过扫描 / 粘贴配对令牌获取。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingInfo {
    pub version: u32,
    /// 电脑在局域网中的地址（IP 或主机名）。
    pub host: String,
    pub port: u16,
    /// 服务器 Noise 静态公钥（X25519，32 字节）。
    pub server_public_key: [u8; 32],
    /// 预共享密钥（32 字节），同时用于认证客户端。
    pub psk: [u8; 32],
}

impl PairingInfo {
    /// 编码为 `kkwd1_<base64url(postcard)>` 令牌。
    pub fn encode(&self) -> Result<String, ProtocolError> {
        let bytes = postcard::to_allocvec(self)?;
        Ok(format!("{PAIRING_PREFIX}{}", URL_SAFE_NO_PAD.encode(bytes)))
    }

    /// 解码并校验配对令牌。
    pub fn decode(token: &str) -> Result<Self, ProtocolError> {
        let payload = token
            .trim()
            .strip_prefix(PAIRING_PREFIX)
            .ok_or(ProtocolError::BadPairingToken)?;
        let bytes = URL_SAFE_NO_PAD
            .decode(payload)
            .map_err(|_| ProtocolError::BadPairingToken)?;
        let info: Self =
            postcard::from_bytes(&bytes).map_err(|_| ProtocolError::BadPairingToken)?;
        if info.version != PROTOCOL_VERSION {
            return Err(ProtocolError::VersionMismatch(
                info.version,
                PROTOCOL_VERSION,
            ));
        }
        Ok(info)
    }
}

/// 一台电脑上的一个可用地址。`name` 是网卡名称，仅用于界面展示。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingHost {
    pub name: Option<String>,
    pub host: String,
}

/// 二维码中的多地址配对包。
///
/// 令牌 / PSK 只保存一份，所有地址共享；App 可以为每个地址重新编码出
/// 兼容旧格式的 `kkwd1_` 令牌。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingBundle {
    pub version: u32,
    pub port: u16,
    pub server_public_key: [u8; 32],
    pub psk: [u8; 32],
    pub hosts: Vec<PairingHost>,
}

impl PairingBundle {
    /// 使用配对信息和地址列表创建配对包。
    pub fn new(info: &PairingInfo, hosts: Vec<PairingHost>) -> Self {
        Self {
            version: PAIRING_BUNDLE_VERSION,
            port: info.port,
            server_public_key: info.server_public_key,
            psk: info.psk,
            hosts,
        }
    }

    /// 编码为 `kkwdb1_<base64url(postcard)>`。
    pub fn encode(&self) -> Result<String, ProtocolError> {
        let bytes = postcard::to_allocvec(self)?;
        Ok(format!("{PAIRING_BUNDLE_PREFIX}{}", URL_SAFE_NO_PAD.encode(bytes)))
    }

    /// 解码并校验配对包。
    pub fn decode(token: &str) -> Result<Self, ProtocolError> {
        let payload = token
            .trim()
            .strip_prefix(PAIRING_BUNDLE_PREFIX)
            .ok_or(ProtocolError::BadPairingBundle)?;
        let bytes = URL_SAFE_NO_PAD
            .decode(payload)
            .map_err(|_| ProtocolError::BadPairingBundle)?;
        let bundle: Self =
            postcard::from_bytes(&bytes).map_err(|_| ProtocolError::BadPairingBundle)?;
        if bundle.version != PAIRING_BUNDLE_VERSION {
            return Err(ProtocolError::BundleVersionMismatch(
                bundle.version,
                PAIRING_BUNDLE_VERSION,
            ));
        }
        if bundle.port == 0 || bundle.hosts.is_empty() {
            return Err(ProtocolError::BadPairingBundle);
        }
        if bundle.hosts.iter().any(|host| host.host.trim().is_empty()) {
            return Err(ProtocolError::BadPairingBundle);
        }
        Ok(bundle)
    }

    /// 为指定地址构造标准的单地址配对信息。
    pub fn pairing_info(&self, host: impl Into<String>) -> PairingInfo {
        PairingInfo {
            version: PROTOCOL_VERSION,
            host: host.into(),
            port: self.port,
            server_public_key: self.server_public_key,
            psk: self.psk,
        }
    }
}

// ---------------------------------------------------------------------------
// 基础数据
// ---------------------------------------------------------------------------

/// 服务器的静态信息，连接建立后由客户端主动请求。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerInfo {
    pub protocol_version: u32,
    pub hostname: Option<String>,
    pub os_name: Option<String>,
    pub os_version: Option<String>,
    pub kernel_version: Option<String>,
    pub cpu_brand: String,
    pub physical_cores: Option<usize>,
    pub logical_cores: usize,
    /// 服务端最小采样间隔（毫秒）；实际采样由客户端请求触发。
    pub interval_ms: u64,
    /// 服务启动时间（Unix 毫秒）。
    pub started_at_ms: u64,
}

/// 单块 GPU 的实时信息。
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GpuInfo {
    pub vendor: Option<String>,
    pub model: Option<String>,
    /// 使用率百分比；首次采样可能为 `None`。
    pub usage: Option<f32>,
    /// 显存总量（字节），不含共享内存。
    pub total_memory: Option<u64>,
    /// 已用显存（字节）。
    pub used_memory: Option<u64>,
}

/// 整机实时指标。
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SystemStats {
    pub cpu_usage: f32,
    pub per_core_usage: Vec<f32>,
    pub memory_total: u64,
    pub memory_used: u64,
    pub swap_total: u64,
    pub swap_used: u64,
    pub uptime_secs: u64,
    pub gpus: Vec<GpuInfo>,
}

/// 单个进程的实时信息。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProcessInfo {
    pub pid: u32,
    pub parent_pid: Option<u32>,
    pub name: String,
    pub exe: Option<String>,
    pub status: String,
    /// CPU 使用率百分比（与任务管理器口径一致，可能超过 100）。
    pub cpu_usage: f32,
    /// 常驻内存（字节）。
    pub memory: u64,
    /// 虚拟内存（字节）。
    pub virtual_memory: u64,
    /// 启动时间（Unix 秒）。
    pub start_time: u64,
    /// 已运行时长（秒）。
    pub run_time: u64,
    pub user: Option<String>,
}

/// 一次完整采样。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Snapshot {
    pub seq: u64,
    pub timestamp_ms: u64,
    pub system: SystemStats,
    pub processes: Vec<ProcessInfo>,
}

/// 整机指标响应：快照标识 + 数据。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SystemResponse {
    pub seq: u64,
    pub timestamp_ms: u64,
    pub system: SystemStats,
}

/// 进程列表响应（已按查询条件过滤 / 排序 / 分页）。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProcessListResponse {
    pub seq: u64,
    pub timestamp_ms: u64,
    /// 过滤后的进程总数（分页前）。
    pub total: usize,
    pub processes: Vec<ProcessInfo>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SortKey {
    #[default]
    Pid,
    Name,
    Cpu,
    Memory,
    StartTime,
    RunTime,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SortOrder {
    #[default]
    Asc,
    Desc,
}

/// 进程列表查询条件。
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct ProcessQuery {
    /// 按名称 / exe / 用户模糊搜索（不区分大小写）。
    pub q: Option<String>,
    pub sort: SortKey,
    pub order: SortOrder,
    /// 0 表示不限制。
    pub limit: usize,
    pub offset: usize,
    /// 收藏的可执行文件名关键词；包含匹配，命中的进程排在最前面。
    pub favorites: Vec<String>,
}

/// 结束方式：`stop` 尽量优雅（Windows 上发 WM_CLOSE），`kill` 强制终止。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum KillAction {
    Stop,
    Kill,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BatchRequest {
    pub action: KillAction,
    pub pids: Vec<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActionResult {
    pub pid: u32,
    pub name: Option<String>,
    pub success: bool,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BatchResponse {
    pub results: Vec<ActionResult>,
}

// ---------------------------------------------------------------------------
// 请求 / 响应
// ---------------------------------------------------------------------------

/// 客户端请求。每个请求对应一个响应。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub enum Request {
    ServerInfo,
    System,
    Processes(ProcessQuery),
    Stop { pid: u32 },
    Kill { pid: u32 },
    Batch(BatchRequest),
    Ping,
}

/// 服务端响应。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub enum Response {
    ServerInfo(ServerInfo),
    System(SystemResponse),
    Processes(ProcessListResponse),
    Action(ActionResult),
    Batch(BatchResponse),
    Pong,
    Error(String),
}
