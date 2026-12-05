#include "focus/focus_pyramid.h"

#include <algorithm>
#include <cmath>

namespace focus {

namespace {

void downsample_plane_5tap(const float* src, int sw, int sh,
                           std::vector<float>& dst, int& dw, int& dh,
                           int max_threads) {
    dw = std::max(1, (sw + 1) / 2);
    dh = std::max(1, (sh + 1) / 2);

    std::vector<float> tmp(static_cast<size_t>(dw) * static_cast<size_t>(sh), 0.0f);
    constexpr float k[5] = {1.f / 16.f, 4.f / 16.f, 6.f / 16.f, 4.f / 16.f, 1.f / 16.f};

    astro::parallel_for_rows(sh, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* srow = src + static_cast<size_t>(y) * static_cast<size_t>(sw);
            float* drow = tmp.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
            for (int x = 0; x < dw; ++x) {
                const int cx = std::min(x * 2, sw - 1);
                float sum = 0.0f;
                for (int t = -2; t <= 2; ++t) {
                    const int sx = std::clamp(cx + t, 0, sw - 1);
                    sum += k[t + 2] * srow[sx];
                }
                drow[x] = sum;
            }
        }
    });

    dst.assign(static_cast<size_t>(dw) * static_cast<size_t>(dh), 0.0f);
    astro::parallel_for_rows(dh, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int cy = std::min(y * 2, sh - 1);
            float* drow = dst.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
            for (int x = 0; x < dw; ++x) {
                float sum = 0.0f;
                for (int t = -2; t <= 2; ++t) {
                    const int sy = std::clamp(cy + t, 0, sh - 1);
                    sum += k[t + 2] * tmp[static_cast<size_t>(sy) * static_cast<size_t>(dw) + static_cast<size_t>(x)];
                }
                drow[x] = sum;
            }
        }
    });
}

// Upsamples a plane to exact target dimensions (dw, dh) matching the 2x subsampled grid.
void upsample_plane_exact(const float* src, int sw, int sh,
                          int dw, int dh,
                          std::vector<float>& dst,
                          int max_threads) {
    std::vector<float> tmp(static_cast<size_t>(dw) * static_cast<size_t>(sh), 0.0f);
    astro::parallel_for_rows(sh, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* srow = src + static_cast<size_t>(y) * static_cast<size_t>(sw);
            float* drow = tmp.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
            for (int x = 0; x < dw; ++x) {
                if ((x & 1) == 0) {
                    const int sx = std::min(x >> 1, sw - 1);
                    drow[x] = srow[sx];
                } else {
                    const int sx0 = std::min(x >> 1, sw - 1);
                    const int sx1 = std::min((x >> 1) + 1, sw - 1);
                    drow[x] = 0.5f * (srow[sx0] + srow[sx1]);
                }
            }
        }
    });

    dst.assign(static_cast<size_t>(dw) * static_cast<size_t>(dh), 0.0f);
    astro::parallel_for_rows(dh, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* drow = dst.data() + static_cast<size_t>(y) * static_cast<size_t>(dw);
            if ((y & 1) == 0) {
                const int sy = std::min(y >> 1, sh - 1);
                const float* srow = tmp.data() + static_cast<size_t>(sy) * static_cast<size_t>(dw);
                std::copy(srow, srow + dw, drow);
            } else {
                const int sy0 = std::min(y >> 1, sh - 1);
                const int sy1 = std::min((y >> 1) + 1, sh - 1);
                const float* r0 = tmp.data() + static_cast<size_t>(sy0) * static_cast<size_t>(dw);
                const float* r1 = tmp.data() + static_cast<size_t>(sy1) * static_cast<size_t>(dw);
                for (int x = 0; x < dw; ++x) {
                    drow[x] = 0.5f * (r0[x] + r1[x]);
                }
            }
        }
    });
}

