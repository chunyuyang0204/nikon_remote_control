#include "core/io_formats.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <limits>
#include <sstream>

namespace astro {

namespace {

constexpr size_t kFitsBlockSize = 2880;
constexpr size_t kFitsCardSize = 80;

inline uint32_t float_to_be32(float v) {
    uint32_t u = 0;
    std::memcpy(&u, &v, 4);
    return ((u & 0x000000FFu) << 24) |
           ((u & 0x0000FF00u) << 8) |
           ((u & 0x00FF0000u) >> 8) |
           ((u & 0xFF000000u) >> 24);
}

inline float be32_to_float(uint32_t be) {
    const uint32_t u = ((be & 0x000000FFu) << 24) |
                       ((be & 0x0000FF00u) << 8) |
                       ((be & 0x00FF0000u) >> 8) |
                       ((be & 0xFF000000u) >> 24);
    float v = 0.0f;
    std::memcpy(&v, &u, 4);
    return v;
}

std::string make_fits_card(const std::string& key, const std::string& value_formatted) {
    std::string card(kFitsCardSize, ' ');
    const std::string k = key.substr(0, 8);
    std::copy(k.begin(), k.end(), card.begin());
    card[8] = '=';
    card[9] = ' ';
    const size_t avail = kFitsCardSize - 10;
    const size_t copy_len = std::min(avail, value_formatted.size());
    std::copy_n(value_formatted.begin(), copy_len, card.begin() + 10);
    return card;
}

std::string make_fits_int_card(const std::string& key, int val) {
    char buf[32];
    std::snprintf(buf, sizeof(buf), "%20d", val);
    return make_fits_card(key, std::string(buf));
}

std::string make_fits_bool_card(const std::string& key, bool val) {
    std::string v(20, ' ');
    v[19] = val ? 'T' : 'F';
    return make_fits_card(key, v);
}

std::string make_fits_str_card(const std::string& key, const std::string& str) {
    std::string quoted = "'" + str;
    while (quoted.size() < 9) quoted.push_back(' ');
    quoted.push_back('\'');
    return make_fits_card(key, quoted);
}

std::string trim_copy(const std::string& s) {
    const size_t b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return "";
    const size_t e = s.find_last_not_of(" \t\r\n");
    return s.substr(b, e - b + 1);
}

bool write_fits_header_and_planes(const std::string& path,
                                  const std::vector<std::string>& cards,
                                  const std::vector<const float*>& planes,
                                  size_t plane_elems,
                                  std::string& err) {
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) {
        err = "Failed to open FITS file for writing: " + path;
        return false;
    }

    std::string header;
    header.reserve((cards.size() + 1) * kFitsCardSize + kFitsBlockSize);
    for (const auto& c : cards) {
        header.append(c);
    }
    std::string end_card(kFitsCardSize, ' ');
    end_card[0] = 'E';
    end_card[1] = 'N';
    end_card[2] = 'D';
    header.append(end_card);

    const size_t hdr_rem = header.size() % kFitsBlockSize;
    if (hdr_rem != 0) {
        header.append(kFitsBlockSize - hdr_rem, ' ');
    }
    out.write(header.data(), static_cast<std::streamsize>(header.size()));

    std::vector<uint32_t> row_buf(65536);
    size_t total_bytes = 0;
    for (const float* plane : planes) {
        size_t offset = 0;
        while (offset < plane_elems) {
            const size_t chunk = std::min(row_buf.size(), plane_elems - offset);
            for (size_t i = 0; i < chunk; ++i) {
                row_buf[i] = float_to_be32(plane[offset + i]);
            }
            out.write(reinterpret_cast<const char*>(row_buf.data()),
                      static_cast<std::streamsize>(chunk * sizeof(uint32_t)));
            total_bytes += chunk * sizeof(uint32_t);
            offset += chunk;
        }
    }

    const size_t data_rem = total_bytes % kFitsBlockSize;
    if (data_rem != 0) {
        std::vector<char> pad(kFitsBlockSize - data_rem, 0);
        out.write(pad.data(), static_cast<std::streamsize>(pad.size()));
    }

