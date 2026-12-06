#include "core/stacker.h"

#include "core/demosaic.h"
#include "core/io_formats.h"
#include "core/raw_decoder.h"
#include "core/registration.h"
#include "core/star_detect.h"
#include "core/stats.h"
#include <algorithm>
#include <cmath>
#include <limits>
#include <utility>

namespace astro {

DeepSkyStackSession::DeepSkyStackSession(const StackConfig& cfg) : cfg_(cfg) {}

bool DeepSkyStackSession::load_calibration_files(const std::string& master_dark_fits,
                                                 const std::string& master_flat_fits,
                                                 const std::string& master_bias_fits,
                                                 std::string& err) {
    MasterCalibration new_cal;
    if (!master_bias_fits.empty()) {
        BayerImageF32 bias;
        if (!read_fits_bayer_f32(master_bias_fits, bias, err)) {
            return false;
        }
        new_cal.master_bias = std::move(bias);
    }
    if (!master_dark_fits.empty()) {
        BayerImageF32 dark;
        if (!read_fits_bayer_f32(master_dark_fits, dark, err)) {
            return false;
        }
        new_cal.bad_pixels = detect_bad_pixels(dark, 5.0f);
        new_cal.master_dark = std::move(dark);
    }
    if (!master_flat_fits.empty()) {
        BayerImageF32 flat;
        if (!read_fits_bayer_f32(master_flat_fits, flat, err)) {
            return false;
        }
        normalize_master_flat_per_channel(flat);
        new_cal.master_flat_norm = std::move(flat);
    }
    cal_ = std::move(new_cal);
    return true;
}

void DeepSkyStackSession::set_calibration(MasterCalibration cal) {
    cal_ = std::move(cal);
}

int DeepSkyStackSession::accepted_count() const {
    int cnt = 0;
    for (const auto& e : manifest_) {
        if (e.accepted) ++cnt;
    }
    return cnt;
}

AlignmentMode DeepSkyStackSession::resolved_alignment_mode() const {
    if (cfg_.alignment_mode != AlignmentMode::Auto) {
        return cfg_.alignment_mode;
    }
    return (cfg_.stack_mode == StackMode::Normal)
               ? AlignmentMode::ImagePyramid
               : AlignmentMode::StarAffine;
}

void DeepSkyStackSession::apply_camera_wb_if_enabled(const BayerImageU16& raw_bayer,
                                                       RgbImageF32& rgb) const {
    if (cfg_.stack_mode != StackMode::Normal && !cfg_.apply_white_balance) {
        return;
    }
    const float* wb = raw_bayer.wb_multipliers;
    const float wb_g = (wb[3] > 0.0f) ? 0.5f * (wb[1] + wb[3]) : wb[1];
    if (wb_g <= 0.0f || wb[0] <= 0.0f || wb[2] <= 0.0f) {
        return;
    }
    const float r_gain = wb[0] / wb_g;
    const float b_gain = wb[2] / wb_g;
    if (std::abs(r_gain - 1.0f) < 1e-5f && std::abs(b_gain - 1.0f) < 1e-5f) {
        return;
    }
    const size_t n = rgb.pixel_count();
    for (size_t i = 0; i < n; ++i) {
        rgb.r[i] *= r_gain;
        rgb.b[i] *= b_gain;
    }
}

bool DeepSkyStackSession::set_frame_accepted(int frame_index, bool accepted) {
    if (frame_index < 0 || static_cast<size_t>(frame_index) >= manifest_.size()) {
        return false;
    }
    manifest_[static_cast<size_t>(frame_index)].accepted = accepted;
    return true;
}

FrameResult DeepSkyStackSession::add_light_file(const std::string& raw_path) {
    BayerImageU16 raw;
    RawMetadata meta;
    std::string err;
    if (!decode_raw_bayer(raw_path, raw, meta, err)) {
        FrameResult res;
        res.frame_index = static_cast<int>(manifest_.size());
        res.frame_id = raw_path;
        res.accepted = false;
        res.message = err;

        FrameManifestEntry entry;
        entry.frame_index = res.frame_index;
        entry.frame_id = raw_path;
        entry.file_path = raw_path;
        entry.accepted = false;
        manifest_.push_back(std::move(entry));
        return res;
    }
    return add_light_bayer(raw, raw_path, raw_path);
}

FrameResult DeepSkyStackSession::add_light_bayer(const BayerImageU16& raw_bayer,
                                                 const std::string& frame_id,
                                                 const std::string& file_path) {
    FrameResult res;
    res.frame_index = static_cast<int>(manifest_.size());
    res.frame_id = frame_id;

    FrameManifestEntry entry;
    entry.frame_index = res.frame_index;
    entry.frame_id = frame_id;
    entry.file_path = file_path;

    std::string err;
    BayerImageF32 cal_bayer;
    const bool sub_black = (cfg_.stack_mode == StackMode::Normal);
    if (!calibrate_light_bayer(raw_bayer, cal_, cal_bayer, err, cfg_.max_threads, sub_black)) {
        res.message = err;
        manifest_.push_back(std::move(entry));
        return res;
    }

    RgbImageF32 rgb;
    demosaic_bayer(cal_bayer, cfg_.demosaic_mode, rgb, cfg_.max_threads);
    apply_camera_wb_if_enabled(raw_bayer, rgb);

    const AlignmentMode align_mode = resolved_alignment_mode();
    std::vector<Star> stars;

    if (align_mode == AlignmentMode::StarAffine) {
        const float sat_limit = std::max(1000.0f, static_cast<float>(raw_bayer.max_value) * 0.92f);
        detect_stars(rgb, 120, sat_limit, stars, res.quality, cfg_.max_threads);

        if (res.quality.star_count < cfg_.min_stars) {
            res.quality.passed = false;
            res.quality.reject_reason = "Too few stars detected (" + std::to_string(res.quality.star_count) + ")";
        } else if (res.quality.median_fwhm > cfg_.max_fwhm) {
            res.quality.passed = false;
            res.quality.reject_reason = "FWHM too large (" + std::to_string(res.quality.median_fwhm) + ")";
        } else if (res.quality.median_eccentricity > cfg_.max_eccentricity) {
            res.quality.passed = false;
            res.quality.reject_reason = "Stars elongated (ecc=" + std::to_string(res.quality.median_eccentricity) + ")";
        } else {
            res.quality.passed = true;
        }

        if (!res.quality.passed) {
            res.accepted = false;
            res.message = res.quality.reject_reason;
            entry.quality = res.quality;
            manifest_.push_back(std::move(entry));
            return res;
        }
    } else {
        res.quality.passed = true;
    }

    if (!has_reference_) {
        has_reference_ = true;
        ref_width_ = rgb.width;
        ref_height_ = rgb.height;
        if (align_mode == AlignmentMode::StarAffine) {
            ref_stars_ = std::move(stars);
            for (int c = 0; c < 3; ++c) {
                ref_bg_[c] = res.quality.bg_median[c];
            }
        } else if (align_mode == AlignmentMode::ImagePyramid) {
            ref_pyramid_ = build_image_pyramid(rgb, 1536, cfg_.max_threads);
        }

        mean_.allocate(ref_width_, ref_height_, 0.0f);
        m2_.allocate(ref_width_, ref_height_, 0.0f);
        min1_.allocate(ref_width_, ref_height_, std::numeric_limits<float>::max());
        max1_.allocate(ref_width_, ref_height_, std::numeric_limits<float>::lowest());
        count_.assign(mean_.pixel_count(), 0);

        res.registration.success = true;
        res.registration.inlier_count = (align_mode == AlignmentMode::StarAffine) ? res.quality.star_count : 1;
        res.registration.rms_error_px = 0.0f;
        res.registration.alignment_score = 1.0f;
        res.registration.to_ref = Affine2D{};

        std::vector<uint8_t> valid_mask(mean_.pixel_count(), 1);
        accumulate_pass1(rgb, valid_mask);

        res.accepted = true;
        res.message = "Reference frame accepted";

        entry.accepted = true;
        entry.to_ref = res.registration.to_ref;
        entry.quality = res.quality;
        entry.registration = res.registration;
        manifest_.push_back(std::move(entry));
        return res;
    }

    if (rgb.width != ref_width_ || rgb.height != ref_height_) {
        res.accepted = false;
        res.message = "Frame dimensions differ from reference frame";
        entry.quality = res.quality;
        manifest_.push_back(std::move(entry));
        return res;
    }

    if (align_mode == AlignmentMode::None) {
        res.registration.success = true;
        res.registration.inlier_count = 1;
        res.registration.rms_error_px = 0.0f;
        res.registration.alignment_score = 1.0f;
        res.registration.to_ref = Affine2D{};

        std::vector<uint8_t> valid_mask(mean_.pixel_count(), 1);
        accumulate_pass1(rgb, valid_mask);

        res.accepted = true;
        res.message = "Frame stacked (no alignment)";

        entry.accepted = true;
        entry.to_ref = res.registration.to_ref;
        entry.quality = res.quality;
        entry.registration = res.registration;
        manifest_.push_back(std::move(entry));
        return res;
    }

    float bg_delta[3] = {0.0f, 0.0f, 0.0f};
    if (align_mode == AlignmentMode::StarAffine) {
        res.registration = register_stars_affine(ref_stars_, stars, cfg_);
        if (!res.registration.success) {
            res.accepted = false;
            res.message = "Star registration failed (inliers=" +
                          std::to_string(res.registration.inlier_count) +
                          ", rms=" + std::to_string(res.registration.rms_error_px) + ")";
            entry.quality = res.quality;
            entry.registration = res.registration;
            manifest_.push_back(std::move(entry));
            return res;
        }
        bg_delta[0] = ref_bg_[0] - res.quality.bg_median[0];
        bg_delta[1] = ref_bg_[1] - res.quality.bg_median[1];
        bg_delta[2] = ref_bg_[2] - res.quality.bg_median[2];
    } else {
        res.registration = register_image_pyramid(ref_pyramid_, rgb, cfg_);
        if (!res.registration.success) {
            res.accepted = false;
            res.message = "Image alignment failed (corr=" +
                          std::to_string(res.registration.alignment_score) + ")";
            entry.quality = res.quality;
            entry.registration = res.registration;
            manifest_.push_back(std::move(entry));
            return res;
        }
    }

    RgbImageF32 warped;
    std::vector<uint8_t> valid_mask;
    if (!warp_rgb_affine(rgb, res.registration.to_ref, ref_width_, ref_height_,
                         warped, valid_mask, cfg_.max_threads)) {
        res.accepted = false;
        res.message = "Failed to invert affine transform during warp";
        entry.quality = res.quality;
        entry.registration = res.registration;
        manifest_.push_back(std::move(entry));
        return res;
    }

    if (bg_delta[0] != 0.0f || bg_delta[1] != 0.0f || bg_delta[2] != 0.0f) {
        const size_t n = warped.pixel_count();
        for (size_t i = 0; i < n; ++i) {
            if (valid_mask[i]) {
                warped.r[i] += bg_delta[0];
                warped.g[i] += bg_delta[1];
                warped.b[i] += bg_delta[2];
            }
        }
    }

    accumulate_pass1(warped, valid_mask);

    res.accepted = true;
    res.message = "Frame stacked";

    entry.accepted = true;
    entry.to_ref = res.registration.to_ref;
    for (int c = 0; c < 3; ++c) entry.bg_delta[c] = bg_delta[c];
    entry.quality = res.quality;
    entry.registration = res.registration;
    manifest_.push_back(std::move(entry));
    return res;
}

void DeepSkyStackSession::accumulate_pass1(const RgbImageF32& aligned,
                                           const std::vector<uint8_t>& valid_mask) {
    const int h = ref_height_;
    const int w = ref_width_;

    parallel_for_rows(h, cfg_.max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row = static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const size_t idx = row + static_cast<size_t>(x);
                if (!valid_mask[idx]) continue;

                const int prev_n = static_cast<int>(count_[idx]);
                const int next_n = prev_n + 1;
                count_[idx] = static_cast<uint16_t>(next_n);
                const float inv_n = 1.0f / static_cast<float>(next_n);

                const float vx[3] = {aligned.r[idx], aligned.g[idx], aligned.b[idx]};
                float* m_ptr[3] = {&mean_.r[idx], &mean_.g[idx], &mean_.b[idx]};
                float* s_ptr[3] = {&m2_.r[idx], &m2_.g[idx], &m2_.b[idx]};
                float* mn_ptr[3] = {&min1_.r[idx], &min1_.g[idx], &min1_.b[idx]};
                float* mx_ptr[3] = {&max1_.r[idx], &max1_.g[idx], &max1_.b[idx]};

                for (int c = 0; c < 3; ++c) {
                    const float val = vx[c];
                    const float d1 = val - *m_ptr[c];
                    *m_ptr[c] += d1 * inv_n;
                    const float d2 = val - *m_ptr[c];
                    *s_ptr[c] += d1 * d2;
                    if (val < *mn_ptr[c]) *mn_ptr[c] = val;
                    if (val > *mx_ptr[c]) *mx_ptr[c] = val;
                }
            }
        }
    });
}

