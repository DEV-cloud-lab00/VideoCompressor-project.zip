//! Preset planning and size estimation. Pure functions, no Android APIs.
//!
//! Strategy ("smart bitrate"): the output bitrate is derived from a
//! *bits-per-pixel-per-frame* budget per preset (what matters for perceived
//! quality), never exceeds a fraction of what the source already uses (so a
//! file that is already small is not inflated), and is raised for codec
//! efficiency (H.264 needs ~1.5x the bitrate of HEVC for similar quality).
//! The estimate is a model, not a promise: expect roughly +/-20 %.

use serde::{Deserialize, Serialize};

pub const MIME_HEVC: &str = "video/hevc";
pub const MIME_AVC: &str = "video/avc";

/// Facts about the source file, filled in by the probe (see `pipeline::probe`).
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
pub struct SourceInfo {
    /// Coded (un-rotated) frame size.
    pub width: u32,
    pub height: u32,
    /// Container rotation in degrees (0, 90, 180, 270).
    pub rotation: u32,
    pub fps: f32,
    pub duration_ms: u64,
    /// Video bitrate in bits/s (0 = unknown, derived from file size).
    pub video_bitrate: u64,
    /// Audio bitrate in bits/s (0 = unknown).
    pub audio_bitrate: u64,
    pub file_size: u64,
    pub mime: String,
    pub hdr: bool,
    pub has_audio: bool,
    pub hevc_encoder: bool,
    pub h264_encoder: bool,
}

/// One selectable preset with everything the pipeline needs to run it.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Plan {
    pub id: String,
    pub name: String,
    pub tagline: String,
    pub recommended: bool,
    pub upscale: bool,
    /// Encoder MIME actually planned (HEVC only if an encoder exists).
    pub codec: String,
    /// Coded (un-rotated) output size. Always even.
    pub width: u32,
    pub height: u32,
    /// Video bitrate in bits/s.
    pub video_bitrate: u64,
    /// 0 = keep every source frame, otherwise drop frames to this rate.
    pub target_fps: f32,
    pub est_bytes: u64,
    /// Positive = smaller than the original, negative = larger.
    pub savings_pct: i32,
    pub warnings: Vec<String>,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct PlanSet {
    pub source: SourceInfo,
    pub plans: Vec<Plan>,
}

const AUDIO_DEFAULT_BPS: u64 = 128_000;
const CONTAINER_OVERHEAD: f64 = 1.03;
const WHATSAPP_LIMIT_BYTES: u64 = 16 * 1024 * 1024;

struct Preset {
    id: &'static str,
    name: &'static str,
    tagline: &'static str,
    recommended: bool,
    /// Long edge of the output in pixels; 0 = keep source size.
    long_edge: u32,
    /// Bits per pixel per frame, tuned for HEVC.
    bpp_hevc: f64,
    /// Never exceed this fraction of the source video bitrate (0 = no cap).
    cap_of_source: f64,
    min_bps: u64,
    max_bps: u64,
    force_avc: bool,
    fps_cap: f32,
    upscale: bool,
    whatsapp: bool,
}