    if (!out.good()) {
        err = "Error writing FITS data to: " + path;
        return false;
    }
    return true;
}

struct ParsedFitsHeader {
    int bitpix = 0;
    int naxis = 0;
    int naxis1 = 0;
    int naxis2 = 0;
    int naxis3 = 1;
    std::string bayerpat = "RGGB";
    size_t data_offset = 0;
};

bool parse_fits_header(std::ifstream& in, ParsedFitsHeader& hdr, std::string& err) {
    char card[kFitsCardSize];
    size_t cards_read = 0;
    bool found_end = false;

    while (in.read(card, kFitsCardSize)) {
        ++cards_read;
        std::string s(card, kFitsCardSize);
        const std::string key = trim_copy(s.substr(0, 8));
        if (key == "END") {
            found_end = true;
            break;
        }
        if (s[8] != '=') {
            continue;
        }
        std::string rhs = s.substr(10);
        const size_t slash = rhs.find('/');
        if (slash != std::string::npos) {
            // Only strip comment if not inside quotes.
            const size_t q1 = rhs.find('\'');
            if (q1 == std::string::npos || slash < q1) {
                rhs = rhs.substr(0, slash);
            } else {
                const size_t q2 = rhs.find('\'', q1 + 1);
                if (q2 != std::string::npos && slash > q2) {
                    rhs = rhs.substr(0, slash);
                }
            }
        }
        rhs = trim_copy(rhs);
        if (key == "BITPIX") hdr.bitpix = std::stoi(rhs);
        else if (key == "NAXIS") hdr.naxis = std::stoi(rhs);
        else if (key == "NAXIS1") hdr.naxis1 = std::stoi(rhs);
        else if (key == "NAXIS2") hdr.naxis2 = std::stoi(rhs);
        else if (key == "NAXIS3") hdr.naxis3 = std::stoi(rhs);
        else if (key == "BAYERPAT") {
            if (rhs.size() >= 2 && rhs.front() == '\'' && rhs.back() == '\'') {
                hdr.bayerpat = trim_copy(rhs.substr(1, rhs.size() - 2));
            } else {
                hdr.bayerpat = rhs;
            }
        }
    }

    if (!found_end) {
        err = "Invalid FITS file: END card not found";
        return false;
    }

    const size_t header_bytes = cards_read * kFitsCardSize;
    const size_t blocks = (header_bytes + kFitsBlockSize - 1) / kFitsBlockSize;
    hdr.data_offset = blocks * kFitsBlockSize;
    return true;
}

bool read_fits_plane(std::ifstream& in, float* dst, size_t elems, std::string& err) {
    std::vector<uint32_t> buf(65536);
    size_t offset = 0;
    while (offset < elems) {
        const size_t chunk = std::min(buf.size(), elems - offset);
        if (!in.read(reinterpret_cast<char*>(buf.data()),
                     static_cast<std::streamsize>(chunk * sizeof(uint32_t)))) {
            err = "Unexpected EOF reading FITS pixel data";
            return false;
        }
        for (size_t i = 0; i < chunk; ++i) {
            dst[offset + i] = be32_to_float(buf[i]);
        }
        offset += chunk;
    }
    return true;
}

float compute_median_inplace(std::vector<float>& vals) {
    if (vals.empty()) return 0.0f;
    const size_t mid = vals.size() / 2;
    std::nth_element(vals.begin(), vals.begin() + static_cast<std::ptrdiff_t>(mid), vals.end());
    float med = vals[mid];
    if ((vals.size() & 1u) == 0u && mid > 0) {
        const auto max_left = std::max_element(vals.begin(), vals.begin() + static_cast<std::ptrdiff_t>(mid));
        med = 0.5f * (med + *max_left);
    }
    return med;
}

inline float apply_mtf(float x, float m) {
    if (x <= 0.0f) return 0.0f;
    if (x >= 1.0f) return 1.0f;
    if (std::abs(x - m) < 1e-7f) return 0.5f;
    const float denom = (2.0f * m - 1.0f) * x - m;
    if (std::abs(denom) < 1e-12f) return x;
    return std::clamp(((m - 1.0f) * x) / denom, 0.0f, 1.0f);
}

struct ChannelStretchParams {
    float global_min = 0.0f;
    float global_scale = 1.0f;
    float clip[3] = {0.0f, 0.0f, 0.0f};
    float midtone[3] = {0.5f, 0.5f, 0.5f};
    bool linear_fallback = false;
};

ChannelStretchParams estimate_mtf_params(const RgbImageF32& img) {
    ChannelStretchParams p;
    const size_t n = img.pixel_count();
    if (n == 0) return p;

    const size_t target_samples = 24000;
    const size_t stride = std::max<size_t>(1, n / target_samples);

    float gmin = std::numeric_limits<float>::max();
    float gmax = std::numeric_limits<float>::lowest();
    for (size_t i = 0; i < n; i += stride) {
        gmin = std::min({gmin, img.r[i], img.g[i], img.b[i]});
        gmax = std::max({gmax, img.r[i], img.g[i], img.b[i]});
    }
    const float range = gmax - gmin;
    if (range <= 1e-7f) {
        p.global_min = gmin;
        p.global_scale = 1.0f;
        p.linear_fallback = true;
        return p;
    }
    p.global_min = gmin;
    p.global_scale = 1.0f / range;

    const float* ch[3] = {img.r.data(), img.g.data(), img.b.data()};
    constexpr float kTargetBg = 0.25f;
    constexpr float kShadowSigma = 2.8f;

    std::vector<float> samples;
    samples.reserve(n / stride + 1);
    std::vector<float> devs;
    devs.reserve(n / stride + 1);

    for (int c = 0; c < 3; ++c) {
        samples.clear();
        for (size_t i = 0; i < n; i += stride) {
            samples.push_back((ch[c][i] - p.global_min) * p.global_scale);
        }
        const float med = compute_median_inplace(samples);
        devs.clear();
        for (float v : samples) {
            devs.push_back(std::abs(v - med));
        }
        const float mad = 1.4826f * compute_median_inplace(devs);
        if (mad <= 1e-6f) {
            p.clip[c] = 0.0f;
            p.midtone[c] = 0.5f;
            continue;
        }
        const float c_clip = std::clamp(med - kShadowSigma * mad, 0.0f, 0.99f);
        const float denom = std::max(1e-5f, 1.0f - c_clip);
        const float x_med = std::clamp((med - c_clip) / denom, 1e-5f, 0.999f);
        const float m = (x_med * (1.0f - kTargetBg)) /
                        (x_med * (1.0f - 2.0f * kTargetBg) + kTargetBg);
        p.clip[c] = c_clip;
        p.midtone[c] = std::clamp(m, 1e-5f, 0.9999f);
    }
    return p;
}

inline float eval_stretched(float val, int c, const ChannelStretchParams& p) {
    if (p.linear_fallback) {
        return std::clamp(val - p.global_min, 0.0f, 1.0f);
    }
    const float norm = (val - p.global_min) * p.global_scale;
    const float clipped = (norm - p.clip[c]) / std::max(1e-5f, 1.0f - p.clip[c]);
    return apply_mtf(std::clamp(clipped, 0.0f, 1.0f), p.midtone[c]);
}

float estimate_srgb_white_point(const RgbImageF32& img) {
    const size_t n = img.pixel_count();
    if (n == 0) return 1.0f;
    const size_t stride = std::max<size_t>(1, n / 24000u);
    std::vector<float> peaks;
    peaks.reserve(n / stride + 1);
    for (size_t i = 0; i < n; i += stride) {
        const float m = std::max({0.0f, img.r[i], img.g[i], img.b[i]});
        peaks.push_back(m);
    }
    if (peaks.empty()) return 1.0f;
    const size_t p998_idx = std::min(peaks.size() - 1, (peaks.size() * 998u) / 1000u);
    std::nth_element(peaks.begin(), peaks.begin() + static_cast<std::ptrdiff_t>(p998_idx), peaks.end());
    return std::max(1.0f, peaks[p998_idx]);
}

inline float linear_to_srgb(float v) {
    const float x = std::clamp(v, 0.0f, 1.0f);
    if (x <= 0.0031308f) return 12.92f * x;
    return 1.055f * std::pow(x, 1.0f / 2.4f) - 0.055f;
}

RgbImageF32 downsample_rgb_box(const RgbImageF32& img, int max_edge) {
    RgbImageF32 small_img;
    if (img.empty() || max_edge <= 0) return small_img;
    const int long_edge = std::max(img.width, img.height);
    int out_w = img.width;
    int out_h = img.height;
    if (long_edge > max_edge) {
        const double scale = static_cast<double>(max_edge) / static_cast<double>(long_edge);
        out_w = std::max(1, static_cast<int>(std::lround(img.width * scale)));
        out_h = std::max(1, static_cast<int>(std::lround(img.height * scale)));
    }
    if (out_w == img.width && out_h == img.height) {
        return img;
    }
    small_img.allocate(out_w, out_h);
    const double sx = static_cast<double>(img.width) / static_cast<double>(out_w);
    const double sy = static_cast<double>(img.height) / static_cast<double>(out_h);
    for (int y = 0; y < out_h; ++y) {
        const int sy0 = std::min(img.height - 1, static_cast<int>(y * sy));
        const int sy1 = std::min(img.height, std::max(sy0 + 1, static_cast<int>((y + 1) * sy)));
        for (int x = 0; x < out_w; ++x) {
            const int sx0 = std::min(img.width - 1, static_cast<int>(x * sx));
            const int sx1 = std::min(img.width, std::max(sx0 + 1, static_cast<int>((x + 1) * sx)));
            double sr = 0.0, sg = 0.0, sb = 0.0;
            int cnt = 0;
            for (int iy = sy0; iy < sy1; ++iy) {
                const size_t row_off = static_cast<size_t>(iy) * static_cast<size_t>(img.width);
                for (int ix = sx0; ix < sx1; ++ix) {
                    const size_t idx = row_off + static_cast<size_t>(ix);
                    sr += img.r[idx];
                    sg += img.g[idx];
                    sb += img.b[idx];
                    ++cnt;
                }
            }
            const float inv = 1.0f / static_cast<float>(std::max(1, cnt));
            const size_t dst_idx = static_cast<size_t>(y) * static_cast<size_t>(out_w) + static_cast<size_t>(x);
            small_img.r[dst_idx] = static_cast<float>(sr) * inv;
            small_img.g[dst_idx] = static_cast<float>(sg) * inv;
            small_img.b[dst_idx] = static_cast<float>(sb) * inv;
        }
    }
    return small_img;
}

void write_u16_le(std::ofstream& out, uint16_t v) {
    uint8_t b[2] = {static_cast<uint8_t>(v & 0xFFu), static_cast<uint8_t>((v >> 8) & 0xFFu)};
    out.write(reinterpret_cast<const char*>(b), 2);
}

void write_u32_le(std::ofstream& out, uint32_t v) {
    uint8_t b[4] = {
        static_cast<uint8_t>(v & 0xFFu),
        static_cast<uint8_t>((v >> 8) & 0xFFu),
        static_cast<uint8_t>((v >> 16) & 0xFFu),
        static_cast<uint8_t>((v >> 24) & 0xFFu),
    };
    out.write(reinterpret_cast<const char*>(b), 4);
}

void write_tiff_tag(std::ofstream& out, uint16_t tag, uint16_t type, uint32_t count, uint32_t value) {
    write_u16_le(out, tag);
    write_u16_le(out, type);
    write_u32_le(out, count);
    write_u32_le(out, value);
}

}  // namespace

