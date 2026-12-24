// 扫码配对流程：
// 1. CameraX 预览 + ZXing 解码终端二维码；
// 2. 二维码可以是多地址配对包（kkwdb_），也可以是单个/多个单地址令牌；
// 3. 对每个地址执行完整的 Noise 握手 + ServerInfo 请求，展示测试结果；
// 4. 用户选择地址后再保存服务器。
//
// 这里使用 CameraX + ZXing，而不是 Google Play 服务提供的扫码组件，
// 因此不依赖 GMS，国内设备也可以直接使用。

package cn.harkerhand.kkwd.ui

import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.blur.*

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.unit.DpSize
import cn.harkerhand.kkwd.PairingMode
import android.Manifest
import android.os.SystemClock
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.harkerhand.kkwd.protocol.KkwdClient
import cn.harkerhand.kkwd.protocol.PairingBundles
import cn.harkerhand.kkwd.protocol.PairingCandidate
import cn.harkerhand.kkwd.protocol.Request
import cn.harkerhand.kkwd.protocol.Response
import cn.harkerhand.kkwd.protocol.ServerInfo
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Scan
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val ScanSuccessColor = Color(0xFF34C759)

@Composable
fun QrScannerScreen(
    mode: PairingMode,
    onClose: () -> Unit,
    onServerChosen: (PairingCandidate) -> Unit,
) {
    var phase by remember(mode) {
        mutableStateOf<PairingPhase>(if (mode == PairingMode.Text) PairingPhase.Text else PairingPhase.Scanning)
    }
    var scanError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scanError) {
        if (scanError != null) {
            delay(3_000)
            scanError = null
        }
    }

    BackHandler(onBack = onClose)

    when (val current = phase) {
        PairingPhase.Text -> TokenDialog(
            onClose = onClose,
            onScan = { phase = PairingPhase.Scanning },
            onParsed = { phase = PairingPhase.Choosing(it) },
        )
        PairingPhase.Scanning -> ScannerView(
            onClose = onClose,
            scanError = scanError,
            onDecoded = { raw ->
                val candidates = runCatching { PairingBundles.parseCandidates(raw) }
                    .getOrElse { error ->
                        scanError = error.message ?: "无法识别配对二维码"
                        null
                    }
                if (!candidates.isNullOrEmpty()) {
                    scanError = null
                    phase = PairingPhase.Choosing(candidates)
                }
            },
        )

        is PairingPhase.Choosing -> CandidateChooser(
            candidates = current.candidates,
            onClose = onClose,
            onRescan = {
                scanError = null
                phase = PairingPhase.Scanning
            },
            onChoose = onServerChosen,
        )
    }
}

private sealed interface PairingPhase {
    data object Text : PairingPhase
    data object Scanning : PairingPhase

    data class Choosing(val candidates: List<PairingCandidate>) : PairingPhase
}

