use anyhow::{Context, Result, ensure};
use std::{
    os::windows::ffi::OsStringExt,
    path::{Path, PathBuf},
};
use windows::{
    Win32::{
        Foundation::{HANDLE, WAIT_OBJECT_0},
        Security::{GetTokenInformation, TOKEN_ELEVATION, TOKEN_QUERY, TokenElevation},
        System::{
            Com::{COINIT_APARTMENTTHREADED, CoInitializeEx, CoUninitialize},
            Threading::*,
        },
        UI::{Shell::*, WindowsAndMessaging::SW_HIDE},
    },
    core::{HSTRING, Owned, PWSTR, w},
};

fn process(pid: u32) -> windows::core::Result<Owned<HANDLE>> {
    unsafe {
        Ok(Owned::new(OpenProcess(
            PROCESS_QUERY_LIMITED_INFORMATION,
            false,
            pid,
        )?))
    }
}

pub fn image(pid: u32) -> Option<PathBuf> {
    let handle = process(pid).ok()?;
    let mut buf = vec![0u16; 32768];
    let mut len = buf.len() as u32;
    unsafe {
        QueryFullProcessImageNameW(
            *handle,
            PROCESS_NAME_FORMAT(0),
            PWSTR(buf.as_mut_ptr()),
            &mut len,
        )
        .ok()?;
    }
    Some(std::ffi::OsString::from_wide(&buf[..len as usize]).into())
}

pub fn elevated(pid: u32) -> Option<bool> {
    let handle = process(pid).ok()?;
    unsafe {
        let mut raw = HANDLE::default();
        OpenProcessToken(*handle, TOKEN_QUERY, &mut raw).ok()?;
        let token = Owned::new(raw);
        let mut value = TOKEN_ELEVATION::default();
        let mut returned = 0;
        GetTokenInformation(
            *token,
            TokenElevation,
            Some((&raw mut value).cast()),
            size_of::<TOKEN_ELEVATION>() as u32,
            &mut returned,
        )
        .ok()?;
        Some(value.TokenIsElevated != 0)
    }
}

/// Run a fixed management verb with the Windows consent dialog. No shell parsing.
pub fn run_as(exe: &Path, args: &str) -> Result<()> {
    let file = HSTRING::from(exe.as_os_str());
    let params = HSTRING::from(args);
    let mut info = SHELLEXECUTEINFOW {
        cbSize: size_of::<SHELLEXECUTEINFOW>() as u32,
        fMask: SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC,
        lpVerb: w!("runas"),
        lpFile: windows::core::PCWSTR(file.as_ptr()),
        lpParameters: windows::core::PCWSTR(params.as_ptr()),
        nShow: SW_HIDE.0,
        ..Default::default()
    };
    unsafe {
        let initialized = CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok();
        let result = ShellExecuteExW(&mut info);
        if initialized {
            CoUninitialize();
        }
        result.context("未能获得管理员授权")?;
        ensure!(!info.hProcess.is_invalid(), "未取得提权进程句柄");
        let child = Owned::new(info.hProcess);
        ensure!(
            WaitForSingleObject(*child, 30000) == WAIT_OBJECT_0,
            "等待管理员操作超时"
        );
        let mut code = 0;
        GetExitCodeProcess(*child, &mut code)?;
        ensure!(
            code == 0,
            "管理员操作失败（退出码 {code}），请检查服务日志或任务计划程序"
        );
    }
    Ok(())
}

pub fn arguments(config: &Path, verb: &str) -> Result<String> {
    let path = std::path::absolute(config)?;
    let text = path.to_str().context("配置文件路径编码无效")?;
    ensure!(
        !text.contains('"') && !text.ends_with('\\'),
        "配置文件路径无效"
    );
    Ok(format!("--config \"{text}\" {verb}"))
}
