# FDS 插件说明书

插件是一段 JavaScript 代码，在手机上写，在手机上跑。不用电脑，也不用先学完 JavaScript，照着下面一节一节试就行。

## 1. 第一行代码

在「我的」里打开「插件与扩展」，点「写一个插件」，在代码框里输入：

```
print("你好")
```

点「运行」，会转到「使用」这一页，「输出」里出现「你好」。要接着改，点「代码」。

插件要操作别的应用时，点「浮窗」：FDS 会退到后面，屏幕上留下一个小窗。打开那个应用，点小窗里的「运行」，它会收成一个小圆钮。点圆钮展开，能停止、重新运行、看输出、换插件；拖动可以换位置，拖到屏幕下面的「拖到这里关闭」就关掉，正在运行的插件也会停下。圆钮别放在插件要点的地方，否则那一下会被挡住。

最多可以同时运行 4 个插件，展开后能看到每一个，单独停止。一起运行时：

- 看屏幕、算模型、读写文件可以同时进行，各用各的。
- 点、滑、按住、打开应用，同一时间只让一个插件或智能体做，其余的排队等。等了 15 秒还没轮到，那一步会报错，不算做过。你的插件按着手指不松开时，别的插件就点不了屏幕。
- 「和用户一起操作」（touch.concurrent、touch.observe）同时只能给一个插件用，训练模型也是。

print 的意思是「显示」。括号里放要显示的东西，文字要用英文引号包起来。

## 2. 符号要用英文的

代码里的引号、括号、逗号都要用英文的。中文输入法打出来的看着一样，代码不认。

输入框上面那排按键打出来的都是英文符号。打错了也没关系，运行时会告诉你是第几行，还可以点一下全部换掉。

引号里面是给人看的文字，用什么符号都行。

## 3. 让手机做事

fds 后面写一条命令，手机就会照做。先去「设置」里打开「手机文件」，再运行：

```
const list = await fds("file ls /sdcard/Download")
print(list)
```

这两行的意思是：列出下载文件夹里的东西，把结果起名叫 list，再显示出来。

- const 是「起个名字」，以后写这个名字就代表那个结果。
- await 是「等它做完」。每次用 fds 都要写，不写就拿不到结果。

第一次做某件事时会弹窗问你，点「允许」它才继续。

## 4. 命令怎么写

常用的命令：

```
file ls /sdcard/Download          看文件夹里有什么
file find /sdcard 发票             按名字找文件
file cat /sdcard/Download/a.txt   读文件
file mkdir /sdcard/Download/新的   新建文件夹
file mv 来源 目标                  移动或改名
file rm 文件                       移进回收站
app open 计算器                    打开应用
screen read                       看屏幕上有什么
screen tap 确定                    点屏幕上的「确定」
web get https://example.com       读网页
undo                              看最近的改动，加编号就撤回
```

想看全部命令，运行这一行：

```
print(await fds("help"))
```

想看某一条的详细写法：

```
print(await fds("file mv --help"))
```

## 5. 把名字拼进命令

文件名每次不一样时，用加号拼起来。名字里可能有空格，所以用 quote 包一下：

```
const name = "我的 笔记.txt"
print(await fds("file cat " + quote("/sdcard/Download/" + name)))
```

## 6. 问用户

input 会弹窗问一句话，等你回答：

```
const name = await input("要找什么文件？")
print(await fds("file find /sdcard " + quote(name)))
```

也可以给几个选项让人点，最多 4 个：

```
const pick = await input("放到哪里？", ["图片", "文档", "不动"])
print("你选了 " + pick)
```

## 7. 如果……就……

```
const pick = await input("要继续吗？", ["继续", "算了"])
if (pick === "继续") {
  print("好，继续")
} else {
  print("那就不做了")
}
```

比较两个东西是不是一样，用三个等号。

## 8. 一个一个处理

fds.json 会把结果变成一份清单，每一项都有 name（名字）、path（位置）、dir（是不是文件夹）、bytes（大小）。

```
const list = await fds.json("file ls /sdcard/Download")
for (const f of list) {
  if (f.name.endsWith(".txt")) {
    print(f.name + "，" + f.bytes + " 字节")
  }
}
```

for 的意思是「清单里的每一项都做一遍」。endsWith 是「以……结尾」。

能用 fds.json 的有：file ls、file find、file cat、app list、screen read、screen ocr。file cat 得到 text（这一段的内容）和 next（还没读完时，下一段从第几个字开始）；screen ocr 每一项有 text、x、y。

## 9. 出错了怎么办

一条命令没做成，插件会停在那一行，并写明原因。不想停下来，就用 try 包住：

```
try {
  await fds("file cat /sdcard/Download/没有这个.txt")
} catch (e) {
  print("没读到：" + e.message)
}
```

常见的报错：

- 「没有叫某某的东西」：名字拼错了，或者文字忘了加引号。
- 「少了右括号」：数一数左右括号是不是一样多。
- 「代码没写完」：最后少了 } 或 )。
- 「这里少了 await」：在 fds 前面补上 await。
- 「没有申请某某权限」：去「设置」里打开它。

