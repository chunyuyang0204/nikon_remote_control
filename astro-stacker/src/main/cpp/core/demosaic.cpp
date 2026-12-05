#include "core/demosaic.h"

#include <algorithm>

namespace astro {

namespace {

inline int mirror_same_parity(int idx, int limit) {
    if (limit <= 1) return 0;
    if (idx < 0) idx = -idx;
    if (idx >= limit) idx = 2 * (limit - 1) - idx;
    return std::clamp(idx, 0, limit - 1);
}

inline float sample_bayer(const float* data, int w, int h, int r, int c) {
    const int mr = mirror_same_parity(r, h);
    const int mc = mirror_same_parity(c, w);
    return data[static_cast<size_t>(mr) * static_cast<size_t>(w) + static_cast<size_t>(mc)];
}

}  // namespace

void demosaic_mhc(const BayerImageF32& bayer,
                  RgbImageF32& rgb,
                  int max_threads) {
    if (bayer.empty()) return;
    const int w = bayer.width;
    const int h = bayer.height;
    rgb.allocate(w, h);

    const float* src = bayer.data.data();
    const BayerPattern pat = bayer.pattern;

    parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int r = y0; r < y1; ++r) {
            const size_t row_off = static_cast<size_t>(r) * static_cast<size_t>(w);
            // Determine color of adjacent pixels on this row to distinguish G-on-R-row vs G-on-B-row.
            const int row_color0 = bayer_color_at(pat, r, 0);
            const int row_color1 = bayer_color_at(pat, r, 1);
            const bool is_r_row = (row_color0 == 0 || row_color1 == 0);

            for (int c = 0; c < w; ++c) {
                const int color = bayer_color_at(pat, r, c);
                const float center = sample_bayer(src, w, h, r, c);

                float out_r = 0.0f;
                float out_g = 0.0f;
                float out_b = 0.0f;

                if (color == 1) {
                    // Green pixel
                    out_g = center;
                    const float axial_h = sample_bayer(src, w, h, r, c - 1) +
                                          sample_bayer(src, w, h, r, c + 1);
                    const float axial_v = sample_bayer(src, w, h, r - 1, c) +
                                          sample_bayer(src, w, h, r + 1, c);
                    const float diag = sample_bayer(src, w, h, r - 1, c - 1) +
                                       sample_bayer(src, w, h, r - 1, c + 1) +
                                       sample_bayer(src, w, h, r + 1, c - 1) +
                                       sample_bayer(src, w, h, r + 1, c + 1);
                    const float far_h = sample_bayer(src, w, h, r, c - 2) +
                                        sample_bayer(src, w, h, r, c + 2);
                    const float far_v = sample_bayer(src, w, h, r - 2, c) +
                                        sample_bayer(src, w, h, r + 2, c);

                    const float h_interp = (5.0f * center + 4.0f * axial_h -
                                            (far_h + diag) + 0.5f * far_v) *
                                           0.125f;
                    const float v_interp = (5.0f * center + 4.0f * axial_v -
                                            (far_v + diag) + 0.5f * far_h) *
                                           0.125f;
                    if (is_r_row) {
                        out_r = h_interp;
                        out_b = v_interp;
                    } else {
                        out_b = h_interp;
                        out_r = v_interp;
                    }
                } else {
                    // Red (color == 0) or Blue (color == 2)
                    const float axial = sample_bayer(src, w, h, r - 1, c) +
                                        sample_bayer(src, w, h, r + 1, c) +
                                        sample_bayer(src, w, h, r, c - 1) +
                                        sample_bayer(src, w, h, r, c + 1);
                    const float diag = sample_bayer(src, w, h, r - 1, c - 1) +
                                       sample_bayer(src, w, h, r - 1, c + 1) +
                                       sample_bayer(src, w, h, r + 1, c - 1) +
                                       sample_bayer(src, w, h, r + 1, c + 1);
                    const float far_hv = sample_bayer(src, w, h, r - 2, c) +
                                         sample_bayer(src, w, h, r + 2, c) +
                                         sample_bayer(src, w, h, r, c - 2) +
                                         sample_bayer(src, w, h, r, c + 2);

                    out_g = (4.0f * center + 2.0f * axial - far_hv) * 0.125f;
                    const float opp = (6.0f * center + 2.0f * diag - 1.5f * far_hv) * 0.125f;
                    if (color == 0) {
                        out_r = center;
                        out_b = opp;
                    } else {
                        out_b = center;
                        out_r = opp;
                    }
                }

                const size_t idx = row_off + static_cast<size_t>(c);
                rgb.r[idx] = out_r;
                rgb.g[idx] = out_g;
                rgb.b[idx] = out_b;
            }
        }
    });
}

void demosaic_superpixel_bin2(const BayerImageF32& bayer,
                              RgbImageF32& rgb,
                              int max_threads) {
    if (bayer.empty()) return;
    const int bw = bayer.width;
    const int w2 = bw / 2;
    const int h2 = bayer.height / 2;
    if (w2 <= 0 || h2 <= 0) return;

    rgb.allocate(w2, h2);
    const float* src = bayer.data.data();

    // Precompute phase -> color mapping for 2x2 cell.
    int r_ph = 0, b_ph = 3, g_ph[2] = {1, 2};
    int g_cnt = 0;
    for (int dr = 0; dr < 2; ++dr) {
        for (int dc = 0; dc < 2; ++dc) {
            const int ph = (dr << 1) | dc;
            const int col = bayer_color_at(bayer.pattern, dr, dc);
            if (col == 0) r_ph = ph;
            else if (col == 2) b_ph = ph;
            else g_ph[g_cnt++] = ph;
        }
    }

    parallel_for_rows(h2, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t r0 = static_cast<size_t>(y * 2) * static_cast<size_t>(bw);
            const size_t r1 = static_cast<size_t>(y * 2 + 1) * static_cast<size_t>(bw);
            const size_t dst_row = static_cast<size_t>(y) * static_cast<size_t>(w2);
            for (int x = 0; x < w2; ++x) {
                const size_t c0 = static_cast<size_t>(x * 2);
                const float cell[4] = {
                    src[r0 + c0],
                    src[r0 + c0 + 1],
                    src[r1 + c0],
                    src[r1 + c0 + 1],
                };
                const size_t idx = dst_row + static_cast<size_t>(x);
                rgb.r[idx] = cell[r_ph];
                rgb.g[idx] = 0.5f * (cell[g_ph[0]] + cell[g_ph[1]]);
                rgb.b[idx] = cell[b_ph];
            }
        }
    });
}

}  // namespace astro
