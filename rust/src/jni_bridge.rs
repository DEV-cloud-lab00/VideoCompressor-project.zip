//! JNI entry points for `com.videocompressor.app.NativeBridge`.
//!
//! Every call returns a JSON string so the Kotlin side stays trivial and no
//! Rust panic or error can cross the JNI boundary as a crash.

use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use serde::Serialize;

use crate::pipeline::{self, CANCELLED};
use crate::planner::{plan_all, Plan, PlanSet};

#[derive(Serialize, Default)]
struct CompressResult {
    ok: bool,
    cancelled: bool,
    error: Option<String>,
    out_bytes: u64,
    codec: String,
    encoder: String,
    warnings: Vec<String>,
}

pub(crate) fn error_json(msg: &str) -> String {
    serde_json::json!({ "error": msg }).to_string()
}

fn to_jstring(env: &mut JNIEnv, s: String) -> jstring {
    env.new_string(s)
        .map(|j| j.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// `probeAndPlan(fd, size)` -> `{source:{..}, plans:[..]}` or `{error:".."}`.
#[no_mangle]
pub extern "system" fn Java_com_videocompressor_app_NativeBridge_nativeProbeAndPlan(
    mut env: JNIEnv,
    _class: JClass,
    fd: jint,
    size: jlong,
) -> jstring {
    let res = catch_unwind(|| -> Result<String, String> {
        let src = pipeline::probe(fd, size.max(0) as u64)?;
        let set = PlanSet {
            plans: plan_all(&src),
            source: src,
        };
        serde_json::to_string(&set).map_err(|e| e.to_string())
    });
    let json = match res {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => error_json(&e),
        Err(_) => error_json("Internal error while reading the video"),
    };
    to_jstring(&mut env, json)
}

/// `compress(inFd, inLen, outPath, planJson, listener)` -> result JSON.
#[no_mangle]
pub extern "system" fn Java_com_videocompressor_app_NativeBridge_nativeCompress(
    mut env: JNIEnv,
    _class: JClass,
    in_fd: jint,
    in_len: jlong,
    out_path: JString,
    plan_json: JString,
    listener: JObject,
) -> jstring {
    let out_path: String = env
        .get_string(&out_path)
        .map(|s| s.into())
        .unwrap_or_default();
    let plan_json: String = env
        .get_string(&plan_json)
        .map(|s| s.into())
        .unwrap_or_default();

    let result = catch_unwind(AssertUnwindSafe(|| -> CompressResult {
        let plan: Plan = match serde_json::from_str(&plan_json) {
            Ok(p) => p,
            Err(e) => {
                return CompressResult {
                    error: Some(format!("Bad preset: {e}")),
                    ..Default::default()
                }
            }
        };
        let mut report = |p: i32| {
            let _ = env.call_method(&listener, "onProgress", "(I)V", &[JValue::Int(p)]);
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
        };
        match pipeline::compress(in_fd, in_len.max(0) as u64, &out_path, &plan, &mut report) {
            Ok(o) => CompressResult {
                ok: true,
                out_bytes: o.out_bytes,
                codec: o.codec,
                encoder: o.encoder,
                warnings: o.warnings,
                ..Default::default()
            },
            Err(e) if e == CANCELLED => CompressResult {
                cancelled: true,
                error: Some("Cancelled".into()),
                ..Default::default()
            },
            Err(e) => CompressResult {
                error: Some(e),
                ..Default::default()
            },
        }
    }));

    let json = match result {
        Ok(r) => {
            serde_json::to_string(&r).unwrap_or_else(|_| error_json("Could not encode the result"))
        }
        Err(_) => error_json("Internal error during compression"),
    };
    to_jstring(&mut env, json)
}

/// Ask the running job to stop (checked many times per second).
#[no_mangle]
pub extern "system" fn Java_com_videocompressor_app_NativeBridge_nativeCancel(
    _env: JNIEnv,
    _class: JClass,
) {
    pipeline::CANCEL.store(true, std::sync::atomic::Ordering::SeqCst);
}

#[no_mangle]
pub extern "system" fn Java_com_videocompressor_app_NativeBridge_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&mut env, crate::VERSION.to_string())
}

#[cfg(test)]
mod tests {
    #[test]
    fn error_json_is_valid() {
        let v: serde_json::Value =
            serde_json::from_str(&super::error_json("x \"quoted\"")).unwrap();
        assert_eq!(v["error"], "x \"quoted\"");
    }
}