bool DeepSkyStackSession::prepare_aligned_frame(const BayerImageU16& raw_bayer,
                                                const Affine2D& to_ref,
                                                const float bg_delta[3],
                                                RgbImageF32& warped_rgb,
                                                std::vector<uint8_t>& valid_mask,
                                                std::string& err) const {
    BayerImageF32 cal_bayer;
    const bool sub_black = (cfg_.stack_mode == StackMode::Normal);
    if (!calibrate_light_bayer(raw_bayer, cal_, cal_bayer, err, cfg_.max_threads, sub_black)) {
        return false;
    }
    RgbImageF32 rgb;
    demosaic_bayer(cal_bayer, cfg_.demosaic_mode, rgb, cfg_.max_threads);
    apply_camera_wb_if_enabled(raw_bayer, rgb);

    if (resolved_alignment_mode() == AlignmentMode::None) {
        warped_rgb = std::move(rgb);
        valid_mask.assign(warped_rgb.pixel_count(), 1);
    } else {
        if (!warp_rgb_affine(rgb, to_ref, ref_width_, ref_height_,
                             warped_rgb, valid_mask, cfg_.max_threads)) {
            err = "Affine warp failed in Pass-2";
            return false;
        }
    }

    if (bg_delta[0] != 0.0f || bg_delta[1] != 0.0f || bg_delta[2] != 0.0f) {
        const size_t n = warped_rgb.pixel_count();
        for (size_t i = 0; i < n; ++i) {
            if (valid_mask[i]) {
                warped_rgb.r[i] += bg_delta[0];
                warped_rgb.g[i] += bg_delta[1];
                warped_rgb.b[i] += bg_delta[2];
            }
        }
    }
    return true;
}

