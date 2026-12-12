//! 端到端测试：启动真实服务进程，通过加密 TCP 协议发请求。

#![cfg(windows)]

use std::{
    fs,
    net::{TcpListener, TcpStream},
    process::{Child, Command, Stdio},
    thread,
    time::{Duration, Instant},
};

use kkwd_shared::{EncryptedConnection, PairingInfo, ProcessId, Request, Response};

fn kkwd_bin() -> &'static str {
    env!("CARGO_BIN_EXE_kkwd")
}

struct TestServer {
    child: Child,
    config_arg: String,
    pairing: PairingInfo,
    addr: String,
    _dir: tempfile::TempDir,
}

impl TestServer {
    fn start() -> Self {
        let dir = tempfile::tempdir().unwrap();
        let config_path = dir.path().join("config.toml");
        let config_arg = config_path.to_str().unwrap().to_owned();

        // 生成配置并拿到配对令牌。
        let output = Command::new(kkwd_bin())
            .args(["--config", &config_arg, "pair"])
            .output()
            .unwrap();
        assert!(output.status.success(), "pair 失败: {output:?}");
        let stdout = String::from_utf8_lossy(&output.stdout);
        let token = stdout
            .lines()
            .flat_map(str::split_whitespace)
            .find(|word| word.starts_with("kkwd_"))
            .expect("pair 输出中应有配对令牌")
            .to_owned();
        let pairing = PairingInfo::decode(&token).unwrap();

        // 改成回环地址 + 随机空闲端口，避免影响本机其他实例。
        let port = {
            let probe = TcpListener::bind("127.0.0.1:0").unwrap();
            probe.local_addr().unwrap().port()
        };
        let mut config: toml::Value =
            toml::from_str(&fs::read_to_string(&config_path).unwrap()).unwrap();
        config["server"]["bind"] = toml::Value::String("127.0.0.1".to_owned());
        config["server"]["port"] = toml::Value::Integer(port as i64);
        fs::write(&config_path, toml::to_string(&config).unwrap()).unwrap();

        let child = Command::new(kkwd_bin())
            .args(["--config", &config_arg, "run"])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .unwrap();

        Self {
            child,
            config_arg,
            pairing,
            addr: format!("127.0.0.1:{port}"),
            _dir: dir,
        }
    }

    fn connect(&self) -> EncryptedConnection {
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            match TcpStream::connect(&self.addr) {
                Ok(stream) => {
                    return EncryptedConnection::connect(
                        stream,
                        &self.pairing.server_public_key,
                        &self.pairing.psk,
                    )
                    .expect("加密握手失败");
                }
                Err(_) if Instant::now() < deadline => {
                    thread::sleep(Duration::from_millis(100));
                }
                Err(error) => panic!("无法连接服务端 {}: {error}", self.addr),
            }
        }
    }

    fn stop(&self) {
        let output = Command::new(kkwd_bin())
            .args(["--config", &self.config_arg, "stop"])
            .output()
            .unwrap();
        assert!(output.status.success(), "stop 失败: {output:?}");
    }
}

impl Drop for TestServer {
    fn drop(&mut self) {
        let _ = Command::new(kkwd_bin())
            .args(["--config", &self.config_arg, "stop"])
            .output();
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn wait_exit(child: &mut Child) -> bool {
    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        if child.try_wait().unwrap().is_some() {
            return true;
        }
        if Instant::now() >= deadline {
            return false;
        }
        thread::sleep(Duration::from_millis(100));
    }
}

#[test]
fn encrypted_protocol_and_process_control() {
    let server = TestServer::start();
    let mut connection = server.connect();

    assert!(matches!(
        connection.request(&Request::Ping).unwrap(),
        Response::Pong
    ));

    let server_info = match connection.request(&Request::ServerInfo).unwrap() {
        Response::ServerInfo(info) => info,
        other => panic!("unexpected: {other:?}"),
    };
    assert!(server_info.logical_cores > 0);

    let system = match connection.request(&Request::System).unwrap() {
        Response::System(system) => system,
        other => panic!("unexpected: {other:?}"),
    };
    assert!(system.system.memory_total > 0);

    let processes = match connection.request(&Request::Processes).unwrap() {
        Response::Processes(processes) => processes,
        other => panic!("unexpected: {other:?}"),
    };
    assert!(!processes.processes.is_empty());

    // 启动一个 ping 进程并通过协议强制结束。
    let mut victim = Command::new("ping")
        .args(["-t", "127.0.0.1"])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let victim_pid = victim.id();

    thread::sleep(Duration::from_millis(1200));
    let target = process_id(&mut connection, victim_pid);
    let stale = ProcessId {
        creation_time: target.creation_time + 1,
        ..target
    };
    assert!(
        matches!(connection.request(&Request::Kill(stale)).unwrap(), Response::Action(a) if !a.success)
    );
    assert!(victim.try_wait().unwrap().is_none());
    let action = match connection.request(&Request::Kill(target)).unwrap() {
        Response::Action(action) => action,
        other => panic!("unexpected: {other:?}"),
    };
    assert!(action.success, "结束进程失败: {action:?}");
    assert!(wait_exit(&mut victim), "victim 进程未退出");

    // 用 stop 命令结束后台服务，验证 PID 文件与进程校验。
    server.stop();
    let mut server = server;
    assert!(wait_exit(&mut server.child), "服务进程未退出");
}

/// WM_CLOSE 依赖桌面会话，默认忽略；需要桌面环境时用
/// `cargo test --test e2e -- --ignored` 手动验证。
#[test]
#[ignore]
fn graceful_stop_gui_process() {
    let server = TestServer::start();
    let mut connection = server.connect();

    let mut gui = Command::new("mspaint")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let pid = gui.id();

    thread::sleep(Duration::from_millis(2000));
    let target = process_id(&mut connection, pid);
    let action = match connection.request(&Request::Stop(target)).unwrap() {
        Response::Action(action) => action,
        other => panic!("unexpected: {other:?}"),
    };
    assert!(action.success, "优雅结束失败: {action:?}");
    assert!(wait_exit(&mut gui), "GUI 进程未退出");
}

fn process_id(connection: &mut EncryptedConnection, pid: u32) -> ProcessId {
    let Response::Processes(list) = connection.request(&Request::Processes).unwrap() else {
        panic!()
    };
    let item = list.processes.iter().find(|p| p.pid == pid).unwrap();
    assert_ne!(item.creation_time, 0);
    ProcessId {
        pid,
        creation_time: item.creation_time,
    }
}
