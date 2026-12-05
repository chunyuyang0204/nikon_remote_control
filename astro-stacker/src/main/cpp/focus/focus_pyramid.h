#pragma once

#include "focus/focus_types.h"
#include <cstdint>
#include <vector>

namespace focus {

class IncrementalFocusPyramid {
public:
    explicit IncrementalFocusPyramid(int requested_levels = 5, int max_threads = 0);

    bool empty() const { return width_ <= 0 || height_ <= 0 || num_levels_ <= 0; }
    int width() const { return width_; }
    int height() const { return height_; }
    int num_levels() const { return num_levels_; }

    void ingest_frame(const astro::RgbImageF32& aligned,
                      int frame_index,
                      float& out_mean_sharpness,
                      float& out_won_pixel_ratio);

    void reconstruct(astro::RgbImageF32& out) const;

    void render_fused_rgba8(int max_edge,
                            int& out_w,
                            int& out_h,
                            std::vector<uint8_t>& rgba_out) const;

    void render_depth_map_rgba8(int max_edge,
                                int total_frames,
                                int& out_w,
                                int& out_h,
                                std::vector<uint8_t>& rgba_out) const;

private:
    struct PyramidLevel {
        int w = 0;
        int h = 0;
        std::vector<float> r;
        std::vector<float> g;
        std::vector<float> b;
        std::vector<float> max_energy;
    };

    int requested_levels_ = 5;
    int max_threads_ = 0;
    int width_ = 0;
    int height_ = 0;
    int num_levels_ = 0;

    std::vector<PyramidLevel> best_levels_;
    PyramidLevel base_level_;
    std::vector<int16_t> depth_map_;

    void init_dimensions(int w, int h);
};

}  // namespace focus
