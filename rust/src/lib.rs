//! Video Compressor core.
//!
//! * [`planner`] – pure logic: turns a probed source video into the six
//!   presets, picks codec / resolution / bitrate and estimates output size.
//!   Fully unit-tested on the host.
//! * [`pipeline`] – the transcoder: AMediaExtractor -> AMediaCodec decoder ->
//!   (Surface) -> AMediaCodec encoder -> AMediaMuxer, with hardware encoders
//!   first and software fallbacks. Talks to Android's NDK media library.
//! * [`jni_bridge`] – the thin JNI layer called from Kotlin.

pub mod jni_bridge;
pub mod pipeline;
pub mod planner;

/// Crate version, shown in the app's About line.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Tiny logging shim: logcat on Android, stderr elsewhere.
pub(crate) fn log(msg: &str) {
    #[cfg(target_os = "android")]
    {
        use std::ffi::CString;
        use std::os::raw::{c_char, c_int};
        #[link(name = "log")]
        extern "C" {
            fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
        }
        if let (Ok(tag), Ok(text)) = (CString::new("VideoCompressor"), CString::new(msg)) {
            // 4 = ANDROID_LOG_INFO
            unsafe {
                __android_log_write(4, tag.as_ptr(), text.as_ptr());
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("[VideoCompressor] {msg}");
}
