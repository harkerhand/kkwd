//! 仅供终端展示，日志和重定向输出保留普通路径。
use std::{fmt::Write, io::IsTerminal, path::Path};

pub fn file_link(path: &Path) -> String {
    let label = path.display().to_string();
    if !std::io::stdout().is_terminal() {
        return label;
    }
    let Ok(absolute) = std::path::absolute(path) else {
        return label;
    };
    let Some(raw) = absolute.to_str() else {
        return label;
    };
    let uri = file_uri(raw);
    let label: String = label.chars().filter(|c| !c.is_control()).collect();
    format!("\x1b]8;;{uri}\x1b\\{label}\x1b]8;;\x1b\\")
}

pub fn file_uri(raw: &str) -> String {
    let path = raw.replace('\\', "/");
    let path = path.strip_prefix("//?/").unwrap_or(&path);
    let (mut uri, rest) = if let Some(unc) = path
        .strip_prefix("UNC/")
        .or_else(|| path.strip_prefix("//"))
    {
        (String::from("file://"), unc)
    } else {
        (String::from("file:///"), path.trim_start_matches('/'))
    };
    for b in rest.bytes() {
        if b.is_ascii_alphanumeric() || b"-._~/:".contains(&b) {
            uri.push(char::from(b));
        } else {
            write!(uri, "%{b:02X}").unwrap();
        }
    }
    uri
}

#[test]
fn windows_file_uris() {
    assert_eq!(
        file_uri(r"C:\用户\a b#1%"),
        "file:///C:/%E7%94%A8%E6%88%B7/a%20b%231%25"
    );
    assert_eq!(file_uri(r"\\?\C:\kkwd.log"), "file:///C:/kkwd.log");
    assert_eq!(file_uri(r"\\server\share\a"), "file://server/share/a");
    assert_eq!(file_uri(r"\\?\UNC\server\share\a"), "file://server/share/a");
}
