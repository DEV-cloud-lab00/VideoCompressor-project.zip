//! Transcoder built on the Android NDK media APIs (libmediandk).
//!
//! Pipeline (the same shape as AOSP's platform transcoder):
//!
//! ```text
//!  AMediaExtractor --> AMediaCodec (decoder) --Surface--> AMediaCodec (encoder) --> AMediaMuxer
//!        \---- audio samples copied unchanged (no re-encode) ------------------------/
//! ```
//!
//! The decoder renders straight into the encoder's input Surface, so no
//! OpenGL code is needed. Frames are scaled by the surface/encoder path.
//!
//! The FFI declarations are written by hand (instead of using bindgen output)
//! so they match the NDK headers exactly and compile on the host for
//! type-checking. They only *link* on Android (`mediandk`, `android`).
//!
//! Hardware vs software: `AMediaCodec_createEncoderByType` lets the system
//! pick its preferred (normally hardware) encoder. If that fails, the
//! pipeline retries with Google's software encoders by name, then falls back
//! from HEVC to H.264.

use std::ffi::{CStr, CString};
use std::fs::OpenOptions;
use std::os::raw::{c_char, c_int, c_void};
use std::os::unix::io::AsRawFd;
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use crate::log;
use crate::planner::{Plan, SourceInfo, MIME_AVC, MIME_HEVC};

/// Set from Kotlin (`nativeCancel`) to stop the running job.
pub static CANCEL: AtomicBool = AtomicBool::new(false);

pub const CANCELLED: &str = "cancelled";

#[allow(non_camel_case_types, non_snake_case, dead_code)]
mod ffi {
    use super::*;

    #[repr(C)]
    pub struct AMediaExtractor {
        _p: [u8; 0],
    }
    #[repr(C)]
    pub struct AMediaCodec {
        _p: [u8; 0],
    }
    #[repr(C)]
    pub struct AMediaFormat {
        _p: [u8; 0],
    }
    #[repr(C)]
    pub struct AMediaMuxer {
        _p: [u8; 0],
    }
    #[repr(C)]
    pub struct ANativeWindow {
        _p: [u8; 0],
    }

    /// `AMediaCodecBufferInfo` from NdkMediaCodec.h.
    #[repr(C)]
    #[derive(Clone, Copy, Default)]
    pub struct AMediaCodecBufferInfo {
        pub offset: i32,
        pub size: i32,
        pub presentation_time_us: i64,
        pub flags: u32,
    }

    /// `media_status_t` (AMEDIA_OK == 0).
    pub type media_status_t = i32;
    /// `off_t` in the NDK headers is 32-bit on 32-bit ABIs.
    #[cfg(target_pointer_width = "64")]
    pub type off_t = i64;
    #[cfg(target_pointer_width = "32")]
    pub type off_t = i32;

    pub const BUFFER_FLAG_KEY_FRAME: u32 = 1;
    pub const BUFFER_FLAG_CODEC_CONFIG: u32 = 2;
    pub const BUFFER_FLAG_END_OF_STREAM: u32 = 4;
    pub const CONFIGURE_FLAG_ENCODE: u32 = 1;
    pub const INFO_TRY_AGAIN_LATER: isize = -1;
    pub const INFO_OUTPUT_FORMAT_CHANGED: isize = -2;
    pub const INFO_OUTPUT_BUFFERS_CHANGED: isize = -3;
    pub const MUXER_FORMAT_MPEG_4: c_int = 0;

