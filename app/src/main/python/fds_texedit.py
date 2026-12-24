"""1.9.33 贴图指令编辑（tex.edit）
模型只写简单指令，程序管切帧、锁调色板、检查，弱模型也能改出风格统一的贴图。
"""
import colorsys, os
from PIL import Image

NAMES = {'红': 0, '橙': 28, '黄': 52, '绿': 115, '青': 180, '蓝': 220, '紫': 275, '粉': 320}
RGB = {'白': (235, 235, 235), '黑': (25, 25, 25), '灰': (110, 110, 110), '金': (210, 170, 60)}
OPS = '阵营色/换色/色相/叠加/翻转/点'

def _col(c):
    if isinstance(c, (list, tuple)): return tuple(int(v) for v in c[:3])
    c = str(c).strip()
    if c in RGB: return RGB[c]
    if c in NAMES:
        r, g, b = colorsys.hsv_to_rgb(NAMES[c]/360, .55, .6); return (int(r*255), int(g*255), int(b*255))
    c = c.lstrip('#')
    if len(c) != 6: raise ValueError('颜色写法不对：' + c + '（用 #a83232、[r,g,b] 或 红/蓝/金 这样的名字）')
    return tuple(int(c[i:i+2], 16) for i in (0, 2, 4))

def _hsv(p): return colorsys.rgb_to_hsv(*(q/255 for q in p[:3]))
def _rgb(h, s, v):
    r, g, b = colorsys.hsv_to_rgb(h % 1, max(0, min(1, s)), max(0, min(1, v))); return (int(r*255), int(g*255), int(b*255))

def _palette(im):
    return sorted({p[:3] for p in im.getdata() if p[3] > 0})

def _near(c, pal):
    return min(pal, key=lambda p: (p[0]-c[0])**2*2 + (p[1]-c[1])**2*4 + (p[2]-c[2])**2*3)

def _team(h, s):
    # 阵营色只动“有颜色”的地方，跳过皮肤/金属金黄（15~55度）和灰色
    return s >= .18 and not (15 <= h*360 <= 55)

def _map(im, pal, fn):
    px = im.load(); W, H = im.size; cache = {}
    for y in range(H):
        for x in range(W):
            p = px[x, y]
            if not p[3]: continue
            k = p[:3]
            if k not in cache: cache[k] = fn(k)
            if cache[k] is not None: px[x, y] = cache[k] + (p[3],)
    return pal + [v for v in cache.values() if v is not None]

def _ini_frames(text, W, H):
    """从单位 ini 里算单帧宽高：frame_width/frame_height，或 framePerDir + dirs。"""
    import re
    def g(k):
        m = re.search(r'^\s*(?:@global\s+)?' + k + r'\s*[:=]\s*(\d+)', text, re.M | re.I)
        return int(m.group(1)) if m else None
    w, h = g('frame_width'), g('frame_height')
    if w and h: return w, h
    per, dirs = g('framePerDir'), g('dirs')
    if per and W % per == 0:
        fw = W // per
        if dirs and H % dirs == 0 and H // dirs == fw: return fw, H // dirs
        return fw, (fw if H % fw == 0 else H)
    return None

def _from_mod(src):
    """src 写成 模组.rwmod!里面的/路径.png 时，自动取出来，并顺便读同文件夹的 ini 算帧尺寸。"""
    import zipfile, io
    mod, entry = src.split('!', 1)
    entry = entry.lstrip('/')
    z = zipfile.ZipFile(mod)
    names = z.namelist()
    if entry not in names:
        cand = [n for n in names if n.endswith('/' + entry) or n.endswith(entry)]
        if len(cand) != 1:
            raise ValueError('模组里找不到 ' + entry + ('（有多个同名，写全路径）' if cand else '（先用 ws.zip list 找准路径）'))
        entry = cand[0]
    folder = entry.rsplit('/', 1)[0] + '/' if '/' in entry else ''
    unit = folder.rstrip('/').rsplit('/', 1)[-1] or 'tex'
    os.makedirs('files/tex', exist_ok=True)
    local = 'files/tex/' + unit.replace(' ', '_') + '_' + entry.rsplit('/', 1)[-1]
    open(local, 'wb').write(z.read(entry))
    W, H = Image.open(local).size
    fr = None
    for n in names:
        if n.startswith(folder) and n.endswith('.ini') and '/' not in n[len(folder):]:
            fr = _ini_frames(z.read(n).decode('utf-8', 'replace'), W, H)
            if fr: break
    return local, fr

