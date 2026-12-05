#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

namespace astro {

inline void welford_update(int& n, float& mean, float& m2, float x) {
    n += 1;
    const float delta = x - mean;
    mean += delta / static_cast<float>(n);
    const float delta2 = x - mean;
    m2 += delta * delta2;
}

inline void welford_downdate_one(int& n, float& mean, float& m2, float v) {
    if (n <= 1) return;
    const float old_mean = mean;
    const float new_n = static_cast<float>(n - 1);
    const float new_mean = (old_mean * static_cast<float>(n) - v) / new_n;
    const float new_m2 = std::max(0.0f, m2 - (v - old_mean) * (v - new_mean));
    n -= 1;
    mean = new_mean;
    m2 = new_m2;
}

inline void compute_robust_mean_std(int count,
                                    float mean,
                                    float m2,
                                    float min1,
                                    float max1,
                                    float& out_mean,
                                    float& out_std) {
    if (count <= 0) {
        out_mean = 0.0f;
        out_std = 0.0f;
        return;
    }
    int n = count;
    float mu = mean;
    float s2 = m2;
    if (n >= 5) {
        welford_downdate_one(n, mu, s2, max1);
        welford_downdate_one(n, mu, s2, min1);
    } else if (n >= 4) {
        welford_downdate_one(n, mu, s2, max1);
    }
    out_mean = mu;
    out_std = (n >= 2) ? std::sqrt(std::max(0.0f, s2) / static_cast<float>(n - 1)) : 0.0f;
}

inline float median_inplace(std::vector<float>& vals) {
    if (vals.empty()) return 0.0f;
    const size_t mid = vals.size() / 2;
    std::nth_element(vals.begin(), vals.begin() + static_cast<std::ptrdiff_t>(mid), vals.end());
    float med = vals[mid];
    if ((vals.size() & 1u) == 0u && mid > 0) {
        const auto max_left = std::max_element(vals.begin(), vals.begin() + static_cast<std::ptrdiff_t>(mid));
        med = 0.5f * (med + *max_left);
    }
    return med;
}

}  // namespace astro