@Composable
private fun TokenDialog(
    onClose: () -> Unit,
    onScan: () -> Unit,
    onParsed: (List<PairingCandidate>) -> Unit,
) {
    // 令牌只保留在当前弹窗，避免写入可恢复的界面状态。
    val input = remember { TextFieldState() }
    var invalid by remember(input.text) { mutableStateOf(false) }
    GlassDialog(
        show = true,
        backdrop = null,
        title = "添加服务器",
        onDismissRequest = onClose,
        largeScreen = false,
        outsideMargin = DpSize(12.dp, 0.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("在电脑上运行 kkwd pair，粘贴配对令牌或扫描二维码。",
                style = MiuixTheme.textStyles.body2)
            GlassTextField(
                state = input,
                inputTransformation = InputTransformation {
                    if (length > 32768) revertAllChanges()
                },
                label = "配对令牌",
                useLabelAsPlaceholder = true,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                outputTransformation = OutputTransformation {
                    if (length > 0) replace(0, length, "•".repeat(length))
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (invalid) Text("无法识别配对信息，请复制完整令牌。", color = MiuixTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassDialogButton(onClick = onScan, modifier = Modifier.weight(1f)) {
                    Text("扫码添加")
                }
                GlassDialogButton(
                    onClick = {
                        val candidates = runCatching { PairingBundles.parseCandidates(input.text.toString()) }.getOrNull()
                        if (candidates.isNullOrEmpty()) invalid = true else onParsed(candidates)
                    },
                    modifier = Modifier.weight(1f),
                    role = GlassDialogButtonRole.Primary,
                ) { Text("下一步") }
            }
        }
    }
}

@Composable
private fun ScannerView(
    onClose: () -> Unit,
    scanError: String?,
    onDecoded: (String) -> Unit,
) {
    val context = LocalContext.current
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        permissionDenied = !granted
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted && !permissionDenied) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
    }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val backdrop = rememberPageBackdrop()
    Scaffold(
        topBar = {
            GlassTopAppBar(
            expandable = false, progressiveBlur = true, backdrop = backdrop,
                title = "扫描配对二维码",
                navigationIcon = {
                    GlassIconButton(onClick = onClose) {
                        Icon(MiuixIcons.Symbol.Back.toImageVector(), contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                .padding(padding),
        ) {
            when {
                permissionGranted -> {
                    CameraPreview(
                        onDecoded = onDecoded,
                        onError = { cameraError = it },
                    )
                    ScannerOverlay(
                        scanError = scanError ?: cameraError,
                    )
                }

                else -> {
                    CameraPermissionContent(
                        denied = permissionDenied,
                        onRequest = {
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onOpenSettings = {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                            context.startActivity(intent)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraPermissionContent(
    denied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        KkwdCard {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = MiuixIcons.Symbol.Scan.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(44.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "需要相机权限",
                    style = MiuixTheme.textStyles.title3,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (denied) {
                        "相机权限已被拒绝。请重新授权，或到系统设置中开启相机权限。"
                    } else {
                        "扫描电脑终端上的二维码需要访问相机。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                GlassDialogButton(
                    onClick = onRequest,
                    modifier = Modifier.fillMaxWidth(),
                    role = GlassDialogButtonRole.Primary,
                ) {
                    Text("授予相机权限")
                }
                GlassDialogButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("打开系统设置") }
            }
        }
    }
}

@Composable
private fun CameraPreview(
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView 便于在预览上叠加 Compose 绘制。
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize(),
    )

    DisposableEffect(lifecycleOwner, previewView) {
        val executor = Executors.newSingleThreadExecutor()
        val disposed = AtomicBoolean(false)
        val analyzer = QrCodeAnalyzer { text ->
            mainExecutor.execute {
                if (!disposed.get()) onDecoded(text)
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var analysis: ImageAnalysis? = null

        val listener = Runnable {
            if (disposed.get()) return@Runnable
            try {
                val cameraProvider = future.get()
                if (disposed.get()) return@Runnable
                provider = cameraProvider

                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider(previewView.surfaceProvider)
                }
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                    .apply {
                        setAnalyzer(executor, analyzer)
                    }
                analysis = imageAnalysis

                val selector = if (cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageAnalysis,
                )
            } catch (error: Exception) {
                if (!disposed.get()) {
                    onError("无法启动相机：${error.message ?: error.javaClass.simpleName}")
                }
            }
        }

        future.addListener(listener, mainExecutor)

        onDispose {
            disposed.set(true)
            analyzer.stop()
            analysis?.clearAnalyzer()
            runCatching { provider?.unbindAll() }
            executor.shutdown()
        }
    }
}

/** 将 YUV 的 Y 平面交给 ZXing 解码。QR 检测对旋转不敏感。 */
private class QrCodeAnalyzer(
    private val onDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        // 终端二维码可能是白底黑块，也可能是反色显示。
        DecodeHintType.ALSO_INVERTED to true,
    )
    @Volatile
    private var running = true

    // 同一二维码会连续出现在很多帧里；限制回调频率，非法二维码也能继续重试。
    private var lastResultAt = 0L

    fun stop() {
        running = false
    }

    override fun analyze(image: ImageProxy) {
        try {
            if (!running) return
            val text = decode(image) ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastResultAt < 1_000L) return
            lastResultAt = now
            if (running) onDecoded(text)
        } finally {
            image.close()
        }
    }

    private fun decode(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val luminance = ByteArray(width * height)

        if (pixelStride == 1) {
            val row = ByteArray(rowStride)
            for (y in 0 until height) {
                val offset = y * rowStride
                if (offset >= buffer.limit()) break
                buffer.position(offset)
                val count = minOf(width, buffer.remaining())
                buffer.get(row, 0, count)
                System.arraycopy(row, 0, luminance, y * width, count)
            }
        } else {
            for (y in 0 until height) {
                val base = y * rowStride
                for (x in 0 until width) {
                    val index = base + x * pixelStride
                    if (index >= buffer.limit()) break
                    luminance[y * width + x] = buffer.get(index)
                }
            }
        }

        return try {
            val source = PlanarYUVLuminanceSource(
                luminance,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            reader.decode(bitmap, hints).text
        } catch (_: Exception) {
            null
        }
    }
}

@Composable
private fun ScannerOverlay(scanError: String?) {
    val transition = rememberInfiniteTransition(label = "scanLine")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "scanLineProgress",
    )
    val primary = MiuixTheme.colorScheme.primary

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val side = minOf(size.width, size.height) * 0.68f
            val left = (size.width - side) / 2f
            val top = (size.height - side) / 2f
            val scrim = Color.Black.copy(alpha = 0.55f)

            drawRect(scrim, size = Size(size.width, top))
            drawRect(
                color = scrim,
                topLeft = Offset(0f, top + side),
                size = Size(size.width, size.height - top - side),
            )
            drawRect(
                color = scrim,
                topLeft = Offset(0f, top),
                size = Size(left, side),
            )
            drawRect(
                color = scrim,
                topLeft = Offset(left + side, top),
                size = Size(size.width - left - side, side),
            )

            val stroke = 3.dp.toPx()
            val corner = side * 0.14f
            val corners = listOf(
                // 左上
                Offset(left, top) to Offset(left + corner, top),
                Offset(left, top) to Offset(left, top + corner),
                // 右上
                Offset(left + side, top) to Offset(left + side - corner, top),
                Offset(left + side, top) to Offset(left + side, top + corner),
                // 左下
                Offset(left, top + side) to Offset(left + corner, top + side),
                Offset(left, top + side) to Offset(left, top + side - corner),
                // 右下
                Offset(left + side, top + side) to Offset(left + side - corner, top + side),
                Offset(left + side, top + side) to Offset(left + side, top + side - corner),
            )
            corners.forEach { (start, end) ->
                drawLine(primary, start, end, strokeWidth = stroke)
            }

            val lineY = top + side * progress
            drawLine(
                color = primary.copy(alpha = 0.85f),
                start = Offset(left + 10.dp.toPx(), lineY),
                end = Offset(left + side - 10.dp.toPx(), lineY),
                strokeWidth = 2.dp.toPx(),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "将电脑终端上的二维码放入框内",
                style = MiuixTheme.textStyles.body1,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            if (scanError != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = scanError,
                    style = MiuixTheme.textStyles.footnote2,
                    color = Color(0xFFFFB4AB),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 地址测试与选择
// ---------------------------------------------------------------------------

private sealed interface ConnectionTest {
    data object Testing : ConnectionTest

    data class Success(val info: ServerInfo) : ConnectionTest

    data class Failure(val message: String) : ConnectionTest
}

private data class CandidateState(
    val candidate: PairingCandidate,
    val test: ConnectionTest = ConnectionTest.Testing,
)

private suspend fun testCandidate(candidate: PairingCandidate): ConnectionTest =
    withContext(Dispatchers.IO) {
        try {
            KkwdClient.connect(
                token = candidate.token,
                timeoutMs = 4_000,
                readTimeoutMs = 6_000,
            ).use { client ->
                when (val response = client.request(Request.ServerInfo)) {
                    is Response.ServerInfo -> ConnectionTest.Success(response.info)
                    is Response.Error -> ConnectionTest.Failure("服务端错误：${response.message}")
                    else -> ConnectionTest.Failure("服务端返回了意外的响应")
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            ConnectionTest.Failure(error.message ?: "连接失败")
        }
    }

@Composable
private fun CandidateChooser(
    candidates: List<PairingCandidate>,
    onClose: () -> Unit,
    onRescan: () -> Unit,
    onChoose: (PairingCandidate) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var states by remember(candidates) {
        mutableStateOf(candidates.map { CandidateState(it) })
    }
    var pendingFailed by remember { mutableStateOf<PairingCandidate?>(null) }

    fun update(index: Int, test: ConnectionTest) {
        states = states.toMutableList().also { list ->
            val current = list[index]
            list[index] = current.copy(test = test)
        }
    }

    fun launchTest(index: Int) {
        val candidate = states[index].candidate
        update(index, ConnectionTest.Testing)
        scope.launch {
            val result = testCandidate(candidate)
            update(index, result)
        }
    }

    LaunchedEffect(candidates) {
        states = candidates.map { CandidateState(it) }
        val semaphore = Semaphore(4)
        coroutineScope {
            candidates.mapIndexed { index, candidate ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val result = testCandidate(candidate)
                        withContext(Dispatchers.Main) {
                            update(index, result)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    val backdrop = rememberPageBackdrop()
    Scaffold(
        topBar = {
            GlassTopAppBar(
            expandable = false, progressiveBlur = true, backdrop = backdrop,
                title = "选择服务器地址",
                navigationIcon = {
                    GlassIconButton(onClick = onClose) {
                        Icon(MiuixIcons.Symbol.Back.toImageVector(), contentDescription = "关闭")
                    }
                },
                actions = {
                    GlassIconButton(onClick = onRescan) { Icon(MiuixIcons.Symbol.Scan.toImageVector(), "重新扫码") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 32.dp, start = padding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), end = padding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr)),
        ) {
            item {
                KkwdCard(modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        text = "发现 ${candidates.size} 个地址",
                        style = MiuixTheme.textStyles.title3,
                    )
                }
            }

            itemsIndexed(states, key = { _, state -> "${state.candidate.host}:${state.candidate.port}" }) { index, state ->
                CandidateCard(
                    state = state,
                    onClick = when (val test = state.test) {
                        ConnectionTest.Testing -> null
                        is ConnectionTest.Success -> ({ onChoose(state.candidate) })
                        is ConnectionTest.Failure -> ({ pendingFailed = state.candidate })
                    },
                    onRetry = { launchTest(index) },
                )
            }

            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    GlassDialogButton(
                        onClick = onRescan,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Refresh.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("扫描其他二维码")
                    }
                }
            }
        }
    }

    val failed = pendingFailed
    ConfirmDialog(
        backdrop = backdrop,
        show = failed != null,
        title = "该地址测试失败",
        summary = "“${failed?.label.orEmpty()}” 刚才无法连接。仍要保存并尝试使用吗？之后可以在设置中修改地址。",
        confirmText = "仍然使用",
        onConfirm = { failed?.let(onChoose) },
        onDismiss = { pendingFailed = null },
    )
}

@Composable
private fun CandidateCard(
    state: CandidateState,
    onClick: (() -> Unit)?,
    onRetry: () -> Unit,
) {
    val candidate = state.candidate
    val (statusText, statusColor) = when (state.test) {
        ConnectionTest.Testing -> "测试中" to MiuixTheme.colorScheme.onSurfaceVariantSummary
        is ConnectionTest.Success -> "可连接" to ScanSuccessColor
        is ConnectionTest.Failure -> "无法连接" to MiuixTheme.colorScheme.error
    }

    val detail = when (val test = state.test) {
        ConnectionTest.Testing -> "正在进行 Noise 握手…"
        is ConnectionTest.Success -> listOfNotNull(
            test.info.hostname,
            test.info.osName,
            test.info.osVersion,
        ).joinToString(" · ").ifBlank { "连接成功" }
        is ConnectionTest.Failure -> test.message
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        insideMargin = PaddingValues(16.dp),
        onClick = onClick,
        pressFeedbackType = top.yukonga.miuix.kmp.utils.PressFeedbackType.Sink,
        showIndication = onClick != null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = candidate.name?.takeIf { it.isNotBlank() } ?: "${candidate.host}:${candidate.port}",
                    style = MiuixTheme.textStyles.headline1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${candidate.host}:${candidate.port}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.test == ConnectionTest.Testing) {
                    CircularProgressIndicator(size = 16.dp, strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = statusText,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = statusColor,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = detail.orEmpty(),
            style = MiuixTheme.textStyles.footnote2,
            color = if (state.test is ConnectionTest.Failure) {
                MiuixTheme.colorScheme.error
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )

        if (state.test is ConnectionTest.Failure) {
            GlassDialogButton(
                onClick = onRetry,
                role = GlassDialogButtonRole.Primary,
            ) { Text("重试") }
        }
    }
}
