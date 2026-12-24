// postcard 二进制格式的最小实现。
//
// 与 Rust 端保持一致的规则：
// - u8 直接写 1 字节；
// - u16 / u32 / u64 / usize 使用无符号 LEB128 varint；
// - f32 使用 4 字节小端；
// - String / Vec 先写元素数量（varint），再写内容；
// - Option 先写 0/1，再写 Some 的值；
// - 枚举写 variant 序号（varint），再写各字段；
// - 结构体按字段声明顺序连续写入，没有额外长度前缀。

package cn.harkerhand.kkwd.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private const val MAX_COLLECTION_SIZE = 1_000_000

internal class PostcardWriter {
    private val out = ByteArrayOutputStream()

    fun writeByte(value: Int) {
        out.write(value and 0xFF)
    }

    fun writeBytes(value: ByteArray) {
        out.write(value)
    }

    /** 固定长度字节数组：serde 会把 `[u8; N]` 当元组，每个 u8 直接写 1 字节。 */
    fun writeFixedBytes(value: ByteArray) {
        out.write(value)
    }

    fun writeVarUInt(value: ULong) {
        var current = value
        while (current >= 0x80u) {
            out.write(((current and 0x7Fu).toInt()) or 0x80)
            current = current shr 7
        }
        out.write(current.toInt())
    }

    fun writeU32(value: Long) {
        require(value in 0..0xFFFF_FFFFL) { "u32 越界: $value" }
        writeVarUInt(value.toULong())
    }

    fun writeUSize(value: Int) {
        require(value >= 0) { "usize 不能为负数: $value" }
        writeVarUInt(value.toULong())
    }

    fun writeU64(value: Long) {
        writeVarUInt(value.toULong())
    }

    fun writeF32(value: Float) {
        val bits = value.toRawBits()
        writeByte(bits and 0xFF)
        writeByte((bits ushr 8) and 0xFF)
        writeByte((bits ushr 16) and 0xFF)
        writeByte((bits ushr 24) and 0xFF)
    }

    fun writeBool(value: Boolean) = writeByte(if (value) 1 else 0)