## 10. 等一等

打开应用、换页面都要时间。sleep 是等几秒，screen wait 是等到某段文字出现：

```
await fds("app open 设置")
await sleep(1)
print(await fds("screen read"))
```

## 11. 联网

先在「设置」的「联网的网站」里写上要访问的网站，例如 example.com，再运行：

```
print(await fds("web get https://example.com"))
```

没写上的网站访问不了。网站给的是 JSON 时，用 JSON.parse 变成清单。

## 12. 停下来

运行时点「停止」会马上停。写了停不下来的循环也没关系，照样能停。

改过的文件都有备份，可以在「撤回改动与备份」里撤回。

## 13. 给别人用

在「设置」里写好名字和一句说明，点「发给别人」，会做成一个 .fdsmod 文件。对方在「插件与扩展」里点「导入」就能装。

对方会看到：未经审核、你的指纹、它申请的权限，还能看到全部代码。

每次分享，版本号会自动加一。对方装过旧的，导入新的就是更新。

代码里不要写密码和密钥，别人看得到。

## 14. 连续看画面

screen read 只能读文字，而且每次都要等。要看颜色、图案，或者画面一直在变，用 watch。先在「设置」里打开「屏幕」，再运行：

```
const cam = await watch()
while (true) {
  const f = await cam.next()
  print(f.width + " x " + f.height)
}
```

watch 会弹出系统的「共享屏幕」窗口，选「共享一个应用」最稳妥：别的应用和通知都不会被拍进去。

不想每次都点，可以关掉两个弹窗：
- 系统的窗口：在插件的「使用」页打开「直接看屏幕」。要先启动高级权限。
- FDS 的窗口：在「使用」页点「信任级别」，选 G 级，再把要看的应用加进名单。

cam.next() 等到画面有变化就给你最新的一帧。画面一秒没动，会把同一帧再给一次，这时 f.still 是 true。

画面只在内存里，不会存成文件（除非插件用 save 或 vision.dataset 存，那要你同意）。切到 FDS、系统设置、银行类应用，或者拉下通知栏时，插件会等着，切回来接着给。

## 15. 在画面里找东西

坐标都是屏幕上的位置，左上角是 0, 0。屏幕有多大用 screen.size() 问，不用先开始看屏幕，也不用任何权限；转屏以后再问一次，宽和高会对调：

```
const { width, height } = await screen.size()
print(width + " x " + height)
```

某一点是什么颜色：

```
const cam = await watch()
const f = await cam.next()
print(await f.color(500, 800))
```

找一种颜色的色块，从大到小排。near 是允许差多少，数字越大越宽松；min 是最小多大，用来去掉杂点：

```
const cam = await watch()
const f = await cam.next()
const list = await f.find("#ff3b30", { near: 30, min: 200 })
for (const h of list) {
  print(h.x, h.y, h.size)
}
```

找一张图。先用 cut 从画面上剪一块，四个数字是左、上、右、下；存起来以后还能用：

```
const cam = await watch()
const f = await cam.next()
const icon = await f.cut([100, 200, 220, 320])
await icon.save("/sdcard/Pictures/图标.png")
```

以后读出来，在画面里找和它一样的地方。like 是要多像，1 是完全一样：

```
const icon = await picture("/sdcard/Pictures/图标.png")
const cam = await watch()
const f = await cam.next()
const list = await f.match(icon, { like: 0.9 })
if (list.length > 0) await tap(list[0])
```

tap 点一个位置，可以写 tap(x, y)，也可以直接给它找到的那一项。它只管点，不核对结果，所以很快。

swipe 从一个位置滑到另一个位置，也不核对结果：

```
await swipe(540, 1200, 740, 1200)
await swipe(540, 1200, 740, 1200, 40)
```

前两个数是起点，后两个数是终点。最后一个数是滑多久，单位毫秒，20 到 1500，不写是 100。数字越小越快；太小的话，有的应用可能反应不过来，自己试一个合适的。

hold 像手指一样按住不放，可以移动，再松开：

```
const h = await hold(540, 1200)
await h.move(640, 1200, 25)
await h.move(640, 1000, 25)
await h.up()
```

move 的最后一个数是移动多久，单位毫秒，8 到 10000，不写是 30。h.stay(500) 停在原地 500 毫秒；h.path([[600, 900], [700, 800]], 400) 依次经过几个位置。

一边看画面一边移动，用 glide。它收下路线就返回，手指自己走，这时可以继续拿画面：

```
const h = await hold(540, 1200)
const now = await h.glide([[640, 1200, 20], [640, 900, 260]])
const f = await cam.next()
await h.glide([[500, 900, 250]])
await h.up()
```

