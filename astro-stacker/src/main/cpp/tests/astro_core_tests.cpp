#include "core/calibration.h"
#include "core/demosaic.h"
#include "core/io_formats.h"
#include "core/raw_decoder.h"
#include "core/registration.h"
#include "core/star_detect.h"
#include "core/stacker.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <random>
#include <string>
#include <vector>

namespace {

#define CHECK(cond)                                                                      \
    do {                                                                                 \
        if (!(cond)) {                                                                   \
            std::cerr << "FAIL [" << __func__ << ":" << __LINE__ << "] " #cond << "\n";  \
            return false;                                                                \
        }                                                                                \
    } while (0)

bool test_libraw_linkage() {
    const std::string ver = astro::libraw_version_string();
    std::cout << "  LibRaw version: " << ver << "\n";
    CHECK(ver.find("0.21.5") != std::string::npos);

    astro::BayerImageU16 out;
    astro::RawMetadata meta;
    std::string err;
    const bool ok = astro::decode_raw_bayer("/tmp/definitely_missing_test_file.nef", out, meta, err);
    CHECK(!ok);
    CHECK(!err.empty());
    return true;
}

bool test_calibration_bayer() {
    constexpr int w = 128;
    constexpr int h = 96;
    constexpr float kBias = 600.0f;
    constexpr float kDarkCurrent = 45.0f;
    constexpr float kLightSignal = 2000.0f;

    std::mt19937 rng(1001);
    std::normal_distribution<float> noise(0.0f, 3.0f);

    // 1. Build Master Bias from 8 synthetic bias frames
    std::vector<astro::BayerImageU16> bias_frames(8);
    for (int f = 0; f < 8; ++f) {
        bias_frames[f].allocate(w, h, astro::BayerPattern::RGGB, 16383);
        for (int i = 0; i < w * h; ++i) {
            float v = kBias + noise(rng);
            if (f == 3 && i == 100) v += 5000.0f;  // cosmic ray outlier
            bias_frames[f].data[i] = static_cast<uint16_t>(std::clamp(std::lround(v), 0L, 16383L));
        }
    }
    astro::BayerImageF32 master_bias;
    std::string err;
    CHECK(astro::build_master_bayer_sigma(
        8,
        [&](int idx, astro::BayerImageU16& out, std::string&) {
            out = bias_frames[static_cast<size_t>(idx)];
            return true;
        },
        nullptr, 2.5f, master_bias, err));
    CHECK(std::abs(master_bias.data[100] - kBias) < 15.0f);

    // 2. Build Master Dark from 8 synthetic dark frames with 3 hot pixels
    std::vector<astro::BayerImageU16> dark_frames(8);
    const std::vector<std::pair<int, int>> hot_coords = {{30, 30}, {60, 40}, {80, 50}};
    for (int f = 0; f < 8; ++f) {
        dark_frames[f].allocate(w, h, astro::BayerPattern::RGGB, 16383);
        for (int r = 0; r < h; ++r) {
            for (int c = 0; c < w; ++c) {
                float v = kBias + kDarkCurrent + noise(rng);
                for (auto [hx, hy] : hot_coords) {
                    if (c == hx && r == hy) v += 4500.0f;
                }
                dark_frames[f].data[r * w + c] =
                    static_cast<uint16_t>(std::clamp(std::lround(v), 0L, 16383L));
            }
        }
    }
    astro::BayerImageF32 master_dark;
    CHECK(astro::build_master_bayer_sigma(
        8,
        [&](int idx, astro::BayerImageU16& out, std::string&) {
            out = dark_frames[static_cast<size_t>(idx)];
            return true;
        },
        nullptr, 2.5f, master_dark, err));

    auto bad_pixels = astro::detect_bad_pixels(master_dark, 5.0f);
    CHECK(bad_pixels.size() == hot_coords.size());

    // 3. Build color-tinted, vignetted Master Flat
    auto vignette = [&](int c, int r) -> float {
        const float dx = (c - w * 0.5f) / (w * 0.5f);
        const float dy = (r - h * 0.5f) / (h * 0.5f);
        return std::max(0.5f, 1.0f - 0.25f * (dx * dx + dy * dy));
    };
    const float tint[3] = {1.30f, 1.00f, 0.75f};  // Strong color cast in flat lamp

    std::vector<astro::BayerImageU16> flat_frames(8);
    for (int f = 0; f < 8; ++f) {
        flat_frames[f].allocate(w, h, astro::BayerPattern::RGGB, 16383);
        for (int r = 0; r < h; ++r) {
            for (int c = 0; c < w; ++c) {
                const int col = astro::bayer_color_at(astro::BayerPattern::RGGB, r, c);
                float v = kBias + 6000.0f * tint[col] * vignette(c, r) + noise(rng);
                flat_frames[f].data[r * w + c] =
                    static_cast<uint16_t>(std::clamp(std::lround(v), 0L, 16383L));
            }
        }
    }
    astro::BayerImageF32 master_flat;
    CHECK(astro::build_master_bayer_sigma(
        8,
        [&](int idx, astro::BayerImageU16& out, std::string&) {
            out = flat_frames[static_cast<size_t>(idx)];
            return true;
        },
        &master_bias, 2.5f, master_flat, err));
    astro::normalize_master_flat_per_channel(master_flat);

    // Verify per-channel normalization neutralized the flat tint
    const float center_r = master_flat.data[(h / 2) * w + (w / 2)];      // (even, even) = R
    const float center_b = master_flat.data[(h / 2 + 1) * w + (w / 2 + 1)];  // (odd, odd) = B
    CHECK(std::abs(center_r - center_b) < 0.05f);

    // 4. Calibrate a light frame with uniform signal + vignetting + hot pixels
    astro::BayerImageU16 light;
    light.allocate(w, h, astro::BayerPattern::RGGB, 16383);
    for (int r = 0; r < h; ++r) {
        for (int c = 0; c < w; ++c) {
            float v = kBias + kDarkCurrent + kLightSignal * vignette(c, r) + noise(rng);
            for (auto [hx, hy] : hot_coords) {
                if (c == hx && r == hy) v += 4500.0f;
            }
            light.data[r * w + c] = static_cast<uint16_t>(std::clamp(std::lround(v), 0L, 16383L));
        }
    }

    astro::MasterCalibration cal;
    cal.master_bias = master_bias;
    cal.master_dark = master_dark;
    cal.master_flat_norm = master_flat;
    cal.bad_pixels = bad_pixels;

    astro::BayerImageF32 calibrated;
    CHECK(astro::calibrate_light_bayer(light, cal, calibrated, err, 2));

    // Check uniformity of recovered signal across center and corner (vignetting removed!)
    const float corner_val = calibrated.data[8 * w + 8];
    const float center_val = calibrated.data[(h / 2) * w + (w / 2)];
    CHECK(std::abs(corner_val - center_val) < 120.0f);

    // Check hot pixels were repaired cleanly
    for (auto [hx, hy] : hot_coords) {
        const float repaired = calibrated.data[hy * w + hx];
        CHECK(std::abs(repaired - center_val) < 120.0f);
    }

    // 5. Verify signed float32 preservation (negative noise values must NOT be clamped to 0)
    astro::BayerImageU16 dark_sky;
    dark_sky.allocate(w, h, astro::BayerPattern::RGGB, 16383);
    int neg_count = 0;
    for (int i = 0; i < w * h; ++i) {
        float v = kBias + kDarkCurrent + noise(rng);  // zero sky signal -> half negative!
        dark_sky.data[i] = static_cast<uint16_t>(std::clamp(std::lround(v), 0L, 16383L));
    }
    astro::BayerImageF32 cal_zero;
    CHECK(astro::calibrate_light_bayer(dark_sky, cal, cal_zero, err, 2));
    for (float v : cal_zero.data) {
        if (v < 0.0f) ++neg_count;
    }
    CHECK(neg_count > (w * h) / 4);
    return true;
}

bool test_demosaic() {
    constexpr int w = 64;
    constexpr int h = 64;
    const astro::BayerPattern patterns[4] = {
        astro::BayerPattern::RGGB,
        astro::BayerPattern::BGGR,
        astro::BayerPattern::GRBG,
        astro::BayerPattern::GBRG,
    };

    for (auto pat : patterns) {
        astro::BayerImageF32 bayer;
        bayer.allocate(w, h, pat);
        const float target[3] = {120.0f, 350.0f, 80.0f};
        for (int r = 0; r < h; ++r) {
            for (int c = 0; c < w; ++c) {
                bayer.data[r * w + c] = target[astro::bayer_color_at(pat, r, c)];
            }
        }

        astro::RgbImageF32 mhc;
        astro::demosaic_mhc(bayer, mhc, 2);
        CHECK(mhc.width == w && mhc.height == h);
        const size_t mid = (h / 2) * w + (w / 2);
        CHECK(std::abs(mhc.r[mid] - target[0]) < 1e-2f);
        CHECK(std::abs(mhc.g[mid] - target[1]) < 1e-2f);
        CHECK(std::abs(mhc.b[mid] - target[2]) < 1e-2f);

        astro::RgbImageF32 bin2;
        astro::demosaic_superpixel_bin2(bayer, bin2, 2);
        CHECK(bin2.width == w / 2 && bin2.height == h / 2);
        const size_t mid2 = (h / 4) * (w / 2) + (w / 4);
        CHECK(std::abs(bin2.r[mid2] - target[0]) < 1e-2f);
        CHECK(std::abs(bin2.g[mid2] - target[1]) < 1e-2f);
        CHECK(std::abs(bin2.b[mid2] - target[2]) < 1e-2f);
    }
    return true;
}

struct SyntheticStar {
    double x, y, amp, sigma;
};

std::vector<SyntheticStar> generate_star_field(int w, int h, int count, uint32_t seed) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> ux(40.0, w - 40.0);
    std::uniform_real_distribution<double> uy(40.0, h - 40.0);
    std::uniform_real_distribution<double> uamp(1800.0, 9000.0);
    std::uniform_real_distribution<double> usig(1.35, 1.85);