def edit(src, cmds, fw=None, fh=None, out=None, lock=True):
    auto = None
    if '!' in src:
        try: src, auto = _from_mod(src)
        except Exception as e: return {'ok': False, 'problems': [str(e)]}
    im = Image.open(src).convert('RGBA'); W, H = im.size
    if not fw and auto: fw, fh = auto
    fw = int(fw or H); fh = int(fh or H)
    probs, done = [], []
    if W % fw or H % fh:
        return {'ok': False, 'problems': [f'图 {W}x{H} 不是单帧 {fw}x{fh} 的整数倍，先看 ini 里的 frame_width/frame_height 或 framePerDir']}
    cols, rows = W // fw, H // fh
    pal = _palette(im)
    base_dir = os.path.dirname(src)
    for i, c in enumerate(cmds or []):
        if not isinstance(c, dict): probs.append(f'第{i+1}条不是 {{...}} 对象'); continue
        op = str(c.get('op', '')).strip()
        try:
            if op in ('阵营色', 'team'):
                tgt = c.get('color', '')
                if tgt not in NAMES: raise ValueError('color 只能是 ' + '/'.join(NAMES))
                th = NAMES[tgt]/360
                def f(k):
                    h, s, v = _hsv(k)
                    return _rgb(th, s, v) if _team(h, s) else None
                pal = _map(im, pal, f)
            elif op in ('换色', 'recolor'):
                a, b, t = _col(c['from']), _col(c['to']), int(c.get('tol', 24))
                ah, as_, av = _hsv(a); bh, bs, bv = _hsv(b)
                def f(k):
                    if max(abs(k[j]-a[j]) for j in range(3)) > t: return None
                    h, s, v = _hsv(k)  # 保留原来的明暗差
                    return _rgb(bh, bs + (s-as_), bv + (v-av))
                pal = _map(im, pal, f)
            elif op in ('色相', 'hue'):
                h1, h2 = c.get('range', [0, 360]); sh = float(c.get('shift', 0)); sm = float(c.get('sat', 1))
                def f(k):
                    h, s, v = _hsv(k)
                    if s < .12 or not (h1 <= h*360 <= h2): return None
                    return _rgb(h + sh/360, s*sm, v)
                pal = _map(im, pal, f)
            elif op in ('叠加', 'layer'):
                lp = str(c['layer']); lp = lp if os.path.isfile(lp) else os.path.join(base_dir, lp)
                L = Image.open(lp).convert('RGBA')
                dx, dy = int(c.get('dx', 0)), int(c.get('dy', 0))
                pal += _palette(L)
                if L.size == im.size:
                    cells = [(L.crop((x*fw, y*fh, x*fw+fw, y*fh+fh)), x, y) for y in range(rows) for x in range(cols)]
                elif L.size == (fw, fh):
                    cells = [(L, x, y) for y in range(rows) for x in range(cols)]
                else:
                    raise ValueError(f'层尺寸 {L.size[0]}x{L.size[1]} 既不是整张 {W}x{H} 也不是单帧 {fw}x{fh}')
                for cell, x, y in cells:
                    tile = Image.new('RGBA', (fw, fh)); tile.alpha_composite(cell, (0, 0))
                    shifted = Image.new('RGBA', (fw, fh)); shifted.paste(tile, (dx, dy), tile)
                    frame = im.crop((x*fw, y*fh, x*fw+fw, y*fh+fh)); frame.alpha_composite(shifted)
                    im.paste(frame, (x*fw, y*fh))
            elif op in ('翻转', 'flip'):
                out_im = Image.new('RGBA', im.size)
                for y in range(rows):
                    for x in range(cols):
                        out_im.paste(im.crop((x*fw, y*fh, x*fw+fw, y*fh+fh)).transpose(Image.FLIP_LEFT_RIGHT), (x*fw, y*fh))
                im = out_im
            elif op in ('点', 'pixel'):
                x, y, cc = int(c['x']), int(c['y']), _col(c['color'])
                if not (0 <= x < fw and 0 <= y < fh): raise ValueError(f'坐标 ({x},{y}) 超出单帧 {fw}x{fh}，左上角是 (0,0)')
                fr = c.get('frame', 'all'); px = im.load()
                for k in (range(cols*rows) if fr in ('all', '全部') else [int(fr)]):
                    px[(k % cols)*fw + x, (k // cols)*fh + y] = cc + (255,)
                pal.append(cc)
            else:
                raise ValueError(f'不认识 op "{op}"，只能用 {OPS}')
            done.append(op)
        except KeyError as e:
            probs.append(f'第{i+1}条（{op}）缺参数 {e}')
        except Exception as e:
            probs.append(f'第{i+1}条（{op}）：{e}')
    if lock:  # 吸附到调色板，半透明边改成硬边（像素风）
        px = im.load(); cache = {}
        for y in range(H):
            for x in range(W):
                p = px[x, y]
                if not p[3]: continue
                if p[3] < 128: px[x, y] = (0, 0, 0, 0); continue
                k = p[:3]
                if k not in cache: cache[k] = _near(k, pal)
                px[x, y] = cache[k] + (255,)
    for k in range(cols*rows):
        x0, y0 = (k % cols)*fw, (k // cols)*fh
        bb = im.crop((x0, y0, x0+fw, y0+fh)).getbbox()
        if bb is None: probs.append(f'帧{k} 是空的')
        elif bb[0] == 0 or bb[1] == 0 or bb[2] == fw or bb[3] == fh: probs.append(f'帧{k} 的图案贴到了格子边，可能被裁掉（叠加的 dx/dy 是不是太大）')
    if out is None:
        root, ext = os.path.splitext(src); out = root + '_edit.png'
    os.makedirs(os.path.dirname(out) or '.', exist_ok=True)
    im.save(out)
    # 对比图：上原图、下新图，前 4 帧放大 4 倍
    n = min(4, cols); s = 4
    orig = Image.open(src).convert('RGBA').crop((0, 0, fw*n, fh))
    cmp_ = Image.new('RGBA', (fw*n*s, fh*2*s), (40, 44, 52, 255))
    cmp_.alpha_composite(orig.resize((fw*n*s, fh*s), Image.NEAREST), (0, 0))
    cmp_.alpha_composite(im.crop((0, 0, fw*n, fh)).resize((fw*n*s, fh*s), Image.NEAREST), (0, fh*s))
    os.makedirs('files/bench', exist_ok=True); cmp_.save('files/bench/preview.png')
    return {'ok': not probs, 'out': out, 'frames': cols*rows, 'size': f'{W}x{H}', 'frame': f'{fw}x{fh}',
            'done': done, 'problems': probs[:15], 'preview': 'files/bench/preview.png'}
