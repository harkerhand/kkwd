use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
    sync::Arc,
};

use anyhow::{Context as _, Result, ensure};
use gpui::{prelude::*, *};
use gpui_component::{
    Root, Theme, ThemeMode,
    input::{Input, InputEvent, InputState},
};
use qrcode::{Color, QrCode};
use toml_edit::{DocumentMut, value};

use kkwd_core::{
    config::{self, Config},
    daemon, pairing_bundle, start_background,
};

pub fn open(path: PathBuf) -> Result<()> {
    let path = std::path::absolute(path)?;
    Config::load_or_create(&path)?;
    let source = fs::read_to_string(&path)?;
    let config = parse_config(&source)?;
    let install_path = if config.server.path.as_os_str().is_empty() {
        path.with_file_name("kkwd.exe")
    } else {
        config.server.path.clone()
    };
    #[cfg(windows)]
    let startup = crate::startup::query(&path).map_err(|e| format!("{e:#}"));
    gpui_platform::application()
        .with_assets(gpui_kit_assets::Assets)
        .run(move |cx| {
            gpui_component::init(cx);
            Theme::change(ThemeMode::Light, None, cx);
            cx.on_window_closed(|cx, _| cx.quit()).detach();
            let bounds = Bounds::centered(None, size(px(860.), px(710.)), cx);
            cx.open_window(
                WindowOptions {
                    window_bounds: Some(WindowBounds::Windowed(bounds)),
                    window_min_size: Some(size(px(660.), px(560.))),
                    ..Default::default()
                },
                move |window, cx| {
                    window.set_window_title("kkwd · 连接电脑");
                    let view = cx.new(|cx| {
                        let pair = Pair::load(&config);
                        let fields = [
                            config.server.bind,
                            config.server.port.to_string(),
                            config.iperf3.path.display().to_string(),
                            config.iperf3.port.to_string(),
                            install_path.display().to_string(),
                        ]
                        .map(|s| cx.new(|cx| InputState::new(window, cx).default_value(s)));
                        for field in &fields {
                            cx.subscribe(field, |this: &mut Wizard, _, event: &InputEvent, cx| {
                                match event {
                                    InputEvent::Change => {
                                        this.editing = true;
                                        this.message.clear();
                                        cx.notify();
                                    }
                                    InputEvent::Blur if this.editing => {
                                        this.editing = false;
                                        this.dirty = true;
                                        if !this.busy {
                                            this.flush(cx);
                                        }
                                    }
                                    _ => {}
                                }
                            })
                            .detach();
                        }
                        Wizard::watch_service(cx);
                        Wizard {
                            #[cfg(windows)]
                            startup,
                            #[cfg(windows)]
                            administrator: config.server.administrator,
                            changing_startup: false,
                            service: service_state(&path),
                            path,
                            source,
                            fields,
                            pair,
                            message: String::new(),
                            busy: false,
                            dirty: false,
                            editing: false,
                        }
                    });
                    let weak = view.downgrade();
                    window.on_window_should_close(cx, move |_, cx| {
                        let _ = weak.update(cx, |this, cx| {
                            if (this.dirty || this.editing) && !this.busy {
                                this.flush(cx);
                            }
                        });
                        true
                    });
                    cx.new(|cx| Root::new(view, window, cx))
                },
            )
            .detach_and_log_err(cx);
            cx.activate(true);
        });
    Ok(())
}

struct Wizard {
    path: PathBuf,
    source: String,
    fields: [Entity<InputState>; 5],
    pair: Result<Pair>,
    message: String,
    busy: bool,
    dirty: bool,
    editing: bool,
    service: Service,
    changing_startup: bool,
    #[cfg(windows)]
    administrator: bool,
    #[cfg(windows)]
    startup: Result<crate::startup::Mode, String>,
}

