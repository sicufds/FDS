package app.fds.core.kernel.fs

/**
 * 给 AI 写程序用的 phone 库（类 pathlib）。运行在沙盒里的「虚拟副本」上：
 * 读是真的读（经内核的只读系统调用），写只记进变更清单；后面的读能看到前面虚拟写的结果。
 * 程序结束时把清单交给内核；真正动手的只有内核。
 */
object PhoneLib {
    const val PY = """# FDS phone 库：程序即行动·文件地基（预演）
import json, base64, fnmatch, hashlib
import fds

_ops = []
_virt = {}


def _n(p):
    p = str(getattr(p, 'path', p)).strip().replace('\\', '/')
    for pre in ('手机:', '/storage/emulated/0', '/sdcard'):
        if p.startswith(pre):
            p = p[len(pre):]
    return '/'.join(x for x in p.split('/') if x and x != '.')


def _parent(p):
    return p.rsplit('/', 1)[0] if '/' in p else ''


def _map(p):
    if p in _virt:
        e = _virt[p]
        if e is None:
            return None
        if 'origin' in e:
            return ('real', e['origin'])
        return ('virt', e)
    parts = p.split('/')
    for k in range(len(parts) - 1, 0, -1):
        a = '/'.join(parts[:k])
        if a in _virt:
            e = _virt[a]
            if e is None:
                return None
            if 'origin' in e:
                return ('real', e['origin'] + '/' + '/'.join(parts[k:]))
            return None
    return ('real', p)


_stat_cache = {}


def _rstat(rp):
    if rp not in _stat_cache:
        _stat_cache[rp] = fds.call('__fs_stat', path=rp)
    return _stat_cache[rp]


def exists(p):
    p = _n(p)
    if p == '':
        return True
    m = _map(p)
    if m is None:
        return False
    if m[0] == 'virt':
        return True
    return bool(_rstat(m[1]).get('exists'))


def _info(p):
    m = _map(p)
    if m is None:
        raise FileNotFoundError(p)
    if m[0] == 'virt':
        e = m[1]
        return {'exists': True, 'dir': e.get('dir', False), 'size': len(e.get('text', '').encode('utf-8')), 'mtime': 0}
    s = _rstat(m[1])
    if not s.get('exists'):
        raise FileNotFoundError(p)
    return s


class P:
    def __init__(self, p):
        self.path = _n(p)

    def __str__(self):
        return self.path

    __repr__ = __str__

    def __truediv__(self, other):
        return P(self.path + '/' + str(other))

    def __eq__(self, o):
        return isinstance(o, P) and o.path == self.path

    def __hash__(self):
        return hash(self.path)

    @property
    def name(self):
        return self.path.rsplit('/', 1)[-1]

    @property
    def suffix(self):
        n = self.name
        return '.' + n.rsplit('.', 1)[1] if '.' in n.strip('.') else ''

    @property
    def stem(self):
        s = self.suffix
        return self.name[:-len(s)] if s else self.name

    @property
    def parent(self):
        return P(_parent(self.path))

    def exists(self):
        return exists(self.path)

    def is_dir(self):
        return exists(self.path) and bool(_info(self.path).get('dir'))

    def is_file(self):
        return exists(self.path) and not _info(self.path).get('dir')

    @property
    def size(self):
        return int(_info(self.path).get('size', 0))

    @property
    def mtime(self):
        return _info(self.path).get('mtime', 0)

    def iterdir(self):
        return iterdir(self.path)

    def glob(self, pattern, recursive=False):
        return glob(self.path, pattern, recursive)

    def read_bytes(self):
        m = _map(self.path)
        if m is None:
            raise FileNotFoundError(self.path)
        if m[0] == 'virt':
            return m[1].get('text', '').encode('utf-8')
        return base64.b64decode(fds.call('__fs_read', path=m[1]).get('b64', ''))

    def read_text(self, encoding='utf-8'):
        return self.read_bytes().decode(encoding, errors='replace')

    def sha256(self):
        m = _map(self.path)
        if m is None:
            raise FileNotFoundError(self.path)
        if m[0] == 'virt':
            return hashlib.sha256(m[1].get('text', '').encode('utf-8')).hexdigest()
        return fds.call('__fs_hash', path=m[1]).get('sha256')

    def mkdir(self):
        return mkdir(self.path)

    def move(self, to):
        return move(self.path, to)

    def copy(self, to):
        return copy(self.path, to)

    def rename(self, new_name):
        return rename(self.path, new_name)

    def trash(self):
        return trash(self.path)

    def write_text(self, text):
        return write_text(self.path, text)


def path(p):
    return P(p)


def iterdir(d):
    d = _n(d)
    m = _map(d) if d else ('real', '')
    if m is None:
        raise FileNotFoundError(d)
    names = []
    if m[0] == 'real':
        for it in fds.call('__fs_list', path=m[1]).get('items', []):
            child = (d + '/' if d else '') + it['name']
            rp = (m[1] + '/' if m[1] else '') + it['name']
            _stat_cache.setdefault(rp, {'exists': True, 'dir': it.get('dir', False), 'size': it.get('size', 0), 'mtime': it.get('mtime', 0)})
            if exists(child):
                names.append(child)
    for k, v in _virt.items():
        if v is not None and _parent(k) == d and k not in names:
            names.append(k)
    return [P(x) for x in sorted(names)]


def glob(d, pattern='*', recursive=False):
    out = []
    for f in iterdir(d):
        if fnmatch.fnmatch(f.name.lower(), pattern.lower()):
            out.append(f)
        if recursive and f.is_dir():
            out.extend(glob(f.path, pattern, True))
    return out


def walk(d):
    return [f for f in glob(d, '*', True) if not f.is_dir()]


def _need_parent(p):
    par = _parent(p)
    if par and not exists(par):
        raise FileNotFoundError('文件夹不存在（先 mkdir）：' + par)


def mkdir(p):
    p = _n(p)
    if exists(p):
        if not _info(p).get('dir'):
            raise FileExistsError('同名文件已存在：' + p)
        return P(p)
    parts = p.split('/')
    for k in range(1, len(parts) + 1):
        a = '/'.join(parts[:k])
        if not exists(a):
            _ops.append({'op': 'mkdir', 'path': a})
            _virt[a] = {'dir': True}
    return P(p)


def _entry(src):
    m = _map(src)
    if m is None:
        raise FileNotFoundError(src)
    if m[0] == 'real':
        if not _rstat(m[1]).get('exists'):
            raise FileNotFoundError(src)
        return {'origin': m[1]}
    return dict(m[1])


def move(src, to):
    src, to = _n(src), _n(to)
    if exists(to):
        raise FileExistsError('目标已存在：' + to)
    _need_parent(to)
    e = _entry(src)
    _ops.append({'op': 'move', 'path': src, 'to': to})
    _virt[to] = e
    _virt[src] = None
    return P(to)


def copy(src, to):
    src, to = _n(src), _n(to)
    if exists(to):
        raise FileExistsError('目标已存在：' + to)
    _need_parent(to)
    e = _entry(src)
    _ops.append({'op': 'copy', 'path': src, 'to': to})
    _virt[to] = e
    return P(to)


def rename(p, new_name):
    p = _n(p)
    par = _parent(p)
    return move(p, (par + '/' if par else '') + str(new_name))


def write_text(p, text):
    p = _n(p)
    if exists(p):
        raise FileExistsError('文件已存在：' + p)
    _need_parent(p)
    _ops.append({'op': 'write_text', 'path': p, 'text': str(text)})
    _virt[p] = {'dir': False, 'text': str(text)}
    return P(p)


def trash(p):
    p = _n(p)
    if not exists(p):
        raise FileNotFoundError(p)
    _ops.append({'op': 'trash', 'path': p})
    _virt[p] = None


def _flush():
    fds.call('__fs_manifest', ops=_ops)
"""

    /** 为了让 `from phone import files` 和 `import phone` 都能用：phone 包里的 files 就是上面这个模块。 */
    const val INIT = "from . import files\n"
}
