# kkwd

![Platform](https://img.shields.io/badge/platform-Windows%20%7C%20Android-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)
![Rust](https://img.shields.io/badge/Rust-1.85%2B-orange?logo=rust)
![UI](https://img.shields.io/badge/UI-Miuix-ff6900)

**在 Android 手机上查看 Windows 电脑的实时负载，管理正在运行的程序。**

游戏全屏时，拿起手机就能看 CPU、显卡和网络曲线。遇到程序卡死，也可以直接在手机上找到它并结束进程。手机和电脑通过局域网直连，无需账号或云服务。

| 进程 | 性能 | 网络 | 设置 |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/process.jpg" alt="应用与进程列表" width="200"> | <img src="docs/screenshots/performance.jpg" alt="CPU 与 GPU 实时曲线" width="200"> | <img src="docs/screenshots/network.jpg" alt="各网卡的上传和下载速度" width="200"> | <img src="docs/screenshots/settings.jpg" alt="连接状态和电脑配置" width="200"> |

## 主要功能

- **进程管理** · 按应用聚合进程，展开后可查看单个 PID 的资源占用、路径和启动时间，支持请求退出或强制结束。
- **智能排序** · 收藏置顶，优先显示活跃应用和持续高负载的进程。默认隐藏系统进程，可在筛选菜单中切换。
- **搜索** · 按应用名、文件名、路径或用户查找。服务主机合并为一行，搜索服务名可直接定位到对应进程。
- **性能监控** · 切换 CPU 总体与分核曲线，查看内存、GPU、显存和各网卡的实时收发速度。
- **多台电脑** · 支持扫码或粘贴令牌配对，在服务器列表中切换电脑、修改地址和移除配对。

## 快速开始

准备一台 Windows 电脑和一部运行 Android 8.0 或更高版本的 ARM64 手机。两端请使用同一版本，并连接到同一可信局域网。

1. 在 Windows 上打开 PowerShell，进入项目根目录，用 Rust 构建并启动服务。

   ```powershell
   cargo build --release -p kkwd
   .\target\release\kkwd.exe start
   .\target\release\kkwd.exe pair
   ```

2. [构建并安装 Android 客户端](android/README.md)。首次打开时，扫描电脑终端里的二维码，或选择「输入配对令牌」并粘贴以 `kkwd_` 开头的令牌。
3. 选择测试通过的地址。添加其他电脑时，进入「设置 → 服务器列表」，点击右上角的「＋」。

> [!IMPORTANT]
> 二维码和令牌包含控制电脑所需的凭据，请勿公开分享。仅在可信网络中允许服务通过防火墙，不要将端口暴露到公网。

### 局域网测速（可选）

在电脑的 `%USERPROFILE%\kkwd\config.toml` 中填写 [iperf3](https://software.es.net/iperf/invoking.html) 的实际路径，保存后重启 kkwd。已有 `[iperf3]` 段时直接修改，路径留空则关闭测速。

```toml
[iperf3]
path = 'C:\Tools\iperf3\iperf3.exe'
port = 5201
```

手机系统需要提供允许应用执行的 iperf3。打开「性能」，点击网卡右上角的测速按钮，分别测量手机下载和上传速度，每项 5 秒。测速仅反映手机与该网卡之间的吞吐量。

电脑只在测速时临时监听所选网卡。测速数据通过独立的 iperf3 连接传输，请仅在可信局域网内使用，并允许手机访问所配置的 TCP 端口。

### 可选硬件监控

基础监控无需额外驱动。在兼容的 Windows x64 电脑上，安装 [PawnIO](https://pawnio.eu/) 并重启 kkwd 可读取 CPU 温度和功耗。NVIDIA 显卡的温度、功耗和频率通过驱动提供的 NVML 获取。实际显示项目取决于硬件与权限。

### 服务管理

在 `kkwd.exe` 所在目录运行 `.\kkwd.exe status` 查看状态，运行 `.\kkwd.exe stop` 停止服务。配置和日志位于 `%USERPROFILE%\kkwd\`。每次启动服务都会清空上次运行的日志，时间按电脑本地时区显示。

## 关键技术

Windows 服务使用 Rust，按需采集数据。Android 客户端基于 Kotlin、Jetpack Compose 和 [Miuix](https://github.com/compose-miuix-ui/miuix)，在手机上完成搜索、聚合和排序。两端复用 [Rust 通信核心](shared/)，通过 Noise 加密并验证连接。
