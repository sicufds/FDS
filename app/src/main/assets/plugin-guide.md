# FDS 插件文档

插件是一段 JavaScript 代码，可在手机上编写和运行，无需电脑。无需具备 JavaScript 基础，按以下章节逐步操作即可。

## 1. 运行第一行代码

在「我的 → 插件与扩展」中点击「新建插件」，在代码框中输入：

```
print("你好")
```

点击「运行」后将切换到「使用」页，「输出」中显示「你好」。如需修改，请点击「代码」。

需要操作其他应用时，点击「浮窗」：FDS 退至后台，屏幕上保留一个小窗。打开目标应用后点击小窗中的「运行」，小窗收为圆钮。点击圆钮可展开，进行停止、重新运行、查看输出或切换插件；拖动可移动位置，拖至屏幕底部的「拖至此处关闭」将关闭圆钮并停止正在运行的插件。请勿将圆钮放在插件需要点击的位置，以免遮挡点击。

最多可同时运行 4 个插件，展开后可分别查看和停止。同时运行时：

- 读取屏幕、模型计算、读写文件可同时进行，互不影响。
- 点击、滑动、按住、打开应用在同一时间仅允许一个插件或智能体执行，其余排队等待。等待超过 15 秒时该步骤报错，视为未执行。插件持续按住屏幕期间，其他插件无法点击。
- 「与用户同时操作」（touch.concurrent、touch.observe）同一时间仅供一个插件使用，训练模型亦同。

print 用于显示内容。括号内为要显示的内容，文字需使用英文引号。

## 2. 使用英文符号

代码中的引号、括号、逗号必须为英文符号。中文输入法输入的符号外观相近，但无法被识别。

输入框上方的按键均输入英文符号。符号有误时，运行后会提示所在行，并可一键全部替换。

引号内为显示给用户的文字，可使用任意符号。

## 3. 执行手机命令

使用 fds 加命令即可操作手机。请先在「设置」中开启「手机文件」，再运行：

```
const list = await fds("file ls /sdcard/Download")
print(list)
```

以上代码列出下载文件夹中的内容，将结果命名为 list 并显示。

- const 用于为结果命名，之后可用该名称引用。
- await 表示等待执行完成。每次使用 fds 都必须添加，否则无法取得结果。

首次执行某类操作时会弹窗请求授权，选择「允许」后继续。

## 4. 命令格式

常用命令：

```
file ls /sdcard/Download          列出文件夹内容
file find /sdcard 发票             按名称查找文件
file cat /sdcard/Download/a.txt   读取文件
file mkdir /sdcard/Download/新的   新建文件夹
file mv 来源 目标                  移动或改名
file rm 文件                       移入回收站
app open 计算器                    打开应用
screen read                       读取屏幕内容
screen tap 确定                    点击屏幕上的「确定」
web get https://example.com       读取网页
undo                              查看最近的改动，加编号可撤回
```

查看全部命令：

```
print(await fds("help"))
```

查看某条命令的详细用法：

```
print(await fds("file mv --help"))
```

## 5. 在命令中使用变量

文件名不固定时，使用加号拼接。名称可能包含空格，需用 quote 处理：

```
const name = "我的 笔记.txt"
print(await fds("file cat " + quote("/sdcard/Download/" + name)))
```

## 6. 向用户提问

input 弹窗提问并等待回答：

```
const name = await input("要找什么文件？")
print(await fds("file find /sdcard " + quote(name)))
```

也可提供选项供用户选择，最多 4 个：

```
const pick = await input("放到哪里？", ["图片", "文档", "不动"])
print("你选了 " + pick)
```

## 7. 条件判断

```
const pick = await input("要继续吗？", ["继续", "算了"])
if (pick === "继续") {
  print("好，继续")
} else {
  print("那就不做了")
}
```

比较两个值是否相同，使用三个等号。

## 8. 逐项处理

fds.json 将结果转换为清单，每项包含 name（名称）、path（位置）、dir（是否为文件夹）、bytes（大小）。

```
const list = await fds.json("file ls /sdcard/Download")
for (const f of list) {
  if (f.name.endsWith(".txt")) {
    print(f.name + "，" + f.bytes + " 字节")
  }
}
```

for 表示对清单中的每一项执行一次。endsWith 用于判断是否以指定内容结尾。

支持 fds.json 的命令：file ls、file find、file cat、app list、screen read、screen ocr。file cat 返回 text（本段内容）和 next（未读完时，下一段的起始字数）；screen ocr 每项包含 text、x、y。

## 9. 错误处理

命令执行失败时，插件停在该行并说明原因。如需继续执行，请使用 try：

```
try {
  await fds("file cat /sdcard/Download/没有这个.txt")
} catch (e) {
  print("没读到：" + e.message)
}
```

常见错误：

- 「未定义某名称」：名称拼写错误，或文字缺少引号。
- 「少了右括号」：请检查左右括号数量是否一致。
- 「代码不完整」：末尾缺少 } 或 )。
- 「这里少了 await」：请在 fds 前添加 await。
- 「未申请某项权限」：请在「设置」中开启。

## 10. 等待

打开应用和切换页面需要时间。sleep 等待指定秒数，screen wait 等待指定文字出现：

```
await fds("app open 设置")
await sleep(1)
print(await fds("screen read"))
```

## 11. 联网

请先在「设置」的「可访问的网站」中填写要访问的网站，例如 example.com，再运行：

```
print(await fds("web get https://example.com"))
```

未填写的网站无法访问。网站返回 JSON 时，可用 JSON.parse 转换为清单。

