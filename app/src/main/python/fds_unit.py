"""1.9.39 铁锈单位 ini 预览：把一个单位的 ini 画成一张图（车身 + 腿 + 炮塔 + 贴花），不进游戏就能看。
用来做“ini 拼装新单位”：用 mod 里现成的图重新组合，不画新像素，画风天然一致。
路径：工作区里的 ini，或 模组.rwmod!里面/xx.ini；也支持解开的文件夹。
"""
import os, re, io, zipfile
from PIL import Image

class Src:
    """统一读文件：压缩包里的或磁盘上的。"""
    def __init__(self, path):
        if '!' in path:
            mod, inner = path.split('!', 1)
            self.z = zipfile.ZipFile(mod); self.names = self.z.namelist()
            inner = inner.lstrip('/')
            if inner not in self.names:
                c = [n for n in self.names if n.endswith(inner)]
                if len(c) != 1: raise ValueError('模组里找不到（或不唯一）：' + inner)
                inner = c[0]
            self.ini = inner
            # 模组根：有 mod-info.txt 的那层，没有就压缩包根
            roots = [n[:-len('mod-info.txt')] for n in self.names if n.endswith('mod-info.txt')]
            self.root = min(roots, key=len) if roots else ''
        else:
            self.z = None; self.ini = path
            r = os.path.dirname(path)
            while r and not os.path.exists(os.path.join(r, 'mod-info.txt')) and os.path.dirname(r) != r and r.count('/') > 1:
                r = os.path.dirname(r)
            self.root = r + '/' if os.path.exists(os.path.join(r, 'mod-info.txt')) else os.path.dirname(path) + '/'
    def read(self, p):
        if self.z:
            p = os.path.normpath(p).replace('\\', '/')
            if p in self.names: return self.z.read(p)
            low = {n.lower(): n for n in self.names}
            if p.lower() in low: return self.z.read(low[p.lower()])
            return None
        return open(p, 'rb').read() if os.path.isfile(p) else None
    def resolve(self, ref, base_dir):
        ref = ref.strip()
        if not ref or ref.upper() in ('NONE', 'AUTO') or ref.upper().startswith('SHARED:') or ref.upper().startswith('CORE:'): return None
        if ref.upper().startswith('ROOT:'):
            return os.path.join(self.root, ref[5:].replace('\\', '/').lstrip('/'))
        return os.path.join(base_dir, ref.replace('\\', '/'))

def parse_ini(text):
    secs, cur = {}, None
    for line in text.splitlines():
        s = line.strip()
        mg = re.match(r'^@global\s+([^:=\s]+)\s*[:=]\s*(.*)$', s)
        if mg: secs.setdefault('@global', {})[mg.group(1)] = mg.group(2).strip(); continue
        if not s or s.startswith('#') or s.startswith('@'): continue
        m = re.match(r'^\[(.+)\]$', s)
        if m: cur = secs.setdefault(m.group(1).strip(), {}); continue
        if cur is None: continue
        m = re.match(r'^([^:=]+)[:=](.*)$', s)
        if m: cur[m.group(1).strip()] = m.group(2).strip()
    return secs

def load_unit(src, ini_path, depth=0):
    raw = src.read(ini_path)
    if raw is None: raise ValueError('读不到 ' + ini_path)
    secs = parse_ini(raw.decode('utf-8', 'replace'))
    base = os.path.dirname(ini_path)
    cf = secs.get('core', {}).get('copyFrom')
    if cf and depth < 4:
        merged = {}
        for part in cf.split(','):
            p = src.resolve(part, base)
            if p and src.read(p) is not None:
                for k, v in load_unit(src, p, depth+1)[0].items(): merged.setdefault(k, {}).update(v)
        for k, v in secs.items(): merged.setdefault(k, {}).update(v)
        secs = merged
    return secs, base

def _img(src, ref, base):
    p = src.resolve(ref, base)
    if not p: return None
    b = src.read(p)
    return Image.open(io.BytesIO(b)).convert('RGBA') if b else None

def _num(v, d=0.0):
    try: return float(str(v).split()[0])
    except Exception: return d

