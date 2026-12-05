#pragma once

#include "core/types.h"
#include <vector>

namespace astro {

void detect_stars(const RgbImageF32& rgb,
                  int max_stars,
                  float saturation_limit,
                  std::vector<Star>& out_stars,
                  FrameQuality& out_quality,
                  int max_threads = 0);

}  // namespace astro