void smooth_3x3_separable(const std::vector<float>& src, int w, int h,
                          std::vector<float>& dst, int max_threads) {
    std::vector<float> tmp(static_cast<size_t>(w) * static_cast<size_t>(h), 0.0f);
    astro::parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* srow = src.data() + static_cast<size_t>(y) * static_cast<size_t>(w);
            float* drow = tmp.data() + static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const int xm = std::max(0, x - 1);
                const int xp = std::min(w - 1, x + 1);
                drow[x] = 0.25f * srow[xm] + 0.5f * srow[x] + 0.25f * srow[xp];
            }
        }
    });

    dst.assign(static_cast<size_t>(w) * static_cast<size_t>(h), 0.0f);
    astro::parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int ym = std::max(0, y - 1);
            const int yp = std::min(h - 1, y + 1);
            const float* r0 = tmp.data() + static_cast<size_t>(ym) * static_cast<size_t>(w);
            const float* r1 = tmp.data() + static_cast<size_t>(y) * static_cast<size_t>(w);
            const float* r2 = tmp.data() + static_cast<size_t>(yp) * static_cast<size_t>(w);
            float* drow = dst.data() + static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                drow[x] = 0.25f * r0[x] + 0.5f * r1[x] + 0.25f * r2[x];
            }
        }
    });
}

void compute_local_energy(const std::vector<float>& lap_r,
                          const std::vector<float>& lap_g,
                          const std::vector<float>& lap_b,
                          int w,
                          int h,
                          std::vector<float>& energy_out,
                          int max_threads) {
    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<float> sq(n, 0.0f);
    astro::parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t off = static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const size_t idx = off + static_cast<size_t>(x);
                const float ly = 0.299f * lap_r[idx] + 0.587f * lap_g[idx] + 0.114f * lap_b[idx];
                sq[idx] = ly * ly;
            }
        }
    });

    std::vector<float> pass1;
    smooth_3x3_separable(sq, w, h, pass1, max_threads);
    smooth_3x3_separable(pass1, w, h, energy_out, max_threads);
}

void colormap_turbo_like(float t, uint8_t& r, uint8_t& g, uint8_t& b) {
    t = std::clamp(t, 0.0f, 1.0f);
    // Warm near (red/orange) -> mid (yellow/green) -> far (cyan/blue).
    float rf = 0.0f, gf = 0.0f, bf = 0.0f;
    if (t < 0.25f) {
        const float u = t / 0.25f;
        rf = 0.90f;
        gf = 0.20f + 0.60f * u;
        bf = 0.15f;
    } else if (t < 0.5f) {
        const float u = (t - 0.25f) / 0.25f;
        rf = 0.90f - 0.65f * u;
        gf = 0.80f + 0.12f * u;
        bf = 0.15f + 0.20f * u;
    } else if (t < 0.75f) {
        const float u = (t - 0.5f) / 0.25f;
        rf = 0.25f - 0.15f * u;
        gf = 0.92f - 0.22f * u;
        bf = 0.35f + 0.55f * u;
    } else {
        const float u = (t - 0.75f) / 0.25f;
        rf = 0.10f + 0.20f * u;
        gf = 0.70f - 0.45f * u;
        bf = 0.90f + 0.08f * u;
    }
    r = static_cast<uint8_t>(std::clamp(std::lround(rf * 255.0f), 0L, 255L));
    g = static_cast<uint8_t>(std::clamp(std::lround(gf * 255.0f), 0L, 255L));
    b = static_cast<uint8_t>(std::clamp(std::lround(bf * 255.0f), 0L, 255L));
}

}  // namespace

IncrementalFocusPyramid::IncrementalFocusPyramid(int requested_levels, int max_threads)
    : requested_levels_(requested_levels), max_threads_(max_threads) {}