const PRESETS: [Preset; 6] = [
    Preset {
        id: "tiny",
        name: "Tiny",
        tagline: "Maximum shrink, 480p look",
        recommended: false,
        long_edge: 854,
        bpp_hevc: 0.035,
        cap_of_source: 0.55,
        min_bps: 250_000,
        max_bps: 1_500_000,
        force_avc: false,
        fps_cap: 0.0,
        upscale: false,
        whatsapp: false,
    },
    Preset {
        id: "small",
        name: "Small",
        tagline: "720p, great for sharing",
        recommended: false,
        long_edge: 1280,
        bpp_hevc: 0.050,
        cap_of_source: 0.70,
        min_bps: 400_000,
        max_bps: 4_000_000,
        force_avc: false,
        fps_cap: 0.0,
        upscale: false,
        whatsapp: false,
    },
    Preset {
        id: "balanced",
        name: "Balanced",
        tagline: "Best size vs. quality",
        recommended: true,
        long_edge: 1920,
        bpp_hevc: 0.075,
        cap_of_source: 0.85,
        min_bps: 600_000,
        max_bps: 12_000_000,
        force_avc: false,
        fps_cap: 0.0,
        upscale: false,
        whatsapp: false,
    },
    Preset {
        id: "high",
        name: "High Quality",
        tagline: "Keeps resolution, light shrink",
        recommended: false,
        long_edge: 0,
        bpp_hevc: 0.110,
        cap_of_source: 0.95,
        min_bps: 1_000_000,
        max_bps: 45_000_000,
        force_avc: false,
        fps_cap: 0.0,
        upscale: false,
        whatsapp: false,
    },
    Preset {
        id: "social",
        name: "Social / WhatsApp",
        tagline: "720p H.264, aims under 16 MB",
        recommended: false,
        long_edge: 1280,
        bpp_hevc: 0.060, // H.264 gets x1.5 below
        cap_of_source: 0.85,
        min_bps: 350_000,
        max_bps: 4_000_000,
        force_avc: true,
        fps_cap: 30.0,
        upscale: false,
        whatsapp: true,
    },
    Preset {
        id: "upscale4k",
        name: "Upscale to 4K",
        tagline: "Optional. Bigger file, no new detail",
        recommended: false,
        long_edge: 3840,
        bpp_hevc: 0.050,
        cap_of_source: 0.0,
        min_bps: 6_000_000,
        max_bps: 40_000_000,
        force_avc: false,
        fps_cap: 0.0,
        upscale: true,
        whatsapp: false,
    },
];

fn even(v: f64) -> u32 {
    let n = (v.round() as i64).max(2);
    (n - (n % 2)) as u32
}

/// Scale (w, h) so the long edge becomes `long_edge`, keeping aspect ratio.
fn scale_to_long_edge(w: u32, h: u32, long_edge: u32) -> (u32, u32) {
    let long = w.max(h) as f64;
    let k = long_edge as f64 / long;
    (even(w as f64 * k), even(h as f64 * k))
}

fn audio_bps(src: &SourceInfo) -> u64 {
    if !src.has_audio {
        0
    } else if src.audio_bitrate > 0 {
        src.audio_bitrate
    } else {
        AUDIO_DEFAULT_BPS
    }
}

/// Source video bitrate, derived from the file size when the container does
/// not report it.
fn source_video_bps(src: &SourceInfo) -> u64 {
    if src.video_bitrate > 0 {
        return src.video_bitrate;
    }
    if src.duration_ms == 0 || src.file_size == 0 {
        return 0;
    }
    let total = src.file_size as f64 * 8.0 / (src.duration_ms as f64 / 1000.0);
    (total - audio_bps(src) as f64).max(100_000.0) as u64
}

fn est_bytes(video_bps: u64, audio_bps: u64, duration_ms: u64) -> u64 {
    let secs = duration_ms as f64 / 1000.0;
    ((video_bps + audio_bps) as f64 * secs / 8.0 * CONTAINER_OVERHEAD) as u64
}