struct Pair {
    code: Arc<QrCode>,
    tokens: Vec<String>,
    labels: Vec<String>,
    visible: Vec<bool>,
    copied: Option<usize>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Service {
    Stopped,
    Running(u32),
    Unverified(u32),
}

fn service_state(path: &Path) -> Service {
    match daemon::read_pid(&config::pid_path(path)) {
        Some(pid) if daemon::pid_alive(pid) => {
            if daemon::is_our_process(pid, path) {
                Service::Running(pid)
            } else {
                Service::Unverified(pid)
            }
        }
        _ => Service::Stopped,
    }
}

fn parse_config(source: &str) -> Result<Config> {
    let config: Config = toml::from_str(source).map_err(|_| anyhow::anyhow!("配置文件格式错误"))?;
    config.validate()?;
    Ok(config)
}

fn prepare(source: &str, [bind, port, exe, test, target]: [String; 5]) -> Result<(Config, String)> {
    let port = port.parse::<u16>().context("服务端口必须为 1–65535")?;
    let test = test.parse::<u16>().context("测速端口必须为 1–65535")?;
    ensure!(port != 0 && test != 0, "端口不能为 0");
    ensure!(
        bind.parse::<std::net::Ipv4Addr>().is_ok(),
        "请填写有效的 IPv4 地址"
    );
    if !exe.is_empty() {
        ensure!(port != test, "测速和服务需要使用不同端口");
        ensure!(
            Path::new(&exe).is_absolute() && Path::new(&exe).is_file(),
            "请选择已有的 iperf3.exe 绝对路径"
        );
    }
    let current = parse_config(source)?;
    if current.server.path == Path::new(&target)
        && current.server.bind == bind
        && current.server.port == port
        && current.iperf3.path == Path::new(&exe)
        && current.iperf3.port == test
    {
        return Ok((current, source.to_owned()));
    }
    let mut doc = source
        .parse::<DocumentMut>()
        .map_err(|_| anyhow::anyhow!("配置文件格式错误"))?;
    for (section, key, next) in [
        ("server", "path", value(target)),
        ("server", "bind", value(bind)),
        ("server", "port", value(i64::from(port))),
        ("iperf3", "path", value(exe)),
        ("iperf3", "port", value(i64::from(test))),
    ] {
        let slot = &mut doc[section][key];
        if let Some(old) = slot.as_value() {
            if old.as_str().is_some() && old.as_str() == next.as_str()
                || old.as_integer().is_some() && old.as_integer() == next.as_integer()
            {
                continue;
            }
            let mut next = next;
            *next.as_value_mut().unwrap().decor_mut() = old.decor().clone();
            *slot = next;
        } else {
            *slot = next;
        }
    }
    let text = doc.to_string();
    Ok((parse_config(&text)?, text))
}

#[cfg(windows)]
const SERVICE: &[u8] = include_bytes!(env!("KKWD_SERVICE_EXE"));

fn install_if_missing(target: &Path) -> Result<()> {
    ensure!(!target.as_os_str().is_empty(), "请选择安装目录");
    ensure!(
        target.canonicalize().ok() != Some(std::env::current_exe()?.canonicalize()?),
        "安装位置不能是向导本身"
    );
    if target.is_file() {
        return Ok(());
    }
    let parent = target.parent().context("无效的安装路径")?;
    fs::create_dir_all(parent).context("无法创建安装目录")?;
    let mut tmp = tempfile::NamedTempFile::new_in(parent)?;
    #[cfg(windows)]
    tmp.write_all(SERVICE)?;
    #[cfg(not(windows))]
    anyhow::bail!("仅支持在 Windows 安装");
    tmp.as_file().sync_all()?;
    tmp.persist_noclobber(target).context("无法安装 kkwd.exe")?;
    Ok(())
}

#[cfg(any(windows, test))]
fn initial_directory(value: &str) -> Option<&Path> {
    let path = Path::new(value.trim().trim_matches('"'));
    path.ancestors().find(|p| p.is_dir())
}

impl Wizard {
    fn browse(&mut self, index: usize, window: &mut Window, cx: &mut Context<Self>) {
        let folder = index == 4;
        #[cfg(windows)]
        let picker = {
            let value = self.fields[index].read(cx).value();
            let mut dialog = rfd::AsyncFileDialog::new().set_parent(window);
            if let Some(dir) = initial_directory(&value) {
                dialog = dialog.set_directory(dir);
            }
            async move {
                let selected = if folder {
                    dialog.set_title("选择安装目录").pick_folder().await
                } else {
                    dialog
                        .set_title("选择 iperf3.exe")
                        .add_filter("可执行文件", &["exe"])
                        .pick_file()
                        .await
                };
                selected.map(|file| file.path().to_owned())
            }
        };
        #[cfg(not(windows))]
        let picker = {
            let dialog = cx.prompt_for_paths(PathPromptOptions {
                files: !folder,
                directories: folder,
                multiple: false,
                prompt: None,
            });
            async move { dialog.await.ok()?.ok()??.pop() }
        };
        cx.spawn_in(window, async move |this, cx| {
            let Some(path) = picker.await else { return };
            let _ = this.update_in(cx, |this, window, cx| {
                let path = if folder { path.join("kkwd.exe") } else { path };
                this.fields[index].update(cx, |field, cx| {
                    field.set_value(path.display().to_string(), window, cx);
                });
                this.dirty = true;
                this.flush(cx);
            });
        })
        .detach();
    }