    #[cfg_attr(target_os = "android", link(name = "mediandk"))]
    extern "C" {
        pub fn AMediaExtractor_new() -> *mut AMediaExtractor;
        pub fn AMediaExtractor_delete(e: *mut AMediaExtractor) -> media_status_t;
        pub fn AMediaExtractor_setDataSourceFd(
            e: *mut AMediaExtractor,
            fd: c_int,
            offset: i64,
            length: i64,
        ) -> media_status_t;
        pub fn AMediaExtractor_getTrackCount(e: *mut AMediaExtractor) -> usize;
        pub fn AMediaExtractor_getTrackFormat(
            e: *mut AMediaExtractor,
            idx: usize,
        ) -> *mut AMediaFormat;
        pub fn AMediaExtractor_selectTrack(e: *mut AMediaExtractor, idx: usize) -> media_status_t;
        pub fn AMediaExtractor_readSampleData(
            e: *mut AMediaExtractor,
            buffer: *mut u8,
            capacity: usize,
        ) -> isize;
        pub fn AMediaExtractor_getSampleFlags(e: *mut AMediaExtractor) -> u32;
        pub fn AMediaExtractor_getSampleTime(e: *mut AMediaExtractor) -> i64;
        pub fn AMediaExtractor_advance(e: *mut AMediaExtractor) -> bool;

        pub fn AMediaFormat_new() -> *mut AMediaFormat;
        pub fn AMediaFormat_delete(f: *mut AMediaFormat) -> media_status_t;
        pub fn AMediaFormat_getInt32(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut i32,
        ) -> bool;
        pub fn AMediaFormat_getInt64(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut i64,
        ) -> bool;
        pub fn AMediaFormat_getFloat(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut f32,
        ) -> bool;
        pub fn AMediaFormat_getString(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut *const c_char,
        ) -> bool;
        pub fn AMediaFormat_setInt32(f: *mut AMediaFormat, name: *const c_char, value: i32);
        pub fn AMediaFormat_setString(
            f: *mut AMediaFormat,
            name: *const c_char,
            value: *const c_char,
        );

        pub fn AMediaCodec_createDecoderByType(mime: *const c_char) -> *mut AMediaCodec;
        pub fn AMediaCodec_createEncoderByType(mime: *const c_char) -> *mut AMediaCodec;
        pub fn AMediaCodec_createCodecByName(name: *const c_char) -> *mut AMediaCodec;
        pub fn AMediaCodec_delete(c: *mut AMediaCodec) -> media_status_t;
        pub fn AMediaCodec_configure(
            c: *mut AMediaCodec,
            format: *const AMediaFormat,
            surface: *mut ANativeWindow,
            crypto: *mut c_void,
            flags: u32,
        ) -> media_status_t;
        pub fn AMediaCodec_start(c: *mut AMediaCodec) -> media_status_t;
        pub fn AMediaCodec_stop(c: *mut AMediaCodec) -> media_status_t;
        pub fn AMediaCodec_dequeueInputBuffer(c: *mut AMediaCodec, timeout_us: i64) -> isize;
        pub fn AMediaCodec_getInputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            out_size: *mut usize,
        ) -> *mut u8;
        pub fn AMediaCodec_queueInputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            offset: off_t,
            size: usize,
            time: u64,
            flags: u32,
        ) -> media_status_t;
        pub fn AMediaCodec_dequeueOutputBuffer(
            c: *mut AMediaCodec,
            info: *mut AMediaCodecBufferInfo,
            timeout_us: i64,
        ) -> isize;
        pub fn AMediaCodec_getOutputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            out_size: *mut usize,
        ) -> *mut u8;
        pub fn AMediaCodec_getOutputFormat(c: *mut AMediaCodec) -> *mut AMediaFormat;
        pub fn AMediaCodec_releaseOutputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            render: bool,
        ) -> media_status_t;
        /// API 26+.
        pub fn AMediaCodec_createInputSurface(
            c: *mut AMediaCodec,
            surface: *mut *mut ANativeWindow,
        ) -> media_status_t;
        pub fn AMediaCodec_signalEndOfInputStream(c: *mut AMediaCodec) -> media_status_t;

        pub fn AMediaMuxer_new(fd: c_int, format: c_int) -> *mut AMediaMuxer;
        pub fn AMediaMuxer_delete(m: *mut AMediaMuxer) -> media_status_t;
        pub fn AMediaMuxer_setOrientationHint(
            m: *mut AMediaMuxer,
            degrees: c_int,
        ) -> media_status_t;
        pub fn AMediaMuxer_addTrack(m: *mut AMediaMuxer, format: *const AMediaFormat) -> isize;
        pub fn AMediaMuxer_start(m: *mut AMediaMuxer) -> media_status_t;
        pub fn AMediaMuxer_stop(m: *mut AMediaMuxer) -> media_status_t;
        pub fn AMediaMuxer_writeSampleData(
            m: *mut AMediaMuxer,
            track: usize,
            data: *const u8,
            info: *const AMediaCodecBufferInfo,
        ) -> media_status_t;
    }

    #[cfg_attr(target_os = "android", link(name = "android"))]
    extern "C" {
        pub fn ANativeWindow_release(w: *mut ANativeWindow);
    }
}