## 12. 停止运行

运行时点击「停止」将立即停止，包括无法自行结束的循环。

改动过的文件均有备份，可在「撤回改动与备份」中撤回。

## 13. 分享插件

在「设置」中填写名称和简介后点击「分享」，将生成 .fdsmod 文件。对方在「插件与扩展」中点击「导入」即可安装。

对方可查看：未经审核提示、您的指纹、申请的权限以及全部代码。

每次分享时版本号自动加一。对方已安装旧版本时，导入新版本即为更新。

请勿在代码中写入密码和密钥，代码对他人可见。

## 14. 连续读取画面

screen read 仅能读取文字，且每次均需等待。如需识别颜色、图案或持续变化的画面，请使用 watch。请先在「设置」中开启「屏幕」，再运行：

```
const cam = await watch()
while (true) {
  const f = await cam.next()
  print(f.width + " x " + f.height)
}
```

watch 会弹出系统的「共享屏幕」窗口，建议选择「共享一个应用」，其他应用和通知不会被录入。

如需免除每次确认，可关闭以下两个弹窗：
- 系统弹窗：在插件的「使用」页开启「直接读取屏幕」，需先启动高级权限。
- FDS 弹窗：在「使用」页点击「信任级别」，选择 G 级，并将目标应用加入名单。

cam.next() 在画面变化时返回最新一帧。画面 1 秒内未变化时再次返回同一帧，此时 f.still 为 true。

画面仅保存在内存中，不写入文件（使用 save 或 vision.dataset 保存时需您同意）。切换到 FDS、系统设置、银行类应用或下拉通知栏时，插件暂停等待，切回后继续。

## 15. 在画面中查找目标

坐标均为屏幕位置，左上角为 0, 0。使用 screen.size() 获取屏幕尺寸，无需先读取画面，也无需权限；屏幕旋转后宽高互换，请重新获取：

```
const { width, height } = await screen.size()
print(width + " x " + height)
```

获取指定位置的颜色：

```
const cam = await watch()
const f = await cam.next()
print(await f.color(500, 800))
```

查找指定颜色的色块，按面积从大到小排列。near 为允许的色差，数值越大越宽松；min 为最小面积，用于排除杂点：

```
const cam = await watch()
const f = await cam.next()
const list = await f.find("#ff3b30", { near: 30, min: 200 })
for (const h of list) {
  print(h.x, h.y, h.size)
}
```

查找图片。先用 cut 从画面中截取一块，四个数字依次为左、上、右、下；保存后可重复使用：

```
const cam = await watch()
const f = await cam.next()
const icon = await f.cut([100, 200, 220, 320])
await icon.save("/sdcard/Pictures/图标.png")
```

读取已保存的图片，并在画面中查找匹配位置。like 为相似度要求，1 表示完全一致：

```
const icon = await picture("/sdcard/Pictures/图标.png")
const cam = await watch()
const f = await cam.next()
const list = await f.match(icon, { like: 0.9 })
if (list.length > 0) await tap(list[0])
```

tap 点击指定位置，可写为 tap(x, y)，也可直接传入查找结果。该方法仅执行点击，不核对结果，因此速度较快。

swipe 从一个位置滑动到另一个位置，同样不核对结果：

```
await swipe(540, 1200, 740, 1200)
await swipe(540, 1200, 740, 1200, 40)
```

前两个数为起点，中间两个数为终点，最后一个数为滑动时长，单位毫秒，范围 20 到 1500，默认 100。数值越小滑动越快；数值过小时部分应用可能无法响应，请根据实际情况调整。

hold 按住屏幕不放，可移动后松开：

```
const h = await hold(540, 1200)
await h.move(640, 1200, 25)
await h.move(640, 1000, 25)
await h.up()
```

move 的最后一个参数为移动时长，单位毫秒，范围 8 到 10000，默认 30。h.stay(500) 原地停留 500 毫秒；h.path([[600, 900], [700, 800]], 400) 依次经过多个位置。

需要在读取画面的同时移动时，使用 glide。该方法接收路线后立即返回，移动期间可继续读取画面：

```
const h = await hold(540, 1200)
const now = await h.glide([[640, 1200, 20], [640, 900, 260]])
const f = await cam.next()
await h.glide([[500, 900, 250]])
await h.up()
```

每个位置包含横坐标、纵坐标和自本次调用起的毫秒数，毫秒数须递增，最多 20 个位置，最长 2000 毫秒。再次调用时，未完成的旧路线作废，从当前位置继续。返回值 now 为手指当前的 x 和 y。完成后停留在最后一个位置并保持按住。仅支持单指。h.cost() 返回每小段的平均耗时（毫秒），可用于排查速度问题。

以下为内置动作，完成后自动松开：

```
await press(540, 1200, 600)
await drag(540, 1200, 540, 600, 400)
await swipeHold(540, 1200, 740, 1200, 200, 600)
await taps(540, 1200, 2)
await draw([[300, 900], [500, 700], [700, 900]], 500)
await pinch(540, 1200, 200, 800, 400)
await rotate(540, 1200, 300, 90, 500)
```

依次为：长按 600 毫秒；长按后拖动；滑动后停留 600 毫秒再松开；连续点击 2 次；沿多个位置绘制线条；双指间距由 200 扩大到 800，参数互换则为缩小；双指在半径 300 的圆周上旋转 90 度。

多指同步移动：hold([[300, 900], [700, 900]])，之后 move 需传入相同数量的位置。

