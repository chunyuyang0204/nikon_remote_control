#pragma once

#include "focus/focus_align.h"
#include "focus/focus_pyramid.h"
#include "focus/focus_types.h"
#include <cstdint>
#include <string>
#include <vector>

namespace focus {

class FocusStackSession {
public:
    explicit FocusStackSession(const FocusConfig& config = FocusConfig());

    FocusFrameResult add_frame_rgba8(const uint8_t* rgba,
                                     int w,
                                     int h,
                                     const std::string& frame_id);

    FocusFrameResult add_frame_rgb_f32(const astro::RgbImageF32& img,
                                       const std::string& frame_id);

    FocusFrameResult add_raw_file(const std::string& raw_path, int max_edge = 0);

    static bool extract_raw_thumb_jpeg(const std::string& raw_path,
                                       std::vector<uint8_t>& out_jpeg,
                                       std::string& err);

    bool render_preview_rgba8(int max_edge,
                              FocusViewMode mode,
                              int& out_w,
                              int& out_h,
                              std::vector<uint8_t>& rgba_out) const;

    FocusStackSummary export_tiff16(const std::string& out_tiff_path) const;

    int ref_width() const { return ref_w_; }
    int ref_height() const { return ref_h_; }
    int total_frames() const { return total_frames_; }
    int accepted_frames() const { return accepted_frames_; }

private:
    FocusConfig config_;
    IncrementalFocusPyramid pyramid_;
    std::vector<float> ref_luma_;
    int ref_w_ = 0;
    int ref_h_ = 0;
    int total_frames_ = 0;
    int accepted_frames_ = 0;
};

}  // namespace focus