bool DeepSkyStackSession::render_live_preview_rgba8(int max_edge,
                                                      int& out_w,
                                                      int& out_h,
                                                      std::vector<uint8_t>& rgba_out) const {
    if (!has_reference_ || mean_.empty()) {
        return false;
    }
    const RgbImageF32& src = (cfg_.blend_mode == BlendMode::Maximum && !max1_.empty())
                                 ? max1_
                                 : mean_;
    if (cfg_.stack_mode == StackMode::Normal) {
        compute_srgb_preview_rgba8(src, max_edge, out_w, out_h, rgba_out);
    } else {
        compute_mtf_stretch_rgba8(src, max_edge, out_w, out_h, rgba_out);
    }
    return out_w > 0 && out_h > 0 && !rgba_out.empty();
}

bool DeepSkyStackSession::finalize_sigma_clipped(RgbImageF32& out_rgb,
                                                 const BayerFrameLoader& loader,
                                                 std::string& err) {
    if (!has_reference_ || accepted_count() == 0) {
        err = "No accepted frames to finalize";
        return false;
    }

    if (cfg_.blend_mode == BlendMode::Mean) {
        out_rgb = mean_;
        return true;
    }
    if (cfg_.blend_mode == BlendMode::Maximum) {
        out_rgb = max1_;
        mean_ = out_rgb;
        return true;
    }

    const int acc_n = accepted_count();
    if (acc_n < 3) {
        out_rgb = mean_;
        return true;
    }

    const size_t n = mean_.pixel_count();
    RgbImageF32 robust_mean;
    RgbImageF32 robust_std;
    robust_mean.allocate(ref_width_, ref_height_, 0.0f);
    robust_std.allocate(ref_width_, ref_height_, 0.0f);

    parallel_for_rows(ref_height_, cfg_.max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row = static_cast<size_t>(y) * static_cast<size_t>(ref_width_);
            for (int x = 0; x < ref_width_; ++x) {
                const size_t i = row + static_cast<size_t>(x);
                const int cnt = static_cast<int>(count_[i]);
                compute_robust_mean_std(cnt, mean_.r[i], m2_.r[i], min1_.r[i], max1_.r[i],
                                        robust_mean.r[i], robust_std.r[i]);
                compute_robust_mean_std(cnt, mean_.g[i], m2_.g[i], min1_.g[i], max1_.g[i],
                                        robust_mean.g[i], robust_std.g[i]);
                compute_robust_mean_std(cnt, mean_.b[i], m2_.b[i], min1_.b[i], max1_.b[i],
                                        robust_mean.b[i], robust_std.b[i]);
            }
        }
    });

    // Release Pass-1 scratch buffers to keep peak RAM low before Pass 2.
    m2_ = RgbImageF32{};
    min1_ = RgbImageF32{};
    max1_ = RgbImageF32{};
    std::vector<uint16_t>().swap(count_);

    RgbImageF32 acc_sum;
    acc_sum.allocate(ref_width_, ref_height_, 0.0f);
    std::vector<uint16_t> acc_cnt_r(n, 0);
    std::vector<uint16_t> acc_cnt_g(n, 0);
    std::vector<uint16_t> acc_cnt_b(n, 0);

    constexpr float kStdEps = 1.0f;
    const float kappa = cfg_.kappa_sigma;

    BayerImageU16 raw_frame;
    RgbImageF32 warped;
    std::vector<uint8_t> valid_mask;

    for (const auto& entry : manifest_) {
        if (!entry.accepted) continue;
        if (!loader(entry.frame_index, raw_frame, err)) {
            return false;
        }
        if (!prepare_aligned_frame(raw_frame, entry.to_ref, entry.bg_delta,
                                   warped, valid_mask, err)) {
            return false;
        }

        parallel_for_rows(ref_height_, cfg_.max_threads, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t row = static_cast<size_t>(y) * static_cast<size_t>(ref_width_);
                for (int x = 0; x < ref_width_; ++x) {
                    const size_t i = row + static_cast<size_t>(x);
                    if (!valid_mask[i]) continue;

                    const float vr = warped.r[i];
                    if (std::abs(vr - robust_mean.r[i]) <= kappa * std::max(robust_std.r[i], kStdEps)) {
                        acc_sum.r[i] += vr;
                        acc_cnt_r[i] += 1;
                    }
                    const float vg = warped.g[i];
                    if (std::abs(vg - robust_mean.g[i]) <= kappa * std::max(robust_std.g[i], kStdEps)) {
                        acc_sum.g[i] += vg;
                        acc_cnt_g[i] += 1;
                    }
                    const float vb = warped.b[i];
                    if (std::abs(vb - robust_mean.b[i]) <= kappa * std::max(robust_std.b[i], kStdEps)) {
                        acc_sum.b[i] += vb;
                        acc_cnt_b[i] += 1;
                    }
                }
            }
        });
    }

    out_rgb.allocate(ref_width_, ref_height_, 0.0f);
    parallel_for_rows(ref_height_, cfg_.max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row = static_cast<size_t>(y) * static_cast<size_t>(ref_width_);
            for (int x = 0; x < ref_width_; ++x) {
                const size_t i = row + static_cast<size_t>(x);
                out_rgb.r[i] = (acc_cnt_r[i] > 0)
                                   ? (acc_sum.r[i] / static_cast<float>(acc_cnt_r[i]))
                                   : robust_mean.r[i];
                out_rgb.g[i] = (acc_cnt_g[i] > 0)
                                   ? (acc_sum.g[i] / static_cast<float>(acc_cnt_g[i]))
                                   : robust_mean.g[i];
                out_rgb.b[i] = (acc_cnt_b[i] > 0)
                                   ? (acc_sum.b[i] / static_cast<float>(acc_cnt_b[i]))
                                   : robust_mean.b[i];
            }
        }
    });

    mean_ = out_rgb;
    return true;
}

