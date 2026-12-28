pub fn embed_icon() {
    #[cfg(windows)]
    {
        println!("cargo:rerun-if-changed=../windows/kkwd.rc");
        println!("cargo:rerun-if-changed=../windows/kkwd.ico");
        embed_resource::compile("../windows/kkwd.rc", embed_resource::NONE)
            .manifest_required()
            .expect("failed to embed kkwd icon");
    }
}
