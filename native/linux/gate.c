// 管家：在 FDS 的身份下运行，替隔离进程打开文件、建立网络连接。
// 每个路径都从给定的根文件夹开始一段一段地走，符号链接自己解释，绝不交给系统去跟：里面造什么链接都走不出去。
// 用法：gate <门的文件号> <根文件夹> [环境里的路径=手机上的文件夹]…
#define _GNU_SOURCE
#include "wire.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/un.h>
#include <netinet/in.h>
#include <unistd.h>

#ifdef STRICT   // 普通 Linux 上测试时，装作和安卓一样不许建硬链接
#define LINK(...) -EACCES
#else
#define LINK(a, b, c, d) E(linkat(a, b, c, d, 0))
#endif
#define MAXM 32
static struct { char at[256]; char host[PATH_MAX]; int fd; } M[MAXM]; static int mounts;   // M[0] 是根
static char ABS[32];

struct conn { int fd; DIR *dir; char in[sizeof(struct req) + PAYLOAD + 16], out[sizeof(struct rep) + PAYLOAD]; };
struct at { int parent; char name[NAME_MAX + 1]; int exists; struct stat st; char canon[MAXP]; int native; };   // parent 用完要关

static int is_native(const char *p) {
  static const char *D[] = {"/dev/null", "/dev/zero", "/dev/full", "/dev/random", "/dev/urandom", "/dev/tty", "/dev/ptmx"};
  if (!strncmp(p, "/proc", 5) && (!p[5] || p[5] == '/')) return 1;
  if (!strncmp(p, "/sys", 4) && (!p[4] || p[4] == '/')) return 1;
  if (!strncmp(p, "/dev/pts/", 9) || !strncmp(p, "/dev/fd/", 8)) return 1;
  for (unsigned i = 0; i < sizeof D / sizeof *D; i++) if (!strcmp(p, D[i])) return 1;
  return 0;
}

#define DEPTH 128
static int walk(const char *path, int follow, struct at *r) {
  int st[DEPTH], n = 0, loops = 0, rc = 0; size_t cut[DEPTH]; char rest[MAXP * 2], comp[NAME_MAX + 1]; size_t cl = 0;
  memset(r, 0, offsetof(struct at, canon)); r->parent = -1; r->canon[0] = 0; r->native = 0;
  if (path[0] != '/') return -ENOENT;
  if (strlen(path) >= MAXP) return -ENAMETOOLONG;
  strcpy(rest, path); st[0] = dup(M[0].fd); cut[0] = 0; n = 1; if (st[0] < 0) return -errno;
  char *p = rest;
  for (;;) {
    while (*p == '/') p++;
    if (!*p) { // 走到一个文件夹本身
      strcpy(r->name, "."); r->parent = dup(st[n - 1]); r->exists = 1; if (fstat(r->parent, &r->st)) rc = -errno; break; }
    size_t k = strcspn(p, "/"); if (k > NAME_MAX) { rc = -ENAMETOOLONG; break; }
    memcpy(comp, p, k); comp[k] = 0; char *next = p + k; int slash = *next == '/'; while (*next == '/') next++; int last = !*next;
    if (!strcmp(comp, ".")) { p = next; continue; }
    if (!strcmp(comp, "..")) { if (n > 1) { close(st[--n]); cl = cut[n]; r->canon[cl] = 0; } p = next; continue; }
    if (cl + k + 2 >= MAXP || n >= DEPTH) { rc = -ENAMETOOLONG; break; }
    size_t was = cl; r->canon[cl] = '/'; memcpy(r->canon + cl + 1, comp, k + 1); cl += k + 1;
    if (is_native(r->canon)) { if (!last) { if (cl + strlen(next) + 2 >= MAXP) { rc = -ENAMETOOLONG; break; } r->canon[cl++] = '/'; strcpy(r->canon + cl, next); } r->native = 1; break; }
    int m = 1; while (m < mounts && strcmp(M[m].at, r->canon)) m++;
    if (m < mounts) { cut[n] = was; if ((st[n] = dup(M[m].fd)) < 0) { rc = -errno; break; } n++; p = next; continue; }
    int f = openat(st[n - 1], comp, O_PATH | O_NOFOLLOW | O_CLOEXEC); struct stat s;
    if (f < 0) { if (errno == ENOENT && last) { r->parent = dup(st[n - 1]); strcpy(r->name, comp); r->exists = 0; break; } rc = -errno; break; }
    if (fstat(f, &s)) { rc = -errno; close(f); break; }
    if (S_ISLNK(s.st_mode) && (!last || follow || slash)) {
      if (++loops > 40) { close(f); rc = -ELOOP; break; }
      char t[MAXP]; ssize_t z = readlinkat(f, "", t, sizeof t - 1); close(f); if (z < 0) { rc = -errno; break; } t[z] = 0;
      size_t nl = strlen(next); if ((size_t)z + nl + 2 > MAXP) { rc = -ENAMETOOLONG; break; }
      char tail[MAXP]; memcpy(tail, next, nl + 1); memcpy(rest, t, z); rest[z] = '/'; memcpy(rest + z + 1, tail, nl + 1); if (!nl && !slash) rest[z] = 0;
      cl = was; r->canon[cl] = 0; if (t[0] == '/') { while (n > 1) close(st[--n]); cl = 0; r->canon[0] = 0; }
      p = rest; continue; }
    if (S_ISDIR(s.st_mode)) { cut[n] = was; st[n++] = f; p = next; continue; }
    close(f); if (!last || slash) { rc = -ENOTDIR; break; }
    r->parent = dup(st[n - 1]); strcpy(r->name, comp); r->exists = 1; r->st = s; break;
  }
  if (!r->canon[0]) strcpy(r->canon, "/");
  while (n) close(st[--n]);
  if (rc && r->parent >= 0) { close(r->parent); r->parent = -1; }
  return rc;
}
/** 改权限。系统的 fchmodat 会跟着符号链接走，别的线程趁机把文件换成链接就出去了：先拿住文件本身，确认不是链接再改。 */
static int setmode(int parent, const char *name, int mode) { int f = openat(parent, name, O_PATH | O_NOFOLLOW | O_CLOEXEC); if (f < 0) return -errno; struct stat s; char l[40]; snprintf(l, sizeof l, "/proc/self/fd/%d", f);
  int e = fstat(f, &s) ? -errno : S_ISLNK(s.st_mode) ? -EOPNOTSUPP : chmod(l, mode) ? -errno : 0; close(f); return e; }

