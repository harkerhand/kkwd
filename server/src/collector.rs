//! 用 sysinfo 按需采集整机与进程信息。
//!
//! 服务端没有独立的采样定时器：只有客户端请求快照时才刷新 sysinfo。
//! 这样手机退到后台或没有客户端时，服务端不会持续唤醒 CPU。

use std::{
    sync::{Arc, mpsc},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, Result};
use kkwd_shared::{GpuInfo, ProcessInfo, ServerInfo, Snapshot, SystemStats};
use sysinfo::{
    CpuRefreshKind, Gpus, MemoryRefreshKind, ProcessRefreshKind, ProcessesToUpdate, System,
    UpdateKind, Users,
};

/// 两次采样之间的最小间隔。sysinfo 需要约 200ms 才能算出有意义的 CPU 使用率。
pub const MIN_SAMPLE_INTERVAL_MS: u64 = 250;

/// 空闲超过这个时间后，先做一次预热再采样，避免返回跨越大段空闲时间的平均 CPU 值。
const STALE_AFTER: Duration = Duration::from_secs(2);

const MIN_SAMPLE_INTERVAL: Duration = Duration::from_millis(MIN_SAMPLE_INTERVAL_MS);

pub struct Collector {
    sys: System,
    #[cfg(windows)]
    labels: crate::process_labels::Labels,
    traffic: crate::network::Traffic,
    #[cfg(windows)]
    frequencies: Option<crate::frequency::Frequencies>,
    gpus: Option<Gpus>,
    users: Option<Users>,
    #[cfg(all(windows, target_arch = "x86_64"))]
    sensors: crate::sensors::Sensors,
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
            #[cfg(windows)]
            labels: Default::default(),
            traffic: Default::default(),
            #[cfg(windows)]
            frequencies: None,
            gpus,
            users,
            #[cfg(all(windows, target_arch = "x86_64"))]
            sensors: crate::sensors::Sensors::default(),
            seq: 0,
        };
        collector.refresh();
        collector.traffic.sample();
        #[cfg(windows)]
        {
            collector.frequencies = crate::frequency::Frequencies::open(collector.sys.cpus().len());
            if let Some(freq) = collector.frequencies.as_mut() {
                freq.prime();
            } else {
                log::warn!("无法初始化 Windows CPU 性能计数器，隐藏频率");
            }
        }
        #[cfg(all(windows, target_arch = "x86_64"))]
        collector.sensors.prime();
        Ok(collector)
    }

    fn refresh(&mut self) {
        let cpu = CpuRefreshKind::nothing().with_usage();
        #[cfg(not(windows))]
        let cpu = cpu.with_frequency();
        self.sys.refresh_cpu_specifics(cpu);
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

    /// 预热一次 CPU 采样，不生成快照。用于长时间空闲后的第一次请求。
    pub(crate) fn prime(&mut self) {
        #[cfg(all(windows, target_arch = "x86_64"))]
        self.sensors.prime();
        #[cfg(windows)]
        if let Some(freq) = self.frequencies.as_mut() {
            freq.prime();
        }
        self.refresh();
        self.traffic.sample();
    }

    /// 采一次样。两次 `tick` 之间至少间隔 `MIN_SAMPLE_INTERVAL`。
    pub fn tick(&mut self) -> Snapshot {
        let sample_start = now_ms();
        self.refresh();
        self.seq += 1;
        #[allow(unused_mut)]
        let mut system = self.system_stats();
        #[cfg(all(windows, target_arch = "x86_64"))]
        self.sensors.sample(&mut system, self.gpus.as_ref());

        Snapshot {
            seq: self.seq,
            timestamp_ms: now_ms(),
            system,
            processes: self.process_list(sample_start).into(),
        }
    }

    /// 采集静态信息（CPU 型号、核心数、操作系统等）。
    pub fn server_info(&self, started_at_ms: u64) -> ServerInfo {
        ServerInfo {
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
            interval_ms: MIN_SAMPLE_INTERVAL_MS,
            started_at_ms,
            memory_description: crate::memory::description(self.sys.total_memory()),
            gpu_models: self
                .gpus
                .iter()
                .flat_map(|gpus| gpus.iter())
                .filter_map(|gpu| gpu.model().or_else(|| gpu.vendor()))
                .map(str::trim)
                .filter(|name| !name.is_empty())
                .map(str::to_owned)
                .collect(),
        }
    }

    fn system_stats(&mut self) -> SystemStats {
        SystemStats {
            cpu_usage: self.sys.global_cpu_usage(),
            #[cfg(windows)]
            per_core_mhz: self
                .frequencies
                .as_mut()
                .map(|freq| freq.sample())
                .unwrap_or_default(),
            #[cfg(not(windows))]
            per_core_mhz: self.sys.cpus().iter().map(|cpu| cpu.frequency()).collect(),
            cpu_temperature_c: None,
            cpu_power_w: None,
            networks: self.traffic.sample(),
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
                            // Windows DXGI CurrentUsage 只统计调用进程，整卡用量由 NVML 填充。
                            used_memory: if cfg!(windows) {
                                None
                            } else {
                                gpu.used_memory()
                            },
                            ..Default::default()
                        })
                        .collect()
                })
                .unwrap_or_default(),
        }
    }

    fn process_list(&mut self, sample_start: u64) -> Vec<ProcessInfo> {
        let mut processes: Vec<ProcessInfo> = self
            .sys
            .processes()
            .iter()
            .map(|(pid, process)| ProcessInfo {
                pid: pid.as_u32(),
                creation_time: crate::win::creation_time(pid.as_u32())
                    .filter(|time| {
                        // 采样期间出现的新 PID 等下一帧再允许操作。
                        let unix_ms = (time / 10_000).saturating_sub(11_644_473_600_000);
                        unix_ms < sample_start && unix_ms / 1000 == process.start_time()
                    })
                    .unwrap_or(0),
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
                display_name: None,
                windows_component: false,
                user: process.user_id().and_then(|uid| {
                    self.users
                        .as_ref()
                        .and_then(|users| users.get_user_by_id(uid))
                        .map(|user| user.name().to_owned())
                }),
            })
            .collect();

        processes.sort_by_key(|process| process.pid);
        #[cfg(windows)]
        self.labels.apply(&mut processes);
        processes
    }
}

