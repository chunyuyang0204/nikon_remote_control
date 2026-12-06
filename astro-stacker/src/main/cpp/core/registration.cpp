#include "core/registration.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>
#include <random>
#include <utility>
#include <vector>

namespace astro {

namespace {

struct TriangleDesc {
    float r21 = 0.0f;
    float r31 = 0.0f;
    int chirality = 1;
    int v[3] = {0, 0, 0};  // v[0]=opp longest, v[1]=opp mid, v[2]=opp shortest
};

std::vector<TriangleDesc> build_triangles(const std::vector<Star>& stars, int max_n) {
    const int n = std::min(max_n, static_cast<int>(stars.size()));
    std::vector<TriangleDesc> tris;
    if (n < 3) return tris;
    tris.reserve(static_cast<size_t>(n * (n - 1) * (n - 2) / 6));

    for (int i = 0; i < n; ++i) {
        for (int j = i + 1; j < n; ++j) {
            for (int k = j + 1; k < n; ++k) {
                const float dx_jk = stars[k].x - stars[j].x;
                const float dy_jk = stars[k].y - stars[j].y;
                const float dx_ik = stars[k].x - stars[i].x;
                const float dy_ik = stars[k].y - stars[i].y;
                const float dx_ij = stars[j].x - stars[i].x;
                const float dy_ij = stars[j].y - stars[i].y;

                struct Edge {
                    float len;
                    int opp;
                };
                std::array<Edge, 3> edges = {{
                    {std::hypot(dx_jk, dy_jk), i},
                    {std::hypot(dx_ik, dy_ik), j},
                    {std::hypot(dx_ij, dy_ij), k},
                }};
                std::sort(edges.begin(), edges.end(),
                          [](const Edge& a, const Edge& b) { return a.len > b.len; });

                const float d1 = edges[0].len;
                const float d2 = edges[1].len;
                const float d3 = edges[2].len;
                if (d1 < 20.0f || d3 < 0.12f * d1) continue;

                const int v0 = edges[0].opp;
                const int v1 = edges[1].opp;
                const int v2 = edges[2].opp;
                const float cross =
                    (stars[v1].x - stars[v0].x) * (stars[v2].y - stars[v0].y) -
                    (stars[v1].y - stars[v0].y) * (stars[v2].x - stars[v0].x);
                if (std::abs(cross) < 25.0f) continue;

                TriangleDesc td;
                td.r21 = d2 / d1;
                td.r31 = d3 / d1;
                td.chirality = (cross > 0.0f) ? 1 : -1;
                td.v[0] = v0;
                td.v[1] = v1;
                td.v[2] = v2;
                tris.push_back(td);
            }
        }
    }
    return tris;
}

bool solve_3x3(double A[3][3], double b[3], double x[3]) {
    double M[3][4];
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 3; ++c) M[r][c] = A[r][c];
        M[r][3] = b[r];
    }
    for (int col = 0; col < 3; ++col) {
        int piv = col;
        double best = std::abs(M[col][col]);
        for (int r = col + 1; r < 3; ++r) {
            if (std::abs(M[r][col]) > best) {
                best = std::abs(M[r][col]);
                piv = r;
            }
        }
        if (best < 1e-12) return false;
        if (piv != col) {
            for (int c = col; c < 4; ++c) std::swap(M[col][c], M[piv][c]);
        }
        const double inv_diag = 1.0 / M[col][col];
        for (int c = col; c < 4; ++c) M[col][c] *= inv_diag;
        for (int r = 0; r < 3; ++r) {
            if (r == col) continue;
            const double factor = M[r][col];
            for (int c = col; c < 4; ++c) {
                M[r][c] -= factor * M[col][c];
            }
        }
    }
    for (int i = 0; i < 3; ++i) x[i] = M[i][3];
    return true;
}

