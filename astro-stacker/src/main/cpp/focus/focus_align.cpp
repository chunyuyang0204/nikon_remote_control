#include "focus/focus_align.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace focus {

namespace {

struct LumaLevel {
    int w = 0;
    int h = 0;
    std::vector<float> data;
};

void downsample_2x_luma(const float* src, int sw, int sh, std::vector<float>& dst, int& dw, int& dh) {
    dw = std::max(1, (sw + 1) / 2);
    dh = std::max(1, (sh + 1) / 2);

    std::vector<float> tmp(static_cast<size_t>(dw) * static_cast<size_t>(sh), 0.0f);
    constexpr float k[5] = {1.f / 16.f, 4.f / 16.f, 6.f / 16.f, 4.f / 16.f, 1.f / 16.f};

    for (int y = 0; y < sh; ++y) {
        const float* row = src + static_cast<size_t>(y) * static_cast<size_t>(sw);
        float* out_row = tmp.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
        for (int x = 0; x < dw; ++x) {
            const int cx = std::min(x * 2, sw - 1);
            float sum = 0.0f;
            for (int t = -2; t <= 2; ++t) {
                const int sx = std::clamp(cx + t, 0, sw - 1);
                sum += k[t + 2] * row[sx];
            }
            out_row[x] = sum;
        }
    }

    dst.assign(static_cast<size_t>(dw) * static_cast<size_t>(dh), 0.0f);
    for (int y = 0; y < dh; ++y) {
        const int cy = std::min(y * 2, sh - 1);
        float* out_row = dst.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
        for (int x = 0; x < dw; ++x) {
            float sum = 0.0f;
            for (int t = -2; t <= 2; ++t) {
                const int sy = std::clamp(cy + t, 0, sh - 1);
                sum += k[t + 2] * tmp[static_cast<size_t>(sy) * static_cast<size_t>(dw) + static_cast<size_t>(x)];
            }
            out_row[x] = sum;
        }
    }
}

void downsample_to_max_edge(const std::vector<float>& src, int sw, int sh, int max_edge,
                            std::vector<float>& dst, int& dw, int& dh) {
    const int long_edge = std::max(sw, sh);
    if (long_edge <= max_edge) {
        dw = sw;
        dh = sh;
        dst = src;
        return;
    }
    const double scale = static_cast<double>(max_edge) / static_cast<double>(long_edge);
    dw = std::max(32, static_cast<int>(std::lround(sw * scale)));
    dh = std::max(32, static_cast<int>(std::lround(sh * scale)));
    dst.assign(static_cast<size_t>(dw) * static_cast<size_t>(dh), 0.0f);

    const double inv_sx = static_cast<double>(sw) / static_cast<double>(dw);
    const double inv_sy = static_cast<double>(sh) / static_cast<double>(dh);

    for (int y = 0; y < dh; ++y) {
        const int y0 = std::clamp(static_cast<int>(std::floor(y * inv_sy)), 0, sh - 1);
        const int y1 = std::clamp(static_cast<int>(std::ceil((y + 1) * inv_sy)), y0 + 1, sh);
        float* out_row = dst.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
        for (int x = 0; x < dw; ++x) {
            const int x0 = std::clamp(static_cast<int>(std::floor(x * inv_sx)), 0, sw - 1);
            const int x1 = std::clamp(static_cast<int>(std::ceil((x + 1) * inv_sx)), x0 + 1, sw);
            double acc = 0.0;
            int cnt = 0;
            for (int sy = y0; sy < y1; ++sy) {
                const float* srow = src.data() + static_cast<size_t>(sy) * static_cast<size_t>(sw);
                for (int sx = x0; sx < x1; ++sx) {
                    acc += srow[sx];
                    ++cnt;
                }
            }
            out_row[x] = (cnt > 0) ? static_cast<float>(acc / cnt) : 0.0f;
        }
    }
}

void normalize_zero_mean_unit_var(std::vector<float>& buf) {
    if (buf.empty()) return;
    double sum = 0.0;
    for (float v : buf) sum += v;
    const double mean = sum / static_cast<double>(buf.size());
    double sq = 0.0;
    for (float v : buf) {
        const double d = static_cast<double>(v) - mean;
        sq += d * d;
    }
    const double sd = std::sqrt(sq / static_cast<double>(buf.size()));
    const double inv = (sd > 1e-6) ? (1.0 / sd) : 1.0;
    for (float& v : buf) {
        v = static_cast<float>((static_cast<double>(v) - mean) * inv);
    }
}

std::vector<LumaLevel> build_align_pyramid(const std::vector<float>& full_luma, int w, int h) {
    LumaLevel base;
    downsample_to_max_edge(full_luma, w, h, 512, base.data, base.w, base.h);
    std::vector<LumaLevel> levels;
    levels.push_back(std::move(base));
    while (std::min(levels.back().w, levels.back().h) > 64 && levels.size() < 4) {
        LumaLevel next;
        downsample_2x_luma(levels.back().data.data(), levels.back().w, levels.back().h,
                           next.data, next.w, next.h);
        levels.push_back(std::move(next));
    }
    for (auto& lvl : levels) {
        normalize_zero_mean_unit_var(lvl.data);
    }
    return levels;
}

inline bool sample_bilinear_with_grad(const float* img, int w, int h,
                                      double x, double y,
                                      double& val, double& gx, double& gy) {
    if (x < 1.0 || y < 1.0 || x > static_cast<double>(w - 2) || y > static_cast<double>(h - 2)) {
        return false;
    }
    const int x0 = static_cast<int>(std::floor(x));
    const int y0 = static_cast<int>(std::floor(y));
    const double fx = x - x0;
    const double fy = y - y0;

    auto at = [&](int px, int py) -> double {
        return static_cast<double>(img[static_cast<size_t>(py) * static_cast<size_t>(w) + static_cast<size_t>(px)]);
    };

    const double v00 = at(x0, y0);
    const double v10 = at(x0 + 1, y0);
    const double v01 = at(x0, y0 + 1);
    const double v11 = at(x0 + 1, y0 + 1);

    const double w00 = (1.0 - fx) * (1.0 - fy);
    const double w10 = fx * (1.0 - fy);
    const double w01 = (1.0 - fx) * fy;
    const double w11 = fx * fy;
    val = w00 * v00 + w10 * v10 + w01 * v01 + w11 * v11;

    auto grad_at = [&](int px, int py, double& out_gx, double& out_gy) {
        const int xm = std::max(0, px - 1);
        const int xp = std::min(w - 1, px + 1);
        const int ym = std::max(0, py - 1);
        const int yp = std::min(h - 1, py + 1);
        out_gx = 0.5 * (at(xp, py) - at(xm, py));
        out_gy = 0.5 * (at(px, yp) - at(px, ym));
    };

    double gx00, gy00, gx10, gy10, gx01, gy01, gx11, gy11;
    grad_at(x0, y0, gx00, gy00);
    grad_at(x0 + 1, y0, gx10, gy10);
    grad_at(x0, y0 + 1, gx01, gy01);
    grad_at(x0 + 1, y0 + 1, gx11, gy11);

    gx = w00 * gx00 + w10 * gx10 + w01 * gx01 + w11 * gx11;
    gy = w00 * gy00 + w10 * gy10 + w01 * gy01 + w11 * gy11;
    return true;
}

bool solve_sym_3x3(double A[3][3], const double b[3], double x[3]) {
    double M[3][4] = {
        {A[0][0], A[0][1], A[0][2], b[0]},
        {A[1][0], A[1][1], A[1][2], b[1]},
        {A[2][0], A[2][1], A[2][2], b[2]},
    };
    for (int col = 0; col < 3; ++col) {
        int piv = col;
        for (int r = col + 1; r < 3; ++r) {
            if (std::abs(M[r][col]) > std::abs(M[piv][col])) {
                piv = r;
            }
        }
        if (std::abs(M[piv][col]) < 1e-12) return false;
        if (piv != col) {
            for (int c = col; c < 4; ++c) std::swap(M[col][c], M[piv][c]);
        }
        const double inv = 1.0 / M[col][col];
        for (int c = col; c < 4; ++c) M[col][c] *= inv;
        for (int r = 0; r < 3; ++r) {
            if (r == col) continue;
            const double f = M[r][col];
            for (int c = col; c < 4; ++c) {
                M[r][c] -= f * M[col][c];
            }
        }
    }
    x[0] = M[0][3];
    x[1] = M[1][3];
    x[2] = M[2][3];
    return std::isfinite(x[0]) && std::isfinite(x[1]) && std::isfinite(x[2]);
}

double compute_ncc(const LumaLevel& ref, const LumaLevel& cur,
                   double s, double tx, double ty) {
    const int w = ref.w;
    const int h = ref.h;
    const double cx = (w - 1) * 0.5;
    const double cy = (h - 1) * 0.5;
    const int margin = std::min(4, std::min(w, h) / 10);

    double sum_r = 0.0, sum_c = 0.0;
    double sum_rr = 0.0, sum_cc = 0.0, sum_rc = 0.0;
    int count = 0;

    for (int y = margin; y < h - margin; ++y) {
        const double dy = y - cy;
        for (int x = margin; x < w - margin; ++x) {
            const double dx = x - cx;
            const double xs = cx + s * dx + tx;
            const double ys = cy + s * dy + ty;
            if (xs < 0.0 || ys < 0.0 || xs > static_cast<double>(w - 1) || ys > static_cast<double>(h - 1)) {
                continue;
            }
            const int x0 = static_cast<int>(std::floor(xs));
            const int y0 = static_cast<int>(std::floor(ys));
            const int x1 = std::min(w - 1, x0 + 1);
            const int y1 = std::min(h - 1, y0 + 1);
            const double fx = xs - x0;
            const double fy = ys - y0;
            const double vc =
                (1.0 - fx) * (1.0 - fy) * cur.data[static_cast<size_t>(y0) * w + x0] +
                fx * (1.0 - fy) * cur.data[static_cast<size_t>(y0) * w + x1] +
                (1.0 - fx) * fy * cur.data[static_cast<size_t>(y1) * w + x0] +
                fx * fy * cur.data[static_cast<size_t>(y1) * w + x1];
            const double vr = ref.data[static_cast<size_t>(y) * w + x];
            sum_r += vr;
            sum_c += vc;
            sum_rr += vr * vr;
            sum_cc += vc * vc;
            sum_rc += vr * vc;
            ++count;
        }
    }
    if (count < 64) return -1.0;
    const double n = static_cast<double>(count);
    const double num = n * sum_rc - sum_r * sum_c;
    const double den = std::sqrt(std::max(0.0, (n * sum_rr - sum_r * sum_r) * (n * sum_cc - sum_c * sum_c)));
    if (den < 1e-9) return 0.0;
    return num / den;
}

}  // namespace

