// Puts libshare.so in front of the OpenCL driver. It is a library of its own, because it has to find the driver before the other one
// takes its name.

#include <dlfcn.h>
#include <jni.h>

#include <cstdint>
#include <string>

namespace {
void (*setMode)(int);
void (*tune)(int, int);
void (*setCareful)(int64_t);
void (*beginModel)(const char *);
void (*saveModel)(const char *);
void (*report)(char *, size_t);

std::string begin() {
    void *driver = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!driver) return "no driver";
    // Once the other library is loaded it stays, so this has to be sure before.
    for (const char *name : {"clCreateCommandQueue", "clEnqueueNDRangeKernel", "clFinish", "clGetDeviceInfo"}) {
        if (!dlsym(driver, name)) return "unknown driver";
    }
    void *share = dlopen("libshare.so", RTLD_NOW | RTLD_LOCAL);
    if (!share) return dlerror();
    auto start = reinterpret_cast<bool (*)(void *)>(dlsym(share, "share_start"));
    if (!start || !start(driver)) return "it does not start";
    void *asked = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!asked || dlsym(asked, "clFinish") != dlsym(share, "clFinish")) return "the driver is found first";
    setMode = reinterpret_cast<void (*)(int)>(dlsym(share, "share_mode"));
    beginModel = reinterpret_cast<void (*)(const char *)>(dlsym(share, "share_begin"));
    saveModel = reinterpret_cast<void (*)(const char *)>(dlsym(share, "share_save"));
    setCareful = reinterpret_cast<void (*)(int64_t)>(dlsym(share, "share_careful"));
    tune = reinterpret_cast<void (*)(int, int)>(dlsym(share, "share_tune"));
    report = reinterpret_cast<void (*)(char *, size_t)>(dlsym(share, "share_report"));
    return "";
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL Java_com_localmind_engine_litert_GpuShare_begin(JNIEnv *env, jobject) {
    return env->NewStringUTF(begin().c_str());
}

extern "C" JNIEXPORT void JNICALL Java_com_localmind_engine_litert_GpuShare_setCareful(JNIEnv *, jobject, jlong millis) {
    if (setCareful) setCareful(millis);
}

extern "C" JNIEXPORT void JNICALL Java_com_localmind_engine_litert_GpuShare_setMode(JNIEnv *, jobject, jint mode) {
    if (setMode) setMode(mode);
}

extern "C" JNIEXPORT void JNICALL Java_com_localmind_engine_litert_GpuShare_beginModel(JNIEnv *env, jobject, jstring path) {
    const char *text = env->GetStringUTFChars(path, nullptr);
    if (!text) return;
    if (beginModel) beginModel(text);
    env->ReleaseStringUTFChars(path, text);
}

extern "C" JNIEXPORT void JNICALL Java_com_localmind_engine_litert_GpuShare_saveModel(JNIEnv *env, jobject, jstring path) {
    const char *text = env->GetStringUTFChars(path, nullptr);
    if (!text) return;
    if (saveModel) saveModel(text);
    env->ReleaseStringUTFChars(path, text);
}

extern "C" JNIEXPORT jstring JNICALL Java_com_localmind_engine_litert_GpuShare_report(JNIEnv *env, jobject) {
    char text[1536] = "";
    if (report) report(text, sizeof(text));
    return env->NewStringUTF(text);
}

extern "C" JNIEXPORT void JNICALL Java_com_localmind_engine_litert_GpuShare_setKnob(JNIEnv *, jobject, jint what, jint value) {
    if (tune) tune(what, value);
}