    std::vector<SyntheticStar> stars;
    while (static_cast<int>(stars.size()) < count) {
        double x = ux(rng);
        double y = uy(rng);
        bool too_close = false;
        for (const auto& s : stars) {
            if ((x - s.x) * (x - s.x) + (y - s.y) * (y - s.y) < 18.0 * 18.0) {
                too_close = true;
                break;
            }
        }
        if (!too_close) {
            stars.push_back(SyntheticStar{x, y, uamp(rng), usig(rng)});
        }
    }
    return stars;
}

void render_star_field_bayer(const std::vector<SyntheticStar>& stars,
                             const astro::Affine2D& ref_to_frame,
                             int w,
                             int h,
                             float bg_r,
                             float bg_g,
                             float bg_b,
                             float noise_std,
                             uint32_t seed,
                             astro::BayerImageU16& out) {
    out.allocate(w, h, astro::BayerPattern::RGGB, 16383);
    std::mt19937 rng(seed);
    std::normal_distribution<float> gnoise(0.0f, noise_std);

    const float bg[3] = {bg_r, bg_g, bg_b};
    for (int r = 0; r < h; ++r) {
        for (int c = 0; c < w; ++c) {
            const int col = astro::bayer_color_at(astro::BayerPattern::RGGB, r, c);
            const float val = bg[col] + gnoise(rng);
            out.data[r * w + c] = static_cast<uint16_t>(std::clamp(std::lround(val), 0L, 16383L));
        }
    }

    for (const auto& s : stars) {
        double fx = 0.0, fy = 0.0;
        ref_to_frame.apply(s.x, s.y, fx, fy);
        const int x0 = std::max(0, static_cast<int>(std::floor(fx - 8.0)));
        const int x1 = std::min(w - 1, static_cast<int>(std::ceil(fx + 8.0)));
        const int y0 = std::max(0, static_cast<int>(std::floor(fy - 8.0)));
        const int y1 = std::min(h - 1, static_cast<int>(std::ceil(fy + 8.0)));
        const double inv_2s2 = 1.0 / (2.0 * s.sigma * s.sigma);

        for (int r = y0; r <= y1; ++r) {
            for (int c = x0; c <= x1; ++c) {
                const double dx = c - fx;
                const double dy = r - fy;
                const double g = s.amp * std::exp(-(dx * dx + dy * dy) * inv_2s2);
                const float cur = static_cast<float>(out.data[r * w + c]) + static_cast<float>(g);
                out.data[r * w + c] = static_cast<uint16_t>(std::clamp(std::lround(cur), 0L, 16383L));
            }
        }
    }
}

