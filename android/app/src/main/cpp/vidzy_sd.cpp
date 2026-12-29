// JNI bridge to stable-diffusion.cpp (MIT): Wan video generation on the phone's CPU, and, as an
// experimental option, on the Adreno GPU through ggml's OpenCL backend.
// Kotlin side: com.vidzy.app.engine.SdNative.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#include "stable-diffusion.h"

#ifndef VIDZY_OPENCL
#define VIDZY_OPENCL 0
#endif
#if VIDZY_OPENCL
extern "C" void vidzy_opencl_set_allowed(bool allowed);
extern "C" void vidzy_opencl_status(char* buf, size_t size);
#endif

#define TAG "vidzy-sd"

static JavaVM* g_vm = nullptr;
static jclass g_native_cls = nullptr;   // SdNative, for the static log hook
static jmethodID g_on_log = nullptr;

static JNIEnv* env_for_thread() {
    JNIEnv* env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) return env;
    JavaVMAttachArgs args{JNI_VERSION_1_6, const_cast<char*>("sd-native"), nullptr};
#ifdef __ANDROID__
    if (g_vm->AttachCurrentThreadAsDaemon(&env, &args) != JNI_OK) return nullptr;
#else  // the desktop JDK's jni.h takes void** (used by the host test harness)
    if (g_vm->AttachCurrentThreadAsDaemon(reinterpret_cast<void**>(&env), &args) != JNI_OK) return nullptr;
#endif
    return env;
}

// Java strings <-> real UTF-8. JNI's own ...UTF calls use Java's modified UTF-8: an emoji in a prompt
// would reach the tokenizer as two broken characters, and engine text with a 4-byte or cut character
// would abort the app (Android checks NewStringUTF's input).
static std::string str(JNIEnv* env, jstring s) {
    std::string out;
    if (!s) return out;
    const jsize n = env->GetStringLength(s);
    std::vector<jchar> u((size_t) n);
    if (n > 0) env->GetStringRegion(s, 0, n, u.data());
    for (jsize i = 0; i < n; ++i) {
        uint32_t c = u[i];
        if (c >= 0xD800 && c <= 0xDFFF) {
            if (c <= 0xDBFF && i + 1 < n && u[i + 1] >= 0xDC00 && u[i + 1] <= 0xDFFF) c = 0x10000 + ((c - 0xD800) << 10) + (u[++i] - 0xDC00);
            else c = 0xFFFD;
        }
        if (c < 0x80) out += (char) c;
        else if (c < 0x800) { out += (char) (0xC0 | c >> 6); out += (char) (0x80 | (c & 0x3F)); }
        else if (c < 0x10000) { out += (char) (0xE0 | c >> 12); out += (char) (0x80 | (c >> 6 & 0x3F)); out += (char) (0x80 | (c & 0x3F)); }
        else { out += (char) (0xF0 | c >> 18); out += (char) (0x80 | (c >> 12 & 0x3F)); out += (char) (0x80 | (c >> 6 & 0x3F)); out += (char) (0x80 | (c & 0x3F)); }
    }
    return out;
}

static jstring jstr(JNIEnv* env, const char* text) {
    std::vector<jchar> u;
    const auto* p = reinterpret_cast<const unsigned char*>(text ? text : "");
    while (*p) {
        const int more = *p < 0x80 ? 0 : (*p & 0xE0) == 0xC0 ? 1 : (*p & 0xF0) == 0xE0 ? 2 : (*p & 0xF8) == 0xF0 ? 3 : -1;
        uint32_t c = more == 0 ? *p : more > 0 ? *p & (0x3F >> more) : 0;
        int k = 1;
        for (; k <= more && (p[k] & 0xC0) == 0x80; ++k) c = c << 6 | (p[k] & 0x3F);  // stops at the end of the text too
        if (k <= more || more < 0 || c > 0x10FFFF || (c >= 0xD800 && c <= 0xDFFF)) c = 0xFFFD;
        p += k;
        if (c < 0x10000) u.push_back((jchar) c);
        else { c -= 0x10000; u.push_back((jchar) (0xD800 + (c >> 10))); u.push_back((jchar) (0xDC00 + (c & 0x3FF))); }
    }
    static const jchar none = 0;
    return env->NewString(u.empty() ? &none : u.data(), (jsize) u.size());
}