多指分别移动：多次调用 hold，各手指独立移动、独立松开：

```
const fire = await hold(900, 1500)
const look = await hold(540, 900)
fire.stay(60000)
await look.glide([[740, 900, 300]])
await sleep(0.5)
await look.up()
await fire.cancel()
await fire.up()
```

fire.stay 前未写 await，因此不等待其完成，继续执行后续代码；该调用使手指保持按住，避免因 3 秒无动作而自动松开。如需提前松开，请先调用 cancel 再调用 up。所有手指合计最多 10 根。使用完毕必须调用 up，否则将在 3 秒后自动松开。

以下情况会自动松开：插件结束或停止、切换应用、弹出其他窗口、3 秒内无新动作、再次调用 tap 或 swipe、您触摸屏幕（使用 touch.concurrent 时除外）。松开后调用 move 将报错「手指已松开」。

仅读取画面的一部分可明显提高速度，请使用 area：

```
const cam = await watch()
const f = await cam.next()
print(await f.find("#ffffff", { area: [0, 0, 1080, 600] }))
```

## 16. 与用户同时操作

手指移动过程中，可随时停止或调整位置：

```
const h = await hold(540, 1200)
await h.glide([[540, 700, 400]])
await h.moveBy(12, 0, 30)
const p = await h.cancel()
print(p.x, p.y)
await h.up()
```

moveBy 在 30 毫秒内将手指右移 12，未完成的路线同步平移，不会作废。前两个数为负时表示向左、向上；时长范围 8 到 2000 毫秒，默认 30。cancel 使手指立即停在原地并保持按住，返回停止位置。

如需获知用户按下和松开的时间，使用 touch.observe。请先在「设置」中开启「屏幕」：

```
const t = await touch.observe([0, 1200, 1080, 2400])
while (true) {
  const e = await t.next()
  print(e.kind, e.x, e.y, e.timestamp)
}
```

方括号内依次为左、上、右、下，省略时为整个屏幕。e.kind 为 "down"（按下）或 "up"（松开），e.id 用于区分不同手指。仅统计用户的手指，不含插件操作。也可使用 t.on("down", f)，每次按下时执行 f；t.pressed 表示当前是否按住；await t.stop() 停止监听，此时仍在等待的 await t.next() 返回 null，停止后再次调用也返回 null。

如需插件与用户同时触摸屏幕，使用 touch.concurrent：

```
const both = await touch.concurrent()
const h = await hold(300, 1800)
await h.stay(3000)
await h.up()
await both.stop()
```

开启后，用户触摸屏幕不会使插件的手指松开，插件操作也不会中断用户操作。期间用户的触摸由 FDS 转发给应用；插件停止或 FDS 退出后，触摸屏立即恢复由系统接管。开启时用户的手指需离开屏幕。

使用 timestamp 计算画面延迟。画面、手指和 touch 使用同一时钟，单位毫秒：

```
const cam = await watch()
const h = await hold(540, 1200)
const f = await cam.next()
print("隔了 " + (f.timestamp - h.timestamp) + " 毫秒")
```

f.timestamp 为该帧的拍摄时刻，h.timestamp 为上一个动作的完成时刻，await touch.now() 为当前时刻。

如需确认本机是否支持，请先查询：

```
const c = await touch.capabilities()
if (!c.concurrent) print("现在不能一起操作：" + c.reason)
```

c.observe 和 c.concurrent 表示是否可用；c.reason 为不可用的原因；c.protocol 为触摸屏协议，"B" 或 "A"；c.maxFingers 为最多支持的手指数，0 表示手机未标明；c.tracking 为手指的区分方式，"id" 依据编号，"position" 依据位置；c.device 为触摸屏名称。该查询无需权限，也不读取手指位置。concurrent 为 true 仅表示未发现已知限制，系统是否允许需在实际开启时确定。

touch.observe 和 touch.concurrent 需要安卓 12 或以上版本，并需先启动 FDS 内置的高级权限服务（「我的 → 右上角齿轮 → 工具与扩展 → 高级权限」）。用户输入文字、锁屏、处于 FDS 或受保护的应用时，touch.observe 不返回任何内容。

## 17. 处理像素

以上方法无法满足需求时，可获取像素自行计算。每个点包含红、绿、蓝、透明度四个数值，范围 0 到 255：

```
const cam = await watch()
const f = await cam.next()
const p = await f.pixels({ area: [0, 0, 400, 400], width: 100, height: 100 })
let sum = 0
for (let i = 0; i < p.data.length; i += 4) sum += p.data[i]
print("平均红色 " + Math.round(sum / (p.width * p.height)))
```

width 和 height 为缩放后的尺寸，数值越小速度越快。

f.changed(之前的画面) 返回变化比例，0 表示未变化，1 表示全部变化。

插件保留最近 4 帧，更早的帧自动释放。如需保留，请先用 cut 截取；使用完毕后调用 drop() 释放。

f.age 为该帧从产生到返回的毫秒数，可用于衡量延迟。

### 批量计算多个区域

需要处理十几个或几十个区域时，逐个获取像素速度较慢。使用 vision.batch 可一次提交全部计算，FDS 在同一帧上完成后仅返回数值：

```
const batch = await vision.batch()
const cam = await watch({ scale: 2 })
const f = await cam.next()
const r = await batch.run(f, [
  { key: "red", op: "find", color: "#ac4040", near: 46, min: 14 },
  { key: "bar", op: "ratio", area: [100, 40, 500, 80], width: 48, height: 8, low: [150, 0, 0], high: [255, 115, 125] }
])
print("红色有 " + r.results[0].hits.length + " 块")
print("血条剩 " + Math.round(r.results[1].ratio * 100) + "%")
await cam.stop()
await batch.close()
```

