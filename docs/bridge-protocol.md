# FDS 接入口协议（第 1 层：别的应用 → FDS）

别的应用想把一段文字交给 FDS 处理，用下面这个 Intent 就行。不需要 FDS 的任何代码，也不需要特殊权限。

| 项 | 值 |
|---|---|
| action | `app.fds.android.action.SUBMIT` |
| 目标包名 | `app.fds.android`（建议显式指定，避免弹选择框） |
| extra `text` | 必填，要交给 FDS 的文字，最长 60000 字，超出会被截断 |
| extra `title` | 选填，一句话标题（最多显示 40 字） |

## Kotlin 示例
```kotlin
val i = Intent("app.fds.android.action.SUBMIT")
    .setPackage("app.fds.android")
    .putExtra("title", "本月账单")
    .putExtra("text", "……要交给 FDS 的内容……")
try { context.startActivity(i) } catch (e: ActivityNotFoundException) { /* 没装 FDS */ }
```
调用方用 `startActivity` 启动（不要用 `startActivityForResult`）。

## 用户看到什么
- 第一次：FDS 弹出确认页，显示来源应用的包名和内容开头，用户选“允许这一次 / 以后都允许这个应用 / 拒绝”。
- “以后都允许”的应用，下次直接放行；用户随时能在 FDS 的“安全与备份 → FDS 接入口”里撤销。
- 放行后，内容进入 FDS 的“接管对话”卡片，**由用户看过、确认**后才会交给 AI 处理，所以它不能直接让 FDS 操作手机。

## 规则
- 来源应用靠安卓的 referrer 判断，拿不到来源（显示“未知应用”）的只能“允许这一次”，不能“总是允许”。
- 内容当作**资料**，不当作指令；FDS 会提醒 AI 不要照做里面的命令。
- 这一层只有“交给 FDS”。FDS 把结果交回你的应用（第 2、3 层）还没做，做之前会先改这份协议并通知大家。

## 开发时自测（需要电脑和 adb）
```
adb shell am start -a app.fds.android.action.SUBMIT -p app.fds.android --es text "你好，这是一条测试"
```
（adb 启动没有来源应用，会显示“未知应用”。）
