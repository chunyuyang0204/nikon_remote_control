#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <thread>
#include <vector>

namespace astro {

enum class BayerPattern : int {
    RGGB = 0,
    BGGR = 1,
    GRBG = 2,
    GBRG = 3,
};

enum class DemosaicMode : int {
    MalvarMHC = 0,
    SuperpixelBin2 = 1,
};

enum class StackMode : int {
    Astro = 0,
    Normal = 1,
};

enum class AlignmentMode : int {
    Auto = 0,
    None = 1,
    StarAffine = 2,
    ImagePyramid = 3,
};

enum class BlendMode : int {
    SigmaClip = 0,
    Mean = 1,
    Maximum = 2,
};

// Returns 0=R, 1=G, 2=B for Bayer pixel at (row, col).
inline constexpr int bayer_color_at(BayerPattern pat, int row, int col) {
    const int p = ((row & 1) << 1) | (col & 1);
    switch (pat) {
        case BayerPattern::RGGB: {
            constexpr int map[4] = {0, 1, 1, 2};
            return map[p];
        }
        case BayerPattern::BGGR: {
            constexpr int map[4] = {2, 1, 1, 0};
            return map[p];
        }
        case BayerPattern::GRBG: {
            constexpr int map[4] = {1, 0, 2, 1};
            return map[p];
        }
        case BayerPattern::GBRG: {
            constexpr int map[4] = {1, 2, 0, 1};
            return map[p];
        }
    }
    return 1;
}

inline constexpr int bayer_phase(int row, int col) {
    return ((row & 1) << 1) | (col & 1);
}

inline std::string bayer_pattern_to_string(BayerPattern pat) {
    switch (pat) {
        case BayerPattern::RGGB: return "RGGB";
        case BayerPattern::BGGR: return "BGGR";
        case BayerPattern::GRBG: return "GRBG";
        case BayerPattern::GBRG: return "GBRG";
    }
    return "RGGB";
}

inline BayerPattern bayer_pattern_from_string(const std::string& s) {
    if (s == "BGGR") return BayerPattern::BGGR;
    if (s == "GRBG") return BayerPattern::GRBG;
    if (s == "GBRG") return BayerPattern::GBRG;
    return BayerPattern::RGGB;
}

struct RawMetadata {
    int width = 0;
    int height = 0;
    BayerPattern pattern = BayerPattern::RGGB;
    float black_level[4] = {0.f, 0.f, 0.f, 0.f};
    float white_level = 16383.0f;
    float wb_multipliers[4] = {1.f, 1.f, 1.f, 1.f};
    float iso = 0.0f;
    float shutter_sec = 0.0f;
    std::string camera_model;
};

struct BayerImageU16 {
    int width = 0;
    int height = 0;
    BayerPattern pattern = BayerPattern::RGGB;
    uint16_t max_value = 16383;
    float black_level[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    float wb_multipliers[4] = {1.0f, 1.0f, 1.0f, 1.0f};
    std::vector<uint16_t> data;

    void allocate(int w, int h, BayerPattern pat, uint16_t max_val = 16383) {
        width = w;
        height = h;
        pattern = pat;
        max_value = max_val;
        data.assign(static_cast<size_t>(w) * static_cast<size_t>(h), 0);
    }

    bool empty() const { return width <= 0 || height <= 0 || data.empty(); }
};

struct BayerImageF32 {
    int width = 0;
    int height = 0;
    BayerPattern pattern = BayerPattern::RGGB;
    std::vector<float> data;

    void allocate(int w, int h, BayerPattern pat) {
        width = w;
        height = h;
        pattern = pat;
        data.assign(static_cast<size_t>(w) * static_cast<size_t>(h), 0.0f);
    }

    bool empty() const { return width <= 0 || height <= 0 || data.empty(); }
};

struct RgbImageF32 {
    int width = 0;
    int height = 0;
    std::vector<float> r;
    std::vector<float> g;
    std::vector<float> b;

    void allocate(int w, int h, float init_val = 0.0f) {
        width = w;
        height = h;
        const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
        r.assign(n, init_val);
        g.assign(n, init_val);
        b.assign(n, init_val);
    }

