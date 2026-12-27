#include "tiny_train.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <random>
#include <string>
#include <thread>

namespace tiny {
namespace {
constexpr int P = 8;       // 每一层四周留的空边，等于最大的间隔，算的时候不用管边界
constexpr int CELL = 8;    // 输出的一格是输入的几个像素
constexpr float MEAN = 0.45f;

struct Conv { int in, out, stride, gap; bool add; };
const Conv BODY[] = {{3, 16, 2, 1, false}, {16, 32, 2, 1, false}, {32, 32, 1, 1, false}, {32, 48, 2, 1, false},
                     {48, 48, 1, 1, true}, {48, 48, 1, 2, true}, {48, 48, 1, 4, true}, {48, 48, 1, 8, true}};
constexpr int LAYERS = sizeof(BODY) / sizeof(BODY[0]);
constexpr int WIDE = 48;

// 一叠平面，四周有空边
struct Planes {
    int c = 0, h = 0, w = 0, step = 0; size_t one = 0; std::vector<float> d;
    void shape(int cc, int hh, int ww) { c = cc; h = hh; w = ww; step = (ww + 2 * P + 15) & ~15; one = size_t(step) * (hh + 2 * P); d.assign(one * cc, 0.f); }
    float* row(int i, int y) { return d.data() + one * i + size_t(step) * (y + P) + P; }
    const float* row(int i, int y) const { return d.data() + one * i + size_t(step) * (y + P) + P; }
    void zero() { std::fill(d.begin(), d.end(), 0.f); }
};

// 一次算 8 个数。每一层的宽都是 8 的倍数，不用管零头
typedef float V __attribute__((vector_size(32)));
inline V get(const float* p) { V v; std::memcpy(&v, p, sizeof v); return v; }
inline void put(float* p, V v) { std::memcpy(p, &v, sizeof v); }
inline float sum8(V v) { return v[0] + v[1] + v[2] + v[3] + v[4] + v[5] + v[6] + v[7]; }

// 九个点一起乘加。p：上中下三行里左中右各从哪里开始读。w 每 9 个是一组，一次做两组，少读少写
inline void nine(float* __restrict o, const float* const p[9], const float* w, int n) {
    for (int x = 0; x < n; x += 8) { V a = get(o + x); for (int i = 0; i < 9; i++) a += get(p[i] + x) * w[i]; put(o + x, a); }
}
inline void nine2(float* __restrict o, const float* const p[9], const float* const q[9], const float* w, const float* z, int n) {
    for (int x = 0; x < n; x += 8) { V a = get(o + x); for (int i = 0; i < 9; i++) a += get(p[i] + x) * w[i]; for (int i = 0; i < 9; i++) a += get(q[i] + x) * z[i]; put(o + x, a); }
}
// 反过来：一行误差和九个位置的输入各乘一遍，加到 e
inline void grow(V e[9], const float* r, const float* const p[9], int n) {
    V a0 = e[0], a1 = e[1], a2 = e[2], a3 = e[3], a4 = e[4], a5 = e[5], a6 = e[6], a7 = e[7], a8 = e[8];
    for (int x = 0; x < n; x += 8) { const V v = get(r + x); a0 += v * get(p[0] + x); a1 += v * get(p[1] + x); a2 += v * get(p[2] + x); a3 += v * get(p[3] + x); a4 += v * get(p[4] + x); a5 += v * get(p[5] + x); a6 += v * get(p[6] + x); a7 += v * get(p[7] + x); a8 += v * get(p[8] + x); }
    e[0] = a0; e[1] = a1; e[2] = a2; e[3] = a3; e[4] = a4; e[5] = a5; e[6] = a6; e[7] = a7; e[8] = a8;
}
inline float dot(const float* a, const float* b, int n) { float s = 0; for (int i = 0; i < n; i++) s += a[i] * b[i]; return s; }
inline void axpy(float* __restrict o, const float* a, float k, int n) { for (int i = 0; i < n; i++) o[i] += k * a[i]; }

// 双数列、单数列分开放，每行一半宽
void part(const Planes& in, Planes& even, Planes& odd) {
    for (int i = 0; i < in.c; i++) for (int y = -1; y <= in.h; y++) { const float* s = in.row(i, y); float *e = even.row(i, y), *u = odd.row(i, y);
        for (int x = 0; x < in.w / 2; x++) { e[x] = s[2 * x]; u[x] = s[2 * x + 1]; } }
}

// 第 i 个输入平面里，算第 y 行要读的九个位置
inline void look9(const float* p[9], const Conv& b, const Planes& in, const Planes& even, const Planes& odd, int i, int y) {
    for (int j = 0; j < 3; j++) if (b.stride == 1) { const float* f = in.row(i, y + (j - 1) * b.gap); p[j * 3] = f - b.gap; p[j * 3 + 1] = f; p[j * 3 + 2] = f + b.gap; }
        else { const float *e = even.row(i, 2 * y + j - 1), *u = odd.row(i, 2 * y + j - 1); p[j * 3] = u - 1; p[j * 3 + 1] = e; p[j * 3 + 2] = u; }
}

struct Work {  // 一条线程自己的
    Planes in, act[LAYERS], grad[LAYERS], even[LAYERS], odd[LAYERS], head, dhead; std::vector<float> g; double loss = 0;
};
inline float sigmoid(float v) { return 1.f / (1.f + std::exp(-v)); }
inline float softplus(float v) { return v > 20 ? v : std::log1p(std::exp(v)); }

struct Goal { std::vector<int> kind; std::vector<float> side; int count = 0; };  // kind：-1 是背景。side：到左、上、右、下，按格
}

struct Trainer::Impl {
    int w, h, k, gw, gh; size_t at[LAYERS + 1], total = 0; std::vector<float> v, m, s, ema, g; std::vector<Work> work; long steps = 0;