fn plan_one(src: &SourceInfo, p: &Preset) -> Plan {
    let mut warnings = Vec::new();
    let src_fps = if src.fps > 1.0 { src.fps } else { 30.0 };

    // Codec: HEVC when available, otherwise H.264 with a higher bitrate.
    let use_hevc = !p.force_avc && src.hevc_encoder;
    let codec = if use_hevc { MIME_HEVC } else { MIME_AVC };
    let codec_factor = if use_hevc { 1.0 } else { 1.5 };

    // Resolution (all math on even coded dimensions).
    let base_w = src.width.max(2) & !1;
    let base_h = src.height.max(2) & !1;
    let (mut w, mut h) = (base_w, base_h);
    let src_long = w.max(h);
    if p.long_edge > 0 {
        if p.upscale {
            if src_long < p.long_edge {
                (w, h) = scale_to_long_edge(w, h, p.long_edge);
            } else {
                warnings.push("Source is already 4K or larger; nothing to upscale.".into());
            }
        } else if src_long > p.long_edge {
            (w, h) = scale_to_long_edge(w, h, p.long_edge);
        }
    }

    // Frame rate.
    let target_fps = if p.fps_cap > 0.0 && src_fps > p.fps_cap + 0.5 {
        p.fps_cap
    } else {
        0.0
    };
    let out_fps = if target_fps > 0.0 {
        target_fps
    } else {
        src_fps
    } as f64;
    // Higher frame rates need less than proportionally more bits.
    let fps_eff = 30.0 * (out_fps / 30.0).powf(0.7);

    // Bitrate from the quality budget.
    let pixels = w as f64 * h as f64;
    let mut bps = (pixels * fps_eff * p.bpp_hevc * codec_factor) as u64;

    // Never inflate: stay below a fraction of the source bitrate.
    let sbps = source_video_bps(src);
    if p.cap_of_source > 0.0 && sbps > 0 {
        let cap = (sbps as f64 * p.cap_of_source) as u64;
        if bps > cap {
            bps = cap;
            if cap < p.min_bps {
                warnings.push("Source is already very compact; savings will be small.".into());
            }
        }
    }
    bps = bps.clamp(p.min_bps, p.max_bps);

    // WhatsApp-style size target.
    if p.whatsapp && src.duration_ms > 0 {
        let secs = src.duration_ms as f64 / 1000.0;
        let budget_bits = WHATSAPP_LIMIT_BYTES as f64 * 0.94 * 8.0 / CONTAINER_OVERHEAD;
        let video_budget = (budget_bits / secs) as i64 - audio_bps(src) as i64;
        if video_budget > p.min_bps as i64 {
            bps = bps.min(video_budget as u64);
        } else {
            bps = p.min_bps;
            warnings.push("This video is too long to fit WhatsApp's 16 MB limit.".into());
        }
    }

    if p.upscale && (w, h) != (base_w, base_h) {
        warnings.push("Upscaling cannot add real detail; the file will usually get larger.".into());
    }
    if src.hdr {
        warnings.push(
            "HDR video: colors may look flatter after compression (8-bit SDR output).".into(),
        );
    }
    if !src.hevc_encoder && !p.force_avc {
        warnings.push("No HEVC encoder on this phone; using H.264 (bigger files).".into());
    }

    let est = est_bytes(bps, audio_bps(src), src.duration_ms);
    let savings_pct = if src.file_size > 0 {
        ((1.0 - est as f64 / src.file_size as f64) * 100.0).round() as i32
    } else {
        0
    };
    if savings_pct < 0 {
        warnings.push("Result may be larger than the original.".into());
    }

    Plan {
        id: p.id.into(),
        name: p.name.into(),
        tagline: p.tagline.into(),
        recommended: p.recommended,
        upscale: p.upscale,
        codec: codec.into(),
        width: w,
        height: h,
        video_bitrate: bps,
        target_fps,
        est_bytes: est,
        savings_pct,
        warnings,
    }
}

/// Build every preset for a source.
pub fn plan_all(src: &SourceInfo) -> Vec<Plan> {
    PRESETS.iter().map(|p| plan_one(src, p)).collect()
}

