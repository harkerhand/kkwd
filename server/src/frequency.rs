//! Windows CurrentMhz 表示系统请求的节流状态，硬件自主调频时可能长期不变。
//! 用同一窗口内各逻辑处理器的活跃性能比例乘以各自的标称频率。
use windows::{
    Win32::System::{
        Performance::{
            PDH_FMT, PDH_FMT_COUNTERVALUE, PDH_FMT_DOUBLE, PDH_HCOUNTER, PDH_HQUERY,
            PdhAddEnglishCounterW, PdhCloseQuery, PdhCollectQueryData, PdhGetFormattedCounterValue,
            PdhOpenQueryW,
        },
        Power::{CallNtPowerInformation, PROCESSOR_POWER_INFORMATION, ProcessorInformation},
        Threading::{GetActiveProcessorCount, GetActiveProcessorGroupCount},
    },
    core::{HSTRING, PCWSTR},
};

// pdh.h，windows 0.62 没有导出这个修饰标志。允许睿频超过 100%。
const PDH_FMT_NOCAP100: u32 = 0x8000;

pub struct Frequencies {
    query: PDH_HQUERY,
    counters: Vec<Option<(PDH_HCOUNTER, u32)>>,
    ready: bool,
}

impl Frequencies {
    pub fn open(count: usize) -> Option<Self> {
        if count == 0 {
            return None;
        }
        let mut info = vec![PROCESSOR_POWER_INFORMATION::default(); count];
        let mut query = PDH_HQUERY::default();
        unsafe {
            CallNtPowerInformation(
                ProcessorInformation,
                None,
                0,
                Some(info.as_mut_ptr().cast()),
                std::mem::size_of_val(info.as_slice()).try_into().ok()?,
            )
            .ok()
            .ok()?;
            if PdhOpenQueryW(PCWSTR::null(), 0, &mut query) != 0 {
                return None;
            }
        }
        let mut result = Self {
            query,
            counters: Vec::with_capacity(count),
            ready: false,
        };
        for group in 0..unsafe { GetActiveProcessorGroupCount() } {
            for index in 0..unsafe { GetActiveProcessorCount(group) } {
                let base = info.get(result.counters.len())?.MaxMhz;
                let path =
                    format!(r"\Processor Information({group},{index})\% Processor Performance");
                let mut handle = PDH_HCOUNTER::default();
                let status = unsafe {
                    PdhAddEnglishCounterW(query, &HSTRING::from(path.as_str()), 0, &mut handle)
                };
                result
                    .counters
                    .push((status == 0 && base > 0).then_some((handle, base)));
            }
        }
        let valid = result.counters.iter().flatten().count();
        log::info!("CPU 性能计数器已注册 {valid}/{count}");
        (valid > 0 && result.counters.len() == count).then_some(result)
    }

    // 初次启动和空闲后重新采样时只建立基线，不跨空闲时段取平均。
    pub fn prime(&mut self) {
        self.ready = unsafe { PdhCollectQueryData(self.query) == 0 };
    }

    pub fn sample(&mut self) -> Vec<u64> {
        let previous = self.ready;
        self.prime();
        if !self.ready || !previous {
            return Vec::new();
        }
        self.counters
            .iter()
            .map(|counter| {
                let Some((handle, base)) = *counter else {
                    return 0;
                };
                let mut value = PDH_FMT_COUNTERVALUE::default();
                let status = unsafe {
                    PdhGetFormattedCounterValue(
                        handle,
                        PDH_FMT(PDH_FMT_DOUBLE.0 | PDH_FMT_NOCAP100),
                        None,
                        &mut value,
                    )
                };
                // VALID_DATA / NEW_DATA。无效读数用 0 占位，客户端显示横线且不计入平均。
                if status != 0 || value.CStatus > 1 {
                    return 0;
                }
                let mhz = unsafe { value.Anonymous.doubleValue } * f64::from(base) / 100.0;
                if (1.0..=12000.0).contains(&mhz) {
                    mhz.round() as u64
                } else {
                    0
                }
            })
            .collect()
    }
}

impl Drop for Frequencies {
    fn drop(&mut self) {
        unsafe {
            PdhCloseQuery(self.query);
        }
    }
}