bool fit_affine_least_squares(const std::vector<std::pair<int, int>>& pairs,
                              const std::vector<Star>& frame_stars,
                              const std::vector<Star>& ref_stars,
                              Affine2D& out) {
    if (pairs.size() < 3) return false;
    double ATA[3][3] = {{0, 0, 0}, {0, 0, 0}, {0, 0, 0}};
    double ATbx[3] = {0, 0, 0};
    double ATby[3] = {0, 0, 0};

    for (const auto& pr : pairs) {
        const double x = frame_stars[static_cast<size_t>(pr.first)].x;
        const double y = frame_stars[static_cast<size_t>(pr.first)].y;
        const double rx = ref_stars[static_cast<size_t>(pr.second)].x;
        const double ry = ref_stars[static_cast<size_t>(pr.second)].y;
        const double row[3] = {x, y, 1.0};
        for (int r = 0; r < 3; ++r) {
            for (int c = 0; c < 3; ++c) {
                ATA[r][c] += row[r] * row[c];
            }
            ATbx[r] += row[r] * rx;
            ATby[r] += row[r] * ry;
        }
    }

    double sol_x[3] = {1.0, 0.0, 0.0};
    double sol_y[3] = {0.0, 1.0, 0.0};
    double ATA_copy[3][3];
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 3; ++c) ATA_copy[r][c] = ATA[r][c];
    }
    if (!solve_3x3(ATA, ATbx, sol_x)) return false;
    if (!solve_3x3(ATA_copy, ATby, sol_y)) return false;

    out.a00 = sol_x[0];
    out.a01 = sol_x[1];
    out.tx = sol_x[2];
    out.a10 = sol_y[0];
    out.a11 = sol_y[1];
    out.ty = sol_y[2];

    const double det = out.a00 * out.a11 - out.a01 * out.a10;
    if (det <= 0.0) return false;
    const double scale = std::sqrt(det);
    if (scale < 0.80 || scale > 1.25) return false;
    return true;
}

void evaluate_inliers(const Affine2D& aff,
                      const std::vector<Star>& frame_stars,
                      const std::vector<Star>& ref_stars,
                      double thresh_px,
                      std::vector<std::pair<int, int>>& out_pairs,
                      float& out_rms) {
    out_pairs.clear();
    const double thresh_sq = thresh_px * thresh_px;
    double sum_sq = 0.0;
    for (int fi = 0; fi < static_cast<int>(frame_stars.size()); ++fi) {
        double px = 0.0, py = 0.0;
        aff.apply(frame_stars[static_cast<size_t>(fi)].x,
                  frame_stars[static_cast<size_t>(fi)].y, px, py);
        double best_d2 = thresh_sq;
        int best_ri = -1;
        for (int ri = 0; ri < static_cast<int>(ref_stars.size()); ++ri) {
            const double dx = px - ref_stars[static_cast<size_t>(ri)].x;
            const double dy = py - ref_stars[static_cast<size_t>(ri)].y;
            const double d2 = dx * dx + dy * dy;
            if (d2 < best_d2) {
                best_d2 = d2;
                best_ri = ri;
            }
        }
        if (best_ri >= 0) {
            out_pairs.emplace_back(fi, best_ri);
            sum_sq += best_d2;
        }
    }
    out_rms = out_pairs.empty()
                  ? std::numeric_limits<float>::infinity()
                  : static_cast<float>(std::sqrt(sum_sq / static_cast<double>(out_pairs.size())));
}

}  // namespace