use ffi::*;

// ---------------------------------------------------------------- RAII ---

struct Extractor(*mut AMediaExtractor);
impl Extractor {
    unsafe fn open(fd: i32, len: u64) -> Result<Self, String> {
        let p = AMediaExtractor_new();
        if p.is_null() {
            return Err("Could not create the media extractor".into());
        }
        let e = Extractor(p);
        if AMediaExtractor_setDataSourceFd(p, fd, 0, len as i64) != 0 {
            return Err("This file could not be opened as a video (unsupported or damaged)".into());
        }
        Ok(e)
    }
}
impl Drop for Extractor {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { AMediaExtractor_delete(self.0) };
        }
    }
}

struct Format(*mut AMediaFormat);
impl Drop for Format {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { AMediaFormat_delete(self.0) };
        }
    }
}

struct Codec {
    ptr: *mut AMediaCodec,
    started: bool,
}
impl Drop for Codec {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe {
                if self.started {
                    AMediaCodec_stop(self.ptr);
                }
                AMediaCodec_delete(self.ptr);
            }
        }
    }
}

struct Window(*mut ANativeWindow);
impl Drop for Window {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { ANativeWindow_release(self.0) };
        }
    }
}

struct Muxer {
    ptr: *mut AMediaMuxer,
    started: bool,
}
impl Drop for Muxer {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe {
                if self.started {
                    AMediaMuxer_stop(self.ptr);
                }
                AMediaMuxer_delete(self.ptr);
            }
        }
    }
}

// -------------------------------------------------------- format helpers ---

unsafe fn fmt_i32(f: *mut AMediaFormat, key: &str) -> Option<i32> {
    let k = CString::new(key).ok()?;
    let mut v = 0i32;
    AMediaFormat_getInt32(f, k.as_ptr(), &mut v).then_some(v)
}
unsafe fn fmt_i64(f: *mut AMediaFormat, key: &str) -> Option<i64> {
    let k = CString::new(key).ok()?;
    let mut v = 0i64;
    AMediaFormat_getInt64(f, k.as_ptr(), &mut v).then_some(v)
}
unsafe fn fmt_f32(f: *mut AMediaFormat, key: &str) -> Option<f32> {
    let k = CString::new(key).ok()?;
    let mut v = 0f32;
    AMediaFormat_getFloat(f, k.as_ptr(), &mut v).then_some(v)
}
unsafe fn fmt_str(f: *mut AMediaFormat, key: &str) -> Option<String> {
    let k = CString::new(key).ok()?;
    let mut out: *const c_char = ptr::null();
    if AMediaFormat_getString(f, k.as_ptr(), &mut out) && !out.is_null() {
        Some(CStr::from_ptr(out).to_string_lossy().into_owned())
    } else {
        None
    }
}
unsafe fn set_i32(f: *mut AMediaFormat, key: &str, v: i32) {
    if let Ok(k) = CString::new(key) {
        AMediaFormat_setInt32(f, k.as_ptr(), v);
    }
}
unsafe fn set_str(f: *mut AMediaFormat, key: &str, v: &str) {
    if let (Ok(k), Ok(v)) = (CString::new(key), CString::new(v)) {
        AMediaFormat_setString(f, k.as_ptr(), v.as_ptr());
    }
}
/// Frame rate may be stored as int or float.
unsafe fn fmt_fps(f: *mut AMediaFormat) -> Option<f32> {
    fmt_i32(f, "frame-rate")
        .map(|v| v as f32)
        .or_else(|| fmt_f32(f, "frame-rate"))
}