每项必须包含 key（自定义名称，由字母和数字组成）和 op，area 为屏幕上的整数位置。结果按提交顺序排列。op 有四种：

- find：与 f.find 相同，查找色块，返回 hits。省略 area 时为整个画面。
- ratio：缩放为 width × height 个点后，统计红、绿、蓝均在 low 到 high 之间的点，返回 count、total、ratio。
- columns：同样先缩放，统计每列中亮度高于 threshold 的点，返回 counts 和 total。亮度取红、绿、蓝中的最小值。
- ncc：与已登记的小模板比较，返回每个模板的最佳匹配位置：matches 中的 score（1 表示完全一致）和 box。无匹配时两者均为 null。

模板在开启时登记，data 为按行排列的数值：

```
const batch = await vision.batch({ templates: [{ key: "a", width: 3, height: 2, data: [0, 9, 0, 9, 9, 9] }] })
const r = await batch.run(f, [{ key: "p1", op: "ncc", area: [100, 100, 196, 156], width: 48, height: 28, templates: ["a"] }])
```

每批最多 64 项，合计最多 262144 个点；最多登记 16 个模板。仅支持由 cam.next() 新取得的画面。

出错时 e.code 说明错误类型：EXPIRED 为该帧已过期，CONTEXT 为应用已切换或屏幕已旋转，这两种情况重新获取一帧即可；BUSY 为上一批尚未完成；ARG 为参数有误；LIMIT 为超出数量限制。

f.bounds 为该帧在屏幕上的范围，f.epoch 为画面编号，切换应用、旋转屏幕或重新开始读取时会变化。r.ageMs 为计算完成时该帧已经过的时间。await vision.info() 可查询支持的功能和上限。

## 18. 使用模型识别

颜色和图案无法识别的目标，可使用训练好的小模型。模型在本机运行，不联网。多数插件无需使用本节内容。

准备工作：

1. 在「设置」中开启「本地模型」。
2. 首次点击「运行」时，按提示下载「模型运行模块」。该模块为独立安装包，约 17 MB，不使用时可卸载。在本机训练模型同样需要该模块。
3. 将 .onnx 格式的模型文件放入手机的下载文件夹。FDS 不附带模型，其他工具训练的模型通常可导出为该格式。

查看模型的输入和输出：

```
const m = await model("/sdcard/Download/模型.onnx")
print(m.inputs)
print(m.outputs)
```

name 为名称，shape 为形状。1, 3, 320, 320 表示一张图片、三个颜色通道、宽高均为 320。-1 表示尺寸不固定。

传入画面后，FDS 自动缩放并排列颜色通道：

```
const m = await model("/sdcard/Download/模型.onnx")
const cam = await watch()
const f = await cam.next()
const out = await m.run(f, { range: [0, 1] })
print(Object.keys(out))
```

不同模型训练时的图片处理方式不同，需与训练时保持一致才能得到正确结果。可设置：

- range: [0, 1]：颜色数值范围，默认 0 到 1，部分模型为 [-1, 1] 或 [0, 255]。
- order: "bgr"：蓝色在前。默认红色在前。
- mean 和 std：各包含三个数，先减去 mean，再除以 std。
- area: [左, 上, 右, 下]：仅使用画面的一部分。
- width 和 height：模型尺寸不固定时，指定缩放后的尺寸。

缩放时不保持宽高比。模型输入为正方形时，建议用 area 截取正方形区域。

结果按输出名称存放，每项包含 shape（形状）和 data（数值数组）。以下代码查找最高分：

```
const m = await model("/sdcard/Download/模型.onnx")
const out = await m.run(await picture("/sdcard/Pictures/图.png"))
const d = out[m.outputs[0].name].data
let best = 0
for (let i = 1; i < d.length; i++) if (d[i] > d[best]) best = i
print("第 " + best + " 类，分数 " + d[best])
```

输入不是图片时，直接传入数值：

```
const m = await model("/sdcard/Download/模型.onnx")
const out = await m.run([0.5, 1, 2])
```

有多个输入时请写明名称：m.run({ 名称: 画面, 另一名称: [1, 2] })。无法推断形状时，请写为 { data: [1, 2], shape: [1, 2] }。

int64 类型的数值超出 9007199254740991 时，请写成 BigInt，例如 9007199254740993n；读取结果包含此类数值时，data 同样以 BigInt 返回。

模型仅需加载一次，请放在循环外。最多同时开启 4 个，使用完毕后调用 await m.close()。

### 目标检测

目标检测模型（如 YOLO）返回大量数值，解析较为复杂。使用 m.detect 可直接得到屏幕上的检测框：

```
const m = await model("/sdcard/Download/my-yolo.onnx")
const cam = await watch()
const f = await cam.next()
const d = await m.detect(f)
for (const t of d.items) print("第 " + t.classId + " 类", t.x, t.y, t.score)
```

每个检测框包含 x 和 y（中心位置，可直接传给 tap）、box（[左, 上, 右, 下]）、classId（类别编号，从 0 开始）、score（置信度，0 到 1）。结果按置信度从高到低排列，并已去除重复框。画面等比缩放后补边，不会变形。未检测到目标时 items 为空。

常用参数，均可省略：