FrameRegistration register_stars_affine(const std::vector<Star>& ref_stars,
                                        const std::vector<Star>& frame_stars,
                                        const StackConfig& cfg) {
    FrameRegistration reg;
    if (ref_stars.size() < 4 || frame_stars.size() < 4) {
        return reg;
    }

    constexpr int kAsterismStars = 36;
    const int n_ref = std::min(kAsterismStars, static_cast<int>(ref_stars.size()));
    const int n_frm = std::min(kAsterismStars, static_cast<int>(frame_stars.size()));

    std::vector<TriangleDesc> ref_tris = build_triangles(ref_stars, n_ref);
    std::vector<TriangleDesc> frm_tris = build_triangles(frame_stars, n_frm);
    if (ref_tris.empty() || frm_tris.empty()) {
        return reg;
    }

    std::sort(ref_tris.begin(), ref_tris.end(),
              [](const TriangleDesc& a, const TriangleDesc& b) { return a.r21 < b.r21; });

    constexpr float kTol = 0.015f;
    std::vector<int> votes(static_cast<size_t>(n_frm) * static_cast<size_t>(n_ref), 0);

    for (const auto& ft : frm_tris) {
        const float low_r21 = ft.r21 - kTol;
        auto it = std::lower_bound(
            ref_tris.begin(), ref_tris.end(), low_r21,
            [](const TriangleDesc& t, float val) { return t.r21 < val; });
        for (; it != ref_tris.end() && it->r21 <= ft.r21 + kTol; ++it) {
            if (it->chirality != ft.chirality) continue;
            if (std::abs(it->r31 - ft.r31) <= kTol) {
                for (int k = 0; k < 3; ++k) {
                    votes[static_cast<size_t>(ft.v[k]) * static_cast<size_t>(n_ref) +
                          static_cast<size_t>(it->v[k])] += 1;
                }
            }
        }
    }

    struct VotedPair {
        int fi;
        int ri;
        int score;
    };
    std::vector<VotedPair> candidates;
    candidates.reserve(static_cast<size_t>(n_frm));
    for (int fi = 0; fi < n_frm; ++fi) {
        int best_ri = -1;
        int best_score = 1;
        for (int ri = 0; ri < n_ref; ++ri) {
            const int sc = votes[static_cast<size_t>(fi) * static_cast<size_t>(n_ref) +
                                 static_cast<size_t>(ri)];
            if (sc > best_score) {
                best_score = sc;
                best_ri = ri;
            }
        }
        if (best_ri >= 0) {
            candidates.push_back(VotedPair{fi, best_ri, best_score});
        }
    }

    std::sort(candidates.begin(), candidates.end(),
              [](const VotedPair& a, const VotedPair& b) { return a.score > b.score; });
    if (candidates.size() > 30u) candidates.resize(30u);
    if (candidates.size() < 3u) {
        return reg;
    }

    std::mt19937 rng(42);
    const int num_cand = static_cast<int>(candidates.size());
    std::uniform_int_distribution<int> dist(0, num_cand - 1);

    int best_inliers = 0;
    float best_rms = std::numeric_limits<float>::infinity();
    Affine2D best_aff;
    std::vector<std::pair<int, int>> tmp_pairs;
    std::vector<std::pair<int, int>> sample_pairs(3);

    constexpr int kRansacIters = 400;
    constexpr double kInlierThreshPx = 2.5;

    for (int iter = 0; iter < kRansacIters; ++iter) {
        int i0 = dist(rng);
        int i1 = dist(rng);
        int i2 = dist(rng);
        if (i0 == i1 || i1 == i2 || i0 == i2) continue;

        sample_pairs[0] = {candidates[static_cast<size_t>(i0)].fi, candidates[static_cast<size_t>(i0)].ri};
        sample_pairs[1] = {candidates[static_cast<size_t>(i1)].fi, candidates[static_cast<size_t>(i1)].ri};
        sample_pairs[2] = {candidates[static_cast<size_t>(i2)].fi, candidates[static_cast<size_t>(i2)].ri};

        Affine2D aff;
        if (!fit_affine_least_squares(sample_pairs, frame_stars, ref_stars, aff)) {
            continue;
        }
        float rms = 0.0f;
        evaluate_inliers(aff, frame_stars, ref_stars, kInlierThreshPx, tmp_pairs, rms);
        const int inl = static_cast<int>(tmp_pairs.size());
        if (inl > best_inliers || (inl == best_inliers && rms < best_rms)) {
            best_inliers = inl;
            best_rms = rms;
            best_aff = aff;
        }
    }

    if (best_inliers < std::min(4, cfg.min_stars)) {
        return reg;
    }

    // Refine with all inliers using least squares.
    evaluate_inliers(best_aff, frame_stars, ref_stars, kInlierThreshPx, tmp_pairs, best_rms);
    Affine2D refined;
    if (fit_affine_least_squares(tmp_pairs, frame_stars, ref_stars, refined)) {
        float refined_rms = 0.0f;
        std::vector<std::pair<int, int>> refined_pairs;
        evaluate_inliers(refined, frame_stars, ref_stars, kInlierThreshPx, refined_pairs, refined_rms);
        if (static_cast<int>(refined_pairs.size()) >= best_inliers) {
            best_aff = refined;
            best_inliers = static_cast<int>(refined_pairs.size());
            best_rms = refined_rms;
        }
    }

    reg.success = (best_inliers >= std::min(4, cfg.min_stars)) && (best_rms <= cfg.max_rms_px);
    reg.inlier_count = best_inliers;
    reg.rms_error_px = best_rms;
    reg.alignment_score = reg.success ? 1.0f : 0.0f;
    reg.to_ref = best_aff;
    return reg;
}

