//! 只允许运行本机配置的程序，客户端只能选择在线网卡，不能传入命令或端口。
use crate::{collector::Sampler, config::IperfConfig};
use anyhow::{Context, Result, ensure};
use kkwd_shared::SystemResponse;
use std::{
    net::IpAddr,
    process::{Child, Command, Stdio},
    sync::{Mutex, MutexGuard},
    time::Duration,
};

pub struct Launcher {
    config: IperfConfig,
    busy: Mutex<()>,
}

pub struct Running<'a> {
    child: Child,
    #[cfg(windows)]
    job: Option<windows::core::Owned<windows::Win32::Foundation::HANDLE>>,
    _slot: MutexGuard<'a, ()>,
}

impl Running<'_> {
    pub fn alive(&mut self) -> bool {
        matches!(self.child.try_wait(), Ok(None))
    }
}

impl Launcher {
    pub fn configured(config: &IperfConfig, service_port: u16) -> Option<Self> {
        if config.path.as_os_str().is_empty() {
            return None;
        }
        if !config.path.is_absolute()
            || !config.path.is_file()
            || config.port == 0
            || config.port == service_port
        {
            log::warn!("iperf3 路径或端口无效，已禁用测速");
            return None;
        }
        Some(Self {
            config: config.clone(),
            busy: Mutex::new(()),
        })
    }

    pub fn start(
        &self,
        ip: &str,
        manual: bool,
        sampler: &Sampler<SystemResponse>,
    ) -> Result<(Running<'_>, u16)> {
        let addr = ip.parse::<IpAddr>().context("网卡 IP 无效")?;
        let slot = self
            .busy
            .try_lock()
            .map_err(|_| anyhow::anyhow!("已有测速任务正在运行"))?;
        let snapshot = sampler.read().context("无法读取网卡")?;
        ensure!(
            snapshot
                .system
                .networks
                .iter()
                .any(|n| n.ip.as_deref() == Some(ip)),
            "网卡地址已变更，请刷新后重试"
        );
        let mut cmd = Command::new(&self.config.path);
        cmd.arg("-s");
        if !manual {
            cmd.arg("-1");
        }
        cmd.args(["-B", &addr.to_string(), "-p", &self.config.port.to_string()])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            cmd.creation_flags(0x08000000); // CREATE_NO_WINDOW
        }
        let child = cmd
            .spawn()
            .context("无法启动电脑端 iperf3，请检查路径和依赖")?;
        let mut run = Running {
            child,
            _slot: slot,
            #[cfg(windows)]
            job: None,
        };
        #[cfg(windows)]
        {
            run.job = Some(child_job(&run.child).context("无法管理 iperf3 子进程")?);
        }
        // -1 只接受一次控制连接，不能通过额外的 TCP 探测判断是否就绪。
        std::thread::sleep(Duration::from_millis(350));
        ensure!(
            run.child.try_wait()?.is_none(),
            "iperf3 已退出，请检查端口占用、版本和运行依赖"
        );
        Ok((run, self.config.port))
    }
}

impl Drop for Running<'_> {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

// 即使 kkwd stop 强制终止进程，Windows 也会关闭临时测速服务。
#[cfg(windows)]
fn child_job(child: &Child) -> Result<windows::core::Owned<windows::Win32::Foundation::HANDLE>> {
    use std::os::windows::io::AsRawHandle;
    use windows::{
        Win32::{Foundation::HANDLE, System::JobObjects::*},
        core::{Owned, PCWSTR},
    };
    unsafe {
        let job = Owned::new(CreateJobObjectW(None, PCWSTR::null())?);
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        SetInformationJobObject(
            *job,
            JobObjectExtendedLimitInformation,
            (&raw const limits).cast(),
            size_of_val(&limits) as u32,
        )?;
        AssignProcessToJobObject(*job, HANDLE(child.as_raw_handle()))?;
        Ok(job)
    }
}