每个位置是横、竖、从这次调用起的毫秒数，越往后越大，最多 20 个，最长 2000。再调用一次，没走完的旧路线就作废，从手指现在的位置接着走。返回的 now 是手指此刻的 x 和 y。走完会停在最后一个位置，还按着。只能用一根手指。h.cost() 告诉你平均每一小段花了多少毫秒，觉得慢时看它。

现成的动作，做完会自己松开：

```
await press(540, 1200, 600)
await drag(540, 1200, 540, 600, 400)
await swipeHold(540, 1200, 740, 1200, 200, 600)
await taps(540, 1200, 2)
await draw([[300, 900], [500, 700], [700, 900]], 500)
await pinch(540, 1200, 200, 800, 400)
await rotate(540, 1200, 300, 90, 500)
```

从上到下是：长按 600 毫秒；长按后拖过去；滑过去后停住 600 毫秒再松开；连点 2 下；沿着几个位置画线；两根手指从相距 200 张开到 800，反过来写就是缩小；两根手指在半径 300 的圈上转 90 度。

多根手指一起走：hold([[300, 900], [700, 900]])，之后 move 也给同样多的位置。

多根手指各走各的：写几次 hold，每一个互不影响，各自移动、各自松开：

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

fire.stay 前面没写 await，所以不等它，接着往下做；它让手指一直按着，不会因为 3 秒没动作就松开。要提前松开，先 cancel 再 up。所有手指加起来最多 10 根。用完一定要 up，忘了的话它要 3 秒后才松开。

这些情况会自动松开：插件结束或停止、换了应用、弹出别的窗口、3 秒没有新动作、又调用了 tap 或 swipe、你自己碰了屏幕（用了 touch.concurrent 就不会）。松开后再 move 会报错「手指已经松开」。

只看画面的一部分会快很多，加上 area：

```
const cam = await watch()
const f = await cam.next()
print(await f.find("#ffffff", { area: [0, 0, 1080, 600] }))
```

## 16. 和真实的手指一起操作

手指正在走的时候，随时可以叫停或者挪一点：

```
const h = await hold(540, 1200)
await h.glide([[540, 700, 400]])
await h.moveBy(12, 0, 30)
const p = await h.cancel()
print(p.x, p.y)
await h.up()
```

moveBy 在 30 毫秒里把手指往右挪 12，没走完的路线跟着一起挪，不会作废。后两个数写负的就是往左、往上；毫秒 8 到 2000，不写是 30。cancel 让手指马上停在原地，还按着，返回停下的位置。

想知道用户什么时候按下、松开，用 touch.observe。先在「设置」里打开「屏幕」：

```
const t = await touch.observe([0, 1200, 1080, 2400])
while (true) {
  const e = await t.next()
  print(e.kind, e.x, e.y, e.timestamp)
}
```

方括号里是左、上、右、下，不写就是整个屏幕。e.kind 是 "down"（按下）或 "up"（松开），e.id 用来分清是哪一根手指。只算真实的手指，插件自己的不算。也可以写 t.on("down", f)，每次按下就运行 f；t.pressed 是现在有没有按着；await t.stop() 停止。

想让插件的手指和用户的手同时按在屏幕上，用 touch.concurrent：

```
const both = await touch.concurrent()
const h = await hold(300, 1800)
await h.stay(3000)
await h.up()
await both.stop()
```

打开以后，用户碰屏幕不会让插件的手指松开，插件动手也不会打断用户。这段时间用户的触摸由 FDS 转给应用；插件停止、FDS 退出，触摸屏马上还给系统。打开的那一刻用户的手要先离开屏幕。

算一算画面慢了多少，用 timestamp。画面、手指和 touch 用的是同一个钟，单位毫秒：

```
const cam = await watch()
const h = await hold(540, 1200)
const f = await cam.next()
print("隔了 " + (f.timestamp - h.timestamp) + " 毫秒")
```

f.timestamp 是这一帧拍下的时刻，h.timestamp 是上一个动作做到的时刻，await touch.now() 是现在。

不确定这台手机能不能用时，先问一声：

```
const c = await touch.capabilities()
if (!c.concurrent) print("现在不能一起操作：" + c.reason)
```

c.observe 和 c.concurrent 是能不能用；c.reason 是不能用的原因；c.protocol 是触摸屏的协议，"B" 或 "A"；c.maxFingers 是最多几根手指，0 是手机没写明；c.tracking 是怎么分清手指，"id" 靠编号，"position" 靠位置；c.device 是触摸屏的名字。不用权限，也不会读手指在哪。concurrent 为真只表示已知没有障碍，系统最后让不让，要真正打开时才知道。

touch.observe 和 touch.concurrent 要安卓 12 以上，并且先启动 FDS 自带的高级权限服务（「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限）。用户打字时、锁屏时、在 FDS 和受保护的应用里，touch.observe 什么也不给。

## 17. 自己处理像素

前面几种不够用时，可以把像素拿出来自己算。每个点四个数：红、绿、蓝、透明，从 0 到 255：

