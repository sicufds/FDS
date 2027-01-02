// 在隔离进程里起一个环境里的程序。door：和管家相通的那一端。成功返回进程号。
#pragma once
#define _GNU_SOURCE
#include "wire.h"
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
static int box_spawn(const char *box, int door, const char *cwd, char *const argv[], char *const envp[], const int io[3]) {
  int n = 0; while (argv[n]) n++; char **v = calloc(n + 4, sizeof *v); v[0] = (char *)"box1"; v[1] = argv[0]; for (int i = 0; i < n; i++) v[i + 2] = argv[i];
  int dir = memfd_create("dir", MFD_CLOEXEC); struct dirhdr h = {DIR_MAGIC, DIR_HDR, (uint32_t)strlen(cwd), 0, {0}}; if (dir < 0 || h.len >= MAXP) return -errno; strcpy(h.path, cwd); if (pwrite(dir, &h, sizeof h, 0) < 0 || ftruncate(dir, DIR_SIZE)) return -errno;
  int p[2]; if (pipe2(p, O_CLOEXEC)) return -errno; pid_t pid = fork(); if (pid < 0) return -errno;
  if (!pid) { setsid(); int d = fcntl(door, F_DUPFD, FD_BASE + 100), w = fcntl(dir, F_DUPFD, FD_BASE + 100), q = fcntl(p[1], F_DUPFD_CLOEXEC, FD_BASE + 100), s[3]; for (int i = 0; i < 3; i++) s[i] = fcntl(io[i], F_DUPFD, FD_BASE + 100);
    for (int i = 0; i < 3; i++) dup2(s[i], i); dup2(d, FD_DOOR); dup2(w, FD_CWD); for (int i = 3; i < 5000; i++) if (i != FD_DOOR && i != FD_CWD && i != q) syscall(SYS_close, i);   // 不用 close：安卓会检查文件号归谁管，不对就中止
    for (int i = 1; i < 65; i++) signal(i, SIG_DFL); sigset_t none; sigemptyset(&none); sigprocmask(SIG_SETMASK, &none, 0); umask(022); execve(box, v, envp); int e = errno; if (write(q, &e, sizeof e) < 0) _exit(126); _exit(127); }
  free(v); close(dir); close(p[1]); int e = 0; ssize_t k = read(p[0], &e, sizeof e); close(p[0]); return k == sizeof e ? -e : pid; }
