//! TCP 服务端：每个连接完成 Noise 握手后，按请求 / 响应处理命令。

use std::{
    collections::HashSet,
    io::ErrorKind,
    net::{TcpListener, TcpStream},
    sync::{
        Arc, mpsc,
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
        self.sample_tx.send(SampleCommand::Snapshot(reply_tx)).ok()?;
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
        Request::System => with_snapshot(state, |snapshot| {
            Response::System(SystemResponse {
                seq: snapshot.seq,
                timestamp_ms: snapshot.timestamp_ms,
                system: snapshot.system.clone(),
            })
        }),
        Request::Processes(query) => with_snapshot(state, |snapshot| {
            Response::Processes(list_processes(snapshot, query))
        }),
        Request::Stop { pid } => with_snapshot(state, |snapshot| {
            Response::Action(run_action(snapshot, pid, KillAction::Stop))
        }),
        Request::Kill { pid } => with_snapshot(state, |snapshot| {
            Response::Action(run_action(snapshot, pid, KillAction::Kill))
        }),
        Request::Batch(request) => with_snapshot(state, |snapshot| {
            Response::Batch(run_batch(snapshot, request))
        }),
        Request::Ping => Response::Pong,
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

    // 收藏按可执行文件名做包含匹配，命中后置顶，再按用户选择的字段排序。
    let favorite_keywords: Vec<String> = query
        .favorites
        .iter()
        .map(|keyword| keyword.trim().to_lowercase())
        .filter(|keyword| !keyword.is_empty())
        .collect();
    let favorite_pids: HashSet<u32> = if favorite_keywords.is_empty() {
        HashSet::new()
    } else {
        processes
            .iter()
            .filter(|process| {
                let executable = executable_name(process).to_lowercase();
                favorite_keywords
                    .iter()
                    .any(|keyword| executable.contains(keyword))
            })
            .map(|process| process.pid)
            .collect()
    };

    processes.sort_by(|a, b| {
        let by_favorite = favorite_pids.contains(&b.pid).cmp(&favorite_pids.contains(&a.pid));
        let ordering = match query.sort {
            SortKey::Pid => a.pid.cmp(&b.pid),
            SortKey::Name => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
            SortKey::Cpu => a.cpu_usage.total_cmp(&b.cpu_usage),
            SortKey::Memory => a.memory.cmp(&b.memory),
            SortKey::StartTime => a.start_time.cmp(&b.start_time),
            SortKey::RunTime => a.run_time.cmp(&b.run_time),
        };
        let ordering = if query.order == SortOrder::Desc {
            ordering.reverse()
        } else {
            ordering
        };
        by_favorite.then(ordering)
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

/// 取进程可执行文件名；没有 exe 路径时退回进程名。
fn executable_name(process: &ProcessInfo) -> &str {
    process
        .exe
        .as_deref()
        .and_then(|exe| exe.rsplit(|ch| ch == '\\' || ch == '/').next())
        .filter(|name| !name.is_empty())
        .unwrap_or(&process.name)
}

fn run_batch(snapshot: &Snapshot, request: BatchRequest) -> BatchResponse {
    let mut seen = HashSet::new();
    let results = request
        .pids
        .iter()
        .filter(|pid| seen.insert(**pid))
        .map(|pid| run_action(snapshot, *pid, request.action))
        .collect();
    BatchResponse { results }
}

fn run_action(snapshot: &Snapshot, pid: u32, action: KillAction) -> ActionResult {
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

#[cfg(test)]
mod tests {
    use super::*;

    fn process(pid: u32, name: &str, exe: Option<&str>, cpu_usage: f32) -> ProcessInfo {
        ProcessInfo {
            pid,
            parent_pid: None,
            name: name.to_owned(),
            exe: exe.map(str::to_owned),
            status: "Run".to_owned(),
            cpu_usage,
            memory: 0,
            virtual_memory: 0,
            start_time: 0,
            run_time: 0,
            user: None,
        }
    }

    fn snapshot(processes: Vec<ProcessInfo>) -> Snapshot {
        Snapshot {
            seq: 1,
            timestamp_ms: 0,
            system: Default::default(),
            processes,
        }
    }

    #[test]
    fn favorites_are_pinned_before_normal_sort() {
        let snapshot = snapshot(vec![
            process(10, "game.exe", Some(r"C:\Games\game.exe"), 80.0),
            process(20, "Chrome.exe", Some(r"C:\Apps\Chrome.exe"), 1.0),
            process(30, "chrome_helper.exe", Some(r"C:\Apps\chrome_helper.exe"), 5.0),
            process(40, "notepad.exe", Some(r"C:\Windows\notepad.exe"), 20.0),
        ]);
        let response = list_processes(
            &snapshot,
            ProcessQuery {
                q: None,
                sort: SortKey::Cpu,
                order: SortOrder::Desc,
                limit: 0,
                offset: 0,
                favorites: vec!["chrome".to_owned()],
            },
        );

        let pids: Vec<u32> = response.processes.iter().map(|process| process.pid).collect();
        assert_eq!(pids, vec![30, 20, 10, 40]);
        assert_eq!(response.total, 4);
    }

    #[test]
    fn favorites_do_not_change_pagination_total() {
        let snapshot = snapshot(vec![
            process(10, "game.exe", Some(r"C:\Games\game.exe"), 80.0),
            process(20, "Chrome.exe", Some(r"C:\Apps\Chrome.exe"), 1.0),
        ]);
        let response = list_processes(
            &snapshot,
            ProcessQuery {
                q: None,
                sort: SortKey::Cpu,
                order: SortOrder::Desc,
                limit: 1,
                offset: 0,
                favorites: vec!["chrome.exe".to_owned()],
            },
        );

        assert_eq!(response.total, 2);
        assert_eq!(response.processes.len(), 1);
        assert_eq!(response.processes[0].pid, 20);
    }
}