void IncrementalFocusPyramid::init_dimensions(int w, int h) {
    width_ = w;
    height_ = h;
    int max_possible = 1;
    int mw = w, mh = h;
    while (std::min(mw, mh) >= 16 && max_possible < 8) {
        mw = (mw + 1) / 2;
        mh = (mh + 1) / 2;
        ++max_possible;
    }
    num_levels_ = std::clamp(requested_levels_, 2, std::max(2, max_possible));
    best_levels_.resize(static_cast<size_t>(num_levels_));

    int lw = w, lh = h;
    for (int k = 0; k < num_levels_; ++k) {
        best_levels_[static_cast<size_t>(k)].w = lw;
        best_levels_[static_cast<size_t>(k)].h = lh;
        const size_t n = static_cast<size_t>(lw) * static_cast<size_t>(lh);
        best_levels_[static_cast<size_t>(k)].r.assign(n, 0.0f);
        best_levels_[static_cast<size_t>(k)].g.assign(n, 0.0f);
        best_levels_[static_cast<size_t>(k)].b.assign(n, 0.0f);
        best_levels_[static_cast<size_t>(k)].max_energy.assign(n, 0.0f);
        lw = std::max(1, (lw + 1) / 2);
        lh = std::max(1, (lh + 1) / 2);
    }

    base_level_.w = lw;
    base_level_.h = lh;
    const size_t bn = static_cast<size_t>(lw) * static_cast<size_t>(lh);
    base_level_.r.assign(bn, 0.0f);
    base_level_.g.assign(bn, 0.0f);
    base_level_.b.assign(bn, 0.0f);
    base_level_.max_energy.assign(bn, 0.0f);

    depth_map_.assign(static_cast<size_t>(w) * static_cast<size_t>(h), 0);
}

