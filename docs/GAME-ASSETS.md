# 游戏资源工具（1.9.340，创始人 2026-12-28 要求）

五个工具，手机里的智能体、外部智能体、JS 插件用的是同一份，权限都走 Cage。

| 工具 | 做什么 |
|---|---|
| `archive.inspect` | 看 NXPK / .npk 包：编号、格式、尺寸、压缩、原始大小、能不能读 |
| `archive.extract` | 按编号或格式导出到工作区，内容原样；`png=true` 顺便转 PNG |
| `archive.rebuild` | 照原包另写一个新包，换掉几个资源，逐个核对；原包不动 |
| `texture.info` | 看 KTX、KTX2、DDS、PNG 的尺寸、像素格式、透明、缩小图、附加信息 |
| `texture.convert` | KTX / KTX2 / DDS → PNG；PNG → KTX / KTX2，`like` 照原贴图的参数编码 |

换一张贴图：

```js
const pack = "Download/res.npk"
const list = await fds.tool("archive.inspect", { path: pack, format: "ktx" })
await fds.tool("archive.extract", { path: pack, ids: [12], out: "files/skin", png: true })
// 改好 PNG 存成 files/skin/new.png 之后：
await fds.tool("texture.convert", { path: "files/skin/new.png", like: "files/skin/原来的.ktx", out: "files/skin/new.ktx" })
await fds.tool("archive.rebuild", { path: pack, replace: [{ id: 12, file: "files/skin/new.ktx" }], out: "files/skin/res_new.npk" })
```

## 权限

- `path` 可以是工作区（`files/…`、`repos/…`）或手机文件；`out` 只有 `archive.rebuild` 能写到手机，而且不能已经存在；`like`、`replace` 里的文件只能在工作区。
- 全在工作区：D1。碰到手机文件：D2 加 D1，照常查文件夹名单和禁令。插件要写明「手机文件」权限。

## 能处理什么

- 资源包：NXPK，目录每条 28 或 32 字节；不压缩、zlib、LZ4、Zstandard。EXPK、NeoplePack 只认出来。
- 加密的资源和目录：只标出来，原样保留，**不解密**。
- 校验值：用包里已有的资源反推算法（CRC32、Adler32、Murmur3），对不上就停下，除非写明 `keep_checksums=true`。
- 贴图编码：ASTC 全部 14 种块、ETC1、ETC2 RGB8 / RGBA8、EAC R11 / RG11、BC1（不透明）、BC3、BC4、BC5、BC7、常见的不压缩格式。另外能解 ETC2 RGB8A1、ETC1S、UASTC。
- 做不到：BC2、BC6H、PVRTC、ATC、有符号和浮点格式；三维、数组、立方体贴图只能看和导出，不能重新编码。遇到时返回 `supported=false` 和原因。

处理不了的一律返回 `supported: false, reason`，不算出错；文件损坏才报错。

## 贴图组件

`experiments/ktx-codec` 把 Khronos libktx v4.4.2（固定提交号）编成 `libfds_ktx.so`，约 2 MB。正式版由 `experiments/bridge-embedded-python/build.sh --android-package` 顺带编译打包；测试包没有它，压缩格式会说明缺组件。

libktx 里 Basis 的线程池收工时可能永远等下去，所以每次只让它用单线程，由 `codec.cpp` 自己按横条分线程。升级 libktx 时别改回去。

本机测试：`experiments/ktx-codec/build.sh host /tmp/ktx`，再用 `JAVA_TOOL_OPTIONS=-Dfds.ktx=/tmp/ktx/libfds_ktx.so` 跑 `GameFilesTest`。