bool write_fits_bayer_f32(const std::string& path,
                          const BayerImageF32& img,
                          std::string& err) {
    if (img.empty()) {
        err = "Cannot write empty Bayer FITS image";
        return false;
    }
    std::vector<std::string> cards = {
        make_fits_bool_card("SIMPLE", true),
        make_fits_int_card("BITPIX", -32),
        make_fits_int_card("NAXIS", 2),
        make_fits_int_card("NAXIS1", img.width),
        make_fits_int_card("NAXIS2", img.height),
        make_fits_str_card("BAYERPAT", bayer_pattern_to_string(img.pattern)),
    };
    const std::vector<const float*> planes = {img.data.data()};
    return write_fits_header_and_planes(
        path, cards, planes, static_cast<size_t>(img.width) * static_cast<size_t>(img.height), err);
}

bool read_fits_bayer_f32(const std::string& path,
                         BayerImageF32& img,
                         std::string& err) {
    std::ifstream in(path, std::ios::binary);
    if (!in) {
        err = "Failed to open FITS file for reading: " + path;
        return false;
    }
    ParsedFitsHeader hdr;
    if (!parse_fits_header(in, hdr, err)) {
        return false;
    }
    if (hdr.bitpix != -32 || hdr.naxis != 2 || hdr.naxis1 <= 0 || hdr.naxis2 <= 0) {
        err = "Unsupported Bayer FITS dimensions or BITPIX in: " + path;
        return false;
    }
    in.seekg(static_cast<std::streamoff>(hdr.data_offset), std::ios::beg);
    img.allocate(hdr.naxis1, hdr.naxis2, bayer_pattern_from_string(hdr.bayerpat));
    return read_fits_plane(in, img.data.data(), img.data.size(), err);
}

