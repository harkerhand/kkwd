use std::net::{TcpListener, TcpStream};
use std::thread;

use kkwd_shared::transport::{EncryptedConnection, generate_keypair, random_psk};
use kkwd_shared::{
    PROTOCOL_VERSION, PairingBundle, PairingHost, PairingInfo, Request, Response,
};

#[test]
fn pairing_token_roundtrip() {
    let (_, public) = generate_keypair().unwrap();
    let info = PairingInfo {
        version: PROTOCOL_VERSION,
        host: "192.168.1.5".to_owned(),
        port: 9876,
        server_public_key: public.try_into().unwrap(),
        psk: random_psk(),
    };
    let token = info.encode().unwrap();
    let decoded = PairingInfo::decode(&token).unwrap();
    assert_eq!(decoded.host, info.host);
    assert_eq!(decoded.port, info.port);
    assert_eq!(decoded.server_public_key, info.server_public_key);
    assert_eq!(decoded.psk, info.psk);

    assert!(PairingInfo::decode("not-a-token").is_err());
}

#[test]
fn pairing_bundle_roundtrip_and_addresses() {
    let (_, public) = generate_keypair().unwrap();
    let psk = random_psk();
    let info = PairingInfo {
        version: PROTOCOL_VERSION,
        host: "192.168.1.5".to_owned(),
        port: 9876,
        server_public_key: public.try_into().unwrap(),
        psk,
    };
    let bundle = PairingBundle::new(
        &info,
        vec![
            PairingHost {
                name: Some("以太网".to_owned()),
                host: "192.168.1.5".to_owned(),
            },
            PairingHost {
                name: Some("Wi-Fi".to_owned()),
                host: "10.0.0.2".to_owned(),
            },
        ],
    );

    let token = bundle.encode().unwrap();
    assert!(token.starts_with("kkwdb1_"));
    let decoded = PairingBundle::decode(&token).unwrap();
    assert_eq!(decoded.hosts.len(), 2);
    assert_eq!(decoded.port, 9876);
    assert_eq!(decoded.psk, psk);

    let second = decoded.pairing_info("10.0.0.2");
    assert_eq!(second.host, "10.0.0.2");
    assert_eq!(second.port, 9876);
    assert_eq!(second.server_public_key, info.server_public_key);
    assert_eq!(second.psk, psk);
    // 单地址配对信息仍能编码成旧的 kkwd1_ 令牌。
    assert!(second.encode().unwrap().starts_with("kkwd1_"));
}

#[test]
fn pairing_bundle_rejects_invalid_payloads() {
    assert!(PairingBundle::decode("not-a-bundle").is_err());

    let (_, public) = generate_keypair().unwrap();
    let info = PairingInfo {
        version: PROTOCOL_VERSION,
        host: "127.0.0.1".to_owned(),
        port: 9876,
        server_public_key: public.try_into().unwrap(),
        psk: random_psk(),
    };
    let empty = PairingBundle::new(&info, Vec::new());
    assert!(empty.encode().is_ok());
    assert!(PairingBundle::decode(&empty.encode().unwrap()).is_err());
}

#[test]
fn encrypted_roundtrip_and_chunking() {
    let (server_sk, server_pk) = generate_keypair().unwrap();
    let psk = random_psk();
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();

    let server = thread::spawn(move || {
        let (stream, _) = listener.accept().unwrap();
        let mut conn = EncryptedConnection::accept(stream, &server_sk, &psk).unwrap();

        let request: Request = conn.recv().unwrap();
        assert!(matches!(request, Request::Ping));
        conn.send(&Response::Pong).unwrap();

        // 超过单个 Noise 消息上限，验证分块重组。
        let big = vec![0xABu8; 300_000];
        conn.send(&big).unwrap();
    });

    let stream = TcpStream::connect(addr).unwrap();
    let mut client = EncryptedConnection::connect(stream, &server_pk, &psk).unwrap();

    match client.request(&Request::Ping).unwrap() {
        Response::Pong => {}
        other => panic!("unexpected response: {other:?}"),
    }

    let big: Vec<u8> = client.recv().unwrap();
    assert_eq!(big.len(), 300_000);
    assert!(big.iter().all(|byte| *byte == 0xAB));

    server.join().unwrap();
}

#[test]
fn wrong_psk_cannot_finish_handshake() {
    let (server_sk, server_pk) = generate_keypair().unwrap();
    let psk = random_psk();
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();

    let server = thread::spawn(move || {
        let (stream, _) = listener.accept().unwrap();
        // 服务端可以发出第二条握手消息，但缺少 PSK 的客户端无法解密。
        let _ = EncryptedConnection::accept(stream, &server_sk, &psk);
    });

    let stream = TcpStream::connect(addr).unwrap();
    let result = EncryptedConnection::connect(stream, &server_pk, &random_psk());
    assert!(result.is_err());

    server.join().unwrap();
}
