# JNI 方法由 Rust 侧按名字查找，不能被 R8 重命名。
-keep class cn.harkerhand.kkwd.protocol.NativeKkwdClient { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
