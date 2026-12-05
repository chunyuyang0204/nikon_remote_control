#pragma once

#include "core/types.h"
#include <string>

namespace astro {

std::string libraw_version_string();

bool decode_raw_bayer(const std::string& path,
                      BayerImageU16& out,
                      RawMetadata& meta,
                      std::string& err);

}  // namespace astro
