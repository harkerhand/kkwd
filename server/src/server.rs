//! TCP 服务端：每个连接完成 Noise 握手后，按请求 / 响应处理命令。

use std::{
    collections::HashSet,
    io::ErrorKind,
    net::{TcpListener, TcpStream},
    sync::{
        Arc, RwLock,
        atomic::{AtomicUsize, Ordering},
    },
    thread,
    time::Duration,
};

use anyhow::Result;
use kkwd_shared::{
    ActionResult, BatchRequest, BatchResponse, EncryptedConnection, KillAction, ProcessInfo,
    ProcessListResponse, ProcessQuery, ProtocolError, Request, Response, ServerInfo, Snapshot,
    SortKey, SortOrder, SystemResponse,
};

use crate::win;

const MAX_CONNECTIONS: usize = 64;

pub struct ServerState {
    pub latest: Arc<RwLock<Arc<Snapshot>>>,
    pub info: ServerInfo,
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
                eprintln!("accept 失败: {error}");
                thread::sleep(Duration::from_millis(200));
                continue;
            }
        };

        if active.fetch_add(1, Ordering::SeqCst) >= MAX_CONNECTIONS {
            active.fetch_sub(1, Ordering::SeqCst);
            eprintln!("连接数已达上限（{MAX_CONNECTIONS}），拒绝新连接");
            continue;
        }

        let state = state.clone();
        let private_key = private_key.clone();
        let active = active.clone();
        thread::spawn(move || {
            if let Err(error) = handle_client(stream, &state, &private_key, &psk) {
                eprintln!("连接结束: {error}");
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
    let mut connection = EncryptedConnection::accept(stream, private_key, psk)?;
    // 握手完成但尚未证明持有 PSK 的连接，只给 10 秒发送首个请求，
    // 避免未认证连接长期占用连接槽；首个请求通过后再放宽为长连接。
    connection.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut first_request = true;

    loop {
        let request: Request = match connection.recv() {
            Ok(request) => request,
            Err(ProtocolError::Io(error)) if is_disconnect(&error) => return Ok(()),
            Err(error) => return Err(error.into()),
        };
        if first_request {
            first_request = false;
            connection.set_read_timeout(Some(Duration::from_secs(300)))?;
        }
        let response = handle_request(state, request);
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

fn handle_request(state: &ServerState, request: Request) -> Response {
    match request {
        Request::ServerInfo => Response::ServerInfo(state.info.clone()),
        Request::System => {
            let snapshot = latest_snapshot(state);
            Response::System(SystemResponse {
                seq: snapshot.seq,
                timestamp_ms: snapshot.timestamp_ms,
                system: snapshot.system.clone(),
            })
        }
        Request::Processes(query) => {
            Response::Processes(list_processes(&latest_snapshot(state), query))
        }
        Request::Stop { pid } => Response::Action(run_action(state, pid, KillAction::Stop)),
        Request::Kill { pid } => Response::Action(run_action(state, pid, KillAction::Kill)),
        Request::Batch(request) => Response::Batch(run_batch(state, request)),
        Request::Ping => Response::Pong,
    }
}

fn latest_snapshot(state: &ServerState) -> Arc<Snapshot> {
    state.latest.read().unwrap().clone()
}

fn process_name(state: &ServerState, pid: u32) -> Option<String> {
    latest_snapshot(state)
        .processes
        .iter()
        .find(|process| process.pid == pid)
        .map(|process| process.name.clone())
}

fn list_processes(snapshot: &Snapshot, query: ProcessQuery) -> ProcessListResponse {
    let mut processes = snapshot.processes.clone();

    if let Some(needle) = query
        .q
        .as_deref()
        .map(str::trim)
        .filter(|needle| !needle.is_empty())
    {
        let needle = needle.to_lowercase();
        processes.retain(|process| {
            process.name.to_lowercase().contains(&needle)
                || process
                    .exe
                    .as_deref()
                    .is_some_and(|exe| exe.to_lowercase().contains(&needle))
                || process
                    .user
                    .as_deref()
                    .is_some_and(|user| user.to_lowercase().contains(&needle))
        });
    }

    processes.sort_by(|a, b| {
        let ordering = match query.sort {
            SortKey::Pid => a.pid.cmp(&b.pid),
            SortKey::Name => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
            SortKey::Cpu => a.cpu_usage.total_cmp(&b.cpu_usage),
            SortKey::Memory => a.memory.cmp(&b.memory),
            SortKey::StartTime => a.start_time.cmp(&b.start_time),
            SortKey::RunTime => a.run_time.cmp(&b.run_time),
        };
        if query.order == SortOrder::Desc {
            ordering.reverse()
        } else {
            ordering
        }
    });

    let total = processes.len();
    let take = if query.limit == 0 {
        usize::MAX
    } else {
        query.limit
    };
    let page: Vec<ProcessInfo> = processes
        .into_iter()
        .skip(query.offset)
        .take(take)
        .collect();

    ProcessListResponse {
        seq: snapshot.seq,
        timestamp_ms: snapshot.timestamp_ms,
        total,
        processes: page,
    }
}

fn run_batch(state: &ServerState, request: BatchRequest) -> BatchResponse {
    let mut seen = HashSet::new();
    let results = request
        .pids
        .iter()
        .filter(|pid| seen.insert(**pid))
        .map(|pid| run_action(state, *pid, request.action))
        .collect();
    BatchResponse { results }
}

fn run_action(state: &ServerState, pid: u32, action: KillAction) -> ActionResult {
    let name = process_name(state, pid);

    if pid == std::process::id() {
        return ActionResult {
            pid,
            name,
            success: false,
            message: "不能结束 kkwd 服务自身".to_owned(),
        };
    }

    let outcome = match action {
        KillAction::Stop => match win::request_close(pid) {
            Ok(0) if name.is_none() => {
                Err("未找到该进程（可能已退出），或它没有可关闭的顶层窗口".to_owned())
            }
            Ok(0) => Err("未找到可关闭的顶层窗口；控制台/服务进程通常只能强制结束".to_owned()),
            Ok(count) => Ok(format!("已向 {count} 个顶层窗口发送 WM_CLOSE 关闭请求")),
            Err(error) => Err(error),
        },
        KillAction::Kill => win::force_kill(pid).map(|_| "已发送强制结束请求".to_owned()),
    };

    match outcome {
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
    }
}