namespace {

std::vector<float> downsample_box(const std::vector<float>& src, int sw, int sh, int dw, int dh) {
    std::vector<float> dst(static_cast<size_t>(dw) * static_cast<size_t>(dh), 0.0f);
    const double sx = static_cast<double>(sw) / static_cast<double>(dw);
    const double sy = static_cast<double>(sh) / static_cast<double>(dh);
    for (int y = 0; y < dh; ++y) {
        const int y0 = std::min(sh - 1, static_cast<int>(y * sy));
        const int y1 = std::min(sh, std::max(y0 + 1, static_cast<int>((y + 1) * sy)));
        for (int x = 0; x < dw; ++x) {
            const int x0 = std::min(sw - 1, static_cast<int>(x * sx));
            const int x1 = std::min(sw, std::max(x0 + 1, static_cast<int>((x + 1) * sx)));
            double sum = 0.0;
            int cnt = 0;
            for (int iy = y0; iy < y1; ++iy) {
                const size_t row = static_cast<size_t>(iy) * static_cast<size_t>(sw);
                for (int ix = x0; ix < x1; ++ix) {
                    sum += src[row + static_cast<size_t>(ix)];
                    ++cnt;
                }
            }
            dst[static_cast<size_t>(y) * static_cast<size_t>(dw) + static_cast<size_t>(x)] =
                static_cast<float>(sum / static_cast<double>(std::max(1, cnt)));
        }
    }
    return dst;
}

void normalize_zero_mean_unit_std(std::vector<float>& buf) {
    if (buf.empty()) return;
    double sum = 0.0;
    for (float v : buf) sum += v;
    const double mean = sum / static_cast<double>(buf.size());
    double var = 0.0;
    for (float v : buf) {
        const double d = v - mean;
        var += d * d;
    }
    const double std_dev = std::max(1e-3, std::sqrt(var / static_cast<double>(buf.size())));
    const float inv_std = static_cast<float>(1.0 / std_dev);
    const float mean_f = static_cast<float>(mean);
    for (float& v : buf) {
        v = (v - mean_f) * inv_std;
    }
}

inline bool sample_bilinear(const PyramidLevel& lvl, double x, double y, float& out_val) {
    if (x < 0.0 || y < 0.0 || x > static_cast<double>(lvl.width - 1) ||
        y > static_cast<double>(lvl.height - 1)) {
        return false;
    }
    const int x0 = std::min(lvl.width - 2, static_cast<int>(x));
    const int y0 = std::min(lvl.height - 2, static_cast<int>(y));
    const float fx = static_cast<float>(x - x0);
    const float fy = static_cast<float>(y - y0);
    const size_t i00 = static_cast<size_t>(y0) * static_cast<size_t>(lvl.width) + static_cast<size_t>(x0);
    const size_t i10 = i00 + 1;
    const size_t i01 = i00 + static_cast<size_t>(lvl.width);
    const size_t i11 = i01 + 1;
    out_val = (1.0f - fx) * (1.0f - fy) * lvl.norm_gray[i00] +
              fx * (1.0f - fy) * lvl.norm_gray[i10] +
              (1.0f - fx) * fy * lvl.norm_gray[i01] +
              fx * fy * lvl.norm_gray[i11];
    return true;
}

float eval_zncc_rigid(const PyramidLevel& ref_lvl,
                      const PyramidLevel& frm_lvl,
                      double tx,
                      double ty,
                      double theta,
                      int stride) {
    const int w = ref_lvl.width;
    const int h = ref_lvl.height;
    const double cx = w * 0.5;
    const double cy = h * 0.5;
    const double c = std::cos(theta);
    const double s = std::sin(theta);

    const int margin_x = std::max(2, w / 10);
    const int margin_y = std::max(2, h / 10);

    double sr = 0.0, sf = 0.0, srr = 0.0, sff = 0.0, srf = 0.0;
    int cnt = 0;
    for (int ry = margin_y; ry < h - margin_y; ry += stride) {
        const double uy = ry - cy - ty;
        const size_t rrow = static_cast<size_t>(ry) * static_cast<size_t>(w);
        for (int rx = margin_x; rx < w - margin_x; rx += stride) {
            const double ux = rx - cx - tx;
            const double fx = cx + c * ux + s * uy;
            const double fy = cy - s * ux + c * uy;
            float fv = 0.0f;
            if (!sample_bilinear(frm_lvl, fx, fy, fv)) continue;
            const float rv = ref_lvl.norm_gray[rrow + static_cast<size_t>(rx)];
            sr += rv;
            sf += fv;
            srr += static_cast<double>(rv) * static_cast<double>(rv);
            sff += static_cast<double>(fv) * static_cast<double>(fv);
            srf += static_cast<double>(rv) * static_cast<double>(fv);
            ++cnt;
        }
    }
    if (cnt < 16) return -1.0f;
    const double inv_n = 1.0 / static_cast<double>(cnt);
    const double mr = sr * inv_n;
    const double mf = sf * inv_n;
    const double vr = std::max(0.0, srr * inv_n - mr * mr);
    const double vf = std::max(0.0, sff * inv_n - mf * mf);
    const double denom = std::sqrt(vr * vf);
    if (denom < 1e-6) return 0.0f;
    return static_cast<float>((srf * inv_n - mr * mf) / denom);
}

float eval_robust_zncc_rigid(const PyramidLevel& ref_lvl,
                             const PyramidLevel& frm_lvl,
                             double tx,
                             double ty,
                             double theta,
                             int stride) {
    const int w = ref_lvl.width;
    const int h = ref_lvl.height;
    const double cx = w * 0.5;
    const double cy = h * 0.5;
    const double c = std::cos(theta);
    const double s = std::sin(theta);

    const int margin_x = std::max(2, w / 10);
    const int margin_y = std::max(2, h / 10);

    struct Sample {
        float r;
        float f;
        float diff2;
    };
    std::vector<Sample> samples;
    samples.reserve(static_cast<size_t>((w / stride) * (h / stride)));

    for (int ry = margin_y; ry < h - margin_y; ry += stride) {
        const double uy = ry - cy - ty;
        const size_t rrow = static_cast<size_t>(ry) * static_cast<size_t>(w);
        for (int rx = margin_x; rx < w - margin_x; rx += stride) {
            const double ux = rx - cx - tx;
            const double fx = cx + c * ux + s * uy;
            const double fy = cy - s * ux + c * uy;
            float fv = 0.0f;
            if (!sample_bilinear(frm_lvl, fx, fy, fv)) continue;
            const float rv = ref_lvl.norm_gray[rrow + static_cast<size_t>(rx)];
            const float d = fv - rv;
            samples.push_back(Sample{rv, fv, d * d});
        }
    }
    if (samples.size() < 20u) return -1.0f;

    const size_t keep_n = std::max<size_t>(16u, (samples.size() * 90u) / 100u);
    std::nth_element(samples.begin(),
                     samples.begin() + static_cast<std::ptrdiff_t>(keep_n - 1),
                     samples.end(),
                     [](const Sample& a, const Sample& b) { return a.diff2 < b.diff2; });

    double sr = 0.0, sf = 0.0, srr = 0.0, sff = 0.0, srf = 0.0;
    for (size_t i = 0; i < keep_n; ++i) {
        const float rv = samples[i].r;
        const float fv = samples[i].f;
        sr += rv;
        sf += fv;
        srr += static_cast<double>(rv) * static_cast<double>(rv);
        sff += static_cast<double>(fv) * static_cast<double>(fv);
        srf += static_cast<double>(rv) * static_cast<double>(fv);
    }
    const double inv_n = 1.0 / static_cast<double>(keep_n);
    const double mr = sr * inv_n;
    const double mf = sf * inv_n;
    const double vr = std::max(0.0, srr * inv_n - mr * mr);
    const double vf = std::max(0.0, sff * inv_n - mf * mf);
    const double denom = std::sqrt(vr * vf);
    if (denom < 1e-6) return 0.0f;
    return static_cast<float>((srf * inv_n - mr * mf) / denom);
}

void refine_rigid_gn(const PyramidLevel& ref_lvl,
                     const PyramidLevel& frm_lvl,
                     double& tx,
                     double& ty,
                     double& theta,
                     int max_iters) {
    const int w = ref_lvl.width;
    const int h = ref_lvl.height;
    if (w < 16 || h < 16) return;

    const double cx = w * 0.5;
    const double cy = h * 0.5;
    const int margin_x = std::max(4, w / 10);
    const int margin_y = std::max(4, h / 10);
    const size_t area = static_cast<size_t>(w) * static_cast<size_t>(h);
    const int stride = (area > 400000u) ? 3 : ((area > 100000u) ? 2 : 1);

    for (int iter = 0; iter < max_iters; ++iter) {
        const double c = std::cos(theta);
        const double s = std::sin(theta);

        double H[3][3] = {{1e-3, 0, 0}, {0, 1e-3, 0}, {0, 0, 1e-3}};
        double g[3] = {0, 0, 0};
        int used = 0;

        for (int ry = margin_y; ry < h - margin_y; ry += stride) {
            const double uy = ry - cy - ty;
            const size_t rrow = static_cast<size_t>(ry) * static_cast<size_t>(w);
            for (int rx = margin_x; rx < w - margin_x; rx += stride) {
                const double ux = rx - cx - tx;
                const double fx = cx + c * ux + s * uy;
                const double fy = cy - s * ux + c * uy;

                float fv = 0.0f, fx_p = 0.0f, fx_m = 0.0f, fy_p = 0.0f, fy_m = 0.0f;
                if (!sample_bilinear(frm_lvl, fx, fy, fv) ||
                    !sample_bilinear(frm_lvl, fx + 1.0, fy, fx_p) ||
                    !sample_bilinear(frm_lvl, fx - 1.0, fy, fx_m) ||
                    !sample_bilinear(frm_lvl, fx, fy + 1.0, fy_p) ||
                    !sample_bilinear(frm_lvl, fx, fy - 1.0, fy_m)) {
                    continue;
                }

                const double gx = 0.5 * static_cast<double>(fx_p - fx_m);
                const double gy = 0.5 * static_cast<double>(fy_p - fy_m);
                const double err = static_cast<double>(fv - ref_lvl.norm_gray[rrow + static_cast<size_t>(rx)]);
                // Cauchy/Huber-like robust weight suppresses moving foreground objects
                const double rw = 1.0 / (1.0 + (err * err) * 0.25);

                const double j0 = gx * (-c) + gy * s;
                const double j1 = gx * (-s) + gy * (-c);
                const double j2 = gx * (fy - cy) - gy * (fx - cx);
                const double J[3] = {j0, j1, j2};

                for (int r = 0; r < 3; ++r) {
                    for (int col = 0; col < 3; ++col) {
                        H[r][col] += rw * J[r] * J[col];
                    }
                    g[r] -= rw * J[r] * err;
                }
                ++used;
            }
        }
        if (used < 20) break;

        double dp[3] = {0.0, 0.0, 0.0};
        if (!solve_3x3(H, g, dp)) break;

        // Clamp step to keep optimization stable
        dp[0] = std::clamp(dp[0], -8.0, 8.0);
        dp[1] = std::clamp(dp[1], -8.0, 8.0);
        dp[2] = std::clamp(dp[2], -0.05, 0.05);

        tx += dp[0];
        ty += dp[1];
        theta += dp[2];

        if (std::abs(dp[0]) < 1e-3 && std::abs(dp[1]) < 1e-3 && std::abs(dp[2]) < 1e-5) {
            break;
        }
    }
}

}  // namespace