// Saving the latent (hidden diagnostic option): the engine does not return the latent from
// sd_generate_video, but the DGL program it runs does. A first call only captures that exact
// program (logged at debug level just before it runs) and is cancelled at once; the program is
// then run on the context's own DGL context, which returns both the frames and the latent.
static std::atomic<bool> g_capturing{false};
static sd_ctx_t* g_capture_ctx = nullptr;
static std::mutex g_capture_mu;
static std::string g_captured;
static const char kProgramLine[] = "Executing DGL program:";

static void log_cb(enum sd_log_level_t level, const char* text, void*) {
    if (!text) return;
    if (strncmp(text, kProgramLine, sizeof(kProgramLine) - 1) == 0) {
        // The program holds the prompt: it never goes to logcat or the app log.
        if (g_capturing.load()) {
            std::string src(text + sizeof(kProgramLine) - 1);
            if (!src.empty() && src[0] == '\n') src.erase(0, 1);
            size_t origin = src.rfind(" --- ");  // the logger appends " --- file.cpp:line"
            if (origin != std::string::npos) src.erase(origin);
            { std::lock_guard<std::mutex> lock(g_capture_mu); g_captured = src; }
            sd_cancel_generation(g_capture_ctx, SD_CANCEL_ALL);
        }
        return;
    }
    int prio = level >= SD_LOG_ERROR ? ANDROID_LOG_ERROR : level == SD_LOG_WARN ? ANDROID_LOG_WARN
             : level == SD_LOG_INFO ? ANDROID_LOG_INFO : ANDROID_LOG_DEBUG;
    __android_log_write(prio, TAG, text);
    if (level < SD_LOG_INFO) return;  // the app log keeps info and above
    JNIEnv* env = env_for_thread();
    if (!env || !g_on_log) return;
    jstring s = jstr(env, text);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    env->CallStaticVoidMethod(g_native_cls, g_on_log, (jint) level, s);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(s);
}

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = env->FindClass("com/vidzy/app/engine/SdNative");
    if (!cls) return JNI_ERR;
    g_native_cls = reinterpret_cast<jclass>(env->NewGlobalRef(cls));
    g_on_log = env->GetStaticMethodID(cls, "onNativeLog", "(ILjava/lang/String;)V");
    sd_set_log_callback(log_cb, nullptr, true);
    return JNI_VERSION_1_6;
}

static thread_local std::string t_error;

static void set_error(const char* where, sd_status_t st) {
    const char* e = sd_get_last_error();
    t_error = std::string(where) + " (status " + std::to_string((int) st) + ")" + (e && *e ? std::string(": ") + e : "");
}

struct Handle {
    sd_ctx_t* ctx = nullptr;
    // Live preview (setPreview): off while interval is 0.
    int preview_interval = 0;
    int preview_side = 256;
    int preview_frames = 9;
    jobject preview_listener = nullptr;  // global ref
    jmethodID preview_method = nullptr;
};

// Extra engine options as "key=t:value;key=t:value", t = b (bool), i (int), f (float), s (string),
// F (comma-separated floats, e.g. "sample.sigmas=F:0.98,0.6,0" for a distilled model's schedule).
// Lets the Kotlin side tune stable-diffusion.cpp (cache mode, attention, ...) without a JNI change.
static sd_status_t apply_extras(sd_opt_t* o, const std::string& extras) {
    size_t pos = 0;
    while (pos < extras.size()) {
        size_t end = extras.find(';', pos);
        if (end == std::string::npos) end = extras.size();
        std::string item = extras.substr(pos, end - pos);
        pos = end + 1;
        if (item.empty()) continue;
        size_t eq = item.find('=');
        if (eq == std::string::npos || eq + 2 >= item.size() || item[eq + 2] != ':') {
            t_error = "bad engine option: " + item;
            return SD_STATUS_INVALID_ARGUMENT;
        }
        std::string key = item.substr(0, eq), val = item.substr(eq + 3);
        sd_status_t s;
        try {  // stoll/stod throw on a bad number; an exception must not cross into Java
            switch (item[eq + 1]) {
                case 'b': s = sd_opt_set_bool(o, key.c_str(), val == "1" || val == "true"); break;
                case 'i': s = sd_opt_set_int(o, key.c_str(), std::stoll(val)); break;
                case 'f': s = sd_opt_set_float(o, key.c_str(), std::stod(val)); break;
                case 's': s = sd_opt_set_string(o, key.c_str(), val.c_str()); break;
                case 'F': {
                    std::vector<float> list;
                    size_t p = 0;
                    while (p <= val.size()) {
                        size_t c = val.find(',', p);
                        if (c == std::string::npos) c = val.size();
                        size_t used = 0;
                        std::string num = val.substr(p, c - p);
                        list.push_back(std::stof(num, &used));
                        if (used != num.size()) throw std::invalid_argument(num);
                        p = c + 1;
                    }
                    s = sd_opt_set_floats(o, key.c_str(), list.data(), list.size());
                    break;
                }
                default: t_error = "bad engine option type: " + item; return SD_STATUS_INVALID_ARGUMENT;
            }
        } catch (const std::exception&) {
            t_error = "bad engine option value: " + item;
            return SD_STATUS_INVALID_ARGUMENT;
        }
        if (s != SD_STATUS_OK) { set_error(key.c_str(), s); return s; }
    }
    return SD_STATUS_OK;
}

