#pragma once

#include "focus/focus_types.h"
#include <vector>

namespace focus {

void rgb_to_luma(const astro::RgbImageF32& img,
                 std::vector<float>& luma,
                 int max_threads = 0);

FocusTransform estimate_breathing_transform(const std::vector<float>& ref_luma,
                                            const std::vector<float>& cur_luma,
                                            int w,
                                            int h,
                                            int max_threads = 0);

void warp_rgb_breathing(const astro::RgbImageF32& src,
                        const FocusTransform& tf,
                        astro::RgbImageF32& dst,
                        int max_threads = 0);

}  // namespace focus
