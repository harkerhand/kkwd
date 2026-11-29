//! 用 sysinfo 周期性采集整机与进程信息。

use std::time::{SystemTime, UNIX_EPOCH};

use kkwd_shared::{GpuInfo, PROTOCOL_VERSION, ProcessInfo, ServerInfo, Snapshot, SystemStats};
use sysinfo::{
    CpuRefreshKind, Gpus, MemoryRefreshKind, ProcessRefreshKind, ProcessesToUpdate, System,
    UpdateKind, Users,
};

pub struct Collector {
    sys: System,
    gpus: Option<Gpus>,
    users: Option<Users>,
    seq: u64,
}

impl Collector {
    /// 创建采集器并做一次预热刷新（此时 CPU/GPU 使用率还没有基线）。
    pub fn new() -> Result<Self, sysinfo::Error> {
        let sys = System::new()?;
        let gpus = Gpus::new_with_refreshed_list().ok();
        let users = Users::new_with_refreshed_list().ok();

        let mut collector = Self {
            sys,
            gpus,
            users,
            seq: 0,
        };
        collector.refresh();
        Ok(collector)
    }

    fn refresh(&mut self) {
        self.sys
            .refresh_cpu_specifics(CpuRefreshKind::nothing().with_usage());
        self.sys
            .refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram().with_swap());
        self.sys.refresh_processes_specifics(
            ProcessesToUpdate::All,
            true,
            ProcessRefreshKind::nothing()
                .with_cpu()
                .with_memory()
                // 用户名和 exe 路径基本不变，只取一次。
                .with_user(UpdateKind::OnlyIfNotSet)
                .with_exe(UpdateKind::OnlyIfNotSet),
        );
        if let Some(gpus) = self.gpus.as_mut() {
            gpus.refresh(true);
        }
    }

    /// 采一次样。两次 `tick` 之间至少间隔 `MINIMUM_CPU_UPDATE_INTERVAL`。
    pub fn tick(&mut self) -> Snapshot {
        self.refresh();
        self.seq += 1;

        Snapshot {
            seq: self.seq,
            timestamp_ms: now_ms(),
            system: self.system_stats(),
            processes: self.process_list(),
        }
    }

    /// 采集静态信息（CPU 型号、核心数、操作系统等）。
    pub fn server_info(&self, interval_ms: u64, started_at_ms: u64) -> ServerInfo {
        ServerInfo {
            protocol_version: PROTOCOL_VERSION,
            hostname: System::host_name().ok(),
            os_name: System::name().ok(),
            os_version: System::long_os_version().ok(),
            kernel_version: System::kernel_version().ok(),
            cpu_brand: self
                .sys
                .cpus()
                .first()
                .map(|cpu| cpu.brand().trim().to_string())
                .unwrap_or_default(),
            physical_cores: System::physical_core_count().ok(),
            logical_cores: self.sys.cpus().len(),
            interval_ms,
            started_at_ms,
        }
    }

    fn system_stats(&self) -> SystemStats {
        SystemStats {
            cpu_usage: self.sys.global_cpu_usage(),
            per_core_usage: self.sys.cpus().iter().map(|cpu| cpu.usage()).collect(),
            memory_total: self.sys.total_memory(),
            memory_used: self.sys.used_memory(),
            swap_total: self.sys.total_swap(),
            swap_used: self.sys.used_swap(),
            uptime_secs: System::uptime().unwrap_or(0),
            gpus: self
                .gpus
                .as_ref()
                .map(|gpus| {
                    gpus.iter()
                        .map(|gpu| GpuInfo {
                            vendor: gpu.vendor().map(str::to_owned),
                            model: gpu.model().map(str::to_owned),
                            usage: gpu.usage(),
                            total_memory: gpu.total_memory(),
                            used_memory: gpu.used_memory(),
                        })
                        .collect()
                })
                .unwrap_or_default(),
        }
    }

    fn process_list(&self) -> Vec<ProcessInfo> {
        let mut processes: Vec<ProcessInfo> = self
            .sys
            .processes()
            .iter()
            .map(|(pid, process)| ProcessInfo {
                pid: pid.as_u32(),
                parent_pid: process.parent().map(|parent| parent.as_u32()),
                name: process.name().to_string_lossy().into_owned(),
                exe: process
                    .exe()
                    .map(|path| path.to_string_lossy().into_owned()),
                status: format!("{:?}", process.status()),
                cpu_usage: process.cpu_usage(),
                memory: process.memory(),
                virtual_memory: process.virtual_memory(),
                start_time: process.start_time(),
                run_time: process.run_time(),
                user: process.user_id().and_then(|uid| {
                    self.users
                        .as_ref()
                        .and_then(|users| users.get_user_by_id(uid))
                        .map(|user| user.name().to_owned())
                }),
            })
            .collect();

        processes.sort_by_key(|process| process.pid);
        processes
    }
}

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}
