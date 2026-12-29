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
    sync::{
        Arc, Mutex, MutexGuard, OnceLock,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};

use jni::{
    Env, EnvUnowned, jni_str,
    errors::{Error as JniError, ErrorPolicy, Result as JniResult},
    objects::{JByteArray, JClass, JString},
    strings::JNIString,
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

/// JNI 边界上的错误类型：业务错误携带中文提示，JNI 调用错误原样保留。
#[derive(Debug)]
enum NativeError {
    Message(String),
    Jni(JniError),
}

impl From<JniError> for NativeError {
    fn from(error: JniError) -> Self {
        NativeError::Jni(error)
    }
}

impl std::fmt::Display for NativeError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            NativeError::Message(message) => formatter.write_str(message),
            NativeError::Jni(error) => write!(formatter, "JNI 调用失败: {error}"),
        }
    }
}

impl std::error::Error for NativeError {}

/// 把所有 Rust 错误与 panic 统一转换为 `java.io.IOException` 抛给 Kotlin，
/// 并返回默认值（`0` 或空指针）。
struct ThrowIoAndDefault;

impl<T: Default, E: std::error::Error> ErrorPolicy<T, E> for ThrowIoAndDefault {
    type Captures<'unowned_env_local: 'native_method, 'native_method> = ();

    fn on_error<'unowned_env_local: 'native_method, 'native_method>(
        env: &mut Env<'unowned_env_local>,
        _captures: &mut Self::Captures<'unowned_env_local, 'native_method>,
        error: E,
    ) -> JniResult<T> {
        if env.exception_check() {
            return Ok(T::default());
        }
        // throw_new 抛出异常后总会返回 Err(JavaException)，这里忽略即可。
        let _ = env.throw_new(
            jni_str!("java/io/IOException"),
            JNIString::new(format!("{error}")),
        );
        Ok(T::default())
    }

    fn on_panic<'unowned_env_local: 'native_method, 'native_method>(
        env: &mut Env<'unowned_env_local>,
        _captures: &mut Self::Captures<'unowned_env_local, 'native_method>,
        _payload: Box<dyn std::any::Any + Send + 'static>,
    ) -> JniResult<T> {
        if env.exception_check() {
            return Ok(T::default());
        }
        let _ = env.throw_new(
            jni_str!("java/io/IOException"),
            jni_str!("原生协议核心发生内部错误"),
        );
        Ok(T::default())
    }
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
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeConnect<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    token: JString<'local>,
    timeout_ms: jint,
    read_timeout_ms: jint,
) -> jlong {
    unowned_env
        .with_env(|env| -> Result<jlong, NativeError> {
            let token = token.try_to_string(env).map_err(|error| {
                NativeError::Message(format!("无法读取配对令牌: {error}"))
            })?;
            let handle = connect_impl(&token, timeout_ms, read_timeout_ms)
                .map_err(NativeError::Message)?;
            Ok(handle as jlong)
        })
        .resolve::<ThrowIoAndDefault>()
}

/// 发送一条 postcard 请求并返回 postcard 响应。失败时抛出 `java.io.IOException`。
#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeRequest<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
    request: JByteArray<'local>,
) -> jbyteArray {
    unowned_env
        .with_env(|env| -> Result<jbyteArray, NativeError> {
            let payload = env
                .convert_byte_array(&request)
                .map_err(|error| NativeError::Message(format!("无法读取请求数据: {error}")))?;
            let response = request_impl(handle, payload).map_err(NativeError::Message)?;
            let array = env.byte_array_from_slice(&response).map_err(|error| {
                NativeError::Message(format!("无法返回响应数据: {error}"))
            })?;
            Ok(array.into_raw())
        })
        .resolve::<ThrowIoAndDefault>()
}

/// 关闭连接并释放句柄。重复调用是安全的。
#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_harkerhand_kkwd_protocol_NativeKkwdClient_nativeClose<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle > 0 {
        lock_unpoisoned(registry()).remove(&(handle as u64));
    }
}