ImagePyramidRef build_image_pyramid(const RgbImageF32& rgb,
                                    int max_work_edge,
                                    int max_threads) {
    ImagePyramidRef pyr;
    if (rgb.empty()) return pyr;

    pyr.full_width = rgb.width;
    pyr.full_height = rgb.height;

    const int long_edge = std::max(rgb.width, rgb.height);
    int work_w = rgb.width;
    int work_h = rgb.height;
    if (long_edge > max_work_edge) {
        const double sc = static_cast<double>(max_work_edge) / static_cast<double>(long_edge);
        work_w = std::max(16, static_cast<int>(std::lround(rgb.width * sc)));
        work_h = std::max(16, static_cast<int>(std::lround(rgb.height * sc)));
    }

    std::vector<float> work_gray(static_cast<size_t>(work_w) * static_cast<size_t>(work_h));
    if (work_w == rgb.width && work_h == rgb.height) {
        parallel_for_rows(work_h, max_threads, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const size_t row = static_cast<size_t>(y) * static_cast<size_t>(work_w);
                for (int x = 0; x < work_w; ++x) {
                    const size_t idx = row + static_cast<size_t>(x);
                    work_gray[idx] = 0.299f * rgb.r[idx] + 0.587f * rgb.g[idx] + 0.114f * rgb.b[idx];
                }
            }
        });
    } else {
        const double sx = static_cast<double>(rgb.width) / static_cast<double>(work_w);
        const double sy = static_cast<double>(rgb.height) / static_cast<double>(work_h);
        parallel_for_rows(work_h, max_threads, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                const int sy0 = std::min(rgb.height - 1, static_cast<int>(y * sy));
                const int sy1 = std::min(rgb.height, std::max(sy0 + 1, static_cast<int>((y + 1) * sy)));
                for (int x = 0; x < work_w; ++x) {
                    const int sx0 = std::min(rgb.width - 1, static_cast<int>(x * sx));
                    const int sx1 = std::min(rgb.width, std::max(sx0 + 1, static_cast<int>((x + 1) * sx)));
                    double sum = 0.0;
                    int cnt = 0;
                    for (int iy = sy0; iy < sy1; ++iy) {
                        const size_t row = static_cast<size_t>(iy) * static_cast<size_t>(rgb.width);
                        for (int ix = sx0; ix < sx1; ++ix) {
                            const size_t idx = row + static_cast<size_t>(ix);
                            sum += 0.299 * rgb.r[idx] + 0.587 * rgb.g[idx] + 0.114 * rgb.b[idx];
                            ++cnt;
                        }
                    }
                    work_gray[static_cast<size_t>(y) * static_cast<size_t>(work_w) + static_cast<size_t>(x)] =
                        static_cast<float>(sum / static_cast<double>(std::max(1, cnt)));
                }
            }
        });
    }

    std::vector<float> cur_raw = std::move(work_gray);
    int cur_w = work_w;
    int cur_h = work_h;

    while (true) {
        PyramidLevel lvl;
        lvl.width = cur_w;
        lvl.height = cur_h;
        lvl.norm_gray = cur_raw;
        normalize_zero_mean_unit_std(lvl.norm_gray);
        pyr.levels.push_back(std::move(lvl));

        if (std::max(cur_w, cur_h) <= 160 || std::min(cur_w, cur_h) <= 48) {
            break;
        }
        const int next_w = std::max(24, cur_w / 2);
        const int next_h = std::max(24, cur_h / 2);
        cur_raw = downsample_box(cur_raw, cur_w, cur_h, next_w, next_h);
        cur_w = next_w;
        cur_h = next_h;
    }

    return pyr;
}

