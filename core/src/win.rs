//! Windows 上结束进程的两种方式。
//!
//! - 优雅结束：向该进程的顶层窗口发送 `WM_CLOSE`（相当于用户点窗口的关闭按钮）。
//!   Windows 没有通用的“请自行退出”信号；控制台/服务进程通常没有窗口，只能强制结束。
//! - 强制结束：`TerminateProcess`。

#[cfg(windows)]
mod imp {
    use kkwd_shared::ProcessId;
    use windows::Win32::Foundation::{CloseHandle, HWND, LPARAM, WPARAM};
    use windows::Win32::Foundation::{FILETIME, HANDLE};
    use windows::Win32::System::Console::{
        CONSOLE_MODE, ENABLE_VIRTUAL_TERMINAL_PROCESSING, GetConsoleMode, GetStdHandle,
        STD_OUTPUT_HANDLE, SetConsoleMode, SetConsoleOutputCP,
    };
    use windows::Win32::System::Threading::{
        GetProcessTimes, PROCESS_ACCESS_RIGHTS, PROCESS_QUERY_LIMITED_INFORMATION,
    };
    use windows::Win32::System::Threading::{OpenProcess, PROCESS_TERMINATE, TerminateProcess};
    use windows::Win32::UI::WindowsAndMessaging::{
        EnumWindows, GW_OWNER, GetWindow, GetWindowThreadProcessId, IsWindowVisible, PostMessageW,
        WM_CLOSE,
    };
    use windows::core::BOOL;

    struct ProcessHandle(HANDLE);

    impl Drop for ProcessHandle {
        fn drop(&mut self) {
            unsafe {
                let _ = CloseHandle(self.0);
            }
        }
    }

