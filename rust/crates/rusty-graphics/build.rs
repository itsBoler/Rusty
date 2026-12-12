fn main() {
    // `ANativeWindow_fromSurface`/`_release` live in libandroid.so.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        println!("cargo:rustc-link-lib=android");
    }
}
