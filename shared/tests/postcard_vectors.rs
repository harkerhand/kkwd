//! 协议固定向量：与 Android 端 `PostcardTest` 使用同一组字节。

use kkwd_shared::{ProcessQuery, Request, SortKey, SortOrder};

fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

#[test]
fn process_query_with_favorites_matches_android_vector() {
    let request = Request::Processes(ProcessQuery {
        q: Some("测试 test".to_owned()),
        sort: SortKey::Cpu,
        order: SortOrder::Desc,
        limit: 50,
        offset: 100,
        favorites: vec!["chrome.exe".to_owned()],
    });

    let bytes = postcard::to_allocvec(&request).expect("postcard 序列化失败");
    assert_eq!(
        to_hex(&bytes),
        "02010be6b58be8af95207465737402013264010a6368726f6d652e657865"
    );
}
