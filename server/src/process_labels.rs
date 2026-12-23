//! 文件版本信息按可执行路径复用；服务列表按需刷新，不常驻轮询。
use kkwd_shared::ProcessInfo;
use std::{
    collections::HashMap,
    time::{Duration, Instant},
};
use windows::{
    Win32::{
        Globalization::GetUserDefaultUILanguage,
        Storage::FileSystem::{GetFileVersionInfoSizeW, GetFileVersionInfoW, VerQueryValueW},
        System::{Services::*, SystemInformation::GetWindowsDirectoryW},
    },
    core::{HSTRING, Owned, PCWSTR},
};

#[derive(Default)]
pub struct Labels {
    files: HashMap<String, FileInfo>,
    hosts: Vec<(u32, u64)>,
    services: HashMap<u32, String>,
    refreshed: Option<Instant>,
}

#[derive(Default)]
struct FileInfo {
    title: Option<String>,
    system: bool,
    seen: bool,
}

impl Labels {
    pub fn apply(&mut self, rows: &mut [ProcessInfo]) {
        let hosts: Vec<_> = rows
            .iter()
            .filter(|p| p.name.eq_ignore_ascii_case("svchost.exe"))
            .map(|p| (p.pid, p.creation_time))
            .collect();
        if hosts != self.hosts
            || self
                .refreshed
                .is_none_or(|t| t.elapsed() >= Duration::from_secs(10))
        {
            self.services = service_names();
            self.hosts = hosts;
            self.refreshed = Some(Instant::now());
        }
        let mut buffer = [0u16; 260];
        let n = unsafe { GetWindowsDirectoryW(Some(&mut buffer)) } as usize;
        let root = buffer
            .get(..n)
            .filter(|v| !v.is_empty())
            .map(|v| format!("{}\\", String::from_utf16_lossy(v).to_lowercase()));

        for p in rows {
            p.windows_component = p.pid == 4
                || (p.parent_pid == Some(4)
                    && p.exe.is_none()
                    && matches!(
                        p.name.as_str(),
                        "Registry" | "MemCompression" | "Memory Compression" | "Secure System"
                    ));
            if let Some(path) = &p.exe {
                if !self.files.contains_key(path) {
                    self.files
                        .insert(path.clone(), file_info(path, root.as_deref()));
                }
                let info = self.files.get_mut(path).expect("已缓存进程文件信息");
                info.seen = true;
                p.display_name.clone_from(&info.title);
                p.windows_component |= info.system;
            }
            if p.name.eq_ignore_ascii_case("svchost.exe") {
                let service = self.services.get(&p.pid);
                if p.exe.is_none() && service.is_some() {
                    p.windows_component = true;
                }
                if p.windows_component {
                    p.display_name = service.cloned().or_else(|| Some("服务主机".into()));
                }
            }
        }
        self.files.retain(|_, info| std::mem::take(&mut info.seen));
    }
}

