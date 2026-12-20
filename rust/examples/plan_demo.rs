//! Prints the preset plan for a sample phone video: `cargo run --example plan_demo`
use videocompressor_core::planner::{plan_all, SourceInfo};

fn main() {
    let src = SourceInfo {
        width: 1920,
        height: 1080,
        fps: 30.0,
        duration_ms: 60_000,
        video_bitrate: 13_000_000,
        audio_bitrate: 128_000,
        file_size: 100 * 1024 * 1024,
        mime: "video/avc".into(),
        has_audio: true,
        hevc_encoder: true,
        h264_encoder: true,
        ..Default::default()
    };
    println!(
        "source: 1080p30, 60 s, {:.0} MB",
        src.file_size as f64 / 1048576.0
    );
    for p in plan_all(&src) {
        println!(
            "{:<18} {:>4}x{:<4} {:>6.2} Mbps {:<10} ~{:>5.1} MB ({}% smaller) {}",
            p.name,
            p.width,
            p.height,
            p.video_bitrate as f64 / 1e6,
            p.codec,
            p.est_bytes as f64 / 1048576.0,
            p.savings_pct,
            p.warnings.join(" | ")
        );
    }
}
