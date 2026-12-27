// 给 Kotlin 用的几个入口，见 TinyTrain.kt。
#include <jni.h>
#include <new>
#include "tiny_train.h"

using tiny::Box; using tiny::Trainer;
static Trainer* of(jlong p) { return reinterpret_cast<Trainer*>(p); }

extern "C" {
JNIEXPORT jlong JNICALL Java_app_fds_plugin_onnx_TinyTrain_open(JNIEnv*, jclass, jint w, jint h, jint k, jint seed) {
    if (w < 64 || h < 64 || w > 1024 || h > 1024 || w % 64 || h % 32 || k < 1 || k > 80) return 0;
    try { return reinterpret_cast<jlong>(new Trainer(w, h, k, uint32_t(seed))); } catch (const std::bad_alloc&) { return 0; }
}
// images 是直接内存，counts 每张几个框，boxes 每个框五个数：类、中心横、中心竖、宽、高。出错返回 -1
JNIEXPORT jfloat JNICALL Java_app_fds_plugin_onnx_TinyTrain_step(JNIEnv* e, jclass, jlong p, jobject images, jintArray counts, jfloatArray boxes, jfloat rate, jint threads, jint bytes) {
    const auto* d = static_cast<const uint8_t*>(e->GetDirectBufferAddress(images)); const jsize n = e->GetArrayLength(counts), m = e->GetArrayLength(boxes); if (!p || !d || e->GetDirectBufferCapacity(images) < jlong(bytes) * n) return -1;
    std::vector<jint> c(n); std::vector<jfloat> b(m); e->GetIntArrayRegion(counts, 0, n, c.data()); e->GetFloatArrayRegion(boxes, 0, m, b.data());
    std::vector<std::vector<Box>> all(n); size_t at = 0;
    for (jsize i = 0; i < n; i++) for (jint j = 0; j < c[i]; j++, at += 5) { if (at + 5 > b.size()) return -1; all[i].push_back({int(b[at]), b[at + 1], b[at + 2], b[at + 3], b[at + 4]}); }
    try { return of(p)->step(d, all, rate, threads); } catch (const std::bad_alloc&) { return -1; }
}
JNIEXPORT jbyteArray JNICALL Java_app_fds_plugin_onnx_TinyTrain_onnx(JNIEnv* e, jclass, jlong p) {
    const auto v = of(p)->onnx(); jbyteArray r = e->NewByteArray(jsize(v.size())); if (r) e->SetByteArrayRegion(r, 0, jsize(v.size()), reinterpret_cast<const jbyte*>(v.data())); return r;
}
JNIEXPORT void JNICALL Java_app_fds_plugin_onnx_TinyTrain_close(JNIEnv*, jclass, jlong p) { delete of(p); }
}