bool write_fits_rgb_f32(const std::string& path,
                        const RgbImageF32& img,
                        std::string& err) {
    if (img.empty()) {
        err = "Cannot write empty RGB FITS image";
        return false;
    }
    std::vector<std::string> cards = {
        make_fits_bool_card("SIMPLE", true),
        make_fits_int_card("BITPIX", -32),
        make_fits_int_card("NAXIS", 3),
        make_fits_int_card("NAXIS1", img.width),
        make_fits_int_card("NAXIS2", img.height),
        make_fits_int_card("NAXIS3", 3),
    };
    const std::vector<const float*> planes = {img.r.data(), img.g.data(), img.b.data()};
    return write_fits_header_and_planes(path, cards, planes, img.pixel_count(), err);
}

bool read_fits_rgb_f32(const std::string& path,
                       RgbImageF32& img,
                       std::string& err) {
    std::ifstream in(path, std::ios::binary);
    if (!in) {
        err = "Failed to open RGB FITS file for reading: " + path;
        return false;
    }
    ParsedFitsHeader hdr;
    if (!parse_fits_header(in, hdr, err)) {
        return false;
    }
    if (hdr.bitpix != -32 || hdr.naxis != 3 || hdr.naxis1 <= 0 || hdr.naxis2 <= 0 || hdr.naxis3 != 3) {
        err = "Unsupported RGB FITS dimensions or BITPIX in: " + path;
        return false;
    }
    in.seekg(static_cast<std::streamoff>(hdr.data_offset), std::ios::beg);
    img.allocate(hdr.naxis1, hdr.naxis2);
    const size_t n = img.pixel_count();
    return read_fits_plane(in, img.r.data(), n, err) &&
           read_fits_plane(in, img.g.data(), n, err) &&
           read_fits_plane(in, img.b.data(), n, err);
}