astro::Affine2D make_similarity(double dx, double dy, double angle_deg, double scale) {
    const double rad = angle_deg * 3.14159265358979323846 / 180.0;
    const double c = scale * std::cos(rad);
    const double s = scale * std::sin(rad);
    astro::Affine2D aff;
    aff.a00 = c;
    aff.a01 = -s;
    aff.tx = dx;
    aff.a10 = s;
    aff.a11 = c;
    aff.ty = dy;
    return aff;
}

bool test_star_detect_and_registration() {
    constexpr int w = 640;
    constexpr int h = 480;
    const auto stars = generate_star_field(w, h, 45, 77);

    // Reference frame
    astro::BayerImageU16 ref_bayer;
    render_star_field_bayer(stars, astro::Affine2D{}, w, h, 300.0f, 300.0f, 300.0f, 6.0f, 101, ref_bayer);
    astro::BayerImageF32 ref_f32;
    std::string err;
    CHECK(astro::calibrate_light_bayer(ref_bayer, astro::MasterCalibration{}, ref_f32, err, 2));
    astro::RgbImageF32 ref_rgb;
    astro::demosaic_mhc(ref_f32, ref_rgb, 2);

    std::vector<astro::Star> ref_detected;
    astro::FrameQuality ref_q;
    astro::detect_stars(ref_rgb, 100, 15000.0f, ref_detected, ref_q, 2);
    std::cout << "  Detected ref stars: " << ref_detected.size()
              << ", median FWHM: " << ref_q.median_fwhm
              << ", median ecc: " << ref_q.median_eccentricity << "\n";
    CHECK(ref_detected.size() >= 35);
    CHECK(ref_q.median_fwhm > 2.0f && ref_q.median_fwhm < 6.0f);
    CHECK(ref_q.median_eccentricity < 0.35f);

    // Transformed frame: known frame->ref transform, so ref->frame is its inverse
    const astro::Affine2D frame_to_ref = make_similarity(14.3, -9.7, 3.2, 1.002);
    astro::Affine2D ref_to_frame;
    CHECK(frame_to_ref.invert(ref_to_frame));

    astro::BayerImageU16 frm_bayer;
    render_star_field_bayer(stars, ref_to_frame, w, h, 300.0f, 300.0f, 300.0f, 6.0f, 202, frm_bayer);
    astro::BayerImageF32 frm_f32;
    CHECK(astro::calibrate_light_bayer(frm_bayer, astro::MasterCalibration{}, frm_f32, err, 2));
    astro::RgbImageF32 frm_rgb;
    astro::demosaic_mhc(frm_f32, frm_rgb, 2);

    std::vector<astro::Star> frm_detected;
    astro::FrameQuality frm_q;
    astro::detect_stars(frm_rgb, 100, 15000.0f, frm_detected, frm_q, 2);
    CHECK(frm_detected.size() >= 35);

    astro::StackConfig cfg;
    const astro::FrameRegistration reg = astro::register_stars_affine(ref_detected, frm_detected, cfg);
    std::cout << "  Registration inliers: " << reg.inlier_count
              << ", RMS: " << reg.rms_error_px << " px\n";
    CHECK(reg.success);
    CHECK(reg.inlier_count >= 25);
    CHECK(reg.rms_error_px < 0.25f);
    CHECK(std::abs(reg.to_ref.tx - 14.3) < 0.5);
    CHECK(std::abs(reg.to_ref.ty - (-9.7)) < 0.5);
    return true;
}

