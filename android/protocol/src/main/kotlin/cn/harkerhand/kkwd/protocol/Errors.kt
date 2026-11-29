package cn.harkerhand.kkwd.protocol

/** 协议层或网络层错误。消息可以直接展示给用户。 */
class KkwdProtocolException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** 配对令牌无效。 */
class PairingTokenException(message: String) : Exception(message)