```
const cam = await watch()
const f = await cam.next()
const p = await f.pixels({ area: [0, 0, 400, 400], width: 100, height: 100 })
let sum = 0
for (let i = 0; i < p.data.length; i += 4) sum += p.data[i]
print("平均红色 " + Math.round(sum / (p.width * p.height)))
```

width 和 height 是缩到多大，越小越快。

f.changed(以前的画面) 告诉你有多少变了，0 是没变，1 是全变了。

插件会留着最近 4 帧，更早的会丢掉。要留着用，先 cut 剪下来；用完的调用 drop() 丢掉。

f.age 是这一帧从出现到你拿到，过了多少毫秒，用它看快不快。

### 一次算很多小块

要看十几块、几十块地方时，一块一块取像素很慢。用 vision.batch 一次交代清楚，FDS 在同一帧上全部算完，只把数字送回来：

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

每一项都要写 key（自己起的名字，字母和数字）和 op，area 是屏幕上的整数位置。结果按你写的顺序排。op 有四种：

- find：和 f.find 一样找色块，得到 hits。area 不写就是整个画面。
- ratio：先缩到 width × height 个点，数出红、绿、蓝都在 low 到 high 之间的点，得到 count、total、ratio。
- columns：同样先缩小，数出每一列里比 threshold 亮的点，得到 counts 和 total。亮不亮看红绿蓝里最小的那个。
- ncc：拿登记过的小模板去比，得到每个模板最像的地方：matches 里的 score（1 是一模一样）和 box。一处都比不出来时两个都是 null。

模板在打开时登记，data 是一行一行排好的数：

```
const batch = await vision.batch({ templates: [{ key: "a", width: 3, height: 2, data: [0, 9, 0, 9, 9, 9] }] })
const r = await batch.run(f, [{ key: "p1", op: "ncc", area: [100, 100, 196, 156], width: 48, height: 28, templates: ["a"] }])
```

一批最多 64 项，一共最多取 262144 个点；最多登记 16 个模板。只能用刚从 cam.next() 拿到的画面。

出错时 e.code 告诉你是哪种：EXPIRED 是这一帧太旧，CONTEXT 是画面换了应用或转了屏，这两种取新的一帧再算就行；BUSY 是上一批还没算完；ARG 是写法不对；LIMIT 是一次要得太多。

f.bounds 是这一帧在屏幕上的范围，f.epoch 是画面的号，换应用、转屏、重新开始看都会变。r.ageMs 是算完时这一帧已经过了多久。await vision.info() 能查到有哪些功能和上限。

## 18. 用模型认东西

颜色和图案认不出来的东西，可以交给一个训练好的小模型。模型在手机上算，不联网。大部分插件用不到这一节。

先准备三样：

1. 在「设置」里打开「本地模型」。
2. 第一次点「运行」时，FDS 会带你去下载「模型运行模块」。它是单独的安装包，约 17 MB，不用时可以卸载。在手机上练模型也靠它。
3. 一个 .onnx 格式的模型文件，放进手机的下载文件夹。FDS 不带模型。用别的工具训练的模型，一般都能导出成这种格式。

先看模型要什么、给什么：

```
const m = await model("/sdcard/Download/模型.onnx")
print(m.inputs)
print(m.outputs)
```

name 是名字，shape 是形状。1, 3, 320, 320 的意思是：一张图，三种颜色，宽和高都是 320。-1 是大小不固定。

把画面交给它，FDS 会自动缩放、排好颜色：

```
const m = await model("/sdcard/Download/模型.onnx")
const cam = await watch()
const f = await cam.next()
const out = await m.run(f, { range: [0, 1] })
print(Object.keys(out))
```

每个模型训练时处理图片的办法不一样，要和它当初的一样，结果才对。可以写的有：

- range: [0, 1]：每个颜色从几到几。默认 0 到 1，也有的要 [-1, 1] 或 [0, 255]。
- order: "bgr"：蓝色在前。默认红色在前。
- mean 和 std：各三个数，先减去 mean，再除以 std。
- area: [左, 上, 右, 下]：只用画面的一部分。
- width 和 height：模型的大小不固定时，缩到多大。

缩放时不保留长宽比。模型是正方形的，最好用 area 剪出正方形的一块。

结果按输出的名字放着，每个有 shape（形状）和 data（一长串数字）。这段从分数里找最大的一个：

```
const m = await model("/sdcard/Download/模型.onnx")
const out = await m.run(await picture("/sdcard/Pictures/图.png"))
const d = out[m.outputs[0].name].data
let best = 0
for (let i = 1; i < d.length; i++) if (d[i] > d[best]) best = i
print("第 " + best + " 类，分数 " + d[best])
```

不是图片的输入，直接给数字：

```
const m = await model("/sdcard/Download/模型.onnx")
const out = await m.run([0.5, 1, 2])
```

有好几个输入，就写上名字：m.run({ 名字: 画面, 另一个名字: [1, 2] })。形状猜不出来时写成 { data: [1, 2], shape: [1, 2] }。

模型只用加载一次，放在循环外面。同时最多开 4 个，用完的 await m.close()。