bool test_two_pass_sigma_stacking() {
    constexpr int w = 480;
    constexpr int h = 360;
    constexpr int num_frames = 15;
    const auto stars = generate_star_field(w, h, 40, 999);

    astro::StackConfig cfg;
    cfg.kappa_sigma = 2.5f;
    cfg.min_stars = 8;
    cfg.max_threads = 2;

    astro::DeepSkyStackSession session(cfg);
    std::vector<astro::BayerImageU16> frames(num_frames);

    // Track single-frame background std on frame 0 for SNR check
    for (int i = 0; i < num_frames; ++i) {
        const double dx = (i == 0 || i == 7) ? 0.0 : (i - 7) * 1.1;
        const double dy = (i == 0 || i == 7) ? 0.0 : ((i % 5) - 2) * 0.9;
        const double angle = (i == 0 || i == 7) ? 0.0 : (i - 7) * 0.35;
        const astro::Affine2D frame_to_ref = make_similarity(dx, dy, angle, 1.0);
        astro::Affine2D ref_to_frame;
        CHECK(frame_to_ref.invert(ref_to_frame));

        const float bg_shift = static_cast<float>(i) * 18.0f;
        render_star_field_bayer(
            stars, ref_to_frame, w, h,
            400.0f + bg_shift, 420.0f + bg_shift * 1.1f, 380.0f + bg_shift * 0.9f,
            18.0f, static_cast<uint32_t>(5000 + i), frames[static_cast<size_t>(i)]);

        // Inject a bright +15000 diagonal satellite streak in frame #7
        if (i == 7) {
            for (int x = 40; x < w - 40; ++x) {
                const int y_center = h / 2 + (x - w / 2) / 3;
                for (int dy_s = -1; dy_s <= 1; ++dy_s) {
                    const int yy = y_center + dy_s;
                    if (yy >= 0 && yy < h) {
                        frames[7].data[yy * w + x] = 16000;
                    }
                }
            }
        }

        const auto res = session.add_light_bayer(
            frames[static_cast<size_t>(i)], "frame_" + std::to_string(i));
        CHECK(res.accepted);
    }

    CHECK(session.accepted_count() == num_frames);

    astro::RgbImageF32 stacked;
    std::string err;
    CHECK(session.finalize_sigma_clipped(
        stacked,
        [&](int idx, astro::BayerImageU16& out, std::string&) {
            out = frames[static_cast<size_t>(idx)];
            return true;
        },
        err));

    // Verify satellite streak along y ~ h/2 + (x - w/2)/3 (far from stars) was rejected!
    // Frame 7 had identity transform (dx=0, dy=0, angle=0) because i - 7 == 0!
    // Check pixels in the streak band that are > 15px from any star.
    float max_streak_excess = 0.0f;
    int checked_streak_pts = 0;
    for (int x = 60; x < w - 60; ++x) {
        const int y = h / 2 + (x - w / 2) / 3;
        bool near_star = false;
        for (const auto& s : stars) {
            if ((x - s.x) * (x - s.x) + (y - s.y) * (y - s.y) < 16.0 * 16.0) {
                near_star = true;
                break;
            }
        }
        if (!near_star) {
            max_streak_excess = std::max(max_streak_excess, std::abs(stacked.g[y * w + x] - 420.0f));
            ++checked_streak_pts;
        }
    }
    std::cout << "  Checked streak points: " << checked_streak_pts
              << ", max excess over bg (420): " << max_streak_excess << "\n";
    CHECK(checked_streak_pts > 100);
    // Without sigma rejection, +15580 / 15 = +1038 excess! With rejection, < 60.
    CHECK(max_streak_excess < 60.0f);

    // Verify background noise dropped significantly (> 2.5x vs single frame's ~18 ADU)
    std::vector<float> bg_vals;
    for (int y = 60; y < h - 60; y += 4) {
        for (int x = 60; x < w - 60; x += 4) {
            bool near_star = false;
            for (const auto& s : stars) {
                if ((x - s.x) * (x - s.x) + (y - s.y) * (y - s.y) < 16.0 * 16.0) {
                    near_star = true;
                    break;
                }
            }
            if (!near_star) {
                bg_vals.push_back(stacked.g[y * w + x]);
            }
        }
    }
    double sum = 0.0, sum2 = 0.0;
    for (float v : bg_vals) {
        sum += v;
        sum2 += static_cast<double>(v) * static_cast<double>(v);
    }
    const double mean_bg = sum / static_cast<double>(bg_vals.size());
    const double var_bg = std::max(0.0, sum2 / static_cast<double>(bg_vals.size()) - mean_bg * mean_bg);
    const double std_bg = std::sqrt(var_bg);
    std::cout << "  Stacked background mean: " << mean_bg << ", std: " << std_bg << "\n";
    CHECK(std_bg < 18.0 / 2.5);
    return true;
}

