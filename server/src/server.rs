//! TCP 服务端：每个连接完成 Noise 握手后，按请求 / 响应处理命令。

use std::{
    collections::HashSet,
    io::ErrorKind,
    net::{TcpListener, TcpStream},
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
        mpsc,
    },
    thread,
    time::Duration,
};

use anyhow::Result;
use kkwd_shared::{
    ActionResult, BatchRequest, BatchResponse, EncryptedConnection, KillAction, ProcessId,
    ProcessListResponse, ProtocolError, Request, Response, ServerInfo, Snapshot, SystemResponse,
};

use crate::{collector::SampleCommand, win};

const MAX_CONNECTIONS: usize = 64;

pub struct ServerState {
    /// 采样线程的请求通道；只有需要进程快照的请求才会发送命令。
    sample_tx: mpsc::Sender<SampleCommand>,
    pub info: ServerInfo,
}

impl ServerState {
    pub fn new(sample_tx: mpsc::Sender<SampleCommand>, info: ServerInfo) -> Self {
        Self { sample_tx, info }
    }

    /// 请求采样线程生成快照。线程已退出时返回 None。
    fn snapshot(&self) -> Option<Arc<Snapshot>> {
        let (reply_tx, reply_rx) = mpsc::sync_channel(1);
        self.sample_tx
            .send(SampleCommand::Snapshot(reply_tx))
            .ok()?;
        reply_rx.recv().ok()
    }
}

/// 阻塞式接受连接，直到进程退出。
pub fn serve(
    listener: TcpListener,
    state: Arc<ServerState>,
    private_key: Vec<u8>,
    psk: [u8; 32],
) -> Result<()> {
    let active = Arc::new(AtomicUsize::new(0));

    for incoming in listener.incoming() {
        let stream = match incoming {
            Ok(stream) => stream,
            Err(error) => {
                log::error!("接收连接失败: {error}");
                thread::sleep(Duration::from_millis(200));
                continue;
            }
        };

        let peer = stream.peer_addr().ok();
        if active.fetch_add(1, Ordering::SeqCst) >= MAX_CONNECTIONS {
            active.fetch_sub(1, Ordering::SeqCst);
            log::warn!("连接数已达上限（{MAX_CONNECTIONS}），拒绝 {peer:?}");
            continue;
        }

        let state = state.clone();
        let private_key = private_key.clone();
        let active = active.clone();
        thread::spawn(move || {
            match handle_client(stream, &state, &private_key, &psk) {
                Ok(()) => log::info!("连接关闭: {peer:?}"),
                Err(error) => log::warn!("连接异常: {peer:?}: {error:#}"),
            }
            active.fetch_sub(1, Ordering::SeqCst);
        });
    }
    Ok(())
}

fn handle_client(
    stream: TcpStream,
    state: &ServerState,
    private_key: &[u8],
    psk: &[u8],
) -> Result<()> {
    let peer = stream.peer_addr().ok();
    let mut connection = EncryptedConnection::accept(stream, private_key, psk)?;
    log::info!("Noise 握手完成: {peer:?}，等待首个加密请求");
    // 握手完成但尚未证明持有 PSK 的连接，只给 10 秒发送首个请求，
    // 避免未认证连接长期占用连接槽；首个请求通过后再放宽为长连接。
    connection.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut first_request = true;
    let mut latest = Arc::new(Vec::new());

    loop {
        let request: Request = match connection.recv() {
            Ok(request) => request,
            Err(ProtocolError::Io(error)) if is_disconnect(&error) => return Ok(()),
            Err(error) => return Err(error.into()),
        };
        if first_request {
            first_request = false;
            connection.set_read_timeout(Some(Duration::from_secs(300)))?;
            log::info!("首个加密请求验证成功: {peer:?}");
        }
        let response = handle_request(state, request, &latest);
        if let Response::Processes(page) = &response {
            latest = page.processes.clone();
        }
        connection.send(&response)?;
    }
}

