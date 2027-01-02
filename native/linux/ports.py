# 本机端口：自己开的能连，环境外面开的（test.sh 里的 18765）连不到，走哪个本机地址都一样
import socket
def dial(to, fam=socket.AF_INET):
    s = socket.socket(fam); s.settimeout(5)
    try: s.connect(to); return 'open'
    except OSError as e: return 'refused' if e.errno == 111 else 'error %s' % e.errno
    finally: s.close()
a = socket.socket(); a.bind(('127.0.0.1', 0)); a.listen(4); own = dial(('127.0.0.1', a.getsockname()[1]))
b = socket.socket(); b.listen(4); auto = dial(('127.0.0.1', b.getsockname()[1]))
u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.connect(('192.0.2.1', 9)); lan = u.getsockname()[0]
out = [dial((h, 18765)) for h in ('127.0.0.1', '127.9.9.9', '0.0.0.0', lan)]
try: out.append(dial(('::ffff:127.0.0.1', 18765), socket.AF_INET6))
except OSError: pass
print('ports', own, auto, out); assert own == auto == 'open' and set(out) == {'refused'}