    fn flush(&mut self, cx: &mut Context<Self>) -> bool {
        let result = self.save(cx);
        let saved = result.is_ok();
        match result {
            Ok(()) => {
                self.editing = false;
                self.dirty = false;
                self.message.clear();
            }
            Err(e) => self.message = format!("{e:#}"),
        }
        cx.notify();
        saved
    }

    fn save(&mut self, cx: &App) -> Result<()> {
        ensure!(!self.changing_startup, "正在更新启动设置");
        let (config, text) = prepare(
            &self.source,
            self.fields
                .each_ref()
                .map(|f| f.read(cx).value().trim().to_owned()),
        )?;
        self.service = service_state(&self.path);
        ensure!(
            !matches!(self.service, Service::Unverified(_)),
            "无法确认服务身份，已暂停保存"
        );
        ensure!(
            fs::read_to_string(&self.path)? == self.source,
            "配置已被其他程序修改，请重新打开向导"
        );
        let target = &config.server.path;
        ensure!(!target.as_os_str().is_empty(), "请选择安装目录");
        if text != self.source || !target.is_file() {
            ensure!(
                self.service == Service::Stopped,
                "服务运行中，停止服务后将自动保存更改。"
            );
            #[cfg(windows)]
            if matches!(
                self.startup,
                Ok(crate::startup::Mode::Admin | crate::startup::Mode::Normal)
            ) {
                ensure!(
                    parse_config(&self.source)?.server.path == *target,
                    "请先关闭登录自启，再更换安装位置"
                );
            }
            install_if_missing(target)?;
            let mut tmp =
                tempfile::NamedTempFile::new_in(self.path.parent().unwrap_or(Path::new(".")))?;
            tmp.write_all(text.as_bytes())?;
            tmp.as_file().sync_all()?;
            tmp.persist(&self.path)?;
            self.source = text;
        }
        self.pair = Pair::load(&config);
        Ok(())
    }