FrameRegistration register_image_pyramid(const ImagePyramidRef& ref_pyr,
                                         const RgbImageF32& frame_rgb,
                                         const StackConfig& cfg) {
    FrameRegistration reg;
    if (ref_pyr.empty() || frame_rgb.empty() ||
        ref_pyr.full_width != frame_rgb.width || ref_pyr.full_height != frame_rgb.height) {
        return reg;
    }

    const ImagePyramidRef frm_pyr = build_image_pyramid(frame_rgb, 1536, cfg.max_threads);
    if (frm_pyr.levels.size() != ref_pyr.levels.size()) {
        return reg;
    }

    const int num_levels = static_cast<int>(ref_pyr.levels.size());
    const auto& coarsest_ref = ref_pyr.levels.back();
    const auto& coarsest_frm = frm_pyr.levels.back();

    // Coarse global translation search on coarsest level
    const int max_shift = std::max(4, std::min(coarsest_ref.width, coarsest_ref.height) / 6);
    double best_tx = 0.0;
    double best_ty = 0.0;
    float best_zncc = -2.0f;

    for (int dy = -max_shift; dy <= max_shift; dy += 2) {
        for (int dx = -max_shift; dx <= max_shift; dx += 2) {
            const float z = eval_zncc_rigid(coarsest_ref, coarsest_frm, dx, dy, 0.0, 2);
            if (z > best_zncc) {
                best_zncc = z;
                best_tx = dx;
                best_ty = dy;
            }
        }
    }
    // 1-px local search around coarse best
    const int cx0 = static_cast<int>(best_tx);
    const int cy0 = static_cast<int>(best_ty);
    for (int dy = cy0 - 2; dy <= cy0 + 2; ++dy) {
        for (int dx = cx0 - 2; dx <= cx0 + 2; ++dx) {
            const float z = eval_zncc_rigid(coarsest_ref, coarsest_frm, dx, dy, 0.0, 1);
            if (z > best_zncc) {
                best_zncc = z;
                best_tx = dx;
                best_ty = dy;
            }
        }
    }

    double tx = best_tx;
    double ty = best_ty;
    double theta = 0.0;

    for (int l = num_levels - 1; l >= 0; --l) {
        const auto& r_lvl = ref_pyr.levels[static_cast<size_t>(l)];
        const auto& f_lvl = frm_pyr.levels[static_cast<size_t>(l)];
        const int iters = (l == 0) ? 10 : 14;
        refine_rigid_gn(r_lvl, f_lvl, tx, ty, theta, iters);

        if (l > 0) {
            const auto& next_lvl = ref_pyr.levels[static_cast<size_t>(l - 1)];
            tx *= static_cast<double>(next_lvl.width) / static_cast<double>(r_lvl.width);
            ty *= static_cast<double>(next_lvl.height) / static_cast<double>(r_lvl.height);
        }
    }

    const int eval_stride = (ref_pyr.levels[0].width > 800) ? 3 : 2;
    const float final_zncc = eval_robust_zncc_rigid(
        ref_pyr.levels[0], frm_pyr.levels[0], tx, ty, theta, eval_stride);

    // Map level-0 (tx, ty, theta) back to full-resolution Affine2D
    const double scale_x = static_cast<double>(ref_pyr.full_width) /
                           static_cast<double>(ref_pyr.levels[0].width);
    const double scale_y = static_cast<double>(ref_pyr.full_height) /
                           static_cast<double>(ref_pyr.levels[0].height);
    const double tx_full_center = tx * scale_x;
    const double ty_full_center = ty * scale_y;
    const double full_cx = ref_pyr.full_width * 0.5;
    const double full_cy = ref_pyr.full_height * 0.5;

    const double c = std::cos(theta);
    const double s = std::sin(theta);
    Affine2D aff;
    aff.a00 = c;
    aff.a01 = -s;
    aff.tx = tx_full_center + full_cx - (c * full_cx - s * full_cy);
    aff.a10 = s;
    aff.a11 = c;
    aff.ty = ty_full_center + full_cy - (s * full_cx + c * full_cy);

    reg.alignment_score = final_zncc;
    reg.success = (final_zncc >= cfg.min_image_corr);
    reg.inlier_count = reg.success ? 1 : 0;
    reg.rms_error_px = 0.0f;
    reg.to_ref = aff;
    return reg;
}

