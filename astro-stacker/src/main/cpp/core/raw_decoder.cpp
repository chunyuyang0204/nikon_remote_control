#include "core/raw_decoder.h"

#include "libraw/libraw.h"
#include <algorithm>
#include <cstring>

namespace astro {

namespace {

int map_cdesc_char(char ch) {
    switch (ch) {
        case 'R': return 0;
        case 'G': return 1;
        case 'B': return 2;
        default: return -1;
    }
}

BayerPattern resolve_bayer_pattern(LibRaw& raw) {
    const char* cdesc = raw.imgdata.idata.cdesc;
    int c[4] = {0, 1, 1, 2};
    for (int r = 0; r < 2; ++r) {
        for (int col = 0; col < 2; ++col) {
            const int idx = raw.COLOR(r, col);
            const char ch = (idx >= 0 && idx < 4) ? cdesc[idx] : 'G';
            const int mapped = map_cdesc_char(ch);
            c[(r << 1) | col] = mapped >= 0 ? mapped : 1;
        }
    }
    if (c[0] == 0 && c[1] == 1 && c[2] == 1 && c[3] == 2) return BayerPattern::RGGB;
    if (c[0] == 2 && c[1] == 1 && c[2] == 1 && c[3] == 0) return BayerPattern::BGGR;
    if (c[0] == 1 && c[1] == 0 && c[2] == 2 && c[3] == 1) return BayerPattern::GRBG;
    if (c[0] == 1 && c[1] == 2 && c[2] == 0 && c[3] == 1) return BayerPattern::GBRG;
    return BayerPattern::RGGB;
}

}  // namespace

std::string libraw_version_string() {
    const char* ver = LibRaw::version();
    return ver ? std::string(ver) : std::string("unknown");
}

bool decode_raw_bayer(const std::string& path,
                      BayerImageU16& out,
                      RawMetadata& meta,
                      std::string& err) {
    LibRaw raw;

    int rc = raw.open_file(path.c_str());
    if (rc != LIBRAW_SUCCESS) {
        err = std::string("LibRaw open_file failed for ") + path + ": " + libraw_strerror(rc);
        return false;
    }

    rc = raw.unpack();
    if (rc != LIBRAW_SUCCESS) {
        err = std::string("LibRaw unpack failed for ") + path + ": " + libraw_strerror(rc);
        return false;
    }

    const auto& S = raw.imgdata.sizes;
    if (!raw.imgdata.rawdata.raw_image) {
        err = "RAW image is not a single-channel Bayer image: " + path;
        return false;
    }
    if (raw.imgdata.idata.filters == 0) {
        err = "Unsupported non-Bayer RAW format: " + path;
        return false;
    }

    const int active_h = std::min(static_cast<int>(S.height),
                                  static_cast<int>(S.raw_height) - static_cast<int>(S.top_margin));
    const int active_w = std::min(static_cast<int>(S.width),
                                  static_cast<int>(S.raw_width) - static_cast<int>(S.left_margin));
    if (active_w <= 0 || active_h <= 0) {
        err = "Invalid active RAW sensor dimensions in: " + path;
        return false;
    }

    const BayerPattern pat = resolve_bayer_pattern(raw);
    const uint16_t white_u16 = static_cast<uint16_t>(
        std::clamp(raw.imgdata.color.maximum, 1u, 65535u));
    out.allocate(active_w, active_h, pat, white_u16);

    const size_t pitch_u16 = (S.raw_pitch > 0)
                                 ? static_cast<size_t>(S.raw_pitch / 2)
                                 : static_cast<size_t>(S.raw_width);
    const uint16_t* src = raw.imgdata.rawdata.raw_image;
    for (int r = 0; r < active_h; ++r) {
        const uint16_t* src_row = src + static_cast<size_t>(r + S.top_margin) * pitch_u16 +
                                  static_cast<size_t>(S.left_margin);
        uint16_t* dst_row = out.data.data() + static_cast<size_t>(r) * static_cast<size_t>(active_w);
        std::memcpy(dst_row, src_row, static_cast<size_t>(active_w) * sizeof(uint16_t));
    }

    meta = RawMetadata{};
    meta.width = active_w;
    meta.height = active_h;
    meta.pattern = pat;
    for (int i = 0; i < 4; ++i) {
        meta.black_level[i] = static_cast<float>(raw.imgdata.color.black + raw.imgdata.color.cblack[i]);
        meta.wb_multipliers[i] = raw.imgdata.color.cam_mul[i];
        out.wb_multipliers[i] = raw.imgdata.color.cam_mul[i];
    }
    for (int r = 0; r < 2; ++r) {
        for (int c = 0; c < 2; ++c) {
            const int color_idx = raw.COLOR(r, c);
            const int ph = (r << 1) | c;
            const unsigned cblk = (color_idx >= 0 && color_idx < 4) ? raw.imgdata.color.cblack[color_idx] : 0u;
            out.black_level[ph] = static_cast<float>(raw.imgdata.color.black + cblk);
        }
    }
    meta.white_level = static_cast<float>(white_u16);
    meta.iso = raw.imgdata.other.iso_speed;
    meta.shutter_sec = raw.imgdata.other.shutter;
    meta.camera_model = std::string(raw.imgdata.idata.make) + " " + std::string(raw.imgdata.idata.model);

    return true;
}

}  // namespace astro
