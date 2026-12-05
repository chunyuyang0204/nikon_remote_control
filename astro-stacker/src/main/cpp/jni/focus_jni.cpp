#include <android/bitmap.h>
#include <jni.h>

#include "focus/focus_session.h"

#include <algorithm>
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

double safe_double(double v, double fallback = 0.0) {
    return std::isfinite(v) ? v : fallback;
}

std::string frame_result_to_json(const focus::FocusFrameResult& r) {
    std::ostringstream oss;
    oss << std::fixed << std::setprecision(5);
    oss << "{"
        << "\"frameIndex\":" << r.frame_index << ","
        << "\"frameId\":\"" << json_escape(r.frame_id) << "\","
        << "\"accepted\":" << (r.accepted ? "true" : "false") << ","
        << "\"width\":" << r.width << ","
        << "\"height\":" << r.height << ","
        << "\"meanSharpness\":" << safe_double(r.mean_sharpness) << ","
        << "\"wonPixelRatio\":" << safe_double(r.won_pixel_ratio) << ","
        << "\"scale\":" << safe_double(r.transform.scale, 1.0) << ","
        << "\"tx\":" << safe_double(r.transform.tx) << ","
        << "\"ty\":" << safe_double(r.transform.ty) << ","
        << "\"ncc\":" << safe_double(r.transform.ncc) << ","
        << "\"alignSuccess\":" << (r.transform.success ? "true" : "false") << ","
        << "\"elapsedMs\":" << r.elapsed_ms << ","
        << "\"message\":\"" << json_escape(r.message) << "\""
        << "}";
    return oss.str();
}

std::string summary_to_json(const focus::FocusStackSummary& s) {
    std::ostringstream oss;
    oss << "{"
        << "\"totalFrames\":" << s.total_frames << ","
        << "\"acceptedFrames\":" << s.accepted_frames << ","
        << "\"width\":" << s.width << ","
        << "\"height\":" << s.height << ","
        << "\"outTiffPath\":\"" << json_escape(s.out_tiff_path) << "\","
        << "\"success\":" << (s.success ? "true" : "false") << ","
        << "\"message\":\"" << json_escape(s.message) << "\""
        << "}";
    return oss.str();
}

focus::FocusStackSession* from_handle(jlong handle) {
    return reinterpret_cast<focus::FocusStackSession*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeCreateSession(
    JNIEnv*, jobject,
    jboolean align_enabled,
    jint pyramid_levels,
    jint max_threads) {
    focus::FocusConfig cfg;
    cfg.align_enabled = (align_enabled == JNI_TRUE);
    cfg.pyramid_levels = pyramid_levels;
    cfg.max_threads = max_threads;
    auto* session = new focus::FocusStackSession(cfg);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT void JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeDestroySession(
    JNIEnv*, jobject, jlong handle) {
    delete from_handle(handle);
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeAddBitmap(
    JNIEnv* env, jobject, jlong handle, jobject bitmap, jstring jframe_id) {
    const std::string frame_id = jstring_to_std(env, jframe_id);
    auto* session = from_handle(handle);
    if (!session || !bitmap) {
        focus::FocusFrameResult fail;
        fail.frame_id = frame_id;
        fail.message = "Invalid handle or null bitmap";
        return env->NewStringUTF(frame_result_to_json(fail).c_str());
    }

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        focus::FocusFrameResult fail;
        fail.frame_id = frame_id;
        fail.message = "AndroidBitmap_getInfo failed";
        return env->NewStringUTF(frame_result_to_json(fail).c_str());
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        focus::FocusFrameResult fail;
        fail.frame_id = frame_id;
        fail.message = "Bitmap must be ARGB_8888";
        return env->NewStringUTF(frame_result_to_json(fail).c_str());
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        focus::FocusFrameResult fail;
        fail.frame_id = frame_id;
        fail.message = "AndroidBitmap_lockPixels failed";
        return env->NewStringUTF(frame_result_to_json(fail).c_str());
    }

    const int w = static_cast<int>(info.width);
    const int h = static_cast<int>(info.height);
    const auto* src_base = static_cast<const uint8_t*>(pixels);
    std::vector<uint8_t> tight_rgba;
    const uint8_t* rgba_ptr = src_base;
    if (info.stride != static_cast<uint32_t>(w) * 4u) {
        tight_rgba.resize(static_cast<size_t>(w) * static_cast<size_t>(h) * 4u);
        for (int y = 0; y < h; ++y) {
            std::memcpy(
                tight_rgba.data() + static_cast<size_t>(y) * static_cast<size_t>(w) * 4u,
                src_base + static_cast<size_t>(y) * info.stride,
                static_cast<size_t>(w) * 4u);
        }
        rgba_ptr = tight_rgba.data();
    }

    const focus::FocusFrameResult res = session->add_frame_rgba8(rgba_ptr, w, h, frame_id);
    AndroidBitmap_unlockPixels(env, bitmap);
    return env->NewStringUTF(frame_result_to_json(res).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeAddRawFile(
    JNIEnv* env, jobject, jlong handle, jstring jraw_path, jint max_edge) {
    const std::string raw_path = jstring_to_std(env, jraw_path);
    auto* session = from_handle(handle);
    if (!session) {
        focus::FocusFrameResult fail;
        fail.frame_id = raw_path;
        fail.message = "Invalid session handle";
        return env->NewStringUTF(frame_result_to_json(fail).c_str());
    }
    const focus::FocusFrameResult res = session->add_raw_file(raw_path, max_edge);
    return env->NewStringUTF(frame_result_to_json(res).c_str());
}

JNIEXPORT jbyteArray JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeExtractRawPreviewJpeg(
    JNIEnv* env, jobject, jstring jraw_path) {
    const std::string raw_path = jstring_to_std(env, jraw_path);
    std::vector<uint8_t> jpeg;
    std::string err;
    if (!focus::FocusStackSession::extract_raw_thumb_jpeg(raw_path, jpeg, err) || jpeg.empty()) {
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(jpeg.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(jpeg.size()),
                            reinterpret_cast<const jbyte*>(jpeg.data()));
    return out;
}

JNIEXPORT jintArray JNICALL
Java_com_nikonremote_focus_FocusStackerNative_nativeGetRefDimensions(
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
Java_com_nikonremote_focus_FocusStackerNative_nativeRenderPreviewBitmap(
    JNIEnv* env, jobject, jlong handle, jint max_edge, jint view_mode, jobject bitmap) {
    auto* session = from_handle(handle);
    if (!session || !bitmap) return JNI_FALSE;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }

    const auto mode = (view_mode == 1)
                          ? focus::FocusViewMode::DepthMap
                          : focus::FocusViewMode::Fused;
    int out_w = 0;
    int out_h = 0;
    std::vector<uint8_t> rgba;
    if (!session->render_preview_rgba8(max_edge, mode, out_w, out_h, rgba)) {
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
Java_com_nikonremote_focus_FocusStackerNative_nativeExportTiff16(
    JNIEnv* env, jobject, jlong handle, jstring jout_tiff) {
    auto* session = from_handle(handle);
    const std::string out_tiff = jstring_to_std(env, jout_tiff);
    if (!session) {
        focus::FocusStackSummary s;
        s.out_tiff_path = out_tiff;
        s.message = "Invalid session handle";
        return env->NewStringUTF(summary_to_json(s).c_str());
    }
    const focus::FocusStackSummary summary = session->export_tiff16(out_tiff);
    return env->NewStringUTF(summary_to_json(summary).c_str());
}

}  // extern "C"
