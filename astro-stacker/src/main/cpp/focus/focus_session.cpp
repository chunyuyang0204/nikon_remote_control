#include "focus/focus_session.h"

#include "core/io_formats.h"
#include "libraw/libraw.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace focus {

namespace {

void downscale_rgb_area(const astro::RgbImageF32& src,
                        int max_edge,
                        astro::RgbImageF32& dst,
                        int max_threads) {
    const int long_edge = std::max(src.width, src.height);
    if (max_edge <= 0 || long_edge <= max_edge) {
        dst = src;
        return;
    }
    const double scale = static_cast<double>(max_edge) / static_cast<double>(long_edge);
    const int dw = std::max(1, static_cast<int>(std::lround(src.width * scale)));
    const int dh = std::max(1, static_cast<int>(std::lround(src.height * scale)));
    dst.allocate(dw, dh, 0.0f);

    const double sx = static_cast<double>(src.width) / static_cast<double>(dw);
    const double sy = static_cast<double>(src.height) / static_cast<double>(dh);

    astro::parallel_for_rows(dh, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int py0 = std::clamp(static_cast<int>(std::floor(y * sy)), 0, src.height - 1);
            const int py1 = std::clamp(static_cast<int>(std::ceil((y + 1) * sy)), py0 + 1, src.height);
            const size_t dst_row = static_cast<size_t>(y) * static_cast<size_t>(dw);
            for (int x = 0; x < dw; ++x) {
                const int px0 = std::clamp(static_cast<int>(std::floor(x * sx)), 0, src.width - 1);
                const int px1 = std::clamp(static_cast<int>(std::ceil((x + 1) * sx)), px0 + 1, src.width);
                double sr = 0.0, sg = 0.0, sb = 0.0;
                int cnt = 0;
                for (int py = py0; py < py1; ++py) {
                    const size_t srow = static_cast<size_t>(py) * static_cast<size_t>(src.width);
                    for (int px = px0; px < px1; ++px) {
                        const size_t idx = srow + static_cast<size_t>(px);
                        sr += src.r[idx];
                        sg += src.g[idx];
                        sb += src.b[idx];
                        ++cnt;
                    }
                }
                const float inv = (cnt > 0) ? (1.0f / static_cast<float>(cnt)) : 0.0f;
                const size_t out_i = dst_row + static_cast<size_t>(x);
                dst.r[out_i] = static_cast<float>(sr) * inv;
                dst.g[out_i] = static_cast<float>(sg) * inv;
                dst.b[out_i] = static_cast<float>(sb) * inv;
            }
        }
    });
}

}  // namespace

FocusStackSession::FocusStackSession(const FocusConfig& config)
    : config_(config),
      pyramid_(config.pyramid_levels, config.max_threads) {}

FocusFrameResult FocusStackSession::add_frame_rgba8(const uint8_t* rgba,
                                                    int w,
                                                    int h,
                                                    const std::string& frame_id) {
    FocusFrameResult fail;
    fail.frame_index = total_frames_;
    fail.frame_id = frame_id;
    if (!rgba || w <= 0 || h <= 0) {
        ++total_frames_;
        fail.message = "Invalid RGBA input buffer";
        return fail;
    }

    astro::RgbImageF32 img;
    img.allocate(w, h, 0.0f);
    constexpr float kInv255 = 1.0f / 255.0f;
    astro::parallel_for_rows(h, config_.max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row_off = static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const size_t idx = row_off + static_cast<size_t>(x);
                const size_t s = idx * 4u;
                img.r[idx] = static_cast<float>(rgba[s + 0]) * kInv255;
                img.g[idx] = static_cast<float>(rgba[s + 1]) * kInv255;
                img.b[idx] = static_cast<float>(rgba[s + 2]) * kInv255;
            }
        }
    });

    return add_frame_rgb_f32(img, frame_id);
}

