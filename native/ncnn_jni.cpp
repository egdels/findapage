// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

// JNI bridge between de.schliweb.findapage.core.ocr.NcnnNet and NCNN.
//
// One handle is one loaded network. A network does not change after
// loading, so any number of threads may run it at once; each run gets its
// own extractor. Destroying a network while a run is in flight is the
// caller's bug; the Kotlin side excludes it with a lock.

#include <jni.h>

#include <string>
#include <vector>

#include "cpu.h"
#include "net.h"

#ifdef __ANDROID__
#include <android/asset_manager_jni.h>
#endif
#ifdef _WIN32
#include <stdio.h>
#endif

namespace {

const char* const kInputBlob = "in0";

struct ScopedUtf {
    JNIEnv* env;
    jstring string;
    const char* chars;
    ScopedUtf(JNIEnv* e, jstring s) : env(e), string(s), chars(s ? e->GetStringUTFChars(s, nullptr) : nullptr) {}
    ~ScopedUtf() {
        if (chars) env->ReleaseStringUTFChars(string, chars);
    }
};

ncnn::Net* newNet(jint threads) {
    ncnn::Net* net = new ncnn::Net();
    net->opt.num_threads = threads < 1 ? 1 : threads;
    net->opt.use_vulkan_compute = false;
    // Half precision where the CPU calculates with it (ARMv8.2): twice as
    // fast with 40 % less memory, and a word in a thousand reads
    // differently. Single precision from end to end on all others.
    const bool half = ncnn::cpu_support_arm_asimdhp() != 0;
    net->opt.use_fp16_packed = half;
    net->opt.use_fp16_storage = half;
    net->opt.use_fp16_arithmetic = half;
    net->opt.use_bf16_packed = false;
    net->opt.use_bf16_storage = false;
    net->opt.use_int8_packed = false;
    net->opt.use_int8_storage = false;
    net->opt.use_int8_arithmetic = false;
    net->opt.use_int8_inference = false;
    // Intermediate results are freed as soon as no later layer needs them.
    net->opt.lightmode = true;
    return net;
}

#ifdef _WIN32
// A path in UTF-8 means nothing to fopen there.
FILE* openFile(JNIEnv* env, jstring path) {
    if (!path) return nullptr;
    const jsize length = env->GetStringLength(path);
    std::vector<jchar> wide(length + 1, 0);
    env->GetStringRegion(path, 0, length, wide.data());
    return _wfopen(reinterpret_cast<const wchar_t*>(wide.data()), L"rb");
}

bool loadFiles(JNIEnv* env, ncnn::Net* net, jstring paramPath, jstring binPath) {
    FILE* param = openFile(env, paramPath);
    FILE* bin = openFile(env, binPath);
    const bool loaded = param && bin && net->load_param(param) == 0 && net->load_model(bin) == 0;
    if (param) fclose(param);
    if (bin) fclose(bin);
    return loaded;
}
#else
bool loadFiles(JNIEnv* env, ncnn::Net* net, jstring paramPath, jstring binPath) {
    ScopedUtf param(env, paramPath);
    ScopedUtf bin(env, binPath);
    return param.chars && bin.chars && net->load_param(param.chars) == 0 && net->load_model(bin.chars) == 0;
}
#endif

void throwIllegalState(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}

}  // namespace

