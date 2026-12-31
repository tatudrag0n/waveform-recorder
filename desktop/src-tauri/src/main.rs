// Prevents an additional console window from opening on Windows in release
// builds. Do not remove this attribute.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    utaite_wr25_lib::run()
}