void rgb_to_luma(const astro::RgbImageF32& img,
                 std::vector<float>& luma,
                 int max_threads) {
    const size_t n = img.pixel_count();
    luma.resize(n);
    astro::parallel_for_rows(img.height, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row_off = static_cast<size_t>(y) * static_cast<size_t>(img.width);
            for (int x = 0; x < img.width; ++x) {
                const size_t idx = row_off + static_cast<size_t>(x);
                luma[idx] = 0.299f * img.r[idx] + 0.587f * img.g[idx] + 0.114f * img.b[idx];
            }
        }
    });
}

FocusTransform estimate_breathing_transform(const std::vector<float>& ref_luma,
                                            const std::vector<float>& cur_luma,
                                            int w,
                                            int h,
                                            int max_threads) {
    FocusTransform out;
    if (w < 32 || h < 32 ||
        ref_luma.size() != static_cast<size_t>(w) * static_cast<size_t>(h) ||
        cur_luma.size() != ref_luma.size()) {
        out.success = false;
        return out;
    }

    const auto ref_pyr = build_align_pyramid(ref_luma, w, h);
    const auto cur_pyr = build_align_pyramid(cur_luma, w, h);
    if (ref_pyr.empty() || cur_pyr.size() != ref_pyr.size()) {
        out.success = false;
        return out;
    }

    double s = 1.0;
    double tx = 0.0;
    double ty = 0.0;

    for (int lvl = static_cast<int>(ref_pyr.size()) - 1; lvl >= 0; --lvl) {
        const LumaLevel& R = ref_pyr[static_cast<size_t>(lvl)];
        const LumaLevel& C = cur_pyr[static_cast<size_t>(lvl)];
        if (lvl < static_cast<int>(ref_pyr.size()) - 1) {
            const LumaLevel& prev = ref_pyr[static_cast<size_t>(lvl + 1)];
            tx *= static_cast<double>(R.w) / static_cast<double>(prev.w);
            ty *= static_cast<double>(R.h) / static_cast<double>(prev.h);
        }

        const double cx = (R.w - 1) * 0.5;
        const double cy = (R.h - 1) * 0.5;
        const double inv_scale_norm = 1.0 / std::max(1.0, std::max(cx, cy));
        const int margin = std::min(4, std::min(R.w, R.h) / 10);

        for (int iter = 0; iter < 15; ++iter) {
            double H[3][3] = {};
            double g[3] = {};
            int samples = 0;

            for (int y = margin; y < R.h - margin; ++y) {
                const double dy = y - cy;
                for (int x = margin; x < R.w - margin; ++x) {
                    const double dx = x - cx;
                    const double xs = cx + s * dx + tx;
                    const double ys = cy + s * dy + ty;
                    double cval = 0.0, ix = 0.0, iy = 0.0;
                    if (!sample_bilinear_with_grad(C.data.data(), C.w, C.h, xs, ys, cval, ix, iy)) {
                        continue;
                    }
                    const double rval = static_cast<double>(R.data[static_cast<size_t>(y) * R.w + x]);
                    const double res = cval - rval;

                    // Normalize ds Jacobian column for well-conditioned 3x3 normal matrix.
                    const double j0 = (ix * dx + iy * dy) * inv_scale_norm;
                    const double j1 = ix;
                    const double j2 = iy;

                    H[0][0] += j0 * j0; H[0][1] += j0 * j1; H[0][2] += j0 * j2;
                    H[1][1] += j1 * j1; H[1][2] += j1 * j2;
                    H[2][2] += j2 * j2;

                    g[0] -= j0 * res;
                    g[1] -= j1 * res;
                    g[2] -= j2 * res;
                    ++samples;
                }
            }

            if (samples < 64) break;
            H[1][0] = H[0][1];
            H[2][0] = H[0][2];
            H[2][1] = H[1][2];

            const double damp = 1e-4 * static_cast<double>(samples);
            H[0][0] += damp;
            H[1][1] += damp;
            H[2][2] += damp;

            double delta[3] = {};
            if (!solve_sym_3x3(H, g, delta)) break;

            const double ds = delta[0] * inv_scale_norm;
            const double dtx = delta[1];
            const double dty = delta[2];

            s = std::clamp(s + ds, 0.85, 1.15);
            tx = std::clamp(tx + dtx, -0.10 * R.w, 0.10 * R.w);
            ty = std::clamp(ty + dty, -0.10 * R.h, 0.10 * R.h);

            if (std::abs(dtx) < 1e-3 && std::abs(dty) < 1e-3 && std::abs(ds) < 1e-5) {
                break;
            }
        }
    }

    const LumaLevel& R0 = ref_pyr[0];
    const LumaLevel& C0 = cur_pyr[0];
    const double ncc_est = compute_ncc(R0, C0, s, tx, ty);
    const double ncc_id = compute_ncc(R0, C0, 1.0, 0.0, 0.0);

    const double full_tx = tx * (static_cast<double>(w) / static_cast<double>(R0.w));
    const double full_ty = ty * (static_cast<double>(h) / static_cast<double>(R0.h));

    const bool valid_bounds = (s >= 0.88 && s <= 1.12 &&
                               std::abs(full_tx) <= 0.08 * w &&
                               std::abs(full_ty) <= 0.08 * h);

    if (!valid_bounds || !std::isfinite(ncc_est) || ncc_est < ncc_id - 0.005) {
        out.scale = 1.0;
        out.tx = 0.0;
        out.ty = 0.0;
        out.ncc = std::isfinite(ncc_id) ? ncc_id : 0.0;
        out.success = valid_bounds;
        return out;
    }

    out.scale = s;
    out.tx = full_tx;
    out.ty = full_ty;
    out.ncc = ncc_est;
    out.success = true;
    return out;
}

