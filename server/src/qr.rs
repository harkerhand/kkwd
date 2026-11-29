//! 在终端打印配对二维码。
//!
//! 使用 ANSI 背景色 + 半块字符 `▀`，每行承载两行模块：
//! 上半部分由前景色绘制，下半部分由背景色绘制。
//! 这样无论终端主题是深色还是浅色，都能得到黑模块 / 白底的二维码。

use anyhow::{Context, Result};
use qrcode::{Color, EcLevel, QrCode};

/// 二维码四周的静默区宽度（模块数）。标准建议 4 个模块。
const QUIET_ZONE: usize = 4;

/// 生成配对二维码并输出到标准输出。
pub fn print_qr(token: &str) -> Result<()> {
    for line in render_ansi(token)? {
        println!("{line}");
    }
    Ok(())
}

/// 生成 ANSI 终端二维码文本。单独暴露出来便于测试。
pub fn render_ansi(token: &str) -> Result<Vec<String>> {
    let code = QrCode::with_error_correction_level(token.as_bytes(), EcLevel::M)
        .context("无法生成二维码")?;
    let width = code.width();
    let colors = code.to_colors();
    let total = width + QUIET_ZONE * 2;

    let dark_at = |x: usize, y: usize| -> bool {
        if x < QUIET_ZONE || y < QUIET_ZONE {
            return false;
        }
        let cx = x - QUIET_ZONE;
        let cy = y - QUIET_ZONE;
        cx < width && cy < width && colors[cy * width + cx] == Color::Dark
    };

    let mut lines = Vec::with_capacity(total.div_ceil(2));
    let mut y = 0;
    while y < total {
        let mut line = String::new();
        let mut current: Option<(u8, u8)> = None;
        for x in 0..total {
            let top_dark = dark_at(x, y);
            let bottom_dark = y + 1 < total && dark_at(x, y + 1);

            // 30 = 黑色前景，37 = 白色前景；40 = 黑色背景，47 = 白色背景。
            let fg = if top_dark { 30 } else { 37 };
            let bg = if bottom_dark { 40 } else { 47 };

            if current != Some((fg, bg)) {
                line.push_str(&format!("\x1b[{fg};{bg}m"));
                current = Some((fg, bg));
            }
            line.push('▀');
        }
        line.push_str("\x1b[0m");
        lines.push(line);
        y += 2;
    }

    Ok(lines)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn strip_ansi(line: &str) -> String {
        let mut result = String::new();
        let mut in_escape = false;
        for ch in line.chars() {
            if in_escape {
                if ch == 'm' {
                    in_escape = false;
                }
            } else if ch == '\x1b' {
                in_escape = true;
            } else {
                result.push(ch);
            }
        }
        result
    }

    #[test]
    fn renders_square_qr_with_quiet_zone() {
        let token = "kkwd1_AQsxOTIuMTY4LjEuNZRNAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQ";
        let lines = render_ansi(token).unwrap();
        assert!(!lines.is_empty());

        let widths: Vec<usize> = lines
            .iter()
            .map(|line| strip_ansi(line).chars().count())
            .collect();
        assert!(widths.iter().all(|width| *width == widths[0]));
        assert!(widths[0] > QUIET_ZONE * 2);
        assert!(lines[0].starts_with("\x1b["));
    }

    #[test]
    fn qr_matrix_has_enough_modules_for_token() {
        let token = "kkwd1_AQsxOTIuMTY4LjEuNZRNAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQ";
        let code = QrCode::with_error_correction_level(token.as_bytes(), EcLevel::M).unwrap();
        // 21 是版本 1 的最小尺寸；实际令牌会产生更大的版本。
        assert!(code.width() > 21);
        assert_eq!(code.to_colors().len(), code.width() * code.width());
    }

    /// 把 ANSI 半块字符还原成模块矩阵，并用真正的二维码解码器读回来。
    #[test]
    fn ansi_qr_is_actually_decodable() {
        fn ansi_to_matrix(lines: &[String]) -> (usize, Vec<bool>) {
            let mut rows: Vec<Vec<bool>> = Vec::new();
            let mut width = 0;

            for line in lines {
                let chars: Vec<char> = line.chars().collect();
                let mut top = Vec::new();
                let mut bottom = Vec::new();
                let mut fg = 37u8;
                let mut bg = 47u8;
                let mut index = 0;

                while index < chars.len() {
                    if chars[index] == '\x1b' {
                        let mut end = index + 1;
                        while end < chars.len() && chars[end] != 'm' {
                            end += 1;
                        }
                        let sequence: String = chars[index + 2..end].iter().collect();
                        let mut parts = sequence.split(';');
                        if let (Some(f), Some(b)) = (parts.next(), parts.next()) {
                            fg = f.parse().unwrap_or(fg);
                            bg = b.parse().unwrap_or(bg);
                        }
                        index = end + 1;
                    } else if chars[index] == '▀' {
                        top.push(fg == 30);
                        bottom.push(bg == 40);
                        index += 1;
                    } else {
                        index += 1;
                    }
                }

                width = top.len();
                assert_eq!(bottom.len(), width);
                rows.push(top);
                rows.push(bottom);
            }

            // 二维码总宽高为奇数，最后一行半块字符的下半部分是补的浅色。
            rows.truncate(width);
            let mut matrix = Vec::with_capacity(width * width);
            for row in &rows {
                assert_eq!(row.len(), width);
                matrix.extend_from_slice(row);
            }
            (width, matrix)
        }

        // 用真实配对包的编码结果作为内容。
        let bundle = qrcode_fixture_bundle();
        let token = bundle.encode().unwrap();
        let lines = render_ansi(&token).unwrap();
        let (width, matrix) = ansi_to_matrix(&lines);

        let mut image = rqrr::PreparedImage::prepare_from_greyscale(width, width, |x, y| {
            if matrix[y * width + x] { 0 } else { 255 }
        });
        let grids = image.detect_grids();
        assert_eq!(grids.len(), 1, "应该检测到一个二维码");
        let (_, decoded) = grids[0].decode().expect("二维码应能解码");
        assert_eq!(decoded, token);
    }

    fn qrcode_fixture_bundle() -> kkwd_shared::PairingBundle {
        let (_, public) = kkwd_shared::transport::generate_keypair().unwrap();
        let info = kkwd_shared::PairingInfo {
            version: kkwd_shared::PROTOCOL_VERSION,
            host: "192.168.1.5".to_owned(),
            port: 9876,
            server_public_key: public.try_into().unwrap(),
            psk: kkwd_shared::transport::random_psk(),
        };
        kkwd_shared::PairingBundle::new(
            &info,
            vec![
                kkwd_shared::PairingHost {
                    name: Some("以太网".to_owned()),
                    host: "192.168.1.5".to_owned(),
                },
                kkwd_shared::PairingHost {
                    name: Some("Wi-Fi".to_owned()),
                    host: "10.0.0.2".to_owned(),
                },
            ],
        )
    }
}