bool write_tiff_rgb16(const std::string& path,
                      const RgbImageF32& img,
                      bool auto_stretch,
                      std::string& err,
                      bool is_normal_mode) {
    if (img.empty()) {
        err = "Cannot write empty RGB TIFF image";
        return false;
    }
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) {
        err = "Failed to open TIFF file for writing: " + path;
        return false;
    }

    const uint32_t w = static_cast<uint32_t>(img.width);
    const uint32_t h = static_cast<uint32_t>(img.height);
    const size_t n = img.pixel_count();
    const uint32_t image_byte_count = w * h * 6u;

    // Layout:
    // 0..7: TIFF header (II, 42, IFD offset = 8)
    // 8..:  IFD (2 + 11*12 + 4 = 138 bytes -> ends at 146)
    // 146..151: BitsPerSample[3] = {16, 16, 16}
    // 152..: interleaved RGB16 pixel data
    constexpr uint32_t kIfdOffset = 8;
    constexpr uint16_t kTagCount = 11;
    constexpr uint32_t kBpsOffset = kIfdOffset + 2 + kTagCount * 12 + 4;
    constexpr uint32_t kDataOffset = kBpsOffset + 6;

    // Header
    out.put('I');
    out.put('I');
    write_u16_le(out, 42);
    write_u32_le(out, kIfdOffset);

    // IFD (tags sorted in ascending order)
    write_u16_le(out, kTagCount);
    write_tiff_tag(out, 256, 4, 1, w);                 // ImageWidth (LONG)
    write_tiff_tag(out, 257, 4, 1, h);                 // ImageLength (LONG)
    write_tiff_tag(out, 258, 3, 3, kBpsOffset);        // BitsPerSample (SHORT[3])
    write_tiff_tag(out, 259, 3, 1, 1);                 // Compression = None
    write_tiff_tag(out, 262, 3, 1, 2);                 // PhotometricInterpretation = RGB
    write_tiff_tag(out, 273, 4, 1, kDataOffset);       // StripOffsets
    write_tiff_tag(out, 277, 3, 1, 3);                 // SamplesPerPixel = 3
    write_tiff_tag(out, 278, 4, 1, h);                 // RowsPerStrip = h
    write_tiff_tag(out, 279, 4, 1, image_byte_count);  // StripByteCounts
    write_tiff_tag(out, 284, 3, 1, 1);                 // PlanarConfiguration = Chunky
    write_tiff_tag(out, 339, 3, 1, 1);                 // SampleFormat = Unsigned int
    write_u32_le(out, 0);                              // Next IFD = 0

    // BitsPerSample values
    write_u16_le(out, 16);
    write_u16_le(out, 16);
    write_u16_le(out, 16);

    ChannelStretchParams stretch;
    float linear_scale = 1.0f;
    float srgb_inv_white = 1.0f;
    const bool use_srgb_stretch = auto_stretch && is_normal_mode;
    const bool use_mtf_stretch = auto_stretch && !is_normal_mode;

    if (use_srgb_stretch) {
        srgb_inv_white = 1.0f / estimate_srgb_white_point(img);
    } else if (use_mtf_stretch) {
        stretch = estimate_mtf_params(img);
    } else {
        float max_val = 0.0f;
        for (size_t i = 0; i < n; ++i) {
            max_val = std::max({max_val, img.r[i], img.g[i], img.b[i]});
        }
        if (max_val <= 1.0f) linear_scale = 65535.0f;
        else if (max_val <= 16383.0f) linear_scale = 65535.0f / 16383.0f;
        else if (max_val <= 65535.0f) linear_scale = 1.0f;
        else linear_scale = 65535.0f / max_val;
    }

    std::vector<uint8_t> row_buf(static_cast<size_t>(w) * 6u);
    for (uint32_t y = 0; y < h; ++y) {
        const size_t row_base = static_cast<size_t>(y) * w;
        for (uint32_t x = 0; x < w; ++x) {
            const size_t idx = row_base + x;
            uint16_t rgb[3];
            if (use_srgb_stretch) {
                rgb[0] = static_cast<uint16_t>(std::lround(linear_to_srgb(img.r[idx] * srgb_inv_white) * 65535.0f));
                rgb[1] = static_cast<uint16_t>(std::lround(linear_to_srgb(img.g[idx] * srgb_inv_white) * 65535.0f));
                rgb[2] = static_cast<uint16_t>(std::lround(linear_to_srgb(img.b[idx] * srgb_inv_white) * 65535.0f));
            } else if (use_mtf_stretch) {
                rgb[0] = static_cast<uint16_t>(std::lround(eval_stretched(img.r[idx], 0, stretch) * 65535.0f));
                rgb[1] = static_cast<uint16_t>(std::lround(eval_stretched(img.g[idx], 1, stretch) * 65535.0f));
                rgb[2] = static_cast<uint16_t>(std::lround(eval_stretched(img.b[idx], 2, stretch) * 65535.0f));
            } else {
                rgb[0] = static_cast<uint16_t>(std::clamp(std::lround(std::max(0.0f, img.r[idx]) * linear_scale), 0L, 65535L));
                rgb[1] = static_cast<uint16_t>(std::clamp(std::lround(std::max(0.0f, img.g[idx]) * linear_scale), 0L, 65535L));
                rgb[2] = static_cast<uint16_t>(std::clamp(std::lround(std::max(0.0f, img.b[idx]) * linear_scale), 0L, 65535L));
            }
            const size_t o = static_cast<size_t>(x) * 6u;
            row_buf[o + 0] = static_cast<uint8_t>(rgb[0] & 0xFFu);
            row_buf[o + 1] = static_cast<uint8_t>((rgb[0] >> 8) & 0xFFu);
            row_buf[o + 2] = static_cast<uint8_t>(rgb[1] & 0xFFu);
            row_buf[o + 3] = static_cast<uint8_t>((rgb[1] >> 8) & 0xFFu);
            row_buf[o + 4] = static_cast<uint8_t>(rgb[2] & 0xFFu);
            row_buf[o + 5] = static_cast<uint8_t>((rgb[2] >> 8) & 0xFFu);
        }
        out.write(reinterpret_cast<const char*>(row_buf.data()),
                  static_cast<std::streamsize>(row_buf.size()));
    }

    if (!out.good()) {
        err = "Error writing TIFF pixel data to: " + path;
        return false;
    }
    return true;
}