/** 套接字选项只认这些。有的选项里带内存地址，会让系统去读写管家自己的内存，绝不能照转。 */
static int option(int level, int name, int get) {
  static const unsigned char SOCK[] = {2, 6, 7, 8, 9, 13, 15, 16, 18, 20, 21, 29}, SOCKGET[] = {3, 4, 17, 30, 38, 39}, TCP[] = {1, 2, 3, 4, 5, 6, 7, 9, 12, 13, 18, 23, 25, 30}, IP4[] = {1, 2, 8, 10, 11, 12, 13, 32, 33, 34, 35, 36}, IP6[] = {16, 17, 18, 19, 20, 21, 23, 25, 26, 49, 51, 66, 67};
#define HAS(a) for (unsigned i = 0; i < sizeof a; i++) if (a[i] == name) return 1
  if (level == SOL_SOCKET) { HAS(SOCK); if (get) HAS(SOCKGET); } else if (level == IPPROTO_TCP) { HAS(TCP); if (get && name == 11) return 1; } else if (level == IPPROTO_IP) { HAS(IP4); } else if (level == IPPROTO_IPV6) { HAS(IP6); }
  return 0; }

/** 走到的是文件夹本身时 name 是 "."，要删它、改它的名字得回到上一级。 */
static int up(struct at *r) { if (strcmp(r->name, ".")) return 0; for (int i = 0; i < mounts; i++) if (!strcmp(r->canon, i ? M[i].at : "/")) return -EBUSY;
  char c[MAXP]; strcpy(c, r->canon); char *s = strrchr(c, '/'); char name[NAME_MAX + 1]; strcpy(name, s + 1); *s = 0; struct at q; int e = walk(*c ? c : "/", 1, &q); if (e) return e; if (q.native) { return -EACCES; } close(r->parent); r->parent = q.parent; strcpy(r->name, name); return 0; }

