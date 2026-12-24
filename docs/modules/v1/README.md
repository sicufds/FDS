# FDS 可选模块 v1（接口提案，基线 d4c2ebe）

本目录只定义格式及安全边界，没有启用下载、安装或执行。第一批仅官方签名、宿主预先登记的模块。所有限制为 v1 建议值。后续版本需显式协商，不接受未知字段或悄悄降级。

## 交付边界

| 交付方式 | 允许 | 禁止 |
| --- | --- | --- |
| resource | PNG、WebP、WAV、固定模型架构的 safetensors 权重 | 脚本、HTML、SVG、插件、自定义算子、可执行反序列化、下载后自动运行 |
| script | 同一模块内单一语言的 UTF-8 源文件，解释器由独立执行组件提供 | 在 FDS 主进程或同身份 :py 执行、直接 Android/Java 桥、联网、共享导入目录、DEX/JAR/SO、原始 wheel |
| 随应用或独立安装交付 | Kotlin、原生库、解释器、安全组件、安装器 | 当作资源下载或由清单注册任意工具、Activity、类名和 URL |

编译开关用于拆除依赖，运行开关用于停用。仅隐藏 UI 不能减小主包或阻止后台调用。若通过 Google Play 分发，按渠道复核动态代码政策，原生按需功能优先用 Play Feature Delivery。自分发的独立 APK 走既有签名、配对、身份和用户安装确认流程，模块签名不能授予 APK 安装权。

## 清单与交付文件

- module.schema.json 使用 JSON Schema 2020-12。resource.example.json 和 script.example.json 是格式样例，example-only 不可加入信任库。hostApi 代表宿主模块接口版本，不是 Android SDK 或 FDS 版本号。
- module.json 最多 65536 字节，UTF-8 无 BOM，拒绝重复键、未知字段、浮点数、指数、空文件、控制字符、路径重名、入口缺失及格式不匹配。使用十进制整数，解析前设深度上限 8。文件采用相对路径，区分大小写，仅允许小写 ASCII 名、数字、横线和下划线。分隔符仅为 /。清单不接受外部地址、安装路径、权限通配或未固定版本的依赖。
- 单模块最多 128 个文件。单文件最多 256 MiB，resource 总计最多 512 MiB，script 总计最多 8 MiB。按实际流入字节计数并核对声明长度和 SHA-256。先检查临时空间及全局配额，超限停止。v1 不在线解压归档，依赖在构建期展开并逐文件列入签名清单。仅从宿主固定 HTTPS 源按摘要下载，禁止跨源重定向。
- 格式例子中的路径是模块私有命名空间，不能引用手机真实文件。宿主按模块 ID 绑定可用的解码器、入口协议与资源用途。扩展名不能代替魔数、完整解码和上限检查。图片限制像素及帧，音频限制解码后长度，模型限制张量名、维度、数据类型、偏移、总内存和对应模型架构。未实现安全解码器时该类型不可安装。

## 信任链与失败行为

