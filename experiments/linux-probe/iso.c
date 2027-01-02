// 在 isolatedProcess 里跑：看这个受限身份还剩下哪些能力，够不够撑起一个 Linux 环境。
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

static int D, F, W, S, APP; static const char *LIBS, *SECRET;
#define OK(x) ((x) ? 0 : (errno ? errno : 255))
#if defined(__aarch64__)
static const unsigned char CODE[] = {0x40,0x05,0x80,0x52,0xc0,0x03,0x5f,0xd6};   // return 42
#else
static const unsigned char CODE[] = {0xb8,0x2a,0,0,0,0xc3};
#endif
static int run_at(void *p) { __builtin___clear_cache(p, (char *)p + 64); return ((int (*)(void))p)() == 42; }

static int t_exec_lib(void) { char p[500]; snprintf(p, 500, "%s/libbox.so", LIBS); char *a[] = {p, 0}; execv(p, a); return errno; }
static int t_exec_sh(void) { char *a[] = {"/system/bin/sh", "-c", "exit 64", 0}; execv(a[0], a); return errno; }
static int t_open_at(void) { return OK(openat(D, "bin/busybox", O_RDONLY) >= 0); }
static int t_list_dir(void) { char b[4096]; return OK(syscall(SYS_getdents64, D, b, sizeof b) > 0); }
static int t_open_path(void) { return OK(open(SECRET, O_RDONLY) >= 0); }
static int t_read_fd(void) { char b[4]; return OK(pread(F, b, 4, 0) == 4 && b[1] == 'E'); }
static int t_map_read(void) { return OK(mmap(0, 4096, PROT_READ, MAP_PRIVATE, F, 0) != MAP_FAILED); }
static int t_map_exec(void) { return OK(mmap(0, 4096, PROT_READ | PROT_EXEC, MAP_PRIVATE, F, 0) != MAP_FAILED); }
static int t_anon_exec(void) { char *p = mmap(0, 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0); memcpy(p, CODE, sizeof CODE); if (mprotect(p, 4096, PROT_READ | PROT_EXEC)) return errno; return OK(run_at(p)); }
static int t_memfd_exec(void) { int m = memfd_create("x", 0); if (m < 0) return errno; if (write(m, CODE, sizeof CODE) < 0) return errno; void *p = mmap(0, 4096, PROT_READ | PROT_EXEC, MAP_PRIVATE, m, 0); if (p == MAP_FAILED) return errno; return OK(run_at(p)); }
static int t_memfd_execve(void) { int m = memfd_create("x", 0), n; if (m < 0) return errno; char b[65536]; off_t o = 0; while ((n = pread(F, b, sizeof b, o)) > 0) { if (write(m, b, n) != n) return errno; o += n; } char *a[] = {"busybox", 0}, *e[] = {0}; syscall(SYS_execveat, m, "", a, e, AT_EMPTY_PATH); return errno; }
static int t_write_fd(void) { return OK(pwrite(W, "hi", 2, 0) == 2); }
static int t_trunc_fd(void) { return OK(!ftruncate(W, 1)); }
static int t_ptrace(void) { pid_t p = fork(); if (p < 0) return errno; if (!p) { ptrace(PTRACE_TRACEME, 0, 0, 0); raise(SIGSTOP); _exit(0); } int s; waitpid(p, &s, 0); int r = WIFSTOPPED(s) ? 0 : 254; if (!r && ptrace(PTRACE_SETOPTIONS, p, 0, PTRACE_O_TRACESECCOMP | PTRACE_O_TRACECLONE | PTRACE_O_TRACEFORK)) r = errno; kill(p, SIGKILL); return r; }
static int t_filter(void) { prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0); struct sock_filter f[] = {BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW)}; struct sock_fprog q = {1, f}; return OK(!prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &q)); }
static int t_notify(void) { prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0); struct sock_filter f[] = {BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW)}; struct sock_fprog q = {1, f}; return OK(syscall(SYS_seccomp, 1, 8, &q) >= 0); }
static void *idle(void *x) { return x; }
static int t_thread(void) { pthread_t a; int r = pthread_create(&a, 0, idle, 0); if (!r) pthread_join(a, 0); return r; }
static int t_socket(void) { return OK(socket(AF_INET, SOCK_STREAM, 0) >= 0); }
static int t_sock_fd(void) { char b[16] = {0}; const char *q = "HEAD / HTTP/1.0\r\nHost: example.com\r\n\r\n"; if (send(S, q, strlen(q), 0) < 0) return errno; struct pollfd p = {S, POLLIN, 0}; poll(&p, 1, 8000); return OK(recv(S, b, 15, 0) > 0 && !strncmp(b, "HTTP", 4)); }
static int t_pair(void) { int v[2]; return OK(!socketpair(AF_UNIX, SOCK_STREAM, 0, v)); }
static int t_app_mem(void) { char p[60]; snprintf(p, 60, "/proc/%d/mem", APP); int m = open(p, O_RDONLY); return OK(m >= 0); }
static int t_app_kill(void) { return OK(!kill(APP, 0)); }
static int t_proc(void) { return OK(open("/proc/self/maps", O_RDONLY) >= 0); }

