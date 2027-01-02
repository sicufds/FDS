// 在启动 proot 之前给自己加上限制，再 exec。用法：box <可读写目录:…> <只读目录:…> -- 程序 参数…
// 两层：内核支持 Landlock 就用它管文件（同一个应用身份也管得住）；不支持就如实说没有。
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

struct ll_attr { uint64_t fs; uint64_t net; uint64_t scoped; };
struct __attribute__((packed)) ll_path { uint64_t access; int32_t fd; };

// 应用的系统调用过滤表可能不认识 Landlock：那时会收到 SIGSYS，当作「没有这个功能」
static void nosys(int s, siginfo_t *i, void *u) { ucontext_t *c = u; (void)s; (void)i;
#if defined(__aarch64__)
  c->uc_mcontext.regs[0] = (uint64_t)-ENOSYS;
#else
  c->uc_mcontext.gregs[REG_RAX] = -ENOSYS;
#endif
}

static int allow(int rs, char *list, uint64_t dir, uint64_t file) {
  for (char *p = strtok(list, ":"); p; p = strtok(NULL, ":")) {
    int fd = open(p, O_PATH | O_CLOEXEC); if (fd < 0) continue;
    struct stat st; fstat(fd, &st); struct ll_path a = { S_ISDIR(st.st_mode) ? dir : (dir & file), fd };
    if (syscall(445, rs, 1, &a, 0)) { fprintf(stderr, "box: rule %s: %s\n", p, strerror(errno)); return -1; }
    close(fd);
  }
  return 0;
}

int main(int n, char **v) {
  if (n < 5 || strcmp(v[3], "--")) return 64;
  prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
  struct sigaction sa = { .sa_sigaction = nosys, .sa_flags = SA_SIGINFO }, old; sigaction(SIGSYS, &sa, &old);
  long abi = syscall(444, NULL, 0, 1);
  if (getenv("BOX_SAY")) fprintf(stderr, "box: landlock abi %ld (%s)\n", abi, abi < 0 ? strerror(errno) : "ok");
  if (abi > 0 && !getenv("BOX_OFF")) {
    uint64_t fs = (1ULL << 13) - 1; if (abi >= 2) fs |= 1ULL << 13; if (abi >= 3) fs |= 1ULL << 14;
    struct ll_attr at = { fs, 0, abi >= 6 ? 3 : 0 };
    int rs = syscall(444, &at, abi >= 6 ? 24 : 8, 0); if (rs < 0) { perror("box: ruleset"); return 70; }
    uint64_t file = 1 | 2 | 4 | (1ULL << 14);
    if (allow(rs, v[1], fs, file) || allow(rs, v[2], 1 | 4 | 8, 1 | 4)) return 70;
    if (syscall(446, rs, 0)) { perror("box: restrict"); return 70; }
    close(rs);
  }
  sigaction(SIGSYS, &old, NULL);
  // 读写别的进程的内存、抢别的进程打开的文件：一律没有
#define DENY(x) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, (x), 0, 1), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM)
  struct sock_filter f[] = { BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
    DENY(__NR_pidfd_getfd), DENY(__NR_kcmp), DENY(__NR_io_uring_setup), BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW) };
  struct sock_fprog pr = { sizeof f / sizeof *f, f }; if (prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &pr)) perror("box: seccomp");
  execv(v[4], v + 4); perror("box: exec"); return 71;
}