### 直接得到框

目标检测模型（YOLO 这类）给出的是一长串数字，自己解很麻烦。用 m.detect，直接得到屏幕上的框：

```
const m = await model("/sdcard/Download/my-yolo.onnx")
const cam = await watch()
const f = await cam.next()
const d = await m.detect(f)
for (const t of d.items) print("第 " + t.classId + " 类", t.x, t.y, t.score)
```

每个框有 x 和 y（中心，可以直接 tap）、box（[左, 上, 右, 下]）、classId（第几类，从 0 数）、score（多有把握，0 到 1）。最有把握的排前面，同一个东西重复的框已经去掉。画面会等比缩放再补边，不会拉变形。什么都没找到时 items 是空的。

常用的写法，都可以不写：

- threshold: 0.35：低于这个分数的不要。
- area: [左, 上, 右, 下]：只看这一块。小东西认不出来时，只看一小块会准很多。
- limit: 64：最多要几个。
- iou: 0.5：两个框重叠多少才算同一个东西。

下面几样要和模型导出时一样，用 FDS 的训练包练出来的模型都不用写：head 是 "class"（默认）、"objectness"（老的 YOLOv5 那种）或 "xyxy"（导出时已经去过重的）；units 是 "pixel"（默认）或 "normalized"；layout 是 "BCN" 或 "BNC"；还有 classes、output、order、range、pad。写错了会告诉你模型实际给出的形状。

### 记住谁是谁

每一帧找到的框互相没有关系。用 vision.tracker 连起来，同一个东西一直是同一个编号，还能知道它往哪走：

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

- state 是 "observed"（这一帧看到了）或 "coasting"（被挡住了，位置是推算的）。
- vx、vy：每秒走多少像素。写 tr.update(f, d, { predictMs: 100 })，predictedCenter 就是 100 毫秒后大概在哪。
- 画面自己在动时，用 shift: [横, 竖] 告诉它背景挪了多少。这个数可以用下面的 vision.motion 算。
- vision.tracker({ matchPx: 60, maxLostMs: 280 })：一帧里最多挪多远还算同一个；看不到多久就忘掉它。

不用模型也行：f.find 找到的色块可以直接交给它，tr.update(f, await f.find("#ff3b30"))。

### 画面挪了多少

手指滑一下，画面跟着挪了多少？拿前后两帧来比：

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

- dx、dy 是画面里的东西往右、往下挪了几个屏幕像素，有小数。往左、往上是负数。
- score 是有多少小块这么认为，0 到 1。不到 0.3 时 found 是 false，这个结果不要用。
- others 是另外几种挪法：有的东西跟着动、有的不动时，看它就知道。
- 固定不动的按钮、小地图占的地方多时，写 { skip: [[左, 上, 右, 下], …] } 把它们跳过；只比一块写 { area: [左, 上, 右, 下] }。
- 量几次取中间的数更稳。画面放大、缩小或者转了角度时不准。
- 旧的那一帧要先用 cut 剪下来：画面只留最近几帧。

### 练一个自己的模型

三步：攒图、练、用。图和训练都在手机上，不联网。

第一步，攒图。边看屏幕边存，框写在第二个位置：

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

- 每个框写 box 或 left、top、right、bottom，再写 name（哪一类）。只有一类时不用写 name。
- 框从哪来都行：f.find 找颜色、f.match 找图案、已经有的模型 m.detect，或者用手指框（下面有）。框错了，模型就学错。
- 一张里什么都没有，写 set.add(f, [])。放一些这样的图，模型不容易乱认。
- 隔一会儿存一张，别连着存几乎一样的。每一类最好有几百张，亮的暗的、大的小的都要有。
- 同一个文件夹下次可以接着攒，最多 5000 张。classes 的顺序不能变，新的加在后面。

颜色和图案都找不出来的东西，用手指框。画面会停住，拖一下就是一个框，点一下框就去掉：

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

点「跳过这张」得到 null。先让模型认一遍、自己只改错的，会快很多：f.mark(names, { boxes: 已经有的框 })。框的时候 AI 和插件都碰不到屏幕。

攒完翻一遍，错的改掉或挑掉：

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

上面这样写，点「跳过这张」就是不要它了。挑掉的图会挪到文件夹里的 removed，打包时不算，不会真的删。

第二步，练：

```
const set = await vision.dataset("/sdcard/Download/我的训练图", { classes: ["红块", "蓝块"] })
const r = await set.train()
print("认对 " + r.hit + " / " + r.all + "，多认 " + r.extra + " 个")
print("模型在 " + r.path)
```

第三步，用：

```
const m = await model("/sdcard/Download/我的训练图/model-1.onnx")
const cam = await watch()
const d = await m.detect(await cam.next())
print(d.items)
```

关于训练：

