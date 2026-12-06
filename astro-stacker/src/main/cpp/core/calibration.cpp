#include "core/calibration.h"

#include "core/io_formats.h"
#include "core/raw_decoder.h"
#include "core/stats.h"
#include <algorithm>
#include <cmath>
#include <limits>

namespace astro {

namespace {

BayerFrameLoader make_raw_file_loader(const std::vector<std::string>& paths) {
    return [&paths](int idx, BayerImageU16& out, std::string& err) -> bool {
        if (idx < 0 || static_cast<size_t>(idx) >= paths.size()) {
            err = "Frame index out of range";
            return false;
        }
        RawMetadata meta;
        return decode_raw_bayer(paths[static_cast<size_t>(idx)], out, meta, err);
    };
}

}  // namespace

bool build_master_bayer_sigma(int num_frames,
                              const BayerFrameLoader& loader,
                              const BayerImageF32* subtract_frame,
                              float kappa,
                              BayerImageF32& out_master,
                              std::string& err) {
    if (num_frames <= 0) {
        err = "Cannot build master calibration frame from 0 frames";
        return false;
    }

    BayerImageU16 frame;
    int width = 0;
    int height = 0;
    BayerPattern pattern = BayerPattern::RGGB;
    size_t n_pixels = 0;

    std::vector<float> mean;
    std::vector<float> m2;
    std::vector<float> min1;
    std::vector<float> max1;

    // Pass 1: streaming Welford mean/M2 + min/max tracking.
    for (int i = 0; i < num_frames; ++i) {
        if (!loader(i, frame, err)) {
            return false;
        }
        if (i == 0) {
            width = frame.width;
            height = frame.height;
            pattern = frame.pattern;
            n_pixels = static_cast<size_t>(width) * static_cast<size_t>(height);
            if (subtract_frame &&
                (subtract_frame->width != width || subtract_frame->height != height)) {
                err = "Subtract frame dimensions do not match calibration frames";
                return false;
            }
            mean.assign(n_pixels, 0.0f);
            m2.assign(n_pixels, 0.0f);
            min1.assign(n_pixels, std::numeric_limits<float>::max());
            max1.assign(n_pixels, std::numeric_limits<float>::lowest());
        } else if (frame.width != width || frame.height != height) {
            err = "Calibration frame dimensions mismatch at index " + std::to_string(i);
            return false;
        }

        const float* sub = subtract_frame ? subtract_frame->data.data() : nullptr;
        const int n = i + 1;
        const float inv_n = 1.0f / static_cast<float>(n);
        for (size_t p = 0; p < n_pixels; ++p) {
            const float x = static_cast<float>(frame.data[p]) - (sub ? sub[p] : 0.0f);
            const float d1 = x - mean[p];
            mean[p] += d1 * inv_n;
            const float d2 = x - mean[p];
            m2[p] += d1 * d2;
            if (x < min1[p]) min1[p] = x;
            if (x > max1[p]) max1[p] = x;
        }
    }

    out_master.allocate(width, height, pattern);
    if (num_frames < 3) {
        out_master.data = std::move(mean);
        return true;
    }

    // Compute robust (mean, std) per pixel with outlier downdate.
    std::vector<float> robust_mean(n_pixels, 0.0f);
    std::vector<float> robust_std(n_pixels, 0.0f);
    for (size_t p = 0; p < n_pixels; ++p) {
        compute_robust_mean_std(num_frames, mean[p], m2[p], min1[p], max1[p],
                                robust_mean[p], robust_std[p]);
    }

    // Free Pass-1 scratch buffers before Pass-2 accumulation.
    std::vector<float>().swap(mean);
    std::vector<float>().swap(m2);
    std::vector<float>().swap(min1);
    std::vector<float>().swap(max1);

    // Pass 2: Kappa-Sigma rejection.
    std::vector<float> sum(n_pixels, 0.0f);
    std::vector<uint16_t> count(n_pixels, 0);
    constexpr float kStdEps = 1e-3f;

    for (int i = 0; i < num_frames; ++i) {
        if (!loader(i, frame, err)) {
            return false;
        }
        const float* sub = subtract_frame ? subtract_frame->data.data() : nullptr;
        for (size_t p = 0; p < n_pixels; ++p) {
            const float x = static_cast<float>(frame.data[p]) - (sub ? sub[p] : 0.0f);
            const float limit = kappa * std::max(robust_std[p], kStdEps);
            if (std::abs(x - robust_mean[p]) <= limit) {
                sum[p] += x;
                count[p] += 1;
            }
        }
    }

    for (size_t p = 0; p < n_pixels; ++p) {
        out_master.data[p] = (count[p] > 0)
                                 ? (sum[p] / static_cast<float>(count[p]))
                                 : robust_mean[p];
    }
    return true;
}

void normalize_master_flat_per_channel(BayerImageF32& flat) {
    if (flat.empty()) return;
    const int w = flat.width;
    const int h = flat.height;
    const size_t approx_per_phase = (static_cast<size_t>(w) * static_cast<size_t>(h)) / 4u + 1u;

    std::vector<float> phase_vals[4];
    for (int p = 0; p < 4; ++p) {
        phase_vals[p].reserve(approx_per_phase);
    }

    for (int r = 0; r < h; ++r) {
        const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
        for (int c = 0; c < w; ++c) {
            phase_vals[bayer_phase(r, c)].push_back(flat.data[row_off + static_cast<size_t>(c)]);
        }
    }

    float phase_med[4] = {1.0f, 1.0f, 1.0f, 1.0f};
    for (int p = 0; p < 4; ++p) {
        const float m = median_inplace(phase_vals[p]);
        phase_med[p] = std::max(1.0f, m);
    }

    for (int r = 0; r < h; ++r) {
        const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
        for (int c = 0; c < w; ++c) {
            const int ph = bayer_phase(r, c);
            const float normalized = flat.data[row_off + static_cast<size_t>(c)] / phase_med[ph];
            flat.data[row_off + static_cast<size_t>(c)] = std::max(0.1f, normalized);
        }
    }
}

std::vector<BadPixel> detect_bad_pixels(const BayerImageF32& master_dark,
                                        float sigma_thresh) {
    std::vector<BadPixel> bad;
    if (master_dark.empty()) return bad;

    const int w = master_dark.width;
    const int h = master_dark.height;
    const size_t total = static_cast<size_t>(w) * static_cast<size_t>(h);
    const int stride = total > 250000 ? 4 : 1;

    std::vector<float> phase_samples[4];
    for (int r = 0; r < h; r += stride) {
        const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
        for (int c = 0; c < w; c += stride) {
            phase_samples[bayer_phase(r, c)].push_back(
                master_dark.data[row_off + static_cast<size_t>(c)]);
        }
    }

    float thresh[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    bool phase_valid[4] = {false, false, false, false};
    std::vector<float> devs;
    for (int p = 0; p < 4; ++p) {
        if (phase_samples[p].empty()) continue;
        const float med = median_inplace(phase_samples[p]);
        devs.clear();
        devs.reserve(phase_samples[p].size());
        for (float v : phase_samples[p]) {
            devs.push_back(std::abs(v - med));
        }
        const float mad = std::max(1.0f, 1.4826f * median_inplace(devs));
        thresh[p] = med + sigma_thresh * mad;
        phase_valid[p] = true;
    }

    for (int r = 0; r < h; ++r) {
        const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
        for (int c = 0; c < w; ++c) {
            const int ph = bayer_phase(r, c);
            if (!phase_valid[ph]) continue;
            if (master_dark.data[row_off + static_cast<size_t>(c)] > thresh[ph]) {
                bad.push_back(BadPixel{c, r});
            }
        }
    }
    return bad;
}

bool calibrate_light_bayer(const BayerImageU16& light,
                           const MasterCalibration& cal,
                           BayerImageF32& out,
                           std::string& err,
                           int max_threads,
                           bool subtract_embedded_black) {
    if (light.empty()) {
        err = "Empty light frame passed to calibrate_light_bayer";
        return false;
    }
    const int w = light.width;
    const int h = light.height;

    const BayerImageF32* dark_or_bias = nullptr;
    if (cal.master_dark.has_value()) {
        dark_or_bias = &(*cal.master_dark);
    } else if (cal.master_bias.has_value()) {
        dark_or_bias = &(*cal.master_bias);
    }
    if (dark_or_bias && (dark_or_bias->width != w || dark_or_bias->height != h)) {
        err = "Master dark/bias dimensions do not match light frame";
        return false;
    }

    const BayerImageF32* flat = cal.master_flat_norm.has_value() ? &(*cal.master_flat_norm) : nullptr;
    if (flat && (flat->width != w || flat->height != h)) {
        err = "Master flat dimensions do not match light frame";
        return false;
    }

    out.allocate(w, h, light.pattern);

    const float* sub_ptr = dark_or_bias ? dark_or_bias->data.data() : nullptr;
    const float* flat_ptr = flat ? flat->data.data() : nullptr;
    const uint16_t* src_ptr = light.data.data();
    float* dst_ptr = out.data.data();
    const bool use_embedded_black = (sub_ptr == nullptr) && subtract_embedded_black;

    parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int r = y0; r < y1; ++r) {
            const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
            const float row_blk[2] = {
                light.black_level[(r & 1) << 1],
                light.black_level[((r & 1) << 1) | 1],
            };
            for (int c = 0; c < w; ++c) {
                const size_t idx = row_off + static_cast<size_t>(c);
                float v = static_cast<float>(src_ptr[idx]);
                if (sub_ptr) {
                    v -= sub_ptr[idx];
                } else if (use_embedded_black) {
                    v -= row_blk[c & 1];
                }
                if (flat_ptr) v /= std::max(0.1f, flat_ptr[idx]);
                dst_ptr[idx] = v;  // Preserve signed float32!
            }
        }
    });

    // Replace bad pixels with median of valid same-color +/-2 Bayer neighbors.
    if (!cal.bad_pixels.empty()) {
        std::vector<uint8_t> is_bad(static_cast<size_t>(w) * static_cast<size_t>(h), 0);
        for (const auto& bp : cal.bad_pixels) {
            if (bp.x >= 0 && bp.x < w && bp.y >= 0 && bp.y < h) {
                is_bad[static_cast<size_t>(bp.y) * static_cast<size_t>(w) + static_cast<size_t>(bp.x)] = 1;
            }
        }
        std::vector<float> replacements(cal.bad_pixels.size());
        float nbrs[8];
        for (size_t i = 0; i < cal.bad_pixels.size(); ++i) {
            const int x = cal.bad_pixels[i].x;
            const int y = cal.bad_pixels[i].y;
            if (x < 0 || x >= w || y < 0 || y >= h) continue;
            int cnt = 0;
            for (int dy = -2; dy <= 2; dy += 2) {
                for (int dx = -2; dx <= 2; dx += 2) {
                    if (dx == 0 && dy == 0) continue;
                    const int nx = x + dx;
                    const int ny = y + dy;
                    if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue;
                    const size_t nidx = static_cast<size_t>(ny) * static_cast<size_t>(w) +
                                        static_cast<size_t>(nx);
                    if (!is_bad[nidx]) {
                        nbrs[cnt++] = dst_ptr[nidx];
                    }
                }
            }
            if (cnt > 0) {
                for (int a = 1; a < cnt; ++a) {
                    const float key = nbrs[a];
                    int b = a - 1;
                    while (b >= 0 && nbrs[b] > key) {
                        nbrs[b + 1] = nbrs[b];
                        --b;
                    }
                    nbrs[b + 1] = key;
                }
                replacements[i] = (cnt & 1) ? nbrs[cnt / 2] : 0.5f * (nbrs[cnt / 2 - 1] + nbrs[cnt / 2]);
            } else {
                replacements[i] = dst_ptr[static_cast<size_t>(y) * static_cast<size_t>(w) +
                                          static_cast<size_t>(x)];
            }
        }
        for (size_t i = 0; i < cal.bad_pixels.size(); ++i) {
            const int x = cal.bad_pixels[i].x;
            const int y = cal.bad_pixels[i].y;
            if (x >= 0 && x < w && y >= 0 && y < h) {
                dst_ptr[static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x)] =
                    replacements[i];
            }
        }
    }

    return true;
}

