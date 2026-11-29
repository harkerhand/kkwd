//! kkwd —— Windows 局域网进程监控与控制服务。
//!
//! 手机端与电脑之间使用自定义加密 TCP 协议：
//! Noise（X25519 + ChaCha20-Poly1305 + PSK）握手，postcard 二进制消息。
//!
//! CLI：
//! - `kkwd pair`    显示配对信息（地址 + 令牌）
//! - `kkwd start`   后台启动
//! - `kkwd stop`    停止后台服务
//! - `kkwd status`  查看状态
//! - `kkwd run`     前台运行（调试用）

mod collector;
mod config;
mod daemon;
mod server;
mod win;

use std::{
    fs,
    net::{IpAddr, TcpListener},
    path::{Path, PathBuf},
    sync::{Arc, RwLock},
    time::Duration,
};

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand};
use collector::Collector;
use config::Config;
use kkwd_shared::{PROTOCOL_VERSION, PairingInfo, ServerInfo, Snapshot};
use server::ServerState;

#[derive(Parser, Debug)]
#[command(name = "kkwd", version, about = "Windows 局域网进程监控与控制服务")]
struct Cli {
    /// 配置文件路径（默认 ~/.kkwd.toml）
    #[arg(long, global = true, env = "KKWD_CONFIG", value_name = "PATH")]
    config: Option<PathBuf>,

    #[command(subcommand)]
    command: Commands,
}

#[derive(Subcommand, Debug)]
enum Commands {
    /// 前台运行服务（调试用）
    Run,
    /// 后台启动服务
    Start,
    /// 停止后台服务
    Stop,
    /// 查看运行状态
    Status,
    /// 显示手机端配对信息
    Pair,
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    let config_path = match cli.config {
        Some(path) => path,
        None => config::default_config_path()?,
    };

    match cli.command {
        Commands::Run => run_foreground(&config_path),
        Commands::Start => start_background(&config_path),
        Commands::Stop => daemon::stop(&config_path),
        Commands::Status => {
            daemon::status(&config_path);
            Ok(())
        }
        Commands::Pair => print_pairing(&config_path),
    }
}

fn run_foreground(config_path: &Path) -> Result<()> {
    let (config, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", config_path.display());
    }

    let pid_file = config::pid_path(config_path);
    if let Some(pid) = daemon::read_pid(&pid_file) {
        if daemon::pid_alive(pid) && daemon::is_our_process(pid) {
            bail!("kkwd 已在运行 (PID {pid})");
        }
        let _ = fs::remove_file(&pid_file);
    }

    let addr = config.socket_addr()?;
    let listener =
        TcpListener::bind(addr).with_context(|| format!("无法监听 {addr}（端口是否被占用？）"))?;
    daemon::write_pid(&pid_file)?;

    let pid_for_handler = pid_file.clone();
    let _ = ctrlc::set_handler(move || {
        let _ = fs::remove_file(&pid_for_handler);
        std::process::exit(0);
    });

    let interval_ms = config.server.interval_ms.max(250);
    let interval = Duration::from_millis(interval_ms);
    let started_at_ms = collector::now_ms();
    let placeholder = Snapshot {
        seq: 0,
        timestamp_ms: started_at_ms,
        system: Default::default(),
        processes: Vec::new(),
    };
    let latest = Arc::new(RwLock::new(Arc::new(placeholder)));
    let (ready_tx, ready_rx) = std::sync::mpsc::channel();

    {
        let latest = latest.clone();
        std::thread::Builder::new()
            .name("kkwd-collector".to_owned())
            .spawn(move || {
                let mut collector = match Collector::new() {
                    Ok(collector) => collector,
                    Err(error) => {
                        eprintln!("采集初始化失败: {error}");
                        return;
                    }
                };
                let info = collector.server_info(interval_ms, started_at_ms);
                std::thread::sleep(sysinfo::MINIMUM_CPU_UPDATE_INTERVAL);
                *latest.write().unwrap() = Arc::new(collector.tick());
                if ready_tx.send(info).is_err() {
                    return;
                }
                loop {
                    std::thread::sleep(interval);
                    *latest.write().unwrap() = Arc::new(collector.tick());
                }
            })
            .context("无法启动采集线程")?;
    }

    let info = ready_rx.recv().context("采集初始化失败")?;
    let state = Arc::new(ServerState { latest, info });

    print_banner(&config, config_path, &pid_file, &state.info);

    server::serve(listener, state, config.private_key()?, config.psk()?)
}

fn start_background(config_path: &Path) -> Result<()> {
    let (_, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", config_path.display());
    }

    let pid_file = config::pid_path(config_path);
    if let Some(pid) = daemon::read_pid(&pid_file) {
        if daemon::pid_alive(pid) && daemon::is_our_process(pid) {
            println!("kkwd 已在运行 (PID {pid})");
            return Ok(());
        }
        let _ = fs::remove_file(&pid_file);
    }

    let pid = daemon::spawn_background(config_path)?;
    println!("kkwd 已在后台启动 (PID {pid})");
    println!("  配置: {}", config_path.display());
    println!("  日志: {}", config::log_path(config_path).display());
    println!("  配对: kkwd --config {} pair", config_path.display());
    println!("  停止: kkwd --config {} stop", config_path.display());
    Ok(())
}

fn print_pairing(config_path: &Path) -> Result<()> {
    let (config, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", config_path.display());
    }

    let host = pairing_host(&config.server.bind)?;
    let info = PairingInfo {
        version: PROTOCOL_VERSION,
        host,
        port: config.server.port,
        server_public_key: config.public_key()?,
        psk: config.psk()?,
    };
    let token = info.encode()?;

    println!("kkwd 配对信息（令牌包含密钥，请勿泄露）");
    println!("  地址  : {}:{}", info.host, info.port);
    println!("  令牌  : {token}");
    println!("  配置  : {}", config_path.display());
    println!("手机端保存令牌后即可连接；重新生成配置会更换密钥。");
    Ok(())
}

fn pairing_host(bind: &str) -> Result<String> {
    let ip: IpAddr = bind
        .parse()
        .with_context(|| format!("server.bind 必须是 IP 地址，当前为 {bind}"))?;
    Ok(if ip.is_unspecified() {
        lan_ip()
            .map(|ip| ip.to_string())
            .unwrap_or_else(|| "<本机IP>".to_owned())
    } else {
        ip.to_string()
    })
}

/// 探测本机在局域网中的地址（UDP connect 不会真的发包）。
fn lan_ip() -> Option<IpAddr> {
    let socket = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("8.8.8.8:80").ok()?;
    Some(socket.local_addr().ok()?.ip())
}

fn print_banner(config: &Config, config_path: &Path, pid_file: &Path, info: &ServerInfo) {
    println!();
    println!("kkwd 已启动");
    println!("  监听: {}:{}", config.server.bind, config.server.port);
    println!("  采集: {} ms", info.interval_ms);
    println!("  配置: {}", config_path.display());
    println!("  PID : {}（{}）", std::process::id(), pid_file.display());
    println!("  配对: kkwd --config {} pair", config_path.display());
    println!("  提示: 首次运行请在 Windows 防火墙允许“专用网络”；结束管理员/系统进程需管理员权限");
    println!();
}
