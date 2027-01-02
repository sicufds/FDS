// 给应用用的入口。应用这边起管家；隔离进程那边起环境里的程序。
#include "spawn.h"
#include <jni.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/wait.h>
#define F(name) Java_app_fds_linux_LinuxNative_##name
static char **strings(JNIEnv *e, jobjectArray a, const char *first, const char *second, const char *third) { int n = (*e)->GetArrayLength(e, a), k = 0; char **v = calloc(n + 4, sizeof *v); const char *f[] = {first, second, third}; for (int i = 0; i < 3; i++) if (f[i]) v[k++] = strdup(f[i]);
  for (int i = 0; i < n; i++) { jstring s = (*e)->GetObjectArrayElement(e, a, i); const char *c = (*e)->GetStringUTFChars(e, s, 0); v[k++] = strdup(c); (*e)->ReleaseStringUTFChars(e, s, c); (*e)->DeleteLocalRef(e, s); } return v; }
static void drop(char **v) { for (int i = 0; v[i]; i++) free(v[i]); free(v); }

JNIEXPORT jintArray JNICALL F(pair)(JNIEnv *e, jclass c) { (void)c; int s[2] = {-1, -1}; if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, s)) s[0] = s[1] = -errno; jintArray a = (*e)->NewIntArray(e, 2); (*e)->SetIntArrayRegion(e, a, 0, 2, s); return a; }

/** args：根文件夹，然后是 环境里的路径=手机上的文件夹。 */
JNIEXPORT jint JNICALL F(gate)(JNIEnv *e, jclass c, jstring exe, jint door, jobjectArray args) { (void)c; const char *x = (*e)->GetStringUTFChars(e, exe, 0); char **v = strings(e, args, x, "3", 0); pid_t p = fork();
  if (!p) { int d = fcntl(door, F_DUPFD, 100); dup2(d, 3); for (int i = 4; i < 5000; i++) syscall(SYS_close, i); for (int i = 1; i < 65; i++) signal(i, SIG_DFL); sigset_t none; sigemptyset(&none); sigprocmask(SIG_SETMASK, &none, 0); execv(x, v); _exit(127); }
  int r = p < 0 ? -errno : p; drop(v); (*e)->ReleaseStringUTFChars(e, exe, x); return r; }

JNIEXPORT jint JNICALL F(spawn)(JNIEnv *e, jclass c, jstring box, jint door, jstring cwd, jobjectArray argv, jobjectArray env, jint in, jint out, jint err) { (void)c; const char *b = (*e)->GetStringUTFChars(e, box, 0), *d = (*e)->GetStringUTFChars(e, cwd, 0); char **v = strings(e, argv, 0, 0, 0), **n = strings(e, env, 0, 0, 0); int io[3] = {in, out, err};
  int r = v[0] ? box_spawn(b, door, d, v, n, io) : -EINVAL; drop(v); drop(n); (*e)->ReleaseStringUTFChars(e, box, b); (*e)->ReleaseStringUTFChars(e, cwd, d); return r; }

/** 等它结束。正常结束返回 0–255，被信号结束返回 128 加信号编号。 */
JNIEXPORT jint JNICALL F(await)(JNIEnv *e, jclass c, jint pid) { (void)e; (void)c; int s; pid_t r; do r = waitpid(pid, &s, 0); while (r < 0 && errno == EINTR); return r < 0 ? -errno : WIFSIGNALED(s) ? 128 + WTERMSIG(s) : WEXITSTATUS(s); }
/** 每个程序自成一组，连同它带起来的一起结束。pid = -1：隔离进程里除自己以外全部。 */
JNIEXPORT jint JNICALL F(signal)(JNIEnv *e, jclass c, jint pid, jint sig) { (void)e; (void)c; return kill(pid == -1 ? -1 : -pid, sig) ? -errno : 0; }
