//! 用户配置：默认位于 `~/kkwd/config.toml`，首次使用时自动生成密钥。

use std::{
    fs,
    io::Write,
    net::SocketAddr,
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, bail};
use base64::{Engine as _, engine::general_purpose::STANDARD};
use kkwd_shared::transport::{generate_keypair, random_psk};
use serde::{Deserialize, Serialize};

pub const DEFAULT_CONFIG_NAME: &str = "config.toml";
pub const KEY_LEN: usize = 32;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Config {
    #[serde(default)]
    pub server: ServerConfig,
    pub crypto: CryptoConfig,
    #[serde(default)]
    pub iperf3: IperfConfig,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct IperfConfig {
    pub path: PathBuf,
    pub port: u16,
}

impl Default for IperfConfig {
    fn default() -> Self {
        Self {
            path: PathBuf::new(),
            port: 5201,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerConfig {
    #[serde(default)]
    pub administrator: bool,
    #[serde(default)]
    pub path: PathBuf,
    #[serde(default = "default_bind")]
    pub bind: String,
    #[serde(default = "default_port")]
    pub port: u16,
}

impl Default for ServerConfig {
    fn default() -> Self {
        Self {
            path: PathBuf::new(),
            administrator: false,
            bind: default_bind(),
            port: default_port(),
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

/// 默认配置文件路径：`~/kkwd/config.toml`。
pub fn default_config_path() -> Result<PathBuf> {
    let home = dirs::home_dir().context("无法定位用户目录")?;
    Ok(home.join("kkwd").join(DEFAULT_CONFIG_NAME))
}

/// 与配置文件同目录的 PID 文件，例如 `~/kkwd/kkwd.pid`。
pub fn pid_path(config_path: &Path) -> PathBuf {
    config_path.with_file_name("kkwd.pid")
}

/// 与配置文件同目录的日志文件，例如 `~/kkwd/kkwd.log`。
pub fn log_path(config_path: &Path) -> PathBuf {
    config_path.with_file_name("kkwd.log")
}

impl Config {
    /// 读取配置；不存在时生成密钥并写入。
    pub fn load_or_create(path: &Path) -> Result<(Self, bool)> {
        if path.try_exists()? {
            Self::read(path)
        } else {
            let (private_key, public_key) = generate_keypair()?;
            let config = Config {
                server: ServerConfig::default(),
                iperf3: IperfConfig::default(),
                crypto: CryptoConfig {
                    private_key: STANDARD.encode(private_key),
                    public_key: STANDARD.encode(public_key),
                    pairing_psk: STANDARD.encode(random_psk()),
                },
            };
            if let Some(parent) = path
                .parent()
                .filter(|parent| !parent.as_os_str().is_empty())
            {
                fs::create_dir_all(parent)
                    .with_context(|| format!("无法创建目录 {}", parent.display()))?;
            }
            let dir = path
                .parent()
                .filter(|p| !p.as_os_str().is_empty())
                .unwrap_or(Path::new("."));
            let mut temp = tempfile::NamedTempFile::new_in(dir)?;
            temp.write_all(toml::to_string_pretty(&config)?.as_bytes())?;
            temp.as_file().sync_all()?;
            match temp.persist_noclobber(path) {
                Ok(_) => Ok((config, true)),
                Err(e) if e.error.kind() == std::io::ErrorKind::AlreadyExists => Self::read(path),
                Err(e) => {
                    Err(e.error).with_context(|| format!("无法写入配置文件 {}", path.display()))
                }
            }
        }
    }

    pub(crate) fn read(path: &Path) -> Result<(Self, bool)> {
        let text = fs::read_to_string(path)
            .with_context(|| format!("无法读取配置文件 {}", path.display()))?;
        // TOML 解析器的完整错误可能包含私钥原文。
        let config: Config = toml::from_str(&text)
            .map_err(|_| anyhow::anyhow!("配置文件格式错误: {}", path.display()))?;
        config.validate()?;
        Ok((config, false))
    }

    pub fn validate(&self) -> Result<()> {
        self.private_key().context("crypto.private_key")?;
        self.public_key().context("crypto.public_key")?;
        self.psk().context("crypto.pairing_psk")?;
        if !self.server.path.as_os_str().is_empty() {
            anyhow::ensure!(
                self.server.path.is_absolute()
                    && self
                        .server
                        .path
                        .file_name()
                        .is_some_and(|name| name.eq_ignore_ascii_case("kkwd.exe")),
                "服务程序路径须为以 kkwd.exe 结尾的绝对路径"
            );
        }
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
