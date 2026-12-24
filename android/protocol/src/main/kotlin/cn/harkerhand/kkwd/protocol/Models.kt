// kkwd 协议数据模型，与 shared/src/lib.rs 中的 Rust 类型一一对应。
// 字段顺序即 postcard 序列化顺序，调整时务必同步修改编解码代码。

package cn.harkerhand.kkwd.protocol

/** 配对信息，对应 Rust 的 `PairingInfo`。 */
class PairingInfo(
    val host: String,
    val port: Int,
    val serverPublicKey: ByteArray,
    val psk: ByteArray,
) {
    init {
        require(serverPublicKey.size == 32) { "服务器公钥必须是 32 字节" }
        require(psk.size == 32) { "PSK 必须是 32 字节" }
    }

    override fun equals(other: Any?): Boolean =
        other is PairingInfo &&
            host == other.host &&
            port == other.port &&
            serverPublicKey.contentEquals(other.serverPublicKey) &&
            psk.contentEquals(other.psk)

    override fun hashCode(): Int {
        var result = host.hashCode()
        result = 31 * result + port
        result = 31 * result + serverPublicKey.contentHashCode()
        result = 31 * result + psk.contentHashCode()
        return result
    }

    override fun toString(): String = "PairingInfo(host=$host, port=$port)"
}

/** 服务器静态信息。 */
data class ServerInfo(
    val hostname: String?,
    val osName: String?,
    val osVersion: String?,
    val kernelVersion: String?,
    val cpuBrand: String,
    val physicalCores: Int?,
    val logicalCores: Int,
    val intervalMs: Long,
    val startedAtMs: Long,
    val memoryDescription: String,
    val gpuModels: List<String>,
    val iperf3Enabled: Boolean = false,
)

/** 单块 GPU 的实时信息。 */
data class GpuInfo(
    val vendor: String? = null,
    val model: String? = null,
    val usage: Float? = null,
    val totalMemory: Long? = null,
    val usedMemory: Long? = null,
    val clockMhz: Long? = null,
    val temperatureC: Float? = null,
    val powerW: Float? = null,
)

/** 整机实时指标。 */
data class SystemStats(
    val cpuUsage: Float = 0f,
    val perCoreUsage: List<Float> = emptyList(),
    val memoryTotal: Long = 0,
    val memoryUsed: Long = 0,
    val swapTotal: Long = 0,
    val swapUsed: Long = 0,
    val uptimeSecs: Long = 0,
    val gpus: List<GpuInfo> = emptyList(),
    val perCoreMhz: List<Long> = emptyList(),
    val cpuTemperatureC: Float? = null,
    val cpuPowerW: Float? = null,
    val networks: List<NetworkInfo> = emptyList(),
)

data class NetworkInfo(
    val name: String,
    val model: String,
    val mac: String,
    val ip: String?,
    val downloadBps: Long?,
    val uploadBps: Long?,
)

/** 单个进程的实时信息。 */
data class ProcessInfo(
    val pid: Long,
    val creationTime: Long,
    val parentPid: Long?,
    val name: String,
    val exe: String?,
    val status: String,
    val cpuUsage: Float,
    val memory: Long,
    val virtualMemory: Long,
    val startTime: Long,
    val runTime: Long,
    val user: String?,
    val displayName: String? = null,
    val windowsComponent: Boolean = false,
)

/** 整机指标响应。 */
data class SystemResponse(
    val seq: Long,
    val timestampMs: Long,
    val system: SystemStats,
)

/** 进程列表响应，采样序号独立于性能页。 */
data class ProcessListResponse(
    val seq: Long,
    val timestampMs: Long,
    val processes: List<ProcessInfo>,
)


/** 排序方向。 */
enum class SortOrder {
    Asc,
    Desc,
}

data class ProcessId(val pid: Long, val creationTime: Long)

/** 结束方式：优雅结束或强制结束。 */
enum class KillAction {
    Stop,
    Kill,
}

/** 批量操作请求。 */
data class BatchRequest(
    val action: KillAction,
    val targets: List<ProcessId>,
)

/** 单个进程操作结果。 */
data class ActionResult(
    val pid: Long,
    val name: String?,
    val success: Boolean,
    val message: String,
)

/** 批量操作结果。 */
data class BatchResponse(
    val results: List<ActionResult>,
)

/** 客户端请求，对应 Rust 的 `Request` 枚举。 */
sealed interface Request {
    data object ServerInfo : Request

    data object System : Request

    data object Processes : Request

    data class Stop(val target: ProcessId) : Request

    data class Kill(val target: ProcessId) : Request

    data class Batch(val request: BatchRequest) : Request

    data object Ping : Request

    data class SpeedTest(val ip: String) : Request
    data class ManualSpeedTest(val ip: String) : Request

    data class Icons(val targets: List<ProcessId>) : Request
}

/** 服务端响应，对应 Rust 的 `Response` 枚举。 */
sealed interface Response {
    data class ServerInfo(val info: cn.harkerhand.kkwd.protocol.ServerInfo) : Response

    data class System(val system: SystemResponse) : Response

    data class Processes(val processes: ProcessListResponse) : Response

    data class Action(val result: ActionResult) : Response

    data class Batch(val response: BatchResponse) : Response

    data object Pong : Response

    data class Error(val message: String) : Response

    data class SpeedTest(val port: Int) : Response

    data class Icons(val images: List<ByteArray>) : Response
}