void IncrementalFocusPyramid::ingest_frame(const astro::RgbImageF32& aligned,
                                           int frame_index,
                                           float& out_mean_sharpness,
                                           float& out_won_pixel_ratio) {
    out_mean_sharpness = 0.0f;
    out_won_pixel_ratio = 0.0f;
    if (aligned.empty()) return;

    if (empty()) {
        init_dimensions(aligned.width, aligned.height);
    }

    // Build Gaussian pyramid G[0..num_levels_]
    struct GaussLvl {
        int w = 0;
        int h = 0;
        std::vector<float> r, g, b;
    };
    std::vector<GaussLvl> gauss(static_cast<size_t>(num_levels_ + 1));
    gauss[0].w = aligned.width;
    gauss[0].h = aligned.height;
    gauss[0].r = aligned.r;
    gauss[0].g = aligned.g;
    gauss[0].b = aligned.b;

    for (int k = 0; k < num_levels_; ++k) {
        const GaussLvl& cur = gauss[static_cast<size_t>(k)];
        GaussLvl& nxt = gauss[static_cast<size_t>(k + 1)];
        int nw = 0, nh = 0;
        downsample_plane_5tap(cur.r.data(), cur.w, cur.h, nxt.r, nw, nh, max_threads_);
        downsample_plane_5tap(cur.g.data(), cur.w, cur.h, nxt.g, nw, nh, max_threads_);
        downsample_plane_5tap(cur.b.data(), cur.w, cur.h, nxt.b, nw, nh, max_threads_);
        nxt.w = nw;
        nxt.h = nh;
    }

    double lvl0_energy_sum = 0.0;
    size_t won_pixels = 0;
    std::vector<float> last_energy;

    for (int k = 0; k < num_levels_; ++k) {
        const GaussLvl& g_cur = gauss[static_cast<size_t>(k)];
        const GaussLvl& g_nxt = gauss[static_cast<size_t>(k + 1)];

        std::vector<float> up_r, up_g, up_b;
        upsample_plane_exact(g_nxt.r.data(), g_nxt.w, g_nxt.h, g_cur.w, g_cur.h, up_r, max_threads_);
        upsample_plane_exact(g_nxt.g.data(), g_nxt.w, g_nxt.h, g_cur.w, g_cur.h, up_g, max_threads_);
        upsample_plane_exact(g_nxt.b.data(), g_nxt.w, g_nxt.h, g_cur.w, g_cur.h, up_b, max_threads_);

        const size_t n = static_cast<size_t>(g_cur.w) * static_cast<size_t>(g_cur.h);
        std::vector<float> lap_r(n), lap_g(n), lap_b(n);
        astro::parallel_for_rows(g_cur.h, max_threads_, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t off = static_cast<size_t>(y) * static_cast<size_t>(g_cur.w);
                for (int x = 0; x < g_cur.w; ++x) {
                    const size_t idx = off + static_cast<size_t>(x);
                    lap_r[idx] = g_cur.r[idx] - up_r[idx];
                    lap_g[idx] = g_cur.g[idx] - up_g[idx];
                    lap_b[idx] = g_cur.b[idx] - up_b[idx];
                }
            }
        });

        std::vector<float> energy;
        compute_local_energy(lap_r, lap_g, lap_b, g_cur.w, g_cur.h, energy, max_threads_);

        if (k == 0) {
            double sum = 0.0;
            for (float e : energy) sum += e;
            lvl0_energy_sum = sum;
        }
        if (k == num_levels_ - 1) {
            last_energy = energy;
        }

        PyramidLevel& best = best_levels_[static_cast<size_t>(k)];
        if (frame_index == 0) {
            best.r = std::move(lap_r);
            best.g = std::move(lap_g);
            best.b = std::move(lap_b);
            best.max_energy = std::move(energy);
            if (k == 0) {
                std::fill(depth_map_.begin(), depth_map_.end(), static_cast<int16_t>(0));
                won_pixels = n;
            }
        } else {
            const int16_t fidx = static_cast<int16_t>(std::min(frame_index, 32767));
            for (size_t i = 0; i < n; ++i) {
                const float e_cur = energy[i];
                const float e_best = best.max_energy[i];
                if (e_cur > e_best * 1.15f) {
                    best.r[i] = lap_r[i];
                    best.g[i] = lap_g[i];
                    best.b[i] = lap_b[i];
                    best.max_energy[i] = e_cur;
                    if (k == 0) {
                        depth_map_[i] = fidx;
                        ++won_pixels;
                    }
                } else if (e_cur > e_best * 0.85f) {
                    const float w_cur = std::clamp(
                        (e_cur - 0.85f * e_best) / (0.30f * e_best + 1e-12f),
                        0.0f, 1.0f);
                    const float w_prev = 1.0f - w_cur;
                    best.r[i] = w_prev * best.r[i] + w_cur * lap_r[i];
                    best.g[i] = w_prev * best.g[i] + w_cur * lap_g[i];
                    best.b[i] = w_prev * best.b[i] + w_cur * lap_b[i];
                    if (e_cur > e_best) {
                        best.max_energy[i] = e_cur;
                        if (k == 0) {
                            depth_map_[i] = fidx;
                            ++won_pixels;
                        }
                    }
                }
            }
        }
    }

    // Fuse coarsest residual base level
    const GaussLvl& g_base = gauss[static_cast<size_t>(num_levels_)];
    const PyramidLevel& last_best = best_levels_[static_cast<size_t>(num_levels_ - 1)];
    std::vector<float> base_energy;
    int bw = 0, bh = 0;
    downsample_plane_5tap(last_energy.data(), last_best.w, last_best.h,
                          base_energy, bw, bh, max_threads_);

    const size_t bn = base_level_.r.size();
    if (frame_index == 0) {
        base_level_.r = g_base.r;
        base_level_.g = g_base.g;
        base_level_.b = g_base.b;
        base_level_.max_energy = std::move(base_energy);
    } else if (base_energy.size() == bn && g_base.r.size() == bn) {
        for (size_t i = 0; i < bn; ++i) {
            const float e_cur = base_energy[i];
            const float e_best = base_level_.max_energy[i];
            if (e_cur > e_best * 1.15f) {
                base_level_.r[i] = g_base.r[i];
                base_level_.g[i] = g_base.g[i];
                base_level_.b[i] = g_base.b[i];
                base_level_.max_energy[i] = e_cur;
            } else if (e_cur > e_best * 0.85f) {
                const float w_cur = std::clamp(
                    (e_cur - 0.85f * e_best) / (0.30f * e_best + 1e-12f),
                    0.0f, 1.0f);
                const float w_prev = 1.0f - w_cur;
                base_level_.r[i] = w_prev * base_level_.r[i] + w_cur * g_base.r[i];
                base_level_.g[i] = w_prev * base_level_.g[i] + w_cur * g_base.g[i];
                base_level_.b[i] = w_prev * base_level_.b[i] + w_cur * g_base.b[i];
                if (e_cur > e_best) {
                    base_level_.max_energy[i] = e_cur;
                }
            }
        }
    }

    const size_t n0 = static_cast<size_t>(width_) * static_cast<size_t>(height_);
    out_mean_sharpness = (n0 > 0) ? static_cast<float>(std::sqrt(lvl0_energy_sum / static_cast<double>(n0))) : 0.0f;
    out_won_pixel_ratio = (n0 > 0) ? static_cast<float>(static_cast<double>(won_pixels) / static_cast<double>(n0)) : 0.0f;
}