    void shape(Work& q) const { int c = 3, hh = h, ww = w; q.in.shape(3, h, w);
        for (int l = 0; l < LAYERS; l++) { const Conv& b = BODY[l]; if (b.stride == 2) { q.even[l].shape(c, hh, ww / 2); q.odd[l].shape(c, hh, ww / 2); hh /= 2; ww /= 2; } c = b.out; q.act[l].shape(c, hh, ww); q.grad[l].shape(c, hh, ww); }
        q.head.shape(k + 4, gh, gw); q.dhead.shape(k + 4, gh, gw); q.g.assign(total, 0.f); }

    void forward(Work& q, const uint8_t* image, const std::vector<float>& t) const {
        for (int y = 0; y < h; y++) { const uint8_t* s = image + size_t(y) * w * 3; for (int i = 0; i < 3; i++) { float* d = q.in.row(i, y); for (int x = 0; x < w; x++) d[x] = s[x * 3 + i] * (1.f / 255) - MEAN; } }
        for (int l = 0; l < LAYERS; l++) { const Conv& b = BODY[l]; const Planes& in = l ? q.act[l - 1] : q.in; Planes& out = q.act[l]; const float* wt = t.data() + at[l]; const float* bias = wt + size_t(b.in) * b.out * 9;
            if (b.stride == 2) part(in, q.even[l], q.odd[l]);
            for (int o = 0; o < b.out; o++) for (int y = 0; y < out.h; y++) { float* r = out.row(o, y); std::fill(r, r + out.w, bias[o]);
                const float* n = wt + size_t(o) * b.in * 9; const float *c1[9], *c2[9]; int i = 0;
                for (; i + 1 < b.in; i += 2) { look9(c1, b, in, q.even[l], q.odd[l], i, y); look9(c2, b, in, q.even[l], q.odd[l], i + 1, y); nine2(r, c1, c2, n + i * 9, n + i * 9 + 9, out.w); }
                if (i < b.in) { look9(c1, b, in, q.even[l], q.odd[l], i, y); nine(r, c1, n + i * 9, out.w); }
                for (int x = 0; x < out.w; x++) r[x] = r[x] > 0 ? r[x] : 0.f;
                if (b.add) { const float* f = in.row(o, y); for (int x = 0; x < out.w; x++) r[x] += f[x]; } } }
        const float* wt = t.data() + at[LAYERS]; const float* bias = wt + size_t(WIDE) * (k + 4); const Planes& in = q.act[LAYERS - 1];
        for (int o = 0; o < k + 4; o++) for (int y = 0; y < gh; y++) { float* r = q.head.row(o, y); std::fill(r, r + gw, bias[o]); for (int i = 0; i < WIDE; i++) axpy(r, in.row(i, y), wt[size_t(o) * WIDE + i], gw); }
    }

