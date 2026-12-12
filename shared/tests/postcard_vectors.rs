use kkwd_shared::{ProcessId, Request};
#[test]
fn matches_android_vectors() {
    assert_eq!(postcard::to_allocvec(&Request::Processes).unwrap(), [2]);
    let target = ProcessId {
        pid: 4321,
        creation_time: 300,
    };
    assert_eq!(
        postcard::to_allocvec(&Request::Stop(target)).unwrap(),
        [3, 0xe1, 0x21, 0xac, 2]
    );
}