FocusFrameResult FocusStackSession::add_frame_rgb_f32(const astro::RgbImageF32& img,
                                                      const std::string& frame_id) {
    const auto t0 = std::chrono::steady_clock::now();
    FocusFrameResult res;
    res.frame_index = total_frames_;
    res.frame_id = frame_id;
    ++total_frames_;

    if (img.empty()) {
        res.message = "Empty RGB image";
        return res;
    }

    if (ref_w_ == 0 || ref_h_ == 0) {
        ref_w_ = img.width;
        ref_h_ = img.height;
        rgb_to_luma(img, ref_luma_, config_.max_threads);

        float sharpness = 0.0f, won = 0.0f;
        pyramid_.ingest_frame(img, 0, sharpness, won);
        ++accepted_frames_;

        res.accepted = true;
        res.width = img.width;
        res.height = img.height;
        res.mean_sharpness = sharpness;
        res.won_pixel_ratio = won;
        res.transform = FocusTransform{1.0, 0.0, 0.0, 1.0, true};
        res.message = "Reference frame initialized";
    } else {
        if (img.width != ref_w_ || img.height != ref_h_) {
            res.width = img.width;
            res.height = img.height;
            res.message = "Frame dimension mismatch (" + std::to_string(img.width) + "x" +
                          std::to_string(img.height) + " vs " + std::to_string(ref_w_) + "x" +
                          std::to_string(ref_h_) + ")";
            return res;
        }

        const astro::RgbImageF32* to_ingest = &img;
        astro::RgbImageF32 warped;
        if (config_.align_enabled) {
            std::vector<float> cur_luma;
            rgb_to_luma(img, cur_luma, config_.max_threads);
            res.transform = estimate_breathing_transform(
                ref_luma_, cur_luma, ref_w_, ref_h_, config_.max_threads);
            warp_rgb_breathing(img, res.transform, warped, config_.max_threads);
            to_ingest = &warped;
        } else {
            res.transform = FocusTransform{1.0, 0.0, 0.0, 1.0, true};
        }

        float sharpness = 0.0f, won = 0.0f;
        pyramid_.ingest_frame(*to_ingest, accepted_frames_, sharpness, won);
        ++accepted_frames_;

        res.accepted = true;
        res.width = ref_w_;
        res.height = ref_h_;
        res.mean_sharpness = sharpness;
        res.won_pixel_ratio = won;
        res.message = res.transform.success ? "Aligned and fused" : "Fused with identity fallback";
    }

    res.elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();
    return res;
}

FocusFrameResult FocusStackSession::add_raw_file(const std::string& raw_path, int max_edge) {
    const auto t0 = std::chrono::steady_clock::now();
    FocusFrameResult fail;
    fail.frame_index = total_frames_;
    fail.frame_id = raw_path;

    LibRaw raw;
    int rc = raw.open_file(raw_path.c_str());
    if (rc != LIBRAW_SUCCESS) {
        ++total_frames_;
        fail.message = std::string("LibRaw open_file failed: ") + libraw_strerror(rc);
        return fail;
    }

    rc = raw.unpack();
    if (rc != LIBRAW_SUCCESS) {
        ++total_frames_;
        fail.message = std::string("LibRaw unpack failed: ") + libraw_strerror(rc);
        return fail;
    }

    raw.imgdata.params.use_camera_wb = 1;
    raw.imgdata.params.output_bps = 16;
    raw.imgdata.params.output_color = 1;  // sRGB
    raw.imgdata.params.no_auto_bright = 0;
    raw.imgdata.params.half_size = (max_edge > 0 && max_edge <= 2400) ? 1 : 0;

    rc = raw.dcraw_process();
    if (rc != LIBRAW_SUCCESS) {
        ++total_frames_;
        fail.message = std::string("LibRaw dcraw_process failed: ") + libraw_strerror(rc);
        return fail;
    }

    int mem_err = 0;
    libraw_processed_image_t* mem_img = raw.dcraw_make_mem_image(&mem_err);
    if (!mem_img || mem_img->type != LIBRAW_IMAGE_BITMAP || mem_img->colors != 3 || mem_img->bits != 16) {
        if (mem_img) LibRaw::dcraw_clear_mem(mem_img);
        ++total_frames_;
        fail.message = std::string("LibRaw dcraw_make_mem_image unsupported format (err=") +
                       std::to_string(mem_err) + ")";
        return fail;
    }

    const int w = static_cast<int>(mem_img->width);
    const int h = static_cast<int>(mem_img->height);
    astro::RgbImageF32 decoded;
    decoded.allocate(w, h, 0.0f);

    const auto* src16 = reinterpret_cast<const uint16_t*>(mem_img->data);
    constexpr float kInv65535 = 1.0f / 65535.0f;
    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    for (size_t i = 0; i < n; ++i) {
        decoded.r[i] = static_cast<float>(src16[i * 3u + 0]) * kInv65535;
        decoded.g[i] = static_cast<float>(src16[i * 3u + 1]) * kInv65535;
        decoded.b[i] = static_cast<float>(src16[i * 3u + 2]) * kInv65535;
    }
    LibRaw::dcraw_clear_mem(mem_img);

    astro::RgbImageF32 final_img;
    downscale_rgb_area(decoded, max_edge, final_img, config_.max_threads);
    // Release full-size buffer before pyramid allocation to cap peak RAM on mobile.
    decoded = astro::RgbImageF32{};

    FocusFrameResult res = add_frame_rgb_f32(final_img, raw_path);
    res.elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();
    return res;
}

