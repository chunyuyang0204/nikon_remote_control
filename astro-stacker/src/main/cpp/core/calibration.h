#pragma once

#include "core/types.h"
#include <functional>
#include <optional>
#include <string>
#include <vector>

namespace astro {

struct MasterCalibration {
    std::optional<BayerImageF32> master_bias;
    std::optional<BayerImageF32> master_dark;
    std::optional<BayerImageF32> master_flat_norm;
    std::vector<BadPixel> bad_pixels;
};

using BayerFrameLoader = std::function<bool(int index, BayerImageU16& out, std::string& err)>;

bool build_master_bayer_sigma(int num_frames,
                              const BayerFrameLoader& loader,
                              const BayerImageF32* subtract_frame,
                              float kappa,
                              BayerImageF32& out_master,
                              std::string& err);

void normalize_master_flat_per_channel(BayerImageF32& flat);

std::vector<BadPixel> detect_bad_pixels(const BayerImageF32& master_dark,
                                        float sigma_thresh = 5.0f);

bool calibrate_light_bayer(const BayerImageU16& light,
                           const MasterCalibration& cal,
                           BayerImageF32& out,
                           std::string& err,
                           int max_threads = 0,
                           bool subtract_embedded_black = false);

bool build_master_bias_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err);

bool build_master_dark_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err);

bool build_master_flat_from_files(const std::vector<std::string>& raw_paths,
                                  const std::string& master_bias_fits_path,
                                  const std::string& out_fits_path,
                                  float kappa,
                                  std::string& err);

}  // namespace astro
