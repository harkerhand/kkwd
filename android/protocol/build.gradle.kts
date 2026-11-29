// 纯 Kotlin/JVM 协议模块：postcard 编解码 + Rust 动态库的 JNI 包装。
// 不依赖 Android API，可以在普通 JVM 上直接跑与 Rust 服务端的互通测试。

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// 本机只装了 JDK 21，直接用它编译，但产物仍以 Java 17 为目标。
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}

// 仓库根目录（android/ 的上一级）。
val repoRoot: File = rootProject.projectDir.parentFile
val cargoTargetRoot: File = repoRoot.resolve("target")
val cargoDebugDir: File = cargoTargetRoot.resolve("debug")
val hostOs = System.getProperty("os.name").lowercase()
val isWindows = hostOs.contains("win")
val isMac = hostOs.contains("mac")
val hostLibraryName: String = when {
    isWindows -> "kkwd_core.dll"
    isMac -> "libkkwd_core.dylib"
    else -> "libkkwd_core.so"
}
val hostNativeLibrary: File = cargoDebugDir.resolve(hostLibraryName)
val interopServerName = if (isWindows) "interop_server.exe" else "interop_server"
val interopServerBinary: File = cargoDebugDir.resolve(interopServerName)

// 为 JVM 测试构建本机版本的 Rust 协议核心和测试用服务端。
val cargoHostBuild = tasks.register<Exec>("cargoHostBuild") {
    group = "build"
    description = "构建 JVM 测试使用的本机 kkwd Rust 协议核心"
    workingDir = repoRoot
    commandLine(
        "cargo",
        "build",
        "--manifest-path",
        "android/rust/Cargo.toml",
        "--features",
        "interop-server",
        "--lib",
        "--bin",
        "interop_server",
        "--target-dir",
        cargoTargetRoot.absolutePath,
    )
    inputs.dir(repoRoot.resolve("shared/src"))
    inputs.dir(repoRoot.resolve("android/rust/src"))
    inputs.file(repoRoot.resolve("shared/Cargo.toml"))
    inputs.file(repoRoot.resolve("android/rust/Cargo.toml"))
    inputs.file(repoRoot.resolve("Cargo.toml"))
    inputs.file(repoRoot.resolve("Cargo.lock"))
    outputs.files(hostNativeLibrary, interopServerBinary)
}

tasks.test {
    dependsOn(cargoHostBuild)
    useJUnit()
    systemProperty("kkwd.nativeLib", hostNativeLibrary.absolutePath)
    systemProperty("kkwd.interopServer", interopServerBinary.absolutePath)
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}