// ----------------------------------------------------------------- probe ---

unsafe fn has_encoder(mime: &str) -> bool {
    let Ok(m) = CString::new(mime) else {
        return false;
    };
    let c = AMediaCodec_createEncoderByType(m.as_ptr());
    if c.is_null() {
        return false;
    }
    AMediaCodec_delete(c);
    true
}

/// Read what the planner needs to know about the source file.
pub fn probe(fd: i32, size: u64) -> Result<SourceInfo, String> {
    unsafe {
        let ex = Extractor::open(fd, size)?;
        let n = AMediaExtractor_getTrackCount(ex.0);
        let mut info = SourceInfo {
            file_size: size,
            ..Default::default()
        };
        let mut have_video = false;
        let mut dur_us: i64 = 0;
        for i in 0..n {
            let f = Format(AMediaExtractor_getTrackFormat(ex.0, i));
            if f.0.is_null() {
                continue;
            }
            let mime = fmt_str(f.0, "mime").unwrap_or_default();
            dur_us = dur_us.max(fmt_i64(f.0, "durationUs").unwrap_or(0));
            if mime.starts_with("video/") && !have_video {
                have_video = true;
                info.mime = mime;
                info.width = fmt_i32(f.0, "width").unwrap_or(0).max(0) as u32;
                info.height = fmt_i32(f.0, "height").unwrap_or(0).max(0) as u32;
                info.rotation = (fmt_i32(f.0, "rotation-degrees")
                    .unwrap_or(0)
                    .rem_euclid(360)) as u32;
                info.fps = fmt_fps(f.0).unwrap_or(0.0);
                info.video_bitrate = fmt_i32(f.0, "bitrate").unwrap_or(0).max(0) as u64;
                // 6 = ST2084 (HDR10), 7 = HLG
                info.hdr = matches!(fmt_i32(f.0, "color-transfer"), Some(6) | Some(7));
            } else if mime.starts_with("audio/") && !info.has_audio {
                info.has_audio = true;
                info.audio_bitrate = fmt_i32(f.0, "bitrate").unwrap_or(0).max(0) as u64;
            }
        }
        if !have_video || info.width == 0 || info.height == 0 {
            return Err("No video track found in this file".into());
        }
        if dur_us <= 0 {
            return Err("Could not read the video's duration".into());
        }
        info.duration_ms = (dur_us / 1000) as u64;
        info.hevc_encoder = has_encoder(MIME_HEVC);
        info.h264_encoder = has_encoder(MIME_AVC);
        if !info.h264_encoder && !info.hevc_encoder {
            return Err("This phone has no video encoder available".into());
        }
        Ok(info)
    }
}

// -------------------------------------------------------------- compress ---

#[derive(Debug)]
pub struct Outcome {
    pub codec: String,
    /// "default" (system-preferred, normally hardware) or "software".
    pub encoder: String,
    pub out_bytes: u64,
    pub warnings: Vec<String>,
}

struct Fail {
    msg: String,
    retry: bool,
}
fn fatal(msg: impl Into<String>) -> Fail {
    Fail {
        msg: msg.into(),
        retry: false,
    }
}
fn retry(msg: impl Into<String>) -> Fail {
    Fail {
        msg: msg.into(),
        retry: true,
    }
}

fn software_encoder_names(mime: &str) -> &'static [&'static str] {
    if mime == MIME_HEVC {
        &["c2.android.hevc.encoder"]
    } else {
        &["c2.android.avc.encoder", "OMX.google.h264.encoder"]
    }
}

unsafe fn create_encoder(mime: &str, software: bool) -> *mut AMediaCodec {
    if software {
        for name in software_encoder_names(mime) {
            if let Ok(n) = CString::new(*name) {
                let c = AMediaCodec_createCodecByName(n.as_ptr());
                if !c.is_null() {
                    return c;
                }
            }
        }
        ptr::null_mut()
    } else {
        match CString::new(mime) {
            Ok(m) => AMediaCodec_createEncoderByType(m.as_ptr()),
            Err(_) => ptr::null_mut(),
        }
    }
}

