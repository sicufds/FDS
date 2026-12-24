"""风格卡 + 风格锁：从模组自己的贴图量出画风，再把任意来源的图强制改成这个画风。
风格卡：调色板、描边色、光照方向（亮面朝哪）、典型亮度范围。
风格锁：去背景 → 缩到目标尺寸（像素颗粒）→ 按光照方向加明暗 → 换成调色板 → 统一描边。
"""
import json, os, colorsys
from collections import Counter
from PIL import Image, ImageFilter

def _opaque(im):
    return [p for p in im.getdata() if p[3] > 127]

def card(paths, n_colors=48):
    ims = [Image.open(p).convert('RGBA') for p in paths]
    allpx = Counter()
    edge = Counter()
    lx = ly = 0.0; cnt = 0
    for im in ims:
        W, H = im.size; px = im.load()
        for y in range(1, H-1):
            for x in range(1, W-1):
                p = px[x, y]
                if p[3] < 128: continue
                allpx[p[:3]] += 1
                # 边缘像素：旁边有透明
                if min(px[x+1, y][3], px[x-1, y][3], px[x, y+1][3], px[x, y-1][3]) < 128:
                    edge[p[:3]] += 1
                else:
                    # 亮度梯度：亮的一侧在哪
                    L = lambda q: sum(q[:3])
                    lx += L(px[x+1, y]) - L(px[x-1, y]) if px[x+1, y][3] > 127 and px[x-1, y][3] > 127 else 0
                    ly += L(px[x, y+1]) - L(px[x, y-1]) if px[x, y+1][3] > 127 and px[x, y-1][3] > 127 else 0
                    cnt += 1
    # 调色板：用中位切分压到 n_colors
    tmp = Image.new('RGB', (len(allpx), 1))
    tmp.putdata(list(allpx.elements())[:1] and [c for c in allpx])
    q = Image.new('RGB', (sum(allpx.values()), 1))
    q.putdata(list(allpx.elements()))
    pal_img = q.quantize(colors=min(n_colors, len(allpx)), method=Image.MEDIANCUT)
    pv = pal_img.getpalette()[:min(n_colors, len(allpx))*3]
    palette = [tuple(pv[i:i+3]) for i in range(0, len(pv), 3)]
    outline = min(edge.most_common(8), key=lambda kv: sum(kv[0]))[0] if edge else (20, 18, 16)
    n = max(1, abs(lx) + abs(ly))
    light = (round(-lx/n, 2), round(-ly/n, 2))  # 指向光源（亮面朝向）
    sats = [colorsys.rgb_to_hsv(*(v/255 for v in c))[1] for c in palette]
    return {'palette': palette, 'outline': outline, 'light': light,
            'sat_max': round(sorted(sats)[int(len(sats)*0.9)], 2) if sats else 1,
            # 模组整体有多暗：按像素数加权的亮度中位数
            'v_mid': round(sorted(max(c)/255 for c in allpx.elements())[sum(allpx.values())//2], 2) if allpx else 0.5}

def _remove_bg(im, tol=40):
    im = im.convert('RGBA'); W, H = im.size; px = im.load()
    corners = [px[0, 0], px[W-1, 0], px[0, H-1], px[W-1, H-1]]
    bg = Counter(c[:3] for c in corners).most_common(1)[0][0]
    if all(c[3] < 128 for c in corners): return im
    seen = set(); stack = [(0, 0), (W-1, 0), (0, H-1), (W-1, H-1)]
    while stack:
        x, y = stack.pop()
        if (x, y) in seen or not (0 <= x < W and 0 <= y < H): continue
        seen.add((x, y)); p = px[x, y]
        if max(abs(p[i]-bg[i]) for i in range(3)) > tol: continue
        px[x, y] = (0, 0, 0, 0)
        stack += [(x+1, y), (x-1, y), (x, y+1), (x, y-1)]
    return im

def _near(c, pal):
    # 先保色相、再保明暗：纯 RGB 最近色会把木头、红布都拉成灰
    h, s, v = colorsys.rgb_to_hsv(*(t/255 for t in c))
    def d(p):
        ph, ps, pv = colorsys.rgb_to_hsv(*(t/255 for t in p))
        dh = min(abs(ph-h), 1-abs(ph-h)) * 2
        w = min(s, ps) * 4
        return (dh*w)**2 + (ps-s)**2 * 1.5 + (pv-v)**2 * 3
    return min(pal, key=d)

def job(src, refs, size=None, out=None, fill=0.6):
    """tex.style 用：refs 可以写 模组.rwmod!路径；size 不给就用第一张参考的单帧大小。"""
    import fds_texedit
    paths, frame = [], None
    for r in refs:
        if '!' in r:
            p, fr = fds_texedit._from_mod(r); paths.append(p); frame = frame or fr
        else: paths.append(r)
    if size:
        tw, th = (int(v) for v in str(size).lower().split('x'))
    elif frame: tw, th = frame
    else:
        w, h = Image.open(paths[0]).size; tw = th = min(w, h)
    c = card(paths)
    if out is None: out = os.path.splitext(src)[0] + '_style.png'
    lock(src, c, (tw, th), out, fill=fill)
    s = 4; a = Image.open(src).convert('RGBA'); b = Image.open(out).convert('RGBA')
    a.thumbnail((tw*s, th*s))
    ref0 = Image.open(paths[0]).convert('RGBA').crop((0, 0, tw, th))
    cmp_ = Image.new('RGBA', (tw*s*3 + 40, th*s + 20), (40, 44, 52, 255))
    cmp_.alpha_composite(a, (10, 10))
    cmp_.alpha_composite(b.resize((tw*s, th*s), Image.NEAREST), (tw*s + 20, 10))
    cmp_.alpha_composite(ref0.resize((tw*s, th*s), Image.NEAREST), (tw*s*2 + 30, 10))
    os.makedirs('files/bench', exist_ok=True); cmp_.save('files/bench/preview.png')
    return {'ok': True, 'out': out, 'size': f'{tw}x{th}', 'light': c['light'], 'colors': len(c['palette']),
            'preview': 'files/bench/preview.png（左：原图 中：锁风格后 右：模组里的参考）'}

def lock(src, card_, size, out, shade=0.18, fill=None):
    im = Image.open(src) if isinstance(src, str) else src
    im = _remove_bg(im)
    bb = im.getbbox()
    if bb: im = im.crop(bb)
    # 缩到目标尺寸，保持比例，留 2px 给描边
    tw, th = size; w, h = im.size
    f = fill or card_.get('fill', 0.9)  # 物体占格子多大，和模组里其它单位一致
    k = min((tw-4)*f/w, (th-4)*f/h)
    nw, nh = max(1, int(w*k)), max(1, int(h*k))
    small = im.resize((nw, nh), Image.BOX)
    canvas = Image.new('RGBA', (tw, th)); canvas.alpha_composite(small, ((tw-nw)//2, (th-nh)//2))
    px = canvas.load()
    lx, ly = card_['light']; pal = [tuple(c) for c in card_['palette']]
    alpha = [[px[x, y][3] > 110 for x in range(tw)] for y in range(th)]
    vs = sorted(max(px[x, y][:3])/255 for y in range(th) for x in range(tw) if alpha[y][x])
    vk = (card_.get('v_mid', 0.5) / vs[len(vs)//2]) if vs and vs[len(vs)//2] > 0.05 else 1
    vk = max(0.4, min(1.6, vk))
    cache = {}
    out_im = Image.new('RGBA', (tw, th)); op = out_im.load()
    for y in range(th):
        for x in range(tw):
            if not alpha[y][x]: continue
            r, g, b, _ = px[x, y]
            # 按光照方向：朝光的边提亮、背光的边压暗
            nx, ny = x - round(lx), y - round(ly)
            fx, fy = x + round(lx), y + round(ly)
            lit = 0
            if not (0 <= nx < tw and 0 <= ny < th and alpha[ny][nx]): lit += 1
            if not (0 <= fx < tw and 0 <= fy < th and alpha[fy][fx]): lit -= 1
            h_, s, v = colorsys.rgb_to_hsv(r/255, g/255, b/255)
            s = min(s, card_.get('sat_max', 1))
            # 亮度整体拉到模组的水平（原图亮度中位数 → 模组的中位数）
            v = v * vk
            v = max(0, min(1, v + lit*shade))
            c = tuple(int(t*255) for t in colorsys.hsv_to_rgb(h_, s, v))
            if c not in cache:
                n_ = _near(c, pal)
                # 调色板里没有这个色相（比如模组里没有红布）：保留色相，只把饱和度压到模组的水平，别抹掉
                nh = colorsys.rgb_to_hsv(*(t/255 for t in n_))
                if s > 0.15 and min(abs(nh[0]-h_), 1-abs(nh[0]-h_)) > 0.06:
                    q = 24  # 量化一下，避免颜色太多
                    n_ = tuple(int(round(t/q)*q) if t < 250 else t for t in c)
                cache[c] = n_
            op[x, y] = cache[c] + (255,)
    # 描边：透明且贴着实体的像素，涂成描边色
    ol = tuple(card_['outline'])
    for y in range(th):
        for x in range(tw):
            if alpha[y][x]: continue
            if any(0 <= x+dx < tw and 0 <= y+dy < th and alpha[y+dy][x+dx] for dx, dy in ((1,0),(-1,0),(0,1),(0,-1))):
                op[x, y] = ol + (255,)
    out_im.save(out)
    return out
