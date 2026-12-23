// T5-XXL text encoder for LTX-Video, on the CPU: stable-diffusion.cpp's own T5 (MIT) behind one
// JNI call. LTX-Video's transformer runs on the NPU (engine/LtxEngine.kt) and needs only the
// encoder's hidden states, which stable-diffusion.cpp's public API does not hand out; this file
// uses its internal T5Runner at the commit pinned in native/fetch_sdcpp.sh.
// Kotlin side: com.vidzy.app.engine.T5Native. Part of libvidzy_sd.so.
#include <jni.h>
#include <cmath>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "model/te/t5.hpp"

namespace {

constexpr const char* kPrefix = "text_encoders.t5xxl.transformer";
thread_local std::string t5_error;

struct BackendFree {
    void operator()(ggml_backend_t b) const { if (b) ggml_backend_free(b); }
};

// Hidden states of [text], rows x model_dim. With [pad], rows = max_len and the padding tokens are
// encoded too (their rows are meaningless to a model that masks them); without it, rows = the real
// tokens. Padding is masked in the self-attention either way, so real rows do not depend on [pad].
bool encode(const std::string& path, const std::string& text, int max_len, bool pad, int threads,
            std::vector<float>& out, int& rows, int& real, int& dim) {
    std::unique_ptr<ggml_backend, BackendFree> backend(sd_backend_cpu_init());
    if (!backend) { t5_error = "no CPU backend"; return false; }

    ModelLoader loader;
    if (!loader.init_from_file_and_convert_name(path, std::string(kPrefix) + ".")) {
        t5_error = "cannot read the T5 file";
        return false;
    }
    auto manager = std::make_shared<ModelManager>();
    manager->set_enable_mmap(true);
    manager->set_n_threads(threads);
    auto& storage = loader.get_tensor_storage_map();
    if (storage.find(std::string(kPrefix) + ".shared.weight") == storage.end()) {
        t5_error = "not a T5 encoder file (no shared.weight)";
        return false;
    }
    T5Runner t5(backend.get(), storage, kPrefix, false, manager);
    std::map<std::string, ggml_tensor*> params;
    t5.get_param_tensors(params, kPrefix);
    // The manager points at t5's tensors: they must be let go before t5 is destroyed (it goes first).
    struct Unregister {
        ModelManager& m;
        ~Unregister() { m.unregister_param_tensors(ModelComponent::Conditioner); }
    } unregister{*manager};
    if (!manager->set_loader(loader) ||
        !manager->register_param_tensors(ModelComponent::Conditioner, params, ModelManager::ResidencyMode::ParamBackend,
                                         backend.get(), backend.get()) ||
        !manager->validate_registered_tensors()) {
        t5_error = "the T5 file does not have all the encoder's weights";
        return false;
    }

    T5UniGramTokenizer tokenizer;
    std::vector<int> tokens;
    if (!tokenizer.encode(text, tokens)) { t5_error = "cannot tokenize the prompt"; return false; }
    // Cut to leave room for </s> (id 1), then add it if the tokenizer has not.
    while (!tokens.empty() && tokens.back() == 1) tokens.pop_back();
    if ((int) tokens.size() > max_len - 1) tokens.resize(max_len - 1);
    tokens.push_back(1);
    real = (int) tokens.size();
    rows = pad ? max_len : real;
    tokens.resize(rows, 0);
    std::vector<float> mask(rows, 0.f);
    for (int i = real; i < rows; ++i) mask[i] = -HUGE_VALF;

    sd::Tensor<int32_t> ids({(int64_t) rows}, tokens);
    sd::Tensor<float> h = t5.compute(threads, ids, sd::Tensor<float>::from_vector(mask), true);
    if (h.empty()) { t5_error = "T5 did not run (out of memory?)"; return false; }
    dim = (int) t5.config.model_dim;
    if ((int64_t) h.numel() != (int64_t) rows * dim) { t5_error = "unexpected T5 output size"; return false; }
    out.assign(h.data(), h.data() + (size_t) rows * dim);
    return true;
}

std::string str(JNIEnv* env, jstring s) {
    if (!s) return {};
    // Real UTF-8 for the tokenizer (GetStringUTFChars gives Java's modified UTF-8).
    jclass sc = env->FindClass("java/lang/String");
    jmethodID gb = env->GetMethodID(sc, "getBytes", "(Ljava/lang/String;)[B");
    jstring cs = env->NewStringUTF("UTF-8");
    auto bytes = (jbyteArray) env->CallObjectMethod(s, gb, cs);
    if (!bytes || env->ExceptionCheck()) { env->ExceptionClear(); return {}; }
    std::string out((size_t) env->GetArrayLength(bytes), 0);
    env->GetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<jbyte*>(&out[0]));
    return out;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_vidzy_app_engine_T5Native_lastError(JNIEnv* env, jclass) { return env->NewStringUTF(t5_error.c_str()); }

// info receives {rows, real tokens, model_dim}. Null with lastError() set when it fails.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_vidzy_app_engine_T5Native_encode(JNIEnv* env, jclass, jstring jpath, jstring jtext, jint maxLen, jboolean pad,
                                          jint threads, jintArray info) {
    t5_error.clear();
    std::vector<float> out;
    int v[3] = {0, 0, 0};
    try {
        if (maxLen < 2 || env->GetArrayLength(info) < 3) { t5_error = "bad arguments"; return nullptr; }
        if (!encode(str(env, jpath), str(env, jtext), maxLen, pad, threads > 0 ? threads : 4, out, v[0], v[1], v[2])) return nullptr;
    } catch (const std::exception& e) {  // must not cross into Java
        t5_error = std::string("T5: ") + e.what();
        return nullptr;
    }
    jint ji[3] = {v[0], v[1], v[2]};
    env->SetIntArrayRegion(info, 0, 3, ji);
    jfloatArray res = env->NewFloatArray((jsize) out.size());
    if (!res) return nullptr;  // OutOfMemoryError is pending in Java
    env->SetFloatArrayRegion(res, 0, (jsize) out.size(), out.data());
    return res;
}
