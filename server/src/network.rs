//! 网卡与进程共用按需采样周期，速率按单调时钟的实际间隔计算。
use kkwd_shared::NetworkInfo;
use std::{collections::HashMap, time::Instant};
use sysinfo::{InterfaceOperationalState, Networks};

struct Baseline {
    received: u64,
    sent: u64,
    model: Option<String>,
}

#[derive(Default)]
pub struct Traffic {
    interfaces: Option<Networks>,
    previous: HashMap<(String, String), Baseline>,
    timestamp: Option<Instant>,
}

impl Traffic {
    pub fn sample(&mut self) -> Vec<NetworkInfo> {
        if self.interfaces.is_none() {
            self.interfaces = Networks::new().ok();
        }
        let Some(interfaces) = self.interfaces.as_mut() else {
            return vec![];
        };
        interfaces.refresh(true);
        let now = Instant::now();
        let elapsed = self
            .timestamp
            .replace(now)
            .map(|t| now.duration_since(t).as_secs_f64());
        let mut previous = std::mem::take(&mut self.previous);
        let mut result = Vec::new();
        for (alias, data) in &*interfaces {
            let name = alias.to_string_lossy().into_owned();
            if !matches!(data.operational_state(), InterfaceOperationalState::Up)
                || data.mac_address().is_unspecified()
                || crate::is_virtual_interface(&name)
            {
                continue;
            }
            let mac = data.mac_address().to_string();
            let key = (name.clone(), mac.clone());
            let old = previous.remove(&key);
            let model = old
                .as_ref()
                .map(|b| b.model.clone())
                .unwrap_or_else(|| adapter_model(&name));
            let received = data.total_received();
            let sent = data.total_transmitted();
            self.previous.insert(
                key,
                Baseline {
                    received,
                    sent,
                    model: model.clone(),
                },
            );
            let Some(model) = model else { continue };
            let ip = data
                .ip_networks()
                .iter()
                .map(|net| net.addr)
                .filter(|ip| {
                    !ip.is_loopback()
                        && !ip.is_unspecified()
                        && !ip.is_multicast()
                        && !crate::is_link_local(*ip)
                })
                .min_by_key(|ip| ip.is_ipv6())
                .map(|ip| ip.to_string());
            // 新接入、重置或计数器回退时只建立基线，不能把累计流量当作速率。
            let rate = |total: u64, prior: u64| -> Option<u64> {
                let seconds = elapsed?;
                if seconds <= 0.0 {
                    return None;
                }
                Some((total.checked_sub(prior)? as f64 / seconds).round() as u64)
            };
            result.push(NetworkInfo {
                name,
                model,
                mac,
                ip,
                received,
                sent,
                download_bps: old.as_ref().and_then(|b| rate(received, b.received)),
                upload_bps: old.as_ref().and_then(|b| rate(sent, b.sent)),
            });
        }
        result.sort_by(|a, b| a.name.cmp(&b.name));
        result
    }
}

#[cfg(windows)]
fn adapter_model(name: &str) -> Option<String> {
    use windows::{
        Win32::NetworkManagement::IpHelper::{
            ConvertInterfaceAliasToLuid, GetIfEntry2, MIB_IF_ROW2,
        },
        core::HSTRING,
    };
    let mut row = MIB_IF_ROW2::default();
    unsafe {
        if ConvertInterfaceAliasToLuid(&HSTRING::from(name), &mut row.InterfaceLuid).is_err()
            || GetIfEntry2(&mut row).is_err()
        {
            return Some(String::new());
        }
    }
    // MIB_IF_ROW2 的最低位为 HardwareInterface。
    if row.InterfaceAndOperStatusFlags._bitfield & 1 == 0 {
        return None;
    }
    let len = row
        .Description
        .iter()
        .position(|&c| c == 0)
        .unwrap_or(row.Description.len());
    Some(String::from_utf16_lossy(&row.Description[..len]))
}

#[cfg(not(windows))]
fn adapter_model(_: &str) -> Option<String> {
    Some(String::new())
}
