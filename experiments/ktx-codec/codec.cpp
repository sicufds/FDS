// FDS 贴图编解码：只处理已经由 Kotlin 核对过尺寸的像素块，格式编号一律用 VkFormat。
// 编码和 KTX2 读写全部走 Khronos libktx（内含 Arm astcenc、Basis Universal、Zstandard）。
#include <jni.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <system_error>
#include <thread>
#include <vector>
#include "ktx.h"
#include "zstd.h"
#include "vkformat_enum.h"
#include "encoder/basisu_gpu_texture.h"

typedef unsigned char u8;
typedef std::vector<u8> Bytes;
struct Fail { std::string why; };
[[noreturn]] static void fail(const std::string& s) { throw Fail{s}; }
static void ok(KTX_error_code e, const char* step) { if (e != KTX_SUCCESS) fail(std::string(step) + ": " + ktxErrorString(e)); }

extern "C" KTX_error_code _ktxUnpackETC(const u8*, unsigned, ktx_uint32_t, ktx_uint32_t, u8**, unsigned*, unsigned*, unsigned*, int, unsigned char);

struct Drop { void operator()(ktxTexture2* t) const { ktxTexture_Destroy(ktxTexture(t)); } };
typedef std::unique_ptr<ktxTexture2, Drop> Tex;

static Tex make(int vk, int w, int h, int levels) {
    ktxTextureCreateInfo ci{};
    ci.vkFormat = (ktx_uint32_t)vk; ci.baseWidth = w; ci.baseHeight = h; ci.baseDepth = 1; ci.numDimensions = 2;
    ci.numLevels = levels; ci.numLayers = 1; ci.numFaces = 1;
    ktxTexture2* t = nullptr;
    ok(ktxTexture2_Create(&ci, KTX_TEXTURE_CREATE_ALLOC_STORAGE, &t), "create");
    return Tex(t);
}
static void set(ktxTexture2* t, int level, const u8* p, size_t n) { ok(ktxTexture_SetImageFromMemory(ktxTexture(t), level, 0, 0, p, n), "set image"); }
static Bytes level(ktxTexture2* t, int l, int layer = 0, int face = 0) {
    ktx_size_t off = 0; ok(ktxTexture_GetImageOffset(ktxTexture(t), l, layer, face, &off), "offset");
    size_t n = ktxTexture_GetImageSize(ktxTexture(t), l);
    if (!t->pData || off + n > t->dataSize) fail("image out of range");
    return Bytes(t->pData + off, t->pData + off + n);
}

// VK_FORMAT_ASTC_4x4_UNORM_BLOCK = 157，每种块大小占两个编号（普通、sRGB）。libktx 的块编号是另一个顺序。
static bool astc(int vk) { return vk >= 157 && vk <= 184; }
static int astcBlock(int vk) {
    static const int order[] = { KTX_PACK_ASTC_BLOCK_DIMENSION_4x4, KTX_PACK_ASTC_BLOCK_DIMENSION_5x4, KTX_PACK_ASTC_BLOCK_DIMENSION_5x5, KTX_PACK_ASTC_BLOCK_DIMENSION_6x5,
        KTX_PACK_ASTC_BLOCK_DIMENSION_6x6, KTX_PACK_ASTC_BLOCK_DIMENSION_8x5, KTX_PACK_ASTC_BLOCK_DIMENSION_8x6, KTX_PACK_ASTC_BLOCK_DIMENSION_8x8, KTX_PACK_ASTC_BLOCK_DIMENSION_10x5,
        KTX_PACK_ASTC_BLOCK_DIMENSION_10x6, KTX_PACK_ASTC_BLOCK_DIMENSION_10x8, KTX_PACK_ASTC_BLOCK_DIMENSION_10x10, KTX_PACK_ASTC_BLOCK_DIMENSION_12x10, KTX_PACK_ASTC_BLOCK_DIMENSION_12x12 };
    return order[(vk - 157) / 2];
}

