// JNI bridge to stable-diffusion.cpp (MIT): Wan video generation on the phone's CPU, and, as an
// experimental option, on the Adreno GPU through ggml's OpenCL backend.
// Kotlin side: com.vidzy.app.engine.SdNative.
#include <jni.h>
#include <android/log.h>
#include <atomic>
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

static void log_cb(enum sd_log_level_t level, const char* text, void*) {
    if (!text) return;
    int prio = level >= SD_LOG_ERROR ? ANDROID_LOG_ERROR : level == SD_LOG_WARN ? ANDROID_LOG_WARN
             : level == SD_LOG_INFO ? ANDROID_LOG_INFO : ANDROID_LOG_DEBUG;
    __android_log_write(prio, TAG, text);
    if (level < SD_LOG_INFO) return;  // the app log keeps info and above
    JNIEnv* env = env_for_thread();
    if (!env || !g_on_log) return;
    jstring s = env->NewStringUTF(text);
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

static std::string str(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

struct Handle {
    sd_ctx_t* ctx = nullptr;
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
    return env->NewStringUTF(t_error.c_str());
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
        chk(sd_opt_set_bool(o, "tae_preview_only", false), "tae_preview_only");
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
Java_com_vidzy_app_engine_SdNative_free(JNIEnv*, jclass, jlong ptr) {
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (!h) return;
    sd_ctx_free(h->ctx);
    delete h;
}

extern "C" JNIEXPORT void JNICALL
Java_com_vidzy_app_engine_SdNative_cancel(JNIEnv*, jclass, jlong ptr) {
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (h && h->ctx) sd_cancel_generation(h->ctx, SD_CANCEL_ALL);
}

struct ProgressSink {
    jobject listener;
    jmethodID method;
};

static void progress_cb(const sd_generation_progress_t* p, void* data) {
    auto* sink = static_cast<ProgressSink*>(data);
    if (!sink || !p) return;
    JNIEnv* env = env_for_thread();
    if (!env) return;
    float stepSec = 0.f;
    if (p->stage && strcmp(p->stage, "sampling") == 0 && p->stage_data)
        stepSec = static_cast<const sd_sampling_progress_t*>(p->stage_data)->step_seconds;
    jstring stage = env->NewStringUTF(p->stage ? p->stage : "");
    jstring detail = env->NewStringUTF(p->detail ? p->detail : "");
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
                                            jobject listener) {
    t_error.clear();
    auto* h = reinterpret_cast<Handle*>(ptr);
    if (!h || !h->ctx) { t_error = "no context"; return nullptr; }
    std::string prompt = str(env, jprompt), neg = str(env, jneg), method = str(env, jmethod);
    std::string extras = str(env, jextras);

    ProgressSink sink{nullptr, nullptr};
    if (listener) {
        sink.listener = env->NewGlobalRef(listener);
        jclass lc = env->GetObjectClass(listener);
        sink.method = env->GetMethodID(lc, "onProgress", "(Ljava/lang/String;Ljava/lang/String;JJF)V");
        sd_ctx_set_progress_callback(h->ctx, progress_cb, &sink, nullptr);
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
    if (st == SD_STATUS_OK) {
        sd_status_t s = sd_generate_video(h->ctx, o, &result);
        if (s != SD_STATUS_OK) { set_error(s == SD_STATUS_CANCELLED ? "cancelled" : "sd_generate_video", s); result = nullptr; }
    }
    sd_opt_free(o);
    if (listener) {
        sd_ctx_set_progress_callback(h->ctx, nullptr, nullptr, nullptr);
        env->DeleteGlobalRef(sink.listener);
    }
    if (!result) return nullptr;

    size_t n = sd_result_get_image_count(result);
    jclass bytesCls = env->FindClass("[B");
    jobjectArray out = env->NewObjectArray((jsize) n, bytesCls, nullptr);
    for (size_t i = 0; out && i < n; ++i) {
        const sd_tensor_t* img = sd_result_get_image(result, i);
        if (!img || sd_tensor_rank(img) < 3) { t_error = "frame " + std::to_string(i) + " has no image"; out = nullptr; break; }
        int64_t c = sd_tensor_dim(img, 0), w = sd_tensor_dim(img, 1), hh = sd_tensor_dim(img, 2);
        const auto* src = static_cast<const uint8_t*>(sd_tensor_data(img));
        jbyteArray arr = env->NewByteArray((jsize) (w * hh * 3));
        if (!arr) { out = nullptr; break; }  // OutOfMemoryError is pending in Java
        if (c == 3) env->SetByteArrayRegion(arr, 0, (jsize) (w * hh * 3), reinterpret_cast<const jbyte*>(src));
        else {
            jbyte* dst = env->GetByteArrayElements(arr, nullptr);
            for (int64_t p = 0; p < w * hh; ++p)
                for (int k = 0; k < 3; ++k) dst[p * 3 + k] = (jbyte) src[p * c + (k < c ? k : 0)];
            env->ReleaseByteArrayElements(arr, dst, 0);
        }
        env->SetObjectArrayElement(out, (jsize) i, arr);
        env->DeleteLocalRef(arr);
    }
    sd_result_free(result);
    return out;
}
