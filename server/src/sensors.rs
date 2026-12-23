//! Optional Windows x64 providers, owned exclusively by the demand sampler.
use kkwd_shared::{GpuInfo, SystemStats};
use std::{
    arch::x86_64::__cpuid,
    ffi::{CStr, c_void},
    path::{Path, PathBuf},
    time::Instant,
};
use windows::{
    Win32::{
        Foundation::{FreeLibrary, HMODULE},
        System::LibraryLoader::{
            GetProcAddress, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR, LOAD_LIBRARY_SEARCH_SYSTEM32,
            LoadLibraryExW,
        },
    },
    core::{HSTRING, PCSTR},
};

type Handle = *mut c_void;
struct Library(HMODULE);

impl Library {
    fn open(path: &Path) -> Option<Self> {
        if !path.is_absolute() {
            return None;
        }
        // Never search the working directory for DLLs or their dependencies.
        unsafe {
            LoadLibraryExW(
                &HSTRING::from(path.as_os_str()),
                None,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32,
            )
            .ok()
            .map(Self)
        }
    }

    // Caller supplies the exact ABI from PawnIOLib.h or nvml.h and keeps self alive.
    unsafe fn symbol<T: Copy>(&self, name: &CStr) -> Option<T> {
        unsafe {
            let ptr = GetProcAddress(self.0, PCSTR(name.as_ptr().cast()))?;
            Some(std::mem::transmute_copy(&ptr))
        }
    }
}

impl Drop for Library {
    fn drop(&mut self) {
        unsafe {
            let _ = FreeLibrary(self.0);
        }
    }
}

#[derive(Default)]
pub struct Sensors {
    cpu: Option<Cpu>,
    gpu: Option<Nvml>,
    initialized: bool,
}

impl Sensors {
    pub fn prime(&mut self) {
        if !self.initialized {
            self.initialized = true;
            self.cpu = Cpu::open();
            self.gpu = Nvml::open();
            log::info!(
                "硬件采集 PawnIO={} NVML={}",
                self.cpu.is_some(),
                self.gpu.is_some()
            );
        }
        if let Some(cpu) = &mut self.cpu {
            cpu.previous = cpu.energy();
        }
    }

    pub fn sample(&mut self, stats: &mut SystemStats, adapters: Option<&sysinfo::Gpus>) {
        if let Some(cpu) = &mut self.cpu {
            stats.cpu_temperature_c = cpu.temperature();
            stats.cpu_power_w = cpu.power();
        }
        if let (Some(gpu), Some(adapters)) = (&self.gpu, adapters) {
            for (adapter, data) in adapters.iter().zip(&mut stats.gpus) {
                gpu.sample(adapter.pci(), data);
            }
        }
    }
}

type Execute = unsafe extern "system" fn(
    Handle,
    *const i8,
    *const u64,
    usize,
    *mut u64,
    usize,
    *mut usize,
) -> i32;
struct Cpu {
    _lib: Library,
    handle: Handle,
    execute: Execute,
    close: unsafe extern "system" fn(Handle) -> i32,
    amd: bool,
    joules: Option<f64>,
    previous: Option<(u32, Instant)>,
}

impl Cpu {
    fn open() -> Option<Self> {
        let id = unsafe { __cpuid(0) };
        let amd = match (id.ebx, id.edx, id.ecx) {
            (0x68747541, 0x69746e65, 0x444d4163) => true,
            (0x756e6547, 0x49656e69, 0x6c65746e) => false,
            _ => return None,
        };
        let dir = PathBuf::from(std::env::var_os("ProgramFiles")?).join("PawnIO");
        let (name, bundled): (&str, &[u8]) = if amd {
            (
                "AMDFamily17.bin",
                include_bytes!("../vendor/pawnio/AMDFamily17.bin"),
            )
        } else {
            (
                "IntelMSR.bin",
                include_bytes!("../vendor/pawnio/IntelMSR.bin"),
            )
        };
        let path = dir.join("PawnIOLib.dll");
        let lib = Library::open(&path).or_else(|| {
            log::info!("未能加载 {}，CPU 温度和功耗不可用", path.display());
            None
        })?;
        let installed = std::fs::read(dir.join("modules").join(name))
            .or_else(|_| std::fs::read(dir.join(name)))
            .ok();
        let blob = installed.as_deref().unwrap_or(bundled);
        unsafe {
            let open: unsafe extern "system" fn(*mut Handle) -> i32 = lib.symbol(c"pawnio_open")?;
            let load: unsafe extern "system" fn(Handle, *const u8, usize) -> i32 =
                lib.symbol(c"pawnio_load")?;
            let execute = lib.symbol(c"pawnio_execute")?;
            let close = lib.symbol(c"pawnio_close")?;
            let mut handle = std::ptr::null_mut();
            let result = open(&mut handle);
            if result < 0 {
                log::warn!("无法打开 PawnIO 驱动，HRESULT={result:#010x}");
                return None;
            }
            let mut cpu = Self {
                _lib: lib,
                handle,
                execute,
                close,
                amd,
                joules: None,
                previous: None,
            };
            let result = load(handle, blob.as_ptr(), blob.len());
            if result < 0 {
                log::warn!("PawnIO 加载 {name} 失败，HRESULT={result:#010x}");
                return None;
            }
            cpu.joules = cpu
                .msr(if amd { 0xc0010299 } else { 0x606 })
                .map(|unit| 2f64.powi(-(((unit >> 8) & 31) as i32)));
            if cpu.joules.is_none() || cpu.energy().is_none() {
                log::warn!("PawnIO {name} 无法读取 CPU 封装能量计数器或能量单位");
            }
            if cpu.temperature().is_none() {
                log::warn!("PawnIO {name} 未读到有效 CPU 温度");
            }
            Some(cpu)
        }
    }

