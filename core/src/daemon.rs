//! 后台运行、PID 文件与进程存活检查。

use crate::terminal::file_link;
use std::{
    fs,
    path::{Path, PathBuf},
    thread,
    time::Duration,
};

#[cfg(windows)]
use std::{
    process::{Command, Stdio},
    time::Instant,
};

use anyhow::{Context, Result, bail};
use sysinfo::{Pid, ProcessRefreshKind, ProcessesToUpdate, System};

use crate::config;

pub fn read_pid(path: &Path) -> Option<u32> {
    fs::read_to_string(path).ok()?.trim().parse().ok()
}

pub fn write_pid(path: &Path) -> Result<()> {
    fs::write(path, std::process::id().to_string())
        .with_context(|| format!("无法写入 PID 文件 {}", path.display()))
}

pub fn remove_pid(path: &Path) {
    let _ = fs::remove_file(path);
}

/// 进程是否仍然存在（枚举所有进程，避免被降权进程隐藏）。
pub fn pid_alive(pid: u32) -> bool {
    let Ok(mut sys) = System::new() else {
        return false;
    };
    let pid = Pid::from_u32(pid);
    sys.refresh_processes_specifics(
        ProcessesToUpdate::Some(&[pid]),
        false,
        ProcessRefreshKind::nothing(),
    );
    sys.process(pid).is_some()
}

/// 获取进程的可执行文件路径。
#[cfg(windows)]
pub fn pid_exe(pid: u32) -> Option<PathBuf> {
    crate::elevation::image(pid)
}

#[cfg(not(windows))]
pub fn pid_exe(pid: u32) -> Option<PathBuf> {
    let mut sys = System::new().ok()?;
    let pid = Pid::from_u32(pid);
    sys.refresh_processes_specifics(
        ProcessesToUpdate::Some(&[pid]),
        false,
        ProcessRefreshKind::nothing().with_exe(sysinfo::UpdateKind::Always),
    );
    sys.process(pid)?.exe().map(Path::to_path_buf)
}

pub fn service_exe(config_path: &Path) -> Result<PathBuf> {
    let path = config::Config::read(config_path)?.0.server.path;
    if path.as_os_str().is_empty() {
        std::env::current_exe().context("无法定位 kkwd.exe")
    } else {
        Ok(path)
    }
}

/// 只允许管理当前程序或配置明确指定的服务程序。
pub fn is_our_process(pid: u32, config_path: &Path) -> bool {
    let Some(exe) = pid_exe(pid) else {
        return false;
    };
    std::env::current_exe().is_ok_and(|current| same_exe(&exe, &current))
        || service_exe(config_path).is_ok_and(|expected| same_exe(&exe, &expected))
}

fn same_exe(a: &Path, b: &Path) -> bool {
    a == b || matches!((a.canonicalize(), b.canonicalize()), (Ok(a), Ok(b)) if a == b)
}
pub fn status(config_path: &Path) {
    let pid_file = config::pid_path(config_path);
    println!("配置文件: {}", file_link(config_path));
    println!("日志文件: {}", file_link(&config::log_path(config_path)));
    println!("PID 文件: {}", file_link(&pid_file));

    match read_pid(&pid_file) {
        Some(pid) if pid_alive(pid) => {
            println!("状态    : 运行中 (PID {pid})");
            println!("权限    : {}", privilege_label(pid));
            if let Some(exe) = pid_exe(pid) {
                println!("可执行  : {}", file_link(&exe));
            }
            if !is_our_process(pid, config_path) {
                println!("注意    : 该 PID 不是当前 kkwd 可执行文件，stop 会拒绝结束它");
            }
        }
        Some(_) => println!("状态    : 未运行（存在残留 PID 文件）"),
        None => println!("状态    : 未运行"),
    }
}

/// 停止后台服务。仅当 PID 对应 kkwd 可执行文件时才会结束。
pub fn stop(config_path: &Path) -> Result<()> {
    let pid_file = config::pid_path(config_path);
    let Some(pid) = read_pid(&pid_file) else {
        println!("kkwd 未在后台运行");
        return Ok(());
    };

    if !pid_alive(pid) {
        remove_pid(&pid_file);
        println!("未发现运行中的 kkwd（已清理残留 PID 文件）");
        return Ok(());
    }
    if !is_our_process(pid, config_path) {
        bail!(
            "PID {pid} 不是当前 kkwd 可执行文件，拒绝结束；如确认 PID 文件过期，可删除 {}",
            pid_file.display()
        );
    }

    #[cfg(windows)]
    if crate::elevation::elevated(pid) == Some(true) && !is_elevated()? {
        let exe = pid_exe(pid).context("无法确认服务程序路径")?;
        return crate::elevation::run_as(&exe, &crate::elevation::arguments(config_path, "stop")?);
    }
    crate::win::force_kill(pid).map_err(anyhow::Error::msg)?;
    let mut exited = false;
    for _ in 0..50 {
        if !pid_alive(pid) {
            exited = true;
            break;
        }
        thread::sleep(Duration::from_millis(100));
    }
    if !exited {
        bail!("已发送结束请求，但 PID {pid} 仍未退出");
    }
    remove_pid(&pid_file);
    println!("已停止 kkwd (PID {pid})");
    Ok(())
}

/// 以分离进程方式启动 `kkwd run`，等待 PID 文件出现后返回。
#[cfg(windows)]
pub fn spawn_background(config_path: &Path) -> Result<u32> {
    use std::os::windows::process::CommandExt;

    const DETACHED_PROCESS: u32 = 0x0000_0008;
    const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;

    let exe = service_exe(config_path)?;
    anyhow::ensure!(exe.is_file(), "服务程序不存在：{}", exe.display());
    let config_path = std::path::absolute(config_path)?;
    let log_file_path = config::log_path(&config_path);
    let log_file = fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&log_file_path)
        .with_context(|| format!("无法打开日志文件 {}", log_file_path.display()))?;

    let mut command = Command::new(exe);
    command
        .arg("--config")
        .arg(&config_path)
        .arg("run")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::from(log_file));
    command.creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP);

    let mut child = command.spawn().context("无法启动后台进程")?;
    let pid_file = config::pid_path(&config_path);
    let deadline = Instant::now() + Duration::from_secs(8);

    loop {
        if let Some(pid) = read_pid(&pid_file)
            && pid == child.id()
            && pid_alive(pid)
        {
            return Ok(pid);
        }
        if let Some(status) = child.try_wait()? {
            bail!(
                "后台进程启动失败（{status}），请查看日志: {}",
                log_file_path.display()
            );
        }
        if Instant::now() >= deadline {
            bail!("后台启动超时，请查看日志: {}", log_file_path.display());
        }
        thread::sleep(Duration::from_millis(100));
    }
}

#[cfg(not(windows))]
pub fn spawn_background(_config_path: &Path) -> Result<u32> {
    bail!("后台启动目前仅支持 Windows")
}

#[cfg(windows)]
pub fn is_elevated() -> Result<bool> {
    crate::elevation::elevated(std::process::id()).context("无法确认当前进程权限")
}

pub fn privilege_label(pid: u32) -> &'static str {
    #[cfg(windows)]
    match crate::elevation::elevated(pid) {
        Some(true) => "管理员权限",
        Some(false) => "普通权限",
        None => "权限未知",
    }
    #[cfg(not(windows))]
    {
        let _ = pid;
        "权限未知"
    }
}