    // q.dhead 已经填好
    void backward(Work& q, const std::vector<float>& t) const {
        float* gw_ = q.g.data() + at[LAYERS]; float* gb = gw_ + size_t(WIDE) * (k + 4); const float* wt = t.data() + at[LAYERS]; Planes& top = q.grad[LAYERS - 1]; top.zero();
        for (int o = 0; o < k + 4; o++) for (int y = 0; y < gh; y++) { const float* r = q.dhead.row(o, y); for (int x = 0; x < gw; x++) gb[o] += r[x];
            for (int i = 0; i < WIDE; i++) { gw_[size_t(o) * WIDE + i] += dot(r, q.act[LAYERS - 1].row(i, y), gw); axpy(top.row(i, y), r, wt[size_t(o) * WIDE + i], gw); } }
        for (int l = LAYERS - 1; l >= 0; l--) { const Conv& b = BODY[l]; const Planes& in = l ? q.act[l - 1] : q.in; Planes& out = q.act[l]; Planes& d = q.grad[l]; Planes* low = l ? &q.grad[l - 1] : nullptr; if (low) low->zero();
            // 先过一遍 relu：没亮的地方不传。有直通的，亮不亮要减掉直通的那份再看
            if (b.add) for (int o = 0; o < b.out; o++) for (int y = 0; y < out.h; y++) { float* r = d.row(o, y); std::memcpy(low->row(o, y), r, sizeof(float) * out.w); const float *a = out.row(o, y), *f = in.row(o, y); for (int x = 0; x < out.w; x++) if (!(a[x] > f[x])) r[x] = 0; }
            else for (int o = 0; o < b.out; o++) for (int y = 0; y < out.h; y++) { float* r = d.row(o, y); const float* a = out.row(o, y); for (int x = 0; x < out.w; x++) if (!(a[x] > 0)) r[x] = 0; }
            const float* n = t.data() + at[l]; float* gn = q.g.data() + at[l]; float* bias = gn + size_t(b.in) * b.out * 9;
            for (int o = 0; o < b.out; o++) { for (int y = 0; y < out.h; y++) { const float* r = d.row(o, y); float a = 0; for (int x = 0; x < out.w; x++) a += r[x]; bias[o] += a; }
                for (int i = 0; i < b.in; i++) { V e[9] = {}; const float* c[9]; for (int y = 0; y < out.h; y++) { look9(c, b, in, q.even[l], q.odd[l], i, y); grow(e, d.row(o, y), c, out.w); } float* to = gn + (size_t(o) * b.in + i) * 9; for (int j = 0; j < 9; j++) to[j] += sum8(e[j]); } }
            if (!low) continue;
            if (b.stride == 1) { for (int i = 0; i < b.in; i++) for (int y = 0; y < in.h; y++) { float* r = low->row(i, y);
                const float *c1[9], *c2[9]; const float* f = n + size_t(i) * 9; const size_t hop = size_t(b.in) * 9; float z1[9], z2[9];
                for (int o = 0; o < b.out; o += 2) { const float *f1 = f + hop * o, *f2 = f1 + hop; for (int j = 0; j < 9; j++) { z1[j] = f1[8 - j]; z2[j] = f2[8 - j]; } look9(c1, b, d, d, d, o, y); look9(c2, b, d, d, d, o + 1, y); nine2(r, c1, c2, z1, z2, in.w); } } }
            else { const int half = in.w / 2; std::vector<float> e(half), u(half);
                for (int i = 0; i < b.in; i++) for (int y = 0; y < in.h; y++) { std::fill(e.begin(), e.end(), 0.f); std::fill(u.begin(), u.end(), 0.f);
                    // 双数行只碰到中间那排，单数行碰到上一格的下排和下一格的上排
                    for (int o = 0; o < b.out; o++) { const float* f = n + (size_t(o) * b.in + i) * 9; auto put = [&](const float* r, const float* z) { const float z0 = z[0], z1 = z[1], z2 = z[2]; float *ee = e.data(), *uu = u.data(); for (int x = 0; x < half; x++) { ee[x] += z1 * r[x]; uu[x] += z2 * r[x] + z0 * r[x + 1]; } };
                        if (y % 2 == 0) put(d.row(o, y / 2), f + 3); else { put(d.row(o, y / 2), f + 6); put(d.row(o, y / 2 + 1), f); } }
                    float* r = low->row(i, y); for (int x = 0; x < half; x++) { r[2 * x] = e[x]; r[2 * x + 1] = u[x]; } } }
        }
    }