/// Convenience for JNI: JSON in, JSON out.
pub fn plan_json(src_json: &str) -> Result<String, String> {
    let src: SourceInfo = serde_json::from_str(src_json).map_err(|e| e.to_string())?;
    let set = PlanSet {
        plans: plan_all(&src),
        source: src,
    };
    serde_json::to_string(&set).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn phone_1080p() -> SourceInfo {
        // 60 s of 1080p30 H.264 at 14 Mbps + 128 kbps audio ~ 106 MB.
        SourceInfo {
            width: 1920,
            height: 1080,
            rotation: 0,
            fps: 30.0,
            duration_ms: 60_000,
            video_bitrate: 14_000_000,
            audio_bitrate: 128_000,
            file_size: (14_128_000f64 * 60.0 / 8.0) as u64,
            mime: "video/avc".into(),
            hdr: false,
            has_audio: true,
            hevc_encoder: true,
            h264_encoder: true,
        }
    }

    fn get<'a>(plans: &'a [Plan], id: &str) -> &'a Plan {
        plans.iter().find(|p| p.id == id).unwrap()
    }

    #[test]
    fn six_presets_one_recommended() {
        let plans = plan_all(&phone_1080p());
        assert_eq!(plans.len(), 6);
        assert_eq!(plans.iter().filter(|p| p.recommended).count(), 1);
        assert!(get(&plans, "balanced").recommended);
    }

    #[test]
    fn sizes_are_ordered_and_balanced_is_much_smaller() {
        let src = phone_1080p();
        let plans = plan_all(&src);
        let (tiny, small, bal, high) = (
            get(&plans, "tiny").est_bytes,
            get(&plans, "small").est_bytes,
            get(&plans, "balanced").est_bytes,
            get(&plans, "high").est_bytes,
        );
        assert!(
            tiny < small && small < bal && bal < high,
            "{tiny} {small} {bal} {high}"
        );
        assert!(
            get(&plans, "balanced").savings_pct >= 55,
            "{}",
            get(&plans, "balanced").savings_pct
        );
        assert!(high < src.file_size);
    }

    #[test]
    fn output_dimensions_are_even_and_keep_aspect() {
        let mut src = phone_1080p();
        src.width = 1918;
        src.height = 1078;
        for p in plan_all(&src) {
            assert_eq!(p.width % 2, 0);
            assert_eq!(p.height % 2, 0);
            let a_in = 1918.0 / 1078.0;
            let a_out = p.width as f64 / p.height as f64;
            assert!((a_in - a_out).abs() < 0.01, "{} {a_in} {a_out}", p.id);
        }
    }

    #[test]
    fn portrait_uses_long_edge() {
        let mut src = phone_1080p();
        src.width = 1080;
        src.height = 1920;
        let plans = plan_all(&src);
        let small = get(&plans, "small");
        assert_eq!((small.width, small.height), (720, 1280));
        let up = get(&plans, "upscale4k");
        assert_eq!((up.width, up.height), (2160, 3840));
    }

    #[test]
    fn no_downscale_below_target() {
        let mut src = phone_1080p();
        src.width = 640;
        src.height = 360;
        let plans = plan_all(&src);
        assert_eq!(get(&plans, "balanced").width, 640);
        assert_eq!(get(&plans, "high").height, 360);
    }

    #[test]
    fn already_small_source_is_not_inflated() {
        let mut src = phone_1080p();
        src.video_bitrate = 1_200_000;
        src.file_size = (1_328_000f64 * 60.0 / 8.0) as u64;
        let plans = plan_all(&src);
        let bal = get(&plans, "balanced");
        assert!(
            bal.video_bitrate <= (1_200_000f64 * 0.85) as u64 + 1 || bal.video_bitrate == 600_000
        );
        assert!(bal.est_bytes < src.file_size);
    }

    #[test]
    fn social_prefers_h264_30fps_and_fits_16mb_when_possible() {
        let mut src = phone_1080p();
        src.fps = 60.0;
        src.duration_ms = 45_000;
        src.file_size = 120 * 1024 * 1024;
        src.video_bitrate = 0;
        let plans = plan_all(&src);
        let s = get(&plans, "social");
        assert_eq!(s.codec, MIME_AVC);
        assert_eq!(s.target_fps, 30.0);
        assert!(s.est_bytes <= 16 * 1024 * 1024, "{}", s.est_bytes);
    }

    #[test]
    fn social_warns_when_too_long() {
        let mut src = phone_1080p();
        src.duration_ms = 30 * 60_000;
        src.file_size = 800 * 1024 * 1024;
        src.video_bitrate = 0;
        let s = plan_all(&src)
            .into_iter()
            .find(|p| p.id == "social")
            .unwrap();
        assert!(s.warnings.iter().any(|w| w.contains("16 MB")));
    }

    #[test]
    fn upscale_is_larger_dimensions_and_warns() {
        let src = phone_1080p();
        let plans = plan_all(&src);
        let up = get(&plans, "upscale4k");
        assert_eq!((up.width, up.height), (3840, 2160));
        assert!(up.warnings.iter().any(|w| w.contains("Upscaling")));
    }

    #[test]
    fn falls_back_to_h264_without_hevc_encoder() {
        let mut src = phone_1080p();
        src.hevc_encoder = false;
        let plans = plan_all(&src);
        assert!(plans.iter().all(|p| p.codec == MIME_AVC));
        assert!(get(&plans, "balanced")
            .warnings
            .iter()
            .any(|w| w.contains("HEVC")));
    }

    #[test]
    fn unknown_bitrate_is_derived_from_file_size() {
        let mut src = phone_1080p();
        src.video_bitrate = 0;
        let sbps = source_video_bps(&src);
        assert!((13_000_000..15_000_000).contains(&sbps), "{sbps}");
    }

    #[test]
    fn json_roundtrip() {
        let json = serde_json::to_string(&phone_1080p()).unwrap();
        let out = plan_json(&json).unwrap();
        let set: PlanSet = serde_json::from_str(&out).unwrap();
        assert_eq!(set.plans.len(), 6);
    }
}
