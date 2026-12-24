//! 仅供 JVM 集成测试使用的本地 kkwd 服务端。
//!
//! 启动后在标准输出打印两行：
//! ```text
//! TOKEN kkwd_...
//! PORT 12345
//! ```
//! 然后等待一个客户端连接，按真实协议处理请求直到断开。
//!
//! 该程序通过 `interop-server` feature 启用，Android 构建不会编译它。

use std::{
    io::{self, Write},
    net::{TcpListener, TcpStream},
};

use kkwd_shared::{
    ActionResult, BatchResponse, EncryptedConnection, GpuInfo, PairingInfo, ProcessInfo,
    ProcessListResponse, Request, Response, ServerInfo, SystemResponse, SystemStats,
};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let port = listener.local_addr()?.port();

    let (server_private, server_public) = kkwd_shared::transport::generate_keypair()?;
    let psk = kkwd_shared::transport::random_psk();
    let pairing = PairingInfo {
        host: "127.0.0.1".to_owned(),
        port,
        server_public_key: server_public.try_into().map_err(|_| "生成公钥失败")?,
        psk,
    };

    println!("TOKEN {}", pairing.encode()?);
    println!("PORT {port}");
    io::stdout().flush()?;

    let (stream, _) = listener.accept()?;
    serve(stream, &server_private, &psk)?;
    Ok(())
}

fn serve(
    stream: TcpStream,
    private_key: &[u8],
    psk: &[u8],
) -> Result<(), Box<dyn std::error::Error>> {
    let mut connection = EncryptedConnection::accept(stream, private_key, psk)?;
    while let Ok(request) = connection.recv::<Request>() {
        connection.send(&handle_request(request))?;
    }
    Ok(())
}

fn handle_request(request: Request) -> Response {
    match request {
        Request::ServerInfo => Response::ServerInfo(sample_server_info()),
        Request::System => Response::System(SystemResponse {
            seq: 42,
            timestamp_ms: 1_700_000_000_000,
            system: SystemStats {
                cpu_usage: 42.5,
                per_core_usage: vec![10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0],
                memory_total: 32 * 1024 * 1024 * 1024,
                memory_used: 12 * 1024 * 1024 * 1024,
                swap_total: 8 * 1024 * 1024 * 1024,
                swap_used: 1024 * 1024 * 1024,
                uptime_secs: 123_456,
                gpus: vec![GpuInfo {
                    vendor: Some("测试显卡厂商".to_owned()),
                    model: Some("Test GPU 9000".to_owned()),
                    usage: Some(37.25),
                    total_memory: Some(24 * 1024 * 1024 * 1024),
                    used_memory: Some(6 * 1024 * 1024 * 1024),
                    ..Default::default()
                }],
                ..Default::default()
            },
        }),
        Request::Processes => {
            let process = ProcessInfo {
                pid: 4242,
                parent_pid: Some(1000),
                name: "测试.exe".into(),
                creation_time: 133000000000000001,
                exe: Some("C:\\测试 目录\\进程.exe".to_owned()),
                status: "Run".to_owned(),
                cpu_usage: 12.75,
                memory: 512 * 1024 * 1024,
                virtual_memory: 2 * 1024 * 1024 * 1024,
                start_time: 1_600_000_000,
                run_time: 3600,
                user: Some("测试用户".to_owned()),
                display_name: Some("测试程序".to_owned()),
                windows_component: true,
            };
            Response::Processes(ProcessListResponse {
                seq: 42,
                timestamp_ms: 1_700_000_000_000,
                processes: vec![process].into(),
            })
        }
        Request::Stop(kkwd_shared::ProcessId { pid, .. }) => Response::Action(ActionResult {
            pid,
            name: Some("待关闭进程".to_owned()),
            success: true,
            message: format!("已向 {pid} 发送 WM_CLOSE"),
        }),
        Request::Kill(kkwd_shared::ProcessId { pid, .. }) => Response::Action(ActionResult {
            pid,
            name: None,
            success: false,
            message: format!("拒绝结束测试进程 {pid}"),
        }),
        Request::Batch(request) => {
            let results = request
                .targets
                .iter()
                .map(|target| {
                    let pid = target.pid;
                    ActionResult {
                        pid,
                        name: Some(format!("进程-{pid}")),
                        success: true,
                        message: format!("动作 {:?} 已执行", request.action),
                    }
                })
                .collect();
            Response::Batch(BatchResponse { results })
        }
        Request::Ping => Response::Pong,
        Request::SpeedTest(_) | Request::ManualSpeedTest(_) => Response::SpeedTest(5201),
        Request::Icons(ids) => Response::Icons(
            ids.into_iter()
                .map(|id| match (id.pid, id.creation_time) {
                    (4242, 133000000000000001) => vec![0x89; 17000],
                    _ => vec![],
                })
                .collect(),
        ),
    }
}

fn sample_server_info() -> ServerInfo {
    ServerInfo {
        hostname: Some("KKWD-测试主机".to_owned()),
        os_name: Some("Windows".to_owned()),
        os_version: Some("Windows 11 Pro 测试版".to_owned()),
        kernel_version: Some("10.0.26100".to_owned()),
        // 超长字段用于验证 32 KiB 分块与重组。
        cpu_brand: format!("{}测试 CPU", "x".repeat(120_000)),
        physical_cores: Some(8),
        logical_cores: 16,
        interval_ms: 1000,
        started_at_ms: 1_699_000_000_000,
        memory_description: "DDR5 6000 MT/s 16 GB × 2".to_owned(),
        iperf3_enabled: true,
        gpu_models: vec!["Test GPU".to_owned()],
    }
}