    Goal goal(const std::vector<Box>& boxes) const {
        Goal r; r.kind.assign(size_t(gw) * gh, -1); r.side.assign(size_t(gw) * gh * 4, 0.f); std::vector<Box> l = boxes;
        // 大的先放，小的盖在上面
        std::stable_sort(l.begin(), l.end(), [](const Box& a, const Box& b) { return a.w * a.h > b.w * b.h; });
        for (const Box& b : l) { if (b.kind < 0 || b.kind >= k || !(b.w > 0) || !(b.h > 0)) continue; const float rx = std::max(CELL / 2 + .01f, b.w * .2f), ry = std::max(CELL / 2 + .01f, b.h * .2f);
            for (int y = 0; y < gh; y++) { const float cy = (y + .5f) * CELL; if (std::fabs(cy - b.y) > ry) continue;
                for (int x = 0; x < gw; x++) { const float cx = (x + .5f) * CELL; if (std::fabs(cx - b.x) > rx) continue; const size_t i = size_t(y) * gw + x; r.kind[i] = b.kind; float* s = &r.side[i * 4];
                    s[0] = (cx - b.x + b.w / 2) / CELL; s[1] = (cy - b.y + b.h / 2) / CELL; s[2] = (b.x + b.w / 2 - cx) / CELL; s[3] = (b.y + b.h / 2 - cy) / CELL; } } }
        for (int v : r.kind) r.count += v >= 0;
        return r;
    }

    // 误差，和它对输出的导数。scale：这一批里一共有几格是目标
    void blame(Work& q, const Goal& a, float scale) const {
        double sum = 0;
        for (int c = 0; c < k; c++) for (int y = 0; y < gh; y++) { const float* r = q.head.row(c, y); float* d = q.dhead.row(c, y);
            for (int x = 0; x < gw; x++) { const float v = r[x], s = sigmoid(v), z = 1 - s;
                if (a.kind[size_t(y) * gw + x] == c) { const float ln = -softplus(-v); sum += -3 * z * z * ln * scale; d[x] = 3 * (2 * s * z * z * ln - z * z * z) * scale; }
                else { const float ln = -softplus(v); sum += -s * s * ln * scale; d[x] = (-2 * s * s * z * ln + s * s * s) * scale; } } }
        for (int y = 0; y < gh; y++) for (int x = 0; x < gw; x++) { const size_t i = size_t(y) * gw + x; float* d[4]; for (int j = 0; j < 4; j++) d[j] = &q.dhead.row(k + j, y)[x];
            if (a.kind[i] < 0) { for (auto e : d) *e = 0; continue; }
            float o[4], v[4]; const float* t = &a.side[i * 4]; for (int j = 0; j < 4; j++) { o[j] = q.head.row(k + j, y)[x]; v[j] = softplus(o[j]); }
            const float iw = std::max(0.f, std::min(v[0], t[0]) + std::min(v[2], t[2])), ih = std::max(0.f, std::min(v[1], t[1]) + std::min(v[3], t[3])), in = iw * ih, vw = v[0] + v[2], vh = v[1] + v[3], un = std::max(1e-6f, vw * vh + (t[0] + t[2]) * (t[1] + t[3]) - in);
            float l = 1 - in / un;
            for (int j = 0; j < 4; j++) { const bool flat = j % 2 == 0; const float di = v[j] < t[j] ? ((flat ? iw : ih) > 0 ? (flat ? ih : iw) : 0.f) : 0.f, du = (flat ? vh : vw) - di; float g1 = -(di * un - in * du) / (un * un);
                const float e = v[j] - t[j]; const bool near = std::fabs(e) < 1; l += .05f * (near ? .5f * e * e : std::fabs(e) - .5f); g1 += .05f * (near ? e : (e > 0 ? 1.f : -1.f)); *d[j] = 2 * g1 * sigmoid(o[j]) * scale; }
            sum += 2 * l * scale; }
        q.loss += sum;
    }