void warp_rgb_breathing(const astro::RgbImageF32& src,
                        const FocusTransform& tf,
                        astro::RgbImageF32& dst,
                        int max_threads) {
    if (src.empty()) {
        dst = astro::RgbImageF32{};
        return;
    }
    if (std::abs(tf.scale - 1.0) < 1e-5 &&
        std::abs(tf.tx) < 1e-3 &&
        std::abs(tf.ty) < 1e-3) {
        dst = src;
        return;
    }

    const int w = src.width;
    const int h = src.height;
    dst.allocate(w, h, 0.0f);

    const double cx = (w - 1) * 0.5;
    const double cy = (h - 1) * 0.5;
    const double s = tf.scale;
    const double tx = tf.tx;
    const double ty = tf.ty;

    astro::parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const double dy = y - cy;
            const size_t row_off = static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const double dx = x - cx;
                const double xs = std::clamp(cx + s * dx + tx, 0.0, static_cast<double>(w - 1));
                const double ys = std::clamp(cy + s * dy + ty, 0.0, static_cast<double>(h - 1));

                const int ix0 = static_cast<int>(std::floor(xs));
                const int iy0 = static_cast<int>(std::floor(ys));
                const int ix1 = std::min(w - 1, ix0 + 1);
                const int iy1 = std::min(h - 1, iy0 + 1);
                const float fx = static_cast<float>(xs - ix0);
                const float fy = static_cast<float>(ys - iy0);

                const float w00 = (1.0f - fx) * (1.0f - fy);
                const float w10 = fx * (1.0f - fy);
                const float w01 = (1.0f - fx) * fy;
                const float w11 = fx * fy;

                const size_t i00 = static_cast<size_t>(iy0) * w + ix0;
                const size_t i10 = static_cast<size_t>(iy0) * w + ix1;
                const size_t i01 = static_cast<size_t>(iy1) * w + ix0;
                const size_t i11 = static_cast<size_t>(iy1) * w + ix1;

                const size_t out_i = row_off + static_cast<size_t>(x);
                dst.r[out_i] = w00 * src.r[i00] + w10 * src.r[i10] + w01 * src.r[i01] + w11 * src.r[i11];
                dst.g[out_i] = w00 * src.g[i00] + w10 * src.g[i10] + w01 * src.g[i01] + w11 * src.g[i11];
                dst.b[out_i] = w00 * src.b[i00] + w10 * src.b[i10] + w01 * src.b[i01] + w11 * src.b[i11];
            }
        }
    });
}

}  // namespace focus
