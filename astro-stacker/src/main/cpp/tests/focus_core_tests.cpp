#include "focus/focus_align.h"
#include "focus/focus_session.h"

#include <cassert>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <vector>

namespace {

void box_blur(const astro::RgbImageF32& src, int radius, astro::RgbImageF32& dst) {
    const int w = src.width;
    const int h = src.height;
    dst.allocate(w, h, 0.0f);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            double sr = 0.0, sg = 0.0, sb = 0.0;
            int cnt = 0;
            for (int dy = -radius; dy <= radius; ++dy) {
                const int py = std::clamp(y + dy, 0, h - 1);
                for (int dx = -radius; dx <= radius; ++dx) {
                    const int px = std::clamp(x + dx, 0, w - 1);
                    const size_t i = static_cast<size_t>(py) * w + px;
                    sr += src.r[i];
                    sg += src.g[i];
                    sb += src.b[i];
                    ++cnt;
                }
            }
            const size_t out_i = static_cast<size_t>(y) * w + x;
            dst.r[out_i] = static_cast<float>(sr / cnt);
            dst.g[out_i] = static_cast<float>(sg / cnt);
            dst.b[out_i] = static_cast<float>(sb / cnt);
        }
    }
}

double region_laplacian_energy(const astro::RgbImageF32& img, int x0, int x1, int y0, int y1) {
    double acc = 0.0;
    int cnt = 0;
    for (int y = std::max(1, y0); y < std::min(img.height - 1, y1); ++y) {
        for (int x = std::max(1, x0); x < std::min(img.width - 1, x1); ++x) {
            auto lum = [&](int px, int py) {
                const size_t i = static_cast<size_t>(py) * img.width + px;
                return 0.299 * img.r[i] + 0.587 * img.g[i] + 0.114 * img.b[i];
            };
            const double lap = 4.0 * lum(x, y) - lum(x - 1, y) - lum(x + 1, y) - lum(x, y - 1) - lum(x, y + 1);
            acc += lap * lap;
            ++cnt;
        }
    }
    return cnt > 0 ? (acc / cnt) : 0.0;
}

astro::RgbImageF32 make_textured_scene(int w, int h) {
    astro::RgbImageF32 sharp;
    sharp.allocate(w, h, 0.0f);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const float checker = (((x / 3) + (y / 3)) & 1) ? 0.85f : 0.15f;
            const float ring = 0.5f + 0.4f * std::sin(0.35f * x + 0.22f * y) * std::cos(0.18f * y - 0.12f * x);
            const size_t i = static_cast<size_t>(y) * w + x;
            sharp.r[i] = std::clamp(0.6f * checker + 0.4f * ring, 0.0f, 1.0f);
            sharp.g[i] = std::clamp(0.5f * checker + 0.5f * (1.0f - ring), 0.0f, 1.0f);
            sharp.b[i] = std::clamp(0.3f + 0.5f * checker, 0.0f, 1.0f);
        }
    }
    return sharp;
}

void test_multi_plane_fusion() {
    constexpr int W = 195;  // Odd width to verify odd-dimension pyramid symmetry
    constexpr int H = 131;  // Odd height
    const astro::RgbImageF32 sharp = make_textured_scene(W, H);
    astro::RgbImageF32 blurred;
    box_blur(sharp, 4, blurred);

    focus::FocusConfig cfg;
    cfg.align_enabled = false;
    cfg.pyramid_levels = 4;
    focus::FocusStackSession session(cfg);

    const int third = W / 3;
    for (int f = 0; f < 3; ++f) {
        astro::RgbImageF32 plane = blurred;
        const int sx0 = f * third;
        const int sx1 = (f == 2) ? W : (f + 1) * third;
        for (int y = 0; y < H; ++y) {
            for (int x = sx0; x < sx1; ++x) {
                const size_t i = static_cast<size_t>(y) * W + x;
                plane.r[i] = sharp.r[i];
                plane.g[i] = sharp.g[i];
                plane.b[i] = sharp.b[i];
            }
        }
        const auto res = session.add_frame_rgb_f32(plane, "plane_" + std::to_string(f));
        assert(res.accepted);
    }

    const std::string tiff_path = "/tmp/focus_test_out.tif";
    const auto summary = session.export_tiff16(tiff_path);
    assert(summary.success);
    assert(summary.accepted_frames == 3);

    // Check fused preview recovers high gradient energy in all three thirds.
    int out_w = 0, out_h = 0;
    std::vector<uint8_t> rgba;
    const bool ok = session.render_preview_rgba8(W, focus::FocusViewMode::Fused, out_w, out_h, rgba);
    assert(ok && out_w == W && out_h == H);

    astro::RgbImageF32 fused;
    fused.allocate(W, H, 0.0f);
    for (size_t i = 0; i < fused.pixel_count(); ++i) {
        fused.r[i] = rgba[i * 4u + 0] / 255.0f;
        fused.g[i] = rgba[i * 4u + 1] / 255.0f;
        fused.b[i] = rgba[i * 4u + 2] / 255.0f;
    }

    const double ref_e0 = region_laplacian_energy(sharp, 6, third - 6, 6, H - 6);
    const double ref_e1 = region_laplacian_energy(sharp, third + 6, 2 * third - 6, 6, H - 6);
    const double ref_e2 = region_laplacian_energy(sharp, 2 * third + 6, W - 6, 6, H - 6);

    const double fus_e0 = region_laplacian_energy(fused, 6, third - 6, 6, H - 6);
    const double fus_e1 = region_laplacian_energy(fused, third + 6, 2 * third - 6, 6, H - 6);
    const double fus_e2 = region_laplacian_energy(fused, 2 * third + 6, W - 6, 6, H - 6);

    assert(fus_e0 > 0.70 * ref_e0);
    assert(fus_e1 > 0.70 * ref_e1);
    assert(fus_e2 > 0.70 * ref_e2);

    // Check depth map separates left (warm/red), mid (green), right (blue).
    std::vector<uint8_t> depth_rgba;
    const bool dok = session.render_preview_rgba8(W, focus::FocusViewMode::DepthMap, out_w, out_h, depth_rgba);
    assert(dok);
    const size_t left_i = (static_cast<size_t>(H / 2) * W + (third / 2)) * 4u;
    const size_t right_i = (static_cast<size_t>(H / 2) * W + (2 * third + third / 2)) * 4u;
    assert(depth_rgba[left_i + 0] > depth_rgba[left_i + 2]);    // Red > Blue for frame 0
    assert(depth_rgba[right_i + 2] > depth_rgba[right_i + 0]);  // Blue > Red for frame 2

    // Verify valid 16-bit TIFF header
    std::ifstream tif(tiff_path, std::ios::binary);
    assert(tif.good());
    uint8_t hdr[4] = {};
    tif.read(reinterpret_cast<char*>(hdr), 4);
    assert(hdr[0] == 'I' && hdr[1] == 'I' && hdr[2] == 42 && hdr[3] == 0);
    std::remove(tiff_path.c_str());
    std::cout << "[PASS] test_multi_plane_fusion\n";
}

