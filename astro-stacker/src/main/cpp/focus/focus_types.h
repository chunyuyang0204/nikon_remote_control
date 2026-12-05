#pragma once

#include "core/types.h"
#include <cstdint>
#include <string>

namespace focus {

enum class FocusViewMode : int {
    Fused = 0,
    DepthMap = 1,
};

struct FocusConfig {
    bool align_enabled = true;
    int pyramid_levels = 5;
    int max_threads = 0;
};

struct FocusTransform {
    double scale = 1.0;
    double tx = 0.0;
    double ty = 0.0;
    double ncc = 1.0;
    bool success = true;
};

struct FocusFrameResult {
    int frame_index = -1;
    std::string frame_id;
    bool accepted = false;
    int width = 0;
    int height = 0;
    float mean_sharpness = 0.0f;
    float won_pixel_ratio = 0.0f;
    FocusTransform transform;
    int64_t elapsed_ms = 0;
    std::string message;
};

struct FocusStackSummary {
    int total_frames = 0;
    int accepted_frames = 0;
    int width = 0;
    int height = 0;
    std::string out_tiff_path;
    bool success = false;
    std::string message;
};

}  // namespace focus
