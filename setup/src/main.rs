#![cfg_attr(all(windows, not(test)), windows_subsystem = "windows")]

mod setup;

use clap::Parser;
use std::path::PathBuf;

#[derive(Parser)]
#[command(version, about = "kkwd 安装与配对")]
struct Cli {
    #[arg(long, env = "KKWD_CONFIG", value_name = "PATH")]
    config: Option<PathBuf>,
}

fn main() -> anyhow::Result<()> {
    let result = Cli::parse()
        .config
        .map_or_else(kkwd_core::config::default_config_path, Ok)
        .and_then(setup::open);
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
