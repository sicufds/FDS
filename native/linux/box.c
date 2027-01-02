// 环境里每个程序的底座：装载程序，并接住它不能自己做的系统调用，转给管家（gate.c）或在这里应付掉。
// 不依赖任何系统库，固定放在一个不会和程序冲突的地址。它和程序在同一块内存里，程序弄坏它只会弄坏自己。
#include "wire.h"
#include <asm/unistd.h>
#include <asm/stat.h>
#include <linux/stat.h>
#include <asm/signal.h>
#include <asm/siginfo.h>
#include <asm/sigcontext.h>
#include <asm/ucontext.h>
#include <linux/audit.h>
#include <linux/auxvec.h>
#include <linux/elf.h>
#include <linux/errno.h>
#include <linux/fcntl.h>
#include <linux/filter.h>
#include <linux/mman.h>
#include <linux/prctl.h>
#include <linux/seccomp.h>
#include <stddef.h>

typedef long s64; typedef unsigned long u64; typedef unsigned u32; typedef struct ucontext ucontext_t; typedef u64 __attribute__((aligned(1), may_alias)) any64;
#define AF_UNIX 1
#define SOL_SOCKET 1

// ---- 唯一可以直接进系统的一小段。过滤表按地址放行它 ----
#if defined(__x86_64__)
__asm__(".section .stub,\"ax\"\n.globl raw\nraw:\n mov %rdi,%rax\n mov %rsi,%rdi\n mov %rdx,%rsi\n mov %rcx,%rdx\n mov %r8,%r10\n mov %r9,%r8\n mov 8(%rsp),%r9\n syscall\n ret\n.globl back\nback:\n mov $15,%eax\n syscall\n.globl stub_end\nstub_end:\n.text\n");
#define ARCH AUDIT_ARCH_X86_64
#define EMACH EM_X86_64
#else
__asm__(".section .stub,\"ax\"\n.globl raw\nraw:\n mov x8,x0\n mov x0,x1\n mov x1,x2\n mov x2,x3\n mov x3,x4\n mov x4,x5\n mov x5,x6\n svc #0\n ret\n.globl stub_end\nstub_end:\n.text\n");
#define ARCH AUDIT_ARCH_AARCH64
#define EMACH EM_AARCH64
#endif
#pragma GCC visibility push(hidden)
s64 raw(s64 n, s64 a, s64 b, s64 c, s64 d, s64 e, s64 f); extern char stub_end[]; void back(void);
#define S6(n, a, b, c, d, e, f) raw(n, (s64)(a), (s64)(b), (s64)(c), (s64)(d), (s64)(e), (s64)(f))
#define S4(n, a, b, c, d) S6(n, a, b, c, d, 0, 0)
#define S3(n, a, b, c) S6(n, a, b, c, 0, 0, 0)
#define S2(n, a, b) S6(n, a, b, 0, 0, 0, 0)
#define S1(n, a) S6(n, a, 0, 0, 0, 0, 0)
#define S0(n) S6(n, 0, 0, 0, 0, 0, 0)

void *memcpy(void *d, const void *s, size_t n) { char *a = d; const char *b = s; while (n >= 8) { *(any64 *)a = *(const any64 *)b; a += 8; b += 8; n -= 8; } while (n--) *a++ = *b++; return d; }
void *memmove(void *d, const void *s, size_t n) { char *a = d; const char *b = s; if (a <= b) return memcpy(d, s, n); while (n--) a[n] = b[n]; return d; }
void *memset(void *d, int c, size_t n) { char *a = d; while (n--) { *a++ = c; __asm__ volatile("" : : : "memory"); } return d; }
static size_t len(const char *s) { size_t n = 0; while (s[n]) n++; return n; }
static int eq(const char *a, const char *b) { while (*a && *a == *b) a++, b++; return *a == *b; }
static int pre(const char *a, const char *b) { while (*b) if (*a++ != *b++) return 0; return 1; }
static char *put(char *d, const char *s) { while ((*d = *s)) d++, s++; return d; }
static int num(const char **p) { int n = 0, any = 0; while (**p >= '0' && **p <= '9') { n = n * 10 + *(*p)++ - '0'; any = 1; } return any ? n : -1; }
static char *dec(char *d, u64 n) { char t[24]; int k = 0; do t[k++] = '0' + n % 10; while (n /= 10); while (k) *d++ = t[--k]; *d = 0; return d; }
static void die(const char *m) { S3(__NR_write, 2, "box: ", 5); S3(__NR_write, 2, m, len(m)); S3(__NR_write, 2, "\n", 1); S1(__NR_exit_group, 126); }

// ---- 和管家说话。每个线程一条连接 ----
#define SLOTS 512
#define ALT 65536
// alt：接系统调用时用的栈。程序自己的栈可能只有 5 KB（musl 启动子程序时），ARM 上光保存现场就要 4.6 KB
struct slot { int tid, pid, fd, guest, guestpid, pad[3]; char scratch[32768], alt[ALT], p1[MAXP * 2], p2[MAXP * 2], out[sizeof(struct rep) + PAYLOAD + 64]; };
static struct slot slots[SLOTS] __attribute__((aligned(4096)));
static char EXE[MAXP];   // 现在这个程序在环境里的路径
struct iov { void *p; size_t n; }; struct msg { void *name; u32 nl; u32 pad; struct iov *v; size_t vn; void *c; size_t cn; u32 flags; u32 pad2; }; struct cm { size_t n; int level, type; int fd; int pad; };