fn file_info(path: &str, root: Option<&str>) -> FileInfo {
    let path = path.strip_prefix(r"\\?\").unwrap_or(path);
    if !matches!(path.as_bytes(), [drive,b':',b'\\',..] if drive.is_ascii_alphabetic()) {
        return FileInfo::default();
    }
    let lower = path.to_lowercase();
    let relative = root.and_then(|r| lower.strip_prefix(r));
    let host = matches!(
        relative,
        Some(r"system32\svchost.exe" | r"syswow64\svchost.exe")
    );
    let component_dir = relative.is_some_and(|p| {
        p.split_once('\\').is_none_or(|(dir, _)| {
            matches!(
                dir,
                "system32" | "syswow64" | "systemapps" | "winsxs" | "servicing"
            )
        })
    });
    let mut info = FileInfo {
        system: host,
        ..Default::default()
    };
    let filename = HSTRING::from(path);
    let size = unsafe { GetFileVersionInfoSizeW(&filename, None) };
    if size == 0 || size > 4 * 1024 * 1024 {
        return info;
    }
    let mut bytes = vec![0u8; size as usize];
    if unsafe { GetFileVersionInfoW(&filename, None, size, bytes.as_mut_ptr().cast()) }.is_err() {
        return info;
    }
    // Translation 的长度单位为字节，字符串长度单位为 UTF-16 码元。
    let query = |key: &str, width: usize| -> Option<&[u8]> {
        let mut ptr = std::ptr::null_mut();
        let mut len = 0;
        unsafe {
            VerQueryValueW(
                bytes.as_ptr().cast(),
                &HSTRING::from(key),
                &mut ptr,
                &mut len,
            )
        }
        .ok()
        .ok()?;
        let start = (ptr as usize).checked_sub(bytes.as_ptr() as usize)?;
        bytes.get(start..start.checked_add(len as usize * width)?)
    };
    let lang = unsafe { GetUserDefaultUILanguage() };
    let mut tables: Vec<_> = query(r"\VarFileInfo\Translation", 1)
        .unwrap_or_default()
        .chunks_exact(4)
        .take(32)
        .map(|b| {
            (
                u16::from_le_bytes([b[0], b[1]]),
                u16::from_le_bytes([b[2], b[3]]),
            )
        })
        .collect();
    tables.sort_by_key(|&(id, _)| id != lang);
    tables.extend([(lang, 1200), (0x409, 1200), (0x409, 1252)]);
    let field = |name: &str| {
        tables.iter().find_map(|(id, cp)| {
            let value = query(&format!(r"\StringFileInfo\{id:04x}{cp:04x}\{name}"), 2)?;
            let text: Vec<_> = value
                .chunks_exact(2)
                .map(|b| u16::from_le_bytes([b[0], b[1]]))
                .take_while(|&c| c != 0)
                .take(256)
                .collect();
            let text = String::from_utf16_lossy(&text).trim().to_owned();
            (!text.is_empty()).then_some(text)
        })
    };
    let product = field("ProductName");
    let windows = product.as_deref().is_some_and(|s| {
        matches!(
            s.replace(['®', '™', ' '], "").to_lowercase().as_str(),
            "microsoftwindowsoperatingsystem"
                | "microsoftwindows操作系统"
                | "microsoftwindows作業系統"
        )
    });
    info.system |= component_dir
        && windows
        && field("CompanyName").is_some_and(|v| v.eq_ignore_ascii_case("Microsoft Corporation"));
    info.title = field("FileDescription").or_else(|| product.filter(|_| !windows));
    info
}

fn service_names() -> HashMap<u32, String> {
    let mut names = HashMap::<u32, String>::new();
    unsafe {
        let Ok(handle) =
            OpenSCManagerW(PCWSTR::null(), PCWSTR::null(), SC_MANAGER_ENUMERATE_SERVICE)
        else {
            return names;
        };
        let manager = Owned::new(handle);
        // 使用按指针对齐的存储，服务名称指针在缓冲区复用前转为自有字符串。
        let mut storage = vec![0usize; 256 * 1024 / size_of::<usize>()];
        let buffer = std::slice::from_raw_parts_mut(
            storage.as_mut_ptr().cast::<u8>(),
            size_of_val(storage.as_slice()),
        );
        let mut resume = 0;
        loop {
            let (mut needed, mut count) = (0, 0);
            let before = resume;
            let result = EnumServicesStatusExW(
                *manager,
                SC_ENUM_PROCESS_INFO,
                SERVICE_WIN32,
                SERVICE_ACTIVE,
                Some(buffer),
                &mut needed,
                &mut count,
                Some(&mut resume),
                PCWSTR::null(),
            );
            if (result.is_err() && needed == 0)
                || count as usize > buffer.len() / size_of::<ENUM_SERVICE_STATUS_PROCESSW>()
            {
                break;
            }
            let entries = std::slice::from_raw_parts(
                buffer.as_ptr().cast::<ENUM_SERVICE_STATUS_PROCESSW>(),
                count as usize,
            );
            for entry in entries {
                let pid = entry.ServiceStatusProcess.dwProcessId;
                if pid == 0 || entry.lpDisplayName.is_null() {
                    continue;
                }
                let Ok(display) = entry.lpDisplayName.to_string() else {
                    continue;
                };
                let title = names.entry(pid).or_default();
                if !title.is_empty() {
                    title.push('、');
                }
                title.push_str(&display);
            }
            if result.is_ok() || resume == before {
                break;
            }
        }
    }
    names
}