/// Compress `in_fd` into `out_path` following `plan`. Tries hardware first,
/// then software encoders, then HEVC -> H.264. `progress` receives 0..=100.
pub fn compress(
    in_fd: i32,
    in_len: u64,
    out_path: &str,
    plan: &Plan,
    progress: &mut dyn FnMut(i32),
) -> Result<Outcome, String> {
    CANCEL.store(false, Ordering::SeqCst);
    let mut attempts: Vec<(String, bool)> =
        vec![(plan.codec.clone(), false), (plan.codec.clone(), true)];
    if plan.codec == MIME_HEVC {
        attempts.push((MIME_AVC.to_string(), false));
        attempts.push((MIME_AVC.to_string(), true));
    }
    let mut last = String::from("Compression failed");
    for (codec, software) in attempts {
        if CANCEL.load(Ordering::SeqCst) {
            return Err(CANCELLED.into());
        }
        let mut p = plan.clone();
        if codec != plan.codec {
            p.codec = codec.clone();
            // H.264 needs more bits than HEVC for the same look.
            p.video_bitrate = (p.video_bitrate as f64 * 1.5) as u64;
        }
        log(&format!("attempt codec={} software={}", codec, software));
        match run_attempt(in_fd, in_len, out_path, &p, software, progress) {
            Ok(mut o) => {
                o.encoder = if software { "software" } else { "default" }.into();
                return Ok(o);
            }
            Err(f) => {
                log(&format!("attempt failed: {}", f.msg));
                if f.msg == CANCELLED || !f.retry {
                    return Err(f.msg);
                }
                last = f.msg;
            }
        }
    }
    Err(last)
}

const STALL_LIMIT: Duration = Duration::from_secs(45);

