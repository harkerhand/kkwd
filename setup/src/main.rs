#![cfg_attr(all(windows, not(test)), windows_subsystem = "windows")]

mod setup;
#[cfg(windows)]
mod startup;

use clap::Parser;
use std::path::PathBuf;

#[derive(Parser)]
#[command(version, about = "kkwd 安装与配对")]
struct Cli {
    #[arg(long, env = "KKWD_CONFIG", value_name = "PATH")]
    config: Option<PathBuf>,
    #[cfg(windows)]
    #[arg(long, hide = true)]
    login_task: Option<startup::Mode>,
    #[cfg(windows)]
    #[arg(long, hide = true, requires = "login_task")]
    account: Option<String>,
}

fn main() -> anyhow::Result<()> {
    let cli = Cli::parse();
    let result = cli
        .config
        .map_or_else(kkwd_core::config::default_config_path, Ok)
        .and_then(|path| {
            #[cfg(windows)]
            if let Some(mode) = cli.login_task {
                anyhow::ensure!(
                    cli.account.as_deref() == Some(&startup::account()?),
                    "请使用当前登录账户授权"
                );
                return startup::apply(&path, mode);
            }
            setup::open(path)
        });
    #[cfg(windows)]
    if let Err(error) = &result {
        use windows::Win32::UI::WindowsAndMessaging::{MB_ICONERROR, MessageBoxW};
        use windows::core::{HSTRING, w};
        unsafe {
            let _ = MessageBoxW(
                None,
                &HSTRING::from(format!("{error:#}")),
                w!("kkwd"),
                MB_ICONERROR,
            );
        }
    }
    result
}