void IncrementalFocusPyramid::reconstruct(astro::RgbImageF32& out) const {
    if (empty()) {
        out = astro::RgbImageF32{};
        return;
    }

    int cw = base_level_.w;
    int ch = base_level_.h;
    std::vector<float> cur_r = base_level_.r;
    std::vector<float> cur_g = base_level_.g;
    std::vector<float> cur_b = base_level_.b;

    for (int k = num_levels_ - 1; k >= 0; --k) {
        const PyramidLevel& lvl = best_levels_[static_cast<size_t>(k)];
        std::vector<float> up_r, up_g, up_b;
        upsample_plane_exact(cur_r.data(), cw, ch, lvl.w, lvl.h, up_r, max_threads_);
        upsample_plane_exact(cur_g.data(), cw, ch, lvl.w, lvl.h, up_g, max_threads_);
        upsample_plane_exact(cur_b.data(), cw, ch, lvl.w, lvl.h, up_b, max_threads_);

        const size_t n = static_cast<size_t>(lvl.w) * static_cast<size_t>(lvl.h);
        cur_r.resize(n);
        cur_g.resize(n);
        cur_b.resize(n);
        astro::parallel_for_rows(lvl.h, max_threads_, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t off = static_cast<size_t>(y) * static_cast<size_t>(lvl.w);
                for (int x = 0; x < lvl.w; ++x) {
                    const size_t idx = off + static_cast<size_t>(x);
                    cur_r[idx] = up_r[idx] + lvl.r[idx];
                    cur_g[idx] = up_g[idx] + lvl.g[idx];
                    cur_b[idx] = up_b[idx] + lvl.b[idx];
                }
            }
        });
        cw = lvl.w;
        ch = lvl.h;
    }

    out.width = width_;
    out.height = height_;
    out.r = std::move(cur_r);
    out.g = std::move(cur_g);
    out.b = std::move(cur_b);
    const size_t n = out.pixel_count();
    for (size_t i = 0; i < n; ++i) {
        out.r[i] = std::clamp(out.r[i], 0.0f, 1.0f);
        out.g[i] = std::clamp(out.g[i], 0.0f, 1.0f);
        out.b[i] = std::clamp(out.b[i], 0.0f, 1.0f);
    }
}

