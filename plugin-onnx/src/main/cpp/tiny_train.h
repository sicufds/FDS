// 一个很小的目标检测训练器：网络固定，只给「模型运行模块」用。没有依赖，不读写文件。
#pragma once
#include <cstddef>
#include <cstdint>
#include <vector>

namespace tiny {
struct Box { int kind; float x, y, w, h; };  // 中心和大小，按送进来的图的像素

class Trainer {
public:
    // width 是 64 的倍数，height 是 8 的倍数。classes 从 1 到 80。
    Trainer(int width, int height, int classes, uint32_t seed);
    ~Trainer();
    Trainer(const Trainer&) = delete;
    Trainer& operator=(const Trainer&) = delete;

    // images：n 张，每张 height × width × 3，红绿蓝。返回这一批的误差；不是数时权重不动。
    float step(const uint8_t* images, const std::vector<std::vector<Box>>& boxes, float rate, int threads);
    // 用平滑过的权重看一张。out：(4 + classes) × cells()，和导出的模型一样。
    void look(const uint8_t* image, float* out);
    int cells() const;
    int classes() const;
    size_t size() const;             // 权重个数
    float* weights();                // 正在练的
    const float* gradient() const;   // 上一步的，测试用
    std::vector<uint8_t> onnx() const;  // 用平滑过的权重
private:
    struct Impl;
    Impl* p;
};
}
