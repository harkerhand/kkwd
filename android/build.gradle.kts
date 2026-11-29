// kkwd Android 客户端根构建脚本。
// 依赖版本统一放在 gradle/libs.versions.toml。
//
// 使用 AGP 9 的内置 Kotlin：不再应用 org.jetbrains.kotlin.android。
// 顶层已声明 Kotlin JVM / Compose 插件 2.4.21，Gradle 会自动把内置 KGP 对齐到 2.4.21。

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}
