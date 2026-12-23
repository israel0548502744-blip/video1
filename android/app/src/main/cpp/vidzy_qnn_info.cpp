// Reads a QNN context binary's header: which QAIRT built it, for which chip, and its graphs, and
// the version of the QNN runtime in the app. Vidzy's own code; built into libvidzy_qnn.so when the
// QNN headers are there. Kotlin side: com.vidzy.app.engine.QnnVersion.
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <string>

#include "QNN/QnnInterface.h"
#include "QNN/System/QnnSystemContext.h"
#include "QNN/System/QnnSystemInterface.h"

namespace {

template <class Info>
void add(std::string& s, const Info& i) {
  s += std::string("build=") + (i.buildId ? i.buildId : "") + "\n";
  s += std::string("soc=") + (i.socVersion ? i.socVersion : "") + "\n";
  for (uint32_t g = 0; g < i.numGraphs; ++g) {
    const auto& gi = i.graphs[g];
    const char* n = gi.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1   ? gi.graphInfoV1.graphName
                    : gi.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2 ? gi.graphInfoV2.graphName
                    : gi.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3 ? gi.graphInfoV3.graphName
                                                                            : nullptr;
    s += std::string("graph=") + (n ? n : "?") + "\n";
  }
}

std::string read(JNIEnv* env, jstring j) {
  const char* c = env->GetStringUTFChars(j, nullptr);
  std::string s(c ? c : "");
  if (c) env->ReleaseStringUTFChars(j, c);
  return s;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_vidzy_app_engine_QnnVersion_describe(JNIEnv* env, jclass, jstring jSystem, jstring jBackend, jstring jBin) {
  std::string out;
  // The runtime's own version, from the HTP backend library.
  if (void* be = dlopen(read(env, jBackend).c_str(), RTLD_NOW | RTLD_LOCAL)) {
    auto get = (Qnn_ErrorHandle_t(*)(const QnnInterface_t***, uint32_t*))dlsym(be, "QnnInterface_getProviders");
    const QnnInterface_t** p = nullptr;
    uint32_t n = 0;
    const char* id = nullptr;
    if (get && get(&p, &n) == QNN_SUCCESS && n > 0 && p[0]->QNN_INTERFACE_VER_NAME.backendGetBuildId &&
        p[0]->QNN_INTERFACE_VER_NAME.backendGetBuildId(&id) == QNN_SUCCESS && id)
      out += std::string("runtime=") + id + "\n";
  }
  void* sys = dlopen(read(env, jSystem).c_str(), RTLD_NOW | RTLD_LOCAL);
  if (!sys) return nullptr;
  auto get = (Qnn_ErrorHandle_t(*)(const QnnSystemInterface_t***, uint32_t*))dlsym(sys, "QnnSystemInterface_getProviders");
  const QnnSystemInterface_t** p = nullptr;
  uint32_t n = 0;
  if (!get || get(&p, &n) != QNN_SUCCESS || n == 0) return nullptr;
  const auto& api = p[0]->QNN_SYSTEM_INTERFACE_VER_NAME;

  int fd = open(read(env, jBin).c_str(), O_RDONLY);
  if (fd < 0) return nullptr;
  struct stat st{};
  void* blob = fstat(fd, &st) == 0 && st.st_size > 0 ? mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0) : MAP_FAILED;
  close(fd);
  if (blob == MAP_FAILED) return nullptr;
  bool ok = false;
  QnnSystemContext_Handle_t ctx = nullptr;
  if (api.systemContextCreate(&ctx) == QNN_SUCCESS) {
    const QnnSystemContext_BinaryInfo_t* info = nullptr;
    Qnn_ContextBinarySize_t size = 0;
    if (api.systemContextGetBinaryInfo(ctx, blob, (uint64_t)st.st_size, &info, &size) == QNN_SUCCESS && info) {
      ok = true;
      if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1) add(out, info->contextBinaryInfoV1);
      else if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2) add(out, info->contextBinaryInfoV2);
      else if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3) add(out, info->contextBinaryInfoV3);
      else ok = false;
    }
    api.systemContextFree(ctx);
  }
  munmap(blob, (size_t)st.st_size);
  return ok ? env->NewStringUTF(out.c_str()) : nullptr;
}