// 复制出来顶替硬链接的成对文件。groupadd、passwd 靠「链接数是 2」判断锁上了没有，所以要照实报成 2
#define PAIRS 256
static struct { dev_t dev; ino_t a, b; } P[PAIRS]; static unsigned nextpair; static pthread_mutex_t PL = PTHREAD_MUTEX_INITIALIZER;
static void pair(const struct stat *x, const struct stat *y) { pthread_mutex_lock(&PL); unsigned i = nextpair++ % PAIRS; P[i].dev = x->st_dev; P[i].a = x->st_ino; P[i].b = y->st_ino; pthread_mutex_unlock(&PL); }
static unsigned pairs(const struct stat *x, int drop) { unsigned n = 0; if (!S_ISREG(x->st_mode)) return 0; pthread_mutex_lock(&PL); for (int i = 0; i < PAIRS; i++) if (P[i].a && P[i].dev == x->st_dev && (P[i].a == x->st_ino || P[i].b == x->st_ino)) { n++; if (drop) P[i].a = P[i].b = 0; } pthread_mutex_unlock(&PL); return n; }

static void fill(struct wstat *w, const struct stat *s) { memset(w, 0, sizeof *w); w->dev = s->st_dev; w->ino = s->st_ino; w->rdev = s->st_rdev; w->size = s->st_size; w->blocks = s->st_blocks; w->mode = s->st_mode; w->nlink = s->st_nlink + pairs(s, 0); w->blksize = s->st_blksize;
  w->at = s->st_atim.tv_sec; w->atn = s->st_atim.tv_nsec; w->mt = s->st_mtim.tv_sec; w->mtn = s->st_mtim.tv_nsec; w->ct = s->st_ctim.tv_sec; w->ctn = s->st_ctim.tv_nsec; }

static int copy(int from, const char *a, int to, const char *b, const struct stat *s) {
  int f = openat(from, a, O_RDONLY | O_NOFOLLOW | O_CLOEXEC); if (f < 0) return -errno; int t = openat(to, b, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600); if (t < 0) { int e = -errno; close(f); return e; }
  int rc = 0; char *buf = malloc(1 << 17); for (;;) { ssize_t n = read(f, buf, 1 << 17); if (n < 0) rc = -errno; if (n <= 0) break; for (ssize_t o = 0; o < n;) { ssize_t k = write(t, buf + o, n - o); if (k < 0) { rc = -errno; break; } o += k; } if (rc) break; }
  free(buf); if (!rc) { fchmod(t, s->st_mode & 07777); struct timespec ts[2] = {s->st_atim, s->st_mtim}; futimens(t, ts); } close(f); close(t); if (rc) unlinkat(to, b, 0); return rc; }

/** 只认自己给出去的普通文件：在给定的文件夹里面。 */
static int ours(int fd) { struct stat s; if (fstat(fd, &s) || !S_ISREG(s.st_mode)) return 0; char l[40], t[PATH_MAX]; snprintf(l, sizeof l, "/proc/self/fd/%d", fd); ssize_t n = readlink(l, t, sizeof t - 1); if (n <= 0) return 0; t[n] = 0;
  for (int i = 0; i < mounts; i++) { size_t k = strlen(M[i].host); if (!strncmp(t, M[i].host, k) && t[k] == '/') return 1; } return 0; }

/** 套接字地址。文件形式的先自己走到那个位置；抽象名字加上前缀，只在环境里面互相看得见，碰不到别的应用。 */
static int address(const char *in, unsigned n, int create, struct sockaddr_storage *o, socklen_t *on, int *hold) {
  *hold = -1; if (n < sizeof(sa_family_t) || n > sizeof *o) return -EINVAL; memset(o, 0, sizeof *o); memcpy(o, in, n); *on = n;
  if (o->ss_family == AF_INET || o->ss_family == AF_INET6) return 0;
  if (o->ss_family == AF_UNSPEC && !create) return 0;   // 断开，好再连别的地址。glibc 挑地址时要用，不给它会直接中止
  if (o->ss_family != AF_UNIX) return -EAFNOSUPPORT;
  struct sockaddr_un *u = (void *)o; if (n <= offsetof(struct sockaddr_un, sun_path)) return create ? 0 : -EINVAL;
  if (!u->sun_path[0]) { char t[108]; unsigned k = n - offsetof(struct sockaddr_un, sun_path) - 1, a = strlen(ABS); if (k + a + 1 > sizeof t) return -ENAMETOOLONG; memcpy(t, u->sun_path + 1, k); memcpy(u->sun_path + 1, ABS, a); memcpy(u->sun_path + 1 + a, t, k); *on = offsetof(struct sockaddr_un, sun_path) + 1 + a + k; return 0; }
  return 1; }
