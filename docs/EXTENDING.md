# 给朋友的扩展说明：做悬浮球的新皮肤（桌宠、人物等）

## 一句话
你只需要写一个"皮肤"：它决定悬浮助手**长什么样、怎么动**。AI、工具、权限、安全这些，FDS 都管好了，你不用管，也**不能碰**。

## 你的工作范围（只改这里）
- `app/src/main/java/app/fds/assistant/skins/` ← 你的所有代码放这里，每个皮肤一个文件
- 图片、动画等资源放 `app/src/main/res/` 里，文件名统一加 `pet_` 前缀（例如 `pet_idle.png`），避免和别人的重名
- `SkinRegistry.kt` 里加**一行**注册你的皮肤（这是你唯一需要改的共享文件）

## 不要动（由 Claude 和创始人维护）
- `core/`（工具、策略、审批、AI 调用）
- `tools/`（手机上的具体动作）
- `FdsCore.kt`、`AgentRunner.kt`、`FloatingBallService.kt`、`AndroidManifest.xml`
- 如果你的皮肤确实需要新权限或新接口，**先告诉创始人**，不要自己改

## 怎么写一个皮肤
实现 `AssistantSkin` 接口（见 `assistant/AssistantSkin.kt`），三个方法：

1. `attach(context, host)`：创建你的 View，用 `host.windowManager.addView(...)` 显示出来（窗口类型用 `TYPE_APPLICATION_OVERLAY`）。
2. `detach()`：把你加的所有 View 全部移除。用户关掉助手时会调用。
3. `onState(state, message)`：FDS 告诉你现在的状态：
   - `IDLE` 空闲　`THINKING` AI 思考中　`WORKING` 正在执行动作　`DONE` 完成（`message` 是 AI 的回复）
   - 你根据状态切换动画、表情。`DONE` 之后请自己过几秒回到 `IDLE` 的样子。

`host`（`AssistantHost`）是你能向 FDS 提的全部要求：
- `host.openInput()`：打开标准输入框（用户点你的角色时调用）
- `host.submitCommand(text)`：直接提交一条指令（以后做语音时用）
- `host.showMessage(text, durationMs)`：显示一条提示
- `host.isRunning`：现在是否有任务在跑
- `host.windowManager`：加窗口用

最小例子见 `skins/BallSkin.kt`（默认小球，约 100 行）。

## 规则
1. **窗口要小，别挡住下面的应用**。不能点的部分请设 `FLAG_NOT_TOUCHABLE`，否则 AI 操作时会被你的角色挡住。
2. **别把窗口设成可获得焦点**（不要用可输入的窗口）。否则系统会以为你的窗口是"当前窗口"，AI 读屏幕会读错。需要输入时一律用 `host.openInput()`。
3. 皮肤里**不要联网、不要读写文件、不要读麦克风**。需要这类能力，先找创始人商量。
4. 动画别太吃资源（手机会发热、被系统杀掉）：帧动画用小图，Lottie 之类的库要先商量再加。
5. `attach` / `detach` / `onState` 都在主线程，别在里面做耗时的事。
6. 皮肤出了异常，FDS 会自动关掉助手，不会崩溃，但请自己先测试。

## 怎么测试
1. 在你自己的分支上改，推送到 GitHub。
2. 推送后 GitHub 会自动编译：变绿就能在 Actions 里拿到安装包测试，变红就看报错。
3. 把 `SkinRegistry` 里默认皮肤临时改成你的（`DEFAULT_ID`），或让创始人在设置里切换（以后会加皮肤选择）。

## 和 Claude 一起工作的流程（重要）
- Claude 不能直接访问仓库，每次由创始人上传补丁包。**你改完后，请先合并到主分支（main），并告诉创始人。**
- 创始人会把最新的仓库代码（GitHub 上 Code → Download ZIP）发给 Claude，Claude 在最新代码基础上继续写，这样不会覆盖你的改动。
- Claude 以后只发送"改动过的文件"，不会整包覆盖。你的 `skins/` 文件夹 Claude 不会碰（默认小球 `BallSkin.kt` 除外）。
