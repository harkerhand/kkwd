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
use sysinfo::{Pid, ProcessRefreshKind, ProcessesToUpdate, System, UpdateKind};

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
pub fn pid_exe(pid: u32) -> Option<PathBuf> {
    let mut sys = System::new().ok()?;
    let pid = Pid::from_u32(pid);
    sys.refresh_processes_specifics(
        ProcessesToUpdate::Some(&[pid]),
        false,
        ProcessRefreshKind::nothing().with_exe(UpdateKind::Always),
    );
    sys.process(pid)?.exe().map(Path::to_path_buf)
}

/// 判断 PID 是否属于当前 kkwd 可执行文件，避免 PID 复用时误杀。
pub fn is_our_process(pid: u32) -> bool {
    let Some(exe) = pid_exe(pid) else {
        return false;
    };
    let Some(current) = std::env::current_exe().ok() else {
        return false;
    };
    same_exe(&exe, &current)
}

fn same_exe(a: &Path, b: &Path) -> bool {
    if a.to_string_lossy()
        .eq_ignore_ascii_case(&b.to_string_lossy())
    {
        return true;
    }
    match (a.file_name(), b.file_name()) {
        (Some(left), Some(right)) => left
            .to_string_lossy()
            .eq_ignore_ascii_case(&right.to_string_lossy()),
        _ => false,
    }
}

pub fn status(config_path: &Path) {
    let pid_file = config::pid_path(config_path);
    println!("配置文件: {}", file_link(config_path));
    println!("日志文件: {}", file_link(&config::log_path(config_path)));
    println!("PID 文件: {}", file_link(&pid_file));

    match read_pid(&pid_file) {
        Some(pid) if pid_alive(pid) => {
            println!("状态    : 运行中 (PID {pid})");
            if let Some(exe) = pid_exe(pid) {
                println!("可执行  : {}", file_link(&exe));
            }
            if !is_our_process(pid) {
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
    if !is_our_process(pid) {
        bail!(
            "PID {pid} 不是当前 kkwd 可执行文件，拒绝结束；如确认 PID 文件过期，可删除 {}",
            pid_file.display()
        );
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

    let exe = std::env::current_exe().context("无法定位 kkwd.exe")?;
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
