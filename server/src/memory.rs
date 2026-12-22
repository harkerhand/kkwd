//! 只在启动时读取一次内存条信息，不发送序列号等硬件标识。
pub fn description(total_bytes: u64) -> String {
    #[cfg(windows)]
    if let Some(summary) = firmware().and_then(|data| modules(data.get(8..)?)) {
        return summary;
    }
    if total_bytes == 0 {
        return String::new();
    }
    format!("{:.1} GB", total_bytes as f64 / 1_073_741_824.0)
}

#[cfg(windows)]
fn firmware() -> Option<Vec<u8>> {
    use windows::Win32::System::SystemInformation::{GetSystemFirmwareTable, RSMB};

    // SAFETY: 第一次只查询长度，第二次传入独占、长度与分配大小一致的缓冲区。
    let size = unsafe { GetSystemFirmwareTable(RSMB, 0, None) };
    if !(8..=16 * 1024 * 1024).contains(&size) {
        return None;
    }
    let mut data = vec![0; size as usize];
    let written = unsafe { GetSystemFirmwareTable(RSMB, 0, Some(&mut data)) };
    (written == size).then_some(data)
}

#[cfg(windows)]
fn modules(mut table: &[u8]) -> Option<String> {
    let mut counts = std::collections::BTreeMap::new();
    while !table.is_empty() && table[0] != 127 {
        let len = *table.get(1)? as usize;
        if len < 4 {
            return None;
        }
        let record = table.get(..len)?;
        // 每条定长结构后面跟随以两个 NUL 结束的字符串区。
        let strings = table.get(len..)?;
        let end = strings.windows(2).position(|pair| pair == [0, 0])?;
        table = strings.get(end + 2..)?;
        if record[0] != 17 {
            continue;
        }
        let word = |offset: usize| {
            Some(u16::from_le_bytes(
                record.get(offset..offset + 2)?.try_into().ok()?,
            ))
        };
        let mib = match word(0x0c)? {
            0 => continue,
            0xffff => return None,
            0x7fff => u32::from_le_bytes(record.get(0x1c..0x20)?.try_into().ok()?) & 0x7fff_ffff,
            n if n & 0x8000 != 0 => u32::from(n & 0x7fff) / 1024,
            n => u32::from(n),
        };
        if mib == 0 {
            return None;
        }
        let kind = match record.get(0x12)? {
            0x12 => "DDR",
            0x13 => "DDR2",
            0x18 => "DDR3",
            0x1a => "DDR4",
            0x1d => "LPDDR3",
            0x1e => "LPDDR4",
            0x22 => "DDR5",
            0x23 => "LPDDR5",
            _ => "",
        };
        let mut label = kind.to_owned();
        // 优先使用实际配置速率，其次使用标称速率。
        if let Some(speed) = [word(0x20), word(0x15)]
            .into_iter()
            .flatten()
            .find(|n| *n > 0 && *n < u16::MAX)
        {
            label.push_str(&format!(" {speed} MT/s"));
        }
        if mib % 1024 == 0 {
            label.push_str(&format!(" {} GB", mib / 1024));
        } else {
            label.push_str(&format!(" {mib} MB"));
        }
        *counts.entry(label.trim().to_owned()).or_insert(0usize) += 1;
    }
    if counts.is_empty() {
        return None;
    }
    Some(
        counts
            .into_iter()
            .map(|(label, n)| {
                if n == 1 {
                    label
                } else {
                    format!("{label} × {n}")
                }
            })
            .collect::<Vec<_>>()
            .join(" + "),
    )
}
