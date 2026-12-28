# GPUI D3D11 着色器

这 16 个 DXBC 文件来自 Zed Industries 的 [gpui_renderer_d3d11 0.3.0](https://crates.io/crates/gpui_renderer_d3d11/0.3.0)，许可见 [LICENSE-APACHE](LICENSE-APACHE)。使用 Windows D3DCompiler_47 的 D3DCompileFromFile 编译原始 `src/shaders.hlsl`，编译标志为 0。源文件 SHA-256 为 `2ad091dc17a94084f160656f1bedd7fb76dbe0691e6a2908bd952cd94695b8e2`。

Cargo 通过根目录的 `.cargo/config.toml` 设置 `GPUI_SHADERS_DIR`。显式设置的同名环境变量优先。日常修改界面无需重新编译着色器。

## 更新渲染器

1. 对照新版渲染器的 `src/shaders.hlsl`、`build.rs` 和渲染接口。若有变化，使用带 Windows SDK 的环境，临时移除 Cargo 配置中的 `GPUI_SHADERS_DIR` 并清除同名环境变量。
2. 运行 `cargo build --release -p kkwd-setup`，从对应渲染器的 `OUT_DIR` 复制生成的全部 `.cso` 文件到新版本目录。当前版本每个模块有两个入口，分别为 `*_vertex`（vs_4_1）和 `*_fragment`（ps_4_1）。
3. 更新目录中的许可和来源信息、Cargo 配置中的目录，以及 `setup/build.rs` 中的目录和渲染器包校验值（取自 Cargo.lock）。重新构建并验证窗口渲染。
