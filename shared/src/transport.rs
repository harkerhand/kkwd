//! 基于 Noise 协议的加密 TCP 传输层。
//!
//! 握手使用 `Noise_NKpsk2_25519_ChaChaPoly_BLAKE2s`：
//! - 非对称部分：X25519 临时密钥交换（前向保密）+ 服务器静态公钥（身份）；
//! - 对称部分：ChaCha20-Poly1305 加密 + BLAKE2s 哈希；
//! - 配对认证：双方共享 32 字节预共享密钥（PSK），在握手第 2 步混入。
//!
//! 握手完成后，每条应用消息先序列化（postcard），再按 32 KiB 分块，
//! 每块作为一个 Noise transport message 加密，外层加 4 字节长度前缀。

use std::{
    io::{Read, Write},
    net::TcpStream,
    time::Duration,
};

use serde::{Serialize, de::DeserializeOwned};
use snow::{Builder, TransportState, params::NoiseParams};

use crate::{PairingInfo, ProtocolError, Request, Response};

const NOISE_PATTERN: &str = "Noise_NKpsk2_25519_ChaChaPoly_BLAKE2s";
const PSK_INDEX: u8 = 2;
const TAG_LEN: usize = 16;
/// Noise 协议单条消息上限（含 16 字节认证标签）。
const MAX_FRAME: usize = 65535;
/// 分块大小，留足余量给认证标签。
const CHUNK_SIZE: usize = 32 * 1024;
/// 单条应用消息上限，防止对端用超大分片耗尽内存。
const MAX_MESSAGE: usize = 8 * 1024 * 1024;
const LAST_FLAG: u8 = 0x01; // 分块头：最后一块

fn noise_params() -> NoiseParams {
    NOISE_PATTERN.parse().expect("内置 Noise pattern 必须合法")
}

/// 生成一对 X25519 静态密钥（私钥, 公钥）。
pub fn generate_keypair() -> Result<(Vec<u8>, Vec<u8>), ProtocolError> {
    let keypair = Builder::new(noise_params()).generate_keypair()?;
    Ok((keypair.private, keypair.public))
}

/// 生成 32 字节预共享密钥。
pub fn random_psk() -> [u8; 32] {
    rand::random()
}

/// 已完成握手、可收发加密消息的 TCP 连接。
pub struct EncryptedConnection {
    stream: TcpStream,
    transport: TransportState,
}

impl EncryptedConnection {
    /// 服务端：接收一个连接并完成响应方握手。
    pub fn accept(
        mut stream: TcpStream,
        server_private_key: &[u8],
        psk: &[u8; 32],
    ) -> Result<Self, ProtocolError> {
        prepare_stream(&stream)?;
        let mut handshake = Builder::new(noise_params())
            .prologue(b"kkwd")?
            .local_private_key(server_private_key)?
            .psk(PSK_INDEX, psk)?
            .build_responder()?;

        let message = read_frame(&mut stream)?;
        let mut payload = vec![0u8; MAX_FRAME];
        handshake.read_message(&message, &mut payload)?;

        let mut output = vec![0u8; MAX_FRAME];
        let len = handshake.write_message(&[], &mut output)?;
        write_frame(&mut stream, &output[..len])?;

        let transport = handshake.into_transport_mode()?;
        ready_stream(&stream)?;
        Ok(Self { stream, transport })
    }

    /// 客户端：连接服务器并完成发起方握手。
    pub fn connect(
        mut stream: TcpStream,
        server_public_key: &[u8],
        psk: &[u8; 32],
    ) -> Result<Self, ProtocolError> {
        prepare_stream(&stream)?;
        let mut handshake = Builder::new(noise_params())
            .prologue(b"kkwd")?
            .remote_public_key(server_public_key)?
            .psk(PSK_INDEX, psk)?
            .build_initiator()?;

        let mut output = vec![0u8; MAX_FRAME];
        let len = handshake.write_message(&[], &mut output)?;
        write_frame(&mut stream, &output[..len])?;

        let message = read_frame(&mut stream)?;
        let mut payload = vec![0u8; MAX_FRAME];
        handshake.read_message(&message, &mut payload)?;

        let transport = handshake.into_transport_mode()?;
        ready_stream(&stream)?;
        Ok(Self { stream, transport })
    }

    /// 使用配对信息中的服务器公钥与 PSK 连接。
    pub fn connect_with_pairing(
        stream: TcpStream,
        pairing: &PairingInfo,
    ) -> Result<Self, ProtocolError> {
        Self::connect(stream, &pairing.server_public_key, &pairing.psk)
    }