bool warp_rgb_affine(const RgbImageF32& src,
                     const Affine2D& to_ref,
                     int out_w,
                     int out_h,
                     RgbImageF32& dst,
                     std::vector<uint8_t>& valid_mask,
                     int max_threads) {
    if (src.empty() || out_w <= 0 || out_h <= 0) return false;
    Affine2D inv;
    if (!to_ref.invert(inv)) return false;

    dst.allocate(out_w, out_h, 0.0f);
    valid_mask.assign(static_cast<size_t>(out_w) * static_cast<size_t>(out_h), 0);

    const int sw = src.width;
    const int sh = src.height;
    const float max_x = static_cast<float>(sw - 1);
    const float max_y = static_cast<float>(sh - 1);

    parallel_for_rows(out_h, max_threads, [&](int y0, int y1) {
        for (int oy = y0; oy < y1; ++oy) {
            const size_t out_row = static_cast<size_t>(oy) * static_cast<size_t>(out_w);
            for (int ox = 0; ox < out_w; ++ox) {
                double sx_d = 0.0, sy_d = 0.0;
                inv.apply(static_cast<double>(ox), static_cast<double>(oy), sx_d, sy_d);
                if (sx_d < 0.0 || sx_d > max_x || sy_d < 0.0 || sy_d > max_y) {
                    continue;
                }
                const int x0 = std::min(sw - 2, static_cast<int>(sx_d));
                const int y0s = std::min(sh - 2, static_cast<int>(sy_d));
                const float fx = static_cast<float>(sx_d - x0);
                const float fy = static_cast<float>(sy_d - y0s);

                const float w00 = (1.0f - fx) * (1.0f - fy);
                const float w10 = fx * (1.0f - fy);
                const float w01 = (1.0f - fx) * fy;
                const float w11 = fx * fy;

                const size_t i00 = static_cast<size_t>(y0s) * static_cast<size_t>(sw) + static_cast<size_t>(x0);
                const size_t i10 = i00 + 1;
                const size_t i01 = i00 + static_cast<size_t>(sw);
                const size_t i11 = i01 + 1;

                const size_t oidx = out_row + static_cast<size_t>(ox);
                dst.r[oidx] = w00 * src.r[i00] + w10 * src.r[i10] + w01 * src.r[i01] + w11 * src.r[i11];
                dst.g[oidx] = w00 * src.g[i00] + w10 * src.g[i10] + w01 * src.g[i01] + w11 * src.g[i11];
                dst.b[oidx] = w00 * src.b[i00] + w10 * src.b[i10] + w01 * src.b[i01] + w11 * src.b[i11];
                valid_mask[oidx] = 1;
            }
        }
    });
    return true;
}

}  // namespace astro