// Driver and device names are outside text: keep them plain ASCII so NewStringUTF accepts them.
static jstring ascii(JNIEnv* env, const char* text) {
    std::string s(text ? text : "");
    for (char& c : s) if ((unsigned char) c >= 0x80 || (c < 0x20 && c != '\n' && c != '\t')) c = '?';
    return env->NewStringUTF(s.c_str());
}

// The GPU (OpenCL) is used only if this was called with true before the engine first lists its
// devices (the first create()). ggml lists the devices once per process, so a change takes effect
// after the app restarts.
extern "C" JNIEXPORT void JNICALL
Java_com_vidzy_app_engine_SdNative_setGpuAllowed(JNIEnv*, jclass, jboolean allowed) {
#if VIDZY_OPENCL
    vidzy_opencl_set_allowed(allowed);
#else
    (void) allowed;
#endif
}

// True when this build has the OpenCL backend in it.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_vidzy_app_engine_SdNative_hasGpuBackend(JNIEnv*, jclass) {
    return VIDZY_OPENCL ? JNI_TRUE : JNI_FALSE;
}

// How the OpenCL driver was found (or why not), for the reports.
extern "C" JNIEXPORT jstring JNICALL
Java_com_vidzy_app_engine_SdNative_gpuStatus(JNIEnv* env, jclass) {
#if VIDZY_OPENCL
    char buf[1024];
    vidzy_opencl_status(buf, sizeof(buf));
    return ascii(env, buf);
#else
    return env->NewStringUTF("not in this build");
#endif
}

