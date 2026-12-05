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
    reg.to_ref = best_aff;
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
