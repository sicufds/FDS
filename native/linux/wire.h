// 环境里的程序（隔离进程，没有任何权限）和管家（在 FDS 身份下）之间说的话。
// 隔离靠系统给隔离进程的另一个身份，不靠环境里的代码守规矩：里面的代码可以全是坏的，管家只按这里的请求、只在给定的文件夹里做事。
#pragma once
#include <stdint.h>

enum { OP_OPEN = 1, OP_STAT, OP_ACCESS, OP_READLINK, OP_MKDIR, OP_UNLINK, OP_RENAME, OP_LINK, OP_SYMLINK, OP_CHMOD, OP_UTIMES, OP_TRUNC,
       OP_LIST, OP_FCHMOD, OP_FUTIMES, OP_STATFS, OP_DIR, OP_REOPEN, OP_MKNOD, OP_SOCKET, OP_CONNECT, OP_BIND, OP_LISTEN, OP_ACCEPT,
       OP_SOCKNAME, OP_PEERNAME, OP_SETOPT, OP_GETOPT, OP_SHUTDOWN };

struct req { uint32_t op; int32_t a; uint32_t b; uint32_t n1; uint64_t c; uint32_t n2; uint32_t pad; };
struct rep { int64_t ret; uint32_t n; uint32_t kind; };
// rep.kind
enum { K_FILE = 0, K_DIR = 1, K_NATIVE = 2 };   // NATIVE：这个路径属于 /proc、/dev、/sys，由隔离进程自己去碰，payload 是化简后的路径

struct wstat { uint64_t dev, ino, rdev, size, blocks; uint32_t mode, nlink, blksize, pad; int64_t at, atn, mt, mtn, ct, ctn; };

#define MAXP 4096
#define PAYLOAD 61440

// 留给自己用的文件号，环境里的程序碰不到
#define FD_BASE 4000
#define FD_DOOR (FD_BASE)
#define FD_CWD (FD_BASE + 1)
#define FD_CONN (FD_BASE + 8)

// 隔离进程不能持有文件夹，打开文件夹得到的是一块记着路径的内存文件
#define DIR_MAGIC 0x3152494453444646ull
#define DIR_SIZE ((1ull << 40) | 0xfd5)
#define DIR_HDR 8192
struct dirhdr { uint64_t magic; uint64_t end; uint32_t len; uint32_t pad; char path[MAXP]; };