// The engine's devices, one "name<TAB>description" per line (e.g. "CPU" and "GPUOpenCL").
// Listing them makes ggml look for devices, so call setGpuAllowed first.
extern "C" JNIEXPORT jstring JNICALL
Java_com_vidzy_app_engine_SdNative_devices(JNIEnv* env, jclass) {
    size_t need = sd_list_devices(nullptr, 0);
    std::vector<char> buf(need + 1, 0);
    sd_list_devices(buf.data(), buf.size());
    return ascii(env, buf.data());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_vidzy_app_engine_SdNative_lastError(JNIEnv* env, jclass) {
    return jstr(env, t_error.c_str());
}

// paths: diffusion model, t5xxl, vae (may be empty), tae (may be empty)
extern "C" JNIEXPORT jlong JNICALL
Java_com_vidzy_app_engine_SdNative_create(JNIEnv* env, jclass, jstring jdiff, jstring jt5, jstring jvae, jstring jtae,
                                          jint threads, jboolean runOnce, jboolean mmap, jstring jextras) {
    t_error.clear();
    std::string diff = str(env, jdiff), t5 = str(env, jt5), vae = str(env, jvae), tae = str(env, jtae);
    std::string extras = str(env, jextras);
    sd_ctx_opt_t* o = sd_ctx_opt_create();
    if (!o) { t_error = "out of memory creating options"; return 0; }
    sd_status_t st = SD_STATUS_OK;
    auto chk = [&](sd_status_t s, const char* key) { if (st == SD_STATUS_OK && s != SD_STATUS_OK) { st = s; set_error(key, s); } };
    chk(sd_opt_set_string(o, "diffusion_model_path", diff.c_str()), "diffusion_model_path");
    chk(sd_opt_set_string(o, "t5xxl_path", t5.c_str()), "t5xxl_path");
    if (!vae.empty()) chk(sd_opt_set_string(o, "vae_path", vae.c_str()), "vae_path");
    if (!tae.empty()) {
        chk(sd_opt_set_string(o, "taesd_path", tae.c_str()), "taesd_path");
        // With the full VAE given too, the tiny decoder is there only for the live preview.
        chk(sd_opt_set_bool(o, "tae_preview_only", !vae.empty()), "tae_preview_only");
    }
    if (threads > 0) chk(sd_opt_set_int(o, "n_threads", threads), "n_threads");
    chk(sd_opt_set_bool(o, "run_once", runOnce), "run_once");
    chk(sd_opt_set_bool(o, "enable_mmap", mmap), "enable_mmap");
    if (st == SD_STATUS_OK) st = apply_extras(o, extras);
    sd_ctx_t* ctx = nullptr;
    if (st == SD_STATUS_OK) {
        sd_status_t s = sd_ctx_create(o, &ctx);
        if (s != SD_STATUS_OK) { set_error("sd_ctx_create", s); ctx = nullptr; }
    }
    sd_opt_free(o);
    if (!ctx) return 0;
    auto* h = new Handle();
    h->ctx = ctx;
    return reinterpret_cast<jlong>(h);
}

extern "C" JNIEXPORT void JNICALL
Java_com_vidzy_app_engine_SdNative_free(JNIEnv* env, jclass, jlong ptr) {
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (!h) return;
    if (h->preview_listener) env->DeleteGlobalRef(h->preview_listener);
    sd_ctx_free(h->ctx);
    delete h;
}

extern "C" JNIEXPORT void JNICALL
Java_com_vidzy_app_engine_SdNative_cancel(JNIEnv*, jclass, jlong ptr) {
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (h && h->ctx) {
        sd_cancel_generation(h->ctx, SD_CANCEL_ALL);
        sd_dgl_ctx_cancel(sd_ctx_get_dgl_ctx(h->ctx));  // a run that saves the latent runs there
    }
}

// One RGB array per frame from packed U8 frames with c channels, or nullptr (OutOfMemoryError pending).
static jbyteArray rgb_frame(JNIEnv* env, const uint8_t* src, int64_t c, int64_t w, int64_t hh) {
    jbyteArray arr = env->NewByteArray((jsize) (w * hh * 3));
    if (!arr) return nullptr;
    if (c == 3) env->SetByteArrayRegion(arr, 0, (jsize) (w * hh * 3), reinterpret_cast<const jbyte*>(src));
    else {
        jbyte* dst = env->GetByteArrayElements(arr, nullptr);
        for (int64_t p = 0; p < w * hh; ++p)
            for (int k = 0; k < 3; ++k) dst[p * 3 + k] = (jbyte) src[p * c + (k < c ? k : 0)];
        env->ReleaseByteArrayElements(arr, dst, 0);
    }
    return arr;
}

// Runs the generation with its latent saved to latent_path. Returns the frames, or nullptr with
// *fallback set when the normal path should be used instead (reason in t_error), or nullptr
// without it when the run failed or was cancelled.
static jobjectArray generate_with_latent(JNIEnv* env, Handle* h, const sd_vid_gen_opt_t* o,
                                         const std::string& latent_path, bool* fallback) {
    *fallback = false;
    // 1. Capture the program. The log callback runs on the engine's thread while capturing, so the
    //    program arrives (and the cancel happens) before any model loads.
    { std::lock_guard<std::mutex> lock(g_capture_mu); g_captured.clear(); }
    g_capture_ctx = h->ctx;
    sd_set_log_callback(log_cb, nullptr, false);
    g_capturing = true;
    sd_result_t* probe = nullptr;
    sd_status_t ps = sd_generate_video(h->ctx, o, &probe);
    g_capturing = false;
    sd_set_log_callback(log_cb, nullptr, true);
    if (probe) sd_result_free(probe);
    sd_cancel_generation(h->ctx, SD_CANCEL_RESET);
    std::string src;
    { std::lock_guard<std::mutex> lock(g_capture_mu); src.swap(g_captured); }
    if (src.empty()) {
        t_error = "latent: the engine's program was not captured (status " + std::to_string((int) ps) + ")";
        *fallback = true;
        return nullptr;
    }
    // 2. Run it on the context's DGL context: same models, settings and progress callback.
    sd_dgl_ctx_t* dctx = sd_ctx_get_dgl_ctx(h->ctx);
    sd_dgl_result_t* res = nullptr;
    sd_status_t s = sd_dgl_run(dctx, src.c_str(), nullptr, 0, &res);
    if (s != SD_STATUS_OK || !res) {
        if (s == SD_STATUS_CANCELLED) { set_error("cancelled", s); return nullptr; }
        set_error("latent: sd_dgl_run", s);
        *fallback = true;
        return nullptr;
    }
    const sd_tensor_t* latent = sd_dgl_result_tensor(res, "latent");
    const sd_tensor_t* frames = sd_dgl_result_tensor(res, "video.frames");
    std::string note;
    if (!latent) note = "latent: the program returned no latent";
    else if (!sd_tensor_save(latent, latent_path.c_str())) note = "latent: saving failed";
    jobjectArray out = nullptr;
    if (!frames || sd_tensor_rank(frames) != 4 || sd_tensor_type(frames) != SD_TENSOR_U8) {
        sd_dgl_result_free(res);
        t_error = "latent: the program returned no frames";
        *fallback = true;
        return nullptr;
    }
    int64_t c = sd_tensor_dim(frames, 0), w = sd_tensor_dim(frames, 1), hh = sd_tensor_dim(frames, 2), n = sd_tensor_dim(frames, 3);
    const auto* data = static_cast<const uint8_t*>(sd_tensor_data(frames));
    jclass bytesCls = env->FindClass("[B");
    out = env->NewObjectArray((jsize) n, bytesCls, nullptr);
    for (int64_t i = 0; out && i < n; ++i) {
        jbyteArray arr = rgb_frame(env, data + i * c * w * hh, c, w, hh);
        if (!arr) { out = nullptr; break; }
        env->SetObjectArrayElement(out, (jsize) i, arr);
        env->DeleteLocalRef(arr);
    }
    sd_dgl_result_free(res);
    t_error = note;  // empty when the latent was saved
    return out;
}

// ---- live preview (agents/live-preview) ---------------------------------------------------------

// Turns the live preview on for the next generate() calls: every [interval] sampling steps the tiny
// decoder turns the current guess of the video into pictures. interval 0 or no listener = off.
// Call only while no generation runs on this handle.
extern "C" JNIEXPORT void JNICALL
Java_com_vidzy_app_engine_SdNative_setPreview(JNIEnv* env, jclass, jlong ptr, jint interval, jint maxSide,
                                              jint maxFrames, jobject listener) {
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (!h) return;
    if (h->preview_listener) { env->DeleteGlobalRef(h->preview_listener); h->preview_listener = nullptr; }
    h->preview_interval = 0;
    if (!listener || interval <= 0) return;
    jclass lc = env->GetObjectClass(listener);
    h->preview_method = env->GetMethodID(lc, "onPreview", "([BIIIII)V");
    if (!h->preview_method) { env->ExceptionClear(); return; }
    h->preview_listener = env->NewGlobalRef(listener);
    h->preview_interval = interval;
    h->preview_side = maxSide > 0 ? maxSide : 256;
    h->preview_frames = maxFrames > 0 ? maxFrames : 1;
}

// Sends the step's decoded frames to Kotlin as one RGB array, frame after frame: at most
// preview_frames of them, evenly spread, each averaged down by a whole factor to fit preview_side.
// Whatever goes wrong here only loses a preview, never the generation.
static void send_preview(JNIEnv* env, const Handle* h, const sd_generation_progress_t* p) {
    const auto& f = static_cast<const sd_sampling_progress_t*>(p->stage_data)->denoised;
    if (f.frame_count <= 0 || !f.frames || !f.frames[0] || sd_tensor_rank(f.frames[0]) < 3) return;
    const int c = (int) sd_tensor_dim(f.frames[0], 0), w = (int) sd_tensor_dim(f.frames[0], 1), hh = (int) sd_tensor_dim(f.frames[0], 2);
    if (c < 1 || w < 1 || hh < 1) return;
    const int longest = w > hh ? w : hh;
    const int k = (longest + h->preview_side - 1) / h->preview_side;
    const int ow = w / k, oh = hh / k;
    if (ow < 1 || oh < 1) return;
    const int n = f.frame_count < h->preview_frames ? f.frame_count : h->preview_frames;
    const size_t per = (size_t) ow * oh * 3;
    std::vector<uint8_t> out;
    try { out.resize(per * n); } catch (const std::bad_alloc&) { return; }
    for (int i = 0; i < n; ++i) {
        const int src_i = n == 1 ? f.frame_count / 2 : (int) ((int64_t) i * (f.frame_count - 1) / (n - 1));
        const sd_tensor_t* t = f.frames[src_i];
        if (!t || sd_tensor_rank(t) < 3 || sd_tensor_dim(t, 0) != c || sd_tensor_dim(t, 1) != w || sd_tensor_dim(t, 2) != hh) return;
        const auto* src = static_cast<const uint8_t*>(sd_tensor_data(t));
        if (!src) return;
        uint8_t* dst = out.data() + per * i;
        for (int y = 0; y < oh; ++y) for (int x = 0; x < ow; ++x) for (int ch = 0; ch < 3; ++ch) {
            const int sc = ch < c ? ch : 0;
            unsigned sum = 0;
            for (int dy = 0; dy < k; ++dy) for (int dx = 0; dx < k; ++dx)
                sum += src[((size_t) (y * k + dy) * w + x * k + dx) * c + sc];
            dst[((size_t) y * ow + x) * 3 + ch] = (uint8_t) ((sum + k * k / 2) / (k * k));
        }
    }
    jbyteArray arr = env->NewByteArray((jsize) out.size());
    if (!arr) { env->ExceptionClear(); return; }
    env->SetByteArrayRegion(arr, 0, (jsize) out.size(), reinterpret_cast<const jbyte*>(out.data()));
    env->CallVoidMethod(h->preview_listener, h->preview_method, arr, (jint) ow, (jint) oh, (jint) n,
                        (jint) p->completed, (jint) p->total);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(arr);
}
// ---- end of live preview ------------------------------------------------------------------------

struct ProgressSink {
    jobject listener;
    jmethodID method;
    const Handle* handle;  // for the live preview
};

static void progress_cb(const sd_generation_progress_t* p, void* data) {
    auto* sink = static_cast<ProgressSink*>(data);
    if (!sink || !p) return;
    JNIEnv* env = env_for_thread();
    if (!env) return;
    if (sink->handle && sink->handle->preview_listener && p->stage && p->stage_data && strcmp(p->stage, "sampling") == 0)
        send_preview(env, sink->handle, p);
    if (!sink->listener) return;
    float stepSec = 0.f;
    if (p->stage && strcmp(p->stage, "sampling") == 0 && p->stage_data)
        stepSec = static_cast<const sd_sampling_progress_t*>(p->stage_data)->step_seconds;
    jstring stage = jstr(env, p->stage);
    jstring detail = jstr(env, p->detail);
    env->CallVoidMethod(sink->listener, sink->method, stage, detail, (jlong) p->completed, (jlong) p->total, (jfloat) stepSec);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(stage);
    env->DeleteLocalRef(detail);
}

// Returns one RGB byte array per frame (width*height*3), or null with lastError() set.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_vidzy_app_engine_SdNative_generate(JNIEnv* env, jclass, jlong ptr, jstring jprompt, jstring jneg,
                                            jint width, jint height, jint frames, jint steps, jfloat cfg,
                                            jfloat flowShift, jlong seed, jstring jmethod, jstring jextras,
                                            jstring jlatent, jobject listener) {
    t_error.clear();
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (!h || !h->ctx) { t_error = "no context"; return nullptr; }
    std::string prompt = str(env, jprompt), neg = str(env, jneg), method = str(env, jmethod);
    std::string extras = str(env, jextras), latent_path = str(env, jlatent);

    ProgressSink sink{nullptr, nullptr, h};
    if (listener) {
        sink.listener = env->NewGlobalRef(listener);
        jclass lc = env->GetObjectClass(listener);
        sink.method = env->GetMethodID(lc, "onProgress", "(Ljava/lang/String;Ljava/lang/String;JJF)V");
    }
    const bool preview = h->preview_listener && h->preview_interval > 0;
    if (listener || preview) {
        sd_progress_options_t po{};
        po.preview.mode = preview ? "tae" : "none";
        po.preview.interval = preview ? h->preview_interval : 0;
        po.preview.denoised = preview;
        sd_ctx_set_progress_callback(h->ctx, progress_cb, &sink, &po);
    }
    sd_cancel_generation(h->ctx, SD_CANCEL_RESET);

    sd_vid_gen_opt_t* o = sd_vid_gen_opt_create();
    sd_status_t st = o ? SD_STATUS_OK : SD_STATUS_OUT_OF_MEMORY;
    auto chk = [&](sd_status_t s, const char* key) { if (st == SD_STATUS_OK && s != SD_STATUS_OK) { st = s; set_error(key, s); } };
    if (o) {
        chk(sd_opt_set_string(o, "prompt", prompt.c_str()), "prompt");
        chk(sd_opt_set_string(o, "negative_prompt", neg.c_str()), "negative_prompt");
        chk(sd_opt_set_int(o, "width", width), "width");
        chk(sd_opt_set_int(o, "height", height), "height");
        chk(sd_opt_set_int(o, "video_frames", frames), "video_frames");
        chk(sd_opt_set_int(o, "seed", seed), "seed");
        chk(sd_opt_set_int(o, "sample.steps", steps), "sample.steps");
        chk(sd_opt_set_float(o, "sample.guidance.txt_cfg", cfg), "sample.guidance.txt_cfg");
        chk(sd_opt_set_float(o, "sample.flow_shift", flowShift), "sample.flow_shift");
        chk(sd_opt_set_string(o, "sample.method", method.empty() ? "euler" : method.c_str()), "sample.method");
        if (st == SD_STATUS_OK) st = apply_extras(o, extras);
    } else t_error = "out of memory creating options";

    sd_result_t* result = nullptr;
    jobjectArray via_latent = nullptr;
    bool use_normal = true;
    std::string latent_note;
    if (st == SD_STATUS_OK && !latent_path.empty()) {
        bool fallback = false;
        via_latent = generate_with_latent(env, h, o, latent_path, &fallback);
        latent_note = t_error;
        use_normal = fallback;
        if (!fallback && !via_latent) st = SD_STATUS_GENERATION_FAILED;  // t_error says why (or "cancelled")
    }
    if (st == SD_STATUS_OK && use_normal) {
        sd_status_t s = sd_generate_video(h->ctx, o, &result);
        if (s != SD_STATUS_OK) { set_error(s == SD_STATUS_CANCELLED ? "cancelled" : "sd_generate_video", s); result = nullptr; }
    }
    sd_opt_free(o);
    if (listener || preview) sd_ctx_set_progress_callback(h->ctx, nullptr, nullptr, nullptr);
    if (listener) env->DeleteGlobalRef(sink.listener);
    if (via_latent) return via_latent;
    if (!result) return nullptr;

    size_t n = sd_result_get_image_count(result);
    jclass bytesCls = env->FindClass("[B");
    jobjectArray out = env->NewObjectArray((jsize) n, bytesCls, nullptr);
    for (size_t i = 0; out && i < n; ++i) {
        const sd_tensor_t* img = sd_result_get_image(result, i);
        if (!img || sd_tensor_rank(img) < 3) { t_error = "frame " + std::to_string(i) + " has no image"; out = nullptr; break; }
        int64_t c = sd_tensor_dim(img, 0), w = sd_tensor_dim(img, 1), hh = sd_tensor_dim(img, 2);
        jbyteArray arr = rgb_frame(env, static_cast<const uint8_t*>(sd_tensor_data(img)), c, w, hh);
        if (!arr) { out = nullptr; break; }  // OutOfMemoryError is pending in Java
        env->SetObjectArrayElement(out, (jsize) i, arr);
        env->DeleteLocalRef(arr);
    }
    sd_result_free(result);
    if (out && !latent_note.empty()) t_error = latent_note;  // why the latent was not saved
    return out;
}