fn is_disconnect(error: &std::io::Error) -> bool {
    matches!(
        error.kind(),
        ErrorKind::UnexpectedEof
            | ErrorKind::ConnectionReset
            | ErrorKind::ConnectionAborted
            | ErrorKind::BrokenPipe
            | ErrorKind::TimedOut
            | ErrorKind::WouldBlock
            | ErrorKind::NotConnected
    )
}

fn handle_request(
    state: &ServerState,
    request: Request,
    latest: &[kkwd_shared::ProcessInfo],
) -> Response {
    match request {
        Request::ServerInfo => Response::ServerInfo(state.info.clone()),
        Request::System => with_snapshot(state, |snapshot| {
            Response::System(SystemResponse {
                seq: snapshot.seq,
                timestamp_ms: snapshot.timestamp_ms,
                system: snapshot.system.clone(),
            })
        }),
        Request::Processes => with_snapshot(state, |snapshot| {
            Response::Processes(ProcessListResponse {
                seq: snapshot.seq,
                timestamp_ms: snapshot.timestamp_ms,
                processes: snapshot.processes.clone(),
                system: snapshot.system.clone(),
            })
        }),
        Request::Stop(target) => with_snapshot(state, |snapshot| {
            Response::Action(run_action(snapshot, target, KillAction::Stop))
        }),
        Request::Kill(target) => with_snapshot(state, |snapshot| {
            Response::Action(run_action(snapshot, target, KillAction::Kill))
        }),
        Request::Batch(request) => with_snapshot(state, |snapshot| {
            Response::Batch(run_batch(snapshot, request))
        }),
        Request::Ping => Response::Pong,
        Request::Icons(ids) => crate::icons::response(latest, ids),
    }
}

/// 只有需要进程数据的请求才触发采样；采样线程负责合并短时间内的重复请求。
fn with_snapshot(state: &ServerState, build: impl FnOnce(&Snapshot) -> Response) -> Response {
    match state.snapshot() {
        Some(snapshot) => build(&snapshot),
        None => {
            log::error!("采样线程已停止，无法处理请求");
            Response::Error("采样线程已停止".to_owned())
        }
    }
}

fn process_name(snapshot: &Snapshot, pid: u32) -> Option<String> {
    snapshot
        .processes
        .iter()
        .find(|process| process.pid == pid)
        .map(|process| process.name.clone())
}

fn run_batch(snapshot: &Snapshot, request: BatchRequest) -> BatchResponse {
    let mut seen = HashSet::new();
    let results = request
        .targets
        .iter()
        .filter(|target| seen.insert(**target))
        .map(|target| run_action(snapshot, *target, request.action))
        .collect();
    BatchResponse { results }
}

fn run_action(snapshot: &Snapshot, target: ProcessId, action: KillAction) -> ActionResult {
    let pid = target.pid;
    let name = process_name(snapshot, pid);

    if pid == std::process::id() {
        log::warn!("拒绝结束服务自身: PID={pid}");
        return ActionResult {
            pid,
            name,
            success: false,
            message: "不能结束 kkwd 服务自身".to_owned(),
        };
    }

    let outcome = match action {
        KillAction::Stop => match win::request_close(target) {
            Ok(0) if name.is_none() => {
                Err("未找到该进程（可能已退出），或它没有可关闭的顶层窗口".to_owned())
            }
            Ok(0) => Err("未找到可关闭的顶层窗口；控制台/服务进程通常只能强制结束".to_owned()),
            Ok(count) => Ok(format!("已向 {count} 个顶层窗口发送 WM_CLOSE 关闭请求")),
            Err(error) => Err(error),
        },
        KillAction::Kill => win::kill_verified(target).map(|_| "已发送强制结束请求".to_owned()),
    };

    let result = match outcome {
        Ok(message) => ActionResult {
            pid,
            name,
            success: true,
            message,
        },
        Err(message) => ActionResult {
            pid,
            name,
            success: false,
            message,
        },
    };
    log::info!(
        "进程操作: {:?} PID={} 成功={} 结果={}",
        action,
        pid,
        result.success,
        result.message
    );
    result
}