void compute_mtf_stretch_rgba8(const RgbImageF32& img,
                               int max_edge,
                               int& out_w,
                               int& out_h,
                               std::vector<uint8_t>& rgba_out) {
    out_w = 0;
    out_h = 0;
    rgba_out.clear();
    RgbImageF32 small_img = downsample_rgb_box(img, max_edge);
    if (small_img.empty()) return;

    out_w = small_img.width;
    out_h = small_img.height;
    const ChannelStretchParams p = estimate_mtf_params(small_img);
    const size_t total = small_img.pixel_count();
    rgba_out.resize(total * 4u);
    for (size_t i = 0; i < total; ++i) {
        rgba_out[i * 4 + 0] = static_cast<uint8_t>(std::lround(eval_stretched(small_img.r[i], 0, p) * 255.0f));
        rgba_out[i * 4 + 1] = static_cast<uint8_t>(std::lround(eval_stretched(small_img.g[i], 1, p) * 255.0f));
        rgba_out[i * 4 + 2] = static_cast<uint8_t>(std::lround(eval_stretched(small_img.b[i], 2, p) * 255.0f));
        rgba_out[i * 4 + 3] = 255;
    }
}

void compute_srgb_preview_rgba8(const RgbImageF32& img,
                                int max_edge,
                                int& out_w,
                                int& out_h,
                                std::vector<uint8_t>& rgba_out) {
    out_w = 0;
    out_h = 0;
    rgba_out.clear();
    RgbImageF32 small_img = downsample_rgb_box(img, max_edge);
    if (small_img.empty()) return;

    out_w = small_img.width;
    out_h = small_img.height;
    const float inv_white = 1.0f / estimate_srgb_white_point(small_img);
    const size_t total = small_img.pixel_count();
    rgba_out.resize(total * 4u);
    for (size_t i = 0; i < total; ++i) {
        rgba_out[i * 4 + 0] = static_cast<uint8_t>(std::lround(linear_to_srgb(small_img.r[i] * inv_white) * 255.0f));
        rgba_out[i * 4 + 1] = static_cast<uint8_t>(std::lround(linear_to_srgb(small_img.g[i] * inv_white) * 255.0f));
        rgba_out[i * 4 + 2] = static_cast<uint8_t>(std::lround(linear_to_srgb(small_img.b[i] * inv_white) * 255.0f));
        rgba_out[i * 4 + 3] = 255;
    }
}

}  // namespace astro
