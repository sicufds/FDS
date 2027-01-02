// 只用于在普通 Linux 上测试：run <box> <gate> <根文件夹> [-m 环境路径=文件夹]… -- 程序 参数…
#include "spawn.h"
#include <stdio.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
int main(int n, char **v) { int s[2]; socketpair(AF_UNIX, SOCK_SEQPACKET, 0, s); int i = 4, g = 3; char *a[40] = {v[2], "9", v[3]}; while (i < n && strcmp(v[i], "--")) { if (strcmp(v[i], "-m")) a[g++] = v[i]; i++; }
  if (!fork()) { dup2(s[0], 9); close(s[1]); execv(v[2], a); _exit(1); } close(s[0]);
  char *e[] = {"PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME=/root", "LANG=C.UTF-8", "TERM=xterm", 0, 0, 0, 0}; int z = 4; const char *pass[] = {"HTTPS_PROXY", "https_proxy", "HTTP_PROXY"}; for (int j = 0; j < 3; j++) { char *x = getenv(pass[j]), *y; if (x && asprintf(&y, "%s=%s", pass[j], x) > 0) e[z++] = y; } int io[3] = {0, 1, 2}; int p = box_spawn(v[1], s[1], "/root", v + i + 1, e, io); close(s[1]); if (p < 0) { fprintf(stderr, "spawn: %s\n", strerror(-p)); return 1; }
  int st; waitpid(p, &st, 0); if (WIFSIGNALED(st)) fprintf(stderr, "killed by %d\n", WTERMSIG(st)); return WIFEXITED(st) ? WEXITSTATUS(st) : 128; }