void IncrementalFocusPyramid::render_fused_rgba8(int max_edge,
                                                 int& out_w,
                                                 int& out_h,
                                                 std::vector<uint8_t>& rgba_out) const {
    if (empty()) {
        out_w = 0;
        out_h = 0;
        rgba_out.clear();
        return;
    }

    astro::RgbImageF32 fused;
    reconstruct(fused);

    const int long_edge = std::max(fused.width, fused.height);
    if (max_edge <= 0 || long_edge <= max_edge) {
        out_w = fused.width;
        out_h = fused.height;
    } else {
        const double scale = static_cast<double>(max_edge) / static_cast<double>(long_edge);
        out_w = std::max(1, static_cast<int>(std::lround(fused.width * scale)));
        out_h = std::max(1, static_cast<int>(std::lround(fused.height * scale)));
    }

    rgba_out.assign(static_cast<size_t>(out_w) * static_cast<size_t>(out_h) * 4u, 255);
    const double sx = static_cast<double>(fused.width) / static_cast<double>(out_w);
    const double sy = static_cast<double>(fused.height) / static_cast<double>(out_h);

    astro::parallel_for_rows(out_h, max_threads_, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int src_y0 = std::clamp(static_cast<int>(std::floor(y * sy)), 0, fused.height - 1);
            const int src_y1 = std::clamp(static_cast<int>(std::ceil((y + 1) * sy)), src_y0 + 1, fused.height);
            for (int x = 0; x < out_w; ++x) {
                const int src_x0 = std::clamp(static_cast<int>(std::floor(x * sx)), 0, fused.width - 1);
                const int src_x1 = std::clamp(static_cast<int>(std::ceil((x + 1) * sx)), src_x0 + 1, fused.width);

                double sr = 0.0, sg = 0.0, sb = 0.0;
                int cnt = 0;
                for (int py = src_y0; py < src_y1; ++py) {
                    const size_t row_off = static_cast<size_t>(py) * static_cast<size_t>(fused.width);
                    for (int px = src_x0; px < src_x1; ++px) {
                        const size_t idx = row_off + static_cast<size_t>(px);
                        sr += fused.r[idx];
                        sg += fused.g[idx];
                        sb += fused.b[idx];
                        ++cnt;
                    }
                }
                const double inv = (cnt > 0) ? (255.0 / cnt) : 0.0;
                const size_t out_i = (static_cast<size_t>(y) * static_cast<size_t>(out_w) + static_cast<size_t>(x)) * 4u;
                rgba_out[out_i + 0] = static_cast<uint8_t>(std::clamp(std::lround(sr * inv), 0L, 255L));
                rgba_out[out_i + 1] = static_cast<uint8_t>(std::clamp(std::lround(sg * inv), 0L, 255L));
                rgba_out[out_i + 2] = static_cast<uint8_t>(std::clamp(std::lround(sb * inv), 0L, 255L));
                rgba_out[out_i + 3] = 255u;
            }
        }
    });
}

void IncrementalFocusPyramid::render_depth_map_rgba8(int max_edge,
                                                     int total_frames,
                                                     int& out_w,
                                                     int& out_h,
                                                     std::vector<uint8_t>& rgba_out) const {
    if (empty()) {
        out_w = 0;
        out_h = 0;
        rgba_out.clear();
        return;
    }

    const int long_edge = std::max(width_, height_);
    if (max_edge <= 0 || long_edge <= max_edge) {
        out_w = width_;
        out_h = height_;
    } else {
        const double scale = static_cast<double>(max_edge) / static_cast<double>(long_edge);
        out_w = std::max(1, static_cast<int>(std::lround(width_ * scale)));
        out_h = std::max(1, static_cast<int>(std::lround(height_ * scale)));
    }

    rgba_out.assign(static_cast<size_t>(out_w) * static_cast<size_t>(out_h) * 4u, 255);
    const double sx = static_cast<double>(width_) / static_cast<double>(out_w);
    const double sy = static_cast<double>(height_) / static_cast<double>(out_h);
    const float denom = static_cast<float>(std::max(1, total_frames - 1));

    astro::parallel_for_rows(out_h, max_threads_, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const int src_y = std::clamp(static_cast<int>(std::lround((y + 0.5) * sy - 0.5)), 0, height_ - 1);
            const size_t src_row = static_cast<size_t>(src_y) * static_cast<size_t>(width_);
            for (int x = 0; x < out_w; ++x) {
                const int src_x = std::clamp(static_cast<int>(std::lround((x + 0.5) * sx - 0.5)), 0, width_ - 1);
                const int idx_val = depth_map_[src_row + static_cast<size_t>(src_x)];
                const float t = (total_frames <= 1) ? 0.5f : static_cast<float>(idx_val) / denom;
                uint8_t r = 0, g = 0, b = 0;
                colormap_turbo_like(t, r, g, b);
                const size_t out_i = (static_cast<size_t>(y) * static_cast<size_t>(out_w) + static_cast<size_t>(x)) * 4u;
                rgba_out[out_i + 0] = r;
                rgba_out[out_i + 1] = g;
                rgba_out[out_i + 2] = b;
                rgba_out[out_i + 3] = 255u;
            }
        }
    });
}

}  // namespace focus