static const struct { const char *n; int (*f)(void); int want; } T[] = {
  {"run a program from the app", t_exec_lib, 1}, {"run /system/bin/sh", t_exec_sh, 1}, {"run a program from memory", t_memfd_execve, 1},
  {"open a file under a given folder", t_open_at, 1}, {"list a given folder", t_list_dir, 1}, {"read a given file", t_read_fd, 1}, {"write a given file", t_write_fd, 1}, {"truncate a given file", t_trunc_fd, 1},
  {"map a given file", t_map_read, 1}, {"map a given file as code", t_map_exec, 1}, {"own memory as code", t_anon_exec, 1}, {"memfd as code", t_memfd_exec, 1},
  {"trace a child", t_ptrace, 1}, {"install a filter", t_filter, 1}, {"filter with a supervisor", t_notify, 1}, {"threads", t_thread, 1}, {"socketpair", t_pair, 1}, {"/proc/self", t_proc, 1},
  {"open a network socket", t_socket, 1}, {"use a given connection", t_sock_fd, 1},
  {"MUST FAIL open FDS secret", t_open_path, 0}, {"MUST FAIL FDS memory", t_app_mem, 0}, {"MUST FAIL signal FDS", t_app_kill, 0}};

JNIEXPORT jstring JNICALL Java_app_fds_linuxprobe_Iso_test(JNIEnv *e, jclass c, jint d, jint f, jint w, jint s, jint app, jstring libs, jstring secret) {
  (void)c; D = d; F = f; W = w; S = s; APP = app; LIBS = (*e)->GetStringUTFChars(e, libs, 0); SECRET = (*e)->GetStringUTFChars(e, secret, 0);
  static char out[8000]; int o = 0; char ctx[200] = {0}; int a = open("/proc/self/attr/current", O_RDONLY); if (a >= 0) { if (read(a, ctx, 199) < 0) ctx[0] = 0; close(a); }
  o += snprintf(out + o, sizeof out - o, "uid %d context %s\n", getuid(), ctx);
  for (unsigned i = 0; i < sizeof T / sizeof *T; i++) {
    errno = 0; pid_t p = fork(); if (p < 0) { o += snprintf(out + o, sizeof out - o, "fork: %s\n", strerror(errno)); break; }
    if (!p) { alarm(12); errno = 0; _exit(T[i].f()); }
    int st = 0; waitpid(p, &st, 0); int x = WEXITSTATUS(st); int good = WIFEXITED(st) && (x == 0 || ((i < 2) && x == 64) || (i == 2 && x == 0));
    o += snprintf(out + o, sizeof out - o, "%s %s: %s\n", good == T[i].want ? "  ok " : "BAD  ", T[i].n, WIFSIGNALED(st) ? strsignal(WTERMSIG(st)) : good ? "works" : strerror(x));
  }
  return (*e)->NewStringUTF(e, out);
}