bool test_fits_tiff_and_mtf_preview() {
    namespace fs = std::filesystem;
    const fs::path tmp_dir = fs::temp_directory_path();
    const std::string bayer_fits = (tmp_dir / "astro_test_bayer.fits").string();
    const std::string rgb_fits = (tmp_dir / "astro_test_rgb.fits").string();
    const std::string rgb_tiff = (tmp_dir / "astro_test_rgb.tif").string();

    // Bayer FITS round-trip
    astro::BayerImageF32 b_in;
    b_in.allocate(64, 48, astro::BayerPattern::GBRG);
    for (size_t i = 0; i < b_in.data.size(); ++i) {
        b_in.data[i] = static_cast<float>(i) * 0.25f - 10.5f;
    }
    std::string err;
    CHECK(astro::write_fits_bayer_f32(bayer_fits, b_in, err));
    CHECK(fs::file_size(bayer_fits) % 2880 == 0);

    astro::BayerImageF32 b_out;
    CHECK(astro::read_fits_bayer_f32(bayer_fits, b_out, err));
    CHECK(b_out.width == b_in.width && b_out.height == b_in.height);
    CHECK(b_out.pattern == astro::BayerPattern::GBRG);
    CHECK(std::abs(b_out.data[0] - b_in.data[0]) < 1e-6f);
    CHECK(std::abs(b_out.data.back() - b_in.data.back()) < 1e-6f);

    // RGB FITS round-trip
    astro::RgbImageF32 rgb_in;
    rgb_in.allocate(120, 80);
    for (int y = 0; y < 80; ++y) {
        for (int x = 0; x < 120; ++x) {
            const size_t i = static_cast<size_t>(y) * 120 + static_cast<size_t>(x);
            const float dx = x - 60.0f;
            const float dy = y - 40.0f;
            const float star = 4000.0f * std::exp(-(dx * dx + dy * dy) / 18.0f);
            rgb_in.r[i] = 100.0f + ((x + y) % 7) * 2.0f + star;
            rgb_in.g[i] = 120.0f + ((x * 3 + y) % 5) * 2.0f + star;
            rgb_in.b[i] = 90.0f + ((x + y * 2) % 9) * 2.0f + star;
        }
    }
    CHECK(astro::write_fits_rgb_f32(rgb_fits, rgb_in, err));
    CHECK(fs::file_size(rgb_fits) % 2880 == 0);

    astro::RgbImageF32 rgb_out;
    CHECK(astro::read_fits_rgb_f32(rgb_fits, rgb_out, err));
    CHECK(rgb_out.width == 120 && rgb_out.height == 80);
    CHECK(std::abs(rgb_out.r[40 * 120 + 60] - rgb_in.r[40 * 120 + 60]) < 1e-4f);
    CHECK(std::abs(rgb_out.b[10] - rgb_in.b[10]) < 1e-4f);

    // 16-bit TIFF export
    CHECK(astro::write_tiff_rgb16(rgb_tiff, rgb_in, false, err));
    const size_t expected_tiff_size = 152u + 120u * 80u * 6u;
    CHECK(fs::file_size(rgb_tiff) == expected_tiff_size);
    std::ifstream tin(rgb_tiff, std::ios::binary);
    char magic[4] = {0};
    tin.read(magic, 4);
    CHECK(magic[0] == 'I' && magic[1] == 'I' && magic[2] == 42 && magic[3] == 0);

    // MTF RGBA8 preview
    int pw = 0, ph = 0;
    std::vector<uint8_t> rgba;
    astro::compute_mtf_stretch_rgba8(rgb_in, 60, pw, ph, rgba);
    CHECK(pw == 60 && ph == 40);
    CHECK(rgba.size() == 60u * 40u * 4u);
    uint8_t min_g = 255, max_g = 0;
    for (size_t i = 0; i < 60u * 40u; ++i) {
        min_g = std::min(min_g, rgba[i * 4 + 1]);
        max_g = std::max(max_g, rgba[i * 4 + 1]);
    }
    CHECK(max_g > min_g + 100);

    std::error_code ec;
    fs::remove(bayer_fits, ec);
    fs::remove(rgb_fits, ec);
    fs::remove(rgb_tiff, ec);
    return true;
}

}  // namespace

int main() {
    struct TestCase {
        const char* name;
        bool (*fn)();
    };
    const TestCase tests[] = {
        {"test_libraw_linkage", test_libraw_linkage},
        {"test_calibration_bayer", test_calibration_bayer},
        {"test_demosaic", test_demosaic},
        {"test_star_detect_and_registration", test_star_detect_and_registration},
        {"test_two_pass_sigma_stacking", test_two_pass_sigma_stacking},
        {"test_fits_tiff_and_mtf_preview", test_fits_tiff_and_mtf_preview},
    };

    int passed = 0;
    const int total = static_cast<int>(sizeof(tests) / sizeof(tests[0]));
    for (const auto& t : tests) {
        std::cout << "[RUN ] " << t.name << "\n";
        if (t.fn()) {
            std::cout << "[PASS] " << t.name << "\n";
            ++passed;
        } else {
            std::cout << "[FAIL] " << t.name << "\n";
        }
    }
    std::cout << passed << "/" << total << " tests passed\n";
    return (passed == total) ? 0 : 1;
}
