use std::ffi::{CString, c_char, c_int};

const ANDROID_LOG_INFO: c_int = 4;
const ANDROID_LOG_WARN: c_int = 5;
const ANDROID_LOG_ERROR: c_int = 6;

#[link(name = "log")]
extern "C" {
    fn __android_log_write(priority: c_int, tag: *const c_char, text: *const c_char) -> c_int;
}

pub fn info(message: &str) {
    write(ANDROID_LOG_INFO, message);
}

pub fn warn(message: &str) {
    write(ANDROID_LOG_WARN, message);
}

pub fn error(message: &str) {
    write(ANDROID_LOG_ERROR, message);
}

fn write(priority: c_int, message: &str) {
    let Ok(tag) = CString::new("ConcordScripting") else {
        return;
    };
    let Ok(text) = CString::new(message.replace('\0', " ")) else {
        return;
    };
    unsafe {
        __android_log_write(priority, tag.as_ptr(), text.as_ptr());
    }
}