fn run_attempt(
    in_fd: i32,
    in_len: u64,
    out_path: &str,
    plan: &Plan,
    software: bool,
    progress: &mut dyn FnMut(i32),
) -> Result<Outcome, Fail> {
    unsafe {
        // ---- source tracks -------------------------------------------------
        let ex = Extractor::open(in_fd, in_len).map_err(fatal)?;
        let mut v_idx: Option<usize> = None;
        let mut a_idx: Option<usize> = None;
        for i in 0..AMediaExtractor_getTrackCount(ex.0) {
            let f = Format(AMediaExtractor_getTrackFormat(ex.0, i));
            let mime = fmt_str(f.0, "mime").unwrap_or_default();
            if mime.starts_with("video/") && v_idx.is_none() {
                v_idx = Some(i);
            } else if mime.starts_with("audio/") && a_idx.is_none() {
                a_idx = Some(i);
            }
        }
        let v_idx = v_idx.ok_or_else(|| fatal("No video track found"))?;
        let vfmt = Format(AMediaExtractor_getTrackFormat(ex.0, v_idx));
        let src_mime = fmt_str(vfmt.0, "mime").ok_or_else(|| fatal("Unknown video format"))?;
        let rotation = fmt_i32(vfmt.0, "rotation-degrees")
            .unwrap_or(0)
            .rem_euclid(360);
        let src_fps = fmt_fps(vfmt.0).filter(|f| *f > 1.0).unwrap_or(30.0);
        let duration_us = fmt_i64(vfmt.0, "durationUs").unwrap_or(0).max(1);
        if AMediaExtractor_selectTrack(ex.0, v_idx) != 0 {
            return Err(fatal("Could not select the video track"));
        }

        // Audio gets its own extractor so both streams can be read independently.
        let mut warnings: Vec<String> = Vec::new();
        let ex_a;
        let afmt;
        let mut audio_done = true;
        if let Some(ai) = a_idx {
            let e = Extractor::open(in_fd, in_len).map_err(fatal)?;
            let f = Format(AMediaExtractor_getTrackFormat(e.0, ai));
            if AMediaExtractor_selectTrack(e.0, ai) == 0 {
                audio_done = false;
                ex_a = Some(e);
                afmt = Some(f);
            } else {
                warnings.push("Audio track could not be read; audio was removed.".into());
                ex_a = None;
                afmt = None;
            }
        } else {
            ex_a = None;
            afmt = None;
        }

        // ---- output file & muxer --------------------------------------------
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(true)
            .open(out_path)
            .map_err(|e| fatal(format!("Cannot create the output file: {e}")))?;
        let mut mux = Muxer {
            ptr: AMediaMuxer_new(file.as_raw_fd(), MUXER_FORMAT_MPEG_4),
            started: false,
        };
        if mux.ptr.is_null() {
            return Err(fatal("Cannot create the MP4 muxer"));
        }
        // Frames reach the encoder un-rotated; the container carries the rotation.
        AMediaMuxer_setOrientationHint(mux.ptr, rotation as c_int);

        // ---- encoder (+ input surface) --------------------------------------
        let enc_ptr = create_encoder(&plan.codec, software);
        if enc_ptr.is_null() {
            return Err(retry(format!(
                "No {} {} encoder available",
                if software { "software" } else { "hardware" },
                plan.codec
            )));
        }
        let mut enc = Codec {
            ptr: enc_ptr,
            started: false,
        };
        let ef = Format(AMediaFormat_new());
        set_str(ef.0, "mime", &plan.codec);
        set_i32(ef.0, "width", plan.width as i32);
        set_i32(ef.0, "height", plan.height as i32);
        set_i32(
            ef.0,
            "bitrate",
            plan.video_bitrate.min(i32::MAX as u64) as i32,
        );
        let out_fps = if plan.target_fps > 0.0 {
            plan.target_fps
        } else {
            src_fps
        };
        set_i32(ef.0, "frame-rate", out_fps.round().max(1.0) as i32);
        set_i32(ef.0, "i-frame-interval", 2);
        set_i32(ef.0, "color-format", 0x7F00_0789); // COLOR_FormatSurface
        set_i32(ef.0, "bitrate-mode", 1); // VBR
        let st = AMediaCodec_configure(
            enc.ptr,
            ef.0,
            ptr::null_mut(),
            ptr::null_mut(),
            CONFIGURE_FLAG_ENCODE,
        );
        if st != 0 {
            return Err(retry(format!(
                "Encoder rejected the settings (status {st})"
            )));
        }
        let mut win_ptr: *mut ANativeWindow = ptr::null_mut();
        let st = AMediaCodec_createInputSurface(enc.ptr, &mut win_ptr);
        if st != 0 || win_ptr.is_null() {
            return Err(retry(format!("Encoder surface unavailable (status {st})")));
        }
        let win = Window(win_ptr);
        if AMediaCodec_start(enc.ptr) != 0 {
            return Err(retry("Encoder failed to start"));
        }
        enc.started = true;

        // ---- decoder ----------------------------------------------------------
        let dmime = CString::new(src_mime.clone()).map_err(|_| fatal("Bad video MIME type"))?;
        let dec_ptr = AMediaCodec_createDecoderByType(dmime.as_ptr());
        if dec_ptr.is_null() {
            return Err(fatal(format!("This phone cannot decode {src_mime}")));
        }
        let mut dec = Codec {
            ptr: dec_ptr,
            started: false,
        };
        let st = AMediaCodec_configure(dec.ptr, vfmt.0, win.0, ptr::null_mut(), 0);
        if st != 0 {
            return Err(retry(format!("Decoder configuration failed (status {st})")));
        }
        if AMediaCodec_start(dec.ptr) != 0 {
            return Err(retry("Decoder failed to start"));
        }
        dec.started = true;

        // ---- main loop ----------------------------------------------------------
        let min_gap_us: i64 = if plan.target_fps > 0.0 {
            (1_000_000.0 / plan.target_fps as f64 * 0.9) as i64
        } else {
            0
        };
        let mut last_rendered: i64 = i64::MIN;
        let mut last_video_pts: i64 = 0;
        let mut last_pct: i32 = -1;
        let mut in_eos = false;
        let mut dec_eos = false;
        let mut enc_eos = false;
        let mut v_track: isize = -1;
        let mut a_track: isize = -1;
        let mut audio_buf = vec![0u8; 1 << 20];
        let mut last_activity = Instant::now();
        progress(0);

        while !enc_eos {
            if CANCEL.load(Ordering::SeqCst) {
                return Err(fatal(CANCELLED));
            }
            if last_activity.elapsed() > STALL_LIMIT {
                return Err(retry("The encoder stopped responding"));
            }
            let mut busy = false;

            // 1) feed the decoder
            if !in_eos {
                let idx = AMediaCodec_dequeueInputBuffer(dec.ptr, 0);
                if idx <= -10000 {
                    return Err(retry("Decoder error"));
                }
                if idx >= 0 {
                    let mut cap = 0usize;
                    let buf = AMediaCodec_getInputBuffer(dec.ptr, idx as usize, &mut cap);
                    let n = if buf.is_null() {
                        -1
                    } else {
                        AMediaExtractor_readSampleData(ex.0, buf, cap)
                    };
                    if n < 0 {
                        AMediaCodec_queueInputBuffer(
                            dec.ptr,
                            idx as usize,
                            0,
                            0,
                            0,
                            BUFFER_FLAG_END_OF_STREAM,
                        );
                        in_eos = true;
                    } else {
                        let t = AMediaExtractor_getSampleTime(ex.0).max(0);
                        AMediaCodec_queueInputBuffer(
                            dec.ptr,
                            idx as usize,
                            0,
                            n as usize,
                            t as u64,
                            0,
                        );
                        AMediaExtractor_advance(ex.0);
                    }
                    busy = true;
                }
            }

            // 2) decoder output -> encoder surface
            if !dec_eos {
                let mut info = AMediaCodecBufferInfo::default();
                let idx = AMediaCodec_dequeueOutputBuffer(dec.ptr, &mut info, 0);
                if idx <= -10000 {
                    return Err(retry("Decoder error"));
                }
                if idx >= 0 {
                    let eos = info.flags & BUFFER_FLAG_END_OF_STREAM != 0;
                    let mut render = info.size > 0;
                    if render && min_gap_us > 0 {
                        if last_rendered != i64::MIN
                            && info.presentation_time_us - last_rendered < min_gap_us
                        {
                            render = false; // frame-rate reduction
                        } else {
                            last_rendered = info.presentation_time_us;
                        }
                    }
                    AMediaCodec_releaseOutputBuffer(dec.ptr, idx as usize, render);
                    if eos {
                        AMediaCodec_signalEndOfInputStream(enc.ptr);
                        dec_eos = true;
                    }
                    busy = true;
                }
            }

            // 3) drain the encoder into the muxer
            loop {
                let mut info = AMediaCodecBufferInfo::default();
                let timeout = if busy { 0 } else { 10_000 };
                let idx = AMediaCodec_dequeueOutputBuffer(enc.ptr, &mut info, timeout);
                if idx <= -10000 {
                    return Err(retry("Encoder error"));
                }
                if idx == INFO_OUTPUT_FORMAT_CHANGED {
                    if mux.started {
                        return Err(retry("Encoder changed format mid-stream"));
                    }
                    let f = Format(AMediaCodec_getOutputFormat(enc.ptr));
                    v_track = AMediaMuxer_addTrack(mux.ptr, f.0);
                    if v_track < 0 {
                        return Err(retry("The MP4 muxer rejected the video track"));
                    }
                    if let Some(af) = &afmt {
                        let t = AMediaMuxer_addTrack(mux.ptr, af.0);
                        if t < 0 {
                            warnings.push(
                                "The audio format is not supported in MP4; audio was removed."
                                    .into(),
                            );
                            audio_done = true;
                        } else {
                            a_track = t;
                        }
                    }
                    if AMediaMuxer_start(mux.ptr) != 0 {
                        return Err(retry("The MP4 muxer failed to start"));
                    }
                    mux.started = true;
                    busy = true;
                    continue;
                }
                if idx == INFO_TRY_AGAIN_LATER || idx == INFO_OUTPUT_BUFFERS_CHANGED || idx < 0 {
                    break;
                }
                // a real output buffer
                let mut sz = 0usize;
                let buf = AMediaCodec_getOutputBuffer(enc.ptr, idx as usize, &mut sz);
                let is_config = info.flags & BUFFER_FLAG_CODEC_CONFIG != 0;
                if !is_config && info.size > 0 && !buf.is_null() {
                    if !mux.started {
                        return Err(retry("Encoder produced data before its format"));
                    }
                    if AMediaMuxer_writeSampleData(mux.ptr, v_track as usize, buf, &info) != 0 {
                        return Err(retry(
                            "Writing the video stream failed (is the phone out of storage?)",
                        ));
                    }
                    last_video_pts = info.presentation_time_us;
                }
                let eos = info.flags & BUFFER_FLAG_END_OF_STREAM != 0;
                AMediaCodec_releaseOutputBuffer(enc.ptr, idx as usize, false);
                busy = true;
                last_activity = Instant::now();
                if eos {
                    enc_eos = true;
                    break;
                }
            }

            // 4) interleave audio up to just ahead of the video position
            if mux.started && !audio_done {
                if let Some(ea) = &ex_a {
                    pump_audio(
                        ea,
                        &mux,
                        a_track,
                        &mut audio_buf,
                        last_video_pts + 1_000_000,
                        &mut audio_done,
                    )
                    .map_err(retry)?;
                }
            }

            let pct = ((last_video_pts as f64 / duration_us as f64) * 100.0) as i32;
            let pct = pct.clamp(0, 99);
            if pct != last_pct {
                last_pct = pct;
                progress(pct);
            }
            if !busy {
                std::thread::sleep(Duration::from_millis(2));
            }
        }

        if !mux.started {
            return Err(retry("The encoder produced no video frames"));
        }
        if !audio_done {
            if let Some(ea) = &ex_a {
                pump_audio(ea, &mux, a_track, &mut audio_buf, i64::MAX, &mut audio_done)
                    .map_err(retry)?;
            }
        }
        let st = AMediaMuxer_stop(mux.ptr);
        mux.started = false;
        if st != 0 {
            return Err(retry(format!(
                "Finalizing the MP4 file failed (status {st})"
            )));
        }
        let _ = file.sync_all();
        let out_bytes = file.metadata().map(|m| m.len()).unwrap_or(0);
        progress(100);
        Ok(Outcome {
            codec: plan.codec.clone(),
            encoder: String::new(),
            out_bytes,
            warnings,
        })
    }
}

/// Copy audio samples (unchanged) whose timestamp is <= `limit_us`.
unsafe fn pump_audio(
    ex_a: &Extractor,
    mux: &Muxer,
    a_track: isize,
    buf: &mut [u8],
    limit_us: i64,
    done: &mut bool,
) -> Result<(), String> {
    while !*done {
        let t = AMediaExtractor_getSampleTime(ex_a.0);
        if t < 0 {
            *done = true;
            break;
        }
        if t > limit_us {
            break;
        }
        let n = AMediaExtractor_readSampleData(ex_a.0, buf.as_mut_ptr(), buf.len());
        if n < 0 {
            *done = true;
            break;
        }
        let flags = AMediaExtractor_getSampleFlags(ex_a.0);
        let info = AMediaCodecBufferInfo {
            offset: 0,
            size: n as i32,
            presentation_time_us: t,
            flags: if flags & 1 != 0 {
                BUFFER_FLAG_KEY_FRAME
            } else {
                0
            },
        };
        if AMediaMuxer_writeSampleData(mux.ptr, a_track as usize, buf.as_ptr(), &info) != 0 {
            return Err("Writing the audio stream failed".into());
        }
        AMediaExtractor_advance(ex_a.0);
    }
    Ok(())
}
