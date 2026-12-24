//! 服务运行日志，写入配置文件同目录的 kkwd.log。

use std::{
    fs::{self, File},
    io::{Seek, Write},
    path::{Path, PathBuf},
    sync::Mutex,
};

use anyhow::{Context, Result};
use log::{LevelFilter, Log, Metadata, Record};

const LOG_LIMIT: u64 = 5 * 1024 * 1024;

// 保持当前文件句柄有效，后台进程的 stderr 也指向它。
fn rotate(path: &Path, file: &mut File) -> std::io::Result<()> {
    if file.metadata()?.len() >= LOG_LIMIT {
        fs::copy(path, path.with_extension("log.1"))?;
        file.set_len(0)?;
        file.rewind()?;
    }
    Ok(())
}

struct FileLogger {
    path: PathBuf,
    file: Mutex<File>,
}

impl Log for FileLogger {
    fn enabled(&self, metadata: &Metadata<'_>) -> bool {
        metadata.level() <= log::Level::Info
    }

    fn log(&self, record: &Record<'_>) {
        if !self.enabled(record.metadata()) {
            return;
        }
        if let Ok(mut file) = self.file.lock() {
            let _ = rotate(&self.path, &mut file);
            let _ = writeln!(
                file,
                "{} [{}] {}",
                chrono::Local::now().format("%Y-%m-%d %H:%M:%S%.3f"),
                record.level(),
                record.args()
            );
        }
    }

    fn flush(&self) {
        if let Ok(mut file) = self.file.lock() {
            let _ = file.flush();
        }
    }
}

pub fn init(path: &Path) -> Result<()> {
    if let Some(parent) = path
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
    {
        fs::create_dir_all(parent)
            .with_context(|| format!("无法创建日志目录 {}", parent.display()))?;
    }
    // 服务已经成功占用监听端口，重复启动失败时不会清掉运行中实例的日志。
    match fs::remove_file(path.with_extension("log.1")) {
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err(e.into()),
        _ => {}
    }
    let file =
        File::create(path).with_context(|| format!("无法打开日志文件 {}", path.display()))?;
    log::set_boxed_logger(Box::new(FileLogger {
        path: path.to_owned(),
        file: Mutex::new(file),
    }))
    .map_err(|_| anyhow::anyhow!("无法初始化日志记录器"))?;
    log::set_max_level(LevelFilter::Info);
    Ok(())
}

#[test]
fn rotation_keeps_one_backup() {
    let temp = tempfile::tempdir().unwrap();
    let path = temp.path().join("kkwd.log");
    let mut file = File::create(&path).unwrap();
    file.set_len(LOG_LIMIT).unwrap();
    rotate(&path, &mut file).unwrap();
    file.write_all(b"new").unwrap();
    assert_eq!(fs::read(&path).unwrap(), b"new");
    assert_eq!(
        fs::metadata(temp.path().join("kkwd.log.1")).unwrap().len(),
        LOG_LIMIT
    );
}
