#pragma once

#include "core/types.h"
#include <cstdint>
#include <string>
#include <vector>

namespace astro {

bool write_fits_bayer_f32(const std::string& path,
                          const BayerImageF32& img,
                          std::string& err);

bool read_fits_bayer_f32(const std::string& path,
                         BayerImageF32& img,
                         std::string& err);

bool write_fits_rgb_f32(const std::string& path,
                        const RgbImageF32& img,
                        std::string& err);

bool read_fits_rgb_f32(const std::string& path,
                       RgbImageF32& img,
                       std::string& err);

bool write_tiff_rgb16(const std::string& path,
                      const RgbImageF32& img,
                      bool auto_stretch,
                      std::string& err,
                      bool is_normal_mode = false);

void compute_mtf_stretch_rgba8(const RgbImageF32& img,
                               int max_edge,
                               int& out_w,
                               int& out_h,
                               std::vector<uint8_t>& rgba_out);

void compute_srgb_preview_rgba8(const RgbImageF32& img,
                                int max_edge,
                                int& out_w,
                                int& out_h,
                                std::vector<uint8_t>& rgba_out);

}  // namespace astro
