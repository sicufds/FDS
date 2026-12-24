# FDS 资料扩展包（.fdsmod）

1.9.220 起，手机默认导出 .fdsmod。它沿用 v2 的签名 ZIP32，未改动签名域和模块身份。以前由 FDS 导出的完整 .zip 也可导入。后缀只供识别，改名不能绕过验证。

## 在手机上制作与安装

1. 打开「插件与工具」，点「制作扩展」，选择准备分享的资料、范例、提示模板。确认内容并签名，导出 .fdsmod。
2. 单独提供分享用公钥。接收方通过另一条可信途径核对完整指纹，在「管理作者 → 导入开发者公钥」中只授权对应模块 ID。私钥不要分享。
3. 导入后检查标题、ID、版本和签名者，在十分钟内确认安装。初始停用。启用后点「打开扩展」，按文件切换，长按复制需要的文字。内容不会自动发送或执行。
4. 更新需相同签名者和更高版本号。可在模块管理中停用或撤销签名者。

## 本地批处理工具

1.9.221 起，在「制作扩展」里选择「从批处理模板创建工具」。也可以把以下内容作为单个 reference 文件打包，末尾不要留空行。启用后打开扩展，粘贴数据并点「运行」。旧版仅显示原文。

```
FDS-LINES/1
keep OK,
field 2
trim
nonempty
unique
sort
```

这会保留包含 OK, 的行，取第二列、去首尾空白、去空行、去重并排序。field 1 到 field 64 按英文逗号简单拆分，不解析引号。另支持 reverse 逆序、count 统计行数、drop 排除含指定文字的行、before 和 after 取首次匹配前后的文字（没有匹配时保留原行）。文字参数与指令用一个空格分隔，按字面匹配。

每个工具 1 到 16 步，最多 2048 个 UTF-16 单元，输入最多 16000 个单元且不超过 2000 行。只运行上述内置操作，不读取设备数据，不联网，不调用 AI。

## 开发者封包

在本目录运行，示例使用 Python 3、cryptography、jsonschema 4.18+ 和 OpenSSL。请使用自己的 P-256 模块签名密钥，妥善备份，不使用 FDS 应用签名密钥。不要把密钥放在模块目录或源码仓库里。

```sh
cp -R content demo
# 先编辑 demo/module.json 中的 ID、标题和摘要，再运行以下命令
openssl pkey -in "$HOME/module-key.pem" -pubout -out pub.pem
python3 pack_v2.py demo --pubkey pub.pem --version 1
openssl dgst -sha256 -sign "$HOME/module-key.pem" -out demo/module.sig demo/sign-input.bin
python3 bundle_v2.py demo pub.pem demo.fdsmod
```

发布前请把 demo/module.json 中的 ID、标题和摘要改为你自己的，并从打包前重新执行签名步骤。输出文件应放在模块目录外，工具不覆盖已存在的文件。

## 边界

包顶层只有 module.json、module.sig 和清单列出的 UTF-8 文本。支持 reference、example、prompt 三类，文件名见 module.schema.json。最多 64 个文本，每个不超过 1 MiB，正文总计 8 MiB，包最大 9 MiB。使用上面的工具生成单卷、无注释、无额外条目、目录顺序一致的 ZIP32。签名输入为 FDS-MODULE-V2、一个零字节和清单原始字节。公钥不从扩展包自动信任。

资料扩展不能请求工具权限，不含可执行脚本、原生库或 APK。能跑代码的插件是另一种 .fdsmod，见 `docs/PLUGIN-SDK.md`。官方推理插件仍由系统安装，GGUF 权重从模型选择器导入。