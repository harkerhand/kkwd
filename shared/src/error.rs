//! 共享协议层错误。

/// 协议 / 传输层错误。
#[derive(Debug, thiserror::Error)]
pub enum ProtocolError {
    #[error("I/O 错误: {0}")]
    Io(#[from] std::io::Error),

    #[error("加密握手失败: {0}")]
    Noise(#[from] snow::Error),

    #[error("序列化失败: {0}")]
    Codec(#[from] postcard::Error),

    #[error("配对令牌无效")]
    BadPairingToken,

    #[error("配对二维码无效")]
    BadPairingBundle,

    #[error("协议版本不匹配：令牌为 v{0}，当前为 v{1}")]
    VersionMismatch(u32, u32),

    #[error("配对二维码版本不匹配：二维码为 v{0}，当前为 v{1}")]
    BundleVersionMismatch(u32, u32),

    #[error("数据帧过大: {0} 字节")]
    FrameTooLarge(usize),

    #[error("消息过大: {0} 字节")]
    MessageTooLarge(usize),

    #[error("数据帧格式错误")]
    BadFrame,
}
