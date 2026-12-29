use anyhow::{Context, Result, ensure};
use kkwd_core::{daemon, elevation};
use std::path::Path;
use windows::{
    Win32::{
        Foundation::VARIANT_FALSE,
        Security::Authentication::Identity::{GetUserNameExW, NameSamCompatible},
        System::{Com::*, TaskScheduler::*, Variant::VARIANT},
    },
    core::{BSTR, Interface, PWSTR},
};

#[derive(Clone, Copy, Debug, PartialEq, Eq, clap::ValueEnum)]
pub enum Mode {
    Off,
    Normal,
    Admin,
}

pub fn account() -> Result<String> {
    let mut buf = [0u16; 1024];
    let mut len = buf.len() as u32;
    ensure!(
        unsafe { GetUserNameExW(NameSamCompatible, Some(PWSTR(buf.as_mut_ptr())), &mut len) } != 0,
        "无法获取当前 Windows 账户"
    );
    Ok(String::from_utf16(&buf[..len as usize])?)
}

fn task_name(path: &Path, user: &str) -> BSTR {
    // Stable task identity for each account/configuration, independent of install path.
    let key = format!("{}|{}", user, path.display()).to_lowercase();
    let hash = key.bytes().fold(0xcbf29ce484222325u64, |h, b| {
        (h ^ u64::from(b)).wrapping_mul(0x100000001b3)
    });
    BSTR::from(format!("kkwd-{hash:016x}").as_str())
}

struct Apartment;
impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe { CoUninitialize() }
    }
}

fn scheduler(path: &Path, change: Option<Mode>) -> Result<Mode> {
    let user = account()?;
    let name = task_name(path, &user);
    let user = BSTR::from(user.as_str());
    unsafe {
        let _com = match CoInitializeEx(None, COINIT_MULTITHREADED) {
            hr if hr.is_ok() => Some(Apartment),
            // A GUI worker may already be initialized as STA.
            hr if hr.0 as u32 == 0x80010106 => None,
            hr => return Err(windows::core::Error::from(hr).into()),
        };
        let service: ITaskService = CoCreateInstance(&TaskScheduler, None, CLSCTX_INPROC_SERVER)?;
        let empty = VARIANT::default();
        service.Connect(&empty, &empty, &empty, &empty)?;
        let root = service.GetFolder(&BSTR::from("\\"))?;
        let task = match root.GetTask(&name) {
            Ok(task) => Some(task),
            Err(e) if e.code().0 as u32 == 0x80070002 => None,
            Err(e) => return Err(e.into()),
        };
        let marker = BSTR::from("kkwd-setup");
        if let Some(task) = &task {
            let mut source = BSTR::default();
            task.Definition()?.RegistrationInfo()?.Source(&mut source)?;
            ensure!(source == marker, "发现同名的其他计划任务，已取消操作");
        }
        let Some(mode) = change else {
            let Some(task) = task else {
                return Ok(Mode::Off);
            };
            if !task.Enabled()?.as_bool() {
                return Ok(Mode::Off);
            }
            let mut level = TASK_RUNLEVEL_LUA;
            task.Definition()?.Principal()?.RunLevel(&mut level)?;
            return Ok(if level == TASK_RUNLEVEL_HIGHEST {
                Mode::Admin
            } else {
                Mode::Normal
            });
        };
        if mode == Mode::Off {
            if task.is_some() {
                root.DeleteTask(&name, 0)?;
            }
            return Ok(mode);
        }
        let exe = daemon::service_exe(path)?;
        ensure!(
            exe.is_file()
                && exe
                    .file_name()
                    .is_some_and(|n| n.eq_ignore_ascii_case("kkwd.exe")),
            "请先安装精简服务"
        );
        let definition = service.NewTask(0)?;
        let info = definition.RegistrationInfo()?;
        info.SetSource(&marker)?;
        info.SetDescription(&BSTR::from("登录时启动 kkwd 后台服务"))?;
        let principal = definition.Principal()?;
        principal.SetUserId(&user)?;
        principal.SetLogonType(TASK_LOGON_INTERACTIVE_TOKEN)?;
        principal.SetRunLevel(if mode == Mode::Admin {
            TASK_RUNLEVEL_HIGHEST
        } else {
            TASK_RUNLEVEL_LUA
        })?;
        let settings = definition.Settings()?;
        settings.SetDisallowStartIfOnBatteries(VARIANT_FALSE)?;
        settings.SetStopIfGoingOnBatteries(VARIANT_FALSE)?;
        let trigger: ILogonTrigger = definition.Triggers()?.Create(TASK_TRIGGER_LOGON)?.cast()?;
        trigger.SetUserId(&user)?;
        let action: IExecAction = definition.Actions()?.Create(TASK_ACTION_EXEC)?.cast()?;
        action.SetPath(&BSTR::from(exe.to_str().context("服务路径无效")?))?;
        action.SetArguments(&BSTR::from(elevation::arguments(path, "start")?.as_str()))?;
        root.RegisterTaskDefinition(
            &name,
            &definition,
            TASK_CREATE_OR_UPDATE.0,
            &empty,
            &empty,
            TASK_LOGON_INTERACTIVE_TOKEN,
            &empty,
        )?;
        Ok(mode)
    }
}

pub fn query(path: &Path) -> Result<Mode> {
    scheduler(path, None)
}

pub fn apply(path: &Path, mode: Mode) -> Result<()> {
    ensure!(
        mode != Mode::Admin || daemon::is_elevated()?,
        "创建管理员任务需要授权"
    );
    scheduler(path, Some(mode)).map(|_| ())
}

pub fn change(path: &Path, old: Mode, new: Mode) -> Result<()> {
    if (old == Mode::Admin || new == Mode::Admin) && !daemon::is_elevated()? {
        let value = match new {
            Mode::Off => "off",
            Mode::Normal => "normal",
            Mode::Admin => "admin",
        };
        let args = elevation::arguments(
            path,
            &format!("--login-task {value} --account \"{}\"", account()?),
        )?;
        elevation::run_as(&std::env::current_exe()?, &args)
    } else {
        apply(path, new)
    }
}

#[test]
fn missing_task_is_off() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let config = dir.path().join("测试 config.toml");
    assert_eq!(query(&config)?, Mode::Off);
    assert_eq!(
        elevation::arguments(&config, "start")?,
        format!(r#"--config "{}" start"#, config.display())
    );
    assert!(elevation::elevated(std::process::id()).is_some());
    Ok(())
}

#[test]
fn distinct_tasks() {
    let p = Path::new("D:/kkwd/config.toml");
    assert_ne!(task_name(p, "first"), task_name(p, "second"));
    assert_ne!(
        task_name(p, "first"),
        task_name(Path::new("D:/other/config.toml"), "first")
    );
}
