//! 用户配置：默认位于 `~/.kkwd.toml`，首次使用时自动生成密钥。

use std::{
    fs,
    net::SocketAddr,
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, bail};
use base64::{Engine as _, engine::general_purpose::STANDARD};
use kkwd_shared::transport::{generate_keypair, random_psk};
use serde::{Deserialize, Serialize};

pub const DEFAULT_CONFIG_NAME: &str = ".kkwd.toml";
pub const KEY_LEN: usize = 32;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Config {
    #[serde(default)]
    pub server: ServerConfig,
    pub crypto: CryptoConfig,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerConfig {
    #[serde(default = "default_bind")]
    pub bind: String,
    #[serde(default = "default_port")]
    pub port: u16,
    #[serde(default = "default_interval_ms")]
    pub interval_ms: u64,
}

impl Default for ServerConfig {
    fn default() -> Self {
        Self {
            bind: default_bind(),
            port: default_port(),
            interval_ms: default_interval_ms(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CryptoConfig {
    /// base64 编码的 X25519 私钥（32 字节）。
    pub private_key: String,
    /// base64 编码的 X25519 公钥（32 字节）。
    pub public_key: String,
    /// base64 编码的预共享密钥（32 字节）。
    pub pairing_psk: String,
}

fn default_bind() -> String {
    "0.0.0.0".to_owned()
}

fn default_port() -> u16 {
    9876
}

fn default_interval_ms() -> u64 {
    1000
}

/// 默认配置文件路径：`~/.kkwd.toml`。
pub fn default_config_path() -> Result<PathBuf> {
    let home = dirs::home_dir().context("无法定位用户目录")?;
    Ok(home.join(DEFAULT_CONFIG_NAME))
}

/// 与配置文件同目录的 PID 文件，例如 `~/.kkwd.pid`。
pub fn pid_path(config_path: &Path) -> PathBuf {
    config_path.with_extension("pid")
}

/// 与配置文件同目录的日志文件，例如 `~/.kkwd.log`。
pub fn log_path(config_path: &Path) -> PathBuf {
    config_path.with_extension("log")
}

impl Config {
    /// 读取配置；不存在时生成密钥并写入。
    pub fn load_or_create(path: &Path) -> Result<(Self, bool)> {
        if path.exists() {
            let text = fs::read_to_string(path)
                .with_context(|| format!("无法读取配置文件 {}", path.display()))?;
            let config: Config = toml::from_str(&text)
                .with_context(|| format!("配置文件格式错误: {}", path.display()))?;
            config.validate()?;
            Ok((config, false))
        } else {
            let (private_key, public_key) = generate_keypair()?;
            let config = Config {
                server: ServerConfig::default(),
                crypto: CryptoConfig {
                    private_key: STANDARD.encode(private_key),
                    public_key: STANDARD.encode(public_key),
                    pairing_psk: STANDARD.encode(random_psk()),
                },
            };
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)
                    .with_context(|| format!("无法创建目录 {}", parent.display()))?;
            }
            fs::write(path, toml::to_string_pretty(&config)?)
                .with_context(|| format!("无法写入配置文件 {}", path.display()))?;
            Ok((config, true))
        }
    }

    pub fn validate(&self) -> Result<()> {
        self.private_key().context("crypto.private_key")?;
        self.public_key().context("crypto.public_key")?;
        self.psk().context("crypto.pairing_psk")?;
        self.socket_addr().context("server.bind/port")?;
        Ok(())
    }

    pub fn private_key(&self) -> Result<Vec<u8>> {
        decode_key(&self.crypto.private_key)
    }

    pub fn public_key(&self) -> Result<[u8; KEY_LEN]> {
        decode_key(&self.crypto.public_key)?
            .try_into()
            .map_err(|_| anyhow::anyhow!("公钥必须是 {KEY_LEN} 字节"))
    }

    pub fn psk(&self) -> Result<[u8; KEY_LEN]> {
        decode_key(&self.crypto.pairing_psk)?
            .try_into()
            .map_err(|_| anyhow::anyhow!("PSK 必须是 {KEY_LEN} 字节"))
    }

    pub fn socket_addr(&self) -> Result<SocketAddr> {
        format!("{}:{}", self.server.bind, self.server.port)
            .parse()
            .with_context(|| format!("无法解析监听地址 {}:{}", self.server.bind, self.server.port))
    }
}

fn decode_key(encoded: &str) -> Result<Vec<u8>> {
    let bytes = STANDARD
        .decode(encoded.trim())
        .context("不是合法的 base64")?;
    if bytes.len() != KEY_LEN {
        bail!("密钥长度应为 {KEY_LEN} 字节，实际 {} 字节", bytes.len());
    }
    Ok(bytes)
}
