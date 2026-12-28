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
#[cfg(windows)]
mod frequency;
mod icons;
mod iperf;
mod logging;
mod memory;
mod network;
#[cfg(windows)]
mod process_labels;
mod qr;
#[cfg(all(windows, target_arch = "x86_64"))]
mod sensors;
mod server;
use kkwd_core::{
    config, daemon, is_link_local, is_virtual_interface, pairing_bundle, start_background, win,
};

use kkwd_core::terminal::file_link;
use std::{
    fs,
    io::IsTerminal,
    net::TcpListener,
    path::{Path, PathBuf},
    sync::Arc,
};

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand};
use collector::spawn_sampler;
use config::Config;
use kkwd_shared::ServerInfo;
use server::ServerState;

#[derive(Parser, Debug)]
#[command(name = "kkwd", version, about = "Windows 局域网进程监控与控制服务")]
struct Cli {
    /// 配置文件路径（默认 ~/kkwd/config.toml）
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
    if std::io::stdout().is_terminal() {
        win::enable_ansi_console();
    }
    let config_path = cli.config.map_or_else(config::default_config_path, Ok)?;
    let result = match cli.command {
        Commands::Run => run_foreground(&config_path),
        Commands::Start => start_background(&config_path),
        Commands::Stop => daemon::stop(&config_path),
        Commands::Status => {
            daemon::status(&config_path);
            Ok(())
        }
        Commands::Pair => print_pairing(&config_path),
    };
    if let Err(error) = &result {
        log::error!("命令执行失败: {error:#}");
    }
    result
}

fn run_foreground(config_path: &Path) -> Result<()> {
    let (config, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", file_link(config_path));
    }

    let pid_file = config::pid_path(config_path);
    if let Some(pid) = daemon::read_pid(&pid_file) {
        if daemon::pid_alive(pid) {
            if !daemon::is_our_process(pid, config_path) {
                bail!("PID {pid} 的程序路径与配置不符，请检查 server.path 和 PID 文件");
            }
            bail!("kkwd 已在运行 (PID {pid})");
        }
        let _ = fs::remove_file(&pid_file);
    }

    let addr = config.socket_addr()?;
    let listener =
        TcpListener::bind(addr).with_context(|| format!("无法监听 {addr}（端口是否被占用？）"))?;
    logging::init(&config::log_path(config_path))?;
    daemon::write_pid(&pid_file)?;
    log::info!(
        "服务启动: PID={}, 监听={addr}, 配置={}",
        std::process::id(),
        config_path.display()
    );

    let pid_for_handler = pid_file.clone();
    let _ = ctrlc::set_handler(move || {
        log::info!("服务收到停止信号");
        let _ = fs::remove_file(&pid_for_handler);
        std::process::exit(0);
    });

    // 不做后台定时采样：采样线程只在收到手机的快照请求时才刷新 sysinfo。
    let started_at_ms = collector::now_ms();
    let (samplers, mut info) = spawn_sampler(started_at_ms)?;
    let iperf = iperf::Launcher::configured(&config.iperf3, config.server.port);
    info.iperf3_enabled = iperf.is_some();
    let state = Arc::new(ServerState {
        samplers,
        info,
        iperf,
    });

    print_banner(&config, config_path, &pid_file, &state.info);

    server::serve(listener, state, config.private_key()?, config.psk()?)
}

fn print_pairing(config_path: &Path) -> Result<()> {
    let (config, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", file_link(config_path));
    }

    let bundle = pairing_bundle(&config)?;
    let hosts = &bundle.hosts;
    let qr_payload = bundle.encode()?;

    println!("kkwd 配对信息（令牌包含密钥，请勿泄露）");
    println!("  配置  : {}", file_link(config_path));
    println!("  地址  :");
    for (index, host) in hosts.iter().enumerate() {
        let info = bundle.pairing_info(host.host.clone());
        let token = info.encode()?;
        let name = host.name.as_deref().unwrap_or("本机地址");
        println!(
            "    [{}] {:<12} {}:{}",
            index + 1,
            name,
            info.host,
            info.port
        );
        println!("        令牌: {token}");
    }

    // 只有当标准输出是终端时才打印二维码，避免污染管道 / 脚本输出。
    if std::io::stdout().is_terminal() {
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

fn print_banner(config: &Config, config_path: &Path, pid_file: &Path, info: &ServerInfo) {
    println!();
    println!("kkwd 已启动");
    println!("  监听: {}:{}", config.server.bind, config.server.port);
    println!("  采样: 按请求触发（最小 {} ms）", info.interval_ms);
    println!("  配置: {}", file_link(config_path));
    println!("  日志: {}", file_link(&config::log_path(config_path)));
    println!("  PID : {}（{}）", std::process::id(), file_link(pid_file));
    println!("  配对: kkwd --config {} pair", file_link(config_path));
    println!("  提示: 首次运行请在 Windows 防火墙允许“专用网络”；结束管理员/系统进程需管理员权限");
    println!();
}