def _frame(im, fw=None, fh=None, total=None):
    if im is None: return None
    W, H = im.size
    if fw and fh: return im.crop((0, 0, min(fw, W), min(fh, H)))
    if total and total > 1: return im.crop((0, 0, W // total, H))
    if W > H * 1.5 and W % H == 0: return im.crop((0, 0, H, H))  # 横排帧条取第一帧
    return im

def render(path, out, scale=3):
    src = Src(path)
    secs, base = load_unit(src, src.ini)
    g = secs.get('graphics', {})
    notes = []
    body = _frame(_img(src, g.get('image', ''), base), int(_num(g.get('image_frameWidth', g.get('frame_width', 0)))) or None,
                  int(_num(g.get('image_frameHeight', g.get('frame_height', 0)))) or None, int(_num(g.get('total_frames', 0))) or None)
    if body is None: notes.append('没找到车身图（graphics.image）')
    size = 200
    if body: size = max(size, int(max(body.size) * 2.2))
    canvas = Image.new('RGBA', (size, size)); c = size // 2
    def paste(im, x, y, rot=0):
        if im is None: return
        if rot: im = im.rotate(rot, expand=True, resample=Image.NEAREST)
        canvas.alpha_composite(im, (int(c + x - im.width / 2), int(c + y - im.height / 2)))
    layers = []
    for name, s in secs.items():
        low = name.lower()
        if low.startswith('leg_') or low.startswith('arm_'):
            ref = s.get('image') or g.get('image_leg' if low.startswith('leg_') else 'image_arm', '')
            layers.append((0 if low.startswith('leg_') else 2, name, _frame(_img(src, ref, base)), _num(s.get('x')), _num(s.get('y'))))
    layers.append((1, 'body', body, 0, 0))
    timg = g.get('image_turret', '')
    for name, s in secs.items():
        if name.lower().startswith('turret_'):
            if s.get('invisible', '').lower() == 'true': continue
            ref = s.get('image', timg)
            im = _frame(_img(src, ref, base), None, None, int(_num(s.get('total_frames', 0))) or None)
            if im is None and ref and ref.upper() != 'NONE': notes.append(name + ' 的图没找到：' + ref)
            layers.append((3, name, im, _num(s.get('x')), _num(s.get('y'))))
    for name, s in secs.items():
        if name.lower().startswith('decal_'):
            # 只画“一直显示”的贴花；血条、选中框、状态图标、有条件才显示的都跳过
            if re.search(r'select|hp|health|shield|notif|reveal|buff|motivat|fire|bar|icon|banner', name, re.I): continue
            if any('onditional' in k for k in s) or s.get('isVisible', 'true').strip().lower() != 'true': continue
            fw = int(_num(s.get('frame_width', g.get('frame_width', 0)))) or None
            fh = int(_num(s.get('frame_height', g.get('frame_height', 0)))) or None
            im0 = _img(src, s.get('image', ''), base)
            gl = secs.get('@global', {})
            if im0 is not None and not fw and _num(gl.get('framePerDir')) > 0:
                fw = int(im0.width // _num(gl.get('framePerDir'))); fh = int(im0.height // max(1, _num(gl.get('dirs'), 1)))
            im = _frame(im0, fw, fh)
            layers.append((4 if s.get('layer', '') != 'beforeBody' else 0, name, im,
                           _num(s.get('xOffsetAbsolute', s.get('xOffsetRelative', 0))), _num(s.get('yOffsetAbsolute', s.get('yOffsetRelative', 0)))))
    for _, name, im, x, y in sorted(layers, key=lambda t: t[0]):
        paste(im, x, y)
    bb = canvas.getbbox()
    if bb:
        pad = 6; canvas = canvas.crop((max(0, bb[0]-pad), max(0, bb[1]-pad), min(size, bb[2]+pad), min(size, bb[3]+pad)))
    bg = Image.new('RGBA', canvas.size, (52, 60, 46, 255)); bg.alpha_composite(canvas)
    bg = bg.resize((bg.width * scale, bg.height * scale), Image.NEAREST)
    os.makedirs(os.path.dirname(out) or '.', exist_ok=True); bg.save(out)
    used = [n for _, n, im, _, _ in layers if im is not None]
    return {'ok': body is not None, 'out': out, 'layers': used, 'notes': notes[:8],
            'name': secs.get('core', {}).get('displayText', secs.get('core', {}).get('name', ''))}

def parts(mod, query='', limit=60):
    """列出模组里可以拿来拼的零件：哪些单位、各自有什么图（车身/炮塔/腿）。"""
    z = zipfile.ZipFile(mod); out = []
    for n in z.namelist():
        if not n.endswith('.ini') or (query and query.lower() not in n.lower()): continue
        try: secs = parse_ini(z.read(n).decode('utf-8', 'replace'))
        except Exception: continue
        g = secs.get('graphics', {})
        if not g.get('image'): continue
        has = ['车身']
        if g.get('image_turret', 'NONE').upper() != 'NONE' or any(k.startswith('turret_') and v.get('image') for k, v in secs.items()): has.append('炮塔')
        if any(k.startswith('leg_') for k in secs): has.append('腿')
        if any(k.startswith('arm_') for k in secs): has.append('臂')
        out.append(n + '  [' + '/'.join(has) + ']  ' + secs.get('core', {}).get('displayText', '')[:20])
        if len(out) >= limit: break
    return out
