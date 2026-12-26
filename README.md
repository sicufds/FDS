# FDS

**写几行代码，让安卓手机自己看、自己判断、自己动手。**

FDS 是一个开源的安卓应用。你可以在手机上写插件，也可以把 Claude、ChatGPT 这类 AI 接到手机上。能做什么、不能做什么，由你决定。只要一部手机，不用电脑。

[下载最新版](https://github.com/sicufds/fds-releases/releases/latest)，需要 Android 11 或更高、ARM64 的手机。

## 三种用法

### 1. 写插件

用 JavaScript 写，在手机上编辑和运行，报错会指出是第几行。插件能连续看屏幕、找颜色、按图找图、运行自己的 ONNX 模型、点击、整理文件、读网页。

```js
const cam = await watch()
while (true) {
  const f = await cam.next()
  const list = await f.find("#ff3b30", { min: 200 })
  if (list.length > 0) await tap(list[0])
}
```

写好可以做成 `.fdsmod` 发给别人，对方导入就能用，不需要谁来审核。

从「我的」→「插件与扩展」→「写一个插件」开始，里面有从第一行代码讲起的说明书。技术细节见 [docs/PLUGIN-SDK.md](docs/PLUGIN-SDK.md)。

### 2. 把你在用的 AI 接到手机上

支持 MCP 的 AI（Claude、ChatGPT 等）用一次性配对码连接，之后可以在手机上整理文件、打开应用、读屏幕、跑代码。每个 AI 有自己的身份和权限，可以单独收回。

### 3. 直接用手机里的智能体

可以用自己的 API 钥匙，也可以登录 DeepSeek、Kimi 等网页版来用，不需要钥匙。可以建多个智能体，每个有自己的人设、记忆和权限。

## 权限怎么管

每个智能体和插件单独设级别，默认从 Z 级开始。

| 级别 | 意思 |
| --- | --- |
| C 仅对话 | 只能聊天，和在隔离环境里跑 Python（碰不到手机、文件和网络） |
| Z 零信任 | 要动手机时，先问你 |
| G 一般信任 | 你列出的应用、文件夹、网站可以直接用，其他的先问 |
| T 绝对信任 | 大部分操作直接做 |

- 级别可以限时，到期自动降回去，也可以随时收回。
- 可以设禁令，比如「谁都不能碰这个应用」。任何级别都不能越过禁令。
- 微信、淘宝、小红书等公开说过不接受 AI 操作的应用，默认就在禁令里，智能体不会在里面看和点。想用可以自己解除。
- 改文件之前自动备份，可以撤回。

**任何级别都不做的事：** 付款和转账、操作银行和支付应用、输入密码和验证码、用你本人的社交账号发送内容、修改 FDS 自己的权限。

## 使用前要知道

- 撤回只管文件。已经发出去的内容、在别的应用里做完的操作，撤不回。
- 有些应用不允许 AI 或自动化操作，可能会限制你的账号。默认禁令只收了公开声明过的一部分，其他应用用之前看一下它的规定。
- 模型会出错。重要的事请自己核对。
- 网页版 AI 靠识别网页来工作，网站改版后可能暂时不能用。
- 用外部 AI 连接手机时，内容会经过 FDS 的中转站。中转站只转发，不保存内容。

每一项数据去了哪里，见[隐私说明](docs/PRIVACY.md)。为什么要这些权限，见[权限说明](docs/PERMISSIONS.md)。

## 参与

- 遇到问题或有想法：[提一个 Issue](https://github.com/sicufds/FDS/issues/new/choose)
- 想改代码：先看 [CONTRIBUTING.md](CONTRIBUTING.md) 和[文档目录](docs/README.md)
- 发现安全问题：按 [SECURITY.md](SECURITY.md) 私下告诉我们，不要公开发

FDS 免费，不按功能收费，以 [Apache License 2.0](LICENSE) 开源。

## English

FDS is an open-source Android app that lets you script your phone and connect AI assistants to it. Write JavaScript plugins on the phone itself (live screen frames, colour and image matching, your own ONNX models, taps, files, web), or pair an MCP client such as Claude or ChatGPT. Every agent and plugin has its own permission level, bans override every level, and file changes can be undone. Payments, banking apps, passwords and sending from your own social accounts are off limits at every level. Android 11+, ARM64. The app and its guide are in Chinese for now.