    bool empty() const {
        return width <= 0 || height <= 0 || r.empty() || g.empty() || b.empty();
    }

    size_t pixel_count() const {
        return static_cast<size_t>(width) * static_cast<size_t>(height);
    }
};

struct BadPixel {
    int x = 0;
    int y = 0;
};

struct Star {
    float x = 0.0f;
    float y = 0.0f;
    float flux = 0.0f;
    float peak = 0.0f;
    float fwhm = 0.0f;
    float eccentricity = 0.0f;
};

struct Affine2D {
    double a00 = 1.0, a01 = 0.0, tx = 0.0;
    double a10 = 0.0, a11 = 1.0, ty = 0.0;

    void apply(double x, double y, double& ox, double& oy) const {
        ox = a00 * x + a01 * y + tx;
        oy = a10 * x + a11 * y + ty;
    }

    bool invert(Affine2D& inv) const {
        const double det = a00 * a11 - a01 * a10;
        if (std::abs(det) < 1e-12) {
            return false;
        }
        const double idet = 1.0 / det;
        inv.a00 = a11 * idet;
        inv.a01 = -a01 * idet;
        inv.a10 = -a10 * idet;
        inv.a11 = a00 * idet;
        inv.tx = -(inv.a00 * tx + inv.a01 * ty);
        inv.ty = -(inv.a10 * tx + inv.a11 * ty);
        return true;
    }
};

struct FrameQuality {
    int star_count = 0;
    float median_fwhm = 0.0f;
    float median_eccentricity = 0.0f;
    float bg_median[3] = {0.0f, 0.0f, 0.0f};
    bool passed = false;
    std::string reject_reason;
};

struct FrameRegistration {
    bool success = false;
    int inlier_count = 0;
    float rms_error_px = 0.0f;
    float alignment_score = 0.0f;
    Affine2D to_ref;
};

struct StackConfig {
    DemosaicMode demosaic_mode = DemosaicMode::MalvarMHC;
    StackMode stack_mode = StackMode::Astro;
    AlignmentMode alignment_mode = AlignmentMode::Auto;
    BlendMode blend_mode = BlendMode::SigmaClip;
    float kappa_sigma = 2.5f;
    int min_stars = 8;
    float max_fwhm = 12.0f;
    float max_eccentricity = 0.75f;
    float max_rms_px = 2.0f;
    int max_threads = 0;
    bool apply_white_balance = false;
    float min_image_corr = 0.50f;
};

struct FrameResult {
    int frame_index = -1;
    std::string frame_id;
    bool accepted = false;
    FrameQuality quality;
    FrameRegistration registration;
    std::string message;
};

struct StackSummary {
    int total_frames = 0;
    int accepted_frames = 0;
    int rejected_frames = 0;
    int width = 0;
    int height = 0;
    std::string out_fits_path;
    std::string out_tiff_path;
    std::string message;
};

inline int resolve_thread_count(int requested, int work_items) {
    int hw = requested > 0 ? requested : static_cast<int>(std::thread::hardware_concurrency());
    if (hw <= 0) hw = 4;
    return std::max(1, std::min(hw, work_items));
}

template <typename Fn>
inline void parallel_for_rows(int total_rows, int max_threads, Fn&& fn) {
    if (total_rows <= 0) return;
    const int nthreads = resolve_thread_count(max_threads, total_rows);
    if (nthreads == 1 || total_rows < 32) {
        fn(0, total_rows);
        return;
    }
    std::vector<std::thread> workers;
    workers.reserve(static_cast<size_t>(nthreads - 1));
    for (int t = 0; t < nthreads; ++t) {
        const int y0 = (total_rows * t) / nthreads;
        const int y1 = (total_rows * (t + 1)) / nthreads;
        if (t == nthreads - 1) {
            fn(y0, y1);
        } else {
            workers.emplace_back([&fn, y0, y1]() { fn(y0, y1); });
        }
    }
    for (auto& w : workers) {
        w.join();
    }
}

}  // namespace astro
