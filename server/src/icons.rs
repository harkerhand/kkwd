//! 仅从本连接最近收到的进程列表解析路径，不接受客户端提供的文件名。
use kkwd_shared::{ProcessId, ProcessInfo, Response};

pub fn response(latest: &[ProcessInfo], ids: Vec<ProcessId>) -> Response {
    if ids.len() > 8 {
        return Response::Error("每批最多请求 8 个图标".into());
    }
    let icons = ids
        .into_iter()
        .map(|id| {
            latest
                .iter()
                .find(|p| {
                    id.creation_time != 0 && p.pid == id.pid && p.creation_time == id.creation_time
                })
                .and_then(|p| p.exe.as_deref())
                .and_then(extract)
                .unwrap_or_default()
        })
        .collect();
    Response::Icons(icons)
}

#[cfg(not(windows))]
fn extract(_: &str) -> Option<Vec<u8>> {
    None
}

#[cfg(windows)]
fn extract(path: &str) -> Option<Vec<u8>> {
    use windows::{
        Win32::{
            Graphics::Gdi::*,
            UI::WindowsAndMessaging::{DI_NORMAL, DrawIconEx, HICON, PrivateExtractIconsW},
        },
        core::Owned,
    };

    const SIZE: i32 = 64;
    const LEN: usize = (SIZE * SIZE * 4) as usize;
    let path = path.strip_prefix(r"\\?\").unwrap_or(path);
    // 不访问 UNC 或设备路径。
    if !matches!(path.as_bytes(), [drive, b':', b'\\', ..] if drive.is_ascii_alphabetic()) {
        return None;
    }
    let mut name = [0u16; 260];
    for (i, unit) in path.encode_utf16().enumerate() {
        if i >= name.len() - 1 || unit == 0 {
            return None;
        }
        name[i] = unit;
    }
    let rgba = unsafe {
        let mut handles = [HICON::default()];
        if PrivateExtractIconsW(&name, 0, SIZE, SIZE, Some(&mut handles), None, 0) != 1
            || handles[0].is_invalid()
        {
            return None;
        }
        let icon = Owned::new(handles[0]);
        let info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: SIZE,
                biHeight: -SIZE,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB.0,
                ..Default::default()
            },
            ..Default::default()
        };
        let mut bits = std::ptr::null_mut();
        let bitmap =
            Owned::new(CreateDIBSection(None, &info, DIB_RGB_COLORS, &mut bits, None, 0).ok()?);
        let dc = CreateCompatibleDC(None);
        if dc.is_invalid() {
            return None;
        }
        let previous = SelectObject(dc, (*bitmap).into());
        if previous.is_invalid() {
            let _ = DeleteDC(dc);
            return None;
        }
        // 在黑白底各绘制一次，兼容带 alpha 通道和只有 AND 掩码的旧图标。
        let render = |background| -> Option<Vec<u8>> {
            std::ptr::write_bytes(bits.cast::<u8>(), background, LEN);
            DrawIconEx(dc, 0, 0, *icon, SIZE, SIZE, 0, None, DI_NORMAL).ok()?;
            GdiFlush().ok().ok()?;
            Some(std::slice::from_raw_parts(bits.cast::<u8>(), LEN).to_vec())
        };
        let black = render(0);
        let white = render(255);
        let _ = SelectObject(dc, previous);
        let _ = DeleteDC(dc);
        let mut pixels = black?;
        for (b, w) in pixels.chunks_exact_mut(4).zip(white?.chunks_exact(4)) {
            let alpha = 255 - w[1].saturating_sub(b[1]);
            b[3] = alpha;
            if alpha != 0 {
                for channel in &mut b[..3] {
                    *channel = (u16::from(*channel) * 255 / u16::from(alpha)).min(255) as u8;
                }
            }
            b.swap(0, 2);
        }
        pixels
    };
    let mut data = Vec::new();
    let mut encoder = png::Encoder::new(&mut data, SIZE as u32, SIZE as u32);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    encoder.set_compression(png::Compression::Fast);
    encoder.write_header().ok()?.write_image_data(&rgba).ok()?;
    Some(data)
}