    // 平滑过的权重：刚开始跟得紧，后面越来越稳
    float keep() const { return std::min(.995f, (1.f + steps) / (10.f + steps)); }
};

Trainer::Trainer(int width, int height, int classes, uint32_t seed) : p(new Impl) {
    p->w = width; p->h = height; p->k = classes; p->gw = width / CELL; p->gh = height / CELL; size_t n = 0;
    for (int l = 0; l < LAYERS; l++) { p->at[l] = n; n += size_t(BODY[l].in) * BODY[l].out * 9 + BODY[l].out; } p->at[LAYERS] = n; n += size_t(WIDE + 1) * (classes + 4); p->total = n;
    p->v.assign(n, 0.f); p->m = p->s = p->g = p->v; std::mt19937 r(seed); std::normal_distribution<float> z(0.f, 1.f);
    for (int l = 0; l < LAYERS; l++) { const size_t c = size_t(BODY[l].in) * BODY[l].out * 9; const float a = std::sqrt(2.f / (BODY[l].in * 9)); for (size_t i = 0; i < c; i++) p->v[p->at[l] + i] = z(r) * a; }
    for (size_t i = 0; i < size_t(WIDE) * (classes + 4); i++) p->v[p->at[LAYERS] + i] = z(r) * .01f;
    for (int c = 0; c < classes; c++) p->v[p->at[LAYERS] + size_t(WIDE) * (classes + 4) + c] = -4.f;
    p->ema = p->v;
}
Trainer::~Trainer() { delete p; }
int Trainer::cells() const { return p->gw * p->gh; }
int Trainer::classes() const { return p->k; }
size_t Trainer::size() const { return p->total; }
float* Trainer::weights() { return p->v.data(); }
const float* Trainer::gradient() const { return p->g.data(); }

float Trainer::step(const uint8_t* images, const std::vector<std::vector<Box>>& boxes, float rate, int threads) {
    const int n = int(boxes.size()); if (!n) return 0; threads = std::max(1, std::min({threads, n, 8})); std::vector<Goal> goals(n); int all = 0; for (int i = 0; i < n; i++) { goals[i] = p->goal(boxes[i]); all += goals[i].count; }
    const float scale = 1.f / std::max(1, all); if (int(p->work.size()) < threads) { const size_t old = p->work.size(); p->work.resize(threads); for (size_t i = old; i < p->work.size(); i++) p->shape(p->work[i]); }
    std::atomic<int> next{0}; auto run = [&](int t) { Work& q = p->work[t]; std::fill(q.g.begin(), q.g.end(), 0.f); q.loss = 0; for (int i; (i = next++) < n;) { p->forward(q, images + size_t(i) * p->w * p->h * 3, p->v); p->blame(q, goals[i], scale); p->backward(q, p->v); } };
    std::vector<std::thread> crew; for (int t = 1; t < threads; t++) crew.emplace_back(run, t); run(0); for (auto& t : crew) t.join();
    std::fill(p->g.begin(), p->g.end(), 0.f); double loss = 0, norm = 0; for (int t = 0; t < threads; t++) { loss += p->work[t].loss; axpy(p->g.data(), p->work[t].g.data(), 1.f, int(p->total)); }
    for (float x : p->g) norm += double(x) * x;
    norm = std::sqrt(norm); if (!std::isfinite(norm) || !std::isfinite(loss)) return NAN;
    // AdamW：先把太猛的一步收小，再按每个权重自己的脾气走
    const float clip = norm > 10 ? float(10 / norm) : 1.f; p->steps++; const float a = 1 - std::pow(.9f, float(p->steps)), b = 1 - std::pow(.999f, float(p->steps)), keep = p->keep();
    for (size_t i = 0; i < p->total; i++) { const float x = p->g[i] * clip; p->m[i] = .9f * p->m[i] + .1f * x; p->s[i] = .999f * p->s[i] + .001f * x * x; p->v[i] -= rate * (1e-3f * p->v[i] + p->m[i] / a / (std::sqrt(p->s[i] / b) + 1e-8f)); p->ema[i] = keep * p->ema[i] + (1 - keep) * p->v[i]; }
    return float(loss);
}

void Trainer::look(const uint8_t* image, float* out) {
    if (p->work.empty()) { p->work.resize(1); p->shape(p->work[0]); } Work& q = p->work[0]; p->forward(q, image, p->ema); const int n = cells(), k = p->k;
    for (int y = 0; y < p->gh; y++) for (int x = 0; x < p->gw; x++) { const int i = y * p->gw + x; float v[4]; for (int j = 0; j < 4; j++) v[j] = softplus(q.head.row(k + j, y)[x]) * CELL;
        out[i] = (x + .5f) * CELL + (v[2] - v[0]) / 2; out[n + i] = (y + .5f) * CELL + (v[3] - v[1]) / 2; out[2 * n + i] = v[0] + v[2]; out[3 * n + i] = v[1] + v[3]; for (int c = 0; c < k; c++) out[(4 + c) * n + i] = sigmoid(q.head.row(c, y)[x]); }
}

// ---- 写成 .onnx。只用到很少几种写法，直接拼 ----
namespace {
struct Wire { std::vector<uint8_t> b;
    void var(uint64_t v) { while (v > 127) { b.push_back(uint8_t(v) | 128); v >>= 7; } b.push_back(uint8_t(v)); }
    void num(int f, int64_t v) { var(uint64_t(f) << 3); var(uint64_t(v)); }
    void raw(int f, const void* d, size_t n) { var(uint64_t(f) << 3 | 2); var(n); const auto* c = static_cast<const uint8_t*>(d); b.insert(b.end(), c, c + n); }
    void str(int f, const std::string& s) { raw(f, s.data(), s.size()); }
    void sub(int f, const Wire& w) { raw(f, w.b.data(), w.b.size()); } };
struct Graph { Wire g;
    void node(const std::string& op, const std::vector<std::string>& in, const std::string& out, const std::vector<std::pair<std::string, std::vector<int64_t>>>& ints = {}, int64_t axis = -1) {
        Wire n; for (auto& i : in) n.str(1, i); n.str(2, out); n.str(3, out); n.str(4, op);
        for (auto& [k, v] : ints) { Wire a; a.str(1, k); for (auto x : v) a.num(8, x); a.num(20, 7); n.sub(5, a); }
        if (axis >= 0) { Wire a; a.str(1, "axis"); a.num(3, axis); a.num(20, 2); n.sub(5, a); }
        g.sub(1, n); }
    void tensor(const std::string& name, const std::vector<int64_t>& dims, int type, const void* d, size_t bytes) { Wire t; for (auto x : dims) t.num(1, x); t.num(2, type); t.str(8, name); t.raw(9, d, bytes); g.sub(5, t); }
    void floats(const std::string& name, const std::vector<int64_t>& dims, const std::vector<float>& v) { tensor(name, dims, 1, v.data(), v.size() * 4); }
    void value(int f, const std::string& name, const std::vector<int64_t>& dims) { Wire s; for (auto x : dims) { Wire d; d.num(1, x); s.sub(1, d); } Wire t; t.num(1, 1); t.sub(2, s); Wire y; y.sub(1, t); Wire v; v.str(1, name); v.sub(2, y); g.sub(f, v); } };
}
std::vector<uint8_t> Trainer::onnx() const {
    Graph g; const auto& e = p->ema; const int64_t k = p->k, n = cells(); auto cut = [&](size_t from, size_t count) { return std::vector<float>(e.begin() + from, e.begin() + from + count); };
    g.floats("mean", {}, {MEAN}); g.node("Sub", {"images", "mean"}, "x0"); std::string at = "x0";
    for (int l = 0; l < LAYERS; l++) { const Conv& b = BODY[l]; const std::string s = std::to_string(l + 1); const size_t c = size_t(b.in) * b.out * 9; g.floats("w" + s, {b.out, b.in, 3, 3}, cut(p->at[l], c)); g.floats("b" + s, {b.out}, cut(p->at[l] + c, b.out));
        g.node("Conv", {at, "w" + s, "b" + s}, "c" + s, {{"dilations", {b.gap, b.gap}}, {"kernel_shape", {3, 3}}, {"pads", {b.gap, b.gap, b.gap, b.gap}}, {"strides", {b.stride, b.stride}}}); g.node("Relu", {"c" + s}, b.add ? "r" + s : "x" + s); if (b.add) g.node("Add", {at, "r" + s}, "x" + s); at = "x" + s; }
    const size_t h = p->at[LAYERS], hb = h + size_t(WIDE) * (k + 4); const std::vector<std::pair<std::string, std::vector<int64_t>>> one = {{"kernel_shape", {1, 1}}};
    g.floats("wk", {k, WIDE, 1, 1}, cut(h, size_t(WIDE) * k)); g.floats("bk", {k}, cut(hb, k)); g.floats("ws", {4, WIDE, 1, 1}, cut(h + size_t(WIDE) * k, WIDE * 4)); g.floats("bs", {4}, cut(hb + k, 4));
    g.node("Conv", {at, "wk", "bk"}, "ck", one); g.node("Sigmoid", {"ck"}, "sk"); g.node("Conv", {at, "ws", "bs"}, "cs", one); g.node("Softplus", {"cs"}, "ss");
    // 到四边的距离换成中心和大小，再加上每一格自己的位置
    const float c = CELL, z = c / 2; g.floats("wm", {4, 4, 1, 1}, {-z, 0, z, 0, 0, -z, 0, z, c, 0, c, 0, 0, c, 0, c}); g.node("Conv", {"ss", "wm"}, "sm", one);
    std::vector<float> grid(size_t(n) * 4, 0.f); for (int y = 0; y < p->gh; y++) for (int x = 0; x < p->gw; x++) { grid[size_t(y) * p->gw + x] = (x + .5f) * CELL; grid[size_t(n) + size_t(y) * p->gw + x] = (y + .5f) * CELL; }
    const int64_t f4[3] = {1, 4, n}, fk[3] = {1, k, n}; g.tensor("f4", {3}, 7, f4, sizeof f4); g.tensor("fk", {3}, 7, fk, sizeof fk); g.floats("grid", {1, 4, n}, grid);
    g.node("Reshape", {"sm", "f4"}, "s4"); g.node("Add", {"s4", "grid"}, "box"); g.node("Reshape", {"sk", "fk"}, "score"); g.node("Concat", {"box", "score"}, "output0", {}, 1);
    g.g.str(2, "fds-tiny"); g.value(11, "images", {1, 3, p->h, p->w}); g.value(12, "output0", {1, 4 + k, n});
    Wire o; o.str(1, ""); o.num(2, 13); Wire m; m.num(1, 8); m.str(2, "FDS"); m.sub(7, g.g); m.sub(8, o); return m.b;
}
}
