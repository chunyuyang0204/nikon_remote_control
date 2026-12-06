#pragma once

#include "core/calibration.h"
#include "core/registration.h"
#include "core/types.h"
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace astro {

struct FrameManifestEntry {
    int frame_index = -1;
    std::string frame_id;
    std::string file_path;
    bool accepted = false;
    Affine2D to_ref;
    float bg_delta[3] = {0.0f, 0.0f, 0.0f};
    FrameQuality quality;
    FrameRegistration registration;
};

class DeepSkyStackSession {
public:
    explicit DeepSkyStackSession(const StackConfig& cfg = StackConfig{});

    bool load_calibration_files(const std::string& master_dark_fits,
                                const std::string& master_flat_fits,
                                const std::string& master_bias_fits,
                                std::string& err);

    void set_calibration(MasterCalibration cal);

    FrameResult add_light_file(const std::string& raw_path);

    FrameResult add_light_bayer(const BayerImageU16& raw_bayer,
                                const std::string& frame_id,
                                const std::string& file_path = "");

    bool set_frame_accepted(int frame_index, bool accepted);

    bool render_live_preview_rgba8(int max_edge,
                                   int& out_w,
                                   int& out_h,
                                   std::vector<uint8_t>& rgba_out) const;

    bool finalize_sigma_clipped(RgbImageF32& out_rgb,
                                const BayerFrameLoader& loader,
                                std::string& err);

    StackSummary finalize_and_export(const std::string& out_fits_path,
                                     const std::string& out_tiff_path,
                                     bool stretch_tiff,
                                     std::string& err);

    const std::vector<FrameManifestEntry>& manifest() const { return manifest_; }
    int ref_width() const { return ref_width_; }
    int ref_height() const { return ref_height_; }
    int accepted_count() const;
    AlignmentMode resolved_alignment_mode() const;

private:
    void apply_camera_wb_if_enabled(const BayerImageU16& raw_bayer, RgbImageF32& rgb) const;

    bool prepare_aligned_frame(const BayerImageU16& raw_bayer,
                               const Affine2D& to_ref,
                               const float bg_delta[3],
                               RgbImageF32& warped_rgb,
                               std::vector<uint8_t>& valid_mask,
                               std::string& err) const;

    void accumulate_pass1(const RgbImageF32& aligned,
                          const std::vector<uint8_t>& valid_mask);

    StackConfig cfg_;
    MasterCalibration cal_;

    bool has_reference_ = false;
    int ref_width_ = 0;
    int ref_height_ = 0;
    std::vector<Star> ref_stars_;
    ImagePyramidRef ref_pyramid_;
    float ref_bg_[3] = {0.0f, 0.0f, 0.0f};

    std::vector<FrameManifestEntry> manifest_;

    // Pass-1 streaming Welford + min/max buffers
    RgbImageF32 mean_;
    RgbImageF32 m2_;
    RgbImageF32 min1_;
    RgbImageF32 max1_;
    std::vector<uint16_t> count_;
};

}  // namespace astro
