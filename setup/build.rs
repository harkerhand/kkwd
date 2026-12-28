#[path = "../windows/icon.rs"]
mod icon;

fn main() {
    icon::embed_icon();
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    check_shaders();
    println!("cargo:rerun-if-env-changed=KKWD_SERVICE_EXE");
    let exe = std::env::var_os("KKWD_SERVICE_EXE")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(build_service);
    assert!(
        exe.is_file(),
        "Missing service executable: {}",
        exe.display()
    );
    let exe = std::path::absolute(exe).expect("resolve service path");
    println!("cargo:rerun-if-changed={}", exe.display());
    println!("cargo:rustc-env=KKWD_SERVICE_EXE={}", exe.display());
}

fn build_service() -> std::path::PathBuf {
    use std::{env, path::PathBuf, process::Command};

    for input in [
        "../server",
        "../core",
        "../shared",
        "../windows",
        "../Cargo.toml",
        "../Cargo.lock",
        "../.cargo/config.toml",
    ] {
        println!("cargo:rerun-if-changed={input}");
    }

    // The outer Cargo holds its target directory lock. Only build the independent
    // service package here, in a private directory, never the whole workspace.
    let dir = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("service");
    let target = env::var("TARGET").unwrap();
    let status = Command::new(env::var_os("CARGO").unwrap())
        .args([
            "build",
            "--locked",
            "--release",
            "-p",
            "kkwd",
            "--bin",
            "kkwd",
            "--target",
        ])
        .arg(&target)
        .arg("--target-dir")
        .arg(&dir)
        .env_remove("CARGO_BUILD_BUILD_DIR")
        .status()
        .expect("launch Cargo for the embedded service");
    assert!(status.success(), "failed to build the embedded service");
    dir.join(target).join("release/kkwd.exe")
}

fn check_shaders() {
    println!("cargo:rerun-if-env-changed=GPUI_SHADERS_DIR");
    let Some(dir) = std::env::var_os("GPUI_SHADERS_DIR") else {
        return;
    };
    if !std::path::Path::new(&dir).ends_with("setup/shaders/gpui-0.3.0") {
        return; // Explicitly supplied shaders are managed by the caller.
    }
    println!("cargo:rerun-if-changed=../Cargo.lock");
    let lock = std::fs::read_to_string("../Cargo.lock").expect("read workspace Cargo.lock");
    let mut renderers = lock.split("[[package]]").filter(|entry| {
        entry
            .lines()
            .any(|line| line == r#"name = "gpui_renderer_d3d11""#)
    });
    assert!(
        renderers.next().is_some_and(|entry| entry
            .contains("45d177a9bb51b2ce8ec40209b89bee463d9571e4cb6844546ee8455512e07447"))
            && renderers.next().is_none(),
        "GPUI D3D11 renderer changed. Refresh the bundled shaders before building (see setup/shaders/gpui-0.3.0/README.md)."
    );
}
