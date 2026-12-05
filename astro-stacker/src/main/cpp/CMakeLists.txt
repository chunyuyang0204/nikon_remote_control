cmake_minimum_required(VERSION 3.22.1)
project(astro_stacker LANGUAGES C CXX)

if(ANDROID)
    option(ASTRO_BUILD_TESTS "Build host C++ unit tests" OFF)
else()
    option(ASTRO_BUILD_TESTS "Build host C++ unit tests" ON)
endif()

set(LIBRAW_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/LibRaw")

set(LIBRAW_SOURCES
    "${LIBRAW_DIR}/src/libraw_c_api.cpp"
    "${LIBRAW_DIR}/src/libraw_datastream.cpp"
    "${LIBRAW_DIR}/src/decoders/canon_600.cpp"
    "${LIBRAW_DIR}/src/decoders/crx.cpp"
    "${LIBRAW_DIR}/src/decoders/decoders_dcraw.cpp"
    "${LIBRAW_DIR}/src/decoders/decoders_libraw_dcrdefs.cpp"
    "${LIBRAW_DIR}/src/decoders/decoders_libraw.cpp"
    "${LIBRAW_DIR}/src/decoders/dng.cpp"
    "${LIBRAW_DIR}/src/decoders/fp_dng.cpp"
    "${LIBRAW_DIR}/src/decoders/fuji_compressed.cpp"
    "${LIBRAW_DIR}/src/decoders/generic.cpp"
    "${LIBRAW_DIR}/src/decoders/kodak_decoders.cpp"
    "${LIBRAW_DIR}/src/decoders/load_mfbacks.cpp"
    "${LIBRAW_DIR}/src/decoders/smal.cpp"
    "${LIBRAW_DIR}/src/decoders/unpack_thumb.cpp"
    "${LIBRAW_DIR}/src/decoders/unpack.cpp"
    "${LIBRAW_DIR}/src/demosaic/aahd_demosaic.cpp"
    "${LIBRAW_DIR}/src/demosaic/ahd_demosaic.cpp"
    "${LIBRAW_DIR}/src/demosaic/dcb_demosaic.cpp"
    "${LIBRAW_DIR}/src/demosaic/dht_demosaic.cpp"
    "${LIBRAW_DIR}/src/demosaic/misc_demosaic.cpp"
    "${LIBRAW_DIR}/src/demosaic/xtrans_demosaic.cpp"
    "${LIBRAW_DIR}/src/integration/dngsdk_glue.cpp"
    "${LIBRAW_DIR}/src/integration/rawspeed_glue.cpp"
    "${LIBRAW_DIR}/src/metadata/adobepano.cpp"
    "${LIBRAW_DIR}/src/metadata/canon.cpp"
    "${LIBRAW_DIR}/src/metadata/ciff.cpp"
    "${LIBRAW_DIR}/src/metadata/cr3_parser.cpp"
    "${LIBRAW_DIR}/src/metadata/epson.cpp"
    "${LIBRAW_DIR}/src/metadata/exif_gps.cpp"
    "${LIBRAW_DIR}/src/metadata/fuji.cpp"
    "${LIBRAW_DIR}/src/metadata/identify_tools.cpp"
    "${LIBRAW_DIR}/src/metadata/identify.cpp"
    "${LIBRAW_DIR}/src/metadata/kodak.cpp"
    "${LIBRAW_DIR}/src/metadata/leica.cpp"
    "${LIBRAW_DIR}/src/metadata/makernotes.cpp"
    "${LIBRAW_DIR}/src/metadata/mediumformat.cpp"
    "${LIBRAW_DIR}/src/metadata/minolta.cpp"
    "${LIBRAW_DIR}/src/metadata/misc_parsers.cpp"
    "${LIBRAW_DIR}/src/metadata/nikon.cpp"
    "${LIBRAW_DIR}/src/metadata/normalize_model.cpp"
    "${LIBRAW_DIR}/src/metadata/olympus.cpp"
    "${LIBRAW_DIR}/src/metadata/hasselblad_model.cpp"
    "${LIBRAW_DIR}/src/metadata/p1.cpp"
    "${LIBRAW_DIR}/src/metadata/pentax.cpp"
    "${LIBRAW_DIR}/src/metadata/samsung.cpp"
    "${LIBRAW_DIR}/src/metadata/sony.cpp"
    "${LIBRAW_DIR}/src/metadata/tiff.cpp"
    "${LIBRAW_DIR}/src/postprocessing/aspect_ratio.cpp"
    "${LIBRAW_DIR}/src/postprocessing/dcraw_process.cpp"
    "${LIBRAW_DIR}/src/postprocessing/mem_image.cpp"
    "${LIBRAW_DIR}/src/postprocessing/postprocessing_aux.cpp"
    "${LIBRAW_DIR}/src/postprocessing/postprocessing_utils_dcrdefs.cpp"
    "${LIBRAW_DIR}/src/postprocessing/postprocessing_utils.cpp"
    "${LIBRAW_DIR}/src/preprocessing/ext_preprocess.cpp"
    "${LIBRAW_DIR}/src/preprocessing/raw2image.cpp"
    "${LIBRAW_DIR}/src/preprocessing/subtract_black.cpp"
    "${LIBRAW_DIR}/src/tables/cameralist.cpp"
    "${LIBRAW_DIR}/src/tables/colorconst.cpp"
    "${LIBRAW_DIR}/src/tables/colordata.cpp"
    "${LIBRAW_DIR}/src/tables/wblists.cpp"
    "${LIBRAW_DIR}/src/utils/curves.cpp"
    "${LIBRAW_DIR}/src/utils/decoder_info.cpp"
    "${LIBRAW_DIR}/src/utils/init_close_utils.cpp"
    "${LIBRAW_DIR}/src/utils/open.cpp"
    "${LIBRAW_DIR}/src/utils/phaseone_processing.cpp"
    "${LIBRAW_DIR}/src/utils/read_utils.cpp"
    "${LIBRAW_DIR}/src/utils/thumb_utils.cpp"
    "${LIBRAW_DIR}/src/utils/utils_dcraw.cpp"
    "${LIBRAW_DIR}/src/utils/utils_libraw.cpp"
    "${LIBRAW_DIR}/src/write/apply_profile.cpp"
    "${LIBRAW_DIR}/src/write/file_write.cpp"
    "${LIBRAW_DIR}/src/write/tiff_writer.cpp"
    "${LIBRAW_DIR}/src/x3f/x3f_parse_process.cpp"
    "${LIBRAW_DIR}/src/x3f/x3f_utils_patched.cpp"
)

add_library(libraw_r STATIC ${LIBRAW_SOURCES})
set_target_properties(libraw_r PROPERTIES
    CXX_STANDARD 14
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
    POSITION_INDEPENDENT_CODE ON
)
target_include_directories(libraw_r PUBLIC "${LIBRAW_DIR}")
target_compile_options(libraw_r PRIVATE
    -O3
    -fexceptions
    -Wno-deprecated-declarations
    -w
)
if(NOT ANDROID)
    find_package(Threads REQUIRED)
    target_link_libraries(libraw_r PUBLIC Threads::Threads)
endif()

set(ASTRO_CORE_SOURCES
    "${CMAKE_CURRENT_SOURCE_DIR}/core/raw_decoder.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/calibration.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/demosaic.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/star_detect.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/registration.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/stacker.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/core/io_formats.cpp"
)

add_library(astro_core STATIC ${ASTRO_CORE_SOURCES})
set_target_properties(astro_core PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
    POSITION_INDEPENDENT_CODE ON
)
target_include_directories(astro_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
target_compile_options(astro_core PRIVATE
    -O3
    -fexceptions
    -Wall
    -Wextra
    -Wno-unused-parameter
)
target_link_libraries(astro_core PUBLIC libraw_r m)
if(NOT ANDROID)
    target_link_libraries(astro_core PUBLIC Threads::Threads)
endif()

set(FOCUS_CORE_SOURCES
    "${CMAKE_CURRENT_SOURCE_DIR}/focus/focus_align.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/focus/focus_pyramid.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/focus/focus_session.cpp"
)

add_library(focus_core STATIC ${FOCUS_CORE_SOURCES})
set_target_properties(focus_core PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
    POSITION_INDEPENDENT_CODE ON
)
target_include_directories(focus_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
target_compile_options(focus_core PRIVATE
    -O3
    -fexceptions
    -Wall
    -Wextra
    -Wno-unused-parameter
)
target_link_libraries(focus_core PUBLIC astro_core libraw_r m)
if(NOT ANDROID)
    target_link_libraries(focus_core PUBLIC Threads::Threads)
endif()

if(ANDROID)
    find_library(LOG_LIB log)
    find_library(JNIGRAPHICS_LIB jnigraphics)

    add_library(astro_stacker SHARED
        "${CMAKE_CURRENT_SOURCE_DIR}/jni/astro_jni.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/jni/focus_jni.cpp"
    )
    set_target_properties(astro_stacker PROPERTIES
        CXX_STANDARD 20
        CXX_STANDARD_REQUIRED ON
        CXX_EXTENSIONS OFF
    )
    target_compile_options(astro_stacker PRIVATE -O3 -fexceptions)
    target_link_libraries(astro_stacker PRIVATE
        astro_core
        focus_core
        ${LOG_LIB}
        ${JNIGRAPHICS_LIB}
    )
endif()

if(ASTRO_BUILD_TESTS)
    enable_testing()
    add_executable(astro_core_tests
        "${CMAKE_CURRENT_SOURCE_DIR}/tests/astro_core_tests.cpp"
    )
    set_target_properties(astro_core_tests PROPERTIES
        CXX_STANDARD 20
        CXX_STANDARD_REQUIRED ON
        CXX_EXTENSIONS OFF
    )
    target_compile_options(astro_core_tests PRIVATE -O2 -fexceptions -Wall -Wextra)
    target_link_libraries(astro_core_tests PRIVATE astro_core)
    add_test(NAME astro_core_tests COMMAND astro_core_tests)

    add_executable(focus_core_tests
        "${CMAKE_CURRENT_SOURCE_DIR}/tests/focus_core_tests.cpp"
    )
    set_target_properties(focus_core_tests PROPERTIES
        CXX_STANDARD 20
        CXX_STANDARD_REQUIRED ON
        CXX_EXTENSIONS OFF
    )
    target_compile_options(focus_core_tests PRIVATE -O2 -fexceptions -Wall -Wextra)
    target_link_libraries(focus_core_tests PRIVATE focus_core)
    add_test(NAME focus_core_tests COMMAND focus_core_tests)
endif()