// 本机端口：只许连环境里自己开的。手机上别的应用、FDS 自己在本机开的服务一律连不到
static unsigned char PORT[2][8192];
static int mine(const struct sockaddr_storage *a, int udp, int set) { unsigned p = ntohs(a->ss_family == AF_INET ? ((const struct sockaddr_in *)a)->sin_port : ((const struct sockaddr_in6 *)a)->sin6_port);
  if (set) __atomic_fetch_or(&PORT[udp][p >> 3], 1 << (p & 7), __ATOMIC_RELAXED); return PORT[udp][p >> 3] >> (p & 7) & 1; }
static int isudp(int fd) { int t = 0; socklen_t n = sizeof t; return !getsockopt(fd, SOL_SOCKET, SO_TYPE, &t, &n) && t == SOCK_DGRAM; }
static void opened(int fd) { struct sockaddr_storage a; socklen_t n = sizeof a; if (!getsockname(fd, (void *)&a, &n) && (a.ss_family == AF_INET || a.ss_family == AF_INET6)) mine(&a, isudp(fd), 1); }
/** 是不是本机地址：让系统算一次从哪个地址出去，出发和到达是同一个就是本机。算不出来的按连不上处理，由真正的连接去报错。 */
static int here(const struct sockaddr_storage *a, socklen_t n) { struct in_addr v4; struct in6_addr v6; int is4 = a->ss_family == AF_INET; if (is4) v4 = ((const struct sockaddr_in *)a)->sin_addr; else { v6 = ((const struct sockaddr_in6 *)a)->sin6_addr; if (IN6_IS_ADDR_V4MAPPED(&v6)) { memcpy(&v4, v6.s6_addr + 12, 4); is4 = 1; } }
  if (is4 ? (ntohl(v4.s_addr) >> 24 == 127 || !v4.s_addr) : (IN6_IS_ADDR_LOOPBACK(&v6) || IN6_IS_ADDR_UNSPECIFIED(&v6))) return 1;
  int f = socket(a->ss_family, SOCK_DGRAM | SOCK_CLOEXEC, 0); if (f < 0) return 0; struct sockaddr_storage b; socklen_t m = sizeof b; int same = 0;
  if (!connect(f, (const void *)a, n) && !getsockname(f, (void *)&b, &m) && b.ss_family == a->ss_family) same = a->ss_family == AF_INET ? ((struct sockaddr_in *)&b)->sin_addr.s_addr == v4.s_addr : !memcmp(&((struct sockaddr_in6 *)&b)->sin6_addr, &((const struct sockaddr_in6 *)a)->sin6_addr, 16);
  close(f); return same; }
static int barred(int fd, const struct sockaddr_storage *a, socklen_t n) { if (a->ss_family != AF_INET && a->ss_family != AF_INET6) return 0; if (n < (a->ss_family == AF_INET ? sizeof(struct sockaddr_in) : sizeof(struct sockaddr_in6))) return 0; return !mine(a, isudp(fd), 0) && here(a, n); }

static int unixat(const char *path, int create, struct sockaddr_un *u, int *hold) { struct at r; int e = walk(path, 1, &r); if (e) return e; if (r.native) return -EACCES;
  if (create) { if (r.exists) { close(r.parent); return -EADDRINUSE; } *hold = r.parent; if (snprintf(u->sun_path, sizeof u->sun_path, "/proc/self/fd/%d/%s", r.parent, r.name) >= (int)sizeof u->sun_path) return -ENAMETOOLONG; return 0; }
  if (!r.exists) { close(r.parent); return -ENOENT; } int f = openat(r.parent, r.name, O_PATH | O_NOFOLLOW | O_CLOEXEC); e = errno; close(r.parent); if (f < 0) return -e; struct stat s; if (fstat(f, &s) || !S_ISSOCK(s.st_mode)) { close(f); return -ECONNREFUSED; }
  *hold = f; snprintf(u->sun_path, sizeof u->sun_path, "/proc/self/fd/%d", f); return 0; }