- threshold: 0.35：忽略低于该分数的结果。
- area: [左, 上, 右, 下]：仅检测该区域。目标较小时，缩小检测区域可提高准确率。
- limit: 64：结果数量上限。
- iou: 0.5：两个框的重叠比例达到该值时视为同一目标。

以下参数需与模型导出时一致，使用 FDS 训练包训练的模型均无需填写：head 为 "class"（默认）、"objectness"（旧版 YOLOv5）或 "xyxy"（导出时已去重）；units 为 "pixel"（默认）或 "normalized"；layout 为 "BCN" 或 "BNC"；此外还有 classes、output、order、range、pad。填写有误时，错误信息会包含模型的实际形状。

### 目标跟踪

各帧的检测框彼此独立。使用 vision.tracker 可关联不同帧，同一目标保持相同编号，并可获知移动方向：

```
const m = await model("/sdcard/Download/my-yolo.onnx")
const cam = await watch()
const tr = await vision.tracker()
while (true) {
  const f = await cam.next()
  if (f.still) continue
  const r = await tr.update(f, await m.detect(f))
  for (const t of r.tracks) print(t.id, t.state, t.x, t.y, t.vx, t.vy)
}
```

- state 为 "observed"（当前帧检测到）或 "coasting"（被遮挡，位置为推算值）。
- vx、vy：每秒移动的像素数。写为 tr.update(f, d, { predictMs: 100 }) 时，predictedCenter 为 100 毫秒后的预测位置。
- 画面整体移动时，用 shift: [横, 竖] 指定背景位移，可由下文的 vision.motion 计算。
- vision.tracker({ matchPx: 60, maxLostMs: 280 })：分别为单帧内视为同一目标的最大位移，以及目标消失后的保留时长。

无需模型也可使用：f.find 找到的色块可直接传入，例如 tr.update(f, await f.find("#ff3b30"))。

### 计算画面位移

通过比较前后两帧，计算滑动后画面的位移：

```
const cam = await watch()
const a = await cam.next()
const old = await a.cut([0, 0, a.width, a.height])
await swipe(540, 1200, 640, 1200, 100)
await sleep(0.3)
const m = await vision.motion(old, await cam.next())
if (m.found) print("往右 " + m.dx + "，往下 " + m.dy)
await old.drop()
```

- dx、dy 为画面内容向右、向下移动的屏幕像素数，可包含小数；向左、向上为负数。
- score 为支持该结果的区域比例，0 到 1。低于 0.3 时 found 为 false，请勿使用该结果。
- others 为其他可能的位移，适用于部分内容移动、部分内容静止的情况。
- 固定按钮、小地图占用区域较大时，写 { skip: [[左, 上, 右, 下], …] } 将其排除；仅比较某一区域时写 { area: [左, 上, 右, 下] }。
- 建议多次测量并取中间值。画面缩放或旋转时结果不准确。
- 较早的一帧需先用 cut 截取，画面仅保留最近几帧。

### 训练自定义模型

分为三步：采集图片、训练、使用。图片和训练均在本机，不联网。

第一步，采集图片。读取屏幕的同时保存，标注框写在第二个参数：

```
const set = await vision.dataset("/sdcard/Download/我的训练图", { classes: ["红块", "蓝块"] })
const cam = await watch()
for (let i = 0; i < 300; i++) {
  const f = await cam.next()
  const red = await f.find("#ff3b30", { min: 400 })
  const blue = await f.find("#007aff", { min: 400 })
  await set.add(f, [...red.map(t => ({ ...t, name: "红块" })), ...blue.map(t => ({ ...t, name: "蓝块" }))])
  await sleep(0.5)
}
print("攒了 " + set.count + " 张")
```

- 每个标注框包含 box 或 left、top、right、bottom，以及 name（类别）。仅有一个类别时可省略 name。
- 标注框可来自 f.find、f.match、已有模型的 m.detect，或手动框选（见下文）。标注错误会影响模型效果。
- 图片中没有目标时，写 set.add(f, [])。加入此类图片可减少误检。
- 请间隔一段时间保存，避免连续保存相似图片。每个类别建议采集数百张，覆盖不同亮度和大小。
- 同一文件夹可继续采集，最多 5000 张。classes 的顺序不能更改，新类别请添加在末尾。

颜色和图案均无法识别的目标，可手动框选。画面暂停后，拖动添加框，点击已有的框可移除：

```
const names = ["猫", "狗"]
const set = await vision.dataset("/sdcard/Download/我的训练图", { classes: names })
const cam = await watch()
for (let i = 0; i < 20; i++) {
  await sleep(3)
  const f = await cam.next()
  const boxes = await f.mark(names)
  if (boxes) await set.add(f, boxes)
}
```

点击「跳过这张」返回 null。可先由模型检测，再仅修正错误的框，以提高效率：f.mark(names, { boxes: 已有的框 })。框选期间，AI 和插件均无法操作屏幕。

采集完成后请逐张检查，修正或移除错误的图片：

```
const names = ["猫", "狗"]
const set = await vision.dataset("/sdcard/Download/我的训练图", { classes: names })
for (const t of await set.list()) {
  const one = await set.read(t.number)
  const boxes = await one.picture.mark(names, { boxes: one.boxes })
  if (boxes) await set.fix(one, boxes)
  else await set.remove(t.number)
  await one.picture.drop()
}
```

在以上代码中，点击「跳过这张」表示移除该图片。移除的图片会移至文件夹内的 removed，不参与打包，也不会被删除。

第二步，训练：

