"""fds_tex：游戏贴图工坊（给 AI 在 code.exec 里用）。

都是固定程序，结果稳定；不碰原图，只写新文件。常用：
    import fds_tex as T
    im = T.load('files/bench/x/unit.png')
    T.save(T.recolor(im, 0.5), 'files/bench/x/unit_blue.png')   # 换阵营色（色相转半圈）
    T.save(T.elite(im), ...)        # 精英金边
    T.save(T.darken(im), ...)       # 暗夜版
    T.save(T.shadow(im), ...)       # 影子（image_shadow）
    T.save(T.wreck(im), ...)        # 残骸（image_wreak）
    T.save(T.compose(base, [(part, x, y)]), ...)   # 纸娃娃：底板上贴零件
    T.frames(strip, frame_w, frame_h) / T.strip(frames)   # 切帧 / 拼帧
    T.spec(folder)                  # 量一个模组的贴图规格（尺寸、帧、透明、色板）
    T.preview([im1, im2, ...], 'files/bench/preview.png', labels=[...])   # 对比图（只放第一帧、放大）
    T.part_save(T.cut(im, box), '长枪', anchor=(x, y), tags='武器')   # 存零件（anchor=接到底板的点）
    T.parts('武器')                   # 看零件库
    T.attach(base, (x, y), '长枪', scale=1, rot=0)   # 把零件接到底板的点上
    T.attach_frames(strip, fw, fh, (x, y), '长枪')   # 整条帧动画都装上
    T.clean(im, size=(w, h), palette_from=ref)   # AI 生的图：去背景、硬边、缩尺寸、对齐色板
"""
import colorsys, os, re
from PIL import Image, ImageDraw


def load(path):
    return Image.open(path).convert('RGBA')


def save(im, path):
    d = os.path.dirname(path)
    if d: os.makedirs(d, exist_ok=True)
    im.save(path)
    return path


def _map(im, fn):
    out = im.copy(); px = out.load()
    for y in range(out.size[1]):
        for x in range(out.size[0]):
            p = px[x, y]
            if p[3]: px[x, y] = fn(*p)
    return out


def recolor(im, shift=0.5, sat=1.0, val=1.0, min_sat=0.18):
    """换色：有颜色的地方色相转 shift（0~1），灰色部分不动。"""
    def f(r, g, b, a):
        h, s, v = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
        if s > min_sat: h = (h + shift) % 1.0; s = min(1, s * sat)
        v = min(1, v * val)
        r2, g2, b2 = colorsys.hsv_to_rgb(h, s, v)
        return (int(r2 * 255), int(g2 * 255), int(b2 * 255), a)
    return _map(im, f)


def tint(im, rgb, strength=0.6):
    """染成某个颜色（保留明暗）。"""
    def f(r, g, b, a):
        l = (r + g + b) / 765
        return tuple(int(c * (1 - strength) + rgb[i] * l * strength) for i, c in enumerate((r, g, b))) + (a,)
    return _map(im, f)


def elite(im, gold=(255, 200, 70), threshold=None, top=0.08, mix=0.6):
    """精英版：最亮的一部分（默认前 22%）变金边。整体偏暗的贴图也看得出变化。"""
    if threshold is None:
        ls = sorted((p[0] + p[1] + p[2]) / 3 for p in im.getdata() if p[3] > 20)
        threshold = ls[int(len(ls) * (1 - top))] if ls else 150
    def f(r, g, b, a):
        l = (r + g + b) / 3
        if l >= threshold:
            k = 0.55 + 0.45 * l / 255
            gr, gg, gb = gold[0] * k, gold[1] * k, gold[2] * k
            return (min(255, int(r * (1 - mix) + gr * mix)), min(255, int(g * (1 - mix) + gg * mix)), int(b * (1 - mix) + gb * mix), a)
        return (r, g, b, a)
    return _map(im, f)


def darken(im, sat=0.6, val=0.6):
    return recolor(im, 0.0, sat, val)


def shadow(im, alpha=110):
    """影子：同轮廓的半透明黑影（位置偏移在 ini 里用 shadowOffsetX/Y）。"""
    return _map(im, lambda r, g, b, a: (0, 0, 0, min(alpha, a)))


