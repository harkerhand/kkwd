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
mod qr;
mod server;
mod win;

use std::{
    collections::HashSet,
    fs,
    io::IsTerminal,
    net::{IpAddr, TcpListener},
    path::{Path, PathBuf},
    sync::{Arc, RwLock},
    time::Duration,
};

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand};
use collector::Collector;
use config::Config;
use kkwd_shared::{
    PROTOCOL_VERSION, PairingBundle, PairingHost, PairingInfo, ServerInfo, Snapshot,
};
use server::ServerState;
use sysinfo::Networks;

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

    let bind_ip: IpAddr = config
        .server
        .bind
        .parse()
        .with_context(|| format!("server.bind 必须是 IP 地址，当前为 {}", config.server.bind))?;
    let hosts = pairing_hosts(bind_ip, &config.server.bind)?;

    let base_info = PairingInfo {
        version: PROTOCOL_VERSION,
        host: hosts[0].host.clone(),
        port: config.server.port,
        server_public_key: config.public_key()?,
        psk: config.psk()?,
    };
    let bundle = PairingBundle::new(&base_info, hosts.clone());
    let qr_payload = bundle.encode()?;

    println!("kkwd 配对信息（令牌包含密钥，请勿泄露）");
    println!("  配置  : {}", config_path.display());
    println!("  地址  :");
    for (index, host) in hosts.iter().enumerate() {
        let info = bundle.pairing_info(host.host.clone());
        let token = info.encode()?;
        let name = host.name.as_deref().unwrap_or("本机地址");
        println!("    [{}] {:<12} {}:{}", index + 1, name, info.host, info.port);
        println!("        令牌: {token}");
    }

    // 只有当标准输出是终端时才打印二维码，避免污染管道 / 脚本输出。
    if std::io::stdout().is_terminal() {
        win::enable_ansi_console();
        println!();
        println!("  扫描下方二维码，App 会逐个测试以上地址并让你选择：");
        println!();
        if let Err(error) = qr::print_qr(&qr_payload) {
            println!("  （二维码生成失败：{error}）");
        }
        println!();
    }

    println!("手机端扫码或复制任一地址的令牌后即可连接；重新生成配置会更换密钥。");
    Ok(())
}

/// 枚举可用于配对的地址。
///
/// - `bind` 是具体 IP 时只返回该地址；
/// - `bind` 是 `0.0.0.0` / `::` 时枚举同族的网卡地址，去掉回环、链路本地和组播；
/// - IPv4 和私有地址排在前面。
fn pairing_hosts(bind: IpAddr, bind_text: &str) -> Result<Vec<PairingHost>> {
    if !bind.is_unspecified() {
        return Ok(vec![PairingHost {
            name: None,
            host: bind.to_string(),
        }]);
    }

    let networks = Networks::new_with_refreshed_list().context("无法枚举网卡")?;
    let mut seen = HashSet::new();
    let mut all_hosts = Vec::new();

    for (interface, data) in &networks {
        for network in data.ip_networks() {
            let address = network.addr;
            if address.is_loopback()
                || address.is_unspecified()
                || address.is_multicast()
                || is_link_local(address)
                || address.is_ipv4() != bind.is_ipv4()
            {
                continue;
            }
            if !seen.insert(address) {
                continue;
            }
            all_hosts.push(PairingHost {
                name: Some(interface.to_string_lossy().into_owned()),
                host: address.to_string(),
            });
        }
    }

    if all_hosts.is_empty() {
        bail!(
            "未找到可用的局域网地址（server.bind = {bind_text}）。请先连接网络，或把 server.bind 设置为具体 IP"
        );
    }

    // 优先过滤 Docker / WSL / 虚拟机等手机通常无法访问的虚拟网卡；
    // 如果过滤后为空（例如只有虚拟网卡），则退回完整列表。
    let physical: Vec<PairingHost> = all_hosts
        .iter()
        .filter(|host| {
            host.name
                .as_deref()
                .is_none_or(|name| !is_virtual_interface(name))
        })
        .cloned()
        .collect();
    let mut hosts = if physical.is_empty() { all_hosts } else { physical };

    hosts.sort_by(|left, right| {
        let left_ip = left.host.parse::<IpAddr>().ok();
        let right_ip = right.host.parse::<IpAddr>().ok();
        let left_rank = (
            u8::from(!matches!(left_ip, Some(IpAddr::V4(_)))),
            u8::from(!is_private(left_ip)),
        );
        let right_rank = (
            u8::from(!matches!(right_ip, Some(IpAddr::V4(_)))),
            u8::from(!is_private(right_ip)),
        );
        left_rank
            .cmp(&right_rank)
            .then_with(|| left.host.cmp(&right.host))
    });

    Ok(hosts)
}

fn is_virtual_interface(name: &str) -> bool {
    let lower = name.to_lowercase();
    [
        "vethernet",
        "hyper-v",
        "wsl",
        "docker",
        "veth",
        "virbr",
        "vmnet",
        "vboxnet",
        "virtualbox",
        "vmware",
        "loopback",
        "bluetooth",
    ]
    .iter()
    .any(|needle| lower.contains(needle))
        || lower.starts_with("br-")
}

fn is_link_local(address: IpAddr) -> bool {
    match address {
        IpAddr::V4(ip) => ip.is_link_local(),
        IpAddr::V6(ip) => (ip.segments()[0] & 0xffc0) == 0xfe80,
    }
}

fn is_private(address: Option<IpAddr>) -> bool {
    match address {
        Some(IpAddr::V4(ip)) => {
            ip.is_private()
                || ip.is_loopback()
                || (ip.octets()[0] == 100 && (ip.octets()[1] & 0xc0) == 0x40)
        }
        Some(IpAddr::V6(ip)) => (ip.segments()[0] & 0xfe00) == 0xfc00,
        None => false,
    }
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