    fn read(&self, op: &CStr, address: u64) -> Option<u32> {
        let mut value = 0u64;
        let mut count = 0usize;
        let hr = unsafe {
            (self.execute)(
                self.handle,
                op.as_ptr(),
                &address,
                1,
                &mut value,
                1,
                &mut count,
            )
        };
        (hr >= 0 && count == 1).then_some(value as u32)
    }

    fn msr(&self, address: u64) -> Option<u32> {
        self.read(c"ioctl_read_msr", address)
    }

    fn temperature(&self) -> Option<f32> {
        let temp = if self.amd {
            // Zen Tctl, including the extended temperature range flag.
            let raw = self.read(c"ioctl_read_smn", 0x59800)?;
            (raw >> 21) as f32 / 8.0 - if raw & (1 << 19) != 0 { 49.0 } else { 0.0 }
        } else {
            let target = (self.msr(0x1a2)? >> 16) & 255;
            let status = self.msr(0x1b1)?;
            if status & (1 << 31) == 0 {
                return None;
            }
            target as f32 - ((status >> 16) & 127) as f32
        };
        (temp > 0.0 && temp < 130.0).then_some(temp)
    }

    fn energy(&self) -> Option<(u32, Instant)> {
        let ticks = self.msr(if self.amd { 0xc001029b } else { 0x611 })?;
        Some((ticks, Instant::now()))
    }

    fn power(&mut self) -> Option<f32> {
        let next = self.energy();
        let (old, start) = std::mem::replace(&mut self.previous, next)?;
        let (new, end) = next?;
        let seconds = end.duration_since(start).as_secs_f64();
        if !(0.1..=5.0).contains(&seconds) {
            return None;
        }
        let watts = new.wrapping_sub(old) as f64 * self.joules? / seconds;
        (watts > 0.0 && watts < 2000.0).then_some(watts as f32)
    }
}

impl Drop for Cpu {
    fn drop(&mut self) {
        unsafe {
            (self.close)(self.handle);
        }
    }
}

type ReadKind = unsafe extern "C" fn(Handle, u32, *mut u32) -> i32;
#[repr(C)]
#[derive(Default)]
struct NvMemory {
    total: u64,
    free: u64,
    used: u64,
}

struct Nvml {
    _lib: Library,
    shutdown: unsafe extern "C" fn() -> i32,
    lookup: unsafe extern "C" fn(*const i8, *mut Handle) -> i32,
    memory: unsafe extern "C" fn(Handle, *mut NvMemory) -> i32,
    clock: ReadKind,
    temperature: ReadKind,
    power: unsafe extern "C" fn(Handle, *mut u32) -> i32,
}

impl Nvml {
    fn open() -> Option<Self> {
        let root = PathBuf::from(std::env::var_os("SystemRoot")?);
        let lib = Library::open(&root.join("System32/nvml.dll")).or_else(|| {
            Library::open(
                &PathBuf::from(std::env::var_os("ProgramFiles")?)
                    .join("NVIDIA Corporation/NVSMI/nvml.dll"),
            )
        })?;
        unsafe {
            let init: unsafe extern "C" fn() -> i32 = lib.symbol(c"nvmlInit_v2")?;
            let lookup = lib.symbol(c"nvmlDeviceGetHandleByPciBusId_v2")?;
            let memory = lib.symbol(c"nvmlDeviceGetMemoryInfo")?;
            let shutdown = lib.symbol(c"nvmlShutdown")?;
            let clock = lib.symbol(c"nvmlDeviceGetClockInfo")?;
            let temperature = lib.symbol(c"nvmlDeviceGetTemperature")?;
            let power = lib.symbol(c"nvmlDeviceGetPowerUsage")?;
            if init() != 0 {
                return None;
            }
            Some(Self {
                _lib: lib,
                shutdown,
                lookup,
                memory,
                clock,
                temperature,
                power,
            })
        }
    }

    fn sample(&self, pci: &sysinfo::PCI, gpu: &mut GpuInfo) {
        // DXGI 和 NVML 的顺序可能不同，同型号多卡也要按 PCI 地址匹配。
        let Ok(bus) = std::ffi::CString::new(pci.to_string()) else {
            return;
        };
        let mut handle = std::ptr::null_mut();
        let mut value = 0;
        unsafe {
            if (self.lookup)(bus.as_ptr(), &mut handle) != 0 {
                return;
            }
            let mut mem = NvMemory::default();
            if (self.memory)(handle, &mut mem) == 0 && mem.total > 0 {
                gpu.total_memory = Some(mem.total);
                gpu.used_memory = Some(mem.used);
            }
            if (self.clock)(handle, 0, &mut value) == 0 {
                gpu.clock_mhz = Some(value);
            }
            if (self.temperature)(handle, 0, &mut value) == 0 {
                gpu.temperature_c = Some(value as f32);
            }
            if (self.power)(handle, &mut value) == 0 {
                gpu.power_w = Some(value as f32 / 1000.0);
            }
        }
    }
}

impl Drop for Nvml {
    fn drop(&mut self) {
        unsafe {
            (self.shutdown)();
        }
    }
}
