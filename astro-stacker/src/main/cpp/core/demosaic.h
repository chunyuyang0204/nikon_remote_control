#pragma once

#include "core/types.h"

namespace astro {

void demosaic_mhc(const BayerImageF32& bayer,
                  RgbImageF32& rgb,
                  int max_threads = 0);

void demosaic_superpixel_bin2(const BayerImageF32& bayer,
                              RgbImageF32& rgb,
                              int max_threads = 0);

inline void demosaic_bayer(const BayerImageF32& bayer,
                           DemosaicMode mode,
                           RgbImageF32& rgb,
                           int max_threads = 0) {
    if (mode == DemosaicMode::SuperpixelBin2) {
        demosaic_superpixel_bin2(bayer, rgb, max_threads);
    } else {
        demosaic_mhc(bayer, rgb, max_threads);
    }
}

}  // namespace astro
