#pragma once

#include "core/types.h"
#include <cstdint>
#include <vector>

namespace astro {

struct PyramidLevel {
    int width = 0;
    int height = 0;
    std::vector<float> norm_gray;  // zero-mean unit-std luminance
};

struct ImagePyramidRef {
    int full_width = 0;
    int full_height = 0;
    std::vector<PyramidLevel> levels;  // levels[0] = finest working level
    bool empty() const { return levels.empty(); }
};

FrameRegistration register_stars_affine(const std::vector<Star>& ref_stars,
                                        const std::vector<Star>& frame_stars,
                                        const StackConfig& cfg);

ImagePyramidRef build_image_pyramid(const RgbImageF32& rgb,
                                    int max_work_edge = 1536,
                                    int max_threads = 0);

FrameRegistration register_image_pyramid(const ImagePyramidRef& ref_pyr,
                                         const RgbImageF32& frame_rgb,
                                         const StackConfig& cfg);

bool warp_rgb_affine(const RgbImageF32& src,
                     const Affine2D& to_ref,
                     int out_w,
                     int out_h,
                     RgbImageF32& dst,
                     std::vector<uint8_t>& valid_mask,
                     int max_threads = 0);

}  // namespace astro