static Bytes etc(int vk, int w, int h, const u8* p) {
    unsigned gl; int ch, wide = 1;
    switch (vk) {
        case 147: case 148: gl = 0x9274; ch = 3; break;
        case 149: case 150: gl = 0x9276; ch = 4; break;
        case 151: case 152: gl = 0x9278; ch = 4; break;
        case 153: gl = 0x9270; ch = 1; wide = 2; break;
        case 155: gl = 0x9272; ch = 2; wide = 2; break;
        default: fail("unsupported ETC format");
    }
    u8* px = nullptr; unsigned f, i, t;
    ok(_ktxUnpackETC(p, gl, w, h, &px, &f, &i, &t, 7, 1), "etc decode");
    std::unique_ptr<u8, void (*)(void*)> hold(px, free);
    Bytes out((size_t)w * h * 4);
    for (size_t k = 0; k < (size_t)w * h; k++) {
        u8* o = &out[k * 4]; const u8* s = px + k * ch * wide;
        // 16 位的取高字节
        if (wide == 2) { o[0] = s[1]; o[1] = ch == 2 ? s[3] : 0; o[2] = 0; o[3] = 255; }
        else { o[0] = s[0]; o[1] = s[1]; o[2] = s[2]; o[3] = ch == 4 ? s[3] : 255; }
    }
    return out;
}

static Bytes bc(int vk, int w, int h, const u8* p) {
    basisu::texture_format f; int size = 16;
    switch (vk) {
        case 131: case 132: case 133: case 134: f = basisu::texture_format::cBC1; size = 8; break;
        case 137: case 138: f = basisu::texture_format::cBC3; break;
        case 139: f = basisu::texture_format::cBC4; size = 8; break;
        case 141: f = basisu::texture_format::cBC5; break;
        case 145: case 146: f = basisu::texture_format::cBC7; break;
        default: fail("unsupported BC format");
    }
    Bytes out((size_t)w * h * 4);
    basisu::color_rgba px[16];
    for (int y = 0; y < h; y += 4) for (int x = 0; x < w; x += 4, p += size) {
        if (!basisu::unpack_block(f, p, px)) fail("bad BC block");
        for (int j = 0; j < 4 && y + j < h; j++) for (int i = 0; i < 4 && x + i < w; i++) {
            const basisu::color_rgba& c = px[j * 4 + i]; u8* o = &out[((size_t)(y + j) * w + x + i) * 4];
            o[0] = c.r; o[1] = vk == 139 ? 0 : c.g; o[2] = vk == 139 || vk == 141 ? 0 : c.b;
            o[3] = vk == 131 || vk == 132 || vk == 139 || vk == 141 ? 255 : c.a;
        }
    }
    return out;
}

static Bytes decode(int vk, int w, int h, const u8* p, size_t n) {
    if (astc(vk)) {
        Tex t = make(vk, w, h, 1); set(t.get(), 0, p, n);
        ok(ktxTexture2_DecodeAstc(t.get()), "astc decode");
        return level(t.get(), 0);
    }
    return vk >= 147 && vk <= 156 ? etc(vk, w, h, p) : bc(vk, w, h, p);
}

static Bytes blocks(ktx_transcode_fmt_e to, int w, int h, const u8* rgba, int quality) {
    Tex t = make(VK_FORMAT_R8G8B8A8_UNORM, w, h, 1); set(t.get(), 0, rgba, (size_t)w * h * 4);
    ktxBasisParams q{}; q.structSize = sizeof q; q.uastc = KTX_TRUE; q.threadCount = 1;
    q.uastcFlags = quality <= 0 ? KTX_PACK_UASTC_LEVEL_FASTER : quality == 1 ? KTX_PACK_UASTC_LEVEL_DEFAULT : KTX_PACK_UASTC_LEVEL_SLOWER;
    ok(ktxTexture2_CompressBasisEx(t.get(), &q), "encode");
    ok(ktxTexture2_TranscodeBasis(t.get(), to, KTX_TF_HIGH_QUALITY), "transcode");
    return level(t.get(), 0);
}