    fun writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeUSize(bytes.size)
        writeBytes(bytes)
    }

    fun writeOptionString(value: String?) {
        if (value == null) writeByte(0) else {
            writeByte(1)
            writeString(value)
        }
    }

    fun writeOptionU32(value: Long?) {
        if (value == null) writeByte(0) else {
            writeByte(1)
            writeU32(value)
        }
    }

    fun writeOptionF32(value: Float?) {
        if (value == null) writeByte(0) else {
            writeByte(1)
            writeF32(value)
        }
    }

    fun writeOptionU64(value: Long?) {
        if (value == null) writeByte(0) else {
            writeByte(1)
            writeU64(value)
        }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

internal class PostcardReader(private val data: ByteArray) {
    private var position = 0

    val remaining: Int
        get() = data.size - position

    fun readByte(): Int {
        if (position >= data.size) throw KkwdProtocolException("数据提前结束")
        return data[position++].toInt() and 0xFF
    }

    fun readBytes(count: Int): ByteArray {
        if (count < 0 || count > data.size - position) {
            throw KkwdProtocolException("数据长度不足：需要 $count 字节，剩余 $remaining 字节")
        }
        val result = data.copyOfRange(position, position + count)
        position += count
        return result
    }

    fun readFixedBytes(count: Int): ByteArray = readBytes(count)

    fun readVarUInt(): ULong {
        var result = 0uL
        var shift = 0
        while (true) {
            if (shift > 63) throw KkwdProtocolException("varint 溢出")
            val byte = readByte()
            result = result or ((byte.toULong() and 0x7FuL) shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }

    fun readU32(): Long {
        val value = readVarUInt()
        if (value > 0xFFFF_FFFFuL) throw KkwdProtocolException("u32 越界")
        return value.toLong()
    }

    fun readUSize(): Int {
        val value = readVarUInt()
        if (value > Int.MAX_VALUE.toULong()) throw KkwdProtocolException("usize 超出范围")
        return value.toInt()
    }

    fun readU64(): Long = readVarUInt().toLong()

    fun readF32(): Float {
        val b0 = readByte()
        val b1 = readByte()
        val b2 = readByte()
        val b3 = readByte()
        val bits = b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        return Float.fromBits(bits)
    }

    fun readBool(): Boolean = when (val value = readByte()) {
        0 -> false
        1 -> true
        else -> throw KkwdProtocolException("非法的布尔值 $value")
    }

    fun readString(): String {
        val length = readUSize()
        if (length > remaining) throw KkwdProtocolException("字符串长度超出数据范围")
        val bytes = readBytes(length)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: Exception) {
            throw KkwdProtocolException("字符串不是合法的 UTF-8", error)
        }
    }

    fun readOptionString(): String? = when (val present = readByte()) {
        0 -> null
        1 -> readString()
        else -> throw KkwdProtocolException("非法的 Option 标记 $present")
    }

    fun readOptionU32(): Long? = when (val present = readByte()) {
        0 -> null
        1 -> readU32()
        else -> throw KkwdProtocolException("非法的 Option 标记 $present")
    }

    fun readOptionUSize(): Int? = when (val present = readByte()) {
        0 -> null
        1 -> readUSize()
        else -> throw KkwdProtocolException("非法的 Option 标记 $present")
    }

    fun readOptionF32(): Float? = when (val present = readByte()) {
        0 -> null
        1 -> readF32()
        else -> throw KkwdProtocolException("非法的 Option 标记 $present")
    }

    fun readOptionU64(): Long? = when (val present = readByte()) {
        0 -> null
        1 -> readU64()
        else -> throw KkwdProtocolException("非法的 Option 标记 $present")
    }

    fun readCollectionSize(elementMinSize: Int = 1): Int {
        val size = readUSize()
        if (size > MAX_COLLECTION_SIZE) {
            throw KkwdProtocolException("集合元素过多: $size")
        }
        if (elementMinSize > 0 && size > remaining / elementMinSize) {
            throw KkwdProtocolException("集合长度超出数据范围")
        }
        return size
    }

    fun ensureEnd() {
        if (position != data.size) {
            throw KkwdProtocolException("数据末尾有多余的 ${data.size - position} 字节")
        }
    }
}

// ---------------------------------------------------------------------------
// 配对信息
// ---------------------------------------------------------------------------

internal fun encodePairingPayload(info: PairingInfo): ByteArray = PostcardWriter().apply {
    writeString(info.host)
    writeU32(info.port.toLong())
    writeFixedBytes(info.serverPublicKey)
    writeFixedBytes(info.psk)
}.toByteArray()

internal fun decodePairingPayload(bytes: ByteArray): PairingInfo {
    val reader = PostcardReader(bytes)
    val host = reader.readString()
    val port = reader.readU32().toInt()
    val publicKey = reader.readFixedBytes(32)
    val psk = reader.readFixedBytes(32)
    reader.ensureEnd()
    if (port !in 1..65535) throw PairingTokenException("端口号无效: $port")
    if (host.isBlank()) throw PairingTokenException("服务器地址为空")
    return PairingInfo(host, port, publicKey, psk)
}

// ---------------------------------------------------------------------------
// 请求
// ---------------------------------------------------------------------------

private fun PostcardWriter.writeTarget(target: ProcessId) {
    writeU32(target.pid)
    writeU64(target.creationTime)
}

internal fun encodeRequest(request: Request): ByteArray = PostcardWriter().apply {
    when (request) {
        Request.ServerInfo -> writeU32(0)
        Request.System -> writeU32(1)
        Request.Processes -> writeU32(2)
        is Request.Stop -> {
            writeU32(3)
            writeTarget(request.target)
        }
        is Request.Kill -> {
            writeU32(4)
            writeTarget(request.target)
        }
        is Request.Batch -> {
            writeU32(5)
            writeU32(request.request.action.ordinal.toLong())
            writeUSize(request.request.targets.size)
            request.request.targets.forEach { writeTarget(it) }
        }
        Request.Ping -> writeU32(6)
        is Request.ManualSpeedTest -> {
            writeU32(9)
            writeString(request.ip)
        }
        is Request.SpeedTest -> {
            writeU32(8)
            writeString(request.ip)
        }
        is Request.Icons -> {
            require(request.targets.size in 1..8)
            writeU32(7)
            writeUSize(request.targets.size)
            request.targets.forEach { writeTarget(it) }
        }
    }
}.toByteArray()

// ---------------------------------------------------------------------------
// 响应
// ---------------------------------------------------------------------------

internal fun decodeResponse(bytes: ByteArray): Response {
    val reader = PostcardReader(bytes)
    val response = when (val variant = reader.readU32()) {
        0L -> Response.ServerInfo(reader.readServerInfo())
        1L -> Response.System(reader.readSystemResponse())
        2L -> Response.Processes(reader.readProcessListResponse())
        3L -> Response.Action(reader.readActionResult())
        4L -> Response.Batch(BatchResponse(reader.readList { readActionResult() }))
        5L -> Response.Pong
        6L -> Response.Error(reader.readString())
        7L -> {
            val count = reader.readUSize()
            if (count !in 1..8) throw KkwdProtocolException("图标数量异常")
            Response.Icons(List(count) {
                val length = reader.readUSize()
                if (length > 32768) throw KkwdProtocolException("图标过大")
                reader.readBytes(length)
            })
        }
        8L -> {
            val port = reader.readU32()
            if (port !in 1L..65535L) throw KkwdProtocolException("测速端口无效")
            Response.SpeedTest(port.toInt())
        }
        else -> throw KkwdProtocolException("未知的响应类型: $variant")
    }
    reader.ensureEnd()
    return response
}

private fun PostcardReader.readServerInfo(): ServerInfo = ServerInfo(
    hostname = readOptionString(),
    osName = readOptionString(),
    osVersion = readOptionString(),
    kernelVersion = readOptionString(),
    cpuBrand = readString(),
    physicalCores = readOptionUSize(),
    logicalCores = readUSize(),
    intervalMs = readU64(),
    startedAtMs = readU64(),
    memoryDescription = readString(),
    gpuModels = readList { readString() },
    iperf3Enabled = readBool(),
)

private fun PostcardReader.readSystemResponse(): SystemResponse = SystemResponse(
    seq = readU64(),
    timestampMs = readU64(),
    system = readSystemStats(),
)

private fun PostcardReader.readSystemStats(): SystemStats = SystemStats(
    cpuUsage = readF32(),
    perCoreUsage = readList { readF32() },
    memoryTotal = readU64(),
    memoryUsed = readU64(),
    swapTotal = readU64(),
    swapUsed = readU64(),
    uptimeSecs = readU64(),
    gpus = readList { readGpuInfo() },
    perCoreMhz = readList { readU64() },
    cpuTemperatureC = readOptionF32(),
    cpuPowerW = readOptionF32(),
    networks = readList {
        NetworkInfo(
            name = readString(),
            model = readString(),
            mac = readString(),
            ip = readOptionString(),
            downloadBps = readOptionU64(),
            uploadBps = readOptionU64(),
        )
    },
)

private fun PostcardReader.readGpuInfo(): GpuInfo = GpuInfo(
    vendor = readOptionString(),
    model = readOptionString(),
    usage = readOptionF32(),
    totalMemory = readOptionU64(),
    usedMemory = readOptionU64(),
    clockMhz = readOptionU32(),
    temperatureC = readOptionF32(),
    powerW = readOptionF32(),
)

private fun PostcardReader.readProcessListResponse(): ProcessListResponse = ProcessListResponse(
    seq = readU64(),
    timestampMs = readU64(),
    processes = readList { readProcessInfo() },
)

private fun PostcardReader.readProcessInfo(): ProcessInfo = ProcessInfo(
    pid = readU32(),
    creationTime = readU64(),
    parentPid = readOptionU32(),
    name = readString(),
    exe = readOptionString(),
    status = readString(),
    cpuUsage = readF32(),
    memory = readU64(),
    virtualMemory = readU64(),
    startTime = readU64(),
    runTime = readU64(),
    user = readOptionString(),
    displayName = readOptionString(),
    windowsComponent = readBool(),
)

private fun PostcardReader.readActionResult(): ActionResult = ActionResult(
    pid = readU32(),
    name = readOptionString(),
    success = readBool(),
    message = readString(),
)

private inline fun <T> PostcardReader.readList(noinline element: PostcardReader.() -> T): List<T> {
    val size = readCollectionSize()
    return ArrayList<T>(size).apply {
        repeat(size) { add(element()) }
    }
}