- 要先装「模型运行模块」1.1.0 或更新的，插件页里能下载、能更新。
- 要多久看手机和图的多少，一般几分钟到十几分钟。会发热，最好充着电。关掉屏幕也接着练，手机太热会自己歇一会儿。
- FDS 每 50 张图留 10 张不拿去练，练完用它们打分：hit 认对几个，all 一共几个，extra 多认几个。认对的少就再攒些图，多认的多就放一些什么都没有的图。
- 每次练好存成新的 model-1.onnx、model-2.onnx……，不盖掉以前的。
- 可以写的有：size: 640 是看图的大小，256 到 960，目标很小就加大，嫌慢就改小；steps 是练多少步；minutes: 5 是最多练几分钟，到点就用练到的。
- 想自己显示进度：set.train({ on: p => print(p.percent + "%，还要 " + p.left + " 秒") })。

这个小模型只有 YOLO 的二十几分之一大，适合种类不多、样子比较固定的东西，比如图标、按钮、固定的角色。照片里的真猫真狗这种千变万化的，还是用下面的 YOLO。

想练更大的：const p = await set.pack() 把图打成训练包 fds-yolo.zip，上传到 Kaggle，用它的免费显卡运行里面的 train.py，手机浏览器就能做。每一步写在包里的「说明.txt」。练好的 my-yolo.onnx 放回手机，一样用 m.detect。

要在「设置」里打开「屏幕」和「手机文件」，用模型再打开「本地模型」。图是你屏幕上的画面，存在手机的下载文件夹里。要上传训练包时，先看一眼里面有没有不想给别人看的。「撤回」删不掉这些图，不要了就自己删掉文件夹。

手机上练出来的模型是你自己的，随便用。训练包里的 Ultralytics YOLO 是 AGPL-3.0 许可，用它练的模型要公开发布或商用，先看它的要求。

### 换一种算法

觉得慢，换一种算法再试：model("位置", { use: "xnnpack" })，或者 { use: "nnapi" }，后面这个会用手机的 AI 芯片。哪种快要看手机和模型，有的模型换了反而更慢。

## 19. 记住东西

插件每次运行都从头开始。想让它记住设置、最好成绩，用 store：

```
const best = await store.get("最好成绩", 0)
print("上次最好是 " + best)
const now = Number(await input("这次多少分？"))
if (now > best) await store.set("最好成绩", now)
```

- await store.get("名字", 没有时用什么)：取出来。
- await store.set("名字", 值)：存起来。数字、文字、清单都行。
- await store.remove("名字")：去掉。await store.keys()：都存了哪些。

不用任何权限，只有这个插件自己看得到。更新插件时会留着，删掉插件就一起没了，分享给别人时不会带过去。加起来最多 25 万字，大的内容用 fds file write 存成文件。不要存密码。

## 20. 打包、导入和分享

一套东西常常有好几个文件：模型、图片、设置。先在「设置」里打开「手机文件」。

打成一个压缩包。可以放文件、整个文件夹，也可以直接写文字：

```
const r = await file.zip("/sdcard/Download/我的方案.zip", [
  "/sdcard/Download/图标.onnx",
  "/sdcard/Pictures/图标",
  { name: "设置.json", text: { 速度: 5 } }
])
print("存在 " + r.path + "，一共 " + r.count + " 个文件")
```

让用户挑一个压缩包，一步导入：

```
const zip = await file.pick("zip")
if (zip) {
  const r = await file.unzip(zip, "/sdcard/Download/方案")
  print("解到了 " + r.path)
  const set = r.files.find(f => f.name === "设置.json")
  if (set) print(JSON.parse(await file.text(set)).速度)
}
```

- file.zip(存在哪, 放什么)：得到 { path, size, count }。已经有同名的，会改叫「我的方案 (1).zip」，不盖掉旧的。想换个名字放进去，写 { path: "位置", name: "新名字" }。
- file.unzip(压缩包, 解到哪个文件夹)：在那个文件夹里新建一个，得到 { path, count, files }，files 里每个有 name、path、size。不会动已有的文件。
- file.pick("image")：打开系统的选择器，让用户自己挑。还可以写 "model"（.onnx）、"zip"、"any"。只要某几种就写 file.pick({ type: [".json", ".txt"] })。一次挑几个写 file.pick({ type: "image", many: true })，得到清单，最多 20 个。
- 没有挑就关掉的，得到 null；写了 many 的得到空清单。
- 挑好的文件可以直接用：await picture(p)、await model(p)、await file.unzip(p, …)、await p.text()。它只在这次运行里有效，下次还要用就 await p.save("/sdcard/Download/方案")，得到存好的位置。
- file.text(位置)：读一个文字文件，最多 20 万字。
- file.share("位置")：打开系统的分享面板，几个一起分享就写成清单。发给谁、发不发由用户按。要在「设置」里再打开「更多能力」。

用户亲手挑的文件不会再弹窗问。写进手机、读手机里的文件，按这个插件的信任级别来。选文件的时候，智能体和插件都不能点屏幕。

压缩包最多 5000 个文件、2 GB。设了密码的解不开。别人给的压缩包里只取文件，里面的代码不会运行。

