fn main() {
    // Never returns and never observes the stop flag: only a process kill ends it.
    loop {
        std::hint::spin_loop();
    }
}