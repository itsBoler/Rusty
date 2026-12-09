fn main() {
    println!("spin: running until stopped");
    loop {
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
}