bool FocusStackSession::extract_raw_thumb_jpeg(const std::string& raw_path,
                                               std::vector<uint8_t>& out_jpeg,
                                               std::string& err) {
    out_jpeg.clear();
    LibRaw raw;
    int rc = raw.open_file(raw_path.c_str());
    if (rc != LIBRAW_SUCCESS) {
        err = std::string("LibRaw open_file failed: ") + libraw_strerror(rc);
        return false;
    }
    rc = raw.unpack_thumb();
    if (rc != LIBRAW_SUCCESS) {
        err = std::string("LibRaw unpack_thumb failed: ") + libraw_strerror(rc);
        return false;
    }
    const auto& th = raw.imgdata.thumbnail;
    if (th.tformat != LIBRAW_THUMBNAIL_JPEG || !th.thumb || th.tlength <= 0) {
        err = "RAW file does not contain an embedded JPEG thumbnail";
        return false;
    }
    out_jpeg.assign(reinterpret_cast<const uint8_t*>(th.thumb),
                    reinterpret_cast<const uint8_t*>(th.thumb) + th.tlength);
    return true;
}

bool FocusStackSession::render_preview_rgba8(int max_edge,
                                             FocusViewMode mode,
                                             int& out_w,
                                             int& out_h,
                                             std::vector<uint8_t>& rgba_out) const {
    if (pyramid_.empty()) return false;
    if (mode == FocusViewMode::DepthMap) {
        pyramid_.render_depth_map_rgba8(max_edge, accepted_frames_, out_w, out_h, rgba_out);
    } else {
        pyramid_.render_fused_rgba8(max_edge, out_w, out_h, rgba_out);
    }
    return out_w > 0 && out_h > 0 && !rgba_out.empty();
}

FocusStackSummary FocusStackSession::export_tiff16(const std::string& out_tiff_path) const {
    FocusStackSummary sum;
    sum.total_frames = total_frames_;
    sum.accepted_frames = accepted_frames_;
    sum.width = ref_w_;
    sum.height = ref_h_;
    sum.out_tiff_path = out_tiff_path;

    if (pyramid_.empty() || accepted_frames_ <= 0) {
        sum.success = false;
        sum.message = "No accepted frames to export";
        return sum;
    }

    astro::RgbImageF32 fused;
    pyramid_.reconstruct(fused);
    std::string err;
    if (!astro::write_tiff_rgb16(out_tiff_path, fused, false, err)) {
        sum.success = false;
        sum.message = err;
        return sum;
    }
    sum.success = true;
    sum.message = "Exported 16-bit RGB TIFF";
    return sum;
}

}  // namespace focus