static struct slot *mine(void) {
  int tid = S0(__NR_gettid), pid = S0(__NR_getpid); u32 h = tid % SLOTS; struct slot *s = 0;
  for (u32 i = 0; i < SLOTS; i++) { struct slot *q = &slots[(h + i) % SLOTS]; int t = __atomic_load_n(&q->tid, __ATOMIC_ACQUIRE); if (t == tid) { s = q; break; } if (!t) break; }
  if (s && s->pid == pid) return s;
  if (!s) for (int pass = 0; pass < 2 && !s; pass++) for (u32 i = 0; i < SLOTS; i++) { struct slot *q = &slots[(h + i) % SLOTS]; int t = __atomic_load_n(&q->tid, __ATOMIC_ACQUIRE);
      // 第二遍：线程已经没了的位置可以接着用
      if (t && !(pass && S3(__NR_tgkill, q->pid, t, 0) == -ESRCH && (!q->guest || S3(__NR_tgkill, q->guestpid, q->guest, 0) == -ESRCH))) continue;
      int was = q->pid, fd = q->fd; if (!__atomic_compare_exchange_n(&q->tid, &t, tid, 0, __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
      if (t && was == pid) S1(__NR_close, fd); q->guest = 0; s = q; break; }
  if (!s) die("too many threads");
  int p[2]; if (S4(__NR_socketpair, AF_UNIX, 5 | O_CLOEXEC, 0, p) < 0) die("socketpair");
  s->fd = S3(__NR_fcntl, p[0], F_DUPFD_CLOEXEC, FD_CONN); s->pid = pid; S1(__NR_close, p[0]); if (s->fd < 0) die("no room for a connection");
  char b = 1; struct iov v = {&b, 1}; struct cm c = {sizeof(size_t) + 12, SOL_SOCKET, 1, p[1], 0}; struct msg m = {0, 0, 0, &v, 1, &c, sizeof c, 0, 0};
  if (S3(__NR_sendmsg, FD_DOOR, &m, 0x4000) < 0) die("the helper is gone"); S1(__NR_close, p[1]); return s;
}

struct call { u32 op; int a; u32 b; u64 c; const char *p1; const void *p2; u32 n2; int fd; int got; u32 kind; u32 n; char *out; };
static s64 ask(struct slot *s, struct call *k) {
  struct req q = {k->op, k->a, k->b, k->p1 ? len(k->p1) + 1 : 0, k->c, k->n2, 0}; struct iov v[3] = {{&q, sizeof q}, {(void *)k->p1, q.n1}, {(void *)k->p2, k->n2}};
  struct cm c = {sizeof(size_t) + 12, SOL_SOCKET, 1, k->fd, 0}; struct msg m = {0, 0, 0, v, 3, k->fd >= 0 ? &c : 0, k->fd >= 0 ? sizeof c : 0, 0, 0}; s64 r;
  do r = S3(__NR_sendmsg, s->fd, &m, 0x4000); while (r == -EINTR); if (r < 0) return r == -EPIPE ? -EIO : r;
  struct iov w = {s->out, sizeof s->out}; c.n = 0; struct msg i = {0, 0, 0, &w, 1, &c, sizeof c, 0, 0}; do r = S3(__NR_recvmsg, s->fd, &i, 0x40000000); while (r == -EINTR); if (r < (s64)sizeof(struct rep)) return -EIO;
  struct rep *p = (void *)s->out; k->got = i.cn && c.n ? c.fd : -1; k->kind = p->kind; k->n = p->n; k->out = s->out + sizeof *p; return p->ret;
}
#define ASK(...) ({ struct call _k = {__VA_ARGS__}; if (!_k.fd) _k.fd = -1; k = _k; r = ask(s, &k); })

// ---- 文件夹：一块记着路径的内存文件 ----
static s64 mkdirfd(const char *path, int flags) { struct { u64 magic, end; u32 len, pad; } h = {DIR_MAGIC, DIR_HDR, len(path), 0};
  s64 f = S2(__NR_memfd_create, "dir", flags & O_CLOEXEC ? 1 : 0); if (f < 0) return f; S4(__NR_pwrite64, f, &h, sizeof h, 0); S4(__NR_pwrite64, f, path, h.len + 1, offsetof(struct dirhdr, path)); s64 e = S2(__NR_ftruncate, f, DIR_SIZE); if (e < 0) { S1(__NR_close, f); return e; } return f; }
/** 返回路径长度；不是这种文件夹返回 -ENOTDIR。 */
static s64 dirpath(int fd, char *o) { struct { u64 magic, end; u32 n, pad; char p[240]; } h; s64 r = S4(__NR_pread64, fd, &h, sizeof h, 0);
  if (r == (s64)sizeof h && h.magic == DIR_MAGIC && h.n < MAXP) { if (h.n < 240) memcpy(o, h.p, h.n + 1); else S4(__NR_pread64, fd, o, h.n + 1, offsetof(struct dirhdr, path)); return h.n; }
  // /proc 之类由隔离进程自己打开的真文件夹
  char l[40]; dec(put(l, "/proc/self/fd/"), fd); r = S4(__NR_readlinkat, AT_FDCWD, l, o, MAXP - 1); if (r < 0) return fd == FD_CWD ? -ENOENT : -EBADF; o[r] = 0; return pre(o, "/proc") || pre(o, "/sys") || pre(o, "/dev") ? r : -ENOTDIR; }

/** 得到完整路径。 */
static s64 full(int dfd, const char *p, char *o) { if (!p) return -EFAULT; if (p[0] == '/') { size_t n = len(p); if (n >= MAXP) return -ENAMETOOLONG; memcpy(o, p, n + 1); } else { if (!p[0]) return -ENOENT; s64 r = dirpath(dfd == AT_FDCWD ? FD_CWD : dfd, o); if (r < 0) return r; size_t n = len(p); if (r + n + 2 > MAXP) return -ENAMETOOLONG; if (r > 1) o[r++] = '/'; else r = 1; memcpy(o + r, p, n + 1); }
  // 标准输入输出的几个别名
  if (pre(o, "/dev/")) { if (eq(o, "/dev/stdin")) put(o, "/proc/self/fd/0"); else if (eq(o, "/dev/stdout")) put(o, "/proc/self/fd/1"); else if (eq(o, "/dev/stderr")) put(o, "/proc/self/fd/2"); else if (pre(o, "/dev/fd")) { char t[64]; if (len(o) < 50) { put(put(t, "/proc/self/fd"), o + 7); put(o, t); } } }
  return 0; }

/** /proc/self/… 里和环境有关的几项。返回：0 不是；1 = o 里是真正的路径；2 = 是 fd/N，编号在 *fd。 */
static int own(const char *p, char *o, int *fd) { const char *q = p; if (pre(q, "/proc/self/")) q += 11; else if (pre(q, "/proc/thread-self/")) q += 18; else if (pre(q, "/proc/")) { q += 6; int n = num(&q); if (n < 0 || *q != '/' || n != S0(__NR_getpid)) return 0; q++; } else return 0;
  if (pre(q, "task/")) { q += 5; if (num(&q) < 0 || *q++ != '/') return 0; }
  if (pre(q, "exe") && !q[3]) { put(o, EXE); return 1; } if (pre(q, "root") && (!q[4] || q[4] == '/')) { q += 4; put(o, *q ? q : "/"); return 1; }
  if (pre(q, "cwd") && (!q[3] || q[3] == '/')) { q += 3; s64 n = dirpath(FD_CWD, o); if (n < 0 || n + len(q) + 1 >= MAXP) return 0; if (n == 1 && *q) n = 0; put(o + n, q); return 1; }
  if (pre(q, "fd/")) { q += 3; int n = num(&q); if (n >= 0 && !*q) { *fd = n; return 2; } } return 0; }

static void tostat(struct stat *o, const struct wstat *w) { memset(o, 0, sizeof *o); o->st_dev = w->dev; o->st_ino = w->ino; o->st_mode = w->mode; o->st_nlink = w->nlink; o->st_rdev = w->rdev; o->st_size = w->size; o->st_blksize = w->blksize; o->st_blocks = w->blocks;
  o->st_atime = w->at; o->st_atime_nsec = w->atn; o->st_mtime = w->mt; o->st_mtime_nsec = w->mtn; o->st_ctime = w->ct; o->st_ctime_nsec = w->ctn; }

static s64 statpath(struct slot *s, const char *p, int nofollow, struct stat *o) { struct call k; s64 r; char *t = s->p2; int fd;
  for (int i = 0; i < 2; i++) { int w = nofollow ? 0 : own(p, t, &fd); if (w == 2) { r = S2(__NR_fstat, fd, o); goto done; } if (w == 1) p = t; else if (pre(p, "/proc/") || pre(p, "/sys/")) break;
    ASK(.op = OP_STAT, .a = nofollow, .p1 = p); if (r < 0) return r; if (k.kind != K_NATIVE) { struct wstat ws; memcpy(&ws, k.out, sizeof ws); tostat(o, &ws); return 0; } memcpy(s->p1, k.out, k.n); p = s->p1; }
  r = S4(__NR_newfstatat, AT_FDCWD, p, o, nofollow ? AT_SYMLINK_NOFOLLOW : 0);
done: if (!r) { o->st_uid = o->st_gid = 0; if (o->st_size == (s64)DIR_SIZE && dirpath(fd, s->p1) >= 0) return statpath(s, s->p1, 0, o); } return r; }

static s64 fdstat(struct slot *s, int fd, struct stat *o) { s64 r = S2(__NR_fstat, fd, o); if (r < 0) return r; o->st_uid = o->st_gid = 0; if (o->st_size == (s64)DIR_SIZE && dirpath(fd, s->p1) >= 0) return statpath(s, s->p1, 0, o); return 0; }

static s64 openpath(struct slot *s, const char *p, int fl, int mode) { struct call k; s64 r; int fd, um = 0; if (fl & O_CREAT) { um = S1(__NR_umask, 077); S1(__NR_umask, um); } if ((fl & __O_TMPFILE) == __O_TMPFILE) return -EOPNOTSUPP;
  for (int i = 0; i < 2; i++) { int w = own(p, s->p2, &fd);
    if (w == 2) { struct stat st; if ((r = S2(__NR_fstat, fd, &st)) < 0) return r; if (st.st_size == (s64)DIR_SIZE && dirpath(fd, s->p2) >= 0) p = s->p2; else if ((st.st_mode & S_IFMT) == S_IFREG) { k = (struct call){.op = OP_REOPEN, .a = fl, .fd = fd}; r = ask(s, &k); if (r < 0) goto native; goto file; } else { r = S4(__NR_openat, AT_FDCWD, p, fl, mode); return r < 0 ? S3(__NR_fcntl, fd, fl & O_CLOEXEC ? F_DUPFD_CLOEXEC : F_DUPFD, 0) : r; } }
    else if (w == 1) p = s->p2; else if (pre(p, "/proc/") || pre(p, "/sys/")) goto native;
    ASK(.op = OP_OPEN, .a = fl, .b = mode & ~um, .p1 = p); if (r < 0) return r; if (k.kind != K_NATIVE) break; memcpy(s->p1, k.out, k.n); p = s->p1; if (i || !(pre(p, "/proc/"))) goto native; }
  if (k.kind == K_DIR) return mkdirfd(k.out, fl);
file: if (k.got < 0) return -EIO; if (!(fl & O_CLOEXEC)) S3(__NR_fcntl, k.got, F_SETFD, 0); return k.got;
native: return S4(__NR_openat, AT_FDCWD, p, fl, mode); }

static s64 list(struct slot *s, int fd, char *o, u64 room) { s64 pos = S3(__NR_lseek, fd, 0, 1), r; struct call k; struct { u64 magic, end; u32 len, pad; } h; if (dirpath(fd, s->p1) < 0 || (r = S4(__NR_pread64, fd, &h, 24, 0)) != 24 || h.magic != DIR_MAGIC) return S3(__NR_getdents64, fd, o, room);
  if (pos < DIR_HDR) { h.end = DIR_HDR; int more = 0; do { ASK(.op = OP_LIST, .a = more, .p1 = s->p1); if (r < 0) return r; if (k.kind == K_NATIVE) return 0;
        // 每一项记下「下一项在哪」，seekdir 才能用
        for (u32 i = 0; i < k.n;) { unsigned short l; memcpy(&l, k.out + i + 16, 2); u64 next = h.end + i + l; memcpy(k.out + i + 8, &next, 8); i += l; }
        S4(__NR_pwrite64, fd, k.out, k.n, h.end); h.end += k.n; more = 1; } while (r == 1); S4(__NR_pwrite64, fd, &h, 16, 0); pos = DIR_HDR; }
  u64 want = h.end - pos; if ((s64)want <= 0) return 0; if (want > room) want = room; if (want > PAYLOAD) want = PAYLOAD; char *b = s->out; r = S4(__NR_pread64, fd, b, want, pos); if (r < 0) return r; u64 n = 0; while (n + 19 <= (u64)r) { unsigned short l; memcpy(&l, b + n + 16, 2); if (!l || n + l > (u64)r) break; n += l; }
  if (!n) return -EINVAL; memcpy(o, b, n); S3(__NR_lseek, fd, pos + n, 0); return n; }

// ---- 把文件里的代码装进内存：隔离进程不能直接把别人给的文件当代码映射 ----
#ifdef STRICT   // 普通 Linux 上测试时，装作和隔离进程一样不许
#define MAPCODE(...) -EACCES
#else
#define MAPCODE(...) S6(__NR_mmap, __VA_ARGS__)
#endif
static s64 codemap(u64 at, u64 n, int prot, int fl, int fd, u64 off) { s64 r = prot & PROT_EXEC ? MAPCODE(at, n, prot, fl, fd, off) : S6(__NR_mmap, at, n, prot, fl, fd, off); if (r != -EACCES && r != -EPERM) return r;
  u64 p = r = S6(__NR_mmap, at, n, PROT_READ | PROT_WRITE, (fl & (MAP_FIXED | MAP_FIXED_NOREPLACE)) | MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (r < 0 && r > -4096) return r;
  for (u64 d = 0; d < n;) { r = S4(__NR_pread64, fd, p + d, n - d, off + d); if (r == -EINTR) continue; if (r <= 0) break; d += r; }
#if defined(__aarch64__)
  if (prot & PROT_EXEC) for (u64 a = p & ~63ul; a < p + n; a += 64) __asm__ volatile("dc cvau, %0\n dsb ish\n ic ivau, %0" : : "r"(a)); __asm__ volatile("dsb ish\n isb");
#endif
  r = S3(__NR_mprotect, p, n, prot); return r < 0 ? r : (s64)p; }
static s64 codeprotect(u64 at, u64 n, int prot) { s64 r = S3(__NR_mprotect, at, n, prot); if (r != -EACCES || !n) return r; n = (n + 4095) & ~4095ul;
  if ((r = S3(__NR_mprotect, at, n, PROT_READ)) < 0) return r; u64 t = r = S6(__NR_mmap, 0, n, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (r < 0 && r > -4096) return r; memcpy((void *)t, (void *)at, n);
#if defined(__aarch64__)
  for (u64 a = t; a < t + n; a += 64) __asm__ volatile("dc cvau, %0\n dsb ish\n ic ivau, %0" : : "r"(a)); __asm__ volatile("dsb ish\n isb");
#endif
  if ((r = S3(__NR_mprotect, t, n, prot)) < 0) { S2(__NR_munmap, t, n); return r; } r = S6(__NR_mremap, t, n, n, MREMAP_MAYMOVE | MREMAP_FIXED, at, 0); return r < 0 && r > -4096 ? r : 0; }

// ---- 启动另一个程序 ----
static s64 startprog(struct slot *s, int dfd, const char *path, char **argv, char **envp, ucontext_t *uc) {
  struct call k; s64 r = full(dfd, path, s->p1); if (r < 0) return r; u64 argc = 0; while (argv && argv[argc]) argc++; if (argc > 200000) return -E2BIG; static char *none[1]; if (!argv) argv = none; if (!envp) envp = none;
  // #! 开头的脚本最多套四层，每层在前面加两个参数
  u64 room = (argc + 16) * sizeof(char *) + 4 * 512 + MAXP; char **v; if (room <= sizeof s->scratch) v = (void *)s->scratch; else { r = S6(__NR_mmap, 0, room, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); if (r < 0 && r > -4096) return -ENOMEM; v = (void *)r; }
  char **top = v + 12, *text = (char *)(top + argc + 2), *script = text; text = put(text, s->p1) + 1; for (u64 i = 1; i < argc; i++) top[i] = argv[i]; top[argc ? argc : 1] = 0; top[0] = argc ? argv[0] : script; char **now = top;
  for (int depth = 0;; depth++) { int fd; if (own(s->p1, s->p2, &fd) == 1) memcpy(s->p1, s->p2, len(s->p2) + 1);
    ASK(.op = OP_ACCESS, .a = 1, .p1 = s->p1); if (r < 0) goto out; r = openpath(s, s->p1, O_RDONLY | O_CLOEXEC, 0); if (r < 0) goto out; int f = r; char h[256]; r = S4(__NR_pread64, f, h, 255, 0); S1(__NR_close, f); if (r < 0) { r = r == -EISDIR ? -EACCES : r; goto out; } h[r] = 0;
    if (r >= 20 && h[0] == 0x7f && h[1] == 'E' && h[2] == 'L' && h[3] == 'F') { unsigned short m; memcpy(&m, h + 18, 2); if (h[4] != 2 || m != EMACH) { r = -ENOEXEC; goto out; } break; }
    if (r < 3 || h[0] != '#' || h[1] != '!') { r = -ENOEXEC; goto out; } if (depth == 4) { r = -ELOOP; goto out; }
    char *a = h + 2; while (*a == ' ' || *a == '\t') a++; char *e = a; while (*e && *e != '\n') e++; if (!*e && r == 255) { r = -ENOEXEC; goto out; } *e = 0; while (e > a && (e[-1] == ' ' || e[-1] == '\t' || e[-1] == '\r')) *--e = 0; if (!*a) { r = -ENOEXEC; goto out; } char *b = a; while (*b && *b != ' ' && *b != '\t') b++; char *arg = 0; if (*b) { *b++ = 0; while (*b == ' ' || *b == '\t') b++; if (*b) arg = b; }
    char *interp = text; text = put(text, a) + 1; if (arg) { char *t = text; text = put(text, arg) + 1; arg = t; } now[0] = script; if (arg) *--now = arg; *--now = interp; script = interp; r = full(AT_FDCWD, interp, s->p1); if (r < 0) goto out; }
  // 信号屏蔽写在名字里，由新程序自己恢复：在这里先恢复的话，信号可能在启动前插进来，把上面备好的路径改掉
  char self[32]; dec(put(self, "box:"), *(u64 *)&uc->uc_sigmask); *--now = s->p1; *--now = self;
  r = S3(__NR_execve, "/proc/self/exe", now, envp);
out: if (room > sizeof s->scratch) S2(__NR_munmap, v, room); return r; }

// ---- 套接字 ----
static s64 sock(struct slot *s, int op, int fd, int a, int b, u64 c, const char *p1, const void *p2, u32 n2, void *out, u32 *outn) { struct call k = {.op = op, .a = a, .b = b, .c = c, .p1 = p1 ? p1 : "", .p2 = p2, .n2 = n2, .fd = fd}; s64 r = ask(s, &k); if (r < 0) return r; if (op == OP_ACCEPT || op == OP_SOCKET) r = k.got;
  if (out && outn) { u32 n = k.n < *outn ? k.n : *outn; memcpy(out, k.out, n); *outn = k.n; } return r; }
static s64 address(struct slot *s, int op, int fd, const void *a, u32 n) { unsigned short fam; if (!a || n < 2 || n > 128) return -EINVAL; memcpy(&fam, a, 2); const char *path = 0; char t[112];
  if (fam == AF_UNIX && n > 2 && ((const char *)a)[2]) { memcpy(t, (const char *)a + 2, n - 2 > 108 ? 108 : n - 2); t[n - 2 > 108 ? 108 : n - 2] = 0; s64 r = full(AT_FDCWD, t, s->p1); if (r < 0) return r; path = s->p1; }
  return sock(s, op, fd, 0, 0, 0, path, a, n, 0, 0); }
#define DENIED(r) ((r) == -EACCES || (r) == -EPERM)

#if defined(__x86_64__)
#define REG(uc, i) ((uc)->uc_mcontext.i)
#else
#define REG(uc, i) ((uc)->uc_mcontext.regs[i])
#endif
#define SYSBIT (1ul << (SIGSYS - 1))
struct ksa { void *h; u64 flags; void *restorer; u64 mask; };
struct tv { s64 s, n; };

static s64 handle(struct slot *s, ucontext_t *uc, s64 nr, u64 a, u64 b, u64 c, u64 d, u64 e, u64 f) {
  struct call k; s64 r; (void)f; int fd;
#define PATH(dfd, p) do { if ((r = full((int)(dfd), (const char *)(p), s->p1)) < 0) return r; if (own(s->p1, s->p2, &fd) == 1) memcpy(s->p1, s->p2, len(s->p2) + 1); } while (0)
// 管家说这个路径归隔离进程自己管
#define NATIVE(...) if (r >= 0 && k.kind == K_NATIVE) { memcpy(s->p1, k.out, k.n); return __VA_ARGS__; } return r
  switch (nr) {
#if defined(__x86_64__)
  // 老写法：安卓不让应用用，换成新写法
  case __NR_open: return handle(s, uc, __NR_openat, AT_FDCWD, a, b, c, 0, 0); case __NR_creat: return handle(s, uc, __NR_openat, AT_FDCWD, a, O_CREAT | O_WRONLY | O_TRUNC, b, 0, 0);
  case __NR_stat: return handle(s, uc, __NR_newfstatat, AT_FDCWD, a, b, 0, 0, 0); case __NR_lstat: return handle(s, uc, __NR_newfstatat, AT_FDCWD, a, b, AT_SYMLINK_NOFOLLOW, 0, 0);
  case __NR_access: return handle(s, uc, __NR_faccessat, AT_FDCWD, a, b, 0, 0, 0); case __NR_readlink: return handle(s, uc, __NR_readlinkat, AT_FDCWD, a, b, c, 0, 0);
  case __NR_mkdir: return handle(s, uc, __NR_mkdirat, AT_FDCWD, a, b, 0, 0, 0); case __NR_mknod: return handle(s, uc, __NR_mknodat, AT_FDCWD, a, b, c, 0, 0); case __NR_rmdir: return handle(s, uc, __NR_unlinkat, AT_FDCWD, a, AT_REMOVEDIR, 0, 0, 0); case __NR_unlink: return handle(s, uc, __NR_unlinkat, AT_FDCWD, a, 0, 0, 0, 0);
  case __NR_rename: return handle(s, uc, __NR_renameat2, AT_FDCWD, a, AT_FDCWD, b, 0, 0); case __NR_link: return handle(s, uc, __NR_linkat, AT_FDCWD, a, AT_FDCWD, b, 0, 0); case __NR_symlink: return handle(s, uc, __NR_symlinkat, a, AT_FDCWD, b, 0, 0, 0);
  case __NR_chmod: return handle(s, uc, __NR_fchmodat, AT_FDCWD, a, b, 0, 0, 0); case __NR_chown: case __NR_lchown: return handle(s, uc, __NR_fchownat, AT_FDCWD, a, b, c, 0, 0);
  case __NR_utime: { s64 *t = (void *)b; struct tv v[2]; if (t) v[0].s = t[0], v[1].s = t[1], v[0].n = v[1].n = 0; return handle(s, uc, __NR_utimensat, AT_FDCWD, a, t ? (u64)v : 0, 0, 0, 0); }
  case __NR_utimes: case __NR_futimesat: { int at = nr == __NR_futimesat; s64 *t = (void *)(at ? c : b); struct tv v[2]; if (t) v[0].s = t[0], v[0].n = t[1] * 1000, v[1].s = t[2], v[1].n = t[3] * 1000; return handle(s, uc, __NR_utimensat, at ? a : (u64)AT_FDCWD, at ? b : a, t ? (u64)v : 0, 0, 0, 0); }
  case __NR_pipe: return S2(__NR_pipe2, a, 0); case __NR_dup2: if (a == b) { r = S3(__NR_fcntl, a, F_GETFD, 0); return r < 0 ? r : (s64)b; } return (int)b >= FD_BASE ? -EBADF : S3(__NR_dup3, a, b, 0);
  case __NR_poll: { struct tv t = {(int)c / 1000, (int)c % 1000 * 1000000}; return S6(__NR_ppoll, a, b, (int)c < 0 ? 0 : &t, &uc->uc_sigmask, 8, 0); }
  case __NR_select: { s64 *t = (void *)e; struct tv v; if (t) v.s = t[0], v.n = t[1] * 1000; u64 sig[2] = {(u64)&uc->uc_sigmask, 8}; return S6(__NR_pselect6, a, b, c, d, t ? &v : 0, sig); }
  case __NR_epoll_wait: return S6(__NR_epoll_pwait, a, b, c, d, &uc->uc_sigmask, 8); case __NR_epoll_create: return S1(__NR_epoll_create1, 0); case __NR_eventfd: return S2(__NR_eventfd2, a, 0); case __NR_signalfd: return S4(__NR_signalfd4, a, b, c, 0); case __NR_inotify_init: return S1(__NR_inotify_init1, 0);
  case __NR_fork: case __NR_vfork: return S6(__NR_clone, SIGCHLD, 0, 0, 0, 0, 0); case __NR_getpgrp: return S1(__NR_getpgid, 0);
  case __NR_time: { struct tv t; S2(__NR_clock_gettime, 0, &t); if (a) *(s64 *)a = t.s; return t.s; }
  case __NR_alarm: { s64 v[4] = {0, 0, (s64)a, 0}, o[4]; r = S3(__NR_setitimer, 0, v, o); return r < 0 ? r : o[2] + !!o[3]; } case __NR_pause: return S2(__NR_rt_sigsuspend, &uc->uc_sigmask, 8);
#endif
  case __NR_openat: if ((r = full((int)a, (char *)b, s->p1)) < 0) return r; return openpath(s, s->p1, c, d);
  case __NR_newfstatat: { if ((d & AT_EMPTY_PATH) && (!b || !*(char *)b)) { if ((int)a != AT_FDCWD) return fdstat(s, a, (void *)c); if ((r = dirpath(FD_CWD, s->p1)) < 0) return r; return statpath(s, s->p1, 0, (void *)c); } if ((r = full((int)a, (char *)b, s->p1)) < 0) return r; if (own(s->p1, s->p2, &fd) == 2 && (d & AT_SYMLINK_NOFOLLOW)) { r = S4(__NR_newfstatat, AT_FDCWD, s->p1, c, d); return r; } return statpath(s, s->p1, !!(d & AT_SYMLINK_NOFOLLOW), (void *)c); }
  case __NR_fstat: return fdstat(s, a, (void *)b);
  // systemd 一类的程序没有这个就不肯走下去
  case __NR_statx: { struct stat t; if ((r = handle(s, uc, __NR_newfstatat, a, b, (u64)&t, c & (AT_SYMLINK_NOFOLLOW | AT_EMPTY_PATH), 0, 0)) < 0) return r; struct statx *x = (void *)e; if (!x) return -EFAULT; memset(x, 0, sizeof *x); x->stx_mask = STATX_BASIC_STATS | 0x1000; x->stx_mnt_id = 1;
    x->stx_blksize = t.st_blksize; x->stx_nlink = t.st_nlink; x->stx_mode = t.st_mode; x->stx_ino = t.st_ino; x->stx_size = t.st_size; x->stx_blocks = t.st_blocks; x->stx_atime.tv_sec = t.st_atime; x->stx_atime.tv_nsec = t.st_atime_nsec; x->stx_mtime.tv_sec = t.st_mtime; x->stx_mtime.tv_nsec = t.st_mtime_nsec; x->stx_ctime.tv_sec = t.st_ctime; x->stx_ctime.tv_nsec = t.st_ctime_nsec;
    x->stx_dev_major = t.st_dev >> 8 & 0xfff; x->stx_dev_minor = (t.st_dev & 0xff) | (t.st_dev >> 12 & 0xfff00); x->stx_rdev_major = t.st_rdev >> 8 & 0xfff; x->stx_rdev_minor = (t.st_rdev & 0xff) | (t.st_rdev >> 12 & 0xfff00); return 0; }
  case __NR_faccessat: { PATH(a, b); if (own(s->p1, s->p2, &fd) == 2) return S2(__NR_fcntl, fd, F_GETFD) < 0 ? -ENOENT : 0; ASK(.op = OP_ACCESS, .a = c, .p1 = s->p1); NATIVE(S3(__NR_faccessat, AT_FDCWD, s->p1, c)); }
  case __NR_readlinkat: { if (b && !*(char *)b) return -ENOENT; if ((r = full((int)a, (char *)b, s->p1)) < 0) return r; char *o = (char *)c; int w = own(s->p1, s->p2, &fd); size_t pl = len(s->p1);
    if (w == 1 && (eq(s->p1 + pl - 4, "/exe") || eq(s->p1 + pl - 4, "/cwd") || eq(s->p1 + pl - 5, "/root"))) { u64 n = len(s->p2); if (n > d) n = d; memcpy(o, s->p2, n); return n; }
    if (w == 2) { if (dirpath(fd, s->p2) < 0) { char l[40]; dec(put(l, "/proc/self/fd/"), fd); r = S4(__NR_readlinkat, AT_FDCWD, l, s->p2, MAXP - 1); if (r < 0) return r; s->p2[r] = 0; } char *q = s->p2; struct stat st;
        // 普通文件显示的是手机上的真实路径，去掉环境根文件夹那一段：根的位置用 / 的编号认不出来，所以按约定的文件夹名
        if (!S2(__NR_fstat, fd, &st) && (st.st_mode & S_IFMT) == S_IFREG) for (char *x = q; *x; x++) if (pre(x, "/linux/root/")) { q = x + 11; break; } u64 n = len(q); if (n > d) n = d; memcpy(o, q, n); return n; }
    if (w == 1) memcpy(s->p1, s->p2, len(s->p2) + 1); ASK(.op = OP_READLINK, .p1 = s->p1); if (r >= 0 && k.kind != K_NATIVE) { u64 n = k.n > d ? d : k.n; memcpy(o, k.out, n); return n; } NATIVE(S4(__NR_readlinkat, AT_FDCWD, s->p1, c, d)); }
  case __NR_mkdirat: { int um = S1(__NR_umask, 077); S1(__NR_umask, um); PATH(a, b); ASK(.op = OP_MKDIR, .b = c & ~um, .p1 = s->p1); NATIVE(-EACCES); }
  case __NR_mknodat: { int um = S1(__NR_umask, 077); S1(__NR_umask, um); PATH(a, b); ASK(.op = OP_MKNOD, .b = c & ~um, .p1 = s->p1); NATIVE(-EACCES); }
  case __NR_unlinkat: PATH(a, b); ASK(.op = OP_UNLINK, .a = c, .p1 = s->p1); NATIVE(-EACCES);
#ifdef __NR_renameat
  case __NR_renameat: e = 0; __attribute__((fallthrough));
#endif
  case __NR_renameat2: PATH(c, d); memcpy(s->p2, s->p1, len(s->p1) + 1); { char *t = s->out; memcpy(t, s->p2, len(s->p2) + 1); PATH(a, b); memcpy(s->p2, t, len(t) + 1); } ASK(.op = OP_RENAME, .a = e, .p1 = s->p1, .p2 = s->p2, .n2 = len(s->p2) + 1); NATIVE(-EACCES);
  case __NR_linkat: PATH(c, d); memcpy(s->out, s->p1, len(s->p1) + 1); PATH(a, b); memcpy(s->p2, s->out, len(s->out) + 1); ASK(.op = OP_LINK, .a = e, .p1 = s->p1, .p2 = s->p2, .n2 = len(s->p2) + 1); NATIVE(-EXDEV);
  case __NR_symlinkat: if (!a || !*(char *)a) return -ENOENT; if (len((char *)a) >= MAXP) return -ENAMETOOLONG; PATH(b, c); ASK(.op = OP_SYMLINK, .p1 = (char *)a, .p2 = s->p1, .n2 = len(s->p1) + 1); NATIVE(-EACCES);
  case __NR_fchmodat: PATH(a, b); if (own(s->p1, s->p2, &fd) == 2) return handle(s, uc, __NR_fchmod, fd, c, 0, 0, 0, 0); ASK(.op = OP_CHMOD, .b = c, .p1 = s->p1); NATIVE(0);
  case __NR_fchmod: { if (dirpath(a, s->p1) >= 0) { ASK(.op = OP_CHMOD, .b = b, .p1 = s->p1); return r; } r = S2(__NR_fchmod, a, b); if (!DENIED(r)) return r; r = sock(s, OP_FCHMOD, a, 0, b, 0, 0, 0, 0, 0, 0); return r == -EACCES ? 0 : r; }
  // 环境里看起来都归 root：改归属一律算成功，但对象要真的在
  case __NR_fchownat: if ((e & AT_EMPTY_PATH) && !*(char *)b) return 0; PATH(a, b); ASK(.op = OP_STAT, .a = !!(e & AT_SYMLINK_NOFOLLOW) || 1, .p1 = s->p1); return r < 0 ? r : 0;
  case __NR_fchown: r = S2(__NR_fcntl, a, F_GETFD); return r < 0 ? r : 0;
  case __NR_utimensat: { u32 n = c ? 32 : 0; if (!b) { if (dirpath(a, s->p1) < 0) { r = S4(__NR_utimensat, a, 0, c, d); if (!DENIED(r)) return r; return sock(s, OP_FUTIMES, a, 0, 0, 0, 0, (void *)c, n, 0, 0); } } else PATH(a, b); ASK(.op = OP_UTIMES, .a = !!(d & AT_SYMLINK_NOFOLLOW), .p1 = s->p1, .p2 = (void *)c, .n2 = n); NATIVE(0); }
  case __NR_truncate: PATH(AT_FDCWD, a); ASK(.op = OP_TRUNC, .c = b, .p1 = s->p1); NATIVE(-EACCES);
  case __NR_chdir: PATH(AT_FDCWD, a); goto cd; case __NR_fchdir: if ((r = dirpath(a, s->p1)) < 0) return r; goto cd;
  cd: ASK(.op = OP_DIR, .p1 = s->p1); if (r < 0) return r; { r = mkdirfd(k.out, O_CLOEXEC); if (r < 0) return r; int t = r; r = S3(__NR_dup3, t, FD_CWD, 0); S1(__NR_close, t); return r < 0 ? r : 0; }
  case __NR_getcwd: { if ((r = dirpath(FD_CWD, s->p1)) < 0) return r; u64 n = r + 1; if (n > b) return -ERANGE; memcpy((void *)a, s->p1, n); return n; }
  case __NR_chroot: PATH(AT_FDCWD, a); return eq(s->p1, "/") ? 0 : -EPERM;
  case __NR_statfs: PATH(AT_FDCWD, a); ASK(.op = OP_STATFS, .p1 = s->p1); if (r >= 0 && k.kind != K_NATIVE) { memcpy((void *)b, k.out, k.n); return 0; } NATIVE(S2(__NR_statfs, s->p1, b));
  case __NR_fstatfs: if (dirpath(a, s->p1) >= 0) return handle(s, uc, __NR_statfs, (u64)s->p1, b, 0, 0, 0, 0); return S2(__NR_fstatfs, a, b);
  case __NR_getdents64: return list(s, a, (char *)b, c);
  case __NR_execve: return startprog(s, AT_FDCWD, (char *)a, (char **)b, (char **)c, uc);
  case __NR_execveat: if (e & AT_EMPTY_PATH && !*(char *)b) return -ENOSYS; return startprog(s, a, (char *)b, (char **)c, (char **)d, uc);
  case __NR_mmap: return codemap(a, b, c, d, e, f);
  case __NR_mprotect: return codeprotect(a, b, c);
  case __NR_close: return -EBADF;
  case __NR_dup3: case __NR_fcntl: return -EBADF;
#ifdef __NR_close_range
  case __NR_close_range: { if (a >= FD_BASE) return 0; if (b >= FD_BASE) b = FD_BASE - 1; r = S3(__NR_close_range, a, b, c); if (r != -ENOSYS) return r; for (u64 i = a; i <= b; i++) if (c & 4) { s64 g = S3(__NR_fcntl, i, F_GETFD, 0); if (g >= 0) S3(__NR_fcntl, i, F_SETFD, g | 1); } else S1(__NR_close, i); return 0; }
#endif
  case __NR_rt_sigaction: { struct ksa n; if (a == SIGSYS) { if (c) memset((void *)c, 0, sizeof n); return 0; } memcpy(&n, (void *)b, sizeof n); n.mask &= ~SYSBIT; return S4(__NR_rt_sigaction, a, &n, c, d); }
  case __NR_rt_sigprocmask: { u64 *m = (u64 *)&uc->uc_sigmask, set = *(u64 *)b, old = *m; if (a == SIG_BLOCK) *m |= set; else if (a == SIG_UNBLOCK) *m &= ~set; else if (a == SIG_SETMASK) *m = set; else return -EINVAL; *m &= ~(SYSBIT | 1ul << (SIGKILL - 1) | 1ul << (SIGSTOP - 1)); if (c) *(u64 *)c = old; return 0; }
  case __NR_rt_sigsuspend: { u64 m = *(u64 *)a & ~SYSBIT; return S2(__NR_rt_sigsuspend, &m, 8); }
  case __NR_ppoll: { u64 m = *(u64 *)d & ~SYSBIT; return S6(__NR_ppoll, a, b, c, &m, 8, 0); }
  case __NR_epoll_pwait: { u64 m = *(u64 *)e & ~SYSBIT; return S6(__NR_epoll_pwait, a, b, c, d, &m, 8); }
  case __NR_pselect6: { u64 *x = (void *)f, m, y[2]; if (!x || !x[0]) return S6(__NR_pselect6, a, b, c, d, e, f); m = *(u64 *)x[0] & ~SYSBIT; y[0] = (u64)&m; y[1] = 8; return S6(__NR_pselect6, a, b, c, d, e, y); }
  case __NR_getuid: case __NR_geteuid: case __NR_getgid: case __NR_getegid: case __NR_setuid: case __NR_setgid: case __NR_setreuid: case __NR_setregid: case __NR_setresuid: case __NR_setresgid: case __NR_setgroups: case __NR_setfsuid: case __NR_setfsgid: case __NR_capset: return 0;
  case __NR_getresuid: case __NR_getresgid: *(u32 *)a = *(u32 *)b = *(u32 *)c = 0; return 0; case __NR_getgroups: if ((int)a > 0) *(u32 *)b = 0; return 1;
  case __NR_setxattr: case __NR_lsetxattr: case __NR_fsetxattr: case __NR_getxattr: case __NR_lgetxattr: case __NR_fgetxattr: case __NR_removexattr: case __NR_lremovexattr: case __NR_fremovexattr: return -EOPNOTSUPP; case __NR_listxattr: case __NR_llistxattr: case __NR_flistxattr: return 0;
  case __NR_socket: { u32 t = b; r = sock(s, OP_SOCKET, -1, a, t, c, 0, 0, 0, 0, 0); if (r >= 0 && !(t & O_CLOEXEC)) S3(__NR_fcntl, r, F_SETFD, 0); return r; }
  case __NR_connect: return address(s, OP_CONNECT, a, (void *)b, c); case __NR_bind: return address(s, OP_BIND, a, (void *)b, c);
  case __NR_listen: return sock(s, OP_LISTEN, a, b, 0, 0, 0, 0, 0, 0, 0); case __NR_shutdown: r = S2(__NR_shutdown, a, b); return DENIED(r) ? sock(s, OP_SHUTDOWN, a, b, 0, 0, 0, 0, 0, 0, 0) : r;
  case __NR_accept: d = 0; __attribute__((fallthrough));
  case __NR_accept4: { if (!(S3(__NR_fcntl, a, F_GETFL, 0) & O_NONBLOCK)) { struct { int fd; short e, r; } p = {a, 1, 0}; r = S6(__NR_ppoll, &p, 1, 0, &uc->uc_sigmask, 8, 0); if (r < 0) return r; } u32 n = b && c ? *(u32 *)c : 0, *q = &n; r = sock(s, OP_ACCEPT, a, d, 0, 0, 0, 0, 0, b ? (void *)b : (void *)q, b ? q : 0); if (b && c && r >= 0) *(u32 *)c = n; if (r >= 0 && !(d & O_CLOEXEC)) S3(__NR_fcntl, r, F_SETFD, 0); return r; }
  case __NR_getsockname: case __NR_getpeername: r = S3(nr, a, b, c); return DENIED(r) ? sock(s, nr == __NR_getsockname ? OP_SOCKNAME : OP_PEERNAME, a, 0, 0, 0, 0, 0, 0, (void *)b, (u32 *)c) : r;
  case __NR_setsockopt: r = S6(nr, a, b, c, d, e, 0); return DENIED(r) ? sock(s, OP_SETOPT, a, b, c, 0, 0, (void *)d, e > 4096 ? 4096 : e, 0, 0) : r;
  case __NR_getsockopt: r = S6(nr, a, b, c, d, e, 0); return DENIED(r) && e ? sock(s, OP_GETOPT, a, b, c, *(u32 *)e, 0, 0, 0, (void *)d, (u32 *)e) : r;
  case __NR_mount: case __NR_umount2: case __NR_pivot_root: case __NR_sethostname: case __NR_setdomainname: case __NR_reboot: case __NR_swapon: return -EPERM;
  }
  return -ENOSYS;
}

static void trap(int sig, siginfo_t *i, void *u) { ucontext_t *uc = u; (void)sig; if (i->si_code != 1) return;   // 1 = SYS_SECCOMP
  struct slot *s = mine(); char here; u64 at = (u64)&here, off = at - (u64)slots;
  if (off < sizeof slots) { struct slot *q = &slots[off / sizeof *slots]; if (q != s) { q->guestpid = s->pid; q->guest = s->tid; } }   // fork 出来的还在用上一个线程的栈：别让它被别的线程拿走
  else if (uc->uc_stack.ss_flags & 2) { uc->uc_stack.ss_sp = s->alt; uc->uc_stack.ss_flags = 0; uc->uc_stack.ss_size = ALT; }   // 2 = 没有信号栈。返回时系统会照这里设
#if defined(__x86_64__)
  s64 r = handle(s, uc, i->_sifields._sigsys._syscall, REG(uc, rdi), REG(uc, rsi), REG(uc, rdx), REG(uc, r10), REG(uc, r8), REG(uc, r9)); REG(uc, rax) = r;
#else
  s64 r = handle(s, uc, i->_sifields._sigsys._syscall, REG(uc, 0), REG(uc, 1), REG(uc, 2), REG(uc, 3), REG(uc, 4), REG(uc, 5)); REG(uc, 0) = r;
#endif
}

// ---- 过滤表 ----
#define LD(x) BPF_STMT(BPF_LD | BPF_W | BPF_ABS, (u32)(x))
#define RET(x) BPF_STMT(BPF_RET | BPF_K, (x))
#define ARG(i) offsetof(struct seccomp_data, args[i])
static const unsigned short ALWAYS[] = {__NR_openat, __NR_mkdirat, __NR_mknodat, __NR_unlinkat, __NR_symlinkat, __NR_linkat, __NR_renameat2, __NR_fchmodat, __NR_fchmod, __NR_fchownat, __NR_fchown, __NR_faccessat, __NR_readlinkat, __NR_newfstatat, __NR_fstat, __NR_utimensat, __NR_truncate, __NR_chdir, __NR_fchdir, __NR_getcwd, __NR_chroot,
  __NR_execve, __NR_execveat, __NR_getdents64, __NR_statfs, __NR_fstatfs, __NR_statx, __NR_rt_sigsuspend, __NR_getuid, __NR_geteuid, __NR_getgid, __NR_getegid, __NR_setuid, __NR_setgid, __NR_setreuid, __NR_setregid, __NR_setresuid, __NR_setresgid, __NR_getresuid, __NR_getresgid, __NR_setgroups, __NR_getgroups, __NR_setfsuid, __NR_setfsgid, __NR_capset,
  __NR_setxattr, __NR_lsetxattr, __NR_fsetxattr, __NR_getxattr, __NR_lgetxattr, __NR_fgetxattr, __NR_removexattr, __NR_lremovexattr, __NR_fremovexattr, __NR_listxattr, __NR_llistxattr, __NR_flistxattr, __NR_socket, __NR_connect, __NR_bind, __NR_listen, __NR_shutdown, __NR_accept, __NR_accept4, __NR_getsockname, __NR_getpeername, __NR_setsockopt, __NR_getsockopt,
  // clone3 能让子进程把信号处理全部清掉，底座就没了；说没有，程序会改用老的 clone
  435 /*clone3*/, __NR_mount, __NR_umount2, __NR_pivot_root, __NR_sethostname, __NR_setdomainname, 425 /*io_uring*/, 426, 427, 436 /*close_range*/, 437 /*openat2*/, 439 /*faccessat2*/, 444, 445, 446 /*landlock*/, 452 /*fchmodat2*/,
#ifdef __NR_renameat
  __NR_renameat,
#endif
#if defined(__x86_64__)
  __NR_open, __NR_creat, __NR_stat, __NR_lstat, __NR_access, __NR_readlink, __NR_mkdir, __NR_mknod, __NR_rmdir, __NR_unlink, __NR_rename, __NR_link, __NR_symlink, __NR_chmod, __NR_chown, __NR_lchown, __NR_utime, __NR_utimes, __NR_futimesat, __NR_getdents,
#endif
};
#define N (sizeof ALWAYS / sizeof *ALWAYS)
static void filter(void) { struct sock_filter p[2 * N + 80]; int n = 0; u64 lo = (u64)&raw, hi = (u64)stub_end;
#define ADD(...) do { struct sock_filter _x[] = {__VA_ARGS__}; for (unsigned _i = 0; _i < sizeof _x / sizeof *_x; _i++) p[n++] = _x[_i]; } while (0)
#define IF(x, t, e) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, (u32)(x), t, e)
#define GE(x, t, e) BPF_JUMP(BPF_JMP | BPF_JGE | BPF_K, (u32)(x), t, e)
#define BIT(x, t, e) BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, (u32)(x), t, e)
  ADD(LD(offsetof(struct seccomp_data, arch)), IF(ARCH, 1, 0), RET(SECCOMP_RET_KILL_PROCESS));
  ADD(LD(offsetof(struct seccomp_data, instruction_pointer) + 4), IF(hi >> 32, 0, 4), LD(offsetof(struct seccomp_data, instruction_pointer)), GE(lo, 0, 2), GE(hi + 1, 1, 0), RET(SECCOMP_RET_ALLOW));
  ADD(LD(offsetof(struct seccomp_data, nr)));
  for (unsigned i = 0; i < N; i++) ADD(IF(ALWAYS[i], 0, 1), RET(SECCOMP_RET_TRAP));
  ADD(IF(__NR_close, 0, 4), LD(ARG(0)), GE(FD_BASE, 0, 1), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));
  ADD(IF(__NR_fcntl, 0, 4), LD(ARG(0)), GE(FD_BASE, 0, 1), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));   // apt 会给看得见的每个文件号都加上「启动新程序时关闭」
  ADD(IF(__NR_dup3, 0, 4), LD(ARG(1)), GE(FD_BASE, 0, 1), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));
#if defined(__x86_64__)
  ADD(IF(__NR_dup2, 0, 4), LD(ARG(1)), GE(FD_BASE, 0, 1), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));
#endif
  ADD(IF(__NR_mprotect, 0, 4), LD(ARG(2)), BIT(PROT_EXEC, 0, 1), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));
  ADD(IF(__NR_mmap, 0, 6), LD(ARG(2)), BIT(PROT_EXEC, 0, 3), LD(ARG(3)), BIT(MAP_ANONYMOUS, 1, 0), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW));
  // 参数不为空才要改信号屏蔽
  static const unsigned char MASK[] = {1, 1, 3, 4, 5}; static const unsigned short MN[] = {__NR_rt_sigaction, __NR_rt_sigprocmask, __NR_ppoll, __NR_epoll_pwait, __NR_pselect6};
  for (int i = 0; i < 5; i++) { int a = MASK[i]; ADD(IF(MN[i], 0, 6), LD(ARG(a)), IF(0, 0, 2), LD(ARG(a) + 4), IF(0, 1, 0), RET(SECCOMP_RET_TRAP), RET(SECCOMP_RET_ALLOW)); }
  ADD(RET(SECCOMP_RET_ALLOW)); struct sock_fprog f = {n, p}; S6(__NR_prctl, PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0, 0); if (S3(__NR_prctl, PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &f) < 0) die("filter"); }