1. 宿主内置离线信任根、独立的目录签名公钥和模块签名公钥白名单。登记角色、可签发的 ID、种类与渠道。生产与测试完全分开，keyId 只能查表。v1 增加新公钥走宿主签名更新。模块包不得自行发放新密钥、替换信任根或指定算法。
2. 目录 catalog.json 和模块 module.json 分别有同名 .sig 旁签文件（catalog.sig、module.sig）。v1 固定 ECDSA P-256、SHA256withECDSA、签名为原始 ASN.1 DER 字节。签名输入分别为 ASCII 的 FDS-CATALOG-V1 或 FDS-MODULE-V1，加一个 0x00 字节，再加收到的完整 JSON 原始字节。无重排、无去空白、无重新序列化。使用 JCA Signature 对上述输入做一次 SHA-256 签名。签名过的对象摘要仍按文件原始字节计算。先限长并验签，再信任字段；需要选密钥时只允许有界读取未认证的 keyId。
3. 目录 v1 由可信渠道提供，字段为 schemaVersion、channel、revision、expiresAt、keyId、modules、revokedKeyIds、blockedManifestSha256。revision 单调递增，expiresAt 为 UTC Unix 秒。modules 每项含 id、kind、versionCode、manifestSha256 和 moduleKeyId。按 ID 唯一，目录给出授权的唯一版本。拒绝不匹配的渠道、过期、时钟异常、回放、同版本不同摘要及已撤销内容。目录和清单的上述字段必须一致。目录上限 256 KiB，见 catalog.schema.json。catalog.example.json 固定绑定两份样例的原始字节，含结尾 LF，仅供测试，可能已过期。不能通过替换换行符重建签名输入。密钥撤销路径和密码学测试向量需在安装器启用前完成。
4. 安装前、启用时核验目录、清单、文件与撤销状态；运行前核验不可变快照及授权。私有临时区写完验证、同步后切换版本。旧的已验证版本仅在新安装未提交且旧版本仍受信任时保留。版本下限和激活指针原子提交，卸载模块不清安全下限。离线或可信时间不确定时禁止新装、更新、重新启用；目录失效时停止启动脚本。已知撤销立即阻止分发，取消在途任务并使句柄失效。
5. 资源不声明能力。脚本的 input.read、output.propose 只表示申请上限。宿主发放的实际能力要同时满足产品白名单、签名声明、当前任务授权和用户同意。绑定模块 ID、清单摘要、任务、具体输入、输出额度和期限，默认无权。升级不能沿用旧执行许可。模块拿不到用户凭据、日记库、通用文件句柄、原始共享存储路径、剪贴板或网络。运行必须有内存、指令或耗时、返回字节上限和独立终止手段。
6. 输出仅是候选结果，按不可信数据校验。由宿主生成差异和变更清单，受用户确认、FsTx 和 UndoStore 管控。PhoneDirect 第一批只处理已有 UTF-8 文本，不能用于贴图二进制；图片输出先留在隔离暂存区，待二进制提交链验收后开放写回。

## 先迁移什么

- tex 第一批只做选定图片输入、私有候选输出。将 fds_tex、fds_texedit、fds_style 及实际依赖一起盘点。移除共享预导入、旧路径加载、模板提示和自动任务直达。Python 执行组件当前预演接口不等于任意模块运行时，后者未就绪时显示不可用。JS 同理。
- life 的人设图和语音可做资源包。日记、记忆、定时和通知仍由宿主保管。开关关闭后停止后台任务和 life.note 分发。卸载资源不删除日记；清除个人数据必须单独确认。图片本身不能携带行为规则或获得上传权限。
- ExtPacks 旧 PyPI 安装、files/pylib 共享导入和缓存需要一起停用。旧包先隔离，不能把 installed 布尔值当成验签证明。
- Claude 负责构建拆分、模块页、尺寸与差异展示、用户选择和停用状态。GPT 负责签名与目录、安装恢复、可信状态、注册与分发双重检查、隔离协议与权限回归。UI 只读取内核状态，不直接修改 installed。
- 验收覆盖篡改一个字节、换签名角色、同版本换包、旧目录、损坏缓存、断电、磁盘不足、重启后停用、后台与旧别名调用、撤销中途停止、资源伪装脚本和无授权输出。精简包需检查 APK 实际条目及体积。

## 离线格式检查

安装有 Python 3 和 jsonschema 4.18 以上版本时，在本目录执行 python3 check_manifest.py 及 python3 test_manifest.py。也可将待检查清单路径传给 check_manifest.py。schema 以外还需要跨字段检查。通过格式检查不表示来源可信、资源内容安全或模块获准运行。

## 参考

- [Android 动态代码加载风险](https://developer.android.com/privacy-and-security/risks/dynamic-code-loading)
- [Google Play 设备与网络滥用政策](https://support.google.com/googleplay/android-developer/answer/9888379)
- [Play Feature Delivery](https://developer.android.com/guide/playcore/feature-delivery)
- [TUF 更新安全模型](https://theupdateframework.io/docs/security/)
