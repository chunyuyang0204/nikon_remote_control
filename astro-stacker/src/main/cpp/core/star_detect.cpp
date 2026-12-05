#include "core/star_detect.h"

#include "core/stats.h"
#include <algorithm>
#include <cmath>
#include <vector>

namespace astro {

void detect_stars(const RgbImageF32& rgb,
                  int max_stars,
                  float saturation_limit,
                  std::vector<Star>& out_stars,
                  FrameQuality& out_quality,
                  int max_threads) {
    out_stars.clear();
    out_quality = FrameQuality{};
    if (rgb.empty()) return;

    const int w = rgb.width;
    const int h = rgb.height;
    const size_t n = rgb.pixel_count();

    std::vector<float> lum(n);
    parallel_for_rows(h, max_threads, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const size_t row = static_cast<size_t>(y) * static_cast<size_t>(w);
            for (int x = 0; x < w; ++x) {
                const size_t idx = row + static_cast<size_t>(x);
                lum[idx] = 0.299f * rgb.r[idx] + 0.587f * rgb.g[idx] + 0.114f * rgb.b[idx];
            }
        }
    });

    // Estimate per-channel background median and luminance MAD on strided samples.
    const size_t stride = std::max<size_t>(1, n / 24000u);
    std::vector<float> samples;
    samples.reserve(n / stride + 1);

    const float* ch[3] = {rgb.r.data(), rgb.g.data(), rgb.b.data()};
    for (int c = 0; c < 3; ++c) {
        samples.clear();
        for (size_t i = 0; i < n; i += stride) {
            samples.push_back(ch[c][i]);
        }
        out_quality.bg_median[c] = median_inplace(samples);
    }

    samples.clear();
    for (size_t i = 0; i < n; i += stride) {
        samples.push_back(lum[i]);
    }
    const float bg_lum = median_inplace(samples);
    std::vector<float> devs;
    devs.reserve(samples.size());
    for (float v : samples) {
        devs.push_back(std::abs(v - bg_lum));
    }
    const float mad = 1.4826f * median_inplace(devs);
    const float mad_eff = std::max(mad, 1.0f);
    const float detect_thresh = bg_lum + 6.0f * mad_eff;

    const int margin = std::min(16, std::min(w, h) / 10);
    if (w <= 2 * margin + 4 || h <= 2 * margin + 4) {
        return;
    }

    // Collect local peaks in 5x5 neighborhood.
    std::vector<Star> candidates;
    for (int y = margin; y < h - margin; ++y) {
        const size_t row = static_cast<size_t>(y) * static_cast<size_t>(w);
        for (int x = margin; x < w - margin; ++x) {
            const float val = lum[row + static_cast<size_t>(x)];
            if (val < detect_thresh || val >= saturation_limit) {
                continue;
            }
            bool is_peak = true;
            for (int dy = -2; dy <= 2 && is_peak; ++dy) {
                const size_t nrow = static_cast<size_t>(y + dy) * static_cast<size_t>(w);
                for (int dx = -2; dx <= 2; ++dx) {
                    if (dx == 0 && dy == 0) continue;
                    const float nv = lum[nrow + static_cast<size_t>(x + dx)];
                    if (nv > val || (nv == val && (dy < 0 || (dy == 0 && dx < 0)))) {
                        is_peak = false;
                        break;
                    }
                }
            }
            if (!is_peak) continue;

            // Reject single-pixel hot spikes: require >= 2 axial neighbors above 15% peak excess.
            const float excess = val - bg_lum;
            const float nbr_thresh = bg_lum + 0.15f * excess;
            int bright_nbrs = 0;
            if (lum[static_cast<size_t>(y - 1) * w + x] > nbr_thresh) ++bright_nbrs;
            if (lum[static_cast<size_t>(y + 1) * w + x] > nbr_thresh) ++bright_nbrs;
            if (lum[row + x - 1] > nbr_thresh) ++bright_nbrs;
            if (lum[row + x + 1] > nbr_thresh) ++bright_nbrs;
            if (bright_nbrs < 2) continue;

            // Compute sub-pixel centroid & second moments in +/-5 window.
            constexpr int kWin = 5;
            double sw = 0.0, sx = 0.0, sy = 0.0;
            for (int dy = -kWin; dy <= kWin; ++dy) {
                const int py = y + dy;
                if (py < 0 || py >= h) continue;
                const size_t nrow = static_cast<size_t>(py) * static_cast<size_t>(w);
                for (int dx = -kWin; dx <= kWin; ++dx) {
                    const int px = x + dx;
                    if (px < 0 || px >= w) continue;
                    const float wval = lum[nrow + static_cast<size_t>(px)] - bg_lum;
                    if (wval > 0.5f * mad_eff) {
                        sw += wval;
                        sx += wval * static_cast<double>(px);
                        sy += wval * static_cast<double>(py);
                    }
                }
            }
            if (sw <= 0.0) continue;
            const double cx = sx / sw;
            const double cy = sy / sw;

            double mxx = 0.0, myy = 0.0, mxy = 0.0;
            for (int dy = -kWin; dy <= kWin; ++dy) {
                const int py = y + dy;
                if (py < 0 || py >= h) continue;
                const size_t nrow = static_cast<size_t>(py) * static_cast<size_t>(w);
                for (int dx = -kWin; dx <= kWin; ++dx) {
                    const int px = x + dx;
                    if (px < 0 || px >= w) continue;
                    const float wval = lum[nrow + static_cast<size_t>(px)] - bg_lum;
                    if (wval > 0.5f * mad_eff) {
                        const double ddx = static_cast<double>(px) - cx;
                        const double ddy = static_cast<double>(py) - cy;
                        mxx += wval * ddx * ddx;
                        myy += wval * ddy * ddy;
                        mxy += wval * ddx * ddy;
                    }
                }
            }
            mxx /= sw;
            myy /= sw;
            mxy /= sw;

            const double trace = mxx + myy;
            const double diff = mxx - myy;
            const double disc = std::sqrt(std::max(0.0, diff * diff + 4.0 * mxy * mxy));
            const double lam1 = 0.5 * (trace + disc);
            const double lam2 = std::max(0.0, 0.5 * (trace - disc));
            if (lam1 <= 1e-6) continue;

            const float fwhm = static_cast<float>(2.354820045 * std::sqrt(0.5 * (lam1 + lam2)));
            const float ecc = static_cast<float>(std::sqrt(std::max(0.0, 1.0 - lam2 / lam1)));

            if (fwhm < 0.8f || fwhm > 25.0f) continue;

            Star s;
            s.x = static_cast<float>(cx);
            s.y = static_cast<float>(cy);
            s.flux = static_cast<float>(sw);
            s.peak = val - bg_lum;
            s.fwhm = fwhm;
            s.eccentricity = ecc;
            candidates.push_back(s);
        }
    }

    // Sort by flux descending and deduplicate within 6 px.
    std::sort(candidates.begin(), candidates.end(),
              [](const Star& a, const Star& b) { return a.flux > b.flux; });

    out_stars.reserve(static_cast<size_t>(std::min<int>(max_stars, static_cast<int>(candidates.size()))));
    for (const auto& c : candidates) {
        bool too_close = false;
        for (const auto& kept : out_stars) {
            const float dx = c.x - kept.x;
            const float dy = c.y - kept.y;
            if (dx * dx + dy * dy < 36.0f) {
                too_close = true;
                break;
            }
        }
        if (!too_close) {
            out_stars.push_back(c);
            if (static_cast<int>(out_stars.size()) >= max_stars) break;
        }
    }

    out_quality.star_count = static_cast<int>(out_stars.size());
    if (!out_stars.empty()) {
        std::vector<float> fwhms;
        std::vector<float> eccs;
        fwhms.reserve(out_stars.size());
        eccs.reserve(out_stars.size());
        for (const auto& s : out_stars) {
            fwhms.push_back(s.fwhm);
            eccs.push_back(s.eccentricity);
        }
        out_quality.median_fwhm = median_inplace(fwhms);
        out_quality.median_eccentricity = median_inplace(eccs);
    }
}

}  // namespace astro