#define E(x) ((x) < 0 ? -errno : 0)
static int64_t serve(struct conn *c, struct req *q, char *p1, char *p2, int fd, struct rep *rep, int *give) {
  char *out = c->out + sizeof *rep; struct at r, s; int e; int64_t v = 0;
#define CANON() (rep->n = strlen(r.canon) + 1, memcpy(out, r.canon, rep->n))
#define GO(path, follow) do { if ((e = walk(path, follow, &r))) return e; if (r.native) { rep->kind = K_NATIVE; CANON(); return 0; } } while (0)
#define NEED() do { if (!r.exists) { close(r.parent); return -ENOENT; } } while (0)
  switch (q->op) {
  case OP_OPEN: { int fl = q->a; int excl = (fl & O_CREAT) && (fl & O_EXCL); GO(p1, !(fl & O_NOFOLLOW) && !excl); CANON();
    if (r.exists && excl) { close(r.parent); return -EEXIST; }
    if (!r.exists && !(fl & O_CREAT)) { close(r.parent); return -ENOENT; }
    if (r.exists && S_ISDIR(r.st.st_mode)) { close(r.parent); if ((fl & O_ACCMODE) != O_RDONLY || (fl & O_CREAT)) return -EISDIR; rep->kind = K_DIR; return 0; }
    if (fl & O_DIRECTORY) { close(r.parent); return -ENOTDIR; }
    if (r.exists && S_ISLNK(r.st.st_mode)) { close(r.parent); return -ELOOP; }
    fl &= ~(O_PATH | O_NOFOLLOW | O_DIRECT | O_ASYNC); int f = openat(r.parent, r.name, fl | O_NOFOLLOW | O_CLOEXEC | O_NOCTTY, (q->b & 07777) | 0600);
    if (f < 0 && errno == EACCES && r.exists && S_ISREG(r.st.st_mode)) { setmode(r.parent, r.name, (r.st.st_mode & 07777) | 0600); f = openat(r.parent, r.name, fl | O_NOFOLLOW | O_CLOEXEC | O_NOCTTY, 0600); }
    v = f < 0 ? -errno : 0; close(r.parent); if (f >= 0) *give = f; return v; }
  case OP_STAT: { GO(p1, !(q->a & 1)); NEED(); fill((void *)out, &r.st); rep->n = sizeof(struct wstat); close(r.parent); return 0; }
  case OP_DIR: { GO(p1, 1); NEED(); CANON(); close(r.parent); return S_ISDIR(r.st.st_mode) ? 0 : -ENOTDIR; }
  case OP_ACCESS: { GO(p1, 1); NEED(); close(r.parent); return (q->a & X_OK) && !S_ISDIR(r.st.st_mode) && !(r.st.st_mode & 0111) ? -EACCES : 0; }
  case OP_READLINK: { GO(p1, 0); NEED(); if (!S_ISLNK(r.st.st_mode)) v = -EINVAL; else { ssize_t n = readlinkat(r.parent, r.name, out, MAXP); if (n < 0) v = -errno; else { rep->n = n; v = n; } } close(r.parent); return v; }
  case OP_MKDIR: { GO(p1, 0); if (r.exists) v = -EEXIST; else v = E(mkdirat(r.parent, r.name, (q->b & 07777) | 0700)); close(r.parent); return v; }
  case OP_MKNOD: { GO(p1, 0); if (r.exists) v = -EEXIST; else if (S_ISFIFO(q->b)) v = E(mkfifoat(r.parent, r.name, q->b & 0777)); else if (!(q->b & S_IFMT) || S_ISREG(q->b)) { int f = openat(r.parent, r.name, O_CREAT | O_EXCL | O_WRONLY | O_CLOEXEC, (q->b & 0777) | 0600); v = E(f); if (f >= 0) close(f); } else v = -EPERM; close(r.parent); return v; }
  case OP_UNLINK: { GO(p1, 0); NEED(); if (!(e = up(&r))) { v = E(unlinkat(r.parent, r.name, q->a & AT_REMOVEDIR)); if (!v && r.st.st_nlink < 2) pairs(&r.st, 1); } else v = e; if (S_ISDIR(r.st.st_mode) && !(q->a & AT_REMOVEDIR)) v = -EISDIR; close(r.parent); return v; }
  case OP_RENAME: { GO(p1, 0); NEED(); if ((e = up(&r))) { close(r.parent); return e; } if ((e = walk(p2, 0, &s)) || s.native || (e = s.exists ? up(&s) : 0)) { close(r.parent); if (s.parent >= 0) close(s.parent); return e ? e : -EXDEV; }
    v = E(syscall(SYS_renameat2, r.parent, r.name, s.parent, s.name, q->a)); close(r.parent); close(s.parent); return v; }
  case OP_LINK: { GO(p1, q->a & AT_SYMLINK_FOLLOW ? 1 : 0); NEED(); if ((e = walk(p2, 0, &s)) || s.native) { close(r.parent); return e ? e : -EXDEV; }
    if (s.exists) v = -EEXIST; else if (S_ISDIR(r.st.st_mode)) v = -EPERM; else { v = LINK(r.parent, r.name, s.parent, s.name);
      // 安卓不让应用建硬链接：改成复制一份
      if (v == -EACCES || v == -EPERM) { if (S_ISLNK(r.st.st_mode)) { char t[MAXP]; ssize_t n = readlinkat(r.parent, r.name, t, sizeof t - 1); if (n < 0) v = -errno; else { t[n] = 0; v = E(symlinkat(t, s.parent, s.name)); } } else { struct stat t; v = S_ISREG(r.st.st_mode) ? copy(r.parent, r.name, s.parent, s.name, &r.st) : -EPERM; if (!v && !fstatat(s.parent, s.name, &t, AT_SYMLINK_NOFOLLOW)) pair(&r.st, &t); } } }
    close(r.parent); close(s.parent); return v; }
  case OP_SYMLINK: { GO(p2, 0); v = r.exists ? -EEXIST : E(symlinkat(p1, r.parent, r.name)); close(r.parent); return v; }
  case OP_CHMOD: { GO(p1, 1); NEED(); v = setmode(r.parent, r.name, (q->b & 07777) | (S_ISDIR(r.st.st_mode) ? 0700 : 0)); close(r.parent); return v; }
  case OP_UTIMES: { GO(p1, !(q->a & 1)); NEED(); v = E(utimensat(r.parent, r.name, q->n2 ? (void *)p2 : NULL, AT_SYMLINK_NOFOLLOW)); close(r.parent); return v; }
  case OP_TRUNC: { GO(p1, 1); NEED(); int f = openat(r.parent, r.name, O_WRONLY | O_NOFOLLOW | O_CLOEXEC); v = E(f); if (f >= 0) { v = E(ftruncate(f, q->c)); close(f); } close(r.parent); return v; }
  case OP_STATFS: { GO(p1, 1); NEED(); v = E(fstatfs(r.parent, (struct statfs *)out)); rep->n = sizeof(struct statfs); close(r.parent); return v; }
  case OP_LIST: { if (!q->a) { if (c->dir) { closedir(c->dir); c->dir = NULL; } GO(p1, 1); NEED(); int f = openat(r.parent, r.name, O_RDONLY | O_DIRECTORY | O_CLOEXEC); v = E(f); close(r.parent); if (f < 0) return v; if (!(c->dir = fdopendir(f))) { close(f); return -ENOMEM; } }
    if (!c->dir) return -EBADF; struct dirent *d; long pos; unsigned n = 0;
    while (pos = telldir(c->dir), (d = readdir(c->dir))) { unsigned k = strlen(d->d_name), len = (19 + k + 1 + 7) & ~7u; if (n + len > PAYLOAD) { seekdir(c->dir, pos); rep->n = n; return 1; }
      uint64_t ino = d->d_ino, off = 0; unsigned short rl = len; memset(out + n, 0, len); memcpy(out + n, &ino, 8); memcpy(out + n + 8, &off, 8); memcpy(out + n + 16, &rl, 2); out[n + 18] = d->d_type; memcpy(out + n + 19, d->d_name, k); n += len; }
    closedir(c->dir); c->dir = NULL; rep->n = n; return 0; }
  case OP_FCHMOD: return fd < 0 || !ours(fd) ? -EACCES : E(fchmod(fd, q->b & 07777));
  case OP_FUTIMES: return fd < 0 || !ours(fd) ? -EACCES : E(futimens(fd, q->n2 ? (void *)p2 : NULL));
  case OP_REOPEN: { if (fd < 0 || !ours(fd)) return -EACCES; char l[40]; snprintf(l, sizeof l, "/proc/self/fd/%d", fd); int f = open(l, (q->a & ~(O_CREAT | O_EXCL | O_NOFOLLOW | O_PATH)) | O_CLOEXEC); if (f < 0) return -errno; *give = f; return 0; }
  case OP_SOCKET: { if (q->a != AF_INET && q->a != AF_INET6 && q->a != AF_UNIX) return -EAFNOSUPPORT; int t = q->b & 0xf; if (t != SOCK_STREAM && t != SOCK_DGRAM && t != SOCK_SEQPACKET) return -EPERM; int f = socket(q->a, q->b | SOCK_CLOEXEC, q->c); if (f < 0) return -errno; *give = f; return 0; }
  case OP_CONNECT: case OP_BIND: { if (fd < 0) return -ENOTSOCK; struct sockaddr_storage a; socklen_t n; int hold; int create = q->op == OP_BIND; if ((e = address(p2, q->n2, create, &a, &n, &hold)) < 0) return e;
    if (e == 1) { struct sockaddr_un *u = (void *)&a; if (p1[0] != '/') return -ENOENT; if ((e = unixat(p1, create, u, &hold))) { if (hold >= 0) close(hold); return e; } n = offsetof(struct sockaddr_un, sun_path) + strlen(u->sun_path) + 1; }
    if (!create && !e && barred(fd, &a, n)) return -ECONNREFUSED;
    v = E((create ? bind : connect)(fd, (void *)&a, n)); if (create && !v) opened(fd); if (hold >= 0) close(hold); return v; }
  case OP_LISTEN: if (fd < 0) return -ENOTSOCK; v = E(listen(fd, q->a)); if (!v) opened(fd); return v;
  case OP_ACCEPT: { if (fd < 0) return -ENOTSOCK; struct sockaddr_storage a; socklen_t n = sizeof a; int f = accept4(fd, (void *)&a, &n, SOCK_CLOEXEC | (q->a & SOCK_NONBLOCK)); if (f < 0) return -errno; *give = f; if (a.ss_family == AF_UNIX) n = 2; memcpy(out, &a, n); rep->n = n; return 0; }
  case OP_SOCKNAME: case OP_PEERNAME: { if (fd < 0) return -ENOTSOCK; struct sockaddr_storage a; socklen_t n = sizeof a; if ((q->op == OP_SOCKNAME ? getsockname : getpeername)(fd, (void *)&a, &n)) return -errno; if (a.ss_family == AF_UNIX) n = 2; memcpy(out, &a, n); rep->n = n; return 0; }
  case OP_SETOPT: return fd < 0 ? -ENOTSOCK : !option(q->a, q->b, 0) || q->n2 > 256 ? -ENOPROTOOPT : E(setsockopt(fd, q->a, q->b, p2, q->n2));
  case OP_GETOPT: { if (fd < 0) return -ENOTSOCK; if (!option(q->a, q->b, 1)) return -ENOPROTOOPT; socklen_t n = q->c < 1024 ? q->c : 1024; memset(out, 0, 1024); if (getsockopt(fd, q->a, q->b, out, &n)) return -errno; rep->n = n; return 0; }
  case OP_SHUTDOWN: return fd < 0 ? -ENOTSOCK : E(shutdown(fd, q->a));
  }
  return -ENOSYS;
}