static Bytes encode(int vk, int w, int h, const u8* rgba, int quality, int threads) {
    Tex t = make(VK_FORMAT_R8G8B8A8_UNORM, w, h, 1);
    if (astc(vk)) {
        set(t.get(), 0, rgba, (size_t)w * h * 4);
        ktxAstcParams q{}; q.structSize = sizeof q; q.threadCount = threads; q.blockDimension = astcBlock(vk); q.mode = KTX_PACK_ASTC_ENCODER_MODE_LDR;
        q.qualityLevel = quality <= 0 ? KTX_PACK_ASTC_QUALITY_LEVEL_FAST : quality == 1 ? KTX_PACK_ASTC_QUALITY_LEVEL_MEDIUM : KTX_PACK_ASTC_QUALITY_LEVEL_THOROUGH;
        ok(ktxTexture2_CompressAstcEx(t.get(), &q), "astc encode");
        return level(t.get(), 0);
    }
    ktx_transcode_fmt_e to; bool two = false;
    switch (vk) {
        case 147: case 148: to = KTX_TTF_ETC1_RGB; break;
        case 151: case 152: to = KTX_TTF_ETC2_RGBA; break;
        case 153: to = KTX_TTF_ETC2_EAC_R11; break;
        case 155: to = KTX_TTF_ETC2_EAC_RG11; two = true; break;
        case 131: case 132: case 133: case 134: to = KTX_TTF_BC1_RGB; break;
        case 137: case 138: to = KTX_TTF_BC3_RGBA; break;
        case 139: to = KTX_TTF_BC4_R; break;
        case 141: to = KTX_TTF_BC5_RG; two = true; break;
        case 145: case 146: to = KTX_TTF_BC7_RGBA; break;
        default: fail("no encoder for this format");
    }
    if (two) {   // 双通道格式：第二个通道从透明度里取
        Bytes s((size_t)w * h * 4);
        for (size_t i = 0; i < s.size(); i += 4) { s[i] = s[i + 1] = s[i + 2] = rgba[i]; s[i + 3] = rgba[i + 1]; }
        set(t.get(), 0, s.data(), s.size());
    } else set(t.get(), 0, rgba, (size_t)w * h * 4);
    static std::once_flag once;   // 第一次调用会初始化全局的表，不能几个线程同时进去
    std::call_once(once, [&] { u8 px[64] = {0}; blocks(to, 4, 4, px, 0); });
    // libktx 4.4.2 里 Basis 的线程池收工时可能漏掉通知，永远等下去（m_kill_flag 没有在锁里设置）。
    // 所以每次只让它用一个线程；块和块互不相关，由这里按横条分给几个线程。
    const u8* src = ktxTexture_GetData(ktxTexture(t.get())); int rows = (h + 3) / 4;
    int parts = std::max(1, std::min(threads, rows / 8)); std::vector<Bytes> done(parts); std::vector<std::string> bad(parts); std::vector<std::thread> pool;
    auto work = [&](int k) {
        int from = rows * k / parts * 4, end = std::min(h, rows * (k + 1) / parts * 4);
        try { done[k] = blocks(to, w, end - from, src + (size_t)from * w * 4, quality); } catch (const Fail& x) { bad[k] = x.why; } catch (const std::exception& x) { bad[k] = x.what(); }
    };
    for (int k = 1; k < parts; k++) try { pool.emplace_back(work, k); } catch (const std::system_error&) { work(k); }
    work(0); for (auto& x : pool) x.join();
    Bytes all; for (int k = 0; k < parts; k++) { if (!bad[k].empty()) fail(bad[k]); all.insert(all.end(), done[k].begin(), done[k].end()); }
    return all;
}

static Tex open(const u8* p, size_t n) {
    ktxTexture2* t = nullptr;
    ok(ktxTexture2_CreateFromMemory(p, n, KTX_TEXTURE_CREATE_LOAD_IMAGE_DATA_BIT, &t), "read ktx2");
    return Tex(t);
}

// ---- JNI ----
static Bytes in(JNIEnv* e, jbyteArray a) {
    if (!a) fail("no data");
    Bytes b((size_t)e->GetArrayLength(a)); e->GetByteArrayRegion(a, 0, (jsize)b.size(), (jbyte*)b.data()); return b;
}
static jbyteArray out(JNIEnv* e, const u8* p, size_t n) {
    if (n > 0x7ffffff0) fail("too large");
    jbyteArray a = e->NewByteArray((jsize)n); if (a) e->SetByteArrayRegion(a, 0, (jsize)n, (const jbyte*)p); return a;
}
static jbyteArray out(JNIEnv* e, const Bytes& b) { return out(e, b.data(), b.size()); }
template <class F> static jbyteArray run(JNIEnv* e, F f) {
    std::string why;
    try { return f(); } catch (const Fail& x) { why = x.why; } catch (const std::bad_alloc&) { why = "out of memory"; } catch (const std::exception& x) { why = x.what(); } catch (...) { why = "unknown"; }
    if (!e->ExceptionCheck()) e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), why.c_str());
    return nullptr;
}
#define JNI(name) extern "C" JNIEXPORT jbyteArray JNICALL Java_app_fds_tools_game_TextureCodec_##name

