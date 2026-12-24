//! 用 sysinfo 按需采集整机与进程信息。
//!
//! 服务端没有独立的采样定时器：只有客户端请求快照时才刷新 sysinfo。
//! 这样手机退到后台或没有客户端时，服务端不会持续唤醒 CPU。

use std::{
    sync::mpsc,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, Result};
use kkwd_shared::{
    GpuInfo, ProcessInfo, ProcessListResponse, ServerInfo, SystemResponse, SystemStats,
};
use sysinfo::{
    CpuRefreshKind, Gpus, MemoryRefreshKind, ProcessRefreshKind, ProcessesToUpdate, System,
    UpdateKind, Users,
};

/// 两次采样之间的最小间隔。sysinfo 需要约 200ms 才能算出有意义的 CPU 使用率。
pub const MIN_SAMPLE_INTERVAL_MS: u64 = 250;

/// 空闲超过这个时间后，先做一次预热再采样，避免返回跨越大段空闲时间的平均 CPU 值。
const STALE_AFTER: Duration = Duration::from_secs(2);

const MIN_SAMPLE_INTERVAL: Duration = Duration::from_millis(MIN_SAMPLE_INTERVAL_MS);

struct Performance {
    sys: System,
    traffic: crate::network::Traffic,
    #[cfg(windows)]
    frequencies: Option<crate::frequency::Frequencies>,
    gpus: Option<Gpus>,
    #[cfg(all(windows, target_arch = "x86_64"))]
    sensors: crate::sensors::Sensors,
}

impl Performance {
    fn new() -> Result<Self, sysinfo::Error> {
        let mut sys = System::new()?;
        // 握手仅需要静态设备信息，动态传感器等性能页请求时再预热。
        sys.refresh_cpu_specifics(CpuRefreshKind::nothing());
        sys.refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram());
        Ok(Self {
            #[cfg(windows)]
            frequencies: crate::frequency::Frequencies::open(sys.cpus().len()),
            sys,
            traffic: Default::default(),
            gpus: Gpus::new_with_refreshed_list().ok(),
            #[cfg(all(windows, target_arch = "x86_64"))]
            sensors: Default::default(),
        })
    }

    fn refresh(&mut self) {
        let cpu = CpuRefreshKind::nothing().with_usage();
        #[cfg(not(windows))]
        let cpu = cpu.with_frequency();
        self.sys.refresh_cpu_specifics(cpu);
        self.sys
            .refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram().with_swap());
        if let Some(gpus) = self.gpus.as_mut() {
            gpus.refresh(true);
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
            iperf3_enabled: false,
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
}

impl Source for Performance {
    type Output = SystemResponse;

    fn prime(&mut self) {
        #[cfg(all(windows, target_arch = "x86_64"))]
        self.sensors.prime();
        #[cfg(windows)]
        if let Some(freq) = self.frequencies.as_mut() {
            freq.prime();
        }
        self.refresh();
        self.traffic.sample();
    }

    fn sample(&mut self, seq: u64) -> SystemResponse {
        self.refresh();
        #[allow(unused_mut)]
        let mut system = self.system_stats();
        #[cfg(all(windows, target_arch = "x86_64"))]
        self.sensors.sample(&mut system, self.gpus.as_ref());
        SystemResponse {
            seq,
            timestamp_ms: now_ms(),
            system,
        }
    }
}

struct Processes {
    sys: System,
    #[cfg(windows)]
    labels: crate::process_labels::Labels,
    users: Option<Users>,
}

impl Source for Processes {
    type Output = ProcessListResponse;

    fn prime(&mut self) {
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
    }

    fn sample(&mut self, seq: u64) -> ProcessListResponse {
        let sample_start = now_ms();
        self.prime();
        ProcessListResponse {
            seq,
            timestamp_ms: now_ms(),
            processes: self.process_list(sample_start).into(),
        }
    }
}

impl Processes {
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

trait Source {
    type Output: Clone + Send + 'static;
    fn prime(&mut self);
    fn sample(&mut self, seq: u64) -> Self::Output;
}

pub struct Sampler<T>(mpsc::Sender<mpsc::SyncSender<T>>);

impl<T> Sampler<T> {
    pub fn read(&self) -> Option<T> {
        let (tx, rx) = mpsc::sync_channel(1);
        self.0.send(tx).ok()?;
        rx.recv().ok()
    }
}

pub struct Samplers {
    pub processes: Sampler<ProcessListResponse>,
    pub performance: Sampler<SystemResponse>,
}

pub fn spawn_sampler(started_at_ms: u64) -> Result<(Samplers, ServerInfo)> {
    let (performance, info) = spawn_source("kkwd-performance", move || {
        let source = Performance::new()?;
        let info = source.server_info(started_at_ms);
        Ok((source, info))
    })?;
    let (processes, ()) = spawn_source("kkwd-processes", || {
        let mut sys = System::new()?;
        // sysinfo 计算 Windows 进程 CPU 占用时需要逻辑处理器数量。
        sys.refresh_cpu_specifics(CpuRefreshKind::nothing());
        Ok((
            Processes {
                sys,
                users: Users::new_with_refreshed_list().ok(),
                #[cfg(windows)]
                labels: Default::default(),
            },
            (),
        ))
    })?;
    Ok((
        Samplers {
            processes,
            performance,
        },
        info,
    ))
}

// 每种数据源在自己的线程内创建和使用。空闲时阻塞等待，多个客户端共享同一份缓存。
fn spawn_source<S: Source, I: Send + 'static>(
    name: &str,
    init: impl FnOnce() -> Result<(S, I)> + Send + 'static,
) -> Result<(Sampler<S::Output>, I)> {
    let (tx, rx) = mpsc::channel::<mpsc::SyncSender<S::Output>>();
    let (ready, info) = mpsc::sync_channel(1);
    std::thread::Builder::new()
        .name(name.to_owned())
        .spawn(move || {
            let (mut source, initial) = match init() {
                Ok(value) => value,
                Err(error) => {
                    let _ = ready.send(Err(error));
                    return;
                }
            };
            if ready.send(Ok(initial)).is_err() {
                return;
            }
            let mut cached: Option<(Instant, S::Output)> = None;
            let mut seq = 0;
            while let Ok(reply) = rx.recv() {
                let age = cached.as_ref().map(|(time, _)| time.elapsed());
                if age.is_none_or(|elapsed| elapsed >= MIN_SAMPLE_INTERVAL) {
                    if age.is_none_or(|elapsed| elapsed > STALE_AFTER) {
                        source.prime();
                        std::thread::sleep(MIN_SAMPLE_INTERVAL);
                    }
                    seq += 1;
                    let sample = source.sample(seq);
                    cached = Some((Instant::now(), sample));
                }
                if let Some((_, sample)) = &cached {
                    let _ = reply.send(sample.clone());
                }
            }
        })
        .context("无法启动采样线程")?;
    Ok((
        Sampler(tx),
        info.recv().context("采样线程未返回初始化结果")??,
    ))
}

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}
