#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include "core/calibration.h"
#include "core/raw_decoder.h"
#include "core/stacker.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <iomanip>
#include <sstream>
#include <string>
#include <vector>

namespace {

std::string jstring_to_std(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::vector<std::string> jstring_array_to_vec(JNIEnv* env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    const jsize len = env->GetArrayLength(arr);
    out.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(jstring_to_std(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return out;
}

std::string json_escape(const std::string& s) {
    std::ostringstream oss;
    for (unsigned char c : s) {
        switch (c) {
            case '\"': oss << "\\\""; break;
            case '\\': oss << "\\\\"; break;
            case '\b': oss << "\\b"; break;
            case '\f': oss << "\\f"; break;
            case '\n': oss << "\\n"; break;
            case '\r': oss << "\\r"; break;
            case '\t': oss << "\\t"; break;
            default:
                if (c < 0x20) {
                    oss << "\\u00" << std::hex << std::setw(2) << std::setfill('0')
                        << static_cast<int>(c) << std::dec;
                } else {
                    oss << static_cast<char>(c);
                }
                break;
        }
    }
    return oss.str();
}

float safe_json_float(float v) {
    return std::isfinite(v) ? v : 0.0f;
}

std::string frame_result_to_json(const astro::FrameResult& r) {
    std::ostringstream oss;
    oss << std::fixed << std::setprecision(4);
    oss << "{"
        << "\"frameIndex\":" << r.frame_index << ","
        << "\"frameId\":\"" << json_escape(r.frame_id) << "\","
        << "\"accepted\":" << (r.accepted ? "true" : "false") << ","
        << "\"starCount\":" << r.quality.star_count << ","
        << "\"medianFwhm\":" << safe_json_float(r.quality.median_fwhm) << ","
        << "\"medianEccentricity\":" << safe_json_float(r.quality.median_eccentricity) << ","
        << "\"bgMedian\":[" << safe_json_float(r.quality.bg_median[0]) << ","
        << safe_json_float(r.quality.bg_median[1]) << ","
        << safe_json_float(r.quality.bg_median[2]) << "],"
        << "\"registrationSuccess\":" << (r.registration.success ? "true" : "false") << ","
        << "\"inlierCount\":" << r.registration.inlier_count << ","
        << "\"rmsErrorPx\":" << safe_json_float(r.registration.rms_error_px) << ","
        << "\"alignmentScore\":" << safe_json_float(r.registration.alignment_score) << ","
        << "\"message\":\"" << json_escape(r.message) << "\""
        << "}";
    return oss.str();
}

std::string stack_summary_to_json(const astro::StackSummary& s, bool success) {
    std::ostringstream oss;
    oss << "{"
        << "\"totalFrames\":" << s.total_frames << ","
        << "\"acceptedFrames\":" << s.accepted_frames << ","
        << "\"rejectedFrames\":" << s.rejected_frames << ","
        << "\"width\":" << s.width << ","
        << "\"height\":" << s.height << ","
        << "\"outFitsPath\":\"" << json_escape(s.out_fits_path) << "\","
        << "\"outTiffPath\":\"" << json_escape(s.out_tiff_path) << "\","
        << "\"success\":" << (success ? "true" : "false") << ","
        << "\"message\":\"" << json_escape(s.message) << "\""
        << "}";
    return oss.str();
}

astro::DeepSkyStackSession* from_handle(jlong handle) {
    return reinterpret_cast<astro::DeepSkyStackSession*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeLibRawVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF(astro::libraw_version_string().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeInspectRawFile(JNIEnv* env, jobject, jstring jpath) {
    const std::string path = jstring_to_std(env, jpath);
    astro::BayerImageU16 out;
    astro::RawMetadata meta;
    std::string err;
    const auto t0 = std::chrono::steady_clock::now();
    const bool ok = astro::decode_raw_bayer(path, out, meta, err);
    const auto elapsed_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();

    std::ostringstream oss;
    oss << std::fixed << std::setprecision(4);
    oss << "{"
        << "\"success\":" << (ok ? "true" : "false") << ","
        << "\"width\":" << meta.width << ","
        << "\"height\":" << meta.height << ","
        << "\"bayerPattern\":\"" << astro::bayer_pattern_to_string(meta.pattern) << "\","
        << "\"whiteLevel\":" << safe_json_float(meta.white_level) << ","
        << "\"iso\":" << safe_json_float(meta.iso) << ","
        << "\"shutterSec\":" << safe_json_float(meta.shutter_sec) << ","
        << "\"cameraModel\":\"" << json_escape(meta.camera_model) << "\","
        << "\"decodeMs\":" << elapsed_ms << ","
        << "\"error\":\"" << json_escape(err) << "\""
        << "}";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeBuildMasterBias(
    JNIEnv* env, jobject, jobjectArray jpaths, jstring jout_fits, jfloat kappa) {
    const auto paths = jstring_array_to_vec(env, jpaths);
    const std::string out_fits = jstring_to_std(env, jout_fits);
    std::string err;
    if (!astro::build_master_bias_from_files(paths, out_fits, kappa, err)) {
        return env->NewStringUTF(err.c_str());
    }
    return nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeBuildMasterDark(
    JNIEnv* env, jobject, jobjectArray jpaths, jstring jout_fits, jfloat kappa) {
    const auto paths = jstring_array_to_vec(env, jpaths);
    const std::string out_fits = jstring_to_std(env, jout_fits);
    std::string err;
    if (!astro::build_master_dark_from_files(paths, out_fits, kappa, err)) {
        return env->NewStringUTF(err.c_str());
    }
    return nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeBuildMasterFlat(
    JNIEnv* env, jobject, jobjectArray jpaths, jstring jbias_fits, jstring jout_fits, jfloat kappa) {
    const auto paths = jstring_array_to_vec(env, jpaths);
    const std::string bias_fits = jstring_to_std(env, jbias_fits);
    const std::string out_fits = jstring_to_std(env, jout_fits);
    std::string err;
    if (!astro::build_master_flat_from_files(paths, bias_fits, out_fits, kappa, err)) {
        return env->NewStringUTF(err.c_str());
    }
    return nullptr;
}

JNIEXPORT jlong JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeCreateSession(
    JNIEnv*, jobject,
    jint demosaic_mode,
    jint stack_mode,
    jint alignment_mode,
    jint blend_mode,
    jfloat kappa_sigma,
    jint min_stars,
    jfloat max_fwhm,
    jfloat max_eccentricity,
    jfloat max_rms_px,
    jint max_threads,
    jboolean apply_white_balance,
    jfloat min_image_corr) {
    astro::StackConfig cfg;
    cfg.demosaic_mode = (demosaic_mode == 1)
                            ? astro::DemosaicMode::SuperpixelBin2
                            : astro::DemosaicMode::MalvarMHC;
    cfg.stack_mode = (stack_mode == 1)
                         ? astro::StackMode::Normal
                         : astro::StackMode::Astro;
    switch (alignment_mode) {
        case 1: cfg.alignment_mode = astro::AlignmentMode::None; break;
        case 2: cfg.alignment_mode = astro::AlignmentMode::StarAffine; break;
        case 3: cfg.alignment_mode = astro::AlignmentMode::ImagePyramid; break;
        default: cfg.alignment_mode = astro::AlignmentMode::Auto; break;
    }
    switch (blend_mode) {
        case 1: cfg.blend_mode = astro::BlendMode::Mean; break;
        case 2: cfg.blend_mode = astro::BlendMode::Maximum; break;
        default: cfg.blend_mode = astro::BlendMode::SigmaClip; break;
    }
    cfg.kappa_sigma = kappa_sigma;
    cfg.min_stars = min_stars;
    cfg.max_fwhm = max_fwhm;
    cfg.max_eccentricity = max_eccentricity;
    cfg.max_rms_px = max_rms_px;
    cfg.max_threads = max_threads;
    cfg.apply_white_balance = (apply_white_balance == JNI_TRUE);
    cfg.min_image_corr = min_image_corr;
    auto* session = new astro::DeepSkyStackSession(cfg);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeLoadCalibration(
    JNIEnv* env, jobject, jlong handle, jstring jdark, jstring jflat, jstring jbias) {
    auto* session = from_handle(handle);
    if (!session) return env->NewStringUTF("Invalid session handle");
    std::string err;
    if (!session->load_calibration_files(
            jstring_to_std(env, jdark),
            jstring_to_std(env, jflat),
            jstring_to_std(env, jbias),
            err)) {
        return env->NewStringUTF(err.c_str());
    }
    return nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeAddLightFile(
    JNIEnv* env, jobject, jlong handle, jstring jnef_path) {
    auto* session = from_handle(handle);
    if (!session) {
        astro::FrameResult err_res;
        err_res.message = "Invalid session handle";
        return env->NewStringUTF(frame_result_to_json(err_res).c_str());
    }
    const std::string path = jstring_to_std(env, jnef_path);
    const astro::FrameResult res = session->add_light_file(path);
    return env->NewStringUTF(frame_result_to_json(res).c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeSetFrameAccepted(
    JNIEnv*, jobject, jlong handle, jint frame_index, jboolean accepted) {
    auto* session = from_handle(handle);
    if (!session) return JNI_FALSE;
    return session->set_frame_accepted(frame_index, accepted == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeGetRefDimensions(
    JNIEnv* env, jobject, jlong handle) {
    auto* session = from_handle(handle);
    jint dims[2] = {0, 0};
    if (session) {
        dims[0] = session->ref_width();
        dims[1] = session->ref_height();
    }
    jintArray out = env->NewIntArray(2);
    if (out) {
        env->SetIntArrayRegion(out, 0, 2, dims);
    }
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeRenderPreviewBitmap(
    JNIEnv* env, jobject, jlong handle, jint max_edge, jobject bitmap) {
    auto* session = from_handle(handle);
    if (!session || !bitmap) return JNI_FALSE;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }

    int out_w = 0;
    int out_h = 0;
    std::vector<uint8_t> rgba;
    if (!session->render_live_preview_rgba8(max_edge, out_w, out_h, rgba)) {
        return JNI_FALSE;
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        return JNI_FALSE;
    }

    const int copy_w = std::min(out_w, static_cast<int>(info.width));
    const int copy_h = std::min(out_h, static_cast<int>(info.height));
    auto* dst_base = static_cast<uint8_t*>(pixels);
    for (int y = 0; y < copy_h; ++y) {
        const uint8_t* src_row = rgba.data() + static_cast<size_t>(y) * static_cast<size_t>(out_w) * 4u;
        uint8_t* dst_row = dst_base + static_cast<size_t>(y) * info.stride;
        std::memcpy(dst_row, src_row, static_cast<size_t>(copy_w) * 4u);
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeFinalizeAndExport(
    JNIEnv* env, jobject, jlong handle, jstring jout_fits, jstring jout_tiff, jboolean stretch_tiff) {
    auto* session = from_handle(handle);
    if (!session) {
        astro::StackSummary s;
        s.message = "Invalid session handle";
        return env->NewStringUTF(stack_summary_to_json(s, false).c_str());
    }
    std::string err;
    const astro::StackSummary summary = session->finalize_and_export(
        jstring_to_std(env, jout_fits),
        jstring_to_std(env, jout_tiff),
        stretch_tiff == JNI_TRUE,
        err);
    const bool ok = err.empty();
    return env->NewStringUTF(stack_summary_to_json(summary, ok).c_str());
}

JNIEXPORT void JNICALL
Java_com_nikonremote_astro_AstroStackerNative_nativeDestroySession(
    JNIEnv*, jobject, jlong handle) {
    delete from_handle(handle);
}

}  // extern "C"