static void *talk(void *x) {
  struct conn *c = x; prctl(PR_SET_NAME, "fds-gate");
  for (;;) {
    union { struct cmsghdr h; char b[CMSG_SPACE(sizeof(int) * 8)]; } u; struct iovec v = {c->in, sizeof c->in - 1}; struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1, .msg_control = &u, .msg_controllen = sizeof u};
    ssize_t n = recvmsg(c->fd, &m, MSG_CMSG_CLOEXEC); if (n < 0 && errno == EINTR) continue; if (n <= 0) break;
    int fd = -1; for (struct cmsghdr *h = CMSG_FIRSTHDR(&m); h; h = CMSG_NXTHDR(&m, h)) if (h->cmsg_level == SOL_SOCKET && h->cmsg_type == SCM_RIGHTS) { int k = (h->cmsg_len - CMSG_LEN(0)) / sizeof(int), *f = (int *)CMSG_DATA(h); for (int i = 0; i < k; i++) if (fd < 0) fd = f[i]; else close(f[i]); }
    struct req q; struct rep r = {-EPROTO, 0, 0}; int give = -1;
    if (n >= (ssize_t)sizeof q) { memcpy(&q, c->in, sizeof q); char *p1 = c->in + sizeof q, *p2;
      // 第一段都是路径：对方说的长度不可信，末尾自己补上 0
      if (q.n1 <= PAYLOAD && q.n2 <= PAYLOAD && sizeof q + q.n1 + q.n2 == (size_t)n && !(m.msg_flags & (MSG_TRUNC | MSG_CTRUNC)) && (!q.n1 || !p1[q.n1 - 1])) { c->in[n] = 0; p2 = p1 + q.n1; static char none[1]; if (!q.n1) p1 = none;
        int two = q.op == OP_RENAME || q.op == OP_LINK || q.op == OP_SYMLINK; if (((q.op == OP_UTIMES || q.op == OP_FUTIMES) && q.n2 && q.n2 != sizeof(struct timespec) * 2) || (two && (!q.n2 || p2[q.n2 - 1]))) r.ret = -EINVAL; else { struct timespec ts[2]; if (q.op == OP_UTIMES || q.op == OP_FUTIMES) { memcpy(ts, p2, q.n2); p2 = (char *)ts; } r.ret = serve(c, &q, p1, p2, fd, &r, &give); } } }
    if (fd >= 0) close(fd); if (r.ret < 0) r.n = 0; memcpy(c->out, &r, sizeof r);
    struct iovec w = {c->out, sizeof r + r.n}; struct msghdr o = {.msg_iov = &w, .msg_iovlen = 1}; if (give >= 0) { o.msg_control = &u; o.msg_controllen = CMSG_SPACE(sizeof(int)); struct cmsghdr *h = CMSG_FIRSTHDR(&o); h->cmsg_level = SOL_SOCKET; h->cmsg_type = SCM_RIGHTS; h->cmsg_len = CMSG_LEN(sizeof(int)); memcpy(CMSG_DATA(h), &give, sizeof(int)); }
    ssize_t k = sendmsg(c->fd, &o, MSG_NOSIGNAL); if (give >= 0) close(give); if (k < 0) break;
  }
  if (c->dir) closedir(c->dir); close(c->fd); free(c); return NULL;
}

