#pragma once

#include "core/types.h"
#include <cstdint>
#include <vector>

namespace astro {

FrameRegistration register_stars_affine(const std::vector<Star>& ref_stars,
                                        const std::vector<Star>& frame_stars,
                                        const StackConfig& cfg);

bool warp_rgb_affine(const RgbImageF32& src,
                     const Affine2D& to_ref,
                     int out_w,
                     int out_h,
                     RgbImageF32& dst,
                     std::vector<uint8_t>& valid_mask,
                     int max_threads = 0);

}  // namespace astro