def wreck(im, seed=1, density=1.0):
    """残骸：压暗、去色，再随机烧几块缺口。"""
    import random
    rnd = random.Random(seed)
    out = recolor(im, 0.0, 0.25, 0.5)
    px = out.load(); w, h = out.size
    for _ in range(max(2, int(w * h / 1400 * density))):
        cx, cy, rr = rnd.randrange(w), rnd.randrange(h), rnd.randint(3, max(4, min(w, h) // 8))
        for y in range(max(0, cy - rr), min(h, cy + rr)):
            for x in range(max(0, cx - rr), min(w, cx + rr)):
                d2 = (x - cx) ** 2 + (y - cy) ** 2
                if d2 <= rr * rr and px[x, y][3]:
                    r, g, b, a = px[x, y]
                    # 中心烧穿（干净的洞），外圈焦黑；不做随机撒点，免得成了麻子
                    px[x, y] = (0, 0, 0, 0) if d2 <= (rr * 0.45) ** 2 else (r // 3, g // 3, b // 3, a)
    return out


def compose(base, parts):
    """纸娃娃：parts = [(零件图, x, y)] 或 [(零件图, x, y, 缩放, 旋转角度)]，按顺序一层层贴在底板上。"""
    out = base.copy()
    for p in parts:
        im, x, y = p[0], p[1], p[2]
        sc = p[3] if len(p) > 3 else 1.0
        rot = p[4] if len(p) > 4 else 0
        if sc != 1.0: im = im.resize((max(1, int(im.size[0] * sc)), max(1, int(im.size[1] * sc))), Image.NEAREST)
        if rot: im = im.rotate(rot, Image.NEAREST, expand=True)
        layer = Image.new('RGBA', out.size, (0, 0, 0, 0))
        layer.paste(im, (int(x), int(y)), im)
        out = Image.alpha_composite(out, layer)
    return out


def cut(im, box):
    """从一张图里圈出一个零件：box=(左, 上, 右, 下)，去掉空白边。"""
    p = im.crop(box)
    bb = p.getbbox()
    return p.crop(bb) if bb else p


def frames(strip, fw, fh=None):
    fh = fh or strip.size[1]
    return [strip.crop((x, y, x + fw, y + fh)) for y in range(0, strip.size[1] - fh + 1, fh) for x in range(0, strip.size[0] - fw + 1, fw)]


def strip(frs):
    w, h = frs[0].size
    out = Image.new('RGBA', (w * len(frs), h), (0, 0, 0, 0))
    for i, f in enumerate(frs): out.paste(f, (i * w, 0))
    return out


def hard_edge(im, cut_at=128):
    """半透明毛边变硬边（游戏贴图一般不要半透明）。"""
    return _map(im, lambda r, g, b, a: (r, g, b, 255 if a >= cut_at else 0))


def remove_bg(im, tol=40):
    """去掉和四角颜色接近的背景（AI 生的图常带纯色背景）。"""
    w, h = im.size; px = im.load()
    corners = [px[0, 0], px[w - 1, 0], px[0, h - 1], px[w - 1, h - 1]]
    def near(p): return any(abs(p[0] - c[0]) + abs(p[1] - c[1]) + abs(p[2] - c[2]) < tol for c in corners)
    return _map(im, lambda r, g, b, a: (r, g, b, 0) if near((r, g, b)) else (r, g, b, a))


def palette_of(ims, n=32):
    """从几张参考图里取主色板。"""
    cnt = {}
    for im in ims:
        for p in im.getdata():
            if p[3] > 20:
                k = (p[0] // 16 * 16 + 8, p[1] // 16 * 16 + 8, p[2] // 16 * 16 + 8)
                cnt[k] = cnt.get(k, 0) + 1
    return [k for k, _ in sorted(cnt.items(), key=lambda kv: -kv[1])[:n]]


def to_palette(im, pal):
    def f(r, g, b, a):
        c = min(pal, key=lambda q: (q[0] - r) ** 2 + (q[1] - g) ** 2 + (q[2] - b) ** 2)
        return (c[0], c[1], c[2], a)
    return _map(im, f)


def clean(im, size=None, palette_from=None, bg=True):
    """AI 生的图加工成能用的贴图：去背景 → 裁掉空白 → 缩到尺寸 → 硬边 → 对齐参考图的色板。"""
    if bg: im = remove_bg(im)
    bb = im.getbbox()
    if bb: im = im.crop(bb)
    if size:
        s = min(size[0] / im.size[0], size[1] / im.size[1])
        im2 = im.resize((max(1, int(im.size[0] * s)), max(1, int(im.size[1] * s))), Image.LANCZOS)
        canvas = Image.new('RGBA', size, (0, 0, 0, 0))
        canvas.paste(im2, ((size[0] - im2.size[0]) // 2, (size[1] - im2.size[1]) // 2), im2)
        im = canvas
    im = hard_edge(im)
    if palette_from:
        refs = palette_from if isinstance(palette_from, list) else [palette_from]
        im = to_palette(im, palette_of(refs))
    return im


def spec(folder):
    """量一个模组文件夹的贴图规格，返回一段文字（可以存成规范卡）。"""
    sizes = {}; n = 0; semi = 0; strips = 0; keys = {}
    for root, _, fs in os.walk(folder):
        for f in fs:
            p = os.path.join(root, f)
            if f.lower().endswith('.ini'):
                t = open(p, encoding='utf-8', errors='ignore').read().lower()
                for m in re.finditer(r'(?m)^\s*(image\w*|frame_width|frame_height|total_frames|imagescale|shadowoffset\w*|drawlayer)\s*[:=]', t):
                    keys[m.group(1)] = keys.get(m.group(1), 0) + 1
            elif f.lower().endswith('.png') and n < 400:
                try: im = load(p)
                except Exception: continue
                n += 1
                sizes[im.size] = sizes.get(im.size, 0) + 1
                if im.size[0] >= im.size[1] * 2: strips += 1
                if sum(1 for q in im.getdata() if 20 < q[3] < 235) > im.size[0] * im.size[1] * 0.01: semi += 1
    top = sorted(sizes.items(), key=lambda kv: -kv[1])[:8]
    return ('贴图规格（量了 %d 张）\n常见尺寸：%s\n帧条图（横排多帧）：%d 张\n有半透明毛边的：%d 张（少就说明要硬边）\n配置里用到的贴图键：%s'
            % (n, '、'.join('%dx%d×%d' % (k[0], k[1], v) for k, v in top), strips, semi,
               '、'.join('%s×%d' % kv for kv in sorted(keys.items(), key=lambda kv: -kv[1]))))


def first_frame(im, fw=None, fh=None):
    """帧条图只取第一帧；没给帧宽时，横条按高度切成方块。再裁掉透明空白。"""
    w, h = im.size
    if fw: im = im.crop((0, 0, min(fw, w), min(fh or h, h)))
    elif w >= h * 2: im = im.crop((0, 0, h, h))
    bb = im.getbbox()
    return im.crop(bb) if bb else im


def preview(ims, path, cell=320, labels=None, frame=True, fw=None, fh=None):
    """把几张图排成对比图（像素放大，深色底）。默认每张只放第一帧、尽量放大；超过 3 张自动换行（手机竖屏好看）。"""
    if frame: ims = [first_frame(i, fw, fh) for i in ims]
    cols = min(3, len(ims)); rows = (len(ims) + cols - 1) // cols
    sheet = Image.new('RGBA', (cell * cols, (cell + 24) * rows), (40, 44, 52, 255))
    dr = ImageDraw.Draw(sheet)
    for i, im in enumerate(ims):
        cx, cy = (i % cols) * cell, (i // cols) * (cell + 24)
        s = max(1, int(min((cell - 16) / im.size[0], (cell - 16) / im.size[1])))
        v = im.resize((im.size[0] * s, im.size[1] * s), Image.NEAREST)
        sheet.alpha_composite(v, (cx + (cell - v.size[0]) // 2, cy + 24 + (cell - v.size[1]) // 2))
        dr.text((cx + 6, cy + 4), (labels[i] if labels and i < len(labels) else str(i + 1)), fill=(220, 220, 220, 255))
    return save(sheet, path)


# ---------- 自动调参和自检（让不会看图的模型也能出合格结果） ----------
HUES = {'红': 0.0, 'red': 0.0, '橙': 0.07, 'orange': 0.07, '黄': 0.14, 'yellow': 0.14, '绿': 0.33, 'green': 0.33,
        '青': 0.5, 'cyan': 0.5, '蓝': 0.62, 'blue': 0.62, '紫': 0.78, 'purple': 0.78, '粉': 0.9, 'pink': 0.9}


def _opaque(im): return [p for p in im.getdata() if p[3] > 20]


def _changed(a, b):
    pa, pb = list(a.getdata()), list(b.getdata()); n = 0; c = 0
    for x, y in zip(pa, pb):
        if x[3] > 20:
            n += 1
            if abs(x[0] - y[0]) + abs(x[1] - y[1]) + abs(x[2] - y[2]) > 40: c += 1
    return c / n if n else 0


def main_hue(im):
    """主色相（0~1）和有颜色的像素占比。"""
    hs = []; op = _opaque(im)
    for p in op:
        h, s, v = colorsys.rgb_to_hsv(p[0] / 255, p[1] / 255, p[2] / 255)
        if s > 0.25 and v > 0.2: hs.append(h)
    if not hs: return 0.0, 0.0
    bins = [0] * 24
    for h in hs: bins[int(h * 24) % 24] += 1
    return (bins.index(max(bins)) + 0.5) / 24, len(hs) / max(1, len(op))


def to_color(im, color):
    """换成指定颜色（中英文都行）。单位几乎没有彩色时改用染色，不然换色看不出来。"""
    t = HUES.get(str(color).lower(), None)
    if t is None: raise ValueError('不认识的颜色：' + str(color) + '，可以用：' + '、'.join(k for k in HUES if ord(k[0]) > 127))
    h0, colored = main_hue(im)
    if colored < 0.06:
        r, g, b = colorsys.hsv_to_rgb(t, 0.7, 0.9)
        return tint(im, (int(r * 255), int(g * 255), int(b * 255)), 0.45), '单位很灰，改用染色'
    return recolor(im, (t - h0) % 1.0), 'ok'


def elite_auto(im):
    """精英版自动调：金色像素占 3%~15% 才算合格。"""
    best = None
    for top in (0.08, 0.05, 0.12, 0.03, 0.18):
        out = elite(im, top=top); r = _changed(im, out)
        if 0.03 <= r <= 0.15: return out, 'ok（金色 %d%%）' % round(r * 100)
        if best is None or abs(r - 0.08) < abs(best[1] - 0.08): best = (out, r)
    return best[0], '金色 %d%%，已尽量接近' % round(best[1] * 100)


def wreck_auto(im, seed=1):
    """残骸自动调：烧穿的部分占 3%~15% 才算合格（太少不像残骸，太多就碎了）。"""
    n0 = len(_opaque(im)) or 1; best = None
    for d in (1.0, 1.6, 0.6, 2.4, 0.35):
        out = wreck(im, seed, d); r = 1 - len(_opaque(out)) / n0
        if 0.03 <= r <= 0.15: return out, 'ok（烧穿 %d%%）' % round(r * 100)
        if best is None or abs(r - 0.08) < abs(best[1] - 0.08): best = (out, r)
    return best[0], '烧穿 %d%%，已尽量接近' % round(best[1] * 100)


def edge_check(im):
    semi = sum(1 for p in im.getdata() if 20 < p[3] < 235)
    return semi / max(1, im.size[0] * im.size[1])


def variants(src, kinds=('蓝', '精英', '影子', '残骸'), fw=None, fh=None, out_dir='files/bench/out', name=None):
    """一句话出整套：对一张贴图（可以是帧条）出多个版本，每个版本自动调参、自检，
    再出一张对比图。kinds 里可以写：颜色名（蓝/红/绿/紫/黄…）、精英、暗夜、影子、残骸。
    返回报告：{files, checks, preview}。"""
    base = load(src)
    name = name or os.path.splitext(os.path.basename(src))[0]
    frs = frames(base, fw, fh) if fw else [base]
    files, checks, shows, labels = [], {}, [first_frame(frs[0])], ['原图']
    for k in kinds:
        key = str(k).strip()
        notes = set(); outs = []
        for f in frs:
            if key in ('精英', 'elite'): o, n = elite_auto(f)
            elif key in ('残骸', 'wreck'): o, n = wreck_auto(f)
            elif key in ('影子', 'shadow'): o, n = shadow(f), 'ok'
            elif key in ('暗夜', 'dark'): o, n = darken(f), 'ok'
            else: o, n = to_color(f, key)
            if key not in ('影子', 'shadow') and edge_check(o) > 0.01: o = hard_edge(o); n += '（已去半透明毛边）'
            outs.append(o); notes.add(n.split('（')[0] if n.startswith('ok') else n)
        im = strip(outs) if fw else outs[0]
        p = save(im, os.path.join(out_dir, '%s_%s.png' % (name, key)))
        files.append(p); checks[key] = '；'.join(sorted(notes))
        shows.append(first_frame(outs[0])); labels.append(key)
    # 内置字体写不了中文，对比图上的小标签用英文
    en = {'原图': 'orig', '精英': 'elite', '影子': 'shadow', '残骸': 'wreck', '暗夜': 'dark', '红': 'red', '橙': 'orange', '黄': 'yellow',
          '绿': 'green', '青': 'cyan', '蓝': 'blue', '紫': 'purple', '粉': 'pink'}
    labels = [en.get(l, l) for l in labels]
    pv = preview(shows, os.path.join(out_dir, name + '_preview.png'), labels=labels, frame=False)
    try: preview(shows, 'files/bench/preview.png', labels=labels, frame=False)
    except Exception: pass
    return {'files': files, 'checks': checks, 'preview': pv}


# ---------- 零件库（纸娃娃） ----------
PARTS_DIR = 'files/bench/parts'


def _parts_index():
    import json
    p = os.path.join(PARTS_DIR, 'parts.json')
    try: return json.load(open(p, encoding='utf-8'))
    except Exception: return {}


def _parts_write(idx):
    import json
    os.makedirs(PARTS_DIR, exist_ok=True)
    json.dump(idx, open(os.path.join(PARTS_DIR, 'parts.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)


def part_save(im, name, anchor=None, tags='', note=''):
    """存一个零件。anchor=(x, y) 是零件上「接到底板」的那一点（比如枪的握把处），不给就用中心。
    tags 用逗号分隔，如 '武器,长枪'。"""
    bb = im.getbbox()
    if bb: im = im.crop(bb)
    save(im, os.path.join(PARTS_DIR, name + '.png'))
    idx = _parts_index()
    idx[name] = {'anchor': list(anchor or (im.size[0] // 2, im.size[1] // 2)), 'size': list(im.size), 'tags': tags, 'note': note}
    _parts_write(idx)
    return name


def parts(tag=None):
    """列出零件库：{名字: {anchor, size, tags, note}}，可按标签筛。"""
    idx = _parts_index()
    return {k: v for k, v in idx.items() if not tag or tag in v.get('tags', '')}


def part(name):
    """取一个零件：返回 (图, anchor)。"""
    v = _parts_index().get(name)
    if v is None: raise KeyError('零件库里没有 ' + name + '，先用 parts() 看看有哪些')
    return load(os.path.join(PARTS_DIR, name + '.png')), tuple(v['anchor'])


def attach(base, point, name_or_im, anchor=None, scale=1.0, rot=0, tint_rgb=None, under=False):
    """把零件接到底板的 point=(x, y) 上：零件的 anchor 对准 point。
    name_or_im 可以是零件名或图；under=True 贴在底板下面（如披风）。"""
    if isinstance(name_or_im, str): im, anc = part(name_or_im)
    else: im, anc = name_or_im, (anchor or (name_or_im.size[0] // 2, name_or_im.size[1] // 2))
    if tint_rgb: im = tint(im, tint_rgb)
    ax, ay = anc[0] * scale, anc[1] * scale
    if scale != 1.0: im = im.resize((max(1, int(im.size[0] * scale)), max(1, int(im.size[1] * scale))), Image.NEAREST)
    if rot:
        import math
        w0, h0 = im.size
        im = im.rotate(rot, Image.NEAREST, expand=True)
        # 旋转后 anchor 跟着转
        cx, cy = w0 / 2, h0 / 2; dx, dy = ax - cx, ay - cy
        t = math.radians(rot)
        ax = im.size[0] / 2 + dx * math.cos(t) + dy * math.sin(t)
        ay = im.size[1] / 2 - dx * math.sin(t) + dy * math.cos(t)
    layer = Image.new('RGBA', base.size, (0, 0, 0, 0))
    layer.paste(im, (int(point[0] - ax), int(point[1] - ay)), im)
    return Image.alpha_composite(layer, base) if under else Image.alpha_composite(base, layer)


def attach_frames(strip_im, fw, fh, point, name_or_im, **kw):
    """整条帧动画每一帧都装上同一个零件（point 是单帧里的位置）。"""
    return strip([attach(f, point, name_or_im, **kw) for f in frames(strip_im, fw, fh)])


def _old_preview(ims, path, cell=200, labels=None):
    sheet = Image.new('RGBA', (cell * len(ims), cell + 24), (40, 44, 52, 255))
    dr = ImageDraw.Draw(sheet)
    for i, im in enumerate(ims):
        s = min((cell - 16) / im.size[0], (cell - 16) / im.size[1])
        v = im.resize((max(1, int(im.size[0] * s)), max(1, int(im.size[1] * s))), Image.NEAREST)
        sheet.alpha_composite(v, (i * cell + (cell - v.size[0]) // 2, 24 + (cell - v.size[1]) // 2))
        dr.text((i * cell + 6, 4), (labels[i] if labels and i < len(labels) else str(i + 1)), fill=(220, 220, 220, 255))
    return save(sheet, path)