JNI(decode0)(JNIEnv* e, jobject, jint vk, jint w, jint h, jbyteArray a) { return run(e, [&] { Bytes b = in(e, a); return out(e, decode(vk, w, h, b.data(), b.size())); }); }
JNI(encode0)(JNIEnv* e, jobject, jint vk, jint w, jint h, jbyteArray a, jint quality, jint threads) {
    return run(e, [&] { Bytes b = in(e, a); if (b.size() != (size_t)w * h * 4) fail("bad pixel count"); return out(e, encode(vk, w, h, b.data(), quality, threads)); });
}
// 新建 KTX2：描述数据格式的那一段由 libktx 生成
JNI(ktx20)(JNIEnv* e, jobject, jint vk, jint w, jint h, jobjectArray levels) {
    return run(e, [&] {
        int n = e->GetArrayLength(levels); Tex t = make(vk, w, h, n);
        for (int i = 0; i < n; i++) { jbyteArray a = (jbyteArray)e->GetObjectArrayElement(levels, i); Bytes b = in(e, a); e->DeleteLocalRef(a); set(t.get(), i, b.data(), b.size()); }
        u8* p = nullptr; ktx_size_t size = 0; ok(ktxTexture_WriteToMemory(ktxTexture(t.get()), &p, &size), "write ktx2");
        std::unique_ptr<u8, void (*)(void*)> hold(p, free); return out(e, p, size);
    });
}
// 通用压缩（BasisLZ、UASTC）的 KTX2 → 像素
JNI(basis0)(JNIEnv* e, jobject, jbyteArray a, jint l, jint layer, jint face) {
    return run(e, [&] {
        Bytes b = in(e, a); Tex t = open(b.data(), b.size());
        if (!ktxTexture2_NeedsTranscoding(t.get())) fail("not a universal texture");
        if (l < 0 || l >= (int)t->numLevels || layer < 0 || layer >= (int)t->numLayers || face < 0 || face >= (int)t->numFaces) fail("no such image");
        ok(ktxTexture2_TranscodeBasis(t.get(), KTX_TTF_RGBA32, 0), "transcode"); return out(e, level(t.get(), l, layer, face));
    });
}
// 用 libktx 完整读一遍，读不通就抛出原因
JNI(check0)(JNIEnv* e, jobject, jbyteArray a) {
    return run(e, [&]() -> jbyteArray {
        Bytes b = in(e, a); ktxTexture* t = nullptr;
        ok(ktxTexture_CreateFromMemory(b.data(), b.size(), KTX_TEXTURE_CREATE_LOAD_IMAGE_DATA_BIT, &t), "check"); ktxTexture_Destroy(t); return nullptr;
    });
}
JNI(zstd0)(JNIEnv* e, jobject, jbyteArray a, jint max, jboolean pack) {
    return run(e, [&] {
        Bytes b = in(e, a);
        if (pack) { Bytes o(ZSTD_compressBound(b.size())); size_t n = ZSTD_compress(o.data(), o.size(), b.data(), b.size(), 12); if (ZSTD_isError(n)) fail(ZSTD_getErrorName(n)); return out(e, o.data(), n); }
        // 最多解出 max 字节：只想看开头时不用全部解开
        Bytes o((size_t)max); std::unique_ptr<ZSTD_DStream, size_t (*)(ZSTD_DStream*)> z(ZSTD_createDStream(), ZSTD_freeDStream);
        ZSTD_inBuffer i{b.data(), b.size(), 0}; ZSTD_outBuffer q{o.data(), o.size(), 0};
        while (q.pos < q.size && i.pos < i.size) { size_t r = ZSTD_decompressStream(z.get(), &q, &i); if (ZSTD_isError(r)) fail(ZSTD_getErrorName(r)); if (r == 0) break; }
        return out(e, o.data(), q.pos);
    });
}
