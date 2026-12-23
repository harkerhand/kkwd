// kkwd Android 客户端（Miuix 风格）。
// Release 构建开启 R8 与资源裁剪，避免把未使用的 Miuix 组件打进安装包。

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---------------------------------------------------------------------------
// Rust 协议核心：复用仓库根目录的 shared/，通过 cargo-ndk 交叉编译成 .so。
// NDK 版本固定为 AGP 9.5 的默认版本，路径从 local.properties / 环境变量读取。
// ---------------------------------------------------------------------------

val repoRoot: File = rootProject.projectDir.parentFile
val rustManifest: File = repoRoot.resolve("android/rust/Cargo.toml")
val rustJniLibsDir: File = layout.buildDirectory.dir("rustJniLibs").get().asFile
// 只打包 64 位 ABI：真机 arm64-v8a，模拟器 x86_64。
val supportedAbis = listOf("arm64-v8a", "x86_64")
val pinnedNdkVersion = "28.2.13676358"

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val androidSdkDir: String? = localProperties.getProperty("sdk.dir")
    ?: System.getenv("ANDROID_HOME")
    ?: System.getenv("ANDROID_SDK_ROOT")
val androidNdkHome: File? = androidSdkDir
    ?.takeIf { it.isNotBlank() }
    ?.let { File(it, "ndk/$pinnedNdkVersion") }

// Release 签名凭据只从 local.properties / 环境变量读取，不写入仓库。
val keystorePath: String? = localProperties.getProperty("KEYSTORE_PATH")
    ?: System.getenv("KEYSTORE_PATH")
val keystorePassword: String? = localProperties.getProperty("KEYSTORE_PASSWORD")
    ?: System.getenv("KEYSTORE_PASSWORD")
val releaseKeyAlias: String? = localProperties.getProperty("KEY_ALIAS")
    ?: System.getenv("KEY_ALIAS")
val releaseKeyPassword: String? = localProperties.getProperty("KEY_PASSWORD")
    ?: System.getenv("KEY_PASSWORD")
val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()


val cargoNdkBuild = tasks.register<Exec>("cargoNdkBuild") {
    group = "build"
    description = "用 cargo-ndk 构建 Android 版 kkwd Rust 协议核心"
    workingDir = repoRoot
    if (androidNdkHome != null) {
        environment("ANDROID_NDK_HOME", androidNdkHome.absolutePath)
        environment("ANDROID_NDK", androidNdkHome.absolutePath)
        if (androidSdkDir != null) environment("ANDROID_HOME", androidSdkDir)
    }
    val command = mutableListOf("cargo", "ndk")
    supportedAbis.forEach { abi ->
        command += listOf("-t", abi)
    }
    command += listOf(
        "-o",
        rustJniLibsDir.absolutePath,
        "build",
        "--release",
        "--manifest-path",
        rustManifest.absolutePath,
    )
    commandLine(command)
    inputs.dir(repoRoot.resolve("shared/src"))
    inputs.dir(repoRoot.resolve("android/rust/src"))
    inputs.file(repoRoot.resolve("shared/Cargo.toml"))
    inputs.file(rustManifest)
    inputs.file(repoRoot.resolve("Cargo.toml"))
    inputs.file(repoRoot.resolve("Cargo.lock"))
    inputs.property("abis", supportedAbis)
    inputs.property("ndkVersion", pinnedNdkVersion)
    outputs.dir(rustJniLibsDir)
    doFirst {
        check(cargoNdkAvailable()) {
            "未找到 cargo-ndk，请先运行：cargo install cargo-ndk --locked"
        }
        check(androidNdkHome?.isDirectory == true) {
            "未找到 Android NDK $pinnedNdkVersion。请在 local.properties 中配置 sdk.dir，或安装 NDK。"
        }
    }
}

fun cargoNdkAvailable(): Boolean = runCatching {
    ProcessBuilder("cargo", "ndk", "--version")
        .redirectErrorStream(true)
        .start()
        .waitFor() == 0
}.getOrDefault(false)

android {
    sourceSets["main"].jniLibs.srcDir(rustJniLibsDir)

    namespace = "cn.harkerhand.kkwd"
    // 依赖（Compose 1.12 / AndroidX）要求 compileSdk 37；使用 AGP 9 的新 DSL。
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = pinnedNdkVersion

    defaultConfig {
        applicationId = "cn.harkerhand.kkwd"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "0.3.10"

        ndk {
            abiFilters += supportedAbis
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

// 所有打包任务都依赖 Rust 动态库，确保 APK 里包含 libkkwd_core.so。
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(cargoNdkBuild)
}

dependencies {
    implementation(project(":protocol"))
    testImplementation(libs.junit)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    // 扫码配对：CameraX 预览 + ZXing 解码，不依赖 Google Play 服务。
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    implementation(libs.miuix.ui)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.glass)
    implementation(libs.miuix.icons)
}