    /// 发送一条应用消息（自动二进制序列化 + 分块加密）。
    pub fn send<T: Serialize>(&mut self, message: &T) -> Result<(), ProtocolError> {
        let data = postcard::to_allocvec(message)?;
        if data.len() > MAX_MESSAGE {
            return Err(ProtocolError::MessageTooLarge(data.len()));
        }

        let mut chunks = data.chunks(CHUNK_SIZE).peekable();
        if chunks.peek().is_none() {
            // 空消息也至少需要一个分块，否则对端不知道消息结束。
            self.send_chunk(&[], true)?;
        } else {
            while let Some(chunk) = chunks.next() {
                self.send_chunk(chunk, chunks.peek().is_none())?;
            }
        }
        Ok(())
    }

    /// 接收一条完整应用消息并反序列化。
    pub fn recv<T: DeserializeOwned>(&mut self) -> Result<T, ProtocolError> {
        let data = self.recv_bytes()?;
        let (value, rest) = postcard::take_from_bytes(&data)?;
        if !rest.is_empty() {
            return Err(ProtocolError::BadFrame);
        }
        Ok(value)
    }

    /// JNI 直接转交已认证的响应，避免再构造、序列化整份快照。
    pub fn recv_bytes(&mut self) -> Result<Vec<u8>, ProtocolError> {
        let mut data = Vec::new();
        loop {
            let frame = read_frame(&mut self.stream)?;
            let mut plain = vec![0u8; frame.len()];
            let len = self.transport.read_message(&frame, &mut plain)?;
            if len == 0 {
                return Err(ProtocolError::BadFrame);
            }

            data.extend_from_slice(&plain[1..len]);
            if data.len() > MAX_MESSAGE {
                return Err(ProtocolError::MessageTooLarge(data.len()));
            }
            if plain[0] & LAST_FLAG != 0 {
                break;
            }
        }
        Ok(data)
    }

    /// 发送请求并等待对应响应。
    pub fn request(&mut self, request: &Request) -> Result<Response, ProtocolError> {
        self.send(request)?;
        self.recv()
    }

    /// 调整应用层读取超时；服务端可用它限制未认证连接发送首个请求的时间。
    pub fn set_read_timeout(&self, timeout: Option<Duration>) -> Result<(), ProtocolError> {
        self.stream.set_read_timeout(timeout)?;
        Ok(())
    }

    fn send_chunk(&mut self, chunk: &[u8], last: bool) -> Result<(), ProtocolError> {
        let mut plain = Vec::with_capacity(1 + chunk.len());
        plain.push(if last { LAST_FLAG } else { 0 });
        plain.extend_from_slice(chunk);

        let mut ciphertext = vec![0u8; plain.len() + TAG_LEN];
        let len = self.transport.write_message(&plain, &mut ciphertext)?;
        write_frame(&mut self.stream, &ciphertext[..len])
    }
}

/// 握手阶段使用较短的超时，避免未认证连接长期占用线程。
fn prepare_stream(stream: &TcpStream) -> Result<(), ProtocolError> {
    stream.set_nodelay(true)?;
    stream.set_read_timeout(Some(Duration::from_secs(15)))?;
    stream.set_write_timeout(Some(Duration::from_secs(15)))?;
    Ok(())
}

/// 握手完成后放宽超时；客户端轮询间隔通常为 1–2 秒。
fn ready_stream(stream: &TcpStream) -> Result<(), ProtocolError> {
    stream.set_read_timeout(Some(Duration::from_secs(300)))?;
    stream.set_write_timeout(Some(Duration::from_secs(60)))?;
    Ok(())
}

// ---------------------------------------------------------------------------
// 帧格式：4 字节小端长度 + 负载（握手阶段为明文 Noise 消息，之后为密文）
// ---------------------------------------------------------------------------

fn write_frame(stream: &mut TcpStream, data: &[u8]) -> Result<(), ProtocolError> {
    if data.len() > MAX_FRAME {
        return Err(ProtocolError::FrameTooLarge(data.len()));
    }
    stream.write_all(&(data.len() as u32).to_le_bytes())?;
    stream.write_all(data)?;
    Ok(())
}

fn read_frame(stream: &mut TcpStream) -> Result<Vec<u8>, ProtocolError> {
    let mut length = [0u8; 4];
    stream.read_exact(&mut length)?;
    let length = u32::from_le_bytes(length) as usize;
    if length > MAX_FRAME {
        return Err(ProtocolError::FrameTooLarge(length));
    }
    let mut data = vec![0u8; length];
    stream.read_exact(&mut data)?;
    Ok(data)
}