```
const set = await vision.dataset("/sdcard/Download/我的训练图", { classes: ["红块", "蓝块"] })
const r = await set.train()
print("认对 " + r.hit + " / " + r.all + "，多认 " + r.extra + " 个")
print("模型在 " + r.path)
```

第三步，使用：

```
const m = await model("/sdcard/Download/我的训练图/model-1.onnx")
const cam = await watch()
const d = await m.detect(await cam.next())
print(d.items)
```

训练说明：

- 需安装「模型运行模块」1.1.0 或以上版本，可在插件页下载和更新。
- 训练时长取决于手机性能和图片数量，通常为几分钟到十几分钟。训练期间手机会发热，建议连接电源。息屏后训练继续，手机温度过高时自动暂停降温。
- FDS 每 50 张图片保留 10 张用于检验，不参与训练：hit 为正确识别数，all 为总数，extra 为误检数。正确识别较少时请增加图片，误检较多时请增加没有目标的图片。
- 每次训练结果保存为新文件 model-1.onnx、model-2.onnx 等，不覆盖已有文件。
- 可设置：size: 640 为输入图片尺寸，范围 256 到 960，目标较小时增大，需要提速时减小；steps 为训练步数；minutes: 5 为最长训练分钟数，到时使用当前结果。
- 自定义进度显示：set.train({ on: p => print(p.percent + "%，剩余 " + p.left + " 秒") })。

该模型的体积约为 YOLO 的二十几分之一，适用于类别较少、外观固定的目标，例如图标、按钮和固定角色。外观变化较大的目标（如照片中的动物）建议使用下文的 YOLO。

训练更大的模型：const p = await set.pack() 将图片打包为训练包 fds-yolo.zip，上传到 Kaggle，使用其免费显卡运行包内的 train.py，可在手机浏览器中完成，步骤见包内的「说明.txt」。训练得到的 my-yolo.onnx 放回手机后，同样使用 m.detect。

需在「设置」中开启「屏幕」和「手机文件」，使用模型时还需开启「本地模型」。图片为屏幕画面，保存在手机的下载文件夹中。上传训练包前，请确认其中不含隐私内容。「撤回」不会删除这些图片，不需要时请自行删除文件夹。

在本机训练的模型归您所有，可自由使用。训练包中的 Ultralytics YOLO 采用 AGPL-3.0 许可，使用其训练的模型公开发布或商用前，请先查阅许可要求。

### 切换计算方式

如需提高速度，可尝试其他计算方式：model("位置", { use: "xnnpack" }) 或 { use: "nnapi" }，后者使用手机的 AI 芯片。实际速度取决于手机和模型，部分模型切换后可能变慢。

## 19. 保存数据

插件每次运行均重新开始。如需保存设置、最佳成绩等数据，请使用 store：

```
const best = await store.get("最好成绩", 0)
print("上次最好是 " + best)
const now = Number(await input("这次多少分？"))
if (now > best) await store.set("最好成绩", now)
```

- await store.get("名称", 默认值)：读取。
- await store.set("名称", 值)：保存，支持数字、文字和清单。
- await store.remove("名称")：移除。await store.keys()：列出全部名称。

无需权限，数据仅该插件可见。更新插件时保留，删除插件时一并删除，分享时不包含。合计上限 25 万字，较大的内容请用 fds file write 保存为文件。请勿保存密码。

## 20. 打包、导入和分享

一套内容通常包含模型、图片、设置等多个文件。请先在「设置」中开启「手机文件」。

打包为压缩包，可包含文件、整个文件夹或直接写入的文字：

```
const r = await file.zip("/sdcard/Download/我的方案.zip", [
  "/sdcard/Download/图标.onnx",
  "/sdcard/Pictures/图标",
  { name: "设置.json", text: { 速度: 5 } }
])
print("存在 " + r.path + "，一共 " + r.count + " 个文件")
```

由用户选择压缩包并导入：

```
const zip = await file.pick("zip")
if (zip) {
  const r = await file.unzip(zip, "/sdcard/Download/方案")
  print("解到了 " + r.path)
  const set = r.files.find(f => f.name === "设置.json")
  if (set) print(JSON.parse(await file.text(set)).速度)
}
```

- file.zip(保存位置, 内容)：返回 { path, size, count }。已有同名文件时自动命名为「我的方案 (1).zip」，不覆盖原文件。如需更改包内名称，写 { path: "位置", name: "新名称" }。
- file.unzip(压缩包, 目标文件夹)：在目标文件夹中新建文件夹并解压，返回 { path, count, files }，files 中每项包含 name、path、size。不改动已有文件。
- file.pick("image")：打开系统选择器，由用户选择。也可使用 "model"（.onnx）、"zip"、"any"。限定类型时写 file.pick({ type: [".json", ".txt"] })。选择多个时写 file.pick({ type: "image", many: true })，返回清单，最多 20 个。
- 用户未选择时返回 null；设置 many 时返回空清单。
- 所选文件可直接使用：await picture(p)、await model(p)、await file.unzip(p, …)、await p.text()。仅在本次运行中有效，如需再次使用，请调用 await p.save("/sdcard/Download/方案")，返回保存位置。
- file.text(位置)：读取文本文件，最多 20 万字。
- file.share("位置")：打开系统分享面板，分享多个文件时传入清单。分享对象和发送由用户确认。需在「设置」中另行开启「更多能力」。

由用户选择的文件不再弹窗确认。读写手机中的文件按该插件的信任级别处理。选择文件期间，智能体和插件均无法点击屏幕。