/// 服务端向采样线程发送的请求。
pub enum SampleCommand {
    Snapshot(mpsc::SyncSender<Arc<Snapshot>>),
}

/// 启动按需采样线程。
///
/// 线程在没有请求时阻塞在 `recv()` 上，不设定时器；手机请求一次才采样一次。
/// `Collector` 中的 GPU/性能计数器句柄不是 `Send`，所以必须由线程自己创建和持有。
pub fn spawn_sampler(started_at_ms: u64) -> Result<(mpsc::Sender<SampleCommand>, ServerInfo)> {
    let (command_tx, command_rx) = mpsc::channel();
    let (ready_tx, ready_rx) = mpsc::sync_channel(1);

    std::thread::Builder::new()
        .name("kkwd-sampler".to_owned())
        .spawn(move || {
            let collector = match Collector::new() {
                Ok(collector) => collector,
                Err(error) => {
                    let _ = ready_tx.send(Err(format!("采集初始化失败: {error}")));
                    return;
                }
            };
            let info = collector.server_info(started_at_ms);
            let mut sampler = DemandSampler::new(collector);
            if ready_tx.send(Ok(info)).is_err() {
                return;
            }

            while let Ok(SampleCommand::Snapshot(reply)) = command_rx.recv() {
                let _ = reply.send(sampler.snapshot());
            }
        })
        .context("无法启动采样线程")?;

    let info = ready_rx
        .recv()
        .context("采样线程未返回初始化结果")?
        .map_err(|message| anyhow::anyhow!(message))?;
    Ok((command_tx, info))
}

/// 按需采样器：每个客户端请求最多生成一份快照，短时间内重复请求复用缓存。
struct DemandSampler {
    collector: Collector,
    cached: Option<Arc<Snapshot>>,
    last_sample: Option<Instant>,
}

impl DemandSampler {
    fn new(collector: Collector) -> Self {
        Self {
            collector,
            cached: None,
            // Collector::new 已经预热过一次，作为第一个 CPU 采样基线。
            last_sample: Some(Instant::now()),
        }
    }

    /// 返回当前快照。超过最小间隔才真正采样；长时间空闲后先预热再采样。
    fn snapshot(&mut self) -> Arc<Snapshot> {
        let now = Instant::now();

        if let (Some(cached), Some(last)) = (&self.cached, self.last_sample)
            && now.saturating_duration_since(last) < MIN_SAMPLE_INTERVAL
        {
            return cached.clone();
        }

        let stale = self
            .last_sample
            .is_none_or(|last| now.saturating_duration_since(last) > STALE_AFTER);
        if stale {
            self.collector.prime();
            std::thread::sleep(MIN_SAMPLE_INTERVAL);
        }

        let snapshot = Arc::new(self.collector.tick());
        self.cached = Some(snapshot.clone());
        self.last_sample = Some(Instant::now());
        snapshot
    }
}

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}