extern "C" {

// 0 on the desktop: there are no assets, it loads files.
JNIEXPORT jlong JNICALL Java_de_schliweb_findapage_core_ocr_NcnnNet_nativeLoadAssets(
        JNIEnv* env, jclass, jobject assetManager, jstring paramPath, jstring binPath, jint threads) {
#ifdef __ANDROID__
    AAssetManager* manager = AAssetManager_fromJava(env, assetManager);
    ScopedUtf param(env, paramPath);
    ScopedUtf bin(env, binPath);
    if (!manager || !param.chars || !bin.chars) return 0;
    ncnn::Net* net = newNet(threads);
    if (net->load_param(manager, param.chars) != 0 || net->load_model(manager, bin.chars) != 0) {
        delete net;
        return 0;
    }
    return reinterpret_cast<jlong>(net);
#else
    (void)env;
    (void)assetManager;
    (void)paramPath;
    (void)binPath;
    (void)threads;
    return 0;
#endif
}

JNIEXPORT jlong JNICALL Java_de_schliweb_findapage_core_ocr_NcnnNet_nativeLoadFiles(
        JNIEnv* env, jclass, jstring paramPath, jstring binPath, jint threads) {
    ncnn::Net* net = newNet(threads);
    if (!loadFiles(env, net, paramPath, binPath)) {
        delete net;
        return 0;
    }
    return reinterpret_cast<jlong>(net);
}

JNIEXPORT void JNICALL Java_de_schliweb_findapage_core_ocr_NcnnNet_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<ncnn::Net*>(handle);
}

// Runs the network on one CHW float tensor. Returns one float[] per
// requested output, flattened channel by channel, row by row, and writes
// three ints per output into `dims`: channels, height, width (1 for the
// dimensions an output lacks).
JNIEXPORT jobjectArray JNICALL Java_de_schliweb_findapage_core_ocr_NcnnNet_nativeRun(
        JNIEnv* env, jclass, jlong handle, jfloatArray input, jint channels, jint height, jint width,
        jobjectArray outputNames, jintArray dims) {
    ncnn::Net* net = reinterpret_cast<ncnn::Net*>(handle);
    const jsize outputCount = env->GetArrayLength(outputNames);
    const size_t plane = static_cast<size_t>(height) * static_cast<size_t>(width);

    ncnn::Mat in(static_cast<int>(width), static_cast<int>(height), static_cast<int>(channels));
    if (in.empty()) {
        throwIllegalState(env, "out of memory for the network input");
        return nullptr;
    }
    for (int c = 0; c < channels; c++) {
        env->GetFloatArrayRegion(input, static_cast<jsize>(c * plane), static_cast<jsize>(plane), in.channel(c));
    }

    ncnn::Extractor extractor = net->create_extractor();
    if (extractor.input(kInputBlob, in) != 0) {
        throwIllegalState(env, "network has no input named in0");
        return nullptr;
    }

    jclass floatArrayClass = env->FindClass("[F");
    jobjectArray result = env->NewObjectArray(outputCount, floatArrayClass, nullptr);
    std::vector<jint> shape(static_cast<size_t>(outputCount) * 3);
    for (jsize i = 0; i < outputCount; i++) {
        jstring nameString = static_cast<jstring>(env->GetObjectArrayElement(outputNames, i));
        ncnn::Mat out;
        {
            ScopedUtf name(env, nameString);
            if (extractor.extract(name.chars, out) != 0 || out.empty()) {
                throwIllegalState(env, std::string("network produced no output named ") + name.chars);
                return nullptr;
            }
        }
        env->DeleteLocalRef(nameString);

        const int outChannels = out.dims >= 3 ? out.c : 1;
        const int outHeight = out.dims >= 3 ? out.h * out.d : (out.dims == 2 ? out.h : 1);
        const int outWidth = out.w;
        const jsize outPlane = static_cast<jsize>(outHeight) * outWidth;
        jfloatArray values = env->NewFloatArray(outChannels * outPlane);
        if (!values) return nullptr;
        if (out.dims >= 3) {
            for (int c = 0; c < outChannels; c++) {
                env->SetFloatArrayRegion(values, c * outPlane, outPlane, out.channel(c));
            }
        } else {
            env->SetFloatArrayRegion(values, 0, outPlane, static_cast<const float*>(out));
        }
        env->SetObjectArrayElement(result, i, values);
        env->DeleteLocalRef(values);
        shape[i * 3] = outChannels;
        shape[i * 3 + 1] = outHeight;
        shape[i * 3 + 2] = outWidth;
    }
    env->SetIntArrayRegion(dims, 0, outputCount * 3, shape.data());
    return result;
}

}  // extern "C"