## 21. 做自己的界面

点「浮窗」运行的插件，可以在浮窗里放自己的按钮、开关和滑块，不用一直弹窗问：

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

能放的东西：

- text：文字。size: "big" 是大字，color: "#ff3b30" 换颜色。
- button：按钮。main: true 是实心的那种。
- switch：开关，value 写 true 或 false。
- slider：滑块，写 min、max，还可以写 step（一格多少）。
- choice：几个里选一个，options 写 2 到 8 个选项。
- row：把最多 4 样排成一行，滑块和单选不能放进去。

除了 text 和 row，每样都要写 id。界面开着，插件就一直在，写 ui.close() 才结束。

- ui.on("id", 函数)：用户动了它就做这件事，函数里能拿到现在的值。
- ui.on("id", "down", 函数) 和 ui.on("id", "up", 函数)：只给按钮用，手指按下时做一件事，松开时做另一件。手滑出去、浮窗收起来也算松开，所以按下之后一定有一次松开。
- ui.value("id")：现在的值。
- ui.set("id", 新的文字或值)：改掉它。写 { text: "请稍等", off: true } 可以同时改几样，off 是点不了。
- await ui.next()：等用户动一下，得到 { id, value }。没有写 ui.on 的才会到这里。
- 再写一次 panel([…]) 就换成新的一套。

按住按钮就一直按着屏幕上的某个位置，松开就停，可以这样写：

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

同一个按钮的「松开」会等「按下」的函数做完才开始，所以里面的 h.stay 不要写 await。你的手按着浮窗时，安卓会取消插件的手指，要先写 touch.concurrent()，两边才能同时按。

界面只认你的手，手机里的智能体点不到。有界面时 print 的内容不显示在浮窗里，回到插件页能看到。

## 22. 用 FDS 的其他工具

命令里没有的能力，可以直接用工具。先在「设置」里打开「更多能力」，再查有什么：

```
for (const t of await fds.tools("剪贴板")) print(t.id, t.about)
```

然后用它的 id，参数写在后面：

```
const r = await fds.tool("clipboard.read")
print(r)
await fds.tool("clipboard.write", { text: "你好" })
```

能不能真的做，由你给这个插件的信任级别决定，该弹窗的照样弹窗。t.args 里写着每个工具要什么参数，t.open 是 false 表示还没在「设置」里打开。

## 23. 自动启动

在插件页的「使用」里点「自动启动」，选几个应用。以后打开这些应用，插件就自己开始，离开时停下。这一项只有你能设，分享给别人时不会带过去。

## 24. 让 AI 来运行

在插件页的「使用」里打开「允许 AI 运行」。以后在 FDS 的对话里说「运行」加插件的名字，手机里的智能体就会启动它，再把结果告诉你。

- 智能体看到的结果，就是你用 print 显示的文字。最后印一句话，写清楚做成了什么，它才说得明白。
- 输出很长时，它只看得到最后 60 行。
- 简介写清楚插件是做什么的，它才知道什么时候该用。
- 插件还是用自己的权限，该问的照样问。启动它的智能体被禁止做的事，插件也做不了。
- 这一项只有你能打开，默认是关的，分享给别人时不会带过去。

## 25. 给 AI 准备工具

上一节是让 AI 把整个插件跑一遍。还可以把插件里的一件事做成工具：AI 自己决定什么时候用，把参数填好，再拿到结果。

```
tool("count_files", {
  about: "数一个文件夹里有多少个文件",
  args: { folder: "文件夹的位置，如 /sdcard/Download" }
}, async a => {
  const list = await fds.json("file ls " + quote(a.folder))
  return { count: list.filter(f => !f.dir).length }
})
```

打开「允许 AI 运行」以后，在对话里说「下载文件夹里有多少文件」，它就会用这个工具。

- 名字只能是小写英文字母、数字和下划线。about 用中文写，说清楚做什么、什么时候用，AI 靠它来选。
- args 里每一项写一句说明，就是一定要给的文字。要别的，写成 { about: "说明", type: "integer", optional: true }。type 可以是 string 文字、number 数字、integer 整数、boolean 是或否、object 对象、array 文字清单。写 options: ["甲", "乙"] 就只能从里面选。
- 函数返回的东西交给 AI，文字、数字、清单都行。做不成就 throw new Error("原因")，AI 会看到原因。
- tool(…) 写在代码最前面，在第一个 await 之前。一个插件最多 20 个。
- AI 每用一次，代码就从头跑一遍，变量不会留下来，要留的用 store。
- 你自己点「运行」时，工具不会执行。只想在自己点运行时做的事，写在 if (!tool.called) { … } 里面。
- 写得对不对，看插件页「使用」里的「给 AI 的工具」。

不想自己写，也可以在对话里说「做一个工具，用来……」。智能体写好后会弹窗，写明它能申请什么、连哪些网站，你同意了才留下来。它从「每一步都问你」开始，用顺手了再到「信任级别」里调。