// ---- 装载程序 ----
struct image { u64 entry, base, phdr, phnum; char interp[256]; };
#define PG(x) ((x) & ~4095ul)
static s64 load(struct slot *s, const char *path, struct image *o, char *canon) { struct call k; s64 r; ASK(.op = OP_OPEN, .a = O_RDONLY | O_CLOEXEC, .p1 = path); if (r < 0) return r; if (k.got < 0) return -EACCES; if (canon) memcpy(canon, k.out, k.n); int fd = k.got;
  Elf64_Ehdr h; if (S4(__NR_pread64, fd, &h, sizeof h, 0) != sizeof h || h.e_phnum > 64 || h.e_phentsize != sizeof(Elf64_Phdr)) return -ENOEXEC; Elf64_Phdr p[64]; if (S4(__NR_pread64, fd, p, h.e_phnum * sizeof *p, h.e_phoff) != (s64)(h.e_phnum * sizeof *p)) return -ENOEXEC;
  u64 lo = ~0ul, hi = 0, align = 4096; o->interp[0] = 0; for (int i = 0; i < h.e_phnum; i++) { if (p[i].p_type == PT_INTERP && p[i].p_filesz < 256) { S4(__NR_pread64, fd, o->interp, p[i].p_filesz, p[i].p_offset); o->interp[p[i].p_filesz] = 0; } if (p[i].p_type != PT_LOAD) continue; if (PG(p[i].p_vaddr) < lo) lo = PG(p[i].p_vaddr); if (p[i].p_vaddr + p[i].p_memsz > hi) hi = p[i].p_vaddr + p[i].p_memsz; if (p[i].p_align > align) align = p[i].p_align; }
  if (!hi) return -ENOEXEC; hi = PG(hi + 4095); u64 base = 0;
  if (h.e_type == ET_DYN) { r = S6(__NR_mmap, 0, hi - lo + align, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0); if (r < 0 && r > -4096) return r; u64 a = ((u64)r + align - 1) & ~(align - 1); if (a > (u64)r) S2(__NR_munmap, r, a - r); u64 end = r + hi - lo + align; if (end > a + hi - lo) S2(__NR_munmap, a + hi - lo, end - (a + hi - lo)); base = a - lo; }
  else { r = S6(__NR_mmap, lo, hi - lo, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE | MAP_FIXED_NOREPLACE, -1, 0); if (r != (s64)lo) return r < 0 && r > -4096 ? r : -EEXIST; }
  o->phdr = 0; for (int i = 0; i < h.e_phnum; i++) { Elf64_Phdr *q = p + i; if (q->p_type != PT_LOAD) continue; u64 v = base + q->p_vaddr, off = v & 4095; int prot = (q->p_flags & PF_R ? PROT_READ : 0) | (q->p_flags & PF_W ? PROT_WRITE : 0) | (q->p_flags & PF_X ? PROT_EXEC : 0);
    if (q->p_filesz) { r = codemap(v - off, q->p_filesz + off, prot, MAP_PRIVATE | MAP_FIXED, fd, q->p_offset - off); if (r < 0 && r > -4096) return r; }
    u64 fe = v + q->p_filesz, me = v + q->p_memsz, pe = PG(fe + 4095); if (!q->p_filesz) pe = PG(v); if (me > fe) { if (q->p_filesz && (prot & PROT_WRITE) && pe > fe) memset((void *)fe, 0, pe - fe);   // 一直清到这一页末尾：系统也这样做，glibc 会用到这一段
      if (me > pe) { r = S6(__NR_mmap, pe, PG(me + 4095) - pe, prot, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED, -1, 0); if (r < 0 && r > -4096) return r; } }
    if (h.e_phoff >= q->p_offset && h.e_phoff < q->p_offset + q->p_filesz) o->phdr = v + h.e_phoff - q->p_offset; }
  S1(__NR_close, fd); o->base = base; o->entry = base + h.e_entry; o->phnum = h.e_phnum; return 0; }