压缩包最多包含 5000 个文件，大小上限 2 GB。不支持设有密码的压缩包。仅提取压缩包中的文件，不运行其中的代码。

## 21. 自定义界面

通过「浮窗」运行的插件可在浮窗中显示按钮、开关和滑块，无需反复弹窗提问：

```
const ui = await panel([
  { type: "text", id: "state", text: "还没开始", size: "big" },
  { type: "slider", id: "speed", text: "速度", min: 1, max: 10, value: 5 },
  { type: "row", items: [
    { type: "button", id: "go", text: "开始", main: true },
    { type: "button", id: "quit", text: "结束" }
  ] }
])
let on = false
ui.on("go", () => {
  on = !on
  ui.set("go", on ? "暂停" : "开始")
})
ui.on("quit", () => ui.close())
let n = 0
while (!ui.shut) {
  if (on) ui.set("state", "第 " + (++n) + " 次，速度 " + ui.value("speed"))
  await sleep(0.5)
}
```

支持的元素：

- text：文字。size: "big" 为大号文字，color: "#ff3b30" 设置颜色。
- button：按钮。main: true 为实心样式。
- switch：开关，value 为 true 或 false。
- slider：滑块，需设置 min、max，可设置 step（步长）。写入的值自动对齐到最近的一格，且不超出范围；ui.value 返回对齐后的值。
- choice：单选，options 包含 2 到 8 个选项。
- row：将最多 4 个元素排成一行，不支持滑块和单选。

除 text 和 row 外，每个元素必须设置 id。界面开启期间插件持续运行，调用 ui.close() 后结束。

- ui.on("id", 函数)：用户操作该元素时执行，函数参数为当前值。
- ui.on("id", "down", 函数) 和 ui.on("id", "up", 函数)：仅用于按钮，分别在按下和松开时执行。手指移出按钮或浮窗收起也视为松开，因此每次按下后必有一次松开。
- ui.value("id")：获取当前值。
- ui.set("id", 新的文字或值)：更新内容。写 { text: "请稍等", off: true } 可同时更新多项，off 表示禁用。
- await ui.next()：等待用户操作，返回 { id, value }。仅包含未设置 ui.on 的元素，按钮已设置按下或松开时也不包含在内。界面关闭或被替换后返回 null。
- 再次调用 panel([…]) 将替换为新的界面。

按住按钮时持续按住屏幕上的指定位置，松开后停止：

```
const ui = await panel([{ type: "button", id: "fire", text: "按住", main: true }])
await touch.concurrent()
let h = null
ui.on("fire", "down", async () => {
  h = await hold(900, 1500)
  h.stay(60000)
})
ui.on("fire", "up", async () => {
  if (h) { await h.cancel(); await h.up() }
  h = null
})
```

同一按钮的「松开」函数在「按下」函数完成后才执行，因此其中的 h.stay 不要写 await。您触摸浮窗时，安卓系统会取消插件的手指操作，需先调用 touch.concurrent() 才能同时按住。

界面仅响应您的触摸，智能体无法点击。显示界面时，print 的内容不在浮窗中显示，可在插件页查看。

## 22. 使用 FDS 的其他工具

命令未覆盖的能力可直接调用工具。请先在「设置」中开启「更多能力」，再查询可用工具：

```
for (const t of await fds.tools("剪贴板")) print(t.id, t.about)
```

使用工具的 id 调用，参数写在后面：

```
const r = await fds.tool("clipboard.read")
print(r)
await fds.tool("clipboard.write", { text: "你好" })
```

是否允许执行由您为该插件设置的信任级别决定，需要确认的操作仍会弹窗。t.args 为工具参数，t.open 为 false 表示尚未在「设置」中开启。

## 23. 自动启动

在插件页的「使用」中点击「自动启动」并选择应用。打开所选应用时插件自动启动，离开时停止。该项仅可由您设置，分享时不包含。

## 24. 允许 AI 运行

在插件页的「使用」中开启「允许 AI 运行」。之后在 FDS 对话中输入「运行」加插件名称，手机中的智能体将启动该插件并返回结果。

- 智能体获取的结果为 print 输出的文字。建议在末尾输出一句话，说明执行结果。
- 输出较长时，仅提供最后 60 行。
- 请在简介中写明插件的用途，便于智能体判断使用时机。
- 插件使用自身权限，需要确认的操作仍会询问。启动插件的智能体被禁止执行的操作，插件同样无法执行。
- 该项仅可由您开启，默认关闭，分享时不包含。

## 25. 为 AI 提供工具

上一节由 AI 运行整个插件。也可将插件中的某项功能声明为工具，由 AI 自行决定使用时机、填写参数并取得结果。

```
tool("count_files", {
  about: "数一个文件夹里有多少个文件",
  args: { folder: "文件夹的位置，如 /sdcard/Download" }
}, async a => {
  const list = await fds.json("file ls " + quote(a.folder))
  return { count: list.filter(f => !f.dir).length }
})
```

开启「允许 AI 运行」后，在对话中输入「下载文件夹里有多少文件」，智能体即可使用该工具。

- 名称仅支持小写英文字母、数字和下划线。about 使用中文说明用途和使用时机，供 AI 选择。
- args 中每项写一句说明，表示必填的文字参数。其他类型写为 { about: "说明", type: "integer", optional: true }。type 可为 string 文字、number 数字、integer 整数、boolean 是或否、object 对象、array 文字清单。写 options: ["甲", "乙"] 时仅可从中选择。
- 函数返回值提供给 AI，支持文字、数字和清单。执行失败时使用 throw new Error("原因")，AI 可获知原因。
- tool(…) 须写在代码开头，位于第一个 await 之前。每个插件最多 20 个。
- AI 每次使用时代码均重新运行，变量不保留，需要保留的数据请使用 store。
- 您点击「运行」时，工具不会执行。仅在手动运行时执行的代码，请写在 if (!tool.called) { … } 中。
- 可在插件页「使用」中的「提供给 AI 的工具」检查声明是否正确。