bool build_master_bias_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err) {
    BayerImageF32 master;
    auto loader = make_raw_file_loader(raw_paths);
    if (!build_master_bayer_sigma(static_cast<int>(raw_paths.size()), loader, nullptr, kappa, master, err)) {
        return false;
    }
    return write_fits_bayer_f32(out_fits_path, master, err);
}

bool build_master_dark_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err) {
    BayerImageF32 master;
    auto loader = make_raw_file_loader(raw_paths);
    if (!build_master_bayer_sigma(static_cast<int>(raw_paths.size()), loader, nullptr, kappa, master, err)) {
        return false;
    }
    return write_fits_bayer_f32(out_fits_path, master, err);
}

bool build_master_flat_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& master_bias_fits_path,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err) {
    BayerImageF32 bias;
    const BayerImageF32* bias_ptr = nullptr;
    if (!master_bias_fits_path.empty()) {
        if (!read_fits_bayer_f32(master_bias_fits_path, bias, err)) {
            return false;
        }
        bias_ptr = &bias;
    }

    BayerImageF32 master;
    auto loader = make_raw_file_loader(raw_paths);
    if (!build_master_bayer_sigma(static_cast<int>(raw_paths.size()), loader, bias_ptr, kappa, master, err)) {
        return false;
    }
    normalize_master_flat_per_channel(master);
    return write_fits_bayer_f32(out_fits_path, master, err);
}

}  // namespace astro