    impl ProcessHandle {
        fn open(pid: u32, access: PROCESS_ACCESS_RIGHTS) -> Result<Self, String> {
            unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | access, false, pid) }
                .map(Self)
                .map_err(|error| describe_open_error(&error))
        }

        fn creation(&self) -> Result<u64, String> {
            let mut created = FILETIME::default();
            unsafe {
                GetProcessTimes(
                    self.0,
                    &mut created,
                    &mut FILETIME::default(),
                    &mut FILETIME::default(),
                    &mut FILETIME::default(),
                )
            }
            .map_err(|e| format!("读取进程创建时间失败: {e}"))?;
            Ok((u64::from(created.dwHighDateTime) << 32) | u64::from(created.dwLowDateTime))
        }

        fn verified(target: ProcessId, access: PROCESS_ACCESS_RIGHTS) -> Result<Self, String> {
            let handle = Self::open(target.pid, access)?;
            super::verify_identity(target.creation_time, handle.creation()?)?;
            Ok(handle)
        }
    }

    pub fn creation_time(pid: u32) -> Option<u64> {
        ProcessHandle::open(pid, PROCESS_ACCESS_RIGHTS(0))
            .ok()?
            .creation()
            .ok()
    }

    pub fn kill_verified(target: ProcessId) -> Result<(), String> {
        let handle = ProcessHandle::verified(target, PROCESS_TERMINATE)?;
        unsafe { TerminateProcess(handle.0, 1) }.map_err(|e| format!("终止进程失败: {e}"))
    }

    struct CloseCtx {
        pid: u32,
        windows: usize,
    }

    unsafe extern "system" fn close_windows_of_process(hwnd: HWND, lparam: LPARAM) -> BOOL {
        // SAFETY: `lparam` 指向 `request_close` 中存活的 `CloseCtx`。
        let ctx = unsafe { &mut *(lparam.0 as *mut CloseCtx) };

        let mut window_pid = 0u32;
        unsafe { GetWindowThreadProcessId(hwnd, Some(&mut window_pid as *mut u32)) };

        // 只处理属于目标进程、可见、无所有者的顶层窗口。
        let is_top_level = unsafe { GetWindow(hwnd, GW_OWNER) }.is_err();
        let is_visible = unsafe { IsWindowVisible(hwnd) }.as_bool();
        if window_pid == ctx.pid && is_top_level && is_visible {
            let posted = unsafe { PostMessageW(Some(hwnd), WM_CLOSE, WPARAM(0), LPARAM(0)) };
            if posted.is_ok() {
                ctx.windows += 1;
            }
        }

        // 继续枚举。
        BOOL::from(true)
    }

    /// 让传统 Windows 控制台支持 ANSI 转义序列与 UTF-8 输出。
    pub fn enable_ansi_console() {
        unsafe {
            if let Ok(handle) = GetStdHandle(STD_OUTPUT_HANDLE) {
                let mut mode = CONSOLE_MODE(0);
                if GetConsoleMode(handle, &mut mode).is_ok() {
                    let _ = SetConsoleMode(handle, mode | ENABLE_VIRTUAL_TERMINAL_PROCESSING);
                }
            }
            // 二维码使用半块字符 `▀`，需要 UTF-8 代码页。
            let _ = SetConsoleOutputCP(65001);
        }
    }

    /// 向进程的所有顶层窗口发送 `WM_CLOSE`，返回发送成功的窗口数。
    pub fn request_close(target: ProcessId) -> Result<usize, String> {
        let _handle = ProcessHandle::verified(target, PROCESS_ACCESS_RIGHTS(0))?;
        let pid = target.pid;
        let mut ctx = CloseCtx { pid, windows: 0 };
        unsafe {
            EnumWindows(
                Some(close_windows_of_process),
                LPARAM(&mut ctx as *mut CloseCtx as isize),
            )
        }
        .map_err(|error| format!("枚举窗口失败: {error}"))?;
        Ok(ctx.windows)
    }

    /// 强制结束进程（`TerminateProcess`）。
    pub fn force_kill(pid: u32) -> Result<(), String> {
        unsafe {
            let handle = OpenProcess(PROCESS_TERMINATE, false, pid)
                .map_err(|error| describe_open_error(&error))?;
            let result = TerminateProcess(handle, 1);
            let _ = CloseHandle(handle);
            result.map_err(|error| format!("终止进程失败: {error}"))
        }
    }

    fn describe_open_error(error: &windows::core::Error) -> String {
        match error.code().0 as u32 {
            // ERROR_ACCESS_DENIED
            0x8007_0005 => "拒绝访问（系统/管理员进程需要以管理员身份运行 kkwd）".to_owned(),
            // ERROR_INVALID_PARAMETER：PID 不存在
            0x8007_0057 => "进程不存在或已退出".to_owned(),
            _ => format!("无法打开进程: {error}"),
        }
    }
}

#[cfg(not(windows))]
mod imp {
    /// 非 Windows 终端默认支持 ANSI，无需处理。
    pub fn enable_ansi_console() {}

    pub fn creation_time(_: u32) -> Option<u64> {
        None
    }
    pub fn kill_verified(target: kkwd_shared::ProcessId) -> Result<(), String> {
        force_kill(target.pid)
    }
    pub fn request_close(_: kkwd_shared::ProcessId) -> Result<usize, String> {
        Err("优雅结束目前仅支持 Windows".to_owned())
    }

    pub fn force_kill(_pid: u32) -> Result<(), String> {
        Err("强制结束目前仅支持 Windows".to_owned())
    }
}

#[cfg(any(windows, test))]
fn verify_identity(expected: u64, actual: u64) -> Result<(), String> {
    if expected == 0 || expected != actual {
        return Err("无法确认原进程身份，请刷新列表".into());
    }
    Ok(())
}

#[test]
fn rejects_reused_or_unknown_identity() {
    assert!(verify_identity(0, 0).is_err());
    assert!(verify_identity(123, 124).is_err());
    assert!(verify_identity(123, 123).is_ok());
}

pub use imp::{creation_time, enable_ansi_console, force_kill, kill_verified, request_close};