也可在对话中输入「做一个工具，用来……」，由智能体编写。完成后弹窗说明其可申请的权限和可访问的网站，经您同意后保留。初始级别为每一步均需确认，之后可在「信任级别」中调整。

已有的 MCP 服务无需编写插件：在「插件与扩展 → 外部服务」中填写地址后，AI 可直接使用其工具。

## 26. 接口一览

- tool("名称", { about, args }, async a => 结果)：为 AI 声明工具；tool.called：AI 本次使用的工具名称，手动运行时为 null。
- print(内容)：显示内容，多项用逗号分隔。
- await fds("命令")：执行命令，返回文字。
- await fds.json("命令")：执行命令，返回清单。
- await input("问题")：弹窗提问。添加 ["选项1", "选项2"] 时为选择题。
- await sleep(秒)：等待指定秒数。
- quote(文字)：为命令中的名称添加引号。
- await screen.size()：屏幕宽高，返回 { width, height }。无需权限。
- await watch()：开始读取画面。可写 watch({ scale: 1 })，数字为缩小倍数，1 最清晰，速度也最慢。
- await cam.next()：最新一帧；await cam.stop()：停止读取。
- 画面和图片均支持：color、find、match、cut、changed、pixels、save、drop，调用时需加 await。
- const b = await vision.batch()：准备批量计算；await b.run(画面, [{ key, op, … }])；await b.close()；await vision.info()：查询支持的功能。
- await picture("位置")：读取图片。
- await tap(x, y)：点击。
- await swipe(x1, y1, x2, y2, 毫秒)：滑动，毫秒可省略。
- const h = await hold(x, y)：按住；h.move(x, y, 毫秒)、h.stay(毫秒)、h.path(位置清单, 毫秒)、h.glide([[x, y, 毫秒], …]) 移动时不阻塞、h.up()。可同时使用多个 hold，合计最多 10 根手指。
- await h.cancel()：立即停在原地；await h.moveBy(横, 竖, 毫秒)：平移；h.timestamp、f.timestamp：发生时刻。
- const t = await touch.observe([左, 上, 右, 下])：监听用户的手指；await t.next()、t.on("down", f)、t.on("up", f)、t.pressed、t.stop()。
- const both = await touch.concurrent()：与用户同时操作；await both.stop()；await touch.now()：当前时刻。
- await touch.capabilities()：查询本机触摸屏的支持情况，不可用时提供 reason。无需权限。
- press(x, y, 毫秒) 长按；taps(x, y, 次数, 间隔) 连续点击；drag(x1, y1, x2, y2, 毫秒, 长按时长) 拖动。
- swipeHold(x1, y1, x2, y2, 毫秒, 停留时长)；draw(位置清单, 毫秒)；pinch(x, y, 起始间距, 结束间距, 毫秒)；rotate(x, y, 半径, 角度, 毫秒)。调用时需加 await。
- await model("位置")：加载模型；await m.run(画面)：运行；await m.close()：关闭。
- await m.detect(画面)：检测目标，返回 items，每项包含 x、y、box、classId、score。
- const tr = await vision.tracker()：跨帧跟踪目标；await tr.update(画面, 检测结果)；await tr.reset()；await tr.close()。
- await vision.motion(旧画面, 新画面, { area, skip })：计算画面位移，返回 { found, dx, dy, score, others }。
- const set = await vision.dataset("文件夹", { classes: ["名称"] })：采集训练图片；await set.add(画面, [{ box, name }])；await set.train()，返回 { path, hit, all, extra, … }；await set.pack()；set.count。
- await set.list()；await set.read(序号)，返回 { number, picture, boxes }；await set.fix(已读取的图片, 新的框)；await set.remove(序号)。
- await f.mark(["名称"], { boxes })：由您在该帧上手动框选，返回框的清单，跳过时为 null。
- await file.zip(保存位置, 内容)；await file.unzip(压缩包, 文件夹)；await file.pick("image")；await p.save(文件夹)；await file.text(位置)；await file.share(位置)。
- await store.get("名称", 默认值)、store.set("名称", 值)、store.remove("名称")、store.keys()：数据在下次运行时保留。
- const ui = await panel([…])：在浮窗中显示界面；ui.on("id", 函数)、ui.on("id", "down" 或 "up", 函数)、ui.value、ui.set、await ui.next()、ui.close()。
- await fds.tools("词")：查询工具；await fds.tool("工具", { 参数 })：使用工具。

其余均为标准 JavaScript，可参考通用教程。不支持：网页专用对象（document、window）、fetch、setTimeout、import。

## 27. 使用限制

- 付款、银行类应用、密码和验证码。
- 读取或点击微信、淘宝等公开声明不接受 AI 操作的应用。此类应用默认列入全局禁令，需由用户解除。
- 修改 FDS 自身的设置和权限。
- 自行决定启动时间：仅在您点击「运行」、设置「自动启动」，或开启「允许 AI 运行」并由智能体启动时运行。
- 指派其他智能体、预约任务、控制您的其他手机，或为自身申请权限。
- 使用未申请的权限，或访问未填写的网站。