StackSummary DeepSkyStackSession::finalize_and_export(const std::string& out_fits_path,
                                                      const std::string& out_tiff_path,
                                                      bool stretch_tiff,
                                                      std::string& err) {
    StackSummary summary;
    summary.total_frames = static_cast<int>(manifest_.size());
    summary.accepted_frames = accepted_count();
    summary.rejected_frames = summary.total_frames - summary.accepted_frames;
    summary.width = ref_width_;
    summary.height = ref_height_;

    auto file_loader = [this](int frame_index, BayerImageU16& out, std::string& load_err) -> bool {
        if (frame_index < 0 || static_cast<size_t>(frame_index) >= manifest_.size()) {
            load_err = "Invalid frame index during Pass-2";
            return false;
        }
        RawMetadata meta;
        return decode_raw_bayer(manifest_[static_cast<size_t>(frame_index)].file_path, out, meta, load_err);
    };

    RgbImageF32 final_rgb;
    if (!finalize_sigma_clipped(final_rgb, file_loader, err)) {
        summary.message = err;
        return summary;
    }

    if (!out_fits_path.empty()) {
        if (!write_fits_rgb_f32(out_fits_path, final_rgb, err)) {
            summary.message = err;
            return summary;
        }
        summary.out_fits_path = out_fits_path;
    }

    if (!out_tiff_path.empty()) {
        const bool is_normal = (cfg_.stack_mode == StackMode::Normal);
        if (!write_tiff_rgb16(out_tiff_path, final_rgb, stretch_tiff, err, is_normal)) {
            summary.message = err;
            return summary;
        }
        summary.out_tiff_path = out_tiff_path;
    }

    summary.message = "Stacked and exported successfully";
    return summary;
}

}  // namespace astro