别人已经用 MCP 做好的服务，不用写插件：在「插件与扩展」的「外部服务」里填上地址，它的工具 AI 就能直接用。

## 26. 全部写法

- tool("名字", { about, args }, async a => 结果)：给 AI 准备一个工具；tool.called：这次是 AI 在用哪个工具，自己点运行时是 null。
- print(内容)：显示，可以用逗号写好几个。
- await fds("命令")：执行命令，得到文字。
- await fds.json("命令")：执行命令，得到清单。
- await input("问题")：弹窗问一句。后面加 ["选项1", "选项2"] 就变成点选。
- await sleep(秒)：等一会儿。
- quote(文字)：给命令里的名字加好引号。
- await screen.size()：屏幕的宽和高，得到 { width, height }。不用权限。
- await watch()：开始看屏幕。可以写 watch({ scale: 1 })，数字是画面缩小几倍，1 最清楚，也最慢。
- await cam.next()：最新的一帧；await cam.stop()：不看了。
- 画面和图片都能用：color、find、match、cut、changed、pixels、save、drop，前面都要写 await。
- const b = await vision.batch()：准备一次算很多小块；await b.run(画面, [{ key, op, … }])；await b.close()；await vision.info()：有哪些功能。
- await picture("位置")：读一张图片。
- await tap(x, y)：点一下。
- await swipe(x1, y1, x2, y2, 毫秒)：从一个位置滑到另一个位置，毫秒可以不写。
- const h = await hold(x, y)：按住；h.move(x, y, 毫秒)、h.stay(毫秒)、h.path(位置清单, 毫秒)、h.glide([[x, y, 毫秒], …]) 边走边看、h.up()。可以同时有几个 hold，各走各的，加起来最多 10 根手指。
- await h.cancel()：马上停在原地；await h.moveBy(横, 竖, 毫秒)：挪一点；h.timestamp、f.timestamp：发生的时刻。
- const t = await touch.observe([左, 上, 右, 下])：看真实的手指；await t.next()、t.on("down", f)、t.on("up", f)、t.pressed、t.stop()。
- const both = await touch.concurrent()：和用户的手同时操作；await both.stop()；await touch.now()：现在的时刻。
- await touch.capabilities()：这台手机的触摸屏能做到什么，不能用时有 reason。不用权限。
- press(x, y, 毫秒) 长按；taps(x, y, 几下, 间隔) 连点；drag(x1, y1, x2, y2, 毫秒, 先按多久) 拖动。
- swipeHold(x1, y1, x2, y2, 毫秒, 停多久)；draw(位置清单, 毫秒)；pinch(x, y, 从, 到, 毫秒)；rotate(x, y, 半径, 角度, 毫秒)。前面都要写 await。
- await model("位置")：打开一个模型；await m.run(画面)：运行；await m.close()：关掉。
- await m.detect(画面)：找东西，得到 items，每个有 x、y、box、classId、score。
- const tr = await vision.tracker()：跨帧记住谁是谁；await tr.update(画面, 找到的东西)；await tr.reset()；await tr.close()。
- await vision.motion(旧画面, 新画面, { area, skip })：画面挪了多少，得到 { found, dx, dy, score, others }。
- const set = await vision.dataset("文件夹", { classes: ["名字"] })：攒训练图；await set.add(画面, [{ box, name }])；await set.train()，得到 { path, hit, all, extra, … }；await set.pack()；set.count。
- await set.list()；await set.read(第几张)，得到 { number, picture, boxes }；await set.fix(读出来的那张, 新的框)；await set.remove(第几张)。
- await f.mark(["名字"], { boxes })：请你用手指在这一帧上框，得到框的清单，跳过时是 null。
- await file.zip(存在哪, 放什么)；await file.unzip(压缩包, 文件夹)；await file.pick("image")；await p.save(文件夹)；await file.text(位置)；await file.share(位置)。
- await store.get("名字", 默认值)、store.set("名字", 值)、store.remove("名字")、store.keys()：下次运行还在。
- const ui = await panel([…])：在浮窗里显示界面；ui.on("id", 函数)、ui.on("id", "down" 或 "up", 函数)、ui.value、ui.set、await ui.next()、ui.close()。
- await fds.tools("词")：查有哪些工具；await fds.tool("工具", { 参数 })：用一个工具。

其余就是普通的 JavaScript，网上的教程都适用。不能用的有：网页专用的东西（document、window）、fetch、setTimeout、import。

## 27. 插件不能做什么

- 付款、银行类应用、密码和验证码。
- 看或点微信、淘宝这类公开说过不接受 AI 操作的应用。它们默认在全局禁令里，用户自己解除后才行。
- 改 FDS 自己的设置和权限。
- 自己决定什么时候启动：只有你点了「运行」、给它设了「自动启动」，或者打开了「允许 AI 运行」、再让智能体去运行，才会跑。
- 派别的智能体去做事、约定以后的任务、指挥你的另一台手机，或者给自己要权限。
- 用没有申请的权限，或者访问没写上的网站。
