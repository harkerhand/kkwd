//! kkwd Android 客户端的 JNI 协议核心。
//!
//! 这里不重复实现协议，而是直接复用 `kkwd-shared`：
//! - 配对令牌由 [`PairingInfo::decode`] 解析；
//! - 握手 / 加密 / 分块由 [`EncryptedConnection`] 完成；
//! - 请求 / 响应继续用 postcard 序列化。
//!
//! JNI 层只负责连接句柄管理与错误转换，Kotlin 侧拿到的是响应字节，
//! 再用极小规模的 postcard 读取器还原成 UI 模型。

use std::{
    collections::HashMap,
    net::{TcpStream, ToSocketAddrs},
    panic::{AssertUnwindSafe, catch_unwind},
    sync::{
        Arc, Mutex, MutexGuard, OnceLock,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};

use jni::{
    Env, EnvUnowned,
    errors::ThrowRuntimeExAndDefault,
    objects::{JByteArray, JClass, JString},
    sys::{jbyteArray, jint, jlong},
};
use kkwd_shared::{EncryptedConnection, PairingInfo, Request};

/// 连接句柄表：句柄 → 加密连接。
type SharedConnection = Arc<Mutex<EncryptedConnection>>;

/// 连接超时上限，避免把界面卡死太久。
const MAX_CONNECT_TIMEOUT_MS: u64 = 30_000;
/// 单次请求读取超时上限。
const MAX_READ_TIMEOUT_MS: u64 = 120_000;

static NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);

fn registry() -> &'static Mutex<HashMap<u64, SharedConnection>> {
    static REGISTRY: OnceLock<Mutex<HashMap<u64, SharedConnection>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

/// 锁中毒时继续使用内部数据，避免一次 panic 让整个协议核心不可用。
fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn throw_io(env: &mut Env<'_>, message: impl AsRef<str>) {
    let _ = env.throw_new(
        jni::jni_str!("java/io/IOException"),
        jni::strings::JNIString::from(message.as_ref()),
    );
}

fn connect_impl(token: &str, timeout_ms: i32, read_timeout_ms: i32) -> Result<u64, String> {
    let pairing = PairingInfo::decode(token).map_err(|error| format!("配对令牌无效: {error}"))?;
    let timeout = Duration::from_millis((timeout_ms.max(1_000) as u64).min(MAX_CONNECT_TIMEOUT_MS));
    let read_timeout =
        Duration::from_millis((read_timeout_ms.max(1_000) as u64).min(MAX_READ_TIMEOUT_MS));

    let addresses = (pairing.host.as_str(), pairing.port)
        .to_socket_addrs()
        .map_err(|error| format!("无法解析地址 {}:{}：{error}", pairing.host, pairing.port))?;

    let mut last_error = None;
    let mut stream = None;
    for address in addresses {
        match TcpStream::connect_timeout(&address, timeout) {
            Ok(connected) => {
                stream = Some(connected);
                break;
            }
            Err(error) => last_error = Some(error),
        }
    }

    let stream = stream.ok_or_else(|| {
        let detail = last_error
            .map(|error| error.to_string())
            .unwrap_or_else(|| "没有可用的地址".to_owned());
        format!("无法连接 {}:{}：{detail}", pairing.host, pairing.port)
    })?;

    let connection = EncryptedConnection::connect(stream, &pairing.server_public_key, &pairing.psk)
        .map_err(|error| format!("加密握手失败: {error}"))?;

    // shared 默认给长连接 300 秒读取超时；手机端请求需要更快失败。
    connection
        .set_read_timeout(Some(read_timeout))
        .map_err(|error| format!("设置读取超时失败: {error}"))?;

    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    lock_unpoisoned(registry()).insert(handle, Arc::new(Mutex::new(connection)));
    Ok(handle)
}

fn request_impl(handle: i64, payload: Vec<u8>) -> Result<Vec<u8>, String> {
    if handle <= 0 {
        return Err("连接句柄无效".to_owned());
    }
    let handle = handle as u64;
    let connection = lock_unpoisoned(registry())
        .get(&handle)
        .cloned()
        .ok_or_else(|| "连接已关闭".to_owned())?;

    let request: Request =
        postcard::from_bytes(&payload).map_err(|error| format!("请求编码错误: {error}"))?;

    let result = {
        let mut connection = lock_unpoisoned(&connection);
        connection
            .send(&request)
            .and_then(|_| connection.recv_bytes())
    };

    match result {
        Ok(response) => Ok(response),
        Err(error) => {
            // 请求失败后连接状态不可信，直接丢弃；Kotlin 侧会重新建立连接。
            lock_unpoisoned(registry()).remove(&handle);
            Err(format!("请求失败: {error}"))
        }
    }
}

// ---------------------------------------------------------------------------
// JNI 入口。函数名必须与 Kotlin 侧 NativeKkwdClient 的 external 声明一致。
// ---------------------------------------------------------------------------

/// 使用配对令牌建立加密连接，返回连接句柄。失败时抛出 `java.io.IOException`。
#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeConnect(
    mut env: EnvUnowned<'_>,
    _class: JClass<'_>,
    token: JString<'_>,
    timeout_ms: jint,
    read_timeout_ms: jint,
) -> jlong {
    env.with_env(|env| -> jni::errors::Result<_> {
        let token: String = match token.try_to_string(env) {
            Ok(value) => value,
            Err(error) => {
                throw_io(env, format!("无法读取配对令牌: {error}"));
                return Ok(0);
            }
        };

        Ok(
            match catch_unwind(AssertUnwindSafe(|| {
                connect_impl(&token, timeout_ms, read_timeout_ms)
            })) {
                Ok(Ok(handle)) => handle as jlong,
                Ok(Err(message)) => {
                    throw_io(env, message);
                    0
                }
                Err(_) => {
                    throw_io(env, "原生协议核心发生内部错误");
                    0
                }
            },
        )
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// 发送一条 postcard 请求并返回 postcard 响应。失败时抛出 `java.io.IOException`。
#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeRequest(
    mut env: EnvUnowned<'_>,
    _class: JClass<'_>,
    handle: jlong,
    request: JByteArray<'_>,
) -> jbyteArray {
    env.with_env(|env| -> jni::errors::Result<_> {
        let payload = match env.convert_byte_array(&request) {
            Ok(value) => value,
            Err(error) => {
                throw_io(env, format!("无法读取请求数据: {error}"));
                return Ok(std::ptr::null_mut());
            }
        };

        Ok(
            match catch_unwind(AssertUnwindSafe(|| request_impl(handle, payload))) {
                Ok(Ok(response)) => match env.byte_array_from_slice(&response) {
                    Ok(array) => array.into_raw(),
                    Err(error) => {
                        throw_io(env, format!("无法返回响应数据: {error}"));
                        std::ptr::null_mut()
                    }
                },
                Ok(Err(message)) => {
                    throw_io(env, message);
                    std::ptr::null_mut()
                }
                Err(_) => {
                    throw_io(env, "原生协议核心发生内部错误");
                    std::ptr::null_mut()
                }
            },
        )
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// 关闭连接并释放句柄。重复调用是安全的。
#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeClose(
    _env: EnvUnowned<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if handle > 0 {
        lock_unpoisoned(registry()).remove(&(handle as u64));
    }
}