__attribute__((noreturn)) static void jump(u64 sp, u64 pc) {
#if defined(__x86_64__)
  __asm__ volatile("mov %0,%%rsp\n xor %%edx,%%edx\n xor %%ebp,%%ebp\n jmp *%1" : : "r"(sp), "r"(pc) : "rdx");
#else
  register u64 a __asm__("x9") = sp, b __asm__("x10") = pc; __asm__ volatile("mov sp,x9\n mov x0,#0\n mov x29,#0\n mov x30,#0\n br x10" : : "r"(a), "r"(b) : "x0");
#endif
  __builtin_unreachable(); }

__attribute__((used)) void start(u64 *sp) {
  u64 argc = sp[0]; char **argv = (char **)(sp + 1); if (argc < 3) die("nothing to run"); int first = eq(argv[0], "box1"); char *path = argv[1];
  struct ksa sa = {(void *)trap, SA_SIGINFO | SA_ONSTACK
#if defined(__x86_64__)
    | 0x04000000, (void *)back
#else
    , 0
#endif
    , ~0ul}; u64 none = SYSBIT; if (S4(__NR_rt_sigaction, SIGSYS, &sa, 0, 8) < 0) die("signal"); S4(__NR_rt_sigprocmask, SIG_UNBLOCK, &none, 0, 8);
  if (pre(argv[0], "box:")) { const char *q = argv[0] + 4; u64 m = 0; while (*q >= '0' && *q <= '9') m = m * 10 + *q++ - '0'; S4(__NR_rt_sigprocmask, SIG_SETMASK, &m, 0, 8); }
  struct slot *s = mine(); struct { void *sp; int flags; size_t n; } st = {s->alt, 0, ALT}; if (S2(__NR_sigaltstack, &st, 0) < 0) die("signal stack"); struct image a, b; s64 r = load(s, path, &a, EXE); if (r < 0) { char t[300]; char *q = put(t, "cannot start "); if (len(path) < 200) q = put(q, path); put(dec(put(q, ": error "), -r), ""); die(t); }
  u64 pc = a.entry, base = 0; if (a.interp[0]) { r = load(s, a.interp, &b, 0); if (r < 0) die("cannot load the program interpreter"); pc = b.entry; base = b.base; }
  char *name = path; for (char *c = path; *c; c++) if (*c == '/') name = c + 1; S2(__NR_prctl, PR_SET_NAME, name);
  sp += 2; sp[0] = argc - 2; u64 *e = sp + 1 + sp[0] + 1; while (*e) e++; e++;
  for (; e[0]; e += 2) switch (e[0]) { case AT_PHDR: e[1] = a.phdr; break; case AT_PHNUM: e[1] = a.phnum; break; case AT_PHENT: e[1] = sizeof(Elf64_Phdr); break; case AT_BASE: e[1] = base; break; case AT_ENTRY: e[1] = a.entry; break; case AT_EXECFN: e[1] = (u64)path; break; case AT_UID: case AT_EUID: case AT_GID: case AT_EGID: case AT_SECURE: e[1] = 0; break; }
  if (first) filter(); jump((u64)sp, pc); }

#if defined(__x86_64__)
__asm__(".globl _start\n_start:\n mov %rsp,%rdi\n and $-16,%rsp\n call start\n");
#else
__asm__(".globl _start\n_start:\n mov x0,sp\n bl start\n");
#endif