int main(int n, char **v) {
  if (n < 3) return 64;
  signal(SIGPIPE, SIG_IGN); umask(0); prctl(PR_SET_PDEATHSIG, SIGKILL); int door = atoi(v[1]); snprintf(ABS, sizeof ABS, "fdsbox-%d/", getpid());
  for (int i = 2; i < n && mounts < MAXM; i++) { char *h = i == 2 ? v[i] : strchr(v[i], '='); if (!h) return 64; if (i > 2) *h++ = 0; if (strlen(v[i]) >= sizeof M[0].at && i > 2) return 64; strcpy(M[mounts].at, i == 2 ? "" : v[i]);
    if (!realpath(h, M[mounts].host) || (M[mounts].fd = open(M[mounts].host, O_PATH | O_DIRECTORY | O_CLOEXEC)) < 0) { fprintf(stderr, "gate: %s: %s\n", h, strerror(errno)); return 66; } mounts++; }
  pthread_attr_t a; pthread_attr_init(&a); pthread_attr_setdetachstate(&a, PTHREAD_CREATE_DETACHED); pthread_attr_setstacksize(&a, 256 * 1024);
  for (;;) {
    char b[8]; union { struct cmsghdr h; char b[CMSG_SPACE(sizeof(int))]; } u; struct iovec w = {b, sizeof b}; struct msghdr m = {.msg_iov = &w, .msg_iovlen = 1, .msg_control = &u, .msg_controllen = sizeof u};
    ssize_t k = recvmsg(door, &m, MSG_CMSG_CLOEXEC); if (k < 0 && errno == EINTR) continue; if (k <= 0) return 0;   // 里面的程序全结束了
    struct cmsghdr *h = CMSG_FIRSTHDR(&m); if (!h || h->cmsg_type != SCM_RIGHTS) continue; struct conn *c = calloc(1, sizeof *c); memcpy(&c->fd, CMSG_DATA(h), sizeof(int));
    pthread_t t; if (pthread_create(&t, &a, talk, c)) { close(c->fd); free(c); }
  }
}
