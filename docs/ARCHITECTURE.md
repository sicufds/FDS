# FDS 协作规则：怎么扩写，才不会和别人冲突

给所有往 FDS 里加东西的人（朋友、后端同学、以后的开发者）。先读这页，再动手。

## 一句话
**每个人只改自己的"地盘"；要碰共享文件，只做"加一行"；碰核心文件，先找创始人。**

## 1. 文件归属

| 区域 | 谁来改 | 说明 |
|---|---|---|
| `core/`（工具接口、策略、审批、AI 调用） | 创始人 + Claude | 安全护栏都在这里，不接受外部直接改 |
| `AgentRunner.kt`、`FdsCore.kt`、`FloatingBallService.kt`、`MainActivity.kt`、`AndroidManifest.xml` | 创始人 + Claude | 所有功能的汇合点，最容易撞车。需要改动先提需求 |
| `assistant/skins/` | 做皮肤的朋友 | 见 `EXTENDING.md` |
| `tools/<你的分类>/` 下新建的文件 | 谁新增谁负责 | 新工具放自己的文件，别改别人的 |
| `backend/`（后端对接，见第 4 节） | 后端同学 | 手机端只通过这里和后端说话 |
| `Changelog.kt`、`build.gradle.kts` 里的版本号 | **谁发版谁改** | 别人的功能不要自己改版本号，把更新说明写在 PR 描述里 |

## 2. 怎么加一个工具（Tool Protocol）
工具就是"AI 能在手机上做的一件事"。每个工具实现 `core/tool/Tool.kt` 里的 `Tool` 接口：
1. `descriptor`：`id`（全局唯一，如 `calendar.add`）、名字、给 AI 看的说明、参数的 JSON Schema、风险等级、是否每次都要用户确认、超时、是否只读。
2. `describeAction(arguments)`：一句人话，用在审批框里，让用户看懂 AI 要做什么。
3. `execute(arguments)`：真正执行，返回 JSON；出错抛 `ToolException(错误码, 给用户看的话)`，**话里不要带参数内容**。

规则：
- **新增前先搜一下 id 有没有重名**（`grep -rn '"你的id"' app/src`）。重名的会被注册表忽略，工具就"消失"了。
- 风险等级别往低了写：会发消息、花钱、删东西、读隐私，一律每次确认。
- 工具文件放 `tools/` 下，注册只在 `FdsCore.kt` 里**加一行**。
- 不可去掉的护栏：AI 不替用户输密码、发送/付款由用户点、银行和支付页拦截、受保护路径、"事情要在明处做"。

## 3. 怎么接入一个新的 AI（Agent Protocol）
- 实现 `core/ai/AgentLoop.kt` 里的 `ChatBackend`：`complete(messages, tools)` 返回一次回复，`abort()` 可选（用户按停止时中断请求）。
- 云端服务商在 `core/ai/Providers.kt` 里加一项（id、名字、地址、默认模型），走 OpenAI 兼容格式的不用写别的代码。
- 接入的 AI 只能"提请求"，所有请求都经过 `RequestCoordinator`，策略和审批对谁都一样，**不能绕过**。

## 4. 后端怎么接（先定接口，再谈实现）
现在没有服务器和账号。后端同学动手前，先和创始人定一份接口文档（写在 `docs/backend-api.md`）：每个接口的地址、请求、返回、出错时怎么办。然后：
- 手机端新增 `app/src/main/java/app/fds/backend/BackendApi.kt`，**是手机端唯一和后端说话的地方**，别处不要直接发请求。
- 后端自己的代码放单独的文件夹或单独的仓库，不放进 `app/`。
- 任何上传的内容，先过"敏感内容不出手机"的规则（`privacy/`），用户没同意就不发。

## 5. 插件（Plugin SDK）
1.9.296 起开放，设计和边界见 `docs/PLUGIN-SDK.md`。以前写的是「暂缓，等有真实的第三方开发者」；创始人 2026-12-23 决定开放，任何人都能写，未经审核的只能个人导入。沙箱用安卓官方的 JavaScript 隔离环境，权限用现有的 cage，没有另开执行路径。

## 6. 提交和合并流程
1. 在**自己的分支**上改，推送后 GitHub Actions 自动编译测试。绿了才能合并。
2. **合并进 main 后，告诉创始人。** 创始人把最新仓库 ZIP 发给 Claude，Claude 在它的基础上继续。不这样做，Claude 的补丁包会盖掉你的改动。
3. 同一个共享文件有两个人改：先合并的人赢，后合并的人**先更新自己的分支**再合并，自己解决冲突。
4. 每个功能一个小提交：能单独编译、测试、验收，别攒一大包。

## 7. 写代码的小规矩（踩过的坑）
- 子包里的文件要写 `import app.fds.*`（漏过 3 次）。
- Kotlin 注释里不要出现斜杠星号。
- 单元测试只测纯 JVM 逻辑，别在测试里用 Android 类。
- 加了工具或功能，在 `Changelog.ALL` 顶部加一条（发版人负责），`ChangelogTest` 会检查。