void test_breathing_alignment() {
    constexpr int W = 240;
    constexpr int H = 180;
    const astro::RgbImageF32 ref = make_textured_scene(W, H);

    // Apply synthetic focus breathing transform: xs = cx + 1.03 * dx + 4.0, ys = cy + 1.03 * dy - 3.0
    // Meaning frame 1 is sampled at (cx + s*dx + tx, cy + s*dy + ty) -> inverse warp generates cur.
    // Specifically: if I_cur(xs, ys) = I_ref(x, y), then xs = cx + s*dx + tx => I_cur matches ref under (s, tx, ty).
    astro::RgbImageF32 cur;
    cur.allocate(W, H, 0.0f);
    const double cx = (W - 1) * 0.5;
    const double cy = (H - 1) * 0.5;
    const double true_s = 1.03;
    const double true_tx = 4.0;
    const double true_ty = -3.0;

    for (int y = 0; y < H; ++y) {
        for (int x = 0; x < W; ++x) {
            // Forward map xs = cx + true_s * (xr - cx) + true_tx => xr = cx + (x - cx - true_tx) / true_s
            const double xr = std::clamp(cx + (x - cx - true_tx) / true_s, 0.0, static_cast<double>(W - 1));
            const double yr = std::clamp(cy + (y - cy - true_ty) / true_s, 0.0, static_cast<double>(H - 1));
            const int ix0 = static_cast<int>(std::floor(xr));
            const int iy0 = static_cast<int>(std::floor(yr));
            const int ix1 = std::min(W - 1, ix0 + 1);
            const int iy1 = std::min(H - 1, iy0 + 1);
            const float fx = static_cast<float>(xr - ix0);
            const float fy = static_cast<float>(yr - iy0);
            auto sample = [&](const std::vector<float>& ch) {
                return (1 - fx) * (1 - fy) * ch[static_cast<size_t>(iy0) * W + ix0] +
                       fx * (1 - fy) * ch[static_cast<size_t>(iy0) * W + ix1] +
                       (1 - fx) * fy * ch[static_cast<size_t>(iy1) * W + ix0] +
                       fx * fy * ch[static_cast<size_t>(iy1) * W + ix1];
            };
            const size_t idx = static_cast<size_t>(y) * W + x;
            cur.r[idx] = sample(ref.r);
            cur.g[idx] = sample(ref.g);
            cur.b[idx] = sample(ref.b);
        }
    }

    std::vector<float> ref_y, cur_y;
    focus::rgb_to_luma(ref, ref_y);
    focus::rgb_to_luma(cur, cur_y);

    const auto tf = focus::estimate_breathing_transform(ref_y, cur_y, W, H);
    std::cout << "Estimated transform: s=" << tf.scale << " tx=" << tf.tx
              << " ty=" << tf.ty << " ncc=" << tf.ncc << "\n";
    assert(tf.success);
    assert(std::abs(tf.scale - true_s) < 0.005);
    assert(std::abs(tf.tx - true_tx) < 0.8);
    assert(std::abs(tf.ty - true_ty) < 0.8);
    assert(tf.ncc > 0.90);

    astro::RgbImageF32 aligned;
    focus::warp_rgb_breathing(cur, tf, aligned);
    assert(aligned.width == W && aligned.height == H);
    std::cout << "[PASS] test_breathing_alignment\n";
}

}  // namespace

int main() {
    test_multi_plane_fusion();
    test_breathing_alignment();
    return 0;
}
