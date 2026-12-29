pub mod config;
pub mod daemon;
#[cfg(windows)]
pub mod elevation;
pub mod terminal;
pub mod win;

use anyhow::{Context, Result, bail};
use config::Config;
use kkwd_shared::{PairingBundle, PairingHost, PairingInfo};
use std::{collections::HashSet, fs, net::IpAddr, path::Path};
use sysinfo::Networks;
use terminal::file_link;

pub fn start_background(config_path: &Path) -> Result<()> {
    let (settings, created) = Config::load_or_create(config_path)?;
    if created {
        println!("已生成配置文件: {}", file_link(config_path));
    }

    let pid_file = config::pid_path(config_path);
    if let Some(pid) = daemon::read_pid(&pid_file) {
        if daemon::pid_alive(pid) {
            if !daemon::is_our_process(pid, config_path) {
                bail!("PID {pid} 的程序路径与配置不符，请检查 server.path 和 PID 文件");
            }
            println!("kkwd 已在运行 (PID {pid})");
            return Ok(());
        }
        let _ = fs::remove_file(&pid_file);
    }

    #[cfg(windows)]
    if settings.server.administrator && !daemon::is_elevated()? {
        let exe = daemon::service_exe(config_path)?;
        elevation::run_as(&exe, &elevation::arguments(config_path, "start")?)?;
        let pid = daemon::read_pid(&pid_file).context("未找到已启动的管理员服务")?;
        anyhow::ensure!(
            daemon::is_our_process(pid, config_path) && elevation::elevated(pid) == Some(true),
            "无法确认服务已以管理员身份启动"
        );
        return Ok(());
    }
    #[cfg(not(windows))]
    let _ = settings;
    let pid = daemon::spawn_background(config_path)?;
    println!("kkwd 已在后台启动 (PID {pid})");
    println!("  配置: {}", file_link(config_path));
    println!("  日志: {}", file_link(&config::log_path(config_path)));
    println!("  配对: kkwd --config {} pair", file_link(config_path));
    println!("  停止: kkwd --config {} stop", file_link(config_path));
    Ok(())
}

pub fn pairing_bundle(config: &Config) -> Result<PairingBundle> {
    let bind_ip: IpAddr =
        config.server.bind.parse().with_context(|| {
            format!("server.bind 必须是 IP 地址，当前为 {}", config.server.bind)
        })?;
    let hosts = pairing_hosts(bind_ip, &config.server.bind)?;

    let base_info = PairingInfo {
        host: hosts[0].host.clone(),
        port: config.server.port,
        server_public_key: config.public_key()?,
        psk: config.psk()?,
    };
    Ok(PairingBundle::new(&base_info, hosts))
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
    let mut hosts = if physical.is_empty() {
        all_hosts
    } else {
        physical
    };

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

pub fn is_virtual_interface(name: &str) -> bool {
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

pub fn is_link_local(address: IpAddr) -> bool {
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