    fn watch_service(cx: &mut Context<Self>) {
        cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor()
                    .timer(std::time::Duration::from_secs(2))
                    .await;
                if this
                    .update(cx, |this, cx| {
                        if !this.busy {
                            let state = service_state(&this.path);
                            if this.service != state {
                                this.service = state;
                                if state == Service::Stopped && this.dirty && !this.editing {
                                    this.flush(cx);
                                }
                                cx.notify();
                            }
                        }
                    })
                    .is_err()
                {
                    break;
                }
            }
        })
        .detach();
    }

    #[cfg(windows)]
    fn change_startup(&mut self, admin: bool, login: bool, cx: &mut Context<Self>) {
        use crate::startup::{self, Mode};
        if self.changing_startup || self.busy {
            return;
        }
        let old = self.startup.as_ref().copied().unwrap_or(Mode::Off);
        let next = if !login {
            Mode::Off
        } else if admin {
            Mode::Admin
        } else {
            Mode::Normal
        };
        if login && old == Mode::Off && self.service == Service::Stopped && !self.flush(cx) {
            return;
        }
        self.changing_startup = true;
        self.message.clear();
        cx.notify();
        let path = self.path.clone();
        let source = self.source.clone();
        let work = cx.background_spawn(async move {
            ensure!(
                fs::read_to_string(&path)? == source,
                "配置已被其他程序修改，请重新打开向导"
            );
            let mut doc = source
                .parse::<DocumentMut>()
                .map_err(|_| anyhow::anyhow!("配置文件格式错误"))?;
            let config = parse_config(&source)?;
            let modified = config.server.administrator != admin;
            let mut text = source.clone();
            if modified {
                doc["server"]["administrator"] = value(admin);
                text = doc.to_string();
                parse_config(&text)?;
            }
            if old != next {
                startup::change(&path, old, next)?;
            }
            if modified {
                let save = || -> Result<()> {
                    ensure!(
                        fs::read_to_string(&path)? == source,
                        "配置已被其他程序修改，请重新打开向导"
                    );
                    let mut file =
                        tempfile::NamedTempFile::new_in(path.parent().context("配置路径无效")?)?;
                    file.write_all(text.as_bytes())?;
                    file.as_file().sync_all()?;
                    file.persist(&path)?;
                    Ok(())
                };
                if let Err(error) = save() {
                    if old != next {
                        startup::change(&path, next, old)
                            .context("保存失败，无法恢复原计划任务")?;
                    }
                    return Err(error);
                }
            }
            Ok(text)
        });
        cx.spawn(async move |this, cx| {
            let result = work.await;
            let _ = this.update(cx, |this, cx| {
                this.changing_startup = false;
                match result {
                    Ok(text) => {
                        this.source = text;
                        this.administrator = admin;
                        if this.startup.is_ok() {
                            this.startup = Ok(next);
                        }
                        this.message.clear();
                        if this.dirty && !this.editing && this.service == Service::Stopped {
                            this.flush(cx);
                        }
                    }
                    Err(error) => this.message = format!("{error:#}"),
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn toggle_service(&mut self, cx: &mut Context<Self>) {
        if self.busy || self.changing_startup {
            return;
        }
        let expected = self.service;
        if expected == Service::Stopped && !self.flush(cx) {
            return;
        }
        self.busy = true;
        self.message.clear();
        cx.notify();
        let path = self.path.clone();
        let task = cx.background_spawn(async move {
            if let Service::Running(pid) = expected {
                ensure!(
                    service_state(&path) == Service::Running(pid),
                    "服务状态已变化，请重新确认"
                );
                daemon::stop(&path)
            } else {
                start_background(&path)
            }
        });
        cx.spawn(async move |this, cx| {
            let result = task.await;
            let _ = this.update(cx, |this, cx| {
                this.busy = false;
                this.service = service_state(&this.path);
                if let Err(e) = result {
                    this.message = format!("{e:#}");
                } else if this.dirty && !this.editing {
                    this.flush(cx);
                }
                cx.notify();
            });
        })
        .detach();
    }
}

impl Pair {
    fn load(config: &Config) -> Result<Self> {
        let bundle = pairing_bundle(config)?;
        let code = Arc::new(QrCode::new(bundle.encode()?.as_bytes()).context("二维码生成失败")?);
        let mut labels = vec!["配对二维码".to_owned()];
        let mut tokens = Vec::new();
        for host in &bundle.hosts {
            labels.push(format!(
                "{}  ·  {}:{}",
                host.name.as_deref().unwrap_or("本机"),
                host.host,
                bundle.port
            ));
            tokens.push(bundle.pairing_info(host.host.clone()).encode()?);
        }
        Ok(Self {
            code,
            visible: vec![false; labels.len()],
            labels,
            tokens,
            copied: None,
        })
    }

    fn clipboard(&self, index: usize) -> Result<ClipboardItem> {
        if index != 0 {
            return Ok(ClipboardItem::new_string(self.tokens[index - 1].clone()));
        }
        #[cfg(windows)]
        {
            let side = (self.code.width() + 8) * 6;
            let mut pixels = vec![255; side * side];
            for y in 0..self.code.width() {
                for x in 0..self.code.width() {
                    if self.code[(x, y)] == Color::Dark {
                        for row in 0..6 {
                            let start = ((y + 4) * 6 + row) * side + (x + 4) * 6;
                            pixels[start..start + 6].fill(0);
                        }
                    }
                }
            }
            let mut bytes = Vec::new();
            let mut encoder = png::Encoder::new(&mut bytes, side as u32, side as u32);
            encoder.set_color(png::ColorType::Grayscale);
            encoder.write_header()?.write_image_data(&pixels)?;
            Ok(ClipboardItem::new_image(&Image::from_bytes(
                ImageFormat::Png,
                bytes,
            )))
        }
        #[cfg(not(windows))]
        anyhow::bail!("当前平台不支持复制二维码图片")
    }
}

fn link(id: impl Into<ElementId>) -> Stateful<Div> {
    div()
        .id(id)
        .cursor_pointer()
        .text_color(rgb(0x005fb8))
        .hover(|s| s.underline())
}

fn section(title: &'static str) -> Div {
    div().flex().flex_col().gap(px(4.)).child(
        div()
            .pb(px(6.))
            .text_size(px(15.))
            .font_weight(FontWeight::MEDIUM)
            .child(title),
    )
}

fn setting(
    icon: &'static str,
    title: impl Into<SharedString>,
    detail: impl Into<SharedString>,
) -> Div {
    let detail = detail.into();
    div()
        .flex()
        .items_center()
        .gap_4()
        .min_h(px(68.))
        .px_4()
        .py_3()
        .bg(rgba(0xffffff9c))
        .border_1()
        .border_color(rgba(0x00000013))
        .rounded(px(6.))
        .child(
            svg()
                .path(format!("icons/{icon}.svg"))
                .size(px(20.))
                .flex_none()
                .text_color(rgb(0x1c1d22)),
        )
        .child(
            div()
                .flex_1()
                .min_w_0()
                .flex()
                .flex_col()
                .gap(px(2.))
                .child(title.into())
                .when(!detail.is_empty(), |s| s.child(hint(detail))),
        )
}
fn qr(code: Arc<QrCode>) -> impl IntoElement {
    canvas(
        |_, _, _| (),
        move |bounds, _, window, _| {
            window.paint_quad(fill(bounds, white()));
            let n = code.width();
            let unit = bounds.size.width / (n + 8) as f32;
            for y in 0..n {
                for x in 0..n {
                    if code[(x, y)] == Color::Dark {
                        let origin =
                            bounds.origin + point(unit * (x + 4) as f32, unit * (y + 4) as f32);
                        window.paint_quad(fill(Bounds::new(origin, size(unit, unit)), black()));
                    }
                }
            }
        },
    )
    .size(px(276.))
    .flex_none()
}

fn icon_button(id: impl Into<ElementId>) -> Stateful<Div> {
    div()
        .id(id)
        .cursor_pointer()
        .flex()
        .items_center()
        .justify_center()
        .size(px(32.))
        .flex_none()
        .rounded(px(4.))
        .hover(|s| s.bg(rgba(0x0000000a)))
        .active(|s| s.bg(rgba(0x00000016)))
}

fn control(id: impl Into<ElementId>) -> Stateful<Div> {
    div()
        .id(id)
        .cursor_pointer()
        .flex()
        .items_center()
        .justify_center()
        .rounded(px(4.))
        .min_w(px(84.))
        .h(px(32.))
        .px_3()
        .border_1()
        .border_color(rgba(0x00000019))
        .bg(rgba(0xffffffce))
        .hover(|s| s.bg(rgb(0xf3f3f3)))
        .active(|s| s.bg(rgb(0xeaeaea)))
}

fn button(label: &'static str) -> Stateful<Div> {
    control(label).child(label)
}

fn stop_button() -> Stateful<Div> {
    button("停止服务")
}

fn hint(text: impl Into<SharedString>) -> Div {
    div()
        .text_size(px(12.))
        .text_color(rgb(0x5c6375))
        .child(text.into())
}
impl Render for Wizard {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let mut content = section("服务与连接");
        let status = match (self.service, self.busy) {
            (Service::Running(pid), false) => {
                format!("运行中  ·  PID {pid}  ·  {}", daemon::privilege_label(pid))
            }
            (Service::Running(pid), true) => format!("正在停止 kkwd  ·  PID {pid}…"),
            (Service::Unverified(pid), _) => {
                format!("PID {pid} 身份无法确认，请检查程序路径和运行权限")
            }
            (Service::Stopped, true) => "正在启动 kkwd…".to_owned(),
            (Service::Stopped, false) => "未运行".to_owned(),
        };
        let mut service = setting("cpu", "kkwd 后台服务", status);
        if !self.busy && !matches!(self.service, Service::Unverified(_)) {
            let action = if matches!(self.service, Service::Running(_)) {
                stop_button()
            } else {
                if Path::new(self.fields[4].read(cx).value().trim()).is_file() {
                    button("启动后台服务")
                } else {
                    button("安装并启动")
                }
            };
            service = service
                .child(action.on_click(cx.listener(|this, _, _, cx| this.toggle_service(cx))));
        }
        let field =
            |index: usize, width: f32| div().w(px(width)).child(Input::new(&self.fields[index]));
        let path_field = |index: usize| {
            div()
                .flex()
                .items_center()
                .gap_2()
                .w(px(362.))
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .child(Input::new(&self.fields[index])),
                )
                .child(
                    control(("browse", index))
                        .min_w(px(66.))
                        .child("浏览…")
                        .on_click(
                            cx.listener(move |this, _, window, cx| this.browse(index, window, cx)),
                        ),
                )
        };
        content = content.child(service);
        #[cfg(windows)]
        {
            use crate::startup::Mode;
            use gpui_component::switch::Switch;
            let login = matches!(self.startup, Ok(Mode::Admin | Mode::Normal));
            let note = if self.changing_startup {
                "正在更新启动设置…"
            } else {
                "下次启动时申请管理员权限，用于读取 CPU 温度和功耗。"
            };
            let admin = Switch::new("admin")
                .checked(self.administrator)
                .on_click(cx.listener(move |this, enabled: &bool, _, cx| {
                    this.change_startup(*enabled, login, cx)
                }));
            content = content.child(setting("user", "以管理员权限运行", note).child(admin));
            let detail = match &self.startup {
                Err(e) => format!("无法查询计划任务：{e}"),
                Ok(Mode::Admin) => {
                    "以最高权限启动。请确保程序、配置和测速工具仅由可信用户修改。".to_owned()
                }
                _ => "通过任务计划程序启动。已有启动文件夹快捷方式时，请勿重复启用。".to_owned(),
            };
            let mut row = setting("play", "登录时自动启动", detail);
            if self.startup.is_ok() {
                row = row.child(Switch::new("login").checked(login).on_click(cx.listener(
                    |this, enabled: &bool, _, cx| {
                        this.change_startup(this.administrator, *enabled, cx)
                    },
                )));
            }
            content = content.child(row);
        }
        content = content
            .child(
                setting(
                    "hard-drive",
                    "将 kkwd 安装到",
                    "安装内置的精简服务，已有程序不会被覆盖。",
                )
                .child(path_field(4)),
            )
            .child(
                setting("globe", "监听地址", "0.0.0.0 表示监听所有 IPv4 网卡。")
                    .child(field(0, 196.)),
            )
            .child(
                setting("network", "服务端口", "手机通过此端口连接电脑。").child(field(1, 100.)),
            );
        let mut speed = section("局域网测速")
            .child(setting("folder", "iperf3.exe 路径", "留空可关闭测速。").child(path_field(2)))
            .child(
                setting("chart-pie", "测速端口", "启用测速时需与服务端口不同。")
                    .child(field(3, 100.)),
            );
        let mut links = div().flex().items_center().gap_5();
        for (label, path) in [
            ("配置文件 ↗", self.path.clone()),
            ("日志文件 ↗", config::log_path(&self.path)),
        ] {
            links = links.child(link(label).child(label).on_click(cx.listener(
                move |this, _, _, cx| {
                    if path.is_file() {
                        cx.open_url(&kkwd_core::terminal::file_uri(&path.to_string_lossy()));
                        this.message.clear();
                    } else {
                        this.message = format!("文件尚未生成：{}", path.display());
                    }
                    cx.notify();
                },
            )));
        }
        speed = speed.child(links.px_1().pt_2());
        let mut pairing = section("手机配对");
        match &self.pair {
            Err(e) => pairing = pairing.child(hint(format!("{e:#}"))),
            Ok(pair) => {
                for (i, label) in pair.labels.iter().enumerate() {
                    let shown = pair.visible[i];
                    let eye = if shown {
                        gpui_component::IconName::EyeOff
                    } else {
                        gpui_component::IconName::Eye
                    };
                    let actions = div()
                        .flex()
                        .gap_1()
                        .items_center()
                        .child(
                            icon_button(("eye", i))
                                .child(gpui_component::Icon::new(eye))
                                .on_click(cx.listener(move |this, _, _, cx| {
                                    if let Ok(pair) = &mut this.pair {
                                        pair.visible[i] = !pair.visible[i];
                                        pair.copied = None;
                                        cx.notify();
                                    }
                                })),
                        )
                        .child(
                            icon_button(("copy", i))
                                .child(
                                    svg()
                                        .size(px(17.))
                                        .flex_none()
                                        .text_color(rgb(if pair.copied == Some(i) {
                                            0x107c41
                                        } else {
                                            0x1c1d22
                                        }))
                                        .path(if pair.copied == Some(i) {
                                            "icons/circle-check.svg"
                                        } else {
                                            "icons/copy.svg"
                                        }),
                                )
                                .on_click(cx.listener(move |this, _, _, cx| {
                                    if let Ok(pair) = &mut this.pair {
                                        match pair.clipboard(i) {
                                            Ok(item) => {
                                                cx.write_to_clipboard(item);
                                                pair.copied = Some(i);
                                            }
                                            Err(e) => this.message = format!("{e:#}"),
                                        }
                                        cx.notify();
                                    }
                                })),
                        );
                    let (title, detail) =
                        label.rsplit_once("  ·  ").unwrap_or((label.as_str(), ""));
                    pairing = pairing.child(
                        setting(
                            if i == 0 { "frame" } else { "network" },
                            title.to_owned(),
                            detail.to_owned(),
                        )
                        .child(actions),
                    );
                    if shown {
                        pairing = if i == 0 {
                            pairing
                                .child(div().flex().justify_center().child(qr(pair.code.clone())))
                        } else {
                            pairing.child(
                                div()
                                    .font_family("Consolas")
                                    .p_3()
                                    .rounded_md()
                                    .bg(rgb(0xf4f6fa))
                                    .child(
                                        pair.tokens[i - 1]
                                            .as_bytes()
                                            .chunks(52)
                                            .map(|s| String::from_utf8_lossy(s))
                                            .collect::<Vec<_>>()
                                            .join("\n"),
                                    ),
                            )
                        };
                    }
                }
            }
        }
        let page = div()
            .id("wizard")
            .size_full()
            .overflow_y_scroll()
            .bg(linear_gradient(
                165.,
                linear_color_stop(rgb(0xf0f3ed), 0.),
                linear_color_stop(rgb(0xf9f1e8), 1.),
            ))
            .font_family("Segoe UI Variable Text")
            .text_color(rgb(0x1c1d22))
            .text_sm()
            .child(
                div()
                    .mx_auto()
                    .max_w(px(1040.))
                    .px_4()
                    .py_5()
                    .flex()
                    .flex_col()
                    .gap_5()
                    .child(content)
                    .child(speed)
                    .child(pairing),
            );
        div()
            .relative()
            .size_full()
            .child(page)
            .when(!self.message.is_empty(), |s| {
                s.child(
                    div()
                        .absolute()
                        .bottom_3()
                        .left_4()
                        .right_4()
                        .flex()
                        .justify_center()
                        .child(
                            div()
                                .id("error")
                                .cursor_pointer()
                                .rounded_md()
                                .bg(rgb(0xffeeee))
                                .border_1()
                                .border_color(rgb(0xeacccc))
                                .text_sm()
                                .text_color(rgb(0x922626))
                                .px_4()
                                .py_2()
                                .child(self.message.clone())
                                .on_click(cx.listener(|this, _, _, cx| {
                                    this.message.clear();
                                    cx.notify();
                                })),
                        ),
                )
            })
    }
}
#[cfg(test)]
mod tests {
    use super::{Config, Result, fs, pairing_bundle, prepare};
    use clap::Parser;

    #[test]
    fn browse_starts_in_the_current_or_nearest_existing_directory() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let dir = tmp.path().join("测速 工具");
        fs::create_dir(&dir)?;
        let exe = dir.join("iperf3.exe");
        fs::write(&exe, b"")?;
        for path in [
            &dir,
            &exe,
            &dir.join("kkwd.exe"),
            &dir.join("missing").join("kkwd.exe"),
        ] {
            assert_eq!(
                super::initial_directory(path.to_str().unwrap()),
                Some(dir.as_path())
            );
        }
        assert_eq!(super::initial_directory(""), None);
        Ok(())
    }

    #[cfg(windows)]
    #[test]
    fn installation_preserves_existing_binary_and_round_trips_path() -> Result<()> {
        let dir = tempfile::tempdir()?;

        let target = dir.path().join("安装 目录").join("kkwd.exe");
        let path = dir.path().join("config.toml");
        Config::load_or_create(&path)?;
        let text = fs::read_to_string(path)?;
        let (_, saved) = prepare(
            &text,
            ["127.0.0.1", "9876", "", "5201", target.to_str().unwrap()].map(String::from),
        )?;
        assert_eq!(super::parse_config(&saved)?.server.path, target);
        super::install_if_missing(&target)?;
        assert!(fs::read(&target)?.as_slice() == super::SERVICE);
        let output = std::process::Command::new(&target).arg("--help").output()?;
        assert!(output.status.success());
        assert!(String::from_utf8_lossy(&output.stdout).contains("pair"));
        fs::write(&target, b"existing")?;
        super::install_if_missing(&target)?;
        assert_eq!(fs::read(target)?, b"existing");
        Ok(())
    }

    #[cfg(windows)]
    #[test]
    fn hidden_pairing_items_copy_decodable_data() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let (mut config, _) = Config::load_or_create(&dir.path().join("test.toml"))?;
        config.server.bind = "127.0.0.1".into();
        let pair = super::Pair::load(&config)?;
        assert_eq!(pair.visible, [false, false]);
        let token = pair.clipboard(1)?.text().unwrap();
        let info = kkwd_shared::PairingInfo::decode(&token)?;
        assert_eq!(info.host, config.server.bind);
        assert_eq!(info.port, config.server.port);
        let item = pair.clipboard(0)?;
        let gpui::ClipboardEntry::Image(image) = &item.entries()[0] else {
            panic!("expected image")
        };
        let mut reader = png::Decoder::new(std::io::Cursor::new(&image.bytes)).read_info()?;
        let mut data = vec![0; reader.output_buffer_size().unwrap()];
        let frame = reader.next_frame(&mut data)?;
        let side = frame.width as usize;
        let mut image =
            rqrr::PreparedImage::prepare_from_greyscale(side, side, |x, y| data[y * side + x]);
        let (_, payload) = image.detect_grids()[0].decode()?;
        assert_eq!(payload, pairing_bundle(&config)?.encode()?);
        Ok(())
    }
    #[test]
    fn running_service_button_builds_without_duplicate_hover() {
        let _ = super::stop_button();
    }

    #[test]
    fn no_command_opens_wizard() {
        assert!(crate::Cli::try_parse_from(["kkwd-setup"]).is_ok());
        assert!(crate::Cli::try_parse_from(["kkwd-setup", "run"]).is_err());
    }

    #[test]
    fn preserves_credentials_and_comments() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let path = dir.path().join("test.toml");
        let (old, _) = Config::load_or_create(&path)?;
        let source = fs::read_to_string(path)?.replace("port = 9876", "port = 9876 # service");
        let (new, text) = prepare(
            &source,
            ["127.0.0.1", "9877", "", "5201", ""].map(String::from),
        )?;
        assert_eq!(new.private_key()?, old.private_key()?);
        assert_eq!(new.psk()?, old.psk()?);
        assert!(text.contains("9877 # service"));
        assert_eq!(pairing_bundle(&new)?.port, 9877);
        Ok(())
    }

    #[test]
    fn rejects_invalid_settings() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let path = dir.path().join("test.toml");
        let path = std::path::absolute(path)?;
        Config::load_or_create(&path)?;
        let source = fs::read_to_string(path)?;
        for fields in [
            ["bad", "9876", "", "5201", ""],
            ["0.0.0.0", "0", "", "5201", ""],
            ["0.0.0.0", "9876", "iperf3.exe", "9876", ""],
            ["0.0.0.0", "9876", "iperf3.exe", "5201", ""],
        ] {
            assert!(prepare(&source, fields.map(String::from)).is_err());
        }
        Ok(())
    }
}
