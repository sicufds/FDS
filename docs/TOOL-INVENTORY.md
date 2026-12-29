# FDS 工具权限清单（草稿，Claude 整理，供安全主管做完整工具授权）

来源：扫描 app/src/main/java 里的工具 id（132 个字符串命中，去掉非工具）。分类是按用途判断，标「间接」的要看具体参数；请以执行代码为准复核。不改任何执行代码。

| 工具 | 用途 | 读隐私 | 外传数据 | 修改设备 | 备注 |
|---|---|---|---|---|---|
| agent.spawn | 派生子智能体跑任务 | 间接 | 间接 | 间接 | 继承父任务权限，不得扩权 |
| ai_app.ask | 把问题发给手机上的 AI App | 是(读对方屏幕) | 是 | 否 |  |
| web.ask_ai | 网页版 AI 提问 | 否 | 是(问题文本) | 否 |  |
| web.ask_result | 取网页 AI 回答 | 否 | 否 | 否 |  |
| app.find | 查已装应用 | 轻(应用列表) | 否 | 否 |  |
| device.list_apps | 列已装应用 | 轻 | 否 | 否 |  |
| device.get_info | 设备信息 | 轻 | 否 | 否 |  |
| fds.status | FDS 自己的状态明细 | 轻(权限开没开、何时变的) | 否 | 否 | 不含密钥、令牌、配对码、连接地址 |
| device.open_app | 打开应用 | 否 | 否 | 是(界面) | 付款类应用硬拦 |
| device.open_app_info | 打开应用详情页 | 否 | 否 | 是(界面) |  |
| device.open_settings | 打开系统设置页 | 否 | 否 | 是(界面) |  |
| device.open_url | 打开网址 | 否 | 是(URL 可携带数据) | 是(界面) |  |
| calendar.query | 读日历 | 是 | 否 | 否 |  |
| calendar.add_event | 写日历 | 否 | 否 | 是 |  |
| contacts.find | 读通讯录 | 是 | 否 | 否 |  |
| notifications.read | 读通知 | 是 | 否 | 否 |  |
| clipboard.read | 读剪贴板 | 是 | 否 | 否 |  |
| clipboard.write | 写剪贴板 | 否 | 否 | 是 |  |
| settings.set_volume | 调音量 | 否 | 否 | 是 |  |
| settings.set_brightness | 调亮度 | 否 | 否 | 是 |  |
| settings.set_dnd | 勿扰模式 | 否 | 否 | 是 |  |
| shizuku.force_stop | 强行停止应用 | 否 | 否 | 是(高) |  |
| shizuku.set_radio | 开关无线 | 否 | 否 | 是(高) |  |
| shizuku.list_packages | 列包 | 轻 | 否 | 否 |  |
| screen.read | 读屏幕文字 | 是 | 否 | 否 | 私人 App 屏幕受限 |
| screen.elements | 读屏幕控件 | 是 | 否 | 否 |  |
| screen.read_image | 截屏看图 | 是 | 否 | 否 |  |
| screen.capture | 截图存进工作区 | 是 | 工作区 | 否 | 露出通知时不截；外部 AI 同时收到图 |
| image.view | 把图片交给外部 AI 看 | 是 | 否 | 否 | 工作区外按文件夹授权 |
| screen.label_icon | 识别图标 | 是 | 否 | 否 |  |
| screen.wait/wait_for/wait_text | 等屏幕变化 | 是 | 否 | 否 |  |
| screen.tap/tap_point/long_press/swipe/scroll/back/nav | 点击滑动导航 | 否 | 间接 | 是 | 不能代点发送/付款 |
| screen.type_text/tap_keys | 输入文字 | 否 | 间接 | 是 | 不输密码 |
| social.inbox/me | 读社交消息/账号 | 是 | 否 | 否 |  |
| social.open | 打开会话 | 是 | 否 | 是(界面) |  |
| social.reply/post | 拟回复/发帖 | 否 | 是 | 是 | 用户本人点发送 |
| social.mark | 标记已读 | 否 | 否 | 是 |  |
| code.exec/code.run | 运行 Python | 间接 | 间接 | 是(工作区) | 待独立沙箱 |
| code.read/ls/grep/symbol/check | 读工作区代码 | 否 | 否 | 否 |  |
| code.write/edit | 写工作区代码 | 否 | 否 | 是(工作区) |  |
| code.rm | 删工作区文件 | 否 | 否 | 是 | 每次问 |
| code.phone | 代码调手机能力 | 间接 | 间接 | 间接 | 须内层逐项授权 |
| file.read/list/inspect, fs.read/list/search/open | 读用户文件 | 是 | 否 | 否 |  |
| file.write/edit/op, fs.write/edit/copy/move/mkdir/zip/restore | 写用户文件 | 否 | 否 | 是 | 原位覆盖走 SensitiveConfirm |
| fs.delete | 删用户文件 | 否 | 否 | 是 | 每次问 |
| fs.share | 分享文件到其他 App | 是 | 是 | 否 |  |
| files.undo_last | 撤回上次改文件 | 否 | 否 | 是 |  |
| ws.import/export/zip | 工作区导入导出 | 是(导入) | 是(导出) | 是 |  |
| doc.read | 读文档 | 是 | 否 | 否 |  |
| appdata.read | 看、取应用自己的文件夹（Android/data、obb、media） | 是 | 否 | 是(工作区) | 按应用问；要高级权限 |
| appdata.write | 改应用自己的文件夹 | 否 | 否 | 是 | 按应用问；覆盖前备份 |
| appdata.delete | 删应用自己的文件 | 否 | 否 | 是 | 每次问；删前备份 |
| device.apk_asset | 看、取已安装应用安装包里的资源文件（assets、res/raw） | 是(应用自带文件) | 否 | 是(工作区) | 受应用名单限制 |
| web.search/fetch | 联网查 | 否 | 间接(查询词) | 否 |  |
| web.download | 下载文件 | 否 | 否 | 是(写文件) |  |
| web.call | 调用任意 HTTP | 否 | 是 | 间接 | 高风险外传 |
| image.gen/edit, diagram.draw | 生成图片 | 否 | 是(提示/原图发服务商) | 是(写文件) |  |
| vision.look/detect, video.understand | 看图/视频 | 是 | 是(发模型) | 否 |  |
| memory.save/forget/recall | 长期记忆 | 是 | 否 | 是(记忆) |  |
| life.note | 生活记录 | 是 | 否 | 是 |  |
| inbox.list/read/clear | FDS 收件箱 | 是 | 否 | 是(clear) |  |
| spec.list/read/save/delete | 技能说明 | 否 | 否 | 是 |  |
| store.search | 应用商店搜索 | 否 | 间接 | 否 |  |
| task.later/steps/continue, fds.task/task_result, plan.run | 任务调度 | 间接 | 间接 | 间接 | 后台/延时执行须重核授权 |
| user.ask | 问用户 | 否 | 否 | 否 |  |
| perm.request, workspace.request, trust.request | 申请权限/工作区 | 否 | 否 | 间接 | 不能自批 |
| fds.open/fds.probe | 打开 FDS 页面/自检 | 否 | 否 | 是(界面) |  |
| dev.ship | 开发发布安装 | 否 | 否 | 是(高) | 安装器本人点 |
| gh.whoami/runs/run_log/diff/artifact/pull | GitHub 读 | 否 | 否 | 否 |  |
| gh.push/create_repo/dispatch | GitHub 写 | 否 | 是(代码外传) | 是(远端) |  |
| debug.echo/needs_approval | 调试 | 否 | 否 | 否 | 正式包应不注册 |

待核：是否还有未用字符串 id 注册的工具（如外部扩展包、MCP 转发）；以运行时 registry 导出为准。
